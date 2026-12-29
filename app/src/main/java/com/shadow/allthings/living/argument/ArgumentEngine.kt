package com.shadow.allthings.living.argument

import com.shadow.allthings.living.CouncilSeat
import com.shadow.allthings.living.CouncilSpeech
import com.shadow.allthings.living.DisciplineSeatCatalog
import java.util.Locale

/**
 * 4.3.0 可组合论证图 + 反例生成引擎（纯 Kotlin，0 模型、0 云端）。
 *
 * 把博士议会每位议员的陈述拆成带前提、证据、推断规则、假设、未知、反例、可证伪测试和反驳关系的
 * [Claim]，组成 [ArgumentGraph]；再经 [audit] 检查无证据降级、循环论证、互相矛盾。
 */
object ArgumentEngine {

    fun ruleFamilyFor(category: String): RuleFamily {
        return when (category.trim()) {
            "理学" -> RuleFamily.FORMAL_EMPIRICAL
            "工学" -> RuleFamily.ENGINEERING
            "农学" -> RuleFamily.AGRI_LIFE
            "医学" -> RuleFamily.CLINICAL
            "法学" -> RuleFamily.LEGAL
            "经济学", "管理学" -> RuleFamily.ECON_MANAGEMENT
            "哲学", "教育学", "文学", "历史学", "艺术学" -> RuleFamily.HUMANITIES
            "军事学" -> RuleFamily.MILITARY
            "交叉学科" -> RuleFamily.INTERDISCIPLINARY
            else -> RuleFamily.GENERAL
        }
    }

    fun ruleFamilyForCategoryOrDiscipline(categoryOrDiscipline: String): RuleFamily {
        val direct = ruleFamilyFor(categoryOrDiscipline)
        if (direct != RuleFamily.GENERAL) return direct
        val card = DisciplineSeatCatalog.find(categoryOrDiscipline)
        return if (card != null) ruleFamilyFor(card.category) else RuleFamily.GENERAL
    }

    fun ruleWarrant(family: RuleFamily, seatName: String, category: String): String = when (family) {
        RuleFamily.FORMAL_EMPIRICAL -> "把「$seatName」的定义/公理作为前提，代入公式与边界条件，经单位/量纲与极端值校验后得出可证伪结论（$category）"
        RuleFamily.ENGINEERING -> "在「$seatName」的约束与失效模式下权衡方案，必须给出可验证指标与回滚路径（$category）"
        RuleFamily.AGRI_LIFE -> "由「$seatName」的生长/环境条件推出产量或风险，显式标注季节、地域与样本差异（$category）"
        RuleFamily.CLINICAL -> "按「$seatName」的症状—鉴别—红旗征—转诊边界推理，不能越过执业边界给诊断结论（$category）"
        RuleFamily.LEGAL -> "按「$seatName」的构成要件—例外—举证责任—管辖边界逐项核对，结论以现行法和具体管辖为准（$category）"
        RuleFamily.ECON_MANAGEMENT -> "按「$seatName」的激励—约束—机会成本—治理机制分析，区分相关与因果（$category）"
        RuleFamily.HUMANITIES -> "对「$seatName」的核心概念做语境化解释，并列反方解释与价值取舍，不把一家之言当事实（$category）"
        RuleFamily.MILITARY -> "在「$seatName」的目标—对抗意图—约束—交战规则下推演风险与最坏情况（$category）"
        RuleFamily.INTERDISCIPLINARY -> "把「$seatName」与相邻学科的概念、单位、前提对齐后再综合，冲突处分别保留（$category）"
        RuleFamily.GENERAL -> "从「$seatName」的公认定义与可验证证据出发，显式写出假设与可被推翻的条件"
    }

    fun buildGraph(
        question: String,
        speeches: List<CouncilSpeech>,
        matchedTerms: List<String> = emptyList(),
        highRisk: Boolean = false
    ): ArgumentGraph = buildGraphWithAudit(question, speeches, matchedTerms, highRisk).graph

