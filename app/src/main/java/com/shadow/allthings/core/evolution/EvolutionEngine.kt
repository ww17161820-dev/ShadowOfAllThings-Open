package com.shadow.allthings.core.evolution

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 自进化引擎（v5.6.4）：把「离线=固化，联网=进化」做成真实子系统。
 *
 * 规格对齐（用户钉死）：
 *  - 离线时：镜像+引擎+脚本固化能力完整可用，一条不少；
 *  - 联网时：现实世界出现新发现/新知识/新功能 → 引擎自动抓取公开网页实查，
 *    与本地知识 diff 去重后吸收进本地可写进化层，越用越强；
 *  - 全程零云端大模型 API：进化只靠真实 HTTP 抓取（复用 LanOnlyPolicy 逐跳校验）
 *    + 结构化解析 + 本地固化，绝不把文本发给任何模型服务。
 *
 * 进化层落点：应用私有目录 filesDir/evolution/（JSONL 追加日志 + manifest 快照），
 * 只读镜像（2.84GB/1.28GB）永不改写；检索时进化层优先、镜像兜底合并。
 *
 * 诚实边界：抓取失败/源不可达如实进报告，不伪造进化成功；进化条目一律
 * 标记来源与 URL，可审计可回放。
 */
object EvolutionEngine {

    /** 一条被吸收的进化知识。 */
    data class EvolutionEntry(
        val id: Long,
        val title: String,
        val content: String,
        val source: String,
        val url: String,
        val topic: String,
        val fetchedAt: Long
    )

