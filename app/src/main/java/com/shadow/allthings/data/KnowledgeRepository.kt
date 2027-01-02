package com.shadow.allthings.data

import android.content.ContentValues
import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Collections
import java.util.zip.GZIPInputStream

/**
 * 七大知识库仓储（OECD 七大一级领域 × 四阶）。
 *
 * 数据来源三层：
 *  1. assets/kb/[库].json —— 人工种子（随包体积很小）
 *  2. assets/kb_packs/[库].pack —— OECD 七大知识库四阶语料包，**按需加载**：用户打开某个库时
 *     才把该库的 gzip 包解压写进加密库，不一次性堆进内存，也不膨胀首屏启动。
 *  3. filesDir/kb_packs/[库].pack —— 管理员导入的更新语料包（优先于 assets）。
 *
 * 检索在内存索引上完成，保证离线可用、毫秒级返回。
 */
class KnowledgeRepository(
    private val db: ShadowDb,
    private val context: Context
) {

    /**
     * 已晋升候选知识的检索回调（依赖倒置）：由装配层注入，data 层不反向依赖全局装配单例。
     * 入参 (query, limit)，返回 [PromotedHit] 列表；为 null 表示未接入晋升库。
     */
    @Volatile
    var promotedSource: ((String, Int) -> List<PromotedHit>)? = null

    private val cache = ArrayList<KnowledgeEntry>(2048)

    /** 只读系统镜像：安装期解压到 nativeLibraryDir，0 拷贝直挂；缺失时才退回旧灌库链路。 */
    private val mirror: SystemMirror? by lazy { SystemMirror.open(context) }

    fun isMirrorReady(): Boolean = mirror != null

    /** O(1) 读取镜像构建期统计，避免启动时全表 COUNT。 */
    fun mirrorTotalFast(): Int = mirror?.knowledgeTotal() ?: 0

    fun mirrorCountFast(library: KnowledgeLibrary): Int = mirror?.knowledgeCount(library) ?: 0

    private fun userRowToEntry(r: Row): KnowledgeEntry = KnowledgeEntry(
        id = -r.long("id"),
        library = KnowledgeLibrary.from(r.str("library")),
        title = r.str("title"),
        stage = KnowledgeStage.of(r.int("stage", 1)),
        tags = r.str("tags").split(',').filter { it.isNotBlank() },
        content = r.str("content"),
        subTags = r.str("sub_tags").split(',').filter { it.isNotBlank() },
        source = r.str("source"),
        verified = r.bool("verified"),
        authorityChecked = r.bool("authority_checked")
    )

    private fun userRows(where: String = "1=1", args: Array<String?> = emptyArray()): List<KnowledgeEntry> =
        db.rows("SELECT * FROM user_knowledge WHERE $where ORDER BY stage, id", args).map { userRowToEntry(it) }

    private fun userMatches(query: String, library: KnowledgeLibrary?, stage: KnowledgeStage?, subTag: String?, limit: Int): List<KnowledgeEntry> {
        val q = query.trim()
        return userRows().asSequence()
            .filter { library == null || it.library == library }
            .filter { stage == null || it.stage == stage }
            .filter { subTag.isNullOrBlank() || it.subTags.any { t -> t.contains(subTag) } }
            .map { e ->
                if (q.isBlank()) e.copy(score = 0.9)
                else e.copy(score = TextTokens.score(q, e.title, e.tags + e.subTags, e.content) + 0.4)
            }
            .filter { q.isBlank() || it.score > 0.6 || it.title.contains(q, true) || it.content.contains(q, true) }
            .sortedByDescending { it.score }
            .take(limit).toList()
    }

    fun bootstrap() {
        seedWorkIfEmpty()
        // 只读系统镜像已满血直挂：彻底删除运行期回退灌库链路
        refresh()
    }

    /**
     * 工作经验库种子（assets/kb/work.json，12 条人工种子）。
     *
     * 只在「镜像里没有 work 库 + 用户库也没有 work 记录」时补种，
     * 正常镜像在场时镜像优先，绝不覆盖、绝不重复写入。
     */
    private fun seedWorkIfEmpty() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeRepository") {
            if (countOf(KnowledgeLibrary.WORK) == 0) seedLibrary(KnowledgeLibrary.WORK)
        }
    }

    /**
     * FTS5 倒排索引：只索引标题与子标签（正文留在主表，用 LIKE 兜底检索），
     * 这样 10 万+ 条也不会把索引撑成几百 MB。老库首次启动时整体回填一次。
     */
    private fun ensureFtsIndex() {
        if (!db.fts5Ready) return
        val marker = db.rows("SELECT v FROM skillmeta WHERE k=?", arrayOf(FTS_MARK)).firstOrNull()?.str("v")
        val total = db.count("knowledge")
        if (marker == total.toString()) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeRepository") {
            db.exec("DELETE FROM knowledgefts")
            db.exec("INSERT INTO knowledgefts(rowid,title,sub_tags) SELECT id,title,sub_tags FROM knowledge")
            db.exec(
                "INSERT OR REPLACE INTO skillmeta(k,v) VALUES(?,?)",
                arrayOf<Any?>(FTS_MARK, total.toString())
            )
        }.onFailure { Log.w(TAG, "知识库 FTS5 回填失败，检索自动退化为 LIKE", it) }
    }

    private fun escapeSql(text: String?): String = (text ?: "").replace("'", "''")

    /** 批量写 FTS5（rowid 与主表 id 对齐），失败只降级不影响入库。 */
    private fun indexFts(pairs: List<Pair<Long, ContentValues>>) {
        if (!db.fts5Ready || pairs.isEmpty()) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeRepository") {
            pairs.chunked(200).forEach { chunk ->
                val sb = StringBuilder("INSERT INTO knowledgefts(rowid,title,sub_tags) VALUES ")
                chunk.forEachIndexed { i, (id, values) ->
                    if (i > 0) sb.append(',')
                    sb.append('(').append(id)
                        .append(",'").append(escapeSql(values.getAsString("title"))).append("'")
                        .append(",'").append(escapeSql(values.getAsString("sub_tags"))).append("')")
                }
                db.exec(sb.toString())
            }
        }.onFailure { Log.w(TAG, "知识库 FTS5 写入失败（主表已入库）", it) }
    }

    private fun seedLibrary(lib: KnowledgeLibrary) {
        val text = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeRepository") {
            context.assets.open("kb/${lib.key}.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrElse {
            Log.w(TAG, "知识库 ${lib.key} 种子资源缺失", it)
            return
        }
        val array = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeRepository") { JSONArray(text) }.getOrElse {
            Log.e(TAG, "知识库 ${lib.key} JSON 解析失败", it)
            return
        }
        val seededFts = ArrayList<Pair<Long, ContentValues>>()
        db.transaction {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val title = obj.optString("title")
                if (title.isBlank()) continue
                val tags = stringList(obj.optJSONArray("tags"))
                val subTags = stringList(obj.optJSONArray("sub_tags")).ifEmpty { tags.take(3) }
                val values = ContentValues().apply {
                    put("library", lib.key)
                    put("title", title)
                    put("stage", obj.optInt("stage", obj.optInt("tier", 1)).coerceIn(1, 4))
                    put("tags", tags.joinToString(","))
                    put("sub_tags", subTags.joinToString(","))
                    put("content", obj.optString("content"))
                    put("source", obj.optString("source", "assets:kb/${lib.key}.json"))
                    put("verified", if (obj.optBoolean("verified", false)) 1 else 0)
                    put("authority_checked", if (obj.optBoolean("authority_checked", false)) 1 else 0)
                    put("updated_at", System.currentTimeMillis())
                }
                val id = db.insert("knowledge", values)
                if (id > 0) seededFts.add(id to values)
            }
        }
        indexFts(seededFts)
    }

    private fun stringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf { v -> v.isNotBlank() } }
    }

    private fun toEntry(r: Row): KnowledgeEntry {
        val subTags = r.str("sub_tags").split(',').filter { it.isNotBlank() }
        val source = r.str("source")
        return KnowledgeEntry(
            id = r.long("id"),
            library = KnowledgeLibrary.from(r.str("library")),
            title = r.str("title"),
            stage = KnowledgeStage.of(r.int("stage", 1)),
            tags = r.str("tags").split(',').filter { it.isNotBlank() },
            content = r.str("content"),
            subTags = subTags,
            source = source,
            verified = r.bool("verified"),
            // 2.1.1 P0-4：查询层同样硬校验，非官方来源的高敏条目一律降级
            authorityChecked = AuthorityPolicy.normalizeAuthority(source, subTags, r.bool("authority_checked"))
        )
    }

    /**
     * 刷新热缓存：每库只驻留最近的 [CACHE_PER_LIB] 条用于详情/兜底，
     * 全量 10 万+ 条留在 SQLCipher 主表，检索走 FTS5，不把整库读进内存。
     */
    @Synchronized
    fun refresh() {
        cache.clear()
        if (mirror != null) return
        KnowledgeLibrary.entries.forEach { lib ->
            db.rows(
                "SELECT * FROM knowledge WHERE library=? ORDER BY stage, id LIMIT ?",
                arrayOf(lib.key, CACHE_PER_LIB.toString())
            ).forEach { cache.add(toEntry(it)) }
        }
    }

    fun total(): Int = (mirror?.knowledgeTotal() ?: db.count("knowledge")) +
        db.count("user_knowledge")

    fun countOf(library: KnowledgeLibrary): Int =
        (mirror?.knowledgeCount(library) ?: db.count("knowledge", "library=?", arrayOf(library.key))) +
            db.count("user_knowledge", "library=?", arrayOf(library.key))

    fun countTrusted(library: KnowledgeLibrary): Int =
        (mirror?.knowledgeTrustedStrict(library)
            ?: db.count("knowledge", "library=? AND verified=1", arrayOf(library.key))) +
            db.rows(
                "SELECT sub_tags, source FROM user_knowledge WHERE library=? AND verified=1",
                arrayOf(library.key)
            ).count { r ->
                AuthorityPolicy.normalizeAuthority(
                    r.str("source"),
                    r.str("sub_tags").split(',').filter { it.isNotBlank() },
                    true
                )
            }

    fun tierCounts(library: KnowledgeLibrary): Map<Int, Int> {
        val counts = IntArray(4)
        mirror?.let { m ->
            val tiers = m.knowledgeTiers(library)
            for (i in 1..4) counts[i - 1] += tiers[i] ?: 0
            db.rows(
                "SELECT stage, COUNT(*) c FROM user_knowledge WHERE library=? GROUP BY stage",
                arrayOf(library.key)
            ).forEach { row ->
                val stage = row.int("stage", 1).coerceIn(1, 4)
                counts[stage - 1] += row.int("c")
            }
            return (1..4).associateWith { counts[it - 1] }
        }
        db.rows(
            "SELECT stage, COUNT(*) c FROM knowledge WHERE library=? GROUP BY stage",
            arrayOf(library.key)
        ).forEach { row ->
            val stage = row.int("stage", 1).coerceIn(1, 4)
            counts[stage - 1] += row.int("c")
        }
        db.rows(
            "SELECT stage, COUNT(*) c FROM user_knowledge WHERE library=? GROUP BY stage",
            arrayOf(library.key)
        ).forEach { row ->
            val stage = row.int("stage", 1).coerceIn(1, 4)
            counts[stage - 1] += row.int("c")
        }
        return (1..4).associateWith { counts[it - 1] }
    }

    /** 列表页：直接从主表取（每库最多 [LIST_LIMIT] 条），避免把 10 万+ 条读进内存。 */
    fun list(
        library: KnowledgeLibrary,
        stage: KnowledgeStage? = null,
        subTag: String? = null
    ): List<KnowledgeEntry> {
        mirror?.let { m ->
            val ro = m.knowledgeList(library, stage, subTag, LIST_LIMIT)
            val user = userRows("library=?", arrayOf(library.key))
                .filter { stage == null || it.stage == stage }
                .filter { subTag.isNullOrBlank() || it.subTags.any { t -> t.contains(subTag) } }
            return (user + ro).take(LIST_LIMIT)
        }
        val where = StringBuilder("library=?")
        val args = ArrayList<String?>(3).apply { add(library.key) }
        if (stage != null) {
            where.append(" AND stage=?")
            args.add(stage.index.toString())
        }
        if (!subTag.isNullOrBlank()) {
            where.append(" AND sub_tags LIKE ?")
            args.add("%$subTag%")
        }
        args.add(LIST_LIMIT.toString())
        return db.rows(
            "SELECT * FROM knowledge WHERE $where ORDER BY stage, id LIMIT ?",
            args.toTypedArray()
        ).map { toEntry(it) }
    }

    /** 混合检索：FTS5 倒排命中优先，LIKE 子串兜底，再按标题/标签/正文加权排序。 */
    /** 历史选择题隔离：排障体系只接收工程排障知识，试卷式条目一律不进检索结果。 */
    internal fun isHistoryQuiz(entry: KnowledgeEntry): Boolean {
        val blob = entry.title + " " + entry.tags.joinToString(" ") + " " + entry.content.take(240)
        return Regex("选择题|单选题|多选题|判断题|第[一二三四五六七八九十\\d]+题|[ABCD]\\s*[.、]\\s*[ABCD]").containsMatchIn(blob)
    }

    fun search(
        query: String,
        library: KnowledgeLibrary? = null,
        stage: KnowledgeStage? = null,
        limit: Int = 8,
        subTag: String? = null
    ): List<KnowledgeEntry> {
        // 清洗查询条件：去掉库名前缀与标点，避免「排障体系：xxx」整句当关键词导致零命中
        val cleaned = query.trim()
            .removePrefix("排障体系")
            .removePrefix("知识库")
            .trimStart('：', ':', '，', ',', ' ')
            .trim()
        // ro_mirror 能力卡关闭时镜像检索休眠，仅保留用户加密库检索
        val activeMirror = if (com.shadow.allthings.core.CapabilityGuard.isOn("ro_mirror")) mirror else null
        if (activeMirror != null) {
            val out = LinkedHashMap<Long, KnowledgeEntry>()
            activeMirror.knowledgeSearch(cleaned, library, stage, limit, subTag)
                .filterNot { library == KnowledgeLibrary.TROUBLESHOOTING && isHistoryQuiz(it) }
                .forEach { out[it.id] = it }
            userMatches(cleaned, library, stage, subTag, limit).forEach { e ->
                if (out.values.none { it.title == e.title }) out[e.id] = e
            }
            promotedMatches(cleaned, library, stage, subTag, limit).forEach { e ->
                if (out.values.none { it.title == e.title }) out[e.id] = e
            }
            return EvidenceRanking.rank(out.values.toList()).take(limit)
        }
        val q = cleaned
        val where = ArrayList<String>()
        val args = ArrayList<String?>()
        if (library != null) {
            where.add("library=?")
            args.add(library.key)
        }
        if (stage != null) {
            where.add("stage=?")
            args.add(stage.index.toString())
        }
        if (!subTag.isNullOrBlank()) {
            where.add("sub_tags LIKE ?")
            args.add("%$subTag%")
        }
        val filter = if (where.isEmpty()) "" else " AND " + where.joinToString(" AND ")

        if (q.isBlank()) {
            return db.rows(
                "SELECT * FROM knowledge WHERE 1=1$filter ORDER BY stage, id LIMIT ?",
                (args + limit.toString()).toTypedArray()
            ).map { toEntry(it) }
        }

        val scored = LinkedHashMap<Long, KnowledgeEntry>()
        fun absorb(row: Row) {
            val entry = toEntry(row)
            if (scored.containsKey(entry.id)) return
            val raw = TextTokens.score(q, entry.title, entry.tags, entry.content)
            scored[entry.id] = entry.copy(score = if (raw > 0.0) raw else 0.7)
        }

        // 1) FTS5 trigram：3 字以上子串命中（10 万+ 条也毫秒级）
        if (db.fts5Ready && q.length >= 3) {
            val match = q.replace("\"", " ").trim()
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeRepository") {
                db.rows(
                    "SELECT * FROM knowledge WHERE id IN " +
                        "(SELECT rowid FROM knowledgefts WHERE knowledgefts MATCH ?)$filter " +
                        "ORDER BY stage, id LIMIT ?",
                    (listOf("\"$match\"") + args + (limit * 8).toString()).toTypedArray()
                )
            }.getOrDefault(emptyList()).forEach { absorb(it) }
        }
        // 2) LIKE 兜底：FTS 未启用或命中不足时补足
        if (scored.size < limit) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeRepository") {
                db.rows(
                    "SELECT * FROM knowledge WHERE (title LIKE ? OR content LIKE ?)$filter " +
                        "ORDER BY stage, id LIMIT ?",
                    (listOf("%$q%", "%$q%") + args + (limit * 8).toString()).toTypedArray()
                )
            }.getOrDefault(emptyList()).forEach { absorb(it) }
        }
        return EvidenceRanking.rank(
            EvidenceRanking.resolveConflicts(
                (scored.values + promotedMatches(q, library, stage, subTag, limit))
                    .filter { it.score > 0.6 }
            )
        ).take(limit)
    }

    /** 已晋升候选知识（多源/权威/真机实操）并入全局检索，未验证候选不进入。 */
    private fun promotedMatches(
        query: String,
        library: KnowledgeLibrary?,
        stage: KnowledgeStage?,
        subTag: String?,
        limit: Int
    ): List<KnowledgeEntry> {
        if (query.isBlank() || stage != null || !subTag.isNullOrBlank()) return emptyList()
        val source = promotedSource ?: return emptyList()
        val hits = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeRepository") {
            source(query, limit)
        }.getOrNull() ?: return emptyList()
        return hits.map { c ->
            val id = -(0x40000000L + (c.id.take(8).toLong(16) and 0x3FFFFFFFL))
            val tags = listOf("已验证", c.verifiedKind)
            KnowledgeEntry(
                id = id,
                library = library ?: KnowledgeLibrary.TROUBLESHOOTING,
                title = c.claim.take(120),
                stage = KnowledgeStage.of(1),
                tags = tags,
                content = buildString {
                    append(c.answer)
                    if (c.postcondition.isNotBlank()) append("\n验证条件：").append(c.postcondition)
                    if (c.evidenceTraceId.isNotBlank()) append("\n证据：").append(c.evidenceTraceId)
                    if (c.sources.isNotEmpty()) append("\n来源：").append(c.sources.joinToString(" "))
                },
                score = 0.92,
                subTags = tags,
                source = c.sources.firstOrNull() ?: c.engine.ifBlank { "KnowledgePromotion" },
                verified = true,
                authorityChecked = c.verifiedKind == "source" || c.verifiedKind == "cross_source"
            )
        }
    }

    fun get(id: Long): KnowledgeEntry? {
        if (id < 0) {
            return db.rows("SELECT * FROM user_knowledge WHERE id=?", arrayOf((-id).toString()))
                .firstOrNull()?.let { userRowToEntry(it) }
        }
        mirror?.let { m ->
            m.knowledgeGet(id)?.let { return it }
        }
        return db.rows("SELECT * FROM knowledge WHERE id=?", arrayOf(id.toString()))
            .firstOrNull()?.let { toEntry(it) }
    }

    /** 是否已存在同名条目（蒸馏去重用，直接查库避免缓存滞后）。 */
    fun exists(library: KnowledgeLibrary, title: String): Boolean =
        (mirror?.knowledgeExists(library, title) ?: false) ||
            db.count("user_knowledge", "library=? AND title=?", arrayOf(library.key, title.take(120))) > 0 ||
            (mirror == null && db.count("knowledge", "library=? AND title=?", arrayOf(library.key, title.take(120))) > 0)

    /**
     * 蒸馏闭环入库：只有 [verified] 为 true 的条目才算【可信知识】；
     * 未复核条目也如实保留（verified=false + 「未复核」子标签），绝不伪装成功。
     */
    fun upsertDistilled(
        library: KnowledgeLibrary,
        title: String,
        content: String,
        stage: KnowledgeStage,
        subTags: List<String>,
        tags: List<String>,
        source: String,
        verified: Boolean,
        authorityChecked: Boolean
    ): Boolean {
        if (title.isBlank() || content.isBlank()) return false
        // 严格入库边界：只有七库高价值知识/技能卡/职业卡允许入库；新闻/天气/视频/游戏过程用完即焚
        if (!com.shadow.allthings.core.StoragePolicy.shouldPersist(
                "$title\n$content", hasSop = library == KnowledgeLibrary.WORK
            )
        ) return false
        val needsAuthority = OecdTaxonomy.needsAuthority(library, subTags)
        val finalAuthority = authorityChecked && (!needsAuthority || OecdTaxonomy.isAuthoritativeSource(source))
        val verifiedFlag = verified && (!needsAuthority || finalAuthority)
        val values = ContentValues().apply {
            put("library", library.key)
            put("title", title.take(120))
            put("stage", stage.index)
            put("tags", tags.joinToString(","))
            put("sub_tags", subTags.joinToString(","))
            put("content", content.take(900))
            put("source", source.take(300))
            put("verified", if (verifiedFlag) 1 else 0)
            put("authority_checked", if (finalAuthority) 1 else 0)
            put("updated_at", System.currentTimeMillis())
        }
        val id = db.insert("user_knowledge", values)
        if (id <= 0) return false
        if (mirror == null) indexFts(listOf(id to values))
        // 增量进热缓存（不整库重读，10 万+ 条时也只是一次 O(1) 追加）
        synchronized(this) {
            cache.add(
                KnowledgeEntry(
                    id = -id,
                    library = library,
                    title = title.take(120),
                    stage = stage,
                    tags = tags,
                    content = content.take(900),
                    subTags = subTags,
                    source = source.take(300),
                    verified = verifiedFlag,
                    authorityChecked = finalAuthority
                )
            )
        }
        return true
    }

    companion object {
        private const val TAG = "KnowledgeRepo"

        /** FTS5 回填标记（老库升级时整体建一次索引）。 */
        const val FTS_MARK = "kb_fts_v1"

        /** 内存热缓存：每库只驻留最近的若干条，10 万+ 条全量留在 SQLCipher 里。 */
        const val CACHE_PER_LIB = 2500

        /** 列表页单次最多返回条数（LazyColumn 友好，检索走 FTS5 查全量）。 */
        const val LIST_LIMIT = 1500
    }
}
