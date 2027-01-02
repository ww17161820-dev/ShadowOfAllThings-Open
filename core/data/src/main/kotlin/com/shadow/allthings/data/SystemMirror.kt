package com.shadow.allthings.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.shadow.allthings.diagnostics.ErrorCenter
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.Inflater

/** 只读系统镜像里的一行。 */
class RoRow(private val values: Map<String, Any?>) {
    fun str(key: String, def: String = ""): String = when (val v = values[key]) {
        null -> def
        is ByteArray -> String(v, Charsets.UTF_8)
        else -> v.toString()
    }

    fun int(key: String, def: Int = 0): Int = when (val v = values[key]) {
        null -> def
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: def
        else -> def
    }

    fun long(key: String, def: Long = 0L): Long = when (val v = values[key]) {
        null -> def
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: def
        else -> def
    }

    fun bool(key: String, def: Boolean = false): Boolean = when (val v = values[key]) {
        null -> def
        is Boolean -> v
        is Number -> v.toLong() != 0L
        is String -> v == "1" || v.equals("true", true)
        else -> def
    }

    fun bytes(key: String): ByteArray? = values[key] as? ByteArray
}

/** 职业卡（只读系统镜像）。 */
data class CareerCard(
    val id: Long,
    val kind: String,
    val name: String,
    val industry: String,
    val position: String,
    val scenario: String,
    val goal: String,
    val keywords: List<String>,
    val sop: String,
    val script: String,
    val steps: String,
    val source: String
)

/**
 * 操作系统级只读系统镜像（双分区零加载架构）。
 *
 * 构建期已把 593,775 条四方官方知识（原七库 588,438 + 新增 5,337）+ 420,000 条对话百科 + 9,581 张技能卡 + 14,640 张职业卡
 * 与全部 FTS5 / 二元组倒排索引预编译进 libshadow_system_ro.so（SQLite 文件）。
 * 安装期 Android 自动解压到 nativeLibraryDir，运行时只读直挂、0 拷贝、0 灌库。
 */
class SystemMirror private constructor(private val db: SQLiteDatabase, val path: String) {

    @Volatile var lastSearchMs: Long = 0L
        private set(value) {
            field = value
            lastQueryMs = value
        }

    @Volatile private var fts5AvailableCache: Boolean? = null

    /**
     * 部分机型的系统 SQLite 未编译 FTS5 模块（查询会抛 no such module: fts5）。
     * 首次静默探测一次，不支持时直接走预编译二元组倒排，不再反复产生报错日志。
     */
    fun fts5Available(): Boolean {
        fts5AvailableCache?.let { return it }
        synchronized(this) {
            fts5AvailableCache?.let { return it }
            val probe = runCatching {
                db.rawQuery("SELECT rowid FROM chatbook_fts LIMIT 1", null).use { it.moveToFirst(); true }
            }
            val ok = probe.getOrDefault(false)
            // v5.2.4 第 6 节：镜像里 chatbook_fts/knowledge_fts 都在，false 只可能是“打开镜像的连接不支持 FTS5”。
            // 把真实异常留下来，禁止再出现“fts5=false 但不知道为什么”。
            // v5.2.5：FTS5 缺失是「已兜底的能力降级」，不是事故。
            // 之前上报 CRASH 事件会触发「暂停自动化运行时 + 打开自治熔断」，
            // 结果定时任务到点被拒（真机通知栏实测：运行时已暂停：FTS5 不可用）。
            // 这里只留痕，不登记事故，让二元组倒排兜底继续跑。
            probe.exceptionOrNull()?.let { e ->
                com.shadow.allthings.diagnostics.TraceLog.add(
                    "system-mirror",
                    "FTS5 探测失败，已降级到二元组倒排：${e.javaClass.simpleName} ${(e.message ?: "").take(120)}"
                )
            }
            fts5AvailableCache = ok
            return ok
        }
    }