    /** 一次进化的真实报告。 */
    data class EvolutionReport(
        val topic: String,
        val fetched: Int,
        val absorbed: Int,
        val skippedDup: Int,
        val errors: List<String>,
        val elapsedMs: Long,
        val totalAfter: Int,
        val bridgedCareers: Int = 0
    ) {
        fun render(): String = buildString {
            append("【自进化报告 · ").append(topic.take(40)).append("】\n")
            append("联网实查抓取 ").append(fetched).append(" 条候选；吸收入库 ").append(absorbed)
                .append(" 条；与本地既有知识重复跳过 ").append(skippedDup).append(" 条。\n")
            if (bridgedCareers > 0) append("自动挂卡：本次吸收中识别出 ").append(bridgedCareers)
                .append(" 个新职业，已按 GB/T 挂靠大类生成可执行职业卡（id 9,000,000+，专家工作台可真跑）。\n")
            if (errors.isNotEmpty()) append("源失败（如实）：").append(errors.joinToString("；").take(200)).append("\n")
            append("进化层现有知识 ").append(totalAfter).append(" 条；耗时 ").append(elapsedMs).append("ms。")
            if (absorbed == 0 && fetched == 0) append("\n本次未吸收任何新知识——离线或源不可达时进化如实暂停，固化能力不受影响。")
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 可写进化层存储：JSONL 追加 + manifest 快照。JVM 可测（目录注入）。
    // ─────────────────────────────────────────────────────────────────────────

    /** 可写进化层（filesDir/evolution/）。镜像只读，进化层只追加，绝不回写镜像。 */
    class EvolutionStore(internal val dir: File) {

        private val dataFile: File get() = File(dir, "knowledge.jsonl")
        private val manifestFile: File get() = File(dir, "manifest.json")

        // v5.6.5 内存缓存：避免每次 isDuplicate/search 全文件重读（JSONL 逐行解析是 O(n)，循环里会放大成 O(n²)）
        @Volatile
        private var cache: ArrayList<EvolutionEntry>? = null

        init { if (!dir.exists()) dir.mkdirs() }

        @Synchronized
        fun all(): List<EvolutionEntry> {
            cache?.let { return it }
            val loaded = runCatching {
                if (!dataFile.isFile) return@runCatching emptyList<EvolutionEntry>()
                dataFile.readLines().mapNotNull { line ->
                    runCatching {
                        val o = JSONObject(line)
                        EvolutionEntry(
                            id = o.optLong("id", 0L),
                            title = o.optString("title"),
                            content = o.optString("content"),
                            source = o.optString("source"),
                            url = o.optString("url"),
                            topic = o.optString("topic"),
                            fetchedAt = o.optLong("fetchedAt", 0L)
                        )
                    }.getOrNull()
                }
            }.getOrDefault(emptyList())
            val c = ArrayList(loaded)
            cache = c
            return c
        }

        /** 与进化层 diff：URL 或标题已存在即重复。 */
        @Synchronized
        fun isDuplicate(url: String, title: String): Boolean {
            val known = all()
            if (known.any { it.url == url && url.isNotBlank() }) return true
            return known.any { it.title == title && title.isNotBlank() }
        }

        /** 吸收：追加写盘 + 更新内存缓存；写盘失败如实返回 null（缓存不追加）。 */
        @Synchronized
        fun absorb(entry: EvolutionEntry): EvolutionEntry? = runCatching {
            val nextId = (all().maxOfOrNull { it.id } ?: 0L) + 1L
            val e = entry.copy(id = nextId)
            dataFile.appendText(JSONObject().let { o ->
                o.put("id", e.id)
                o.put("title", e.title)
                o.put("content", e.content)
                o.put("source", e.source)
                o.put("url", e.url)
                o.put("topic", e.topic)
                o.put("fetchedAt", e.fetchedAt)
                o.toString()
            } + "\n")
            val c = cache ?: ArrayList<EvolutionEntry>(all().size + 1).also { cache = it }
            c.add(e)
            e
        }.getOrNull()

        /** 关键词检索：标题/正文包含任一分词即命中（进化层量级小，线性扫足够）。 */
        @Synchronized
        fun search(query: String, limit: Int = 5): List<EvolutionEntry> {
            val terms = query.trim().split(Regex("\\s+")).filter { it.length >= 2 }
            if (terms.isEmpty()) return emptyList()
            return all().filter { e ->
                val hay = e.title + "\n" + e.content
                terms.any { hay.contains(it) }
            }.take(limit)
        }

        /** manifest 快照：每次进化追加一条记录，可回放可审计。 */
        @Synchronized
        fun snapshot(session: JSONObject) {
            runCatching {
                val root = if (manifestFile.isFile) {
                    runCatching { JSONObject(manifestFile.readText()) }.getOrElse { JSONObject() }
                } else JSONObject()
                val arr = root.optJSONArray("sessions") ?: JSONArray()
                arr.put(session)
                root.put("sessions", arr)
                root.put("total", all().size)
                root.put("updatedAt", System.currentTimeMillis())
                manifestFile.writeText(root.toString(2))
            }
        }

        fun manifest(): JSONObject = runCatching {
            if (manifestFile.isFile) JSONObject(manifestFile.readText()) else JSONObject()
        }.getOrDefault(JSONObject())

        fun count(): Int = all().size
    }

    private fun store(context: Context): EvolutionStore =
        EvolutionStore(File(context.filesDir, "evolution"))

    // ─────────────────────────────────────────────────────────────────────────
    // 种子源：公开、免密钥、结构化 API。全部走 LanOnlyPolicy.openValidated 安全层。
    // ─────────────────────────────────────────────────────────────────────────

    data class Candidate(val title: String, val content: String, val source: String, val url: String)

    /** 候选抓取器：JVM 测试可注入 fake；线上走真实 HTTP。 */
    fun interface Fetcher {
        fun fetch(topic: String, limit: Int): Pair<List<Candidate>, List<String>>
    }

    /** 默认真实抓取器：维基百科搜索 API + Hacker News（Algolia）+ GitHub 仓库检索。 */
    internal val realFetcher = Fetcher { topic, limit ->
        val out = ArrayList<Candidate>()
        val errors = ArrayList<String>()
        val q = java.net.URLEncoder.encode(topic.trim().ifBlank { "科技" }, "UTF-8")

        // 1) 维基百科（中文优先）搜索 API：现实世界知识主源
        runCatching {
            val json = get("https://zh.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=" +
                limit.coerceIn(1, 8) + "&srsearch=" + q)
            val arr = JSONObject(json).optJSONObject("query")?.optJSONArray("search")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val title = item.optString("title").take(120)
                    if (title.isBlank()) continue
                    val snippet = item.optString("snippet")
                        .replace(Regex("<[^>]+>"), "").replace("&quot;", "\"")
                        .replace("&amp;", "&").trim()
                    out.add(Candidate(
                        title = title,
                        content = (if (snippet.isBlank()) "（维基百科条目，正文经条目页获取）" else snippet).take(600),
                        source = "wikipedia",
                        url = "https://zh.wikipedia.org/wiki/" + java.net.URLEncoder.encode(title, "UTF-8")
                    ))
                }
            }
        }.onFailure { errors.add("wikipedia:${(it.message ?: it.javaClass.simpleName).take(60)}") }

        // 2) Hacker News（Algolia 公开 API）：科技新发现/新功能快源
        runCatching {
            val json = get("https://hn.algolia.com/api/v1/search?tags=story&hitsPerPage=" +
                limit.coerceIn(1, 8) + "&query=" + q)
            val hits = JSONObject(json).optJSONArray("hits")
            if (hits != null) {
                for (i in 0 until hits.length()) {
                    val h = hits.optJSONObject(i) ?: continue
                    val title = h.optString("title").take(120)
                    if (title.isBlank()) continue
                    val url = h.optString("url").ifBlank { "https://news.ycombinator.com/item?id=" + h.optString("objectID") }
                    out.add(Candidate(
                        title = title,
                        content = ("Hacker News 社区讨论热点（storyId ${h.optString("objectID")}，" +
                            "得分 ${h.optInt("points", 0)}）。").take(600),
                        source = "hackernews",
                        url = url
                    ))
                }
            }
        }.onFailure { errors.add("hackernews:${(it.message ?: it.javaClass.simpleName).take(60)}") }

        // 3) GitHub 仓库检索：新项目/新工具源（与 SkillWebFetcher 同源不同用：这里进知识层）
        runCatching {
            val json = get("https://api.github.com/search/repositories?q=" + q + "&per_page=" + limit.coerceIn(1, 8),
                "application/vnd.github+json")
            val items = JSONObject(json).optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val repo = items.optJSONObject(i) ?: continue
                    val full = repo.optString("full_name")
                    if (full.isBlank()) continue
                    out.add(Candidate(
                        title = "GitHub 项目：" + full,
                        content = (repo.optString("description").ifBlank { "（无描述）" }).take(600),
                        source = "github",
                        url = repo.optString("html_url").ifBlank { "https://github.com/$full" }
                    ))
                }
            }
        }.onFailure { errors.add("github:${(it.message ?: it.javaClass.simpleName).take(60)}") }

        out.distinctBy { it.url } to errors
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 安全阀（v5.6.5）：进化层不是无底洞——单次吸收上限 + 总量上限，防无限膨胀。
    // ─────────────────────────────────────────────────────────────────────────
    /** 单次进化最多吸收条数：超出部分计入 skipped，报告如实注明。 */
    const val MAX_ABSORB_PER_RUN = 30
    /** 进化层总容量上限：达到后进化暂停并提示清理（固化能力不受影响）。 */
    const val MAX_TOTAL = 2000

    // ─────────────────────────────────────────────────────────────────────────
    // 进化主流程：联网实查 → diff → 吸收 → 快照。
    // ─────────────────────────────────────────────────────────────────────────

    /** 可达性前置检查：独立能力卡 + 私有模式禁网（复用应用既有安全语义）。 */
    private fun netBlocked(runtime: com.shadow.allthings.core.ShadowRuntime?): String? {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("web_evolution", defaultOn = true)) {
            return "自进化能力卡已关闭（web_evolution），进化暂停（固化能力不受影响）"
        }
        if (runCatching { runtime?.settings?.privateMode == true }.getOrDefault(false)) {
            return "私有模式已开启，禁止联网，进化暂停（固化能力不受影响）"
        }
        return null
    }

    /**
     * 一键定向进化：按主题联网实查并吸收新知识。
     * 离线/源失败/进化层不可用均如实进报告，绝不伪造进化成功。
     */
    fun evolve(
        context: Context,
        topic: String,
        limit: Int = 6,
        fetcher: Fetcher = realFetcher
    ): EvolutionReport {
        val st = runCatching { store(context) }.getOrElse {
            return EvolutionReport(
                topic.trim().ifBlank { "科技新发现" }, 0, 0, 0,
                listOf("进化层不可用：${it.javaClass.simpleName} ${(it.message ?: "").take(60)}"),
                0, 0
            )
        }
        return evolveWithStore(st, topic, limit, fetcher, com.shadow.allthings.core.runtimeFrom(context))
    }

    /** 进化主流程（存储可注入，JVM 可测）：联网实查 → diff → 吸收 → 快照。 */
    fun evolveWithStore(
        st: EvolutionStore,
        topic: String,
        limit: Int = 6,
        fetcher: Fetcher = realFetcher,
        runtime: com.shadow.allthings.core.ShadowRuntime? = null
    ): EvolutionReport {
        val started = System.currentTimeMillis()
        val t = topic.trim().ifBlank { "科技新发现" }
        val blocked = netBlocked(runtime)
        if (blocked != null) {
            val r = EvolutionReport(t, 0, 0, 0, listOf(blocked), System.currentTimeMillis() - started, st.count())
            st.snapshot(JSONObject().put("topic", t).put("absorbed", 0).put("blocked", blocked))
            return r
        }
        // v5.6.5 总量安全阀：进化层已满时如实暂停，不覆盖不丢数据
        if (st.count() >= MAX_TOTAL) {
            val reason = "进化层已达总容量上限 $MAX_TOTAL 条，本次进化暂停（可清理进化档案后继续；固化能力不受影响）"
            st.snapshot(JSONObject().put("topic", t).put("absorbed", 0).put("blocked", reason))
            return EvolutionReport(t, 0, 0, 0, listOf(reason), System.currentTimeMillis() - started, st.count())
        }
        val (cands, errors) = runCatching { fetcher.fetch(t, limit) }
            .getOrElse { emptyList<Candidate>() to listOf("fetcher:${(it.message ?: it.javaClass.simpleName).take(60)}") }
        var absorbed = 0
        var skipped = 0
        val absorbedEntries = ArrayList<EvolutionEntry>()
        for (c in cands) {
            if (st.isDuplicate(c.url, c.title)) { skipped++; continue }
            if (absorbed >= MAX_ABSORB_PER_RUN) { skipped++; continue }
            val e = st.absorb(EvolutionEntry(
                id = 0L,
                title = c.title,
                content = c.content,
                source = c.source,
                url = c.url,
                topic = t,
                fetchedAt = System.currentTimeMillis()
            ))
            if (e != null) { absorbed++; absorbedEntries.add(e) } else skipped++
        }
        // v5.6.6 新职业自动挂卡：吸收的条目里识别出新职业信号，即刻生成可执行职业卡
        // （进化职业层与知识层同目录，从 EvolutionStore.dir 推导）
        val bridged = runCatching {
            EvolutionCareerBridge.autoBridgeInto(
                EvolutionCareerBridge.CareerStore(st.dir), absorbedEntries)
        }.getOrDefault(emptyList())
        val r = EvolutionReport(t, cands.size, absorbed, skipped, errors,
            System.currentTimeMillis() - started, st.count(), bridged.size)
        st.snapshot(JSONObject().put("topic", t)
            .put("fetched", cands.size).put("absorbed", absorbed).put("skipped", skipped)
            .put("bridgedCareers", bridged.size)
            .put("at", System.currentTimeMillis()))
        return r
    }

    /**
     * 会诊联动进化：把大会诊的「明确不知道」清单变成定向进化任务——
     * 议会说不知道什么，引擎就去现实世界查什么。
     * v5.6.5 限流：只取第一（最相关）盲区做定向实查，避免弱网下拖慢会诊；其余盲区如实标注未进化。
     */
    fun evolveFromBlindSpots(
        context: Context,
        unknowns: List<String>,
        fetcher: Fetcher = realFetcher
    ): List<EvolutionReport> {
        val st = runCatching { store(context) }.getOrNull() ?: return emptyList()
        val first = unknowns.map { it.trim() }.filter { it.length >= 4 }.take(1)
        return first.map { evolveWithStore(st, it, limit = 4, fetcher = fetcher, runtime = com.shadow.allthings.core.runtimeFrom(context)) }
    }

    /** 进化层检索：与只读镜像互补（镜像兜底，进化层优先返回新知识）。 */
    fun search(context: Context, query: String, limit: Int = 5): List<EvolutionEntry> =
        runCatching { store(context).search(query, limit) }.getOrDefault(emptyList())

    /** 进化档案：manifest 快照回放（每次进化的时间/主题/吸收数）。 */
    fun history(context: Context): JSONObject = runCatching { store(context).manifest() }.getOrDefault(JSONObject())

    fun total(context: Context): Int = runCatching { store(context).count() }.getOrDefault(0)

    private fun get(url: String, accept: String = "application/json"): String {
        val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(url, "GET", 4500)
        conn.setRequestProperty("User-Agent", "ShadowOfAllThings/5.6.4 (Android; evolution)")
        conn.setRequestProperty("Accept", accept)
        val code = conn.responseCode
        if (code !in 200..299) {
            runCatching { conn.disconnect() }
            throw IllegalStateException("HTTP $code")
        }
        return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            .also { runCatching { conn.disconnect() } }
    }
}