    fun buildGraphWithAudit(
        question: String,
        speeches: List<CouncilSpeech>,
        matchedTerms: List<String> = emptyList(),
        highRisk: Boolean = false
    ): AuditedArgumentGraph {
        val baseClaims = ArrayList<Claim>()
        val disciplineClaims = ArrayList<Claim>()
        var devilClaim: Claim? = null
        var translatorClaim: Claim? = null
        var ethicsClaim: Claim? = null
        var hostClaim: Claim? = null

        speeches.forEachIndexed { index, speech ->
            val card = if (speech.discipline.isNotBlank()) DisciplineSeatCatalog.find(speech.discipline) else null
            val family = when (speech.seat) {
                CouncilSeat.DISCIPLINE -> ruleFamilyFor(card?.category ?: "")
                CouncilSeat.ETHICS_SAFETY -> RuleFamily.LEGAL
                else -> RuleFamily.GENERAL
            }
            val type = when (speech.seat) {
                CouncilSeat.DISCIPLINE -> family.claimType
                CouncilSeat.ETHICS_SAFETY -> ClaimType.NORMATIVE
                CouncilSeat.META_SOUL -> ClaimType.RECOMMENDATION
                CouncilSeat.DEVIL_ADVOCATE -> ClaimType.CAUSAL
                CouncilSeat.TRANSLATOR -> ClaimType.FACT
            }
            val seatName = speech.discipline.ifBlank { speech.speaker }
            val id = "c${index + 1}-${seatName.lowercase(Locale.ROOT).hashCode().toString(16).take(6)}"
            val evidence = buildEvidence(speech, card)
            val ruleFamily = family
            val warrant = when (speech.seat) {
                CouncilSeat.DISCIPLINE -> ruleWarrant(ruleFamily, seatName, card?.category.orEmpty())
                CouncilSeat.DEVIL_ADVOCATE -> "反例优先：先假设主结论为错，寻找边界/条件/替代解释/缺失数据四类反例"
                CouncilSeat.TRANSLATOR -> "跨学科翻译：先对齐变量、单位与适用前提，再检查是否发生范畴错误"
                CouncilSeat.ETHICS_SAFETY -> "三条红线：高风险人工确认、不冒充真人、最小必要隐私与可撤回"
                CouncilSeat.META_SOUL -> "合议收敛：综合支持度、证据覆盖、反例存活与高分歧惩罚，不搞简单多数投票"
            }
            val unknown = buildList {
                if (speech.unknown.isNotBlank()) add(speech.unknown.trim())
                if (card == null && speech.discipline.isNotBlank()) add("我不知道：未找到「${speech.discipline}」的完整主科卡索引")
            }
            val base = Claim(
                id = id,
                seatId = card?.id ?: seatName.lowercase(Locale.ROOT),
                seatName = seatName,
                category = card?.category ?: when (speech.seat) {
                    CouncilSeat.ETHICS_SAFETY -> "伦理"
                    CouncilSeat.DEVIL_ADVOCATE -> "红队"
                    CouncilSeat.TRANSLATOR -> "跨学科"
                    CouncilSeat.META_SOUL -> "元魂"
                    else -> ""
                },
                ruleFamily = ruleFamily,
                type = type,
                statement = speech.stance,
                evidence = evidence,
                warrant = warrant,
                confidence = speech.confidence.coerceIn(0.0, 1.0).toFloat(),
                assumptions = speech.assumptions,
                unknown = unknown,
                falsifier = speech.falsifiableTest.ifBlank {
                    "构造一个与结论相反的可观测样本；若出现则结论必须降置信度或推翻"
                },
                counterexamples = counterexamplesFor(speech, card),
                risks = buildList {
                    if (speech.boundary.isNotBlank()) add(speech.boundary.take(160))
                    if (highRisk) add("高风险领域：必须保留执业边界与人工确认")
                }
            )
            when (speech.seat) {
                CouncilSeat.DEVIL_ADVOCATE -> devilClaim = base
                CouncilSeat.TRANSLATOR -> translatorClaim = base
                CouncilSeat.ETHICS_SAFETY -> ethicsClaim = base
                CouncilSeat.META_SOUL -> hostClaim = base
                CouncilSeat.DISCIPLINE -> disciplineClaims.add(base)
            }
            baseClaims.add(base)
        }

        // 前提关系与反驳/质询/支持/因果边
        val edges = ArrayList<ArgumentEdge>()
        val edgeKeys = HashSet<String>()
        fun addEdge(from: String, to: String, type: ArgumentEdgeType, note: String = "", weight: Float = 1f) {
            if (from.isBlank() || to.isBlank() || from == to) return
            val key = "$from|$to|${type.name}"
            if (edgeKeys.add(key)) edges.add(ArgumentEdge(from, to, type, note, weight))
        }

        val disciplineIds = disciplineClaims.map { it.id }
        if (hostClaim != null) {
            // 主持元魂以各议席陈述为前提
            baseClaims.forEach { c ->
                if (c.id != hostClaim!!.id) addEdge(c.id, hostClaim!!.id, ArgumentEdgeType.PREMISE, "主持元魂合议前提")
            }
            disciplineClaims.forEach { c ->
                addEdge(c.id, hostClaim!!.id, ArgumentEdgeType.SUPPORTS, "学科证据支持收敛", c.confidence)
            }
        }
        if (translatorClaim != null && disciplineIds.isNotEmpty()) {
            disciplineIds.take(2).forEach { id ->
                addEdge(translatorClaim!!.id, id, ArgumentEdgeType.CROSS_EXAMINE, "跨学科概念/单位对齐质询")
            }
            addEdge(translatorClaim!!.id, disciplineIds.first(), ArgumentEdgeType.CAUSAL, "跨域变量映射影响学科结论")
            if (hostClaim != null) addEdge(translatorClaim!!.id, hostClaim!!.id, ArgumentEdgeType.SUPPORTS, "翻译官支持元魂收敛")
        }
        if (devilClaim != null) {
            disciplineIds.forEach { id ->
                addEdge(devilClaim!!.id, id, ArgumentEdgeType.REBUTS, "魔鬼代言人红队反驳：先假设主结论错误")
                addEdge(devilClaim!!.id, id, ArgumentEdgeType.CROSS_EXAMINE, "红队交叉质询")
            }
        }
        if (highRisk && ethicsClaim != null) {
            disciplineIds.forEach { id ->
                addEdge(ethicsClaim!!.id, id, ArgumentEdgeType.REBUTS, "高风险领域伦理边界否决自动结论")
            }
        }
        // 同门类/跨门类议员之间也保留质询边，至少连接不同规则族的前两席
        if (disciplineClaims.size >= 2) {
            val a = disciplineClaims[0]
            val b = disciplineClaims.firstOrNull { it.ruleFamily != a.ruleFamily } ?: disciplineClaims[1]
            addEdge(a.id, b.id, ArgumentEdgeType.CROSS_EXAMINE, "不同学科前提/口径互相质询")
        }

        val premiseMap = HashMap<String, List<String>>()
        baseClaims.forEach { c ->
            premiseMap[c.id] = when {
                c.id == hostClaim?.id -> baseClaims.filter { it.id != c.id }.map { it.id }
                c.id == translatorClaim?.id -> disciplineIds.take(2)
                else -> c.premiseIds
            }
        }
        val rebutsMap = HashMap<String, List<String>>()
        baseClaims.forEach { c ->
            rebutsMap[c.id] = when (c.id) {
                devilClaim?.id -> disciplineIds
                ethicsClaim?.id -> if (highRisk) disciplineIds else emptyList()
                else -> c.rebuts
            }
        }
        val finalClaims = baseClaims.map { c ->
            c.copy(
                premiseIds = premiseMap[c.id].orEmpty(),
                rebuts = rebutsMap[c.id].orEmpty()
            )
        }
        // 4.5.0 开放式论证图式：类比迁移 / 多目标帕累托权衡 / 反事实推演
        val schemaClaims = buildOpenSchemaClaims(question, finalClaims, matchedTerms)
        schemaClaims.forEach { sc ->
            val base = finalClaims.firstOrNull { it.id != hostClaim?.id } ?: finalClaims.firstOrNull()
            if (base != null && base.id != sc.id) {
                addEdge(base.id, sc.id, ArgumentEdgeType.PREMISE, "${sc.schema.label}图式引用既有学科论证")
            }
            if (hostClaim != null && hostClaim!!.id != sc.id) {
                addEdge(sc.id, hostClaim!!.id, ArgumentEdgeType.SUPPORTS, "${sc.schema.label}扩展支撑元魂收敛", sc.confidence)
            }
        }
        val allClaims = finalClaims + schemaClaims
        val unknowns = allClaims.flatMap { it.unknown }.filter { it.isNotBlank() }.distinct().take(14)
        val graph = ArgumentGraph(
            question = question.trim(),
            claims = allClaims,
            edges = edges,
            unknownPoints = unknowns,
            ruleFamilies = allClaims.map { it.ruleFamily }.distinct()
        )
        return audit(graph)
    }

