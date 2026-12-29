package com.shadow.allthings.living

import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.diagnostics.TraceLog
import com.shadow.allthings.graph.CausalSubgraph
import com.shadow.allthings.omni.CapabilityEvidence
import com.shadow.allthings.omni.MemoryControl
import com.shadow.allthings.omni.MemoryLifecycle
import com.shadow.allthings.omni.TrustLevel
import com.shadow.allthings.runtime.ConversationKernel
import com.shadow.allthings.runtime.ExecutionGateway
import com.shadow.allthings.swarm.SwarmDag
import com.shadow.allthings.voice.DeepDiscourseEngine
import com.shadow.allthings.voice.DiscourseState

/** 上下文素材：带优先级、预算上限与来源证据字段，预算不足时按优先级裁剪并如实记账。 */
data class ContextSection(
    val name: String,
    val content: String,
    val priority: Int = 5,
    val maxChars: Int = Int.MAX_VALUE,
    val source: String = "kernel",
    val version: String = "1",
    val capturedAt: Long = 0L,
    val transformation: String = "exact",
    val confidence: Float = 1f,
    val trust: TrustLevel = TrustLevel.LOCAL_TRUSTED,
    val staleAfter: Long? = null,
    val invalidatedBy: String = "",
    val evidenceId: String = ""
) {
    fun isStale(now: Long): Boolean = staleAfter != null && now > staleAfter

    fun citation(now: Long = 0L): ContextCitation = ContextCitation(
        sectionName = name,
        evidenceId = evidenceId.ifBlank { "ctx:$name" },
        source = source,
        version = version,
        capturedAt = capturedAt,
        transformation = transformation,
        confidence = confidence,
        trust = trust,
        staleAfter = staleAfter,
        invalidatedBy = invalidatedBy,
        stale = isStale(now)
    )
}

data class ContextCitation(
    val sectionName: String,
    val evidenceId: String,
    val source: String,
    val version: String,
    val capturedAt: Long,
    val transformation: String,
    val confidence: Float,
    val trust: TrustLevel,
    val staleAfter: Long?,
    val invalidatedBy: String,
    val stale: Boolean = false
) {
    fun asEvidence(): CapabilityEvidence = CapabilityEvidence(
        id = evidenceId,
        source = source,
        version = version,
        capturedAt = capturedAt,
        transformation = transformation,
        confidence = confidence,
        trust = trust,
        staleAfter = staleAfter,
        invalidatedBy = invalidatedBy,
        summary = sectionName
    )
}

data class AssembledContext(
    val query: String,
    val sections: List<ContextSection>,
    val text: String,
    val usedChars: Int,
    val budgetChars: Int,
    val dropped: List<String>,
    val now: Long = 0L,
    val citations: List<ContextCitation> = emptyList(),
    val staleSections: List<String> = emptyList(),
    val excludedSections: List<String> = emptyList()
) {
    fun summary(): String = buildString {
        append("上下文 ").append(usedChars).append("/").append(budgetChars)
            .append(" 字符，纳入 ").append(sections.size).append(" 段")
        if (citations.isNotEmpty()) append("，引用 ").append(citations.size).append(" 条")
        if (staleSections.isNotEmpty()) append("，过期 ").append(staleSections.joinToString("、"))
        if (excludedSections.isNotEmpty()) append("，排除 ").append(excludedSections.joinToString("、"))
        if (dropped.isNotEmpty()) append("，裁剪 ").append(dropped.joinToString("、"))
    }
}

/**
 * v5.0.0 P0 上下文预算装配器：
 * 把世界状态、灵魂时间线、全局 UI 状态、四层记忆、因果子图、历史对话按优先级装入固定预算，
 * 超预算就裁剪低优先级段落，绝不无声截断关键事实。
 */
class ContextAssembler(private val budgetChars: Int = 6000) {

    fun budget(): Int = budgetChars

