package com.shadow.allthings.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.util.Log
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherDb
import java.io.File

/** 轻量行封装，避免为十几张表引入 ORM 编译期负担。 */
class Row(private val values: Map<String, Any?>) {
    fun str(key: String, def: String = ""): String = values[key]?.toString() ?: def
    fun long(key: String, def: Long = 0L): Long = when (val v = values[key]) {
        null -> def
        is Long -> v
        is Int -> v.toLong()
        is Double -> v.toLong()
        is String -> v.toLongOrNull() ?: def
        else -> def
    }

    fun int(key: String, def: Int = 0): Int = long(key, def.toLong()).toInt()
    fun double(key: String, def: Double = 0.0): Double = when (val v = values[key]) {
        null -> def
        is Double -> v
        is Float -> v.toDouble()
        is Long -> v.toDouble()
        is Int -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: def
        else -> def
    }
    fun bool(key: String, def: Boolean = false): Boolean =
        when (val v = values[key]) {
            null -> def
            is Long -> v != 0L
            is String -> v == "1" || v.equals("true", true)
            else -> def
        }
}

/**
 * SQLCipher 加密数据库。整库（含聊天记录、技能卡、知识库、审计日志）静态加密，
 * 口令由 KeystoreVault 通过 Android Keystore 包裹。
 */
class ShadowDb(context: Context, passphrase: String) {

    /** 存储引擎抽象：只允许 SQLCipher 加密引擎，禁止静默降级明文。 */
    private val db: Engine

    /** 永远为 true：明文降级路径已彻底移除。 */
    @Volatile var encrypted: Boolean = true
        private set

    /** FTS5 是否可用；不可用时检索走 skillterm 倒排表。 */
    @Volatile
    var fts5Ready: Boolean = false
        private set

    /** 2.0.4 P1-4：是否发生过免疫自愈（Keystore 失效 → 备份异常库并重建）。 */
    @Volatile
    var selfHealed: Boolean = false
        private set

    /** v5.2：是否已启用增量自动回收（auto_vacuum=INCREMENTAL），三级记忆清理依赖它真正释放空间。 */
    @Volatile
    var incrementalVacuumReady: Boolean = false
        private set