    /** 解析问题中触发的开放式图式。 */
    fun detectSchemas(question: String): List<ArgumentSchema> {
        val q = question.trim()
        if (q.isBlank()) return emptyList()
        return buildList {
            if (Regex("类比|类似|像.{0,12}一样|迁移|仿生|借鉴").containsMatchIn(q)) add(ArgumentSchema.ANALOGY_TRANSFER)
            if (Regex("权衡|兼顾|取舍|多目标|帕累托|成本.{0,8}效率|效率.{0,8}成本|平衡").containsMatchIn(q)) add(ArgumentSchema.PARETO_TRADEOFF)
            if (Regex("如果|假如|假设|若是|倘若|万一|没有.{0,10}会|要是").containsMatchIn(q)) add(ArgumentSchema.COUNTERFACTUAL)
        }.distinct()
    }

    private fun buildOpenSchemaClaims(
        question: String,
        baseClaims: List<Claim>,
        matchedTerms: List<String>
    ): List<Claim> {
        val schemas = detectSchemas(question)
        if (schemas.isEmpty()) return emptyList()
        val anchor = baseClaims.firstOrNull { it.ruleFamily != RuleFamily.GENERAL } ?: baseClaims.firstOrNull()
        val evidence = anchor?.evidence?.take(2) ?: emptyList()
        val anchorId = anchor?.id
        val out = ArrayList<Claim>()
        schemas.forEach { schema ->
            val id = "schema-${schema.name.lowercase(Locale.ROOT)}"
            val (type, statement, warrant, assumptions, unknown, falsifier, counterexamples, risks) = when (schema) {
                ArgumentSchema.ANALOGY_TRANSFER -> SchemaSpec(
                    ClaimType.PREDICTIVE,
                    "类比迁移：把已知源域的结构关系映射到当前问题「${question.take(60)}」，只迁移可检验关系，不直接搬结论",
                    "结构映射：先列源域/目标域对象对应，再核对关系与约束是否同构；每个映射假设必须可证伪",
                    listOf("源域与目标域共享关键结构关系", "匹配的关系不是表面相似"),
                    listOf("我不知道：源域与目标域的完整映射尚未由领域证据逐项确认"),
                    "找出一个源域成立但目标域结构关系断裂的反例；若断裂则迁移失效",
                    listOf(
                        Counterexample(CounterexampleKind.CONDITION, "若目标域缺少源域的关键约束条件", "类比结论失效，不能迁移", "逐条核对约束清单并找反例", id),
                        Counterexample(CounterexampleKind.ALTERNATIVE, "目标域存在更直接的同域机制解释", "类比不是唯一解释，需优先检验同域机制", "对比两种解释的可观测预测", id),
                        Counterexample(CounterexampleKind.MISSING_DATA, "缺少目标域实测数据时只能提出迁移假设", "不能把类比当事实", "先做最小样本验证", id)
                    ),
                    listOf("类比迁移只能生成待验证假设，不得替代领域证据")
                )
                ArgumentSchema.PARETO_TRADEOFF -> SchemaSpec(
                    ClaimType.RECOMMENDATION,
                    "多目标帕累托权衡：列出目标与候选方案，只保留不被全面支配的选项，不擅自假设目标权重",
                    "帕累托支配筛选：方案 A 在所有目标不劣且至少一项更优才能淘汰 B；权重缺失时保留多个非支配解",
                    listOf("目标集合来自用户/问题而非模型臆造", "各候选方案在同一度量口径下比较"),
                    listOf("我不知道：用户对各目标的真实权重与硬约束尚未给出，不能替代决策者排序"),
                    "若某候选方案在用户真实权重下被严格支配或违反硬约束，则应从推荐集中移除",
                    listOf(
                        Counterexample(CounterexampleKind.BOUNDARY, "某一目标达到硬约束边界（如预算/时间上限）", "原非支配方案可能不可行，需要重算前沿", "逐项检查约束边界", id),
                        Counterexample(CounterexampleKind.MISSING_DATA, "权重与成本数据缺失时强行排序会误导", "只能给非支配候选，不能给唯一答案", "先补权重与成本数据", id),
                        Counterexample(CounterexampleKind.ALTERNATIVE, "存在未列出的第三方案同时改善多个目标", "当前方案集可能不完整", "扩大候选集重新筛选", id)
                    ),
                    listOf("多目标冲突时显式保留取舍与未知权重")
                )
                ArgumentSchema.COUNTERFACTUAL -> SchemaSpec(
                    ClaimType.CAUSAL,
                    "反事实推演：设想「${question.take(60)}」中的关键条件改变后可能发生什么，并标明最接近的可能世界假设",
                    "反事实推理：固定其余条件，只改变一个可操作变量；预测必须能被现实检验，不把反事实当已发生事实",
                    listOf("其余条件保持不变", "改变的关键变量与结果之间存在可检验因果机制"),
                    listOf("我不知道：反事实世界不可直接观测，结论依赖未验证的因果假设"),
                    "若在现实中改变该变量后结果未按预测变化，则反事实因果链被削弱或推翻",
                    listOf(
                        Counterexample(CounterexampleKind.CONDITION, "若同时改变了其他隐藏变量", "因果归因失效，不能把结果归给单一变量", "控制变量做小规模对照", id),
                        Counterexample(CounterexampleKind.ALTERNATIVE, "结果变化可能由另一机制导致", "反事实解释不唯一", "寻找替代机制的预测差异", id),
                        Counterexample(CounterexampleKind.MISSING_DATA, "缺少反事实对照数据", "只能保留为假设，不能宣称已证实", "记录基线并做前后对照", id)
                    ),
                    listOf("反事实推演不得包装成已发生事实，需标注假设与证据缺口")
                )
                else -> return@forEach
            }
            out.add(
                Claim(
                    id = id,
                    seatId = "schema-${schema.name.lowercase(Locale.ROOT)}",
                    seatName = "开放式图式 · ${schema.label}",
                    category = "论证图式",
                    ruleFamily = RuleFamily.INTERDISCIPLINARY,
                    type = type,
                    statement = statement,
                    premiseIds = if (anchorId != null) listOf(anchorId) else emptyList(),
                    evidence = evidence,
                    warrant = warrant,
                    confidence = 0.62f,
                    assumptions = assumptions,
                    unknown = unknown,
                    falsifier = falsifier,
                    counterexamples = counterexamples,
                    risks = risks,
                    schema = schema
                )
            )
        }
        return out
    }

