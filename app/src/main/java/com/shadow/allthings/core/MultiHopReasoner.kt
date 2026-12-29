package com.shadow.allthings.core

/**
 * 第 28 卡：动脑 · 纯本地五步多跳逻辑推理。
 *
 * 五步流水线：拆解前提 → 因果推演 → 跨库交叉印证 → 反事实排错 → 得出严密结论。
 * 完全离线，融合 CausalGraph 因果图谱与本地七库检索证据；结论不伪装成 LLM，证据不足会如实降置信度。
 */
data class ReasoningStep(
    val index: Int,
    val name: String,
    val detail: String,
    val evidence: List<String> = emptyList()
)

data class MultiHopResult(
    val question: String,
    val steps: List<ReasoningStep>,
    val conclusion: String,
    val confidence: Double,
    val usedLocalFacts: Int,
    val graphEdges: Int
) {
    fun chainLines(): List<String> = steps.map { "步骤${it.index}·${it.name}：${it.detail}" }
}

object MultiHopReasoner {

    private val BUILTIN_RULES = listOf(
        Triple("下雨", "地面湿", 0.9),
        Triple("地面湿", "路滑", 0.85),
        Triple("暴雨", "路滑", 0.95),
        Triple("暴雪", "路滑", 0.95),
        Triple("练习", "熟练", 0.9),
        Triple("熟练", "成绩提升", 0.8),
        Triple("学习", "掌握知识", 0.85),
        Triple("掌握知识", "解决问题", 0.8),
        Triple("熬夜", "注意力下降", 0.85),
        Triple("注意力下降", "出错增加", 0.8),
        Triple("电流过大", "发热", 0.9),
        Triple("发热", "器件损坏", 0.75),
        Triple("长期吸烟", "肺部损伤", 0.9),
        Triple("肺部损伤", "呼吸功能下降", 0.85),
        Triple("持续干旱", "土壤缺水", 0.9),
        Triple("土壤缺水", "农作物减产", 0.85),
        Triple("管理缺失", "流程混乱", 0.8),
        Triple("流程混乱", "交付延期", 0.8)
    )

    fun builtinGraph(): CausalGraph = CausalGraph().also { g ->
        BUILTIN_RULES.forEach { g.addEdge(it.first, it.second, it.third) }
    }

    private fun clean(raw: String): String =
        raw.trim().trim('，', ',', '。', '.', '？', '?', '！', '!', '：', ':', '；', ';', '“', '”', '"', ' ').take(18)

    private fun explicitPair(question: String): Pair<String, String>? {
        val patterns = listOf(
            Regex("如果(.{1,18}?)(?:那么|就|则|会|将会)(.{1,22})"),
            Regex("因为(.{1,18}?)(?:所以|因此|因而)(.{1,22})"),
            Regex("(.{1,18}?)(?:导致|造成|引起|使得)(.{1,22})")
        )
        for (p in patterns) {
            val m = p.find(question) ?: continue
            val from = clean(m.groupValues[1])
            val to = clean(m.groupValues[2])
            if (from.isNotEmpty() && to.isNotEmpty() && from != to) return from to to
        }
        return null
    }

    private fun matchedRules(question: String): List<Triple<String, String, Double>> {
        val direct = BUILTIN_RULES.filter { question.contains(it.first) }
        if (direct.isNotEmpty()) {
            val result = LinkedHashSet<Triple<String, String, Double>>(direct)
            var frontier = direct.map { it.second }.toSet()
            repeat(3) {
                val next = BUILTIN_RULES.filter { it.first in frontier }
                result.addAll(next)
                frontier = next.map { it.second }.toSet()
            }
            return result.toList()
        }
        // 前提没有真实出现在问题里时，不再按“结果词”硬套内置规则（避免“身体发热→电流过大”式乱推）
        return emptyList()
    }

    private fun fallbackClauses(question: String): List<String> =
        question.split(Regex("[，。；,;!！?？、\\s]+"))
            .map { clean(it) }
            .filter { it.length >= 2 }
            .take(6)