    fun rawRows(sql: String, args: Array<String?> = emptyArray()): List<RoRow> {
        val out = ArrayList<RoRow>(16)
        val cursor: Cursor = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") { db.rawQuery(sql, args) }.getOrNull() ?: return out
        cursor.use { c ->
            val names = c.columnNames
            while (c.moveToNext()) {
                val map = HashMap<String, Any?>(names.size)
                for (i in names.indices) {
                    map[names[i]] = when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> c.getString(i)
                    }
                }
                out.add(RoRow(map))
            }
        }
        return out
    }

    private fun scalar(sql: String, args: Array<String?> = emptyArray()): Int =
        rawRows(sql, args).firstOrNull()?.int("c") ?: 0

    // ------------------------------------------------------------------ O(1) 首屏统计（meta_summary）

    private val summaryCache = java.util.concurrent.ConcurrentHashMap<String, Int>()

    @Volatile private var summaryAvailable: Boolean? = null

    private fun hasSummary(): Boolean {
        summaryAvailable?.let { return it }
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
            rawRows("SELECT name FROM sqlite_master WHERE type='table' AND name='meta_summary'").isNotEmpty()
        }.getOrDefault(false)
        summaryAvailable = ok
        return ok
    }

    /** O(1) 读取构建期写入的 meta_summary；旧镜像无该表时才回退 COUNT。 */
    fun summary(key: String): Int? {
        // 四方官方纯净镜像（1,282,859,008 B / e59aa813）knowledge 表实为 593,775 条，
        // 而镜像内只读 meta_summary.knowledge_total 仍保留旧口径；以实表 COUNT 为准校正该键。
        if (key == "knowledge_total") return knowledgeTotal()
        if (!hasSummary()) return null
        summaryCache[key]?.let { return it }
        val v = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
            rawRows("SELECT v FROM meta_summary WHERE k=?", arrayOf(key)).firstOrNull()?.int("v")
        }.getOrNull() ?: return null
        summaryCache[key] = v
        return v
    }

    // ------------------------------------------------------------------ 统计

    /** 知识总数始终以只读镜像 knowledge 表实数为准（593,775），杜绝旧元数据口径倒挂。 */
    /** 59.3 万行 COUNT(*) 结果进程内缓存：源码工程重写·批次A，禁止每次调用都全表重数。 */
    @Volatile private var knowledgeTotalCache: Int = -1

    fun knowledgeTotal(): Int {
        val cached = knowledgeTotalCache
        if (cached >= 0) return cached
        val counted = scalar("SELECT COUNT(*) c FROM knowledge")
        knowledgeTotalCache = counted
        return counted
    }

    fun knowledgeCount(library: KnowledgeLibrary): Int =
        summary("lib_${library.key}")
            ?: scalar("SELECT COUNT(*) c FROM knowledge WHERE library=?", arrayOf(library.key))

    fun knowledgeTrusted(library: KnowledgeLibrary): Int =
        summary("verified_${library.key}")
            ?: scalar("SELECT COUNT(*) c FROM knowledge WHERE library=? AND verified=1", arrayOf(library.key))

    fun knowledgeTiers(library: KnowledgeLibrary): Map<Int, Int> {
        if (hasSummary()) {
            return (1..4).associateWith { stage -> summary("tier_${library.key}_$stage") ?: 0 }
        }
        val counts = IntArray(4)
        rawRows(
            "SELECT stage, COUNT(*) c FROM knowledge WHERE library=? GROUP BY stage",
            arrayOf(library.key)
        ).forEach { row ->
            val stage = row.int("stage", 1).coerceIn(1, 4)
            counts[stage - 1] += row.int("c")
        }
        return (1..4).associateWith { counts[it - 1] }
    }

    fun knowledgeExists(library: KnowledgeLibrary, title: String): Boolean =
        scalar("SELECT COUNT(*) c FROM knowledge WHERE library=? AND title=?",
            arrayOf(library.key, title.take(120))) > 0

    // ------------------------------------------------------------------ 二元组倒排

    private fun queryTerms(q: String): List<String> {
        val out = LinkedHashSet<String>()
        val lower = q.lowercase()
        Regex("[a-z0-9][a-z0-9_+.#-]{1,24}").findAll(lower).forEach {
            val w = it.value.trim('.', '-', '_')
            if (w.length >= 2) out.add(w)
        }
        val cjk = lower.filter { it in '\u4e00'..'\u9fff' }
        if (cjk.length == 1) out.add(cjk)
        else if (cjk.length > 1) {
            for (i in 0 until cjk.length - 1) out.add(cjk.substring(i, i + 2))
        }
        return out.filter { it.isNotBlank() }.take(12)
    }

    private fun decodeIds(blob: ByteArray?): IntArray {
        if (blob == null || blob.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>(64)
        var i = 0
        var prev = 0
        while (i < blob.size) {
            var shift = 0
            var v = 0
            while (i < blob.size) {
                val b = blob[i++].toInt() and 0xFF
                v = v or ((b and 0x7F) shl shift)
                if (b and 0x80 == 0) break
                shift += 7
            }
            val id = if (prev == 0) v else prev + v
            prev = id
            out.add(id)
        }
        return out.toIntArray()
    }

    /** 二元组倒排召回：返回按命中词数排序的文档 id。 */
    private fun bigramIds(kind: Int, q: String, limit: Int): List<Int> {
        val terms = queryTerms(q)
        if (terms.isEmpty()) return emptyList()
        val ph = terms.joinToString(",") { "?" }
        val args = ArrayList<String?>(terms.size + 1)
        args.add(kind.toString())
        args.addAll(terms)
        val rows = rawRows(
            "SELECT postings FROM bigram WHERE kind=? AND term IN ($ph)", args.toTypedArray()
        )
        if (rows.isEmpty()) return emptyList()
        val hits = HashMap<Int, Int>(1024)
        for (row in rows) {
            for (id in decodeIds(row.bytes("postings"))) {
                hits[id] = (hits[id] ?: 0) + 1
            }
        }
        return hits.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    private fun ftsIds(table: String, field: String, q: String, limit: Int): List<Int> {
        if (!fts5Available()) return emptyList()
        val match = q.replace("\"", " ").trim().take(80)
        if (match.length < 3) return emptyList()
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
            rawRows(
                "SELECT rowid AS rid FROM $table WHERE $table MATCH ? ORDER BY bm25($table) LIMIT ?",
                arrayOf("\"$match\"", limit.toString())
            ).map { it.int("rid") }
        }.getOrDefault(emptyList())
    }

    private fun chunkedIds(ids: List<Int>, chunk: Int = 400): List<List<Int>> =
        if (ids.isEmpty()) emptyList() else ids.chunked(chunk)

    private fun placeholders(n: Int) = List(n) { "?" }.joinToString(",")

    // ------------------------------------------------------------------ 知识库只读

    private fun rowsToKnowledge(rows: List<RoRow>): List<KnowledgeEntry> = rows.mapNotNull { r ->
        val rawContent = unzlib(r.bytes("content"))
        val rawTitle = r.str("title")
        // 逐条修复保留：仅「完全无法辨认的纯乱码垃圾碎片」剔除，其余行都经 cleanText 修复
        if (DataSanitizer.isPureGarbage(rawContent) || DataSanitizer.isPureGarbage(rawTitle)) return@mapNotNull null
        val subTags = r.str("sub_tags").split(',').filter { it.isNotBlank() }
        val source = r.str("source")
        KnowledgeEntry(
            id = r.long("id"),
            library = KnowledgeLibrary.from(r.str("library")),
            title = DataSanitizer.cleanText(rawTitle),
            stage = KnowledgeStage.of(r.int("stage", 1)),
            tags = r.str("tags").split(',').filter { it.isNotBlank() },
            content = DataSanitizer.cleanText(rawContent, preserveCode = true),
            subTags = subTags,
            source = source,
            verified = r.bool("verified"),
            // 2.1.1 P0-4：非官方来源的高敏条目在读取时强制降级，绝不让 COIG 语料冒充权威已核验
            authorityChecked = AuthorityPolicy.normalizeAuthority(source, subTags, r.bool("authority_checked"))
        )
    }

    /**
     * 2.1.1 P0-4：严格可信计数。
     * 高敏子标签的条目只统计「官方白名单来源 + 已核验 + 已权威校验」，通用网文语料一律不计入。
     */
    fun knowledgeTrustedStrict(library: KnowledgeLibrary): Int {
        val sensitive = AuthorityPolicy.sensitiveTags.joinToString(" OR ") { "sub_tags LIKE '%$it%'" }
        val official = (AuthorityPolicy.officialDomains.map { "LOWER(source) LIKE '%$it%'" } +
            AuthorityPolicy.officialOrgs.map { "source LIKE '%$it%'" }).joinToString(" OR ")
        val corpus = AuthorityPolicy.nonAuthoritativeCorpus
            .joinToString(" OR ") { "UPPER(source) LIKE '%${it.uppercase()}%'" }
        val sql = "SELECT COUNT(*) c FROM knowledge WHERE library=? AND verified=1 AND authority_checked=1 " +
            "AND (NOT ($sensitive) OR (($official) AND NOT ($corpus)))"
        return rawRows(sql, arrayOf(library.key)).firstOrNull()?.int("c", 0) ?: 0
    }

    fun knowledgeGet(id: Long): KnowledgeEntry? {
        val rows = rawRows("SELECT * FROM knowledge WHERE id=?", arrayOf(id.toString()))
        return rowsToKnowledge(rows).firstOrNull()
    }

    fun knowledgeList(
        library: KnowledgeLibrary,
        stage: KnowledgeStage? = null,
        subTag: String? = null,
        limit: Int = 1500
    ): List<KnowledgeEntry> {
        val where = StringBuilder("library=?")
        val args = ArrayList<String?>(4).apply { add(library.key) }
        if (stage != null) {
            where.append(" AND stage=?")
            args.add(stage.index.toString())
        }
        if (!subTag.isNullOrBlank()) {
            where.append(" AND sub_tags LIKE ?")
            args.add("%$subTag%")
        }
        args.add(limit.toString())
        return rowsToKnowledge(
            rawRows("SELECT * FROM knowledge WHERE $where ORDER BY stage, id LIMIT ?", args.toTypedArray())
        )
    }

    fun knowledgeSearch(
        query: String,
        library: KnowledgeLibrary? = null,
        stage: KnowledgeStage? = null,
        limit: Int = 8,
        subTag: String? = null
    ): List<KnowledgeEntry> {
        val started = System.nanoTime()
        val q = query.trim()
        val filter = ArrayList<String>()
        val filterArgs = ArrayList<String?>()
        if (library != null) {
            filter.add("k.library=?")
            filterArgs.add(library.key)
        }
        if (stage != null) {
            filter.add("k.stage=?")
            filterArgs.add(stage.index.toString())
        }
        if (!subTag.isNullOrBlank()) {
            filter.add("k.sub_tags LIKE ?")
            filterArgs.add("%$subTag%")
        }
        val filterSql = if (filter.isEmpty()) "" else " AND " + filter.joinToString(" AND ")

        val candidateIds = LinkedHashSet<Int>()
        // 0) 规范别名表：修复“牛顿第二定律 / Python 列表 / TCP 三次握手”等索引盲区
        if (q.isNotBlank()) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                rawRows(
                    "SELECT knowledge_id AS id FROM knowledge_alias WHERE ? LIKE '%' || alias || '%' " +
                        "ORDER BY LENGTH(alias) DESC LIMIT ?",
                    arrayOf(q, (limit * 4).toString())
                )
            }.getOrDefault(emptyList()).forEach { candidateIds.add(it.int("id")) }
        }
        // 1) FTS5 trigram 精召回（本机 SQLite 未带 FTS5 时跳过，直接走二元组倒排）
        if (fts5Available() && q.length >= 3) {
            val match = q.replace("\"", " ").trim().take(80)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                rawRows(
                    "SELECT k.id AS id FROM knowledge_fts JOIN knowledge k ON k.id=knowledge_fts.rowid " +
                        "WHERE knowledge_fts MATCH ?$filterSql ORDER BY bm25(knowledge_fts) LIMIT ?",
                    (listOf("\"$match\"") + filterArgs + (limit * 10).toString()).toTypedArray()
                )
            }.getOrDefault(emptyList()).forEach { candidateIds.add(it.int("id")) }
        }
        // 2) 二元组倒排（短查询 / FTS 不足）
        if (candidateIds.size < limit * 4) {
            val ids = bigramIds(1, q, 400)
            if (ids.isNotEmpty()) {
                val map = HashMap<Int, RoRow>(ids.size)
                for (chunk in chunkedIds(ids)) {
                    val sql = "SELECT * FROM knowledge WHERE id IN (${placeholders(chunk.size)})"
                    rawRows(sql, chunk.map { it.toString() }.toTypedArray()).forEach {
                        map[it.int("id")] = it
                    }
                }
                for (id in ids) {
                    val row = map[id] ?: continue
                    if (library != null && row.str("library") != library.key) continue
                    if (stage != null && row.int("stage") != stage.index) continue
                    if (!subTag.isNullOrBlank() && !row.str("sub_tags").contains(subTag)) continue
                    candidateIds.add(id)
                    if (candidateIds.size >= limit * 20) break
                }
            }
        }
        // 3) LIKE 兜底（标题/子标签）
        if (candidateIds.isEmpty()) {
            val where = if (filter.isEmpty()) "" else " WHERE " + filter.joinToString(" AND ")
            val sql = "SELECT k.* FROM knowledge k$where " +
                (if (filter.isEmpty()) "WHERE" else "AND") + " (k.title LIKE ? OR k.sub_tags LIKE ?) ORDER BY k.stage, k.id LIMIT ?"
            val args = (filterArgs + listOf("%$q%", "%$q%", (limit * 10).toString())).toTypedArray()
            rawRows(sql, args).forEach { candidateIds.add(it.int("id")) }
        }

        val scored = ArrayList<KnowledgeEntry>(candidateIds.size)
        val ids = candidateIds.toList()
        for (chunk in chunkedIds(ids)) {
            val sql = "SELECT * FROM knowledge WHERE id IN (${placeholders(chunk.size)})"
            rowsToKnowledge(rawRows(sql, chunk.map { it.toString() }.toTypedArray())).forEach { entry ->
                if (library != null && entry.library != library) return@forEach
                if (stage != null && entry.stage != stage) return@forEach
                if (!subTag.isNullOrBlank() && entry.subTags.none { it.contains(subTag) }) return@forEach
                val raw = TextTokens.score(q, entry.title, entry.tags + entry.subTags, entry.content)
                val qNorm = q.trim().lowercase()
                val tNorm = entry.title.trim().lowercase()
                var sc = if (raw > 0.0) raw else 0.5
                // 精确/包含标题加权：避免“牛顿第二定律”被自动纠错噪声条目压过
                if (tNorm.isNotEmpty() && (tNorm == qNorm || (tNorm.length >= 2 && qNorm.contains(tNorm)))) sc += 8.0
                else if (tNorm.isNotEmpty() && (qNorm.contains(tNorm) || tNorm.startsWith(qNorm))) sc += 4.0
                // 噪声标题降权：自动纠错/模板类标题不得压过规范条目
                if (entry.title.contains("对文本错误进行纠正") || entry.title.contains("歌词生成") || entry.title.contains("商品文案")) {
                    sc *= 0.4
                }
                // 模板占位符行降权：不让脏语料压过规范条目
                sc *= DataSanitizer.qualityFactor(entry.content)
                scored.add(entry.copy(score = sc))
            }
        }
        lastSearchMs = (System.nanoTime() - started) / 1_000_000
        return scored.sortedByDescending { it.score }.take(limit)
    }

    // ------------------------------------------------------------------ 对话百科

    fun chatbookCount(): Int =
        summary("chatbook_total") ?: scalar("SELECT COUNT(*) c FROM chatbook")

    fun chatbookAsk(question: String, limit: Int = 3): List<Pair<String, String>> {
        val started = System.nanoTime()
        val terms = queryTerms(question)
        if (terms.isEmpty()) return emptyList()
        val ids = ArrayList<Int>()
        // FTS5 trigram 先召回（本机 SQLite 未带 FTS5 时跳过，走预编译二元组倒排）
        if (fts5Available() && question.trim().length >= 3) {
            val match = question.trim().replace("\"", " ").take(80)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                rawRows(
                    "SELECT rowid AS rid FROM chatbook_fts WHERE chatbook_fts MATCH ? " +
                        "ORDER BY bm25(chatbook_fts) LIMIT 300",
                    arrayOf("\"$match\"")
                ).forEach { ids.add(it.int("rid")) }
            }
        }
        if (ids.size < 50) {
            for (id in bigramIds(2, question, 300)) if (!ids.contains(id)) ids.add(id)
        }
        if (ids.isEmpty()) {
            val like = "%${terms.maxByOrNull { it.length } ?: question.take(2)}%"
            rawRows("SELECT id FROM chatbook WHERE question LIKE ? LIMIT 200", arrayOf(like))
                .forEach { ids.add(it.int("id")) }
        }
        val scored = ArrayList<Pair<Pair<String, String>, Double>>()
        for (chunk in chunkedIds(ids.take(400))) {
            val sql = "SELECT id, question, answer FROM chatbook WHERE id IN (${placeholders(chunk.size)})"
            for (row in rawRows(sql, chunk.map { it.toString() }.toTypedArray())) {
                val rawAnswer = unzlib(row.bytes("answer"))
                val rawQuestion = row.str("question")
                if (DataSanitizer.isPureGarbage(rawAnswer) || DataSanitizer.isPureGarbage(rawQuestion)) continue
                val q = DataSanitizer.cleanText(rawQuestion)
                val a = DataSanitizer.cleanText(rawAnswer, preserveCode = true)
                if (q.isBlank() || a.isBlank()) continue
                val hit = terms.count { q.contains(it, ignoreCase = true) }
                if (hit == 0) continue
                val coverage = hit.toDouble() / terms.size
                val penalty = 1.0 + kotlin.math.ln(1.0 + q.length / 40.0)
                val score = coverage * coverage / penalty * DataSanitizer.qualityFactor(a)
                if (score >= 0.12) scored.add((q to a) to score)
            }
        }
        lastSearchMs = (System.nanoTime() - started) / 1_000_000
        return scored.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    // ------------------------------------------------------------------ 技能卡（9,581）

    fun skillsCount(): Int =
        summary("skills_total") ?: scalar("SELECT COUNT(*) c FROM skills")

    private fun rowsToSkill(row: RoRow): DexEntry = DexEntry(
        id = row.long("id"),
        name = DataSanitizer.cleanText(row.str("name")),
        desc = DataSanitizer.cleanText(row.str("summary")),
        cat = row.str("cat"),
        src = row.str("src"),
        url = row.str("url"),
        body = DataSanitizer.cleanText(unzlib(row.bytes("body")), preserveCode = true),
        risk = row.str("risk").ifBlank { "safe" },
        hits = row.str("hits").split("、").filter { it.isNotBlank() }
    )

    fun skillsStats(): DexStats {
        val total = skillsCount()
        return DexStats(
            total = total,
            domains = summary("skills_domains") ?: 0,
            blocked = 0,
            warned = 0,
            costMs = 0L,
            fts5 = fts5Available(),
            ftsRows = total
        )
    }

    fun skillsDomains(): List<Pair<String, Int>> = rawRows(
        "SELECT cat, COUNT(*) c FROM skills GROUP BY cat ORDER BY c DESC"
    ).map { it.str("cat") to it.int("c") }

    fun skillsDetail(id: Long): DexEntry? =
        rawRows("SELECT * FROM skills WHERE id=?", arrayOf(id.toString())).firstOrNull()?.let { rowsToSkill(it) }

    fun skillsSearch(query: String, domain: String? = null, limit: Int = 40): List<DexEntry> {
        val started = System.nanoTime()
        val q = query.trim()
        if (q.isEmpty()) {
            val sql = if (domain.isNullOrBlank())
                "SELECT * FROM skills ORDER BY id ASC LIMIT ?"
            else
                "SELECT * FROM skills WHERE cat=? ORDER BY id ASC LIMIT ?"
            val args = if (domain.isNullOrBlank()) arrayOf<String?>(limit.toString())
            else arrayOf<String?>(domain, limit.toString())
            lastSearchMs = (System.nanoTime() - started) / 1_000_000
            return rawRows(sql, args).map { rowsToSkill(it) }
        }
        val ids = LinkedHashSet<Int>()
        if (q.length >= 3) {
            for (id in ftsIds("skills_fts", "name", q, limit * 3)) ids.add(id)
        }
        if (ids.size < limit) {
            for (id in bigramIds(3, q, limit * 4)) ids.add(id)
        }
        if (ids.isEmpty()) {
            rawRows(
                "SELECT id FROM skills WHERE name LIKE ? OR summary LIKE ? LIMIT ?",
                arrayOf("%$q%", "%$q%", (limit * 3).toString())
            ).forEach { ids.add(it.int("id")) }
        }
        val out = ArrayList<DexEntry>()
        val idList = ids.toList()
        for (chunk in chunkedIds(idList, 300)) {
            val sql = "SELECT * FROM skills WHERE id IN (${placeholders(chunk.size)})" +
                (if (domain.isNullOrBlank()) "" else " AND cat=?")
            val args = (chunk.map { it.toString() } + if (domain.isNullOrBlank()) emptyList() else listOf(domain))
            rawRows(sql, args.toTypedArray()).forEach { out.add(rowsToSkill(it)) }
        }
        // 保持 id 集合顺序并按文本相关度重排；纯乱码碎片直接剔除
        val order = idList.withIndex().associate { it.value to it.index }
        lastSearchMs = (System.nanoTime() - started) / 1_000_000
        return out.filter { DataSanitizer.qualityFactor(it.name + it.desc + it.body) > 0.0 }
            .sortedWith(
            compareByDescending<DexEntry> { TextTokens.score(q, it.name, listOf(it.cat), it.body.take(600)) }
                .thenBy { order[it.id.toInt()] ?: Int.MAX_VALUE }
        ).take(limit)
    }

    // ------------------------------------------------------------------ 职业卡（14,640）

    fun careerCount(): Int =
        summary("career_total") ?: scalar("SELECT COUNT(*) c FROM career_cards")
    fun careerKindCount(kind: String): Int =
        summary("career_$kind")
            ?: scalar("SELECT COUNT(*) c FROM career_cards WHERE kind=?", arrayOf(kind))

    fun careerKinds(): List<Pair<String, Int>> = rawRows(
        "SELECT kind, COUNT(*) c FROM career_cards GROUP BY kind ORDER BY c DESC"
    ).map { it.str("kind") to it.int("c") }

    fun careerIndustries(): List<Pair<String, Int>> = rawRows(
        "SELECT industry, COUNT(*) c FROM career_cards GROUP BY industry ORDER BY c DESC"
    ).map { it.str("industry") to it.int("c") }

    private fun rowsToCareer(r: RoRow): CareerCard = CareerCard(
        id = r.long("id"),
        kind = r.str("kind"),
        name = r.str("name"),
        industry = r.str("industry"),
        position = r.str("position"),
        scenario = r.str("scenario"),
        goal = r.str("goal"),
        keywords = r.str("keywords").split(',').filter { it.isNotBlank() },
        sop = DataSanitizer.cleanText(unzlib(r.bytes("sop"))),
        script = DataSanitizer.cleanText(unzlib(r.bytes("script")), preserveCode = true),
        steps = unzlib(r.bytes("steps")),
        source = r.str("source")
    )

    fun careerDetail(id: Long): CareerCard? =
        rawRows("SELECT * FROM career_cards WHERE id=?", arrayOf(id.toString())).firstOrNull()?.let { rowsToCareer(it) }

    fun careerSearch(
        query: String,
        kind: String? = null,
        industry: String? = null,
        limit: Int = 30
    ): List<CareerCard> {
        val started = System.nanoTime()
        val q = query.trim()
        val ids = LinkedHashSet<Int>()
        if (q.isBlank()) {
            val where = ArrayList<String>()
            val args = ArrayList<String?>()
            if (!kind.isNullOrBlank()) { where.add("kind=?"); args.add(kind) }
            if (!industry.isNullOrBlank()) { where.add("industry=?"); args.add(industry) }
            val whereSql = if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")
            args.add(limit.toString())
            lastSearchMs = (System.nanoTime() - started) / 1_000_000
            return rawRows("SELECT * FROM career_cards$whereSql ORDER BY id LIMIT ?", args.toTypedArray())
                .map { rowsToCareer(it) }
        }
        if (q.length >= 3) for (id in ftsIds("career_fts", "name", q, limit * 4)) ids.add(id)
        if (ids.size < limit) for (id in bigramIds(4, q, limit * 6)) ids.add(id)
        if (ids.isEmpty()) {
            rawRows(
                "SELECT id FROM career_cards WHERE name LIKE ? OR keywords LIKE ? OR goal LIKE ? LIMIT ?",
                arrayOf("%$q%", "%$q%", "%$q%", (limit * 4).toString())
            ).forEach { ids.add(it.int("id")) }
        }
        val out = ArrayList<CareerCard>()
        for (chunk in chunkedIds(ids.toList(), 300)) {
            val sql = "SELECT * FROM career_cards WHERE id IN (${placeholders(chunk.size)})"
            for (r in rawRows(sql, chunk.map { it.toString() }.toTypedArray())) {
                val card = rowsToCareer(r)
                if (!kind.isNullOrBlank() && card.kind != kind) continue
                if (!industry.isNullOrBlank() && card.industry != industry) continue
                if (DataSanitizer.isPureGarbage(r.str("name")) || DataSanitizer.isPureGarbage(card.sop)) continue
                out.add(card)
            }
        }
        lastSearchMs = (System.nanoTime() - started) / 1_000_000
        return out.sortedByDescending {
            TextTokens.score(q, it.name, it.keywords + listOf(it.industry, it.position, it.scenario), it.goal + it.sop.take(300))
        }.take(limit)
    }

    companion object {
        private const val TAG = "SystemMirror"
        const val LIB_NAME = "libshadow_system_ro.so"

        @Volatile
        private var cached: SystemMirror? = null

        /** 最近一次镜像完整性校验失败原因；null 表示通过或尚未校验。 */
        @Volatile
        var lastIntegrityError: String? = null
            private set

        /** 最近一次只读镜像检索耗时（毫秒），供【开发者诊断】展示，真实测量不做假数。 */
        @Volatile
        var lastQueryMs: Long = 0L
            internal set

        /** 升级后强制丢弃进程内镜像句柄，下次 open 重新挂载并按 manifest 强校验。 */
        @Synchronized
        fun invalidateCache() {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                cached?.db?.close()
            }
            cached = null
            lastIntegrityError = null
        }

        private const val MARKER_FILE = "mirror_integrity.marker"

        /** 全量哈希通过后的持久化标记：绑定版本号、镜像路径、字节数与清单摘要，升级/换路径自动失效。 */
        private data class MirrorMarker(
            val versionCode: Int,
            val path: String,
            val length: Long,
            val bytes: Long,
            val sha256: String
        )

        private fun markerFile(context: Context) = File(context.filesDir, MARKER_FILE)

        private fun readMarker(context: Context): MirrorMarker? = try {
            val f = markerFile(context)
            if (!f.isFile) null else {
                val json = JSONObject(f.readText(Charsets.UTF_8))
                MirrorMarker(
                    versionCode = json.optInt("versionCode", 0),
                    path = json.optString("path", ""),
                    length = json.optLong("length", 0L),
                    bytes = json.optLong("bytes", 0L),
                    sha256 = json.optString("sha256", "").trim().lowercase()
                )
            }
        } catch (t: Throwable) {
            null
        }

        private fun markerMatches(
            marker: MirrorMarker?,
            file: File,
            expected: MirrorExpectation
        ): Boolean = marker != null &&
            marker.versionCode == com.shadow.allthings.data.DataEnv.versionCode &&
            marker.path == file.absolutePath &&
            marker.length == file.length() &&
            marker.bytes == expected.bytes &&
            marker.sha256.equals(expected.sha256, ignoreCase = true)

        private fun writeMarker(context: Context, file: File, expected: MirrorExpectation) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                val json = JSONObject()
                    .put("versionCode", com.shadow.allthings.data.DataEnv.versionCode)
                    .put("path", file.absolutePath)
                    .put("length", file.length())
                    .put("bytes", expected.bytes)
                    .put("sha256", expected.sha256)
                markerFile(context).writeText(json.toString(), Charsets.UTF_8)
            }
        }

        /** 版本升级或缓存失效时清除全量校验标记，下次启动重新执行一次全量 SHA-256。 */
        fun clearMarker(context: Context) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                val f = markerFile(context)
                if (f.exists()) f.delete()
            }
        }

        /** 后台低优先级校验是否进行中（供诊断展示，绝不阻塞首帧）。 */
        @Volatile
        var verificationPending: Boolean = false
            private set

        /** 单线程最低优先级线程池：1.16GB 全量哈希只在这里跑，和 UI/重算力池物理隔离。 */
        private val lowPriority: java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "shadow-mirror-verify").apply {
                    priority = Thread.MIN_PRIORITY
                    isDaemon = true
                }
            }

        /** 升级/首次安装后调用：把 1.16GB 镜像校验丢进后台低优先级线程池，首帧零阻塞。 */
        fun scheduleBackgroundVerify(context: Context) {
            val expected = readExpectation(context) ?: return
            val dir = context.applicationInfo.nativeLibraryDir
            val file = listOf(File(dir, LIB_NAME), File(context.filesDir, LIB_NAME))
                .firstOrNull { it.isFile } ?: return
            scheduleBackgroundVerify(context, file, expected)
        }

        private fun scheduleBackgroundVerify(context: Context, file: File, expected: MirrorExpectation) {
            if (verificationPending) return
            verificationPending = true
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                lowPriority.execute {
                    try {
                        val actual = sha256(file)
                        if (actual.equals(expected.sha256, ignoreCase = true)) {
                            writeMarker(context, file, expected)
                            Log.i(TAG, "系统镜像后台全量校验通过：${file.absolutePath}")
                        } else {
                            // 校验失败：立即断开已挂载句柄并记录错误（错误信息在 invalidateCache 之后写入）
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                                cached?.db?.close()
                            }
                            cached = null
                            lastIntegrityError = "镜像 SHA-256 不符：actual=$actual expected=${expected.sha256}"
                            ErrorCenter.recordMessage(TAG, "镜像完整性校验", lastIntegrityError!!, file.absolutePath)
                            Log.w(TAG, lastIntegrityError!!)
                        }
                    } catch (t: Throwable) {
                        lastIntegrityError = "镜像后台校验异常：${t.javaClass.simpleName}: ${t.message}"
                        ErrorCenter.record(TAG, "镜像后台校验", t)
                    } finally {
                        verificationPending = false
                    }
                }
            }
        }

        private data class MirrorExpectation(val bytes: Long, val sha256: String)

        private fun readExpectation(context: Context): MirrorExpectation? = try {
            val raw = context.assets.open("system_mirror_manifest.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(raw)
            val bytes = json.optLong("bytes", 0L)
            val sha = json.optString("sha256", "").trim().lowercase()
            if (bytes > 0L && sha.length == 64) MirrorExpectation(bytes, sha) else null
        } catch (t: Throwable) {
            ErrorCenter.record("SystemMirror", "读取镜像校验清单", t)
            Log.w(TAG, "读取镜像校验清单失败", t)
            null
        }

        /** 流式计算文件 SHA-256，避免把 1.16 GB 镜像一次性读进内存。 */
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered(1024 * 1024).use { input ->
                val buf = ByteArray(1024 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** 安装期由系统解压到 nativeLibraryDir：0 拷贝直接只读挂载。 */
        fun open(context: Context): SystemMirror? {
            cached?.let { if (it.db.isOpen) return it }
            synchronized(this) {
                cached?.let { if (it.db.isOpen) return it }
                val expected = readExpectation(context)
                if (expected == null) {
                    lastIntegrityError = "镜像校验清单缺失或格式非法，拒绝打开只读镜像"
                    ErrorCenter.recordMessage(TAG, "镜像完整性校验", lastIntegrityError!!)
                    return null
                }
                val dir = context.applicationInfo.nativeLibraryDir
                val candidates = listOf(
                    File(dir, LIB_NAME),
                    File(context.filesDir, LIB_NAME)
                )
                for (file in candidates) {
                    if (!file.isFile) continue
                    if (file.length() != expected.bytes) {
                        lastIntegrityError = "镜像字节数不符：actual=${file.length()} expected=${expected.bytes}"
                        ErrorCenter.recordMessage(TAG, "镜像完整性校验", lastIntegrityError!!, file.absolutePath)
                        Log.w(TAG, lastIntegrityError!!)
                        continue
                    }
                    // 首次安装/版本升级/镜像路径变化时不再在主链路做 1.16GB 全量 SHA-256，
                    // 改为后台低优先级线程池校验（首帧零阻塞）；命中标记则毫秒级直挂。
                    val trustedByMarker = markerMatches(readMarker(context), file, expected)
                    val opened = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                        SQLiteDatabase.openDatabase(
                            file.absolutePath, null,
                            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                        )
                    }.onFailure { Log.w(TAG, "只读镜像打开失败：${file.absolutePath}", it) }.getOrNull()
                    if (opened != null) {
                        if (!trustedByMarker) scheduleBackgroundVerify(context, file, expected)
                        lastIntegrityError = null
                        cached = SystemMirror(opened, file.absolutePath)
                        if (trustedByMarker) {
                            Log.i(TAG, "系统镜像校验标记命中，快速直挂：${file.absolutePath}（${file.length() / 1048576} MB）")
                        } else {
                            Log.i(TAG, "系统镜像已直挂，全量 SHA-256 校验转入后台低优先级线程：${file.absolutePath}（${file.length() / 1048576} MB）")
                        }
                        return cached
                    }
                }
                if (lastIntegrityError == null) {
                    lastIntegrityError = "只读镜像文件不存在或无法打开"
                    ErrorCenter.recordMessage(TAG, "镜像完整性校验", lastIntegrityError!!)
                }
                return null
            }
        }

        fun unzlib(bytes: ByteArray?): String {
            if (bytes == null || bytes.isEmpty()) return ""
            return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                val inflater = Inflater()
                try {
                    inflater.setInput(bytes)
                    val out = ByteArrayOutputStream(bytes.size * 3 + 32)
                    val buf = ByteArray(8192)
                    while (!inflater.finished()) {
                        val n = inflater.inflate(buf)
                        if (n > 0) out.write(buf, 0, n)
                        else if (inflater.needsInput() || inflater.needsDictionary()) break
                    }
                    out.toString("UTF-8")
                } finally {
                    inflater.end()
                }
            }.getOrDefault("")
        }

        fun parseSteps(json: String): List<ActionStep> {
            return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") {
                val arr = org.json.JSONArray(json)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val type = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SystemMirror") { ActionType.valueOf(o.optString("type")) }
                        .getOrDefault(ActionType.CHAT)
                    ActionStep(
                        type = type,
                        target = o.optString("target"),
                        value = o.optString("value"),
                        x = o.optInt("x"),
                        y = o.optInt("y"),
                        durationMs = o.optLong("duration"),
                        expect = o.optString("expect")
                    )
                }
            }.getOrDefault(emptyList())
        }
    }
}