    private data class SchemaSpec(
        val type: ClaimType,
        val statement: String,
        val warrant: String,
        val assumptions: List<String>,
        val unknown: List<String>,
        val falsifier: String,
        val counterexamples: List<Counterexample>,
        val risks: List<String>
    )

    private fun buildEvidence(speech: CouncilSpeech, card: com.shadow.allthings.living.DisciplineSeatCard?): List<EvidenceRef> {
        val out = ArrayList<EvidenceRef>()
        if (card != null) {
            out.add(
                EvidenceRef(
                    kind = EvidenceKind.DISCIPLINE_CARD,
                    refId = "discipline-${card.code}",
                    title = "${card.name}主科卡：${card.definition.take(90)}",
                    weight = card.kbWeight
                )
            )
            card.formulaRefs.take(2).forEachIndexed { idx, ref ->
                val title = card.formulaNames.getOrNull(idx) ?: ref
                out.add(
                    EvidenceRef(
                        kind = EvidenceKind.FORMULA,
                        refId = ref,
                        title = title.take(140),
                        weight = 0.85f
                    )
                )
            }
            out.add(
                EvidenceRef(
                    kind = EvidenceKind.CAREER_BOUNDARY,
                    refId = "boundary-${card.code}",
                    title = card.careerBoundary.take(120),
                    weight = 0.75f
                )
            )
        }
        if (speech.evidence.isNotBlank() && out.isEmpty()) {
            out.add(
                EvidenceRef(
                    kind = EvidenceKind.SPEECH,
                    refId = "speech-${speech.seat.name.lowercase(Locale.ROOT)}-${speech.speaker.hashCode()}",
                    title = speech.evidence.take(140),
                    weight = 0.55f
                )
            )
        }
        return out
    }

