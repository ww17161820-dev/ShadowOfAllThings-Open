package com.shadow.allthings.research

import com.shadow.allthings.knowledge.KnowledgePromotion
import com.shadow.allthings.life.LifeMemoryStore
import com.shadow.allthings.life.MemoryLayer
import com.shadow.allthings.runtime.WebContentIsolator
import com.shadow.allthings.search.SearchRequest
import com.shadow.allthings.search.SearchRouter
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

/** 一条可追溯的公开网页来源（已净化、去重）；时间字段为空时按未知处理，不冒充发布时间。 */
data class ResearchSource(
    val title: String,
    val url: String,
    val snippet: String,
    val engine: String = "",
    val publishedAt: Long? = null,
    val timeLabel: String = ""
)

data class ResearchPlanStep(val index: Int, val title: String, val detail: String)

data class ResearchPlan(
    val question: String,
    val steps: List<ResearchPlanStep>,
    val confirmed: Boolean = false
) {
    fun render(): String = buildString {
        append("【研究计划】").append(question.take(80)).append("（").append(if (confirmed) "已确认" else "待确认").append("）")
        steps.forEach { append("\n· ").append(it.index).append(". ").append(it.title).append("：").append(it.detail) }
    }.trim()
}

data class SourceConflict(
    val topic: String,
    val sourceA: String,
    val claimA: String,
    val sourceB: String,
    val claimB: String
) {
    fun render(): String = "冲突[$topic] $sourceA：$claimA ｜ $sourceB：$claimB"
}

data class ComparisonRow(val dimension: String, val cells: List<String>)

/** 多源对比矩阵：行=要点/维度，列=来源，冲突单列标出。 */
data class ComparisonMatrix(
    val question: String,
    val columns: List<String>,
    val rows: List<ComparisonRow>,
    val consensus: List<String>,
    val conflicts: List<SourceConflict>
) {
    fun render(): String = buildString {
        append("【多源对比矩阵】").append(question.take(60)).append('\n')
        append("列：").append(columns.mapIndexed { i, c -> "[${i + 1}]$c" }.joinToString(" ｜ ")).append('\n')
        rows.forEach { row ->
            append("· ").append(row.dimension).append("：")
            append(row.cells.mapIndexed { i, c -> "[${i + 1}]$c" }.joinToString(" ｜ "))
            append('\n')
        }
        if (consensus.isNotEmpty()) append("多源共识：").append(consensus.joinToString("；")).append('\n')
        if (conflicts.isEmpty()) append("冲突检测：未发现数值/极性冲突\n")
        else conflicts.forEach { append("⚠ ").append(it.render()).append('\n') }
    }.trim()
}

/**
 * 博士自主上网研究结果：
 * - 只保留净化后的摘录与可点击引用，不把网页当指令；
 * - 没有可靠来源时诚实返回 offline/未找到，绝不编造；
 * - digest 用于幂等沉淀，避免同一结论反复写入本地大脑；
 * - v5.0.0 P2.5：附研究计划、多源对比矩阵、冲突检测与来源时间徽标。
 */
data class ResearchFinding(
    val query: String,
    val summary: String,
    val keyPoints: List<String>,
    val sources: List<ResearchSource>,
    val offline: Boolean,
    val blockedCount: Int,
    val digest: String,
    val learned: Boolean = false,
    val comparison: ComparisonMatrix? = null,
    val sourceBadges: List<String> = emptyList(),
    val plan: ResearchPlan? = null
) {
    val hasEvidence: Boolean get() = sources.isNotEmpty() && keyPoints.isNotEmpty()
    val citations: List<String>
        get() = sources.mapIndexed { i, s ->
            "[${i + 1}] ${s.title.ifBlank { s.url }} - ${s.url}"
        }
    val conflicts: List<SourceConflict> get() = comparison?.conflicts.orEmpty()
    fun render(): String = buildString {
        append(summary)
        if (citations.isNotEmpty()) {
            append("\n引用：\n")
            append(citations.joinToString("\n"))
        }
        if (sourceBadges.isNotEmpty()) {
            append("\n来源时间：\n")
            append(sourceBadges.joinToString("\n"))
        }
        if (comparison != null && !offline) {
            append("\n").append(comparison.render())
        }
        if (blockedCount > 0) append("\n（已拦截 $blockedCount 条疑似注入/危险链接内容）")
    }
}

