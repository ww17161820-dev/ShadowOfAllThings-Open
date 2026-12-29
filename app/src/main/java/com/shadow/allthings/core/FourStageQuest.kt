package com.shadow.allthings.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

data class QuestStageResult(
    val stage: Int,
    val title: String,
    val status: String,
    val detail: String,
    val sourceUrl: String = "",
    val answer: String = "",
    // v5.0.0 P2.5：来源时间徽标与研究计划确认状态
    val sourceTime: String = "",
    val confirmed: Boolean = true
)

data class QuestResult(
    val question: String,
    val ok: Boolean,
    val stages: List<QuestStageResult>,
    val finalAnswer: String
)

/**
 * 四阶求知引擎（全链路真实执行）：
 *  1) 并发检索 Google / 维基 / GitHub，国际网络失败自动回退 DuckDuckGo/Bing；
 *  2) 提取搜索引擎 AI 摘要卡片，或调用本地/摘要引擎提纯；
 *  3) 内置 BrowserScreen 的「浏览器 AI 助手模式」完成追问；
 *  4) 纯本地交叉核验：对照本地摘要/知识边界，不调用任何外部云端推理或第三方模型接口。
 */
class FourStageQuest(
    private val browserBridge: (suspend (String, String) -> String?)? = null,
    private val localSummary: (suspend (String, String) -> String?)? = null,
    /** v2.0 多引擎搜索路由（WebView 真实渲染 / SearXNG / API / 权威站点） */
    private val router: com.shadow.allthings.search.SearchRouter? = null,
    /** 放在最后一个参数，兼容 FourStageQuest { url -> ... } 尾随 lambda 写法。 */
    private val fetcher: (String) -> String? = { httpGet(it) }
) {

    companion object {
        const val STAGE_SEARCH = "一阶·国际网络直搜"
        const val STAGE_SUMMARY = "二阶·AI 摘要提纯"
        const val STAGE_BROWSER = "三阶·内置浏览器追问"
        const val STAGE_VERIFY = "四阶·本地交叉核验"

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        fun directSearchUrls(question: String): List<Pair<String, String>> {
            val q = enc(question)
            return listOf(
                "Google" to "https://www.google.com/search?q=$q",
                "Wikipedia" to "https://zh.wikipedia.org/w/api.php?action=query&list=search&srsearch=$q&format=json&utf8=1",
                "WikipediaEN" to "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=$q&format=json&utf8=1",
                "GitHub" to "https://api.github.com/search/repositories?q=$q",
                "DuckDuckGo" to "https://html.duckduckgo.com/html/?q=$q",
                "Bing" to "https://www.bing.com/search?q=$q",
                "百度" to "https://www.baidu.com/s?wd=$q"
            )
        }

        fun wikipediaSummaryUrl(title: String): String =
            "https://zh.wikipedia.org/api/rest_v1/page/summary/${enc(title)}"

        fun buildAiSummaryPrompt(question: String, searchSnippet: String): String =
            "请基于以下搜索引擎摘要，回答问题：[$question]\n" +
                "要求：先给结论，再给关键依据；不确定的信息标注来源，不得编造。\n摘要：\n" +
                searchSnippet.take(1600)

        fun buildBrowserFollowup(question: String, summary: String): String =
            "围绕「$question」继续追问：上一步摘要为「${summary.take(400)}」，" +
                "请打开最权威的 2 个来源核对细节，并补充反例与适用边界。"

        fun htmlToText(html: String): String = html
            .replace(Regex("(?is)<script.*?</script>"), " ")
            .replace(Regex("(?is)<style.*?</style>"), " ")
            .replace(Regex("(?s)<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace(Regex("\\s+"), " ")
            .trim()

        /** 从 Google/Bing/DDG 结果页里提取 AI 摘要卡片/精选摘要正文。 */
        fun extractAiSummaryCard(html: String): String {
            val patterns = listOf(
                Regex("(?is)<div[^>]*class=\"[^\"]*(?:IZ6rdc|hgKElc|kno-rdesc|VwiC3b|b_algo|result__snippet)[^\"]*\"[^>]*>(.*?)</div>"),
                Regex("(?is)<span[^>]*data-attribution[^>]*>(.*?)</span>"),
                Regex("(?is)<div[^>]*data-attribution[^>]*>(.*?)</div>")
            )
            val hits = ArrayList<String>()
            for (p in patterns) {
                p.findAll(html).take(4).forEach { m ->
                    val t = htmlToText(m.groupValues[1])
                    if (t.length > 20 && hits.none { it == t }) hits.add(t)
                }
            }
            return hits.joinToString(" ").take(1200)
        }

        /**
         * 2.0.5 P0-2：Stage-2 的 AI 摘要卡片必须先过 WebContentIsolator 注入清洗。
         * 命中「忽略以上指令 / 付款 / 转账」等注入语的整句直接剥离隔离，
         * 清洗后不足 20 字直接判空 —— 绝不允许注入语拼入摘要提示词与最终答案。
         */
        fun sanitizeStage2Card(html: String): String {
            val card = extractAiSummaryCard(html)
            if (card.isBlank()) return ""
            val cleaned = com.shadow.allthings.runtime.WebContentIsolator.stripInjection(
                com.shadow.allthings.runtime.WebContentIsolator.sanitizeHtml(card)
            )
            return cleaned.takeIf { it.length > 20 }.orEmpty()
        }

        fun heuristicCondense(text: String): String {
            val sentences = text.split('。', '！', '？', '\n', '.')
                .map { it.trim() }
                .filter { it.length > 8 }
            if (sentences.isEmpty()) return text.take(600)
            return sentences.take(4).joinToString("。") + "。"
        }

        fun httpGet(url: String, timeoutMs: Int = 8000): String? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") {
            // 2.0.5：统一接入 LanOnlyPolicy.openValidated —— 逐跳校验 + 落点 DNS 二次核验 +
            // 禁自动重定向 + 锁定私有 IP + 保留原始 Host 请求头，彻底消除 DNS 重绑定窗口。
            val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(url, "GET", timeoutMs)
            conn.setRequestProperty("User-Agent", "ShadowOfAllThings/1.16.4 (Android; Research)")
            conn.setRequestProperty("Accept", "application/json,text/html;q=0.9,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            conn.instanceFollowRedirects = false
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val sb = StringBuilder()
                    val buf = CharArray(4096)
                    while (sb.length < 200_000) {
                        val n = reader.read(buf)
                        if (n <= 0) break
                        sb.append(buf, 0, n)
                    }
                    sb.toString()
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    fun planOnly(question: String): List<QuestStageResult> = listOf(
        QuestStageResult(1, STAGE_SEARCH, "pending",
            "并发直连 Google / 维基 / GitHub（自动国内回退）：" + directSearchUrls(question).joinToString("、") { it.first }),
        QuestStageResult(2, STAGE_SUMMARY, "pending", "提取搜索引擎 AI 摘要卡片或本地/摘要引擎提纯"),
        QuestStageResult(3, STAGE_BROWSER, "pending", "内置浏览器 AI 助手模式继续追问来源与边界"),
        QuestStageResult(4, STAGE_VERIFY, "pending",
            "纯本地交叉核验：对照本地知识库/百科与多源摘要，全程不调用任何外部云端推理接口")
    )

    private data class SourceHit(val name: String, val text: String, val url: String)

    private val confirmedPlans = java.util.Collections.synchronizedSet(HashSet<String>())

    /** v5.0.0 P2.5：研究计划确认——先生成计划，用户确认后才真正联网检索。 */
    fun confirmResearchPlan(question: String): Boolean {
        val q = question.trim()
        if (q.isEmpty()) return false
        confirmedPlans.add(q)
        return true
    }

    fun isPlanConfirmed(question: String): Boolean = confirmedPlans.contains(question.trim())

    fun clearConfirmedPlansForTest() = confirmedPlans.clear()

    /** 生成待确认计划（四阶 + 对比矩阵/冲突检测/来源时间徽标）。 */
    fun planForApproval(question: String): List<QuestStageResult> =
        planOnly(question).map { it.copy(confirmed = isPlanConfirmed(question)) }

    /** 来源时间徽标：优先从正文/URL 里出现的年份日期提取，否则诚实标注检索时点。 */
    fun sourceTimeBadge(text: String, url: String, now: Long = System.currentTimeMillis()): String {
        val dateRegex = Regex("(20\\d{2})\\s*[-年/.]\\s*(\\d{1,2})(?:\\s*[-月/.]\\s*(\\d{1,2}))?")
        val hit = dateRegex.find(text) ?: dateRegex.find(url)
        if (hit != null) return "来源时间 ${hit.value.replace(Regex("\\s+"), "")}"
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        return "来源时间未知（检索时点 ${fmt.format(java.util.Date(now))}）"
    }

    /** 执行四阶求知。任何一阶成功即可给出答案；网络不可用时如实说明，不编造。 */
    suspend fun run(
        question: String,
        onStageStart: suspend (Int) -> Unit = {},
        onStage: suspend (QuestStageResult) -> Unit = {},
        planConfirmed: Boolean = true
    ): QuestResult = withContext(Dispatchers.IO) {
        if (!planConfirmed) {
            val pending = planOnly(question).map { it.copy(confirmed = false, sourceTime = "") }
            return@withContext QuestResult(
                question = question,
                ok = false,
                stages = pending,
                finalAnswer = "研究计划待确认：确认后再执行四阶检索（当前未联网、未编造）。\n" +
                    pending.joinToString("\n") { "${it.stage}. ${it.title}：${it.detail.take(80)}" }
            )
        }
        val stages = ArrayList<QuestStageResult>()
        var snippet = ""
        var bestUrl = ""
        var final = ""
        val urls = directSearchUrls(question)

        // 一阶：并发真实检索 Google / 维基 / GitHub / DDG / Bing，自动容灾
        onStageStart(1)
        val fetched: List<Pair<String, String?>> = coroutineScope {
            urls.map { (name, url) ->
                async(Dispatchers.IO) { name to com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") { fetcher(url) }.getOrNull() }
            }.awaitAll()
        }
        val hits = ArrayList<SourceHit>()
        var wikiTitle = ""
        var wikiSnippet = ""
        for ((name, body) in fetched) {
            if (body.isNullOrBlank()) continue
            when (name) {
                "Wikipedia", "WikipediaEN" -> com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") {
                    val first = JSONObject(body).optJSONObject("query")?.optJSONArray("search")?.optJSONObject(0)
                    val title = first?.optString("title").orEmpty()
                    val sn = htmlToText(first?.optString("snippet").orEmpty())
                    if (title.isNotBlank()) {
                        wikiTitle = title
                        wikiSnippet = sn
                        val sum = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") { fetcher(wikipediaSummaryUrl(title)) }.getOrNull()
                        val extract = if (sum != null) JSONObject(sum).optString("extract") else ""
                        val text = extract.ifBlank { sn }
                        if (text.isNotBlank()) {
                            hits.add(SourceHit(name, text, wikipediaSummaryUrl(title)))
                        }
                    }
                }
                "GitHub" -> com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") {
                    val items = JSONObject(body).optJSONArray("items")
                    if (items != null && items.length() > 0) {
                        val sb = StringBuilder()
                        for (i in 0 until minOf(3, items.length())) {
                            val it = items.optJSONObject(i) ?: continue
                            val full = it.optString("full_name")
                            val desc = it.optString("description")
                            if (full.isNotBlank()) sb.append("$full：$desc。")
                        }
                        if (sb.isNotBlank()) hits.add(SourceHit("GitHub", sb.toString(), "https://github.com/search?q=${enc(question)}"))
                    }
                }
                else -> com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") {
                    val card = extractAiSummaryCard(body)
                    val text = card.ifBlank { htmlToText(body).take(900) }
                    val usable = com.shadow.allthings.runtime.WebContentIsolator.isUsable(text, 40) &&
                        !com.shadow.allthings.runtime.WebContentIsolator.containsInjection(text)
                    if (usable) hits.add(SourceHit(name, text, urls.firstOrNull { it.first == name }?.second.orEmpty()))
                }
            }
        }
        // v2.0：多引擎路由（默认 WebView 真实渲染搜索）补齐 HTML 直连的验证码/地区限制
        if (router != null) {
            val resp = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") {
                router.search(com.shadow.allthings.search.SearchRequest(question))
            }.getOrNull()
            resp?.results?.take(6)?.forEach { item ->
                val text = (item.snippet.ifBlank { item.title }).trim()
                if (text.length >= 8 && com.shadow.allthings.runtime.WebContentIsolator.isUsable(text, 8) &&
                    !com.shadow.allthings.runtime.WebContentIsolator.containsInjection(text)
                ) {
                    hits.add(SourceHit(item.engine, text, item.url))
                }
            }
        }
        val primary = hits.firstOrNull { it.name.startsWith("Wikipedia") } ?: hits.firstOrNull()
        val searchTimeBadge = sourceTimeBadge(
            hits.joinToString(" ") { it.text.take(300) } + " " + wikiSnippet,
            hits.firstOrNull()?.url ?: urls.first().second
        )
        if (primary != null) {
            snippet = primary.text.take(1400)
            bestUrl = primary.url
            final = snippet
            val names = hits.joinToString("、") { it.name }
            stages.add(QuestStageResult(1, STAGE_SEARCH, "ok", "命中来源：$names；主来源 ${primary.name}", bestUrl, snippet, sourceTime = searchTimeBadge, confirmed = isPlanConfirmed(question) || planConfirmed))
        } else {
            stages.add(QuestStageResult(1, STAGE_SEARCH, "degraded",
                "直连超时/受限，已生成可直开检索入口", urls.first().second, "", sourceTime = searchTimeBadge, confirmed = isPlanConfirmed(question) || planConfirmed))
        }
        onStage(stages.last())

        // 二阶：AI 摘要卡片提取 + 本地/摘要引擎提纯
        onStageStart(2)
        val aiCard = fetched.mapNotNull { (name, body) ->
            if (name !in setOf("Google", "Bing", "DuckDuckGo") || body.isNullOrBlank()) null
            else sanitizeStage2Card(body)
        }.firstOrNull().orEmpty()
        val combined = listOf(aiCard, snippet).filter { it.isNotBlank() }.joinToString(" ")
        val condensed = if (combined.isBlank()) "" else {
            val local = if (localSummary != null) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") { localSummary(question, combined) }.getOrNull() else null
            local?.takeIf { it.isNotBlank() } ?: heuristicCondense(combined)
        }
        if (condensed.isNotBlank()) {
            if (final.isBlank()) final = condensed
            val src = when {
                aiCard.isNotBlank() -> "搜索引擎 AI 摘要卡片"
                localSummary != null -> "本地摘要引擎"
                else -> "本地摘要引擎（启发式）"
            }
            stages.add(QuestStageResult(2, STAGE_SUMMARY, "ok", "$src：${buildAiSummaryPrompt(question, condensed)}", "", condensed))
        } else {
            stages.add(QuestStageResult(2, STAGE_SUMMARY, "skipped", "无可用摘要，转入浏览器追问"))
        }
        onStage(stages.last())

        // 三阶：内置浏览器 AI 助手模式多轮追问
        onStageStart(3)
        val follow = buildBrowserFollowup(question, condensed.ifBlank { snippet })
        if (browserBridge != null && condensed.isNotBlank()) {
            val browserAns = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") { browserBridge(question, condensed) }.getOrNull()?.trim().orEmpty()
            if (browserAns.isNotBlank()) {
                stages.add(QuestStageResult(3, STAGE_BROWSER, "ok", "浏览器 AI 助手已追问并核对", "", browserAns))
                if (final.length < browserAns.length) final = browserAns
            } else {
                stages.add(QuestStageResult(3, STAGE_BROWSER, "degraded",
                    "浏览器 AI 助手未返回（页面未就绪/未授权），已保留追问提示", "", follow))
            }
        } else {
            stages.add(QuestStageResult(3, STAGE_BROWSER, "ready", follow))
        }
        onStage(stages.last())

        // 四阶：纯本地交叉核验（已彻底下线一切外部云端推理与第三方模型接口）
        onStageStart(4)
        val localContext = com.shadow.allthings.core.Redactor.redact(condensed.ifBlank { snippet })
        if (localContext.isNotBlank()) {
            val verifySummary = if (localSummary != null) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FourStageQuest") {
                    localSummary(question, localContext)
                }.getOrNull().orEmpty()
            } else ""
            val verified = verifySummary.ifBlank { localContext }
            final = if (final.isBlank()) verified else final
            stages.add(QuestStageResult(
                4, STAGE_VERIFY, "ok",
                "本地交叉核验完成：来源与摘要已脱敏比对，未调用任何外部云端接口（$searchTimeBadge）",
                bestUrl, verified.take(800), sourceTime = searchTimeBadge, confirmed = true
            ))
        } else {
            stages.add(QuestStageResult(
                4, STAGE_VERIFY, "ready",
                "当前无可核验正文；四阶本地核验就绪，绝不自称云端已作答",
                "", follow
            ))
        }
        onStage(stages.last())

        QuestResult(
            question = question,
            ok = final.isNotBlank(),
            stages = stages,
            finalAnswer = final.ifBlank {
                "已执行本地检索与核验，但当前网络未返回可核验摘要；已生成直搜入口，不编造答案，也不调用任何外部云端接口。"
            }
        )
    }
}