    fun assemble(query: String, sections: List<ContextSection>, now: Long = 0L): AssembledContext {
        val sorted = sections.filter { it.content.isNotBlank() }.sortedByDescending { it.priority }
        val kept = ArrayList<ContextSection>()
        val dropped = ArrayList<String>()
        var remaining = budgetChars
        for (s in sorted) {
            val header = "【${s.name}】".length
            val sep = if (kept.isEmpty()) 0 else 1
            val available = remaining - header - sep
            if (available < 8) {
                dropped.add(s.name)
                continue
            }
            val allowed = minOf(s.maxChars, available)
            var content = if (s.content.length <= allowed) s.content
            else s.content.take((allowed - 1).coerceAtLeast(1)).trimEnd() + "…"
            if (content.length > allowed) content = content.take(allowed)
            if (content.isBlank()) {
                dropped.add(s.name)
                continue
            }
            kept.add(s.copy(content = content))
            remaining -= header + sep + content.length
        }
        val text = kept.joinToString("\n") { "【${it.name}】${it.content}" }
        val citations = kept.map { it.citation(now) }
        val stale = kept.filter { it.isStale(now) }.map { it.name }
        return AssembledContext(
            query = query,
            sections = kept,
            text = text,
            usedChars = text.length,
            budgetChars = budgetChars,
            dropped = dropped,
            now = now,
            citations = citations,
            staleSections = stale
        )
    }

    companion object {
        fun default(): ContextAssembler = ContextAssembler(6000)
    }
}

/** 内核一次统一回合的完整回执：话语状态 + 预算上下文 + 执行门禁 + DAG + 因果子图。 */
data class KernelTurn(
    val input: String,
    val source: String,
    val traceId: String,
    val discourse: DiscourseState,
    val context: AssembledContext,
    val gate: ExecutionGateway.Decision,
    val dag: SwarmDag?,
    val causal: CausalSubgraph?,
    val hubRevision: Long,
    val hubPhase: String,
    val at: Long,
    /** 安全内核入口回执编号：与 TraceLog 的 security 条目对应。 */
    val securityReceipt: String = "",
    /** v5.1 阶段 2：对应 DurableRunJournal 的运行编号。 */
    val runId: String = "",
    /** v5.1 阶段 4：结构化优先路由计划（结构化→终端→无障碍→视觉→探索）。 */
    val route: com.shadow.allthings.omni.RoutePlan? = null
) {
    fun summary(): String = buildString {
        append("生命内核回合 ").append(traceId)
        append("｜").append(discourse.summary)
        append("｜").append(context.summary())
        append("｜门禁=").append(if (gate.allowed) "放行" else if (gate.needsLocalConfirm) "待确认" else "拦截")
        if (dag != null) append("｜DAG ${dag.nodes.size} 节点")
        if (causal != null && !causal.isEmpty) append("｜因果子图 ${causal.nodes.size} 节点")
        route?.primary?.let { append("｜路由=").append(it.channel.label) }
        append("｜UI状态=").append(hubPhase).append("#").append(hubRevision)
    }
}

/**
 * v5.0.0 统一生命内核（DoctorLifeKernel）：
 * 串联 WorldLivingOs（一个灵魂/身体/世界）、CoreRuntime（对话内核槽位与事件底座）、
 * GlobalUiStateHub（唯一 UI 状态源）、SwarmDag（任务拆解）、ExecutionGateway（统一门禁）
 * 与 TraceLog（全链路脱敏轨迹），让对话、研究、代码生成、训练闭环都从同一处进入。
 */
