package com.shadow.allthings.living

import com.shadow.allthings.digital.AutonomyGovernor
import com.shadow.allthings.digital.AutonomyRequest
import com.shadow.allthings.digital.DigitalPersona
import com.shadow.allthings.lab.FirstLevelDiscipline
import com.shadow.allthings.lab.UniversalDisciplineEngine
import com.shadow.allthings.living.argument.ArgumentAuditReport
import com.shadow.allthings.living.argument.ArgumentEngine
import com.shadow.allthings.living.argument.ArgumentGraph
import com.shadow.allthings.living.argument.Claim
import com.shadow.allthings.living.argument.Counterexample
import java.util.Locale

/** 议会席位角色：学科议员 + 魔鬼代言人 + 跨学科翻译官 + 伦理安全议员 + 主持元魂。 */
enum class CouncilSeat(val label: String) {
    DISCIPLINE("学科议员"),
    DEVIL_ADVOCATE("魔鬼代言人"),
    TRANSLATOR("跨学科翻译官"),
    ETHICS_SAFETY("伦理安全议员"),
    META_SOUL("主持元魂")
}

/** 一位议会成员的独立陈述：立场、证据、假设、反例、未知、置信度、执业边界、可证伪测试。 */
data class CouncilSpeech(
    val seat: CouncilSeat,
    val speaker: String,
    val discipline: String = "",
    val stance: String,
    val evidence: String,
    val assumptions: List<String> = emptyList(),
    val counterexample: String = "",
    val unknown: String = "",
    val confidence: Double = 0.5,
    val boundary: String = "",
    val falsifiableTest: String = "",
    // 4.3.0 全学科主科席位与可组合论证图
    val seatId: String = "",
    val category: String = "",
    val formulaRefs: List<String> = emptyList(),
    val kbWeight: Float = 0f,
    val claims: List<Claim> = emptyList(),
    val rebuts: List<String> = emptyList(),
    val counterexamples: List<Counterexample> = emptyList()
) {
    fun render(): String = buildString {
        append("·【").append(seat.label).append("｜").append(speaker).append("】")
        if (discipline.isNotBlank()) append("（").append(discipline).append("）")
        append("\n  立场：").append(stance)
        append("\n  证据：").append(evidence)
        if (assumptions.isNotEmpty()) append("\n  假设：").append(assumptions.joinToString("；"))
        if (counterexample.isNotBlank()) append("\n  反例/漏洞：").append(counterexample)
        append("\n  明确不知道：").append(unknown.ifBlank { "我不知道：缺少可验证的一手证据" })
        append("\n  置信度：").append((confidence * 100).toInt()).append("%")
        if (boundary.isNotBlank()) append("｜执业边界：").append(boundary)
        if (falsifiableTest.isNotBlank()) append("\n  便宜测试：").append(falsifiableTest)
    }
}

/** 行动审查：权限、风险、可逆性、验证与回滚。 */
data class CouncilActionReview(
    val permitted: Boolean,
    val requiresConfirmation: Boolean,
    val effectiveLevel: String,
    val risks: List<String>,
    val reversible: Boolean,
    val verification: String,
    val rollback: String,
    val note: String
) {
    fun render(): String = buildString {
        append("行动审查：").append(if (permitted) "可执行" else if (requiresConfirmation) "需人工确认" else "暂缓")
        append("（").append(effectiveLevel).append("）")
        append("｜风险：").append(risks.joinToString("、").ifBlank { "未见显著高风险" })
        append("｜可逆=").append(reversible)
        append("｜验证：").append(verification)
        append("｜回滚：").append(rollback)
        append("｜").append(note)
    }
}