    /** 四类反例生成：边界 / 条件 / 替代解释 / 缺失数据。 */
    fun counterexamplesFor(
        speech: CouncilSpeech,
        card: com.shadow.allthings.living.DisciplineSeatCard? = null
    ): List<Counterexample> {
        val seatName = speech.discipline.ifBlank { speech.speaker }
        val boundary = (card?.careerBoundary ?: speech.boundary).ifBlank { "${seatName}的适用前提与执业边界" }
        val unknown = speech.unknown.ifBlank { "缺少${seatName}所需的现场实测数据" }
        val formula = card?.formulaNames?.firstOrNull()?.take(60) ?: speech.evidence.take(60)
        val premise = speech.assumptions.firstOrNull() ?: "问题描述与${seatName}的适用前提一致"
        return listOf(
            Counterexample(
                kind = CounterexampleKind.BOUNDARY,
                condition = "若变量超出「${seatName}」的适用边界（${boundary.take(70)}）或取极端值",
                invalidates = "结论只在边界内成立，越界后不可外推",
                cheapTest = "用极端值与边界样本代入${if (formula.isNotBlank()) "公式/工具（$formula）" else "该学科工具"}做对照"
            ),
            Counterexample(
                kind = CounterexampleKind.CONDITION,
                condition = "若关键前提「${premise.take(70)}」不成立",
                invalidates = "前提—结论推理链断裂，主结论必须降置信度",
                cheapTest = "逐条移除前提重新推演，观察结论是否仍成立"
            ),
            Counterexample(
                kind = CounterexampleKind.ALTERNATIVE,
                condition = "若存在更简单的替代解释：同一现象由另一机制/变量导致",
                invalidates = "不能把相关性当因果，也不能排除竞争假设",
                cheapTest = "控制关键变量做小样本对照，比较两种解释的预测"
            ),
            Counterexample(
                kind = CounterexampleKind.MISSING_DATA,
                condition = "若关键数据缺失：${unknown.take(80)}",
                invalidates = "缺少一手数据时只能列为假设，不能包装成确定事实",
                cheapTest = "补齐可观测参数/实测样本；无法补齐则明确拒答或标记未知"
            )
        ).map { it.copy(claimId = "") }
    }