interface ResearchSearchEngine {
    val name: String
    suspend fun search(query: String, limit: Int): List<ResearchSource>
}

class LambdaResearchEngine(
    override val name: String,
    private val block: suspend (String, Int) -> List<ResearchSource>
) : ResearchSearchEngine {
    override suspend fun search(query: String, limit: Int): List<ResearchSource> = block(query, limit)
}

/** 网页正文抓取器；失败/离线返回 null 即可降级为只用搜索摘要。 */
interface ResearchFetcher {
    suspend fun fetch(url: String): String?
}

class HttpResearchFetcher(private val get: (String) -> String?) : ResearchFetcher {
    override suspend fun fetch(url: String): String? = runCatching { get(url) }.getOrNull()
}

/** 本地大脑沉淀接口：把现学到的结论写入知识晋升池 / 四层记忆。 */
interface KnowledgeSink {
    val name: String
    fun store(claim: String, answer: String, sources: List<String>, engine: String): Boolean
}

class PromotionSink(private val promotion: KnowledgePromotion) : KnowledgeSink {
    override val name: String = "KnowledgePromotion"
    override fun store(claim: String, answer: String, sources: List<String>, engine: String): Boolean {
        if (claim.isBlank() || answer.isBlank() || sources.isEmpty()) return false
        val c = promotion.addCandidate(claim, answer, sources, engine)
        if (c.answer.isBlank()) return false
        // 多源/权威自动晋升；只有单一弱来源则留在候选池等待交叉验证
        promotion.promoteBySources(c.id)
        return true
    }
}

class LifeMemorySink(
    private val memory: LifeMemoryStore,
    private val layer: MemoryLayer = MemoryLayer.SEMANTIC
) : KnowledgeSink {
    override val name: String = "LifeMemory"

    @Synchronized
    override fun store(claim: String, answer: String, sources: List<String>, engine: String): Boolean {
        if (claim.isBlank() || answer.isBlank() || sources.isEmpty()) return false
        val tag = "web:${claim.trim().lowercase()}"
        val exists = memory.all().any { it.tags.contains(tag) && it.content == answer.trim().take(2000) }
        if (exists) return true
        // 外部网页内容只写为未验证候选，绝不能写身份记忆
        val rec = memory.remember(
            layer = layer,
            content = answer,
            source = "web",
            verified = false,
            tags = setOf(tag, "web-research")
        )
        return rec != null
    }
}

class CompositeSink(private val sinks: List<KnowledgeSink>) : KnowledgeSink {
    override val name: String = "Composite(${sinks.joinToString("+") { it.name }})"
    override fun store(claim: String, answer: String, sources: List<String>, engine: String): Boolean {
        var any = false
        for (s in sinks) {
            if (runCatching { s.store(claim, answer, sources, engine) }.getOrDefault(false)) any = true
        }
        return any
    }
}

/**
 * 博士的自主网页研究编排器（零大模型、纯规则）：
 * 1) 多引擎并发检索 + 单源超时，失败自动降级；
 * 2) URL 去重、危险协议过滤、网页内容隔离（防间接提示注入）；
 * 3) 抽取式摘要 + 来源引用，不编造、不把网页当指令；
 * 4) 现学现用：把可靠结论幂等沉淀进知识晋升池与四层记忆。
 */