    fun run(
        question: String,
        facts: (String) -> List<String> = { emptyList() },
        graph: CausalGraph = builtinGraph(),
        onStep: (ReasoningStep) -> Unit = {}
    ): MultiHopResult {
        val q = question.trim()
        val steps = ArrayList<ReasoningStep>(5)

        // 1) 拆解前提
        val explicit = explicitPair(q)
        val rules = matchedRules(q)
        val clauses = fallbackClauses(q)
        val premise: String
        val target: String
        if (rules.isNotEmpty()) {
            val roots = rules.map { it.first }.toSet()
            premise = rules.firstOrNull { it.first in roots && question.contains(it.first) }?.first
                ?: rules.first().first
            rules.forEach { graph.addEdge(it.first, it.second, it.third) }
            target = graph.descendants(premise).lastOrNull() ?: rules.last().second
        } else if (explicit != null) {
            premise = explicit.first
            target = explicit.second
            graph.addEdge(premise, target, 1.0)
        } else if (clauses.size >= 2) {
            premise = clauses.first()
            target = clauses.last()
            for (i in 0 until clauses.size - 1) graph.addEdge(clauses[i], clauses[i + 1], 0.7)
        } else {
            premise = clauses.firstOrNull() ?: q.take(12)
            target = premise
        }
        steps.add(
            ReasoningStep(
                1, "拆解前提",
                "识别核心前提「$premise」" +
                    (if (clauses.size > 1) "；拆分命题 ${clauses.size} 条：${clauses.joinToString(" / ")}" else "；单命题输入")
            )
        ).also { onStep(steps.last()) }

        // 2) 因果推演
        val intervention = mapOf(premise to 3.0)
        val simulated = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiHopReasoner") { graph.simulate(intervention) }.getOrDefault(emptyMap())
        val descendants = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiHopReasoner") { graph.descendants(premise).toList() }.getOrDefault(emptyList())
        val ranked = descendants.sortedByDescending { simulated[it] ?: 0.0 }
        val causalDetail = if (ranked.isNotEmpty()) {
            val chain = ranked.joinToString(" → ") { n -> "$n(${String.format("%.1f", simulated[n] ?: 0.0)})" }
            "对「$premise」施加干预后，因果图推演路径：$premise → $chain"
        } else {
            "因果图中没有可传播的下游节点：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiHopReasoner") { graph.explain(premise) }.getOrDefault("孤立前提")}"
        }
        steps.add(ReasoningStep(2, "因果推演", causalDetail)).also { onStep(steps.last()) }

        // 3) 跨库交叉印证
        val evidence = LinkedHashSet<String>()
        val queries = listOf(q, premise, target).map { it.trim() }.filter { it.length >= 2 }.distinct()
        for (query in queries) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiHopReasoner") { facts(query) }.getOrDefault(emptyList())
                .filter { it.isNotBlank() }
                .take(3)
                .forEach { evidence.add(it.replace('\n', ' ').take(110)) }
            if (evidence.size >= 6) break
        }
        val crossDetail = if (evidence.isNotEmpty()) {
            "本地七库交叉命中 ${evidence.size} 条证据：" +
                evidence.take(3).joinToString("；") { "「${it.take(48)}」" }
        } else {
            "本地七库未命中直接证据，本结论仅依据因果图谱与输入前提，置信度已相应下调"
        }
        steps.add(ReasoningStep(3, "跨库交叉印证", crossDetail, evidence.toList())).also { onStep(steps.last()) }

        // 4) 反事实排错
        val observedTarget = simulated[target] ?: 0.0
        val cfSim = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiHopReasoner") { graph.simulate(mapOf(premise to 0.0)) }.getOrDefault(emptyMap())
        val cfTarget = cfSim[target] ?: 0.0
        val delta = observedTarget - cfTarget
        val cfDetail = if (delta > 0.01) {
            "反事实检验：若撤销前提「$premise」，目标「$target」的推演值将从 " +
                "${String.format("%.2f", observedTarget)} 降至 ${String.format("%.2f", cfTarget)}（差 ${String.format("%.2f", delta)}），排除了前提无关的可能"
        } else {
            "反事实检验：撤销前提后目标值变化 Δ=${String.format("%.2f", delta)}，证据链偏弱，需补充前提"
        }
        steps.add(ReasoningStep(4, "反事实排错", cfDetail)).also { onStep(steps.last()) }

        // 5) 得出严密结论
        val conclusion = buildString {
            if (ranked.isNotEmpty()) {
                append("在前提「$premise」成立时，按本地因果图谱推演，较可能导致：")
                append(ranked.take(4).joinToString(" → "))
            } else if (explicit != null) {
                append("依据输入命题与因果边，「$premise」成立倾向于「$target」成立")
            } else {
                append("现有前提不足以推出唯一结论：需要进一步补充「$premise」与目标之间的因果证据")
            }
            if (evidence.isNotEmpty()) append("；并与本地七库 ${evidence.size} 条证据交叉印证")
            append("。")
        }
        val confidence = (
            0.45 +
                (if (ranked.isNotEmpty() || explicit != null) 0.2 else 0.0) +
                minOf(evidence.size, 4) * 0.05 +
                (if (delta > 0.01) 0.12 else 0.0)
            ).coerceIn(0.15, 0.95)
        steps.add(
            ReasoningStep(
                5, "得出严密结论",
                "$conclusion（置信度 ${String.format("%.0f", confidence * 100)}%）",
                evidence.toList()
            )
        ).also { onStep(steps.last()) }
        return MultiHopResult(
            question = q,
            steps = steps,
            conclusion = conclusion,
            confidence = confidence,
            usedLocalFacts = evidence.size,
            graphEdges = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiHopReasoner") { graph.edges().size }.getOrDefault(0)
        )
    }
}
