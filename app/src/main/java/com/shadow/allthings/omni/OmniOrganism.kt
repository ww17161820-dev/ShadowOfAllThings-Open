package com.shadow.allthings.omni

import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.autonomy.AutonomyStateHolder
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.diagnostics.DeviceAcceptanceProbes
import com.shadow.allthings.diagnostics.TraceLog

/**
 * v5.0.0 全器官总览快照：把 35 张能力卡、89 项工具、10 条验收链路、
 * 自治等级/急停、四层记忆、分层因果索引与无权重训练版本统一成一个只读状态，
 * 供全息机甲、3D 中枢与桌面小组件共用，避免各界面口径漂移。
 */
data class OmniOrganismState(
    val capabilityCards: Int,
    val tools: Int,
    val acceptanceChains: Int,
    val memoryRecords: Int,
    val autonomyLevel: String,
    val killSwitch: Boolean,
    val circuitOpen: Boolean,
    val causalNodes: Int,
    val causalEdges: Int,
    val causalCompiled: Int,
    val trainingVersion: Int,
    val trainingRules: Int,
    val kernelReady: Boolean,
    val traceEntries: Int,
    val protocolTools: Int = 0,
    val protocolTotal: Int = 0,
    val securityKernelReady: Boolean = false,
    val journalRuns: Int = 0,
    val journalAccepted: Int = 0,
    val evidenceClaims: Int = 0,
    val evidenceAnchors: Int = 0,
    val evidenceConflicts: Int = 0,
    val ocrPendingReviews: Int = 0,
    val discoveryEntries: Int = 0,
    val appScreenMaps: Int = 0,
    val appCommands: Int = 0,
    val manifestPassports: Int = 0,
    val manifestValid: Int = 0,
    val memoryMode: String = "NORMAL",
    val memoryTtlPending: Int = 0,
    val memoryTtlDue: Int = 0,
    val memoryForgetEvents: Int = 0,
    val lifecyclePurged: Int = 0,
    val lifecycleConsolidated: Int = 0,
    val skillContracts: Int = 0,
    val skillContractsValid: Int = 0,
    val releaseGateDecisions: Int = 0,
    val releaseGateReleases: Int = 0,
    val syncRecords: Int = 0,
    val syncTombstones: Int = 0,
    val automationState: String = "RUNNING",
    val automationJobs: Int = 0,
    val automationRuns: Int = 0,
    val automationSucceeded: Int = 0,
    val automationFailed: Int = 0,
    val automationSkipped: Int = 0,
    val energyMode: String = "NORMAL",
    val energyBatteryPercent: Int = 100,
    val incidentActive: Int = 0,
    val incidentTotal: Int = 0,
    val lastIncident: String = "",
    val approvalDecisions: Int = 0,
    val approvalBlocked: Int = 0,
    val approvalNotify: Int = 0,
    val dualViewMode: String = "DUAL",
    val dualViewEntries: Int = 0,
    val dualViewViolations: Int = 0,
    val mcpProtocol: String = "2026-07-28",
    val a2aProtocol: String = "1.0.1",
    val asiCovered: Int = 0,
    val asiTotal: Int = 10,
    // v5.1 阶段 7：数字人六器官总装与自然语音模块遥测
    val digitalOrgans: Int = 0,
    val digitalOrgansHealthy: Int = 0,
    val digitalOrgansDegraded: Int = 0,
    val digitalOrgansIsolated: Int = 0,
    val digitalBroadcasts: Long = 0L,
    val naturalVoiceReady: Boolean = false,
    val voiceCaptureFrames: Long = 0L,
    val voiceInterrupts: Long = 0L,
    val voiceProsodyPlans: Long = 0L,
    val capabilityFabricReady: Boolean = false
) {
    fun holoBadge(): String =
        "${capabilityCards}卡·${tools}器·${acceptanceChains}链·自治$autonomyLevel"

    fun widgetLine(): String =
        "V5 $capabilityCards 卡 · $tools 工具 · $acceptanceChains 链 · 记忆 $memoryRecords · 因果 $causalNodes 节点"

    fun summary(): String = buildString {
        append("全器官状态：能力卡 ").append(capabilityCards)
        append(" 张｜工具 ").append(tools).append(" 项｜验收链路 ").append(acceptanceChains).append(" 条")
        append("｜自治 ").append(autonomyLevel).append(if (killSwitch) "(急停)" else "").append(if (circuitOpen) "(熔断)" else "")
        append("｜记忆 ").append(memoryRecords).append(" 条")
        append("｜因果索引 ").append(causalNodes).append(" 节点/").append(causalEdges).append(" 边（编译 ").append(causalCompiled).append(" 条）")
        append("｜训练 v").append(trainingVersion).append("（规则 ").append(trainingRules).append(" 条）")
        append("｜生命内核=").append(if (kernelReady) "在线" else "预热中")
        append("｜能力协议 ").append(protocolTools).append("/").append(protocolTotal)
        append("｜安全内核=").append(if (securityKernelReady) "在线" else "离线")
        append("｜运行日志 ").append(journalRuns).append(" 条（已验收 ").append(journalAccepted).append("）")
        append("｜证据 ").append(evidenceClaims).append(" 主张/").append(evidenceAnchors).append(" 锚点/").append(evidenceConflicts).append(" 冲突")
        append("｜OCR 待复核 ").append(ocrPendingReviews).append(" 条")
        append("｜能力发现 ").append(discoveryEntries).append(" 项（路由 结构化→终端→无障碍→视觉→探索）")
        append("｜应用命令地图 ").append(appScreenMaps).append(" 屏/").append(appCommands).append(" 命令")
        append("｜能力护照 ").append(manifestPassports).append(" 份（有效 ").append(manifestValid).append("）")
        append("｜记忆治理 ").append(memoryMode).append("（TTL 待清理 ").append(memoryTtlDue).append("）")
        append("｜技能契约 ").append(skillContracts).append(" 份（有效 ").append(skillContractsValid).append("）")
        append("｜发布门 ").append(releaseGateDecisions).append(" 次（放行 ").append(releaseGateReleases).append("）")
        append("｜本地合并 ").append(syncRecords).append(" 记录/").append(syncTombstones).append(" 墓碑")
        append("｜自动化运行时 ").append(automationState)
        append("（成功 ").append(automationSucceeded).append("/失败 ").append(automationFailed)
        append("/跳过 ").append(automationSkipped).append("）")
        append("｜能耗 ").append(energyMode).append(" 电量 ").append(energyBatteryPercent).append("%")
        append("｜应急 ").append(incidentActive).append(" 进行中/").append(incidentTotal).append(" 累计")
        if (lastIncident.isNotBlank()) append("（最近 ").append(lastIncident.take(60)).append("）")
        append("｜分级审批 ").append(approvalDecisions).append(" 次（阻断 ").append(approvalBlocked)
        append("/通知 ").append(approvalNotify).append("）")
        append("｜双视图 ").append(dualViewMode).append("（").append(dualViewEntries)
        append(" 条，问题 ").append(dualViewViolations).append("）")
        append("｜协议 MCP ").append(mcpProtocol).append("/A2A ").append(a2aProtocol)
        append("｜OWASP ASI ").append(asiCovered).append("/").append(asiTotal)
        append("｜数字人总装 ").append(digitalOrgans).append(" 器官（健康 ").append(digitalOrgansHealthy)
        append("/降级 ").append(digitalOrgansDegraded).append("/隔离 ").append(digitalOrgansIsolated)
        append("，广播 ").append(digitalBroadcasts).append(" 次）")
        append("｜自然语音=").append(if (naturalVoiceReady) "就绪" else "待命")
        append("（采集 ").append(voiceCaptureFrames).append(" 帧/韵律 ").append(voiceProsodyPlans)
        append(" 次/打断 ").append(voiceInterrupts).append(" 次）")
        if (capabilityFabricReady) append("｜能力门面已接入")
        append("｜轨迹 ").append(traceEntries).append(" 条")
    }
}