    /** 审计：无证据自动降级假设、循环论证检测、互相矛盾检测、未知汇总。 */
    fun audit(graph: ArgumentGraph): AuditedArgumentGraph {
        val issues = ArrayList<ArgumentIssue>()
        val downgraded = ArrayList<String>()
        val auditedClaims = graph.claims.map { c ->
            val unsupported = c.evidence.isEmpty() && c.premiseIds.isEmpty()
            if (unsupported) {
                downgraded.add(c.id)
                issues.add(ArgumentIssue("NO_EVIDENCE", c.id, "「${c.seatName}」无证据且无有效前提，自动降级为假设"))
                c.copy(
                    type = ClaimType.FACT,
                    downgradedToHypothesis = true,
                    confidence = c.confidence.coerceAtMost(0.32f),
                    unknown = (c.unknown + "我不知道：缺少可验证证据，本条已降级为假设").distinct()
                )
            } else c
        }
        val byId = auditedClaims.associateBy { it.id }

        // 循环论证：按 premiseIds 做三色 DFS
        val cycles = ArrayList<List<String>>()
        val color = HashMap<String, Int>()
        val stack = ArrayList<String>()
        fun dfs(id: String) {
            val state = color[id] ?: 0
            if (state == 1) {
                val idx = stack.indexOf(id).coerceAtLeast(0)
                val cycle = stack.drop(idx) + id
                if (cycle.size > 1) cycles.add(cycle)
                return
            }
            if (state == 2) return
            color[id] = 1
            stack.add(id)
            val claim = byId[id]
            claim?.premiseIds?.forEach { p -> if (byId.containsKey(p)) dfs(p) }
            stack.removeAt(stack.lastIndex)
            color[id] = 2
        }
        auditedClaims.forEach { dfs(it.id) }
        cycles.distinct().forEach { cyc ->
            issues.add(ArgumentIssue("CIRCULAR_PREMISE", cyc.firstOrNull().orEmpty(), "检测到循环论证：${cyc.joinToString(" → ")}"))
        }

        // 矛盾检测：两条 claim 互相 rebuts
        val contradictions = ArrayList<String>()
        for (a in auditedClaims) {
            for (b in auditedClaims) {
                if (a.id == b.id) continue
                if (a.rebuts.contains(b.id) && b.rebuts.contains(a.id)) {
                    val key = listOf(a.id, b.id).sorted().joinToString("↔")
                    if (contradictions.none { it == key }) {
                        contradictions.add(key)
                        issues.add(ArgumentIssue("CONTRADICTION", a.id, "「${a.seatName}」与「${b.seatName}」互相反驳且无仲裁"))
                    }
                }
            }
            a.rebuts.forEach { target ->
                if (!byId.containsKey(target)) {
                    issues.add(ArgumentIssue("DANGLING_REBUTS", a.id, "反驳目标不存在：$target"))
                }
            }
        }
        // 反例必须给出便宜测试；缺失则补审计提示
        auditedClaims.forEach { c ->
            if (c.counterexamples.isEmpty()) {
                issues.add(ArgumentIssue("NO_COUNTEREXAMPLE", c.id, "「${c.seatName}」缺少反例/可证伪测试"))
            }
        }
        val unknownCount = auditedClaims.sumOf { it.unknown.size } + graph.unknownPoints.size
        val report = ArgumentAuditReport(
            issues = issues,
            downgradedClaimIds = downgraded.distinct(),
            cycles = cycles.distinct(),
            contradictions = contradictions.distinct(),
            unknownCount = unknownCount
        )
        return AuditedArgumentGraph(
            graph = graph.copy(claims = auditedClaims),
            report = report
        )
    }

