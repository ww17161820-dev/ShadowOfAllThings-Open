package com.shadow.allthings.data

import android.content.Context
import android.util.Log
import com.shadow.allthings.security.SkillScanner
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import kotlin.math.ln

/** 全网技能库条目。 */
data class DexEntry(
    val id: Long,
    val name: String,
    val desc: String,
    val cat: String,
    val src: String,
    val url: String,
    val body: String,
    val risk: String,
    val hits: List<String>
) {
    val blocked: Boolean get() = risk == "block"
    val warned: Boolean get() = risk == "warn"
    val sourceLabel: String
        get() = when (src) {
            "sickn33" -> "sickn33 标准 SKILL.md"
            "openclaw" -> "OpenClaw 社区技能"
            "android" -> "Google 官方 Android 技能"
            "mcp" -> "官方 MCP Server"
            "mcp-ref" -> "MCP 官方参考实现"
            else -> src
        }
}

data class DexStats(
    val total: Int = 0,
    val domains: Int = 0,
    val blocked: Int = 0,
    val warned: Int = 0,
    val costMs: Long = 0L,
    val fts5: Boolean = false,
    val ftsRows: Int = 0
)

/**
 * 全量技能库：内置 9,000+ 条来自四大开源仓库的真实技能条目。
 *
 * 检索 = 自建 BM25 倒排（latin 词 + 中文二元切分，任何 SQLite 都能跑）
 *      + FTS5 trigram（引擎支持时补充 3 字以上子串命中，后台增量灌入）。
 * 导入 = 后台线程流式解压 gzip JSONL → SkillScanner 扫描 → 单事务批量写入。
 */
class SkillDex(private val db: ShadowDb, private val context: Context) {

    /**
     * 技能战绩排序信号（依赖倒置）：由装配层注入，data 层不反向依赖全局装配单例。
     * 为 null 表示未启用战绩排序。
     */
    interface DexRankSignal {
        /** 是否已有任何战绩数据。 */
        fun isEmpty(): Boolean
        /** 返回该技能的历史胜率分；无战绩返回 0.0。 */
        fun score(name: String): Double
    }

    @Volatile
    var rankSignal: DexRankSignal? = null

    companion object {
        private const val TAG = "SkillDex"
        // 注意：扩展名不能叫 .gz —— AGP 打包时会自动解压 gz 资产，运行时就找不到同名文件了
        private const val ASSET = "skills/catalog.pack"
        private const val ASSET_COUNT = "skills/catalog.count"
        private const val VERSION = "1"
        private const val TERM_CAP = 24
        private const val K1 = 1.2

        private val STOP = setOf(
            "the", "and", "for", "with", "you", "your", "this", "that", "use", "using",
            "are", "can", "how", "what", "when", "from", "into", "not", "all", "any",
            "its", "has", "have", "will", "may", "more", "than", "then", "also", "about",
            "their", "them", "get", "set", "out", "one", "two", "via", "per", "skill", "skills"
        )
    }

    @Volatile var lastImportMs: Long = 0L
        private set
    @Volatile var lastSearchMs: Long = 0L
        private set
    @Volatile var ftsRows: Int = 0
        private set

    private val mirror: SystemMirror? by lazy { SystemMirror.open(context) }

    val ftsReady: Boolean get() = mirror != null || db.fts5Ready

    fun total(): Int = mirror?.skillsCount() ?: db.count("skilldex")

    fun isImported(): Boolean {
        if (mirror != null) return true
        return db.rows("SELECT v FROM skillmeta WHERE k='dex.version'").firstOrNull()?.str("v") == VERSION &&
            total() > 0
    }

    fun stats(): DexStats {
        mirror?.let { return it.skillsStats() }
        val row = db.rows(
            "SELECT COUNT(*) c, COUNT(DISTINCT cat) d, " +
                "SUM(CASE WHEN risk='block' THEN 1 ELSE 0 END) b, " +
                "SUM(CASE WHEN risk='warn' THEN 1 ELSE 0 END) w FROM skilldex"
        ).firstOrNull()
        return DexStats(
            total = row?.int("c") ?: 0,
            domains = row?.int("d") ?: 0,
            blocked = row?.int("b") ?: 0,
            warned = row?.int("w") ?: 0,
            costMs = lastImportMs,
            fts5 = ftsReady,
            ftsRows = ftsRows
        )
    }