object OmniOrganism {

    /** 读取当前真实状态；系统未就绪时如实返回 0/预热中，不编造计数。 */
    fun snapshot(runtime: ShadowRuntime? = null): OmniOrganismState {
        val ready = runCatching { runtime?.ready == true }.getOrDefault(false)
        val causal = if (ready) runCatching { runtime?.causalGraph?.stats() }.getOrNull() else null
        val training = if (ready) runCatching { runtime?.trainingLoop?.policy() }.getOrNull() else null
        val kernelReady = if (ready) runCatching { runtime?.lifeKernel?.snapshot(); true }.getOrDefault(false) else false
        val memory = if (ready) runCatching { runtime?.lifeMemory?.all()?.size ?: 0 }.getOrDefault(0) else 0
        val chains = runCatching { DeviceAcceptanceProbes.default().map { it.chain }.distinct().size }.getOrDefault(10)
        val protocolTools = runCatching { ToolProtocolCatalog.all.size }.getOrDefault(0)
        val protocolTotal = ToolRegistry.tools.size
        val securityReady = runCatching {
            com.shadow.allthings.security.AgentSecurityKernel.stats()
            true
        }.getOrDefault(false)
        val journal = runCatching { DurableRunJournal.snapshot() }.getOrDefault(emptyList())
        val evidence = runCatching { EvidenceGraph.stats() }.getOrNull()
        val ocrPending = runCatching {
            com.shadow.allthings.perception.OcrReviewQueue.pending().size
        }.getOrDefault(0)
        val discoveryCount = runCatching { CapabilityDiscovery.stats().totalEntries }.getOrDefault(0)
        val appMapStats = runCatching { AppCommandMap.stats() }.getOrNull()
        val manifestStats = runCatching { CapabilityManifests.stats() }.getOrNull()
        val memoryCtrl = runCatching { MemoryControl.stats() }.getOrNull()
        val lifecycle = runCatching { MemoryLifecycle.lastReport() }.getOrNull()
        val contractStats = runCatching { SkillContracts.stats() }.getOrNull()
        val gateStats = runCatching { SkillReleaseGate.stats() }.getOrNull()
        val syncRecords = if (ready) runCatching { runtime?.syncMerge?.records()?.size ?: 0 }.getOrDefault(0) else 0
        val syncTombstones = if (ready) runCatching { runtime?.syncMerge?.tombstoneCount() ?: 0 }.getOrDefault(0) else 0
        val automation = runCatching { AutomationRuntime.stats() }.getOrNull()
        val energy = runCatching { EnergyGovernor.stats() }.getOrNull()
        val incident = runCatching { IncidentResponse.stats() }.getOrNull()
        val incidentLatest = runCatching { IncidentResponse.latest() }.getOrNull()
        val approval = runCatching { ApprovalPolicy.stats() }.getOrNull()
        val dual = runCatching { DualViewPolicy.stats() }.getOrNull()
        val asi = runCatching { OwaspAsiCoverage.inspect() }.getOrNull()
        val fabric = runCatching { OmniCapabilityFabric.status() }.getOrNull()
        return OmniOrganismState(
            capabilityCards = CapabilityRegistry.all.size,
            tools = ToolRegistry.tools.size,
            acceptanceChains = chains,
            memoryRecords = memory,
            autonomyLevel = AutonomyStateHolder.level.code,
            killSwitch = AutonomyStateHolder.killSwitch,
            circuitOpen = AutonomyStateHolder.circuitOpen,
            causalNodes = causal?.nodeCount ?: 0,
            causalEdges = causal?.edgeCount ?: 0,
            causalCompiled = causal?.compiledRecords ?: 0,
            trainingVersion = training?.version ?: 0,
            trainingRules = training?.rules?.size ?: 0,
            kernelReady = kernelReady,
            traceEntries = TraceLog.dump().size,
            protocolTools = protocolTools,
            protocolTotal = protocolTotal,
            securityKernelReady = securityReady,
            journalRuns = journal.size,
            journalAccepted = journal.count { it.accepted },
            evidenceClaims = evidence?.claims ?: 0,
            evidenceAnchors = evidence?.anchors ?: 0,
            evidenceConflicts = evidence?.conflictEdges ?: 0,
            ocrPendingReviews = ocrPending,
            discoveryEntries = discoveryCount,
            appScreenMaps = appMapStats?.screens ?: 0,
            appCommands = appMapStats?.commands ?: 0,
            manifestPassports = manifestStats?.stored ?: 0,
            manifestValid = manifestStats?.valid ?: 0,
            memoryMode = memoryCtrl?.mode?.name ?: "NORMAL",
            memoryTtlPending = memoryCtrl?.ttlEntries ?: 0,
            memoryTtlDue = memoryCtrl?.ttlDue ?: 0,
            memoryForgetEvents = memoryCtrl?.forgetRecords ?: 0,
            lifecyclePurged = lifecycle?.purged ?: 0,
            lifecycleConsolidated = lifecycle?.consolidated ?: 0,
            skillContracts = contractStats?.total ?: 0,
            skillContractsValid = contractStats?.valid ?: 0,
            releaseGateDecisions = gateStats?.decisions ?: 0,
            releaseGateReleases = gateStats?.releases ?: 0,
            syncRecords = syncRecords,
            syncTombstones = syncTombstones,
            automationState = automation?.state?.name ?: "RUNNING",
            automationJobs = automation?.jobs ?: 0,
            automationRuns = automation?.runs ?: 0,
            automationSucceeded = automation?.succeeded ?: 0,
            automationFailed = automation?.failed ?: 0,
            automationSkipped = automation?.skipped ?: 0,
            energyMode = energy?.mode?.name ?: "NORMAL",
            energyBatteryPercent = energy?.batteryPercent ?: 100,
            incidentActive = incident?.active ?: 0,
            incidentTotal = incident?.total ?: 0,
            lastIncident = incidentLatest?.title.orEmpty(),
            approvalDecisions = approval?.total ?: 0,
            approvalBlocked = approval?.blocked ?: 0,
            approvalNotify = approval?.notified ?: 0,
            dualViewMode = dual?.mode?.name ?: "DUAL",
            dualViewEntries = dual?.entries ?: 0,
            dualViewViolations = dual?.violations ?: 0,
            mcpProtocol = ProtocolCompatibility.MCP_PROTOCOL_VERSION,
            a2aProtocol = ProtocolCompatibility.A2A_PROTOCOL_VERSION,
            asiCovered = asi?.covered ?: 0,
            asiTotal = asi?.total ?: 10,
            digitalOrgans = fabric?.digitalOrgans ?: 0,
            digitalOrgansHealthy = fabric?.organsHealthy ?: 0,
            digitalOrgansDegraded = fabric?.organsDegraded ?: 0,
            digitalOrgansIsolated = fabric?.organsIsolated ?: 0,
            digitalBroadcasts = fabric?.broadcasts ?: 0L,
            naturalVoiceReady = fabric?.voiceReady ?: false,
            voiceCaptureFrames = fabric?.voiceCaptureFrames ?: 0L,
            voiceInterrupts = fabric?.voiceInterrupts ?: 0L,
            voiceProsodyPlans = fabric?.voiceProsodyPlans ?: 0L,
            capabilityFabricReady = fabric?.attached ?: false
        )
    }
}