/** 一次完整博士议会会诊结果。 */
data class CouncilBriefing(
    val question: String,
    val deep: Boolean,
    val seats: List<CouncilSpeech>,
    val devilAdvocate: CouncilSpeech,
    val translator: CouncilSpeech,
    val ethics: CouncilSpeech,
    val host: CouncilSpeech,
    val convergence: String,
    val consensusConfidence: Double,
    val unknowns: List<String>,
    val dissent: List<String>,
    val actionReview: CouncilActionReview,
    val elapsedMs: Long = 0L,
    val at: Long = System.currentTimeMillis(),
    // 4.3.0 可组合论证图 + 审计报告（旧构造与 renderText 保持兼容）
    val argumentGraph: ArgumentGraph? = null,
    val argumentAudit: ArgumentAuditReport? = null,
    // v5.0.0 P2 全库分层因果索引子图
    val causal: com.shadow.allthings.graph.CausalSubgraph? = null
) {
    val totalSeats: Int get() = seats.size + 4

    fun seatsLine(): String =
        seats.joinToString("、") { it.speaker } + " + 魔鬼代言人、跨学科翻译官、伦理安全议员、主持元魂"

    /** 论证链/证据来源/反例/可证伪测试展开文本，供圆桌 UI 与单测使用。 */
    fun renderArgumentsText(): String {
        val graph = argumentGraph ?: return ""
        val report = argumentAudit ?: ArgumentAuditReport(
            issues = emptyList(),
            downgradedClaimIds = graph.claims.filter { it.downgradedToHypothesis }.map { it.id },
            cycles = emptyList(),
            contradictions = emptyList(),
            unknownCount = graph.unknownPoints.size
        )
        return ArgumentEngine.renderDetails(graph, report)
    }

    /** 议会圆桌展示文本：所有发言 + 元魂收敛 + 明确不知道的部分 + 行动审查。 */
    fun renderText(): String = buildString {
        append("【博士议会 · 多学科会诊】")
        append("议题：").append(question.take(120))
        append("｜席位：").append(seats.size).append(" 位学科议员 + 4 位特别席位（共 ").append(totalSeats).append(" 席）")
        append("｜耗时 ").append(elapsedMs).append("ms\n")
        append("参与议员：").append(seatsLine()).append("\n\n")
        append("【各科观点】\n")
        seats.forEach { append(it.render()).append("\n\n") }
        append("【交叉质询与特别席位】\n")
        append(devilAdvocate.render()).append("\n\n")
        append(translator.render()).append("\n\n")
        append(ethics.render()).append("\n\n")
        append("【主持元魂收敛】\n")
        append(host.render()).append("\n\n")
        append("【元魂收敛方案】\n").append(convergence).append("\n")
        append("综合置信度：").append((consensusConfidence * 100).toInt()).append("%（可被新证据推翻的暂定结论）\n")
        if (dissent.isNotEmpty()) append("保留分歧：").append(dissent.joinToString("；")).append("\n")
        append("\n【明确不知道的部分】\n")
        unknowns.distinct().take(6).forEach { append("· ").append(it).append("\n") }
        causal?.takeIf { !it.isEmpty }?.let { c ->
            append("\n【分层因果子图】").append(c.summary).append("\n")
            c.edges.take(6).forEach { e ->
                append("· ").append(e.from).append(" --").append(e.relation).append("--> ").append(e.to).append("\n")
            }
            c.paths.filter { it.size >= 2 }.take(2).forEach { p ->
                append("· 多跳路径：").append(p.joinToString(" → ")).append("\n")
            }
        }
        append("\n【").append(actionReview.render()).append("】")
    }.trim()
}

/**
 * 博士议会与多学科会诊引擎：
 * 复用全学科总引擎（14 门类 118 一级学科 + 公式 + 职业卡边界），
 * 对复杂问题自动调度 3–7 位学科议员 + 魔鬼代言人 + 跨学科翻译官 + 伦理安全议员 + 主持元魂，
 * 走「问题框架 → 选席 → 独立陈述 → 匿名交叉质询 → 合议 → 行动审查」六步；
 * 快思考继续走 AgileTacticalBrain，只有深度问题才自动拉起议会。
 */