    fun domains(): List<Pair<String, Int>> = mirror?.skillsDomains() ?: db.rows(
        "SELECT cat, COUNT(*) c FROM skilldex GROUP BY cat ORDER BY c DESC"
    ).map { it.str("cat") to it.int("c") }

    // ------------------------------------------------------------------ 检索

    /** 大白话检索。[query] 为空时按领域浏览。 */
    fun search(query: String, domain: String? = null, limit: Int = 40): List<DexEntry> {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("skill_exec")) return emptyList()
        mirror?.let {
            val res = it.skillsSearch(query, domain, limit)
            lastSearchMs = it.lastSearchMs
            val merged = (res + localWebSkills(query, domain, limit)).distinctBy { it.id }.take(limit)
            return rankWithTournament(merged, query)
        }
        val started = System.nanoTime()
        val q = query.trim()
        val result = if (q.isEmpty()) browse(domain, limit) else ranked(q, domain, limit)
        lastSearchMs = (System.nanoTime() - started) / 1_000_000
        return rankWithTournament(result, q)
    }

    /** 运行期联网补给写入加密用户库；镜像检索时与本地新技能合并。 */
    fun importWeb(items: List<FetchedSkill>): Int {
        var n = 0
        for (item in items) {
            if (item.url.isBlank() || item.body.isBlank()) continue
            // 统一入库闸门：技能卡类只保留通过 StoragePolicy 裁决的干货，其余用完即焚
            if (com.shadow.allthings.core.StoragePolicy.decide(
                    com.shadow.allthings.core.StoreKind.SKILL, item.body
                ) != com.shadow.allthings.core.StoreDecision.STORE
            ) continue
            val id = 900_000L + ((item.url.hashCode() * 31 + item.name.hashCode()).toLong() and 0xFFFFFL)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillDex") {
                db.exec(
                    "INSERT OR REPLACE INTO skilldex(id,name,summary,cat,src,url,body,risk,hits,len) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    arrayOf(
                        id.toString(), item.name.take(120), item.summary.take(200), "联网补充",
                        item.source, item.url, item.body.take(1200), "ok", "[]", item.body.length.toString()
                    )
                )
                n++
            }
        }
        return n
    }

    private fun localWebSkills(query: String, domain: String?, limit: Int): List<DexEntry> {
        val q = query.trim()
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillDex") {
            val rows = if (q.isBlank()) {
                db.rows(
                    "SELECT * FROM skilldex WHERE src IN ('github','clawhub','mcp') ORDER BY id DESC LIMIT ?",
                    arrayOf(limit.toString())
                )
            } else {
                val like = "%$q%"
                db.rows(
                    "SELECT * FROM skilldex WHERE src IN ('github','clawhub','mcp') AND (name LIKE ? OR summary LIKE ? OR body LIKE ?) LIMIT ?",
                    arrayOf(like, like, like, limit.toString())
                )
            }
            rows.map { it.toDex() }
        }.getOrDefault(emptyList())
    }

    /** 真实战绩接入技能库排序：同等相关度下，胜率高的技能优先（战绩来自装配层注入的信号）。 */
    private fun rankWithTournament(list: List<DexEntry>, q: String): List<DexEntry> {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("skill_tournament")) return list
        val signal = rankSignal ?: return list
        if (com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillDex") { signal.isEmpty() }.getOrDefault(true)) return list
        return list.sortedWith(
            compareByDescending<DexEntry> { e ->
                val base = if (q.isBlank()) 0.0 else TextTokens.score(q, e.name, listOf(e.cat), e.body.take(600))
                base + com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillDex") { signal.score(e.name) }.getOrDefault(0.0) * 0.25
            }.thenBy { it.id }
        )
    }

    private fun browse(domain: String?, limit: Int): List<DexEntry> {
        val sql = if (domain.isNullOrBlank())
            "SELECT * FROM skilldex ORDER BY uses DESC, id ASC LIMIT ?"
        else
            "SELECT * FROM skilldex WHERE cat=? ORDER BY uses DESC, id ASC LIMIT ?"
        val args = if (domain.isNullOrBlank()) arrayOf<String?>(limit.toString())
        else arrayOf<String?>(domain, limit.toString())
        return db.rows(sql, args).map { it.toDex() }
    }

    private fun ranked(q: String, domain: String?, limit: Int): List<DexEntry> {
        val ordered = LinkedHashSet<Long>()
        // 1) FTS5 trigram：3 字以上子串命中
        if (ftsReady && q.length >= 3) {
            val match = q.replace("\"", " ").trim()
            val ftsIds = db.rows(
                "SELECT rowid AS rid FROM skillfts WHERE skillfts MATCH ? ORDER BY bm25(skillfts) LIMIT ?",
                arrayOf("\"$match\"", (limit * 2).toString())
            ).map { it.long("rid") }
            ordered.addAll(ftsIds.filter { it > 0 })
        }
        // 2) BM25 倒排
        val terms = queryTerms(q)
        if (terms.isNotEmpty()) {
            val ph = terms.joinToString(",") { "?" }
            val termArgs = ArrayList<String?>(terms.size)
            termArgs.addAll(terms)
            val dfRows = db.rows(
                "SELECT term, COUNT(*) c FROM skillterm WHERE term IN ($ph) GROUP BY term",
                termArgs.toTypedArray()
            )
            val df = dfRows.associate { it.str("term") to it.int("c") }
            val n = total().coerceAtLeast(1)
            val args = ArrayList<String?>(terms.size + 1)
            args.addAll(terms)
            val filter = if (domain.isNullOrBlank()) "" else " AND d.cat=?"
            if (filter.isNotEmpty()) args.add(domain)
            val postings = db.rows(
                "SELECT p.term, p.sid, p.w FROM skillterm p JOIN skilldex d ON d.id=p.sid " +
                    "WHERE p.term IN ($ph)$filter",
                args.toTypedArray()
            )
            val scores = HashMap<Long, Double>(512)
            for (row in postings) {
                val sid = row.long("sid")
                val w = row.int("w").coerceAtLeast(1).toDouble()
                val term = row.str("term")
                val freq = (df[term] ?: 1).toDouble()
                val idf = ln(1.0 + (n - freq + 0.5) / (freq + 0.5))
                val tf = w * (K1 + 1) / (w + K1)
                scores[sid] = (scores[sid] ?: 0.0) + idf * tf
            }
            scores.entries.sortedByDescending { it.value }.take(limit * 2)
                .forEach { ordered.add(it.key) }
        }
        if (ordered.isEmpty()) return likeFallback(q, domain, limit)
        val ids = ordered.take(limit * 3)
        val ph = ids.joinToString(",") { "?" }
        val args = ids.map { it.toString() as String? }.toTypedArray()
        val map = db.rows("SELECT * FROM skilldex WHERE id IN ($ph)", args)
            .associateBy { it.long("id") }
        return ids.mapNotNull { map[it]?.toDex() }.take(limit)
    }

    private fun likeFallback(q: String, domain: String?, limit: Int): List<DexEntry> {
        // 整句 LIKE 命中率为零是中文检索的最大坑：降级成逐词 LIKE 取并集
        val terms = queryTerms(q).ifEmpty { listOf(q) }
        val out = LinkedHashMap<Long, DexEntry>()
        for (term in listOf(q) + terms) {
            if (out.size >= limit) break
            val like = "%$term%"
            val sql = if (domain.isNullOrBlank())
                "SELECT * FROM skilldex WHERE (name LIKE ? OR summary LIKE ?) ORDER BY length(name) LIMIT ?"
            else
                "SELECT * FROM skilldex WHERE (name LIKE ? OR summary LIKE ?) AND cat=? ORDER BY length(name) LIMIT ?"
            val args = if (domain.isNullOrBlank()) arrayOf<String?>(like, like, limit.toString())
            else arrayOf<String?>(like, like, domain, limit.toString())
            for (row in db.rows(sql, args)) {
                val entry = row.toDex()
                if (!out.containsKey(entry.id)) out[entry.id] = entry
            }
        }
        return out.values.take(limit)
    }

    fun detail(id: Long): DexEntry? =
        mirror?.skillsDetail(id)
            ?: db.rows("SELECT * FROM skilldex WHERE id=?", arrayOf(id.toString())).firstOrNull()?.toDex()

    fun markUse(id: Long) {
        if (mirror != null) return
        db.exec("UPDATE skilldex SET uses=uses+1 WHERE id=?", arrayOf(id))
    }

    /** 查询词切分：latin 词 + 中文二元组。 */
    private fun queryTerms(q: String): List<String> {
        val out = LinkedHashSet<String>()
        val lower = q.lowercase()
        Regex("[a-z0-9][a-z0-9_+.#-]{1,24}").findAll(lower).forEach {
            val w = it.value.trim('.', '-', '_')
            if (w.length >= 2 && w !in STOP) out.add(w)
        }
        val cjk = lower.filter { it in '\u4e00'..'\u9fff' }
        if (cjk.length == 1) out.add(cjk)
        else if (cjk.length > 1) for (i in 0 until cjk.length - 1) out.add(cjk.substring(i, i + 2))
        return out.filter { it.isNotBlank() }.take(12)
    }

    // ------------------------------------------------------------------ 导入

    /**
     * 全量导入。同版本已导入则直接跳过（毫秒级返回）。
     * [onProgress] 在导入线程回调 (已处理, 预计总数)。
     */
    @Synchronized
    fun ensureImported(onProgress: (Int, Int) -> Unit = { _, _ -> }): Int {
        mirror?.let {
            val n = it.skillsCount()
            onProgress(n, n)
            return 0
        }
        if (isImported()) return 0
        val expected = readExpected()
        val started = System.currentTimeMillis()
        var handled = 0
        var blocked = 0
        try {
            db.exec("DELETE FROM skilldex")
            db.exec("DELETE FROM skillterm")
            if (ftsReady) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillDex") { db.exec("DELETE FROM skillfts") }
            db.transaction {
                BufferedReader(
                    InputStreamReader(GZIPInputStream(context.assets.open(ASSET)), Charsets.UTF_8),
                    1 shl 16
                ).use { reader ->
                    val buf = StringBuilder(8192)
                    var pending = 0
                    var tuples = 0
                    var line = reader.readLine()
                    while (line != null) {
                        if (line.isNotBlank()) {
                            if (insertOne(line, buf)) blocked++
                            tuples += 24
                        }
                        handled++
                        pending++
                        // 多行 VALUES 受 SQLITE_MAX_COMPOUND_SELECT(500) 限制，按 200 条文档一批
                        if (pending >= 200 || tuples >= 4800) {
                            flushTerms(buf)
                            pending = 0
                            tuples = 0
                            onProgress(handled, expected)
                        }
                        line = reader.readLine()
                    }
                    flushTerms(buf)
                }
                db.exec("INSERT OR REPLACE INTO skillmeta(k,v) VALUES('dex.version','$VERSION')")
            }
            lastImportMs = System.currentTimeMillis() - started
            onProgress(handled, handled)
            Log.i(TAG, "技能库导入 $handled 条，拦截 $blocked 条，耗时 ${lastImportMs}ms")
        } catch (t: Throwable) {
            Log.e(TAG, "技能库导入失败（已写入 $handled 条）", t)
        }
        fillFts(2500)
        return handled
    }

    private fun readExpected(): Int = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillDex") {
        context.assets.open(ASSET_COUNT).bufferedReader().readText().trim().toInt()
    }.getOrDefault(0)

    /** 解析一行 JSONL 并落库；返回是否被安全盾拦截。 */
    private fun insertOne(line: String, termBuf: StringBuilder): Boolean {
        val obj = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillDex") { JSONObject(line) }.getOrNull() ?: return false
        val id = obj.optInt("i")
        val name = obj.optString("n")
        if (id <= 0 || name.isBlank()) return false
        val desc = obj.optString("d")
        val cat = obj.optString("c")
        val src = obj.optString("s")
        val url = obj.optString("u")
        val body = obj.optString("b")
        val tags = obj.optString("t")
        val verdict = SkillScanner.scan(name, desc, body)
        val risk = when (verdict.risk) {
            SkillScanner.Risk.BLOCK -> "block"
            SkillScanner.Risk.WARN -> "warn"
            else -> "safe"
        }
        val safeBody = if (verdict.blocked) SkillScanner.redact(body) else body
        val terms = indexTerms(name, desc, cat, tags, safeBody)
        db.exec(
            "INSERT OR REPLACE INTO skilldex(id,name,summary,cat,src,url,body,risk,hits,len) " +
                "VALUES(?,?,?,?,?,?,?,?,?,?)",
            arrayOf(id, name, desc, cat, src, url, safeBody, risk,
                verdict.hits.joinToString("、"), terms.size)
        )
        for ((term, weight) in terms) {
            termBuf.append("('").append(escape(term)).append("',").append(id).append(',')
                .append(weight).append("),")
        }
        return verdict.blocked
    }

    /** 倒排词批量落库：一条 INSERT 塞 250 条文档的词，导入压到秒级。 */
    private fun flushTerms(buf: StringBuilder) {
        if (buf.isEmpty()) return
        buf.setLength(buf.length - 1)
        db.exec("INSERT INTO skillterm(term,sid,w) VALUES ${buf}")
        buf.setLength(0)
    }

    private fun indexTerms(vararg parts: String?): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (part in parts) {
            if (part.isNullOrBlank()) continue
            val lower = part.lowercase()
            Regex("[a-z0-9][a-z0-9_+.#-]{1,24}").findAll(lower).forEach {
                val w = it.value.trim('.', '-', '_')
                if (w.length >= 2 && w !in STOP) counts[w] = (counts[w] ?: 0) + 1
            }
            val cjk = lower.filter { it in '\u4e00'..'\u9fff' }
            if (cjk.length >= 2) {
                for (i in 0 until cjk.length - 1) {
                    val bg = cjk.substring(i, i + 2)
                    counts[bg] = (counts[bg] ?: 0) + 1
                }
            }
        }
        return counts.entries
            .sortedByDescending { it.value }
            .take(TERM_CAP)
            .associate { it.key to it.value.coerceAtMost(3) }
    }

    private fun escape(s: String) = s.replace("'", "")

    /**
     * FTS5 增量灌入：只在空闲窗口补，不占用「2 秒点亮」的时间窗。
     * 返回已灌入行数。
     */
    fun fillFts(deadlineMs: Long = 1200): Int {
        if (!ftsReady) return 0
        val deadline = System.currentTimeMillis() + deadlineMs
        var filled = ftsRows
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillDex") {
            var offset = db.rows("SELECT COUNT(*) c FROM skillfts").firstOrNull()?.int("c") ?: 0
            while (System.currentTimeMillis() < deadline) {
                val rows = db.rows(
                    "SELECT id,name,summary FROM skilldex ORDER BY id LIMIT 200 OFFSET ?",
                    arrayOf(offset.toString())
                )
                if (rows.isEmpty()) break
                db.transaction {
                    val sb = StringBuilder(8192)
                    for (r in rows) {
                        sb.append("(").append(r.long("id")).append(",'")
                            .append(escape(r.str("name"))).append("','")
                            .append(escape(r.str("summary"))).append("'),")
                    }
                    sb.setLength(sb.length - 1)
                    db.exec("INSERT INTO skillfts(rowid,name,body) VALUES $sb")
                }
                offset += rows.size
                filled = offset
            }
        }.onFailure { Log.w(TAG, "FTS5 增量灌入中断", it) }
        ftsRows = filled
        return filled
    }

    private fun Row.toDex(): DexEntry = DexEntry(
        id = long("id"),
        name = str("name"),
        desc = str("summary"),
        cat = str("cat"),
        src = str("src"),
        url = str("url"),
        body = str("body"),
        risk = str("risk").ifBlank { "safe" },
        hits = str("hits").split("、").filter { it.isNotBlank() }
    )
}
