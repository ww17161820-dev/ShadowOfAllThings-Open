package com.shadow.allthings.living.argument

/** 论证节点类型：事实 / 因果 / 预测 / 规范 / 建议。 */
enum class ClaimType(val label: String) {
    FACT("事实"),
    CAUSAL("因果"),
    PREDICTIVE("预测"),
    NORMATIVE("规范"),
    RECOMMENDATION("建议")
}

/** 证据来源类型。 */
enum class EvidenceKind(val label: String) {
    DISCIPLINE_CARD("学科主科卡"),
    FORMULA("公式库索引"),
    KNOWLEDGE("知识库"),
    CAREER_BOUNDARY("职业卡执业边界"),
    SPEECH("议员陈述")
}

/** 论证图边类型：支持 / 反对 / 因果 / 前提 / 质询。 */
enum class ArgumentEdgeType(val label: String) {
    SUPPORTS("支持"),
    REBUTS("反对"),
    CAUSAL("因果"),
    PREMISE("前提"),
    CROSS_EXAMINE("质询")
}

/** 四类反例生成器。 */
enum class CounterexampleKind(val label: String) {
    BOUNDARY("边界反例"),
    CONDITION("条件反例"),
    ALTERNATIVE("替代解释"),
    MISSING_DATA("缺失数据反例")
}

/** 4.5.0 开放式论证图式：类比迁移 / 多目标帕累托权衡 / 反事实推演。 */
enum class ArgumentSchema(val label: String) {
    STANDARD("标准论证"),
    ANALOGY_TRANSFER("类比迁移"),
    PARETO_TRADEOFF("多目标帕累托权衡"),
    COUNTERFACTUAL("反事实推演")
}

/** 9 大专属推理规则族，覆盖 14 个学科门类。 */
enum class RuleFamily(val label: String, val claimType: ClaimType) {
    FORMAL_EMPIRICAL("数理化生演绎验证", ClaimType.FACT),
    ENGINEERING("工学信息约束与失效", ClaimType.RECOMMENDATION),
    AGRI_LIFE("农林生命条件推演", ClaimType.CAUSAL),
    CLINICAL("医学药学鉴别与红旗", ClaimType.PREDICTIVE),
    LEGAL("法学要件与例外", ClaimType.NORMATIVE),
    ECON_MANAGEMENT("经管激励与权衡", ClaimType.CAUSAL),
    HUMANITIES("人文教育艺术解释", ClaimType.NORMATIVE),
    MILITARY("军事对抗与规则", ClaimType.PREDICTIVE),
    INTERDISCIPLINARY("交叉学科翻译与综合", ClaimType.CAUSAL),
    GENERAL("通用审慎论证", ClaimType.FACT)
}

data class EvidenceRef(
    val kind: EvidenceKind,
    val refId: String,
    val title: String,
    val weight: Float = 0.7f
)

data class Counterexample(
    val kind: CounterexampleKind,
    val condition: String,
    val invalidates: String,
    val cheapTest: String,
    val claimId: String = ""
)

data class Claim(
    val id: String,
    val seatId: String,
    val seatName: String,
    val category: String = "",
    val ruleFamily: RuleFamily = RuleFamily.GENERAL,
    val type: ClaimType,
    val statement: String,
    val premiseIds: List<String> = emptyList(),
    val evidence: List<EvidenceRef> = emptyList(),
    val warrant: String,
    val confidence: Float,
    val assumptions: List<String> = emptyList(),
    val unknown: List<String> = emptyList(),
    val falsifier: String = "",
    val counterexamples: List<Counterexample> = emptyList(),
    val rebuts: List<String> = emptyList(),
    val risks: List<String> = emptyList(),
    val downgradedToHypothesis: Boolean = false,
    val schema: ArgumentSchema = ArgumentSchema.STANDARD
)

data class ArgumentEdge(
    val fromClaimId: String,
    val toClaimId: String,
    val type: ArgumentEdgeType,
    val note: String = "",
    val weight: Float = 1f
)

data class ArgumentGraph(
    val question: String,
    val claims: List<Claim>,
    val edges: List<ArgumentEdge>,
    val unknownPoints: List<String> = emptyList(),
    val ruleFamilies: List<RuleFamily> = emptyList()
) {
    fun claim(id: String): Claim? = claims.firstOrNull { it.id == id }
    fun rebutsFor(id: String): List<ArgumentEdge> = edges.filter { it.type == ArgumentEdgeType.REBUTS && it.toClaimId == id }
    fun premiseEdges(): List<ArgumentEdge> = edges.filter { it.type == ArgumentEdgeType.PREMISE }
    fun edgesOf(type: ArgumentEdgeType): List<ArgumentEdge> = edges.filter { it.type == type }
    fun counterexamples(): List<Counterexample> = claims.flatMap { it.counterexamples }
    fun evidenceCount(): Int = claims.sumOf { it.evidence.size }
    fun downgradedCount(): Int = claims.count { it.downgradedToHypothesis }
    fun schemas(): List<ArgumentSchema> = claims.map { it.schema }.filter { it != ArgumentSchema.STANDARD }.distinct()
    fun claimsOfSchema(schema: ArgumentSchema): List<Claim> = claims.filter { it.schema == schema }
}

data class ArgumentIssue(
    val kind: String,
    val claimId: String = "",
    val message: String
)

data class ArgumentAuditReport(
    val issues: List<ArgumentIssue>,
    val downgradedClaimIds: List<String>,
    val cycles: List<List<String>>,
    val contradictions: List<String>,
    val unknownCount: Int
) {
    val ok: Boolean get() = cycles.isEmpty() && contradictions.isEmpty()

    fun render(): String = buildString {
        append("论证审计：无证据降级 ").append(downgradedClaimIds.size).append(" 条")
        append(" · 循环论证 ").append(cycles.size).append(" 条")
        append(" · 矛盾/冲突 ").append(contradictions.size).append(" 条")
        append(" · 明确未知 ").append(unknownCount).append(" 条")
        if (issues.isNotEmpty()) {
            append("\n")
            issues.take(8).forEach { append("· [").append(it.kind).append("] ").append(it.message).append("\n") }
        }
    }.trim()
}

data class AuditedArgumentGraph(
    val graph: ArgumentGraph,
    val report: ArgumentAuditReport
) {
    fun renderAudit(): String = report.render()
}