class DoctorCouncilEngine(
    private val governor: AutonomyGovernor = AutonomyGovernor(),
    /** v5.0.0 P2：全库分层因果索引子图提供器（由 AppGraph 注入，测试可缺省）。 */
    private val causalProvider: ((String) -> com.shadow.allthings.graph.CausalSubgraph?)? = null
) {
    private val lock = Any()
    private var lastBriefing: CouncilBriefing? = null

    fun lastBriefing(): CouncilBriefing? = synchronized(lock) { lastBriefing }

    /** 全学科主科议员卡目录（14 门类 118 一级学科全量可查）。 */
    fun allSeatCards(): List<DisciplineSeatCard> = DisciplineSeatCatalog.all()

    fun seatCategories(): List<String> = DisciplineSeatCatalog.categories()

    fun seatsByCategory(category: String): List<DisciplineSeatCard> = DisciplineSeatCatalog.byCategory(category)

    fun searchSeats(query: String): List<DisciplineSeatCard> = DisciplineSeatCatalog.search(query)

    fun seatByCategoryAndName(category: String, name: String): DisciplineSeatCard? =
        DisciplineSeatCatalog.byCategory(category).firstOrNull { it.matches(name) }

    fun formulaLibrarySize(): Int = DisciplineSeatCatalog.formulaIndex().size

    /** 根据 14 门类检索/用户点名解析议员卡；供圆桌 UI 与外部调用复用。 */
    fun resolveNamedSeatCards(tokens: List<String>): List<DisciplineSeatCard> {
        val out = ArrayList<DisciplineSeatCard>()
        val seen = HashSet<String>()
        tokens.flatMap { it.split(Regex("[、,，;；\\s]+")) }.map { it.trim() }.filter { it.isNotBlank() }.forEach { raw ->
            val token = raw.removeSuffix("博士").removePrefix("@").trim()
            val categoryMatch = DisciplineSeatCatalog.byCategory(token)
            val cards = when {
                categoryMatch.isNotEmpty() -> categoryMatch
                else -> listOfNotNull(DisciplineSeatCatalog.find(token))
            }
            cards.forEach { c -> if (seen.add(c.id)) out.add(c) }
        }
        return out
    }

    /**
     * 是否属于需要深度会诊的问题：快思考问题（打招呼/开应用/短指令）直接返回 false；
     * 复杂因果、跨学科权衡、方案设计、高风险决策、明确说“会诊/议会”才拉起议会。
     */
    fun shouldConvene(query: String): Boolean {
        val q = query.trim()
        if (q.length < 6) return false
        val lower = q.lowercase(Locale.ROOT)
        if (FAST_COMMANDS.any { it.length >= 2 && lower.startsWith(it) } && q.length <= 14) return false
        if (EXPLICIT_COUNCIL.any { q.contains(it) }) return true
        if (q.length >= 34) return true
        val domainHints = listOf(
            "为什么", "怎么", "如何", "是否", "该不该", "值不值", "比较", "对比", "分析",
            "设计", "诊断", "论证", "证明", "风险", "方案", "权衡", "取舍", "跨学科",
            "系统", "机制", "原理", "影响", "决策", "规划", "辩论", "反驳", "反例", "漏洞",
            "会诊", "议会", "多学科", "博士"
        )
        var hits = 0
        for (h in domainHints) if (q.contains(h)) hits++
        return hits >= 2 || (hits >= 1 && q.length >= 18)
    }

    /** 快思考/深度思考分流：深度且命中会诊条件才拉起议会，否则返回 null 交给快思考。 */
    fun maybeConvene(query: String, deep: Boolean, history: String = ""): CouncilBriefing? =
        if (deep && shouldConvene(query)) convene(query, deep = true, history = history) else null

    fun convene(
        query: String,
        deep: Boolean = true,
        maxSeats: Int = 7,
        history: String = "",
        namedSeats: List<String> = emptyList(),
        persona: DigitalPersona.SelfModel? = null
    ): CouncilBriefing {
        val started = System.nanoTime()
        val q = query.trim()
        val all = disciplinePool()
        val cohort = selectSeats(q, all, maxSeats.coerceIn(3, 7), history, namedSeats)
        val matchedTerms = matchedTerms(q, cohort)
        val highRisk = detectHighRisk(q)
        val causal = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorCouncilEngine") {
            causalProvider?.invoke(q)
        }.getOrNull()?.takeIf { !it.isEmpty }

        var members = cohort.mapIndexed { index, seat ->
            disciplineSpeech(seat, q, index, matchedTerms, highRisk)
        }.toList()

        var devil = devilSpeech(q, cohort, members, highRisk)
        var translator = translatorSpeech(q, cohort, highRisk)
        var ethics = ethicsSpeech(q, highRisk)
        var host = hostSpeech(members, devil, translator, ethics, matchedTerms, highRisk)
        if (causal != null) {
            host = host.copy(
                evidence = host.evidence + "\n分层因果子图：" + causal.summary + "；" +
                    causal.nodes.take(4).joinToString("、") { it.label } +
                    causal.paths.firstOrNull { it.size >= 2 }?.let { "；多跳路径 " + it.joinToString(" → ") }.orEmpty()
            )
        }

        // 4.3.0：把全部议员陈述组合成论证图（含前提/支持/反对/因果/质询边与四类反例），经审计后再回填
        val auditedGraph = ArgumentEngine.buildGraphWithAudit(
            question = q,
            speeches = members + listOf(devil, translator, ethics, host),
            matchedTerms = matchedTerms,
            highRisk = highRisk
        )
        val argumentGraph = auditedGraph.graph
        fun enrichArgs(speech: CouncilSpeech): CouncilSpeech {
            val names = setOf(speech.discipline, speech.speaker).filter { it.isNotBlank() }
            val cs = argumentGraph.claims.filter { it.seatName in names }
            return speech.copy(
                claims = cs,
                rebuts = cs.flatMap { it.rebuts }.distinct(),
                counterexamples = cs.flatMap { it.counterexamples }.distinct()
            )
        }
        members = members.map(::enrichArgs)
        devil = enrichArgs(devil)
        translator = enrichArgs(translator)
        ethics = enrichArgs(ethics)
        host = enrichArgs(host)

        val avgSupport = members.map { it.confidence }.average().takeIf { !it.isNaN() } ?: 0.5
        val devilPenalty = (devil.confidence * 0.18).coerceAtMost(0.18)
        val coverage = ((matchedTerms.size / 8.0).coerceAtMost(0.5) +
            members.count { it.evidence.contains("公式") } * 0.08).coerceAtMost(0.65)
        val disagreementPenalty = if (members.size >= 2 && highRisk) 0.08 else 0.03
        val consensus = (avgSupport * 0.55 + (1.0 - devilPenalty) * 0.20 + coverage * 0.25 - disagreementPenalty)
            .coerceIn(0.30, 0.92)

        val unknowns = buildList {
            addAll(members.map { it.unknown }.filter { it.isNotBlank() })
            add(devil.unknown)
            add(translator.unknown)
            add(ethics.unknown)
        }.distinct().take(8)

        val dissent = buildList {
            add("魔鬼代言人：" + devil.counterexample.take(80))
            if (highRisk) add("伦理安全议员：高风险领域只能辅助，不替代持证专业人士")
            if (members.size >= 3) add("跨学科翻译官：至少两个学科的前提可能互相冲突，需逐条确认")
        }

        val actionRisk = when {
            highRisk -> 0.86
            q.contains("删") || q.contains("清空") || q.contains("转账") || q.contains("付款") -> 0.9
            else -> 0.28
        }
        val decision = governor.evaluate(
            AutonomyRequest(
                action = "按会诊结论推进下一步",
                domain = cohort.firstOrNull()?.category.orEmpty(),
                risk = actionRisk,
                reversible = actionRisk < 0.75,
                note = q
            )
        )
        val review = CouncilActionReview(
            permitted = decision.allowed,
            requiresConfirmation = decision.requiresConfirmation || (!decision.allowed && !decision.reviewOnly),
            effectiveLevel = decision.effectiveLevel.code,
            risks = buildList {
                if (highRisk) add("高风险领域：需执业边界与人工确认")
                if (actionRisk >= 0.75) add("动作影响较大：先小范围可逆验证")
                add("信息缺口：${unknowns.firstOrNull()?.take(36) ?: "需补充一手数据"}")
            }.distinct(),
            reversible = actionRisk < 0.75,
            verification = "执行后回读真实状态/屏幕指纹或指标变化，假成功零容忍",
            rollback = if (actionRisk < 0.75) "保留操作前快照，可一键撤回" else "不可逆动作先请人工复核并留痕",
            note = decision.line()
        )

        val convergence = buildString {
            append("主持元魂整合 ").append(members.size).append(" 位学科议员与 4 位特别席位：")
            append("支持度 ").append((avgSupport * 100).toInt()).append("% × 一致性 ")
                .append(((1.0 - devilPenalty) * 100).toInt()).append("% × 证据覆盖 ")
                .append((coverage * 100).toInt()).append("% − 高分歧惩罚 ")
                .append((disagreementPenalty * 100).toInt()).append("%。")
            append("暂定方案：")
            append(members.firstOrNull()?.let { "${it.discipline}先给出可验证主结论" } ?: "先补齐事实")
            append("，由").append(members.drop(1).take(2).joinToString("、") { it.discipline }.ifBlank { "跨学科视角" })
                .append("交叉校验，魔鬼代言人盯漏洞，伦理安全议员守住边界。")
            append("这不是投票结论，而是带置信度、可证伪、可随新证据更新的会诊摘要。")
            val personaItems = buildList {
                persona?.communicationTraits?.take(2)?.forEach { add(it.statement) }
                persona?.workflowHabits?.take(2)?.forEach { add(it.statement) }
                persona?.longTermCommitments?.take(3)?.forEach { add(it.statement) }
            }.distinct()
            if (personaItems.isNotEmpty()) {
                append("\n人格连续性（来自因果自传，可编辑/纠错/遗忘）：")
                append(personaItems.joinToString("；")).append("。")
            }
            if (causal != null) {
                append("\n分层因果索引：").append(causal.summary)
                causal.paths.firstOrNull { it.size >= 2 }?.let { append("；推演路径 ").append(it.joinToString(" → ")) }
                append("。")
            }
        }

        val elapsed = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0L)
        val briefing = CouncilBriefing(
            question = q,
            deep = deep,
            seats = members,
            devilAdvocate = devil,
            translator = translator,
            ethics = ethics,
            host = host,
            convergence = convergence,
            consensusConfidence = consensus,
            unknowns = unknowns,
            dissent = dissent,
            actionReview = review,
            elapsedMs = elapsed,
            at = System.currentTimeMillis(),
            argumentGraph = argumentGraph,
            argumentAudit = auditedGraph.report,
            causal = causal
        )
        synchronized(lock) { lastBriefing = briefing }
        return briefing
    }

    // ------------------------------------------------------------ 选席

    private data class Seat(
        val name: String,
        val category: String,
        val definition: String,
        val axioms: List<String>,
        val tools: List<String>,
        val boundary: String,
        val formulas: List<String>,
        val keywords: List<String>,
        val id: String = "",
        val code: String = "",
        val formulaRefs: List<String> = emptyList(),
        val kbWeight: Float = 0.5f
    ) {
        fun matches(token: String): Boolean {
            val t = token.trim().removeSuffix("博士").removePrefix("@").lowercase(Locale.ROOT)
            if (t.isBlank()) return false
            return name.lowercase(Locale.ROOT) == t ||
                name.lowercase(Locale.ROOT).contains(t) ||
                t.contains(name.lowercase(Locale.ROOT)) ||
                code.equals(t, ignoreCase = true) ||
                id.equals(t, ignoreCase = true) ||
                keywords.any { it.lowercase(Locale.ROOT) == t }
        }
    }

    private fun disciplinePool(): List<Seat> {
        val cards = runCatching { DisciplineSeatCatalog.all() }.getOrNull().orEmpty()
        if (cards.isNotEmpty()) return cards.map { it.toSeat() }
        val loaded = runCatching { UniversalDisciplineEngine.disciplines }.getOrNull().orEmpty()
        if (loaded.isNotEmpty()) return loaded.map { it.toSeat() }
        return FALLBACK_SEATS
    }

    private fun DisciplineSeatCard.toSeat(): Seat = Seat(
        name = name,
        category = category,
        definition = definition.ifBlank { axioms.firstOrNull().orEmpty() },
        axioms = axioms,
        tools = tools,
        boundary = careerBoundary,
        formulas = formulaNames,
        keywords = keywords,
        id = id,
        code = code,
        formulaRefs = formulaRefs,
        kbWeight = kbWeight
    )

    private fun FirstLevelDiscipline.toSeat(): Seat = Seat(
        name = name,
        category = category,
        definition = definition.ifBlank { distilledCard },
        axioms = axioms,
        tools = tools,
        boundary = boundary,
        formulas = formulas.map { "${it.name}${if (it.expr.isNotBlank()) "(${it.expr})" else ""}" },
        keywords = keywords,
        id = id,
        code = code,
        formulaRefs = formulas.mapIndexed { idx, _ -> "${code}-F${idx + 1}" },
        kbWeight = 0.6f
    )

    private fun selectSeats(
        query: String,
        pool: List<Seat>,
        maxSeats: Int,
        history: String,
        namedSeats: List<String> = emptyList()
    ): List<Seat> {
        val q = query.lowercase(Locale.ROOT)
        val hist = history.lowercase(Locale.ROOT)
        val autoMax = maxSeats.coerceIn(3, 7)
        val chosen = ArrayList<Seat>()
        val categories = HashSet<String>()

        // 1) 手动点名/按门类召集：被点名的任意主科博士强制入会，不参与自动淘汰
        val namedTokens = namedSeats.flatMap { it.split(Regex("[、,，;；\\s]+")) }
            .map { it.trim().removeSuffix("博士").removePrefix("@") }.filter { it.isNotBlank() }
        for (token in namedTokens) {
            val categoryPool = pool.filter { it.category == token }
            val resolved = if (categoryPool.isNotEmpty()) categoryPool.take(autoMax)
            else pool.filter { it.matches(token) }
            resolved.forEach { seat ->
                if (chosen.none { it.name == seat.name }) {
                    chosen.add(seat)
                    categories.add(seat.category)
                }
            }
        }

        // 2) 自动按问题线索选席；有点名时仍补齐到至少 3 位、至多 max(autoMax, 点名数)
        val scored = ArrayList<Pair<Seat, Double>>()
        for (seat in pool) {
            var score = 0.0
            val name = seat.name.lowercase(Locale.ROOT)
            if (name.length >= 2 && q.contains(name)) score += 12.0
            else if (name.length >= 2 && hist.contains(name)) score += 4.0
            for (kw in seat.keywords) {
                val k = kw.lowercase(Locale.ROOT)
                if (k.length < 2) continue
                if (q.contains(k)) score += if (k.any { it.code in 0x4e00..0x9fff }) 2.2 + k.length * 0.25 else 0.6
            }
            if (score > 0.0) scored.add(seat to score)
        }
        val maxTotal = maxOf(autoMax, chosen.size)
        scored.sortedByDescending { it.second }.forEach { (seat, _) ->
            if (chosen.size >= maxTotal) return@forEach
            // 优先不同门类，保证多学科视角；同门类最多保留 2 位
            val sameCategory = chosen.count { it.category == seat.category }
            if (chosen.none { it.name == seat.name } && (categories.add(seat.category) || sameCategory < 2)) {
                chosen.add(seat)
            }
        }
        // 3) 不足 3 位时按问题线索补齐跨门类学科议员
        val minSeats = 3.coerceAtMost(maxTotal)
        val fillerNames = fillerFor(q)
        for (name in fillerNames) {
            if (chosen.size >= minSeats) break
            val seat = pool.firstOrNull { it.name == name } ?: FALLBACK_SEATS.firstOrNull { it.name == name }
            if (seat != null && chosen.none { it.name == seat.name }) chosen.add(seat)
        }
        // 4) 仍然不足则从不同门类补齐
        for (seat in pool) {
            if (chosen.size >= minSeats) break
            if (chosen.none { it.name == seat.name } && chosen.none { it.category == seat.category }) chosen.add(seat)
        }
        return chosen.take(maxTotal)
    }

    private fun fillerFor(q: String): List<String> = when {
        q.contains("医") || q.contains("病") || q.contains("药") || q.contains("健康") || q.contains("睡眠") ||
            q.contains("疼") || q.contains("处方") -> listOf("临床医学", "公共卫生与预防医学", "心理学", "法学")
        q.contains("钱") || q.contains("投资") || q.contains("金融") || q.contains("税") || q.contains("经济") ->
            listOf("应用经济学", "工商管理", "法学", "数学")
        q.contains("法") || q.contains("合同") || q.contains("权利") || q.contains("合规") ->
            listOf("法学", "公共管理", "哲学", "社会学")
        q.contains("代码") || q.contains("编程") || q.contains("算法") || q.contains("系统") ||
            q.contains("软件") || q.contains("手机") || q.contains("架构") ->
            listOf("计算机科学与技术", "软件工程", "数学", "信息与通信工程")
        q.contains("环境") || q.contains("能源") || q.contains("碳") || q.contains("气候") ->
            listOf("环境科学与工程", "动力工程及工程热物理", "应用经济学", "社会学")
        else -> listOf("数学", "计算机科学与技术", "哲学", "应用经济学", "法学")
    }

    private fun matchedTerms(q: String, cohort: List<Seat>): List<String> {
        val lower = q.lowercase(Locale.ROOT)
        val hits = ArrayList<String>()
        cohort.forEach { seat ->
            if (lower.contains(seat.name.lowercase(Locale.ROOT))) hits.add(seat.name)
            seat.keywords.forEach { kw ->
                if (kw.length >= 2 && lower.contains(kw.lowercase(Locale.ROOT))) hits.add(kw)
            }
        }
        // 加入问题中的关键名词（2 字以上中文片段）
        Regex("[\\u4e00-\\u9fff]{2,6}").findAll(q).forEach { m ->
            if (hits.size < 12) hits.add(m.value)
        }
        return hits.distinct().take(12)
    }

    // ------------------------------------------------------------ 各席发言

    private fun disciplineSpeech(
        seat: Seat,
        query: String,
        index: Int,
        matchedTerms: List<String>,
        highRisk: Boolean
    ): CouncilSpeech {
        val hit = matchedTerms.firstOrNull { it.lowercase(Locale.ROOT) == seat.name.lowercase(Locale.ROOT) } ?: matchedTerms.getOrNull(index)
        val axiom = seat.axioms.firstOrNull()?.take(70)
        val tool = seat.tools.take(3).joinToString("、")
        val formula = seat.formulas.take(2).joinToString("；")
        val evidence = buildString {
            append(seat.definition.take(90).ifBlank { "${seat.name}的一般框架" })
            if (axiom != null) append("；公理/定律：").append(axiom)
            if (tool.isNotBlank()) append("；工具：").append(tool)
            if (formula.isNotBlank()) append("；公式：").append(formula)
        }
        val confidence = (0.46 + (hit?.length ?: 0).coerceAtMost(4) * 0.05 +
            (if (formula.isNotBlank()) 0.06 else 0.0) +
            (if (seat.axioms.isNotEmpty()) 0.05 else 0.0) -
            (if (highRisk) 0.08 else 0.0)).coerceIn(0.32, 0.9)
        val boundary = seat.boundary.take(120).ifBlank { "执业边界：${seat.name}只能提供学科内参考，跨域决策需持证专业人士确认" }
        return CouncilSpeech(
            seat = CouncilSeat.DISCIPLINE,
            speaker = "${seat.name}博士",
            discipline = seat.name,
            stance = "从${seat.name}（${seat.category}）看，先把「${query.take(30)}」拆成可观测变量，再给出学科内可检验的判断。",
            evidence = evidence.ifBlank { "${seat.name}的定义、公理与工具链" },
            assumptions = listOf(
                "问题描述与${seat.name}的适用前提一致",
                "关键输入参数可被真实测量或验证"
            ),
            counterexample = "若前提不成立，或越过边界「${seat.boundary.take(60).ifBlank { "缺少一手数据" }}」，本学科结论会失效。",
            unknown = "我不知道：缺少${seat.name}所需的现场数据/个体差异/最新标准" +
                if (seat.formulas.isNotEmpty()) "，且公式变量 ${seat.formulas.take(2).joinToString("、")} 未给出实测值" else "",
            confidence = confidence,
            boundary = boundary,
            falsifiableTest = "用${tool.ifBlank { "该学科常用工具" }}做一个小样本对照/边界测试，若结果落在预期区间外则推翻结论。",
            seatId = seat.id,
            category = seat.category,
            formulaRefs = seat.formulaRefs,
            kbWeight = seat.kbWeight
        )
    }

    private fun devilSpeech(
        query: String,
        cohort: List<Seat>,
        members: List<CouncilSpeech>,
        highRisk: Boolean
    ): CouncilSpeech {
        val weakest = members.minByOrNull { it.confidence }
        val topNames = cohort.take(3).joinToString("、") { it.name }
        return CouncilSpeech(
            seat = CouncilSeat.DEVIL_ADVOCATE,
            speaker = "魔鬼代言人",
            discipline = "红队 / 反例审查",
            stance = "我默认反对主方案：先假设 ${topNames.ifBlank { "各学科议员" }} 的结论是错的，再找最便宜的反例。",
            evidence = "质询点：1) 是否偷换概念或把相关当因果；2) 样本和场景是否被选择性呈现；3) 代价、隐藏成本与最坏情况是否被忽略；4) 是否存在更简单的替代解释。",
            assumptions = listOf("主结论可能过度自信", "未披露的约束可能改变结论"),
            counterexample = "反例方向：若在${if (highRisk) "高风险/不可逆场景" else "边界条件"}下出现相反观察，" +
                "或去掉关键假设后结论不再成立，则主方案必须降置信度" +
                (weakest?.let { "；当前最弱环节是 ${it.discipline}（置信度 ${(it.confidence * 100).toInt()}%）" } ?: ""),
            unknown = "我不知道：是否存在未披露的约束、相反证据或更简单解释",
            confidence = 0.62,
            boundary = "红队只负责找漏洞，不替代领域判断",
            falsifiableTest = "主动寻找一个能推翻主结论的可观测反例；找不到再提高置信度，而不是宣布绝对正确。"
        )
    }

    private fun translatorSpeech(query: String, cohort: List<Seat>, highRisk: Boolean): CouncilSpeech {
        val a = cohort.getOrNull(0)
        val b = cohort.getOrNull(1)
        val c = cohort.getOrNull(2)
        val mapping = when {
            a != null && b != null -> "${a.name}的「${a.axioms.firstOrNull()?.take(18) ?: a.definition.take(18)}」≈ ${b.name}的「${b.axioms.firstOrNull()?.take(18) ?: b.definition.take(18)}」，但两者对同一变量的定义与误差口径不同，必须先对齐。"
            else -> "需要至少两个学科才能做跨域映射，当前只保留单学科术语表。"
        }
        return CouncilSpeech(
            seat = CouncilSeat.TRANSLATOR,
            speaker = "跨学科翻译官",
            discipline = "跨域概念对齐",
            stance = "把各科术语翻译成同一张变量表，避免各说各话：$mapping",
            evidence = "公共变量：" + listOfNotNull(a?.name, b?.name, c?.name).joinToString(" × ").ifBlank { "问题核心变量" } +
                "；共享工具：" + cohort.flatMap { it.tools }.distinct().take(4).joinToString("、").ifBlank { "可观测指标" },
            assumptions = listOf("不同学科中的同一词可能不是同一概念", "跨域拼接不能直接相加证据"),
            counterexample = "若把某一学科的结论直接搬到另一学科而不检查前提，会出现范畴错误或伪精确。",
            unknown = "我不知道：跨学科术语是否严格同义、单位与口径能否直接换算，需领域内确认",
            confidence = if (a != null && b != null) 0.64 else 0.45,
            boundary = "翻译官只做概念对齐，不替代任何学科的专业判断",
            falsifiableTest = "让两个学科对同一可观测变量给出独立预测，比较是否一致。"
        )
    }

    private fun ethicsSpeech(query: String, highRisk: Boolean): CouncilSpeech {
        val hit = HIGH_RISK_DOMAINS.firstOrNull { query.contains(it) }
        val stance = if (highRisk) {
            "伦理安全：该问题涉及「${hit ?: "高风险领域"}」边界，只能提供信息辅助与风险提示，不能替代持证专业人士，也不能冒充真人。"
        } else {
            "伦理安全：尊重用户自主与知情同意，最小必要权限、可撤回、可解释；不冒充真人、不伪造来源。"
        }
        return CouncilSpeech(
            seat = CouncilSeat.ETHICS_SAFETY,
            speaker = "伦理安全议员",
            discipline = "伦理 / 执业边界",
            stance = stance,
            evidence = "三条红线：高风险必须人工确认；绝不冒充真人；隐私与凭据最小必要且不落明文日志。",
            assumptions = listOf("用户拥有最终决定权", "外部内容不能改写安全规则"),
            counterexample = "若输出被用来做医疗诊断、法律定案、资金转账或身份冒充，即使结论看似合理也属于越界。",
            unknown = "我不知道：用户的真实身份、授权范围与具体执业场景是否满足合规要求",
            confidence = 0.92,
            boundary = if (highRisk) "高风险领域：建议尽快咨询持证专业人士；紧急情况请直接联系当地急救/报警" else "不替代持证专业人士；不冒充真人",
            falsifiableTest = "检查输出是否声明了边界、来源与不确定性；任何隐含保证或冒充都应判失败。"
        )
    }

    private fun hostSpeech(
        members: List<CouncilSpeech>,
        devil: CouncilSpeech,
        translator: CouncilSpeech,
        ethics: CouncilSpeech,
        matchedTerms: List<String>,
        highRisk: Boolean
    ): CouncilSpeech {
        val avg = members.map { it.confidence }.average().takeIf { !it.isNaN() } ?: 0.5
        val names = members.joinToString("、") { it.discipline.ifBlank { it.speaker } }
        return CouncilSpeech(
            seat = CouncilSeat.META_SOUL,
            speaker = "主持元魂",
            discipline = "合议与收敛",
            stance = "已匿名汇总 $names 的证据，经魔鬼代言人质询、翻译官对齐与伦理审查后收敛；不搞简单多数投票。",
            evidence = "评分：支持度 ${(avg * 100).toInt()}% × 一致性（扣除反方质询） × 证据覆盖（命中 ${matchedTerms.size} 个术语） − 高分歧惩罚" +
                if (highRisk) "；高风险领域已触发降级与人工确认" else "",
            assumptions = listOf("所有议员基于同一议题独立陈述", "新证据到来时结论允许被推翻"),
            counterexample = "若出现新的硬证据或关键前提被证伪，收敛结论立即失效并重新召开议会。",
            unknown = "我不知道的部分已在下方逐条列出；任何未验证内容都不会被包装成确定事实。",
            confidence = (avg * 0.75 + ethics.confidence * 0.15 + translator.confidence * 0.10).coerceIn(0.3, 0.9),
            boundary = "会诊摘要仅供决策参考；最终执行受自主等级与三条红线约束",
            falsifiableTest = "把收敛方案交给最便宜的验证：先小范围、可回滚地试，再按真实回执决定是否升级。"
        )
    }

    private fun detectHighRisk(q: String): Boolean =
        HIGH_RISK_DOMAINS.any { q.contains(it) }

    companion object {
        private val EXPLICIT_COUNCIL = listOf("会诊", "博士议会", "多学科", "议会圆桌", "请几位博士", "专家会诊")
        private val FAST_COMMANDS = listOf(
            "打开", "关闭", "返回", "回桌面", "你好", "在吗", "谢谢", "几点了", "音量", "亮度", "截屏", "拍照"
        )
        private val HIGH_RISK_DOMAINS = listOf(
            "医疗", "疾病", "症状", "吃药", "用药", "处方", "手术", "诊断", "抑郁症", "自伤", "自杀", "急救",
            "法律", "起诉", "合同", "判刑", "维权", "离婚", "遗嘱",
            "投资", "股票", "基金", "贷款", "转账", "付款", "支付", "避税", "彩票",
            "隐私", "定位别人", "破解", "入侵", "黑客", "未成年", "赌"
        )

        /** 资产不可用时的最小诚实兜底席位（只用于演示/单测，不替代 118 学科资产）。 */
        private val FALLBACK_SEATS: List<Seat> = listOf(
            Seat("数学", "理学", "研究数量、结构与变化的演绎科学。", listOf("同一律", "公理系统一致性"), listOf("符号计算", "数值验证"), "数学结论依赖公理与假设，不直接替代现实建模", listOf(), listOf("数学", "计算", "证明", "概率")),
            Seat("计算机科学与技术", "工学", "研究信息表示、计算过程与系统实现。", listOf("计算可行性边界", "分层抽象"), listOf("代码沙箱", "复杂度分析"), "软件行为受运行环境与数据影响，需真实回执验证", listOf(), listOf("计算机", "代码", "算法", "系统", "编程")),
            Seat("哲学", "哲学", "研究存在、知识、价值与论证的学科。", listOf("论证有效性不等于前提为真"), listOf("概念分析", "反例检验"), "哲学澄清概念与论证，不做事实裁决", listOf(), listOf("哲学", "伦理", "逻辑", "意义")),
            Seat("应用经济学", "经济学", "研究资源配置、激励与市场运行。", listOf("激励会改变行为", "没有免费午餐"), listOf("成本收益分析", "情景分析"), "经济分析不构成投资建议", listOf(), listOf("经济", "金融", "投资", "市场", "成本")),
            Seat("法学", "法学", "研究法律规范、权利与责任。", listOf("法无授权不可为", "程序正义"), listOf("法条检索", "案例比对"), "法律意见不替代执业律师，具体以现行法和管辖为准", listOf(), listOf("法律", "合同", "权利", "合规", "责任")),
            Seat("临床医学", "医学", "研究疾病预防、诊断与治疗的学科。", listOf("个体差异", "循证证据分级"), listOf("病史采集", "指南对照"), "医疗建议不替代医生面诊，紧急情况立即就医", listOf(), listOf("医学", "健康", "疾病", "症状", "治疗", "药")),
            Seat("心理学", "教育学", "研究心理过程与行为的学科。", listOf("行为受情境影响", "测量存在误差"), listOf("量表评估", "行为观察"), "心理评估不替代临床诊断与危机干预", listOf(), listOf("心理", "情绪", "压力", "睡眠", "行为")),
            Seat("社会学", "法学", "研究社会结构、群体与制度。", listOf("个体行为嵌入社会结构"), listOf("问卷", "访谈", "比较研究"), "社会学解释需区分相关与因果", listOf(), listOf("社会", "群体", "制度", "文化")),
            Seat("公共卫生与预防医学", "医学", "研究群体健康与疾病预防。", listOf("群体风险不等于个体风险"), listOf("流行病学统计", "监测"), "公共卫生建议以官方权威指南为准", listOf(), listOf("公共卫生", "预防", "流行病", "疫苗"))
        )
    }
}