    init {
        db = openWithSelfHeal(context, passphrase)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
            db.rawQuery("PRAGMA journal_mode=WAL", null)?.close()
            db.rawQuery("PRAGMA foreign_keys=ON", null)?.close()
        }
        // 必须在首次建表前打开增量回收，否则建表后再改只能靠整库 VACUUM 才生效
        enableIncrementalVacuum(context)
        migrate()
    }

    /**
     * v5.2 三级记忆清理前置：先开增量自动回收，后续 DELETE 才能把空闲页还给系统。
     * auto_vacuum 对全新库直接生效；老库需要整库 VACUUM 一次，
     * 这里只对 ≤64MB 的用户库就地重整，更大的库交给后台维护，绝不拖慢启动链。
     */
    private fun enableIncrementalVacuum(context: Context) {
        if (readPragmaInt("PRAGMA auto_vacuum") == 2) {
            incrementalVacuumReady = true
            return
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
            db.rawQuery("PRAGMA auto_vacuum=INCREMENTAL", null)?.close()
        }
        // 空库：设置会在建表时写进头部，无需 VACUUM
        if (readPragmaInt("PRAGMA page_count") <= 0) {
            incrementalVacuumReady = true
            return
        }
        val sizeBytes = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
            context.getDatabasePath(DB_NAME).length()
        }.getOrDefault(0L)
        if (sizeBytes in 1..(64L * 1024 * 1024)) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
                db.execSQL("VACUUM")
            }.onFailure { Log.w(TAG, "老库启用增量回收失败", it) }
            incrementalVacuumReady = readPragmaInt("PRAGMA auto_vacuum") == 2
        } else {
            Log.i(TAG, "老库 ${sizeBytes / 1024 / 1024}MB，增量回收留到后台维护执行")
        }
    }

    private fun readPragmaInt(sql: String): Int =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
            db.rawQuery(sql, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else -1
            } ?: -1
        }.getOrDefault(-1)

    /** 三级记忆清理后回收空闲页；未启用增量回收时安全空转。 */
    @Synchronized
    fun incrementalVacuum() {
        if (!incrementalVacuumReady) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
            db.rawQuery("PRAGMA incremental_vacuum", null)?.close()
        }
    }

    /**
     * P1-4 免疫自愈：系统升级 / 环境变化导致旧 Keystore 解不开 SQLCipher 时，
     * 严禁直接崩溃退出 —— 先把异常库文件整包备份，再用当前口令重建全新加密库恢复运行。
     */
    private fun openWithSelfHeal(context: Context, passphrase: String): Engine {
        return try {
            openEncrypted(context, passphrase)
        } catch (first: Throwable) {
            Log.e(TAG, "加密库打开失败，触发免疫自愈（备份异常库并重建）", first)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
                quarantine(context)
            }
            selfHealed = true
            com.shadow.allthings.diagnostics.ErrorCenter.recordMessage(
                TAG, "加密库免疫自愈", "已备份异常库并重建全新加密数据库：${first.javaClass.simpleName}: ${first.message}"
            )
            openEncrypted(context, passphrase)
        }
    }

    /** 把打不开的异常库（含 -wal / -shm）整包改名备份，绝不静默删除用户数据。 */
    private fun quarantine(context: Context) {
        val stamp = System.currentTimeMillis()
        listOf(DB_NAME, "$DB_NAME-wal", "$DB_NAME-shm").forEach { name ->
            val f = context.getDatabasePath(name)
            if (f.exists()) {
                val backup = java.io.File(f.parentFile, "$name.broken-$stamp")
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
                    if (!f.renameTo(backup)) f.copyTo(backup, overwrite = true); f.delete()
                }.onFailure { Log.w(TAG, "异常库备份失败：$name", it) }
            }
        }
    }

    /** 只允许 SQLCipher 加密引擎；任何失败都抛出并显式报错，禁止静默降级明文。 */
    private fun openEncrypted(context: Context, passphrase: String): Engine {
        val file = context.getDatabasePath(DB_NAME)
        val legacy = context.getDatabasePath(LEGACY_DB_NAME)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") { file.parentFile?.mkdirs() }
        // 从 1.16.2 的 shadow_encrypted.db 原地迁移到 shadow_user_rw.db（保留原加密文件）
        if (!file.exists() && legacy.exists()) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
                if (legacy.renameTo(file)) {
                    val oldWal = java.io.File(legacy.path + "-wal")
                    val oldShm = java.io.File(legacy.path + "-shm")
                    if (oldWal.exists()) oldWal.renameTo(java.io.File(file.path + "-wal"))
                    if (oldShm.exists()) oldShm.renameTo(java.io.File(file.path + "-shm"))
                }
            }.onFailure { Log.w(TAG, "旧加密库迁移失败", it) }
        }
        System.loadLibrary("sqlcipher")
        encrypted = true
        return CipherEngine(file, passphrase)
    }

    private fun migrate() {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS knowledge(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              library TEXT NOT NULL,
              title TEXT NOT NULL,
              stage INTEGER NOT NULL DEFAULT 1,
              tags TEXT NOT NULL DEFAULT '',
              sub_tags TEXT NOT NULL DEFAULT '',
              content TEXT NOT NULL,
              source TEXT NOT NULL DEFAULT '',
              verified INTEGER NOT NULL DEFAULT 0,
              authority_checked INTEGER NOT NULL DEFAULT 0,
              updated_at INTEGER NOT NULL DEFAULT 0,
              UNIQUE(library, title)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS skills(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL,
              goal TEXT NOT NULL,
              keywords TEXT NOT NULL DEFAULT '',
              steps TEXT NOT NULL,
              success_count INTEGER NOT NULL DEFAULT 0,
              fail_count INTEGER NOT NULL DEFAULT 0,
              avg_ms INTEGER NOT NULL DEFAULT 0,
              created_at INTEGER NOT NULL,
              last_used INTEGER NOT NULL DEFAULT 0,
              UNIQUE(name)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mistakes(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              goal TEXT NOT NULL,
              reason TEXT NOT NULL,
              steps TEXT NOT NULL,
              hits INTEGER NOT NULL DEFAULT 1,
              created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tools(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL,
              runtime TEXT NOT NULL,
              code TEXT NOT NULL,
              description TEXT NOT NULL DEFAULT '',
              runs INTEGER NOT NULL DEFAULT 0,
              created_at INTEGER NOT NULL,
              UNIQUE(name)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tasks(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              kind TEXT NOT NULL,
              payload TEXT NOT NULL,
              status TEXT NOT NULL,
              network_required INTEGER NOT NULL DEFAULT 0,
              earliest_at INTEGER NOT NULL DEFAULT 0,
              created_at INTEGER NOT NULL,
              result TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS workflows(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL,
              trigger TEXT NOT NULL,
              steps TEXT NOT NULL,
              enabled INTEGER NOT NULL DEFAULT 1,
              last_run INTEGER NOT NULL DEFAULT 0,
              UNIQUE(name)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS messages(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              role TEXT NOT NULL,
              content TEXT NOT NULL,
              ts INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS devices(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL,
              address TEXT NOT NULL,
              kind TEXT NOT NULL,
              state TEXT NOT NULL DEFAULT '',
              last_seen INTEGER NOT NULL DEFAULT 0,
              UNIQUE(address)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS audit(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              category TEXT NOT NULL,
              action TEXT NOT NULL,
              detail TEXT NOT NULL DEFAULT '',
              ts INTEGER NOT NULL
            )
            """.trimIndent()
        )
        // 跨会话长时记忆流（Mem0 式）：偏好 / 联系人 / 高频指令 / 经验轨迹
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS memory(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              kind TEXT NOT NULL,
              subject TEXT NOT NULL,
              value TEXT NOT NULL DEFAULT '',
              hits INTEGER NOT NULL DEFAULT 1,
              created_at INTEGER NOT NULL DEFAULT 0,
              updated_at INTEGER NOT NULL DEFAULT 0,
              UNIQUE(kind, subject)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_memory_kind ON memory(kind)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_knowledge_lib ON knowledge(library)")
        // 双分区读写分离：用户新增/蒸馏的高价值知识只写这里（加密库），只读系统镜像永不被改写
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_knowledge(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              library TEXT NOT NULL,
              title TEXT NOT NULL,
              stage INTEGER NOT NULL DEFAULT 1,
              tags TEXT NOT NULL DEFAULT '',
              sub_tags TEXT NOT NULL DEFAULT '',
              content TEXT NOT NULL,
              source TEXT NOT NULL DEFAULT '',
              verified INTEGER NOT NULL DEFAULT 0,
              authority_checked INTEGER NOT NULL DEFAULT 0,
              updated_at INTEGER NOT NULL DEFAULT 0,
              UNIQUE(library, title)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_user_knowledge_lib ON user_knowledge(library)")
        // 跨应用记忆图谱（加密持久化）与技能战绩（真实优胜劣汰）
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS cross_app_nodes(
              id TEXT PRIMARY KEY,
              app TEXT NOT NULL,
              kind TEXT NOT NULL,
              label TEXT NOT NULL,
              at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS cross_app_edges(
              from_id TEXT NOT NULL,
              to_id TEXT NOT NULL,
              relation TEXT NOT NULL,
              weight REAL NOT NULL DEFAULT 1,
              PRIMARY KEY(from_id, to_id, relation)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS skill_tournament(
              id INTEGER PRIMARY KEY,
              name TEXT NOT NULL,
              success INTEGER NOT NULL DEFAULT 0,
              fail INTEGER NOT NULL DEFAULT 0,
              total_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        // 第 31 卡：界面控件拓扑结构记忆（加密用户库，零延迟盲操）
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ui_structures(
              screen_key TEXT PRIMARY KEY,
              package TEXT NOT NULL,
              fingerprint TEXT NOT NULL,
              nodes TEXT NOT NULL,
              hits INTEGER NOT NULL DEFAULT 1,
              updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ui_struct_pkg ON ui_structures(package)")
        // 第 32/OmniNet 进化库：运行期自动采集的无字图标几何原型
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS evolution_icons(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL,
              aspect REAL NOT NULL DEFAULT 1,
              corners INTEGER NOT NULL DEFAULT 0,
              symmetry INTEGER NOT NULL DEFAULT 1,
              holes INTEGER NOT NULL DEFAULT 0,
              edge_density REAL NOT NULL DEFAULT 0,
              center_fill REAL NOT NULL DEFAULT 0,
              created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        // 第 28/OmniNet：运行期联网补全的全行业职业卡 SOP（5 步动作链）
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS career_custom(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              kind TEXT NOT NULL DEFAULT 'custom',
              name TEXT NOT NULL,
              industry TEXT NOT NULL DEFAULT '',
              position TEXT NOT NULL DEFAULT '',
              scenario TEXT NOT NULL DEFAULT '',
              goal TEXT NOT NULL DEFAULT '',
              keywords TEXT NOT NULL DEFAULT '',
              sop TEXT NOT NULL,
              script TEXT NOT NULL DEFAULT '',
              steps TEXT NOT NULL DEFAULT '',
              source TEXT NOT NULL DEFAULT '',
              created_at INTEGER NOT NULL DEFAULT 0,
              updated_at INTEGER NOT NULL DEFAULT 0,
              UNIQUE(name)
            )
            """.trimIndent()
        )
        // 老版本数据库原地补列（ALTER 失败说明列已存在，忽略即可，不破坏已有 2 万条数据）
        ensureColumn("knowledge", "sub_tags", "TEXT NOT NULL DEFAULT ''")
        ensureColumn("knowledge", "source", "TEXT NOT NULL DEFAULT ''")
        ensureColumn("knowledge", "verified", "INTEGER NOT NULL DEFAULT 0")
        ensureColumn("knowledge", "authority_checked", "INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_ts ON messages(ts)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_task_status ON tasks(status)")
        // ---------- 全量技能库（9,000+ 全网开源技能） ----------
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS skilldex(
              id INTEGER PRIMARY KEY,
              name TEXT NOT NULL,
              summary TEXT NOT NULL DEFAULT '',
              cat TEXT NOT NULL DEFAULT '',
              src TEXT NOT NULL DEFAULT '',
              url TEXT NOT NULL DEFAULT '',
              body TEXT NOT NULL DEFAULT '',
              risk TEXT NOT NULL DEFAULT 'safe',
              hits TEXT NOT NULL DEFAULT '',
              len INTEGER NOT NULL DEFAULT 0,
              uses INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_dex_cat ON skilldex(cat)")
        // BM25 倒排表：term -> 文档，自带中文二元切分，不依赖分词插件
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS skillterm(
              term TEXT NOT NULL,
              sid INTEGER NOT NULL,
              w INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_term ON skillterm(term)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_term_sid ON skillterm(sid)")
        db.execSQL("CREATE TABLE IF NOT EXISTS skillmeta(k TEXT PRIMARY KEY, v TEXT NOT NULL DEFAULT '')")
        // FTS5 加速表：引擎支持 trigram 分词时用于 3 字以上子串命中（中英文通吃）
        fts5Ready = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS skillfts USING fts5(name, body, tokenize='trigram')"
            )
            // 知识库倒排索引：只索引标题与子标签，10 万+ 条也不会把索引撑爆
            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS knowledgefts USING fts5(title, sub_tags, tokenize='trigram')"
            )
            true
        }.getOrElse {
            Log.i(TAG, "当前 SQLCipher 未编译 FTS5，改用自建 BM25 倒排索引（功能等价）")
            false
        }
    }

    /** 老库原地补列：列已存在时 ALTER 会失败，忽略即可，绝不重建表丢数据。 */
    private fun ensureColumn(table: String, column: String, ddl: String) {
        val exists = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
            var found = false
            db.rawQuery("PRAGMA table_info($table)", null)?.use { c ->
                val idx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (idx >= 0 && c.getString(idx) == column) found = true
                }
            }
            found
        }.getOrDefault(false)
        if (exists) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") { db.execSQL("ALTER TABLE $table ADD COLUMN $column $ddl") }
            .onFailure { Log.w(TAG, "补列失败 $table.$column", it) }
    }

    @Synchronized
    fun exec(sql: String, args: Array<Any?> = emptyArray()) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args)
    }

    @Synchronized
    fun insert(table: String, values: ContentValues): Long = db.insertOrReplace(table, values)

    @Synchronized
    fun rows(sql: String, args: Array<String?> = emptyArray()): List<Row> {
        val out = ArrayList<Row>(16)
        val cursor: Cursor = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") { db.rawQuery(sql, args) }.getOrElse {
            Log.e(TAG, "查询失败: $sql", it)
            return emptyList()
        } ?: return emptyList()
        cursor.use { c ->
            val names = c.columnNames
            while (c.moveToNext()) {
                val map = HashMap<String, Any?>(names.size)
                for (i in names.indices) {
                    map[names[i]] = when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        Cursor.FIELD_TYPE_BLOB -> null
                        else -> c.getString(i)
                    }
                }
                out.add(Row(map))
            }
        }
        return out
    }

    @Synchronized
    fun count(table: String, where: String = "", args: Array<String?> = emptyArray()): Int {
        val sql = "SELECT COUNT(*) AS c FROM $table" + if (where.isBlank()) "" else " WHERE $where"
        return rows(sql, args).firstOrNull()?.int("c") ?: 0
    }

    @Synchronized
    fun transaction(block: () -> Unit) {
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** 2.0.5：显式关闭加密库句柄——自愈重建前必须先关，否则 WAL 句柄占用会让改名/重开失败。 */
    @Synchronized
    fun close() {
        runCatching { db.close() }
    }

    companion object {
        private const val TAG = "ShadowDb"
        const val DB_NAME = "shadow_user_rw.db"
        private const val LEGACY_DB_NAME = "shadow_encrypted.db"

        /**
         * 2.0.5：运行期免疫自愈的「真实重开」。
         *
         * 旧实现只改了文件名并重置口令，既没有关闭旧句柄，也没有校验 renameTo 返回值，
         * 结果是 WAL 句柄仍被占用、改名可能静默失败，界面看起来"自愈成功"实际仍在坏库上跑。
         * 现在：① 真实 close 旧加密库；② 逐个文件校验 renameTo 返回值（失败才复制+删除，
         * 两者都失败即判定自愈失败）；③ 重置口令；④ 真正重开一个全新 SQLCipher 库并回填装配图。
         */
        @Synchronized
        fun recoverInPlace(
            context: Context,
            vault: com.shadow.allthings.core.KeystoreVault,
            /** 关闭当前仍被占用的旧句柄（装配层传入；data 层不反向依赖装配单例）。 */
            closeCurrent: (() -> Unit)? = null,
            /** 新库回填到运行期装配（装配层传入）。 */
            onReopened: ((ShadowDb) -> Unit)? = null
        ): Boolean =
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowDb") {
                // ① 真实关闭现有加密库句柄（未初始化时忽略）
                runCatching { closeCurrent?.invoke() }
                val stamp = System.currentTimeMillis()
                var moved = true
                listOf(DB_NAME, "$DB_NAME-wal", "$DB_NAME-shm").forEach { name ->
                    val f = context.getDatabasePath(name)
                    if (!f.exists()) return@forEach
                    val backup = java.io.File(f.parentFile, "$name.broken-$stamp")
                    // ② renameTo 的返回值必须校验，绝不假装改名成功
                    if (!f.renameTo(backup)) {
                        val copied = runCatching { f.copyTo(backup, overwrite = true); f.delete() }
                            .getOrDefault(false)
                        if (!copied) moved = false
                    }
                }
                if (!moved) return@runCatching false
                vault.resetDbPassphrase()
                // ③④ 真正重新打开一个全新加密库，并回填到装配图恢复运行
                val fresh = ShadowDb(context, vault.dbPassphrase())
                onReopened?.invoke(fresh)
                true
            }.getOrDefault(false)
    }
}

/** 只暴露 ShadowDb 用到的 7 个能力。 */
private interface Engine {
    fun execSQL(sql: String)
    fun execSQL(sql: String, args: Array<Any?>)
    fun rawQuery(sql: String, args: Array<String?>?): Cursor?
    fun insertOrReplace(table: String, values: ContentValues): Long
    fun beginTransaction()
    fun setTransactionSuccessful()
    fun endTransaction()
    fun close()
}

private class CipherEngine(file: java.io.File, passphrase: String) : Engine {
    private val db = CipherDb.openOrCreateDatabase(file, passphrase, null, null)
    override fun execSQL(sql: String) = db.execSQL(sql)
    override fun execSQL(sql: String, args: Array<Any?>) = db.execSQL(sql, args)
    override fun rawQuery(sql: String, args: Array<String?>?): Cursor? = db.rawQuery(sql, args)
    override fun insertOrReplace(table: String, values: ContentValues): Long =
        db.insertWithOnConflict(table, null, values, CipherDb.CONFLICT_REPLACE)
    override fun beginTransaction() = db.beginTransaction()
    override fun setTransactionSuccessful() = db.setTransactionSuccessful()
    override fun endTransaction() = db.endTransaction()
    override fun close() = db.close()
}