class DoctorLifeKernel(
    private val worldProvider: () -> WorldLivingOs? = { null },
    private val memoryProvider: () -> List<String> = { emptyList() },
    private val causalProvider: (String) -> CausalSubgraph? = { null },
    private val discourseEngine: DeepDiscourseEngine = DeepDiscourseEngine(),
    private val contextAssembler: ContextAssembler = ContextAssembler.default(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val routeEnvironmentProvider: () -> com.shadow.allthings.omni.RouteEnvironment = {
        com.shadow.allthings.omni.RouteEnvironment()
    }
) {
    private val lock = Any()
    private var lastTurn: KernelTurn? = null

    val discourse: DeepDiscourseEngine get() = discourseEngine

    fun assembler(): ContextAssembler = contextAssembler

    fun lastTurn(): KernelTurn? = synchronized(lock) { lastTurn }

    /**
     * 回合开始：统一做话语解析、上下文预算装配、执行门禁预判与 DAG 规划，并写入全链路轨迹。
     * 不直接执行任何副作用；真正动作仍由上层既有器官执行。
     */
    fun begin(
        text: String,
        source: String = "chat",
        history: List<String> = emptyList(),
        busy: Boolean = false,
        now: Long = clock(),
        discourseOverride: DiscourseState? = null,
        caller: String = com.shadow.allthings.omni.CapabilityInvocation.CALLER_LOCAL
    ): KernelTurn {
        val traceId = "turn-${now}-${(0..9999).random()}"
        val raw = text.trim()
        val entryDecision = com.shadow.allthings.security.AgentSecurityKernel.authorizeEntry(
            entry = "kernel:turn",
            caller = caller,
            source = com.shadow.allthings.omni.CapabilitySource.LOCAL,
            now = now
        )
        val run = com.shadow.allthings.omni.DurableRunJournal.start(
            goal = raw.ifBlank { "空输入回合" },
            contract = com.shadow.allthings.omni.GoalContract(
                id = traceId,
                goal = raw.ifBlank { "空输入回合" }
            ),
            source = source,
            now = now
        )
        TraceLog.add("kernel", "$traceId 开始 source=$source input=${raw.take(60)}")
        // 1) 统一话语状态（P1）：调用方已解析时直接复用，避免同一回合二次抢占
        val discourse = discourseOverride ?: discourseEngine.analyze(raw, source, history, busy, now)
        // 2) 灵魂身体 / 全局 UI 状态 / 记忆素材
        val hub = GlobalUiStateHub.current
        val world = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") { worldProvider() }.getOrNull()
        val soul = world?.soul
        val soulEvents = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            soul?.events()?.takeLast(4)?.joinToString("；") { "${it.kind}:${it.summary.take(80)}" }.orEmpty()
        }.getOrDefault("")
        val worldLine = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            world?.worldSnapshot(now).orEmpty()
        }.getOrDefault("")
        val hubLine = "阶段=${hub.phase} 技能=${hub.skillTotal} 知识=${hub.knowledgeTotal} " +
            "职业卡=${hub.careerCount} 无障碍=${hub.a11yLabel} 生命相位=${hub.rhythmPhaseLabel} 身体=${hub.bodySummary}"
        // 记忆治理：WITHHOLD 时照常记录但暂不注入上下文；INCOGNITO 已在写入端拦截
        val memoryAllowed = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            MemoryControl.injectionAllowed(now)
        }.getOrDefault(true)
        val memoryLine = if (!memoryAllowed) "" else com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            memoryProvider().take(6).joinToString("；") { it.replace('\n', ' ').take(90) }
        }.getOrDefault("")
        val memoryGovernanceLine = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            MemoryControl.summary(now) + "｜" + MemoryLifecycle.summary()
        }.getOrDefault("")
        // 阶段 6：运行治理摘要（自动化运行时/能耗/应急/分级审批/双视图/协议）
        val resilienceLine = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            listOf(
                com.shadow.allthings.omni.AutomationRuntime.summary(),
                com.shadow.allthings.omni.EnergyGovernor.summary(),
                com.shadow.allthings.omni.IncidentResponse.summary(),
                com.shadow.allthings.omni.ApprovalPolicy.summary(),
                com.shadow.allthings.omni.DualViewPolicy.summary(),
                com.shadow.allthings.omni.ProtocolCompatibility.summary()
            ).joinToString("｜")
        }.getOrDefault("")
        // 3) 因果子图（P2），供议会/推理引用
        val causal = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            causalProvider(discourse.canonicalText)
        }.getOrNull()
            ?.takeIf { !it.isEmpty }
            ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
                causalProvider(discourse.contextualText)
            }.getOrNull()?.takeIf { !it.isEmpty }
        // 3.5) 证据图谱：接收因果子图并在需要时提供可回源证据
        if (causal != null) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
                com.shadow.allthings.omni.EvidenceGraph.ingestCausalSubgraph(causal, now = now)
            }
        }
        val evidenceLine = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            com.shadow.allthings.omni.EvidenceGraph.contextSummary(discourse.canonicalText, limit = 3, now = now)
        }.getOrDefault("")
        // 3.6) 结构化优先路由：本地确定性能力发现 + 通道可用性判定，不执行副作用
        val route = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            com.shadow.allthings.omni.StructuredRoutePlanner.plan(
                com.shadow.allthings.omni.RouteRequest(
                    goal = discourse.canonicalText,
                    env = routeEnvironmentProvider(),
                    now = now
                )
            )
        }.getOrNull()
        // 4) 上下文预算装配
        val sections = listOf(
            ContextSection(
                "当前话语", discourse.summary + "｜原话：" + discourse.rawText.take(200),
                priority = 10, maxChars = 500,
                source = "discourse", capturedAt = now, transformation = "extractive",
                trust = TrustLevel.USER_INPUT, evidenceId = "ctx:discourse"
            ),
            ContextSection(
                "相对时间与身体", worldLine, priority = 8, maxChars = 700,
                source = "world-living-os", capturedAt = now, confidence = 0.9f,
                evidenceId = "ctx:world"
            ),
            ContextSection(
                "全局唯一状态", hubLine, priority = 8, maxChars = 500,
                source = "global-ui-state-hub", capturedAt = now, confidence = 0.95f,
                evidenceId = "ctx:hub"
            ),
            ContextSection(
                "相关记忆", memoryLine, priority = 7, maxChars = 800,
                source = "life-memory", capturedAt = now, transformation = "extractive",
                confidence = 0.85f, trust = TrustLevel.USER_INPUT, evidenceId = "ctx:memory"
            ),
            ContextSection(
                "记忆治理", memoryGovernanceLine, priority = 7, maxChars = 320,
                source = "memory-control", capturedAt = now, transformation = "extractive",
                confidence = 0.95f, evidenceId = "ctx:memory-governance"
            ),
            ContextSection(
                "分层因果子图", causal?.render().orEmpty(), priority = 7, maxChars = 1500,
                source = "causal-knowledge-graph", capturedAt = now, transformation = "extractive",
                confidence = 0.8f, evidenceId = "ctx:causal"
            ),
            ContextSection(
                "证据图谱", evidenceLine, priority = 7, maxChars = 900,
                source = "evidence-graph", capturedAt = now, transformation = "extractive",
                confidence = 0.85f, evidenceId = "ctx:evidence"
            ),
            ContextSection(
                "路由计划", route?.render().orEmpty(), priority = 6, maxChars = 400,
                source = "structured-route-planner", capturedAt = now, transformation = "extractive",
                confidence = 0.9f, evidenceId = "ctx:route"
            ),
            ContextSection(
                "运行治理", resilienceLine, priority = 6, maxChars = 620,
                source = "resilience-governance", capturedAt = now, transformation = "extractive",
                confidence = 0.95f, evidenceId = "ctx:governance"
            ),
            ContextSection(
                "灵魂最近时间线", soulEvents, priority = 6, maxChars = 700,
                source = "living-soul", capturedAt = now, transformation = "extractive",
                evidenceId = "ctx:soul"
            ),
            ContextSection(
                "近期对话", history.takeLast(6).joinToString(" / ") { it.take(120) },
                priority = 5, maxChars = 700,
                source = "dialogue-history", capturedAt = now, transformation = "extractive",
                trust = TrustLevel.USER_INPUT, evidenceId = "ctx:history"
            ),
            ContextSection(
                "多轮补全", discourse.contextualText.takeIf { it != discourse.canonicalText }.orEmpty(),
                priority = 5, maxChars = 400,
                source = "deep-discourse", capturedAt = now, transformation = "extractive",
                trust = TrustLevel.USER_INPUT, evidenceId = "ctx:contextual"
            )
        )
        val assembled = contextAssembler.assemble(discourse.canonicalText, sections, now = now)
        // 5) 统一执行门禁：先过安全内核入口边界，再过既有 ExecutionGateway
        val gate = if (!entryDecision.allowed) {
            ExecutionGateway.Decision(
                allowed = false,
                needsLocalConfirm = false,
                risk = null,
                reason = "安全内核：${entryDecision.reason}"
            )
        } else {
            ExecutionGateway.decide(
                ExecutionGateway.Request(ExecutionGateway.Source.LOCAL, "chat", discourse.canonicalText)
            )
        }
        // 6) 复合目标自动拆 DAG（与用户串联/并列语义一致）
        val dag = planDagIfNeeded(discourse.canonicalText)
        val turn = KernelTurn(
            input = raw,
            source = source,
            traceId = traceId,
            discourse = discourse,
            context = assembled,
            gate = gate,
            dag = dag,
            causal = causal,
            hubRevision = hub.revision,
            hubPhase = hub.phase.name,
            at = now,
            securityReceipt = entryDecision.auditId,
            runId = run.runId,
            route = route
        )
        synchronized(lock) { lastTurn = turn }
        TraceLog.add(
            "kernel",
            "$traceId 完成 ${discourse.summary}；${assembled.summary()}；gate=${gate.allowed};" +
                "dag=${dag?.nodes?.size ?: 0};causal=${causal?.nodes?.size ?: 0};" +
                "route=${route?.primary?.channel?.name ?: "none"};" +
                "security=${entryDecision.auditId};caller=$caller"
        )
        return turn
    }

    /** 回合结束回执：写 TraceLog 与灵魂时间线，不重复记账。 */
    fun finish(turn: KernelTurn, reply: String, ok: Boolean = true, now: Long = clock()) {
        TraceLog.add(
            "kernel",
            "${turn.traceId} 结束 ok=$ok reply=${reply.replace('\n', ' ').take(120)}"
        )
        if (turn.runId.isNotBlank()) {
            com.shadow.allthings.omni.DurableRunJournal.recordStep(
                turn.runId,
                com.shadow.allthings.omni.JournalStep(
                    index = 0,
                    nodeId = turn.traceId,
                    title = "对话回合",
                    status = if (ok) com.shadow.allthings.omni.JournalStepStatus.DONE else com.shadow.allthings.omni.JournalStepStatus.FAILED,
                    observation = reply.take(300),
                    verification = if (ok) com.shadow.allthings.omni.VerificationOutcome.VERIFIED else com.shadow.allthings.omni.VerificationOutcome.FAILED,
                    accepted = ok,
                    startedAt = turn.at,
                    endedAt = now
                ),
                now
            )
            com.shadow.allthings.omni.DurableRunJournal.updateStatus(
                runId = turn.runId,
                status = if (ok) com.shadow.allthings.omni.JournalRunStatus.COMPLETED else com.shadow.allthings.omni.JournalRunStatus.FAILED,
                accepted = ok,
                acceptanceSummary = if (ok) "对话回合完成" else "",
                error = if (ok) "" else reply.take(200),
                now = now
            )
        }
        // 阶段 6：双视图记录（用户视图脱敏且不伪造成功；审计视图保留风险/审批/证据）
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            com.shadow.allthings.omni.DualViewPolicy.record(
                action = "${turn.traceId} 对话回合",
                result = reply,
                verified = ok,
                risk = com.shadow.allthings.omni.CapabilityRisk.LOW,
                approval = com.shadow.allthings.omni.ApprovalLevel.AUTO,
                evidenceId = turn.securityReceipt.ifBlank { "ctx:discourse" },
                now = now
            )
        }
        val world = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") { worldProvider() }.getOrNull()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            world?.soul?.record(
                organ = WorldOrgan.BRAIN,
                kind = "kernel_turn",
                summary = "${turn.discourse.summary} → ${reply.take(160)}",
                source = turn.source,
                verified = ok,
                now = now,
                payload = mapOf(
                    "traceId" to turn.traceId,
                    "intent" to turn.discourse.intent.name,
                    "contextChars" to turn.context.usedChars.toString(),
                    "dropped" to turn.context.dropped.size.toString(),
                    "route" to (turn.route?.primary?.channel?.name ?: "")
                )
            )
        }
        // 记录事件到底座事件总线（若已启动）
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            com.shadow.allthings.runtime.EventDispatcher.publish(
                kind = "kernel.turn",
                source = turn.source,
                detail = turn.summary(),
                priority = if (ok) 0 else 2
            )
        }
    }

    /** 绑定待填槽并统一管理 90 秒超时。 */
    fun bindPending(
        intent: String,
        slotKey: String,
        question: String,
        baseSlots: Map<String, String> = emptyMap(),
        validator: (String) -> Boolean = { it.isNotBlank() }
    ) = discourseEngine.bindPending(intent, slotKey, question, baseSlots, validator)

    private fun planDagIfNeeded(text: String): SwarmDag? {
        val t = text.trim()
        val multi = Regex("(然后|接着|随后|之后|同时|并且|以及|；|;)").containsMatchIn(t)
        val explicit = t.startsWith("拆解任务") || t.startsWith("蜂群") || t.startsWith("分几个分身")
        if (!multi && !explicit) return null
        if (t.length < 8) return null
        val dag = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DoctorLifeKernel") {
            SwarmDag.plan(t)
        }.getOrNull() ?: return null
        return dag.takeIf { it.nodes.size >= 2 && it.validate() == null }
    }

    /** 供「生命内核自检」与 UI 展示的一行摘要。 */
    fun snapshot(): String {
        val hub = GlobalUiStateHub.current
        val last = lastTurn()
        return buildString {
            append("DoctorLifeKernel 在线｜上下文预算 ").append(contextAssembler.budget()).append(" 字符")
            append("｜待填槽=").append(if (ConversationKernel.hasPending("main")) "有" else "无")
            append("｜UI状态=").append(hub.phase.name).append("#").append(hub.revision)
            append("｜最近回合=").append(last?.summary() ?: "尚未处理")
            append("｜轨迹 ").append(TraceLog.dump().size).append(" 条")
        }
    }
}