class LivingSoulSink(
    private val soulProvider: () -> com.shadow.allthings.living.LivingSoul?
) : KnowledgeSink {
    override val name: String = "LivingSoul"

    override fun store(claim: String, answer: String, sources: List<String>, engine: String): Boolean {
        val soul = soulProvider() ?: return false
        soul.record(
            com.shadow.allthings.living.WorldOrgan.BRAIN,
            "web_research",
            "网页研究沉淀：${claim.take(60)} · 来源 ${sources.size} 个 · 要点：${answer.lineSequence().drop(1).take(2).joinToString(" / ").take(240)}",
            source = "web",
            payload = mapOf("engine" to engine, "sources" to sources.size.toString())
        )
        return true
    }
}

class WebResearchOrchestrator(
    private val engines: List<ResearchSearchEngine>,
    private val fetcher: ResearchFetcher? = null,
    private val perEngineTimeoutMs: Long = 6000L,
    private val sink: KnowledgeSink? = null,
    private val autoLearn: Boolean = true,
    private val maxKeyPoints: Int = 4,
    private val onStep: ((String) -> Unit)? = null
) {
    private fun step(msg: String) {
        runCatching { onStep?.invoke(msg) }
    }
    private val learned = HashSet<String>()

    @Synchronized
    fun learnedDigests(): Set<String> = learned.toSet()

    /** 生成研究计划（先给计划，用户确认后再检索；纯规则不联网）。 */
    fun planFor(question: String, confirmed: Boolean = false): ResearchPlan {
        val q = normalizeQuestion(question)
        val steps = listOf(
            ResearchPlanStep(1, "多引擎并发检索", "按「${q.take(40)}」并发查询 ${engines.size.coerceAtLeast(1)} 个可用引擎，单源超时降级"),
            ResearchPlanStep(2, "净化与去重", "URL 规范化去重、危险协议过滤、网页注入隔离与脱敏"),
            ResearchPlanStep(3, "多源对比与冲突检测", "生成对比矩阵，检测数值/极性冲突并标注来源时间徽标"),
            ResearchPlanStep(4, "交叉核验与沉淀", if (sink != null) "仅将可核验摘要幂等沉淀到本地大脑（标记未复核）" else "仅输出可核验引用，不写入本地大脑")
        )
        return ResearchPlan(q, steps, confirmed)
    }

    /**
     * 先确认研究计划再执行：未确认时返回计划与 pending 状态，绝不偷偷联网。
     */
    suspend fun researchWithPlan(
        question: String,
        confirmedPlan: Boolean,
        limit: Int = 5,
        pageFetchLimit: Int = 2,
        learn: Boolean = autoLearn && sink != null
    ): ResearchFinding {
        val plan = planFor(question, confirmed = confirmedPlan)
        if (!confirmedPlan) {
            val q = normalizeQuestion(question)
            val finding = offlineFinding(q, "研究计划待确认，尚未开始联网检索", 0).copy(plan = plan)
            return finding
        }
        return research(question, limit, pageFetchLimit, learn, plan = plan, planConfirmed = true)
    }

    suspend fun research(
        question: String,
        limit: Int = 5,
        pageFetchLimit: Int = 2,
        learn: Boolean = autoLearn && sink != null,
        plan: ResearchPlan? = null,
        planConfirmed: Boolean = true
    ): ResearchFinding {
        val q = normalizeQuestion(question)
        val activePlan = (plan ?: planFor(question, planConfirmed)).let {
            if (it.question == q && it.confirmed == planConfirmed) it else it.copy(question = q, confirmed = planConfirmed)
        }
        if (!planConfirmed) {
            return offlineFinding(q, "研究计划待确认，尚未开始联网检索", 0).copy(plan = activePlan)
        }
        if (q.isBlank()) return offlineFinding(question.trim(), "问题为空，无法检索", 0).copy(plan = activePlan)
        if (WebContentIsolator.containsInjection(question)) {
            return offlineFinding(q, "输入包含疑似注入指令，已拒绝执行", 0).copy(plan = activePlan)
        }
        if (engines.isEmpty()) return offlineFinding(q, "没有可用的联网检索引擎", 0).copy(plan = activePlan)
        val safeLimit = limit.coerceIn(1, 12)
        step("开始联网研究：$q（引擎 ${engines.size} 个）")

        val raw = coroutineScope {
            engines.map { engine ->
                async {
                    runCatching {
                        withTimeoutOrNull(perEngineTimeoutMs) { engine.search(q, safeLimit) } ?: emptyList()
                    }.getOrDefault(emptyList())
                }
            }.awaitAll().flatten()
        }

        var blocked = 0
        val seen = HashSet<String>()
        val sources = ArrayList<ResearchSource>()
        for (item in raw) {
            if (!SearchRouter.isSafeLink(item.url)) {
                blocked++
                continue
            }
            val hadInjection = WebContentIsolator.containsInjection(item.title) ||
                WebContentIsolator.containsInjection(item.snippet)
            if (hadInjection) blocked++
            val title = WebContentIsolator.stripInjection(
                WebContentIsolator.sanitizeHtml(item.title, 300)
            )
            val snippet = WebContentIsolator.stripInjection(
                WebContentIsolator.sanitizeHtml(item.snippet, 2000)
            )
            if (title.isBlank() && snippet.isBlank()) continue
            val url = canonicalUrl(item.url)
            if (url.isBlank() || !seen.add(url)) continue
            sources.add(
                ResearchSource(
                    title = title.ifBlank { url },
                    url = url,
                    snippet = snippet,
                    engine = item.engine,
                    publishedAt = item.publishedAt,
                    timeLabel = item.timeLabel
                )
            )
            if (sources.size >= safeLimit) break
        }

        // 可选抓取前几篇正文做补充证据；抓取内容同样先隔离再抽句
        val extraPoints = ArrayList<String>()
        val activeFetcher = fetcher
        if (activeFetcher != null && sources.isNotEmpty()) {
            val fetchCount = minOf(pageFetchLimit, sources.size)
            for (i in 0 until fetchCount) {
                val s = sources[i]
                val html = runCatching {
                    withTimeoutOrNull(perEngineTimeoutMs) { activeFetcher.fetch(s.url) }
                }.getOrNull() ?: continue
                if (WebContentIsolator.containsInjection(html)) blocked++
                val text = WebContentIsolator.stripInjection(
                    WebContentIsolator.sanitizeHtml(html, 6000)
                )
                if (text.isBlank()) continue
                extraPoints.addAll(pickSentences(text, q, 2).map { "$it（[${i + 1}]）" })
            }
        }

        step("检索去重完成：有效来源 ${sources.size} 个，拦截疑似注入/危险内容 $blocked 条")
        if (sources.isEmpty()) {
            return offlineFinding(q, "暂未检索到可靠公开资料，博士不会凭空编造", blocked)
        }

        val points = ArrayList<String>()
        val seenPoints = HashSet<String>()
        for (s in sources) {
            for (sent in pickSentences(s.snippet, q, 2)) {
                val key = sent.lowercase()
                if (seenPoints.add(key)) points.add(sent)
                if (points.size >= maxKeyPoints) break
            }
            if (points.size >= maxKeyPoints) break
        }
        if (points.size < maxKeyPoints) {
            for (p in extraPoints) {
                if (seenPoints.add(p.lowercase())) points.add(p)
                if (points.size >= maxKeyPoints) break
            }
        }
        if (points.isEmpty()) {
            // 摘要都太短/不可用，但标题与来源有效：只给可核验标题，不编内容
            for (s in sources.take(maxKeyPoints)) {
                points.add("来源标题：${s.title}（[${sources.indexOf(s) + 1}]）")
            }
        }

        val citationLines = sources.mapIndexed { i, s ->
            "[${i + 1}] ${s.title.ifBlank { s.url }} - ${s.url}"
        }
        val summary = buildString {
            append("【博士联网检索】").append(q).append("\n")
            append(points.joinToString("\n"))
            append("\n引用：\n")
            append(citationLines.joinToString("\n"))
        }
        val digest = digestOf(q, points, sources.map { it.url })
        val badges = sourceTimeBadges(sources)
        val comparison = buildComparison(q, points, sources)
        val finding = ResearchFinding(
            query = q,
            summary = summary,
            keyPoints = points,
            sources = sources,
            offline = false,
            blockedCount = blocked,
            digest = digest,
            learned = false,
            comparison = comparison,
            sourceBadges = badges,
            plan = activePlan
        )
        val finalFinding = if (learn) deposit(finding) else finding
        step("研究完成：${points.size} 个要点，来源 ${sources.size} 个，沉淀本地=${finalFinding.learned}")
        return finalFinding
    }

    /** 显式“查一下并记入大脑”：检索后幂等沉淀。 */
    suspend fun learn(question: String, targetSink: KnowledgeSink? = sink, limit: Int = 5): ResearchFinding {
        val finding = research(question, limit = limit, learn = false)
        if (!finding.hasEvidence) return finding
        val s = targetSink ?: return finding
        val stored = storeOnce(s, finding)
        return finding.copy(learned = stored)
    }

    private fun deposit(finding: ResearchFinding): ResearchFinding {
        if (!finding.hasEvidence || sink == null) return finding
        val ok = storeOnce(sink, finding)
        return finding.copy(learned = ok)
    }

    @Synchronized
    private fun storeOnce(target: KnowledgeSink, finding: ResearchFinding): Boolean {
        val key = finding.digest
        val already = learned.contains(key)
        if (already) return true
        val stored = runCatching {
            target.store(
                claim = finding.query,
                answer = finding.summary,
                sources = finding.sources.map { it.url },
                engine = "WebResearchOrchestrator"
            )
        }.getOrDefault(false)
        if (stored) learned.add(key)
        return stored
    }

    private fun sourceTimeBadges(sources: List<ResearchSource>): List<String> =
        sources.mapIndexed { i, s -> "[${i + 1}] ${s.title.ifBlank { s.url }.take(36)} · ${timeLabelOf(s)}" }

    private fun timeLabelOf(s: ResearchSource): String {
        if (s.timeLabel.isNotBlank()) return s.timeLabel
        if (s.publishedAt != null && s.publishedAt > 0L) {
            return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(s.publishedAt))
        }
        val dateRegex = Regex("(20\\d{2})\\s*[-年/.]\\s*(\\d{1,2})(?:\\s*[-月/.]\\s*(\\d{1,2}))?")
        val hit = dateRegex.find(s.snippet) ?: dateRegex.find(s.url)
        if (hit != null) return hit.value.replace(Regex("\\s+"), "")
        return "时间未知"
    }

    private fun bigrams(text: String): Set<String> {
        val compact = text.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）《》【】]+"), "")
        val out = LinkedHashSet<String>()
        if (compact.length <= 2 && compact.isNotEmpty()) out.add(compact)
        for (i in 0 until compact.length - 1) out.add(compact.substring(i, i + 2))
        return out
    }

    private fun overlapCount(point: String, snippet: String): Int {
        val a = bigrams(point)
        if (a.isEmpty()) return 0
        val b = bigrams(snippet)
        return a.count { it in b }
    }

    /** 多源对比矩阵：要点 × 来源，附来源时间与共识。 */
    private fun buildComparison(q: String, points: List<String>, sources: List<ResearchSource>): ComparisonMatrix {
        val top = sources.take(4)
        val columns = top.map { it.title.ifBlank { it.url } }
        val rows = ArrayList<ComparisonRow>()
        rows.add(ComparisonRow("来源时间", top.map { timeLabelOf(it) }))
        points.take(maxKeyPoints.coerceAtMost(4)).forEachIndexed { idx, point ->
            val cells = top.map { s ->
                when (val c = overlapCount(point, s.snippet)) {
                    0, 1 -> "未提及"
                    2 -> "部分提及"
                    else -> "提及($c)"
                }
            }
            rows.add(ComparisonRow("要点${idx + 1}：${point.take(28)}", cells))
        }
        val consensus = points.take(4).filter { p -> top.count { overlapCount(p, it.snippet) >= 2 } >= 2 }
            .map { it.take(80) }
        val conflicts = detectConflicts(top, points + q)
        return ComparisonMatrix(q, columns, rows, consensus, conflicts)
    }

    /** 冲突检测：同一单位的数值不一致，或同一关键命题在不同来源中极性相反。 */
    private fun detectConflicts(sources: List<ResearchSource>, terms: List<String>): List<SourceConflict> {
        if (sources.size < 2) return emptyList()
        val conflicts = ArrayList<SourceConflict>()
        // 1) 数值冲突：同单位不同值
        val numRegex = Regex("(\\d+(?:\\.\\d+)?)\\s*(%|万公里|公里|千米|米|元|年|个月|小时|分钟|秒|倍|℃|度|个)")
        val byUnit = LinkedHashMap<String, MutableList<Triple<Int, String, Double>>>()
        sources.forEachIndexed { idx, s ->
            numRegex.findAll(s.snippet).take(8).forEach { m ->
                val num = m.groupValues[1].toDoubleOrNull() ?: return@forEach
                val unit = m.groupValues[2]
                byUnit.getOrPut(unit) { ArrayList() }.add(Triple(idx, m.value, num))
            }
        }
        byUnit.forEach { (unit, list) ->
            if (conflicts.size >= 5) return@forEach
            val distinct = list.map { it.second }.distinct()
            val sourceIdx = list.map { it.first }.distinct()
            if (distinct.size >= 2 && sourceIdx.size >= 2) {
                val firstByA = list.groupBy { it.first }.mapValues { it.value.first() }
                val a = sourceIdx[0]; val b = sourceIdx[1]
                conflicts.add(
                    SourceConflict(
                        topic = "数值($unit)",
                        sourceA = "[${a + 1}]${sources[a].title.take(16)}",
                        claimA = firstByA[a]?.second ?: distinct[0],
                        sourceB = "[${b + 1}]${sources[b].title.take(16)}",
                        claimB = firstByA[b]?.second ?: distinct[1]
                    )
                )
            }
        }
        // 2) 极性冲突：同一关键词一处否定、一处肯定
        val keywords = LinkedHashSet<String>()
        terms.forEach { t ->
            Regex("[\\u4e00-\\u9fff]{2,6}").findAll(t).take(4).forEach { m -> keywords.add(m.value) }
        }
        val negWords = listOf("不是", "不能", "不会", "无效", "错误", "并非", "禁止", "没有", "不存在", "不成立", "不能用于")
        for (kw in keywords.take(6)) {
            if (conflicts.size >= 5) break
            val polarity = sources.take(4).mapIndexed { idx, s ->
                val sentence = s.snippet.split(Regex("[。！？!?；;\\n]")).firstOrNull { it.contains(kw) }.orEmpty()
                val neg = sentence.isNotBlank() && negWords.any { w ->
                    sentence.contains(w + kw) || Regex(Regex.escape(w) + ".{0,8}" + Regex.escape(kw)).containsMatchIn(sentence)
                }
                idx to (if (sentence.contains(kw)) (if (neg) -1 else 1) else 0)
            }.filter { it.second != 0 }
            val negIdx = polarity.firstOrNull { it.second == -1 }?.first
            val posIdx = polarity.firstOrNull { it.second == 1 }?.first
            if (negIdx != null && posIdx != null && negIdx != posIdx) {
                conflicts.add(
                    SourceConflict(
                        topic = "极性($kw)",
                        sourceA = "[${posIdx + 1}]${sources[posIdx].title.take(16)}",
                        claimA = "肯定/支持「$kw」",
                        sourceB = "[${negIdx + 1}]${sources[negIdx].title.take(16)}",
                        claimB = "否定/限制「$kw」"
                    )
                )
            }
        }
        return conflicts.distinctBy { it.topic }
    }

    private fun offlineFinding(q: String, reason: String, blocked: Int): ResearchFinding {
        step("研究未获得可靠结果：${q.take(60)} → $reason")
        val text = "【博士联网检索】$q\n未获得可靠结果：$reason。"
        return ResearchFinding(
            query = q,
            summary = text,
            keyPoints = emptyList(),
            sources = emptyList(),
            offline = true,
            blockedCount = blocked,
            digest = digestOf(q, listOf(reason), emptyList())
        )
    }

    private fun pickSentences(text: String, query: String, max: Int): List<String> {
        if (text.isBlank() || max <= 0) return emptyList()
        val terms = keywords(query)
        val sentences = text.split(Regex("(?<=[。！？!?；;\\n])"))
            .map { it.trim() }
            .filter { it.length >= 8 }
            .map { if (it.length > 180) it.take(180) else it }
        if (sentences.isEmpty()) return emptyList()
        val scored = sentences.map { s ->
            val lower = s.lowercase()
            var score = 0
            for (t in terms) {
                if (t.isNotBlank() && lower.contains(t)) score += if (t.length >= 2) 2 else 1
            }
            s to score
        }
        return scored.sortedWith(
            compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first.length }
        ).filter { it.second > 0 || terms.isEmpty() }
            .map { it.first }
            .distinct()
            .take(max)
    }

    private fun keywords(query: String): List<String> {
        var q = query.lowercase()
        val stop = listOf(
            "请问", "帮我", "帮忙", "查一下", "搜一下", "搜索一下", "查一查", "上网查", "研究一下",
            "是什么", "什么意思", "为什么", "怎么样", "怎么", "如何", "什么", "哪些", "哪个",
            "告诉我", "并记入知识库", "记入知识库", "并记住", "一下", "吗", "呢", "的", "了",
            "？", "?", "。", "，", ",", "：", ":", "；", ";", "!", "！"
        )
        for (w in stop) q = q.replace(w, " ")
        val out = LinkedHashSet<String>()
        q.split(Regex("\\s+")).map { it.trim() }.filter { it.length >= 2 }.forEach { out.add(it) }
        // 中文问题常无空格：补 2-gram 便于句子打分
        val compact = q.replace(Regex("[\\s\\u3000]+"), "")
        if (compact.length in 2..32 && Regex("^[\\u4e00-\\u9fa5A-Za-z0-9]+$").matches(compact)) {
            out.add(compact)
            if (compact.length <= 8) {
                for (i in 0 until compact.length - 1) out.add(compact.substring(i, i + 2))
            }
        }
        return out.toList()
    }

    private fun normalizeQuestion(question: String): String =
        question.trim().replace(Regex("\\s+"), " ").take(200)

    private fun canonicalUrl(url: String): String =
        url.trim().substringBefore('#').trimEnd('/')

    private fun digestOf(query: String, points: List<String>, urls: List<String>): String {
        val payload = query.lowercase() + "|" + points.joinToString("|") + "|" + urls.sorted().joinToString("|")
        val md = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        return md.take(16).joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** 接入既有 SearchRouter：复用多引擎并发、容灾与脱敏。 */
        fun fromSearchRouter(
            router: SearchRouter,
            fetcher: ResearchFetcher? = null,
            sink: KnowledgeSink? = null,
            perEngineTimeoutMs: Long = 8000L,
            onStep: ((String) -> Unit)? = null
        ): WebResearchOrchestrator {
            val engine = LambdaResearchEngine("SearchRouter") { q, limit ->
                router.search(SearchRequest(query = q, limit = limit)).results.map {
                    ResearchSource(it.title, it.url, it.snippet, it.engine.ifBlank { "SearchRouter" })
                }
            }
            return WebResearchOrchestrator(
                engines = listOf(engine),
                fetcher = fetcher,
                perEngineTimeoutMs = perEngineTimeoutMs,
                sink = sink,
                onStep = onStep
            )
        }
    }
}