    /** 圆桌 UI/文本展开：论证链、证据来源、反例、可证伪测试。 */
    fun renderDetails(graph: ArgumentGraph, report: ArgumentAuditReport): String = buildString {
        append("【论证图 · 可组合论证链】")
        append("节点 ${graph.claims.size} · 边 ${graph.edges.size} · 规则族 ")
        append(graph.ruleFamilies.joinToString("、") { it.label }.ifBlank { "通用" })
        append("\n")
        graph.claims.forEach { c ->
            append("\n· [").append(c.id).append("] ").append(c.seatName)
            append("（").append(c.type.label).append(" / ").append(c.ruleFamily.label)
            if (c.schema != ArgumentSchema.STANDARD) append(" / 图式 ").append(c.schema.label)
            append("，置信度 ")
            append((c.confidence * 100).toInt()).append("%）")
            if (c.downgradedToHypothesis) append("〔假设待验证〕")
            append("\n  结论：").append(c.statement.take(160))
            append("\n  推断规则：").append(c.warrant.take(160))
            if (c.premiseIds.isNotEmpty()) append("\n  前提：").append(c.premiseIds.joinToString("、"))
            if (c.evidence.isNotEmpty()) {
                append("\n  证据来源：")
                c.evidence.forEachIndexed { i, e ->
                    append(if (i == 0) "" else "；")
                    append("[").append(e.kind.label).append(" ").append(e.refId).append("] ").append(e.title.take(90))
                }
            } else {
                append("\n  证据来源：无（已降级为假设）")
            }
            c.counterexamples.forEach { ce ->
                append("\n  反例[").append(ce.kind.label).append("]：").append(ce.condition.take(110))
                append(" → ").append(ce.invalidates.take(70))
                append("；便宜测试：").append(ce.cheapTest.take(80))
            }
            append("\n  可证伪测试：").append(c.falsifier.take(150))
            if (c.rebuts.isNotEmpty()) append("\n  反驳：").append(c.rebuts.joinToString("、"))
            if (c.risks.isNotEmpty()) append("\n  风险/边界：").append(c.risks.joinToString("；").take(140))
            append("\n")
        }
        if (graph.edges.isNotEmpty()) {
            append("\n【论证边】")
            graph.edges.take(24).forEach { e ->
                append("\n· ").append(e.fromClaimId).append(" --").append(e.type.label).append("--> ").append(e.toClaimId)
                if (e.note.isNotBlank()) append("（").append(e.note.take(60)).append("）")
            }
            append("\n")
        }
        append("\n").append(report.render())
    }.trim()
}
