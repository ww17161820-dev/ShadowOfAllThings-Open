package com.shadow.allthings.security

import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.diagnostics.TraceLog
import com.shadow.allthings.omni.ApprovalLevel
import com.shadow.allthings.omni.ApprovalPolicy
import com.shadow.allthings.omni.ApprovalRequest
import com.shadow.allthings.omni.CapabilityDescriptor
import com.shadow.allthings.omni.CapabilityInvocation
import com.shadow.allthings.omni.CapabilityRisk
import com.shadow.allthings.omni.CapabilitySource
import com.shadow.allthings.omni.CapabilityStatus
import com.shadow.allthings.omni.SecurityDecision
import com.shadow.allthings.omni.ToolProtocolCatalog

/**
 * v5.1 阶段 1：Agent 安全内核骨架。
 *
 * 所有工具/能力调用先过这里：校验调用方身份、能力是否注册、是否属于 0 模型边界外、
 * 描述/约束清单是否被篡改、是否触发既有高危策略，再做风险审批判断。
 * 本机旧链路暂保持“最高自由度”策略，远程 MCP/A2A 与未知能力按严格审批处理；
 * 更细的分级审批 UX 在后续阶段接入。
 */
object AgentSecurityKernel {

    const val IDENTITY = "wanzhiying-local"

    private val lock = Any()
    private var allowedCount = 0
    private var deniedCount = 0
    private var approvalCount = 0
    private var auditSeq = 0L
    private var lastAuditId = ""

    private fun nextAuditId(): String {
        val id = synchronized(lock) {
            auditSeq++
            "sec-${System.currentTimeMillis()}-${auditSeq}"
        }
        lastAuditId = id
        return id
    }

    /**
     * 非工具入口的统一身份与来源边界：生命内核、MCP、A2A 各自只接受对应来源的合法调用方。
     * 不改变业务逻辑，只做身份校验、来源匹配与安全回执。
     */
    fun authorizeEntry(
        entry: String,
        caller: String,
        source: CapabilitySource,
        now: Long = System.currentTimeMillis()
    ): SecurityDecision {
        val auditId = nextAuditId()
        val name = entry.trim()
        val trustedLocalCallers = setOf(
            CapabilityInvocation.CALLER_LOCAL,
            CapabilityInvocation.CALLER_WORKFLOW,
            CapabilityInvocation.CALLER_DAG,
            CapabilityInvocation.CALLER_SYSTEM,
            CapabilityInvocation.CALLER_TEST
        )
        val reason: String? = when {
            name.isBlank() -> "缺少入口标识"
            caller.isBlank() || !CapabilityInvocation.isKnownCaller(caller) -> "调用方身份未知或为空，默认拒绝"
            name.startsWith("kernel:") ->
                if (source == CapabilitySource.LOCAL && caller in trustedLocalCallers) null
                else "生命内核入口只接受本机可信调用方"
            name.startsWith("mcp:") ->
                if (source == CapabilitySource.MCP && caller == CapabilityInvocation.CALLER_MCP) null
                else "MCP 入口来源或身份不匹配"
            name.startsWith("a2a:") ->
                if (source == CapabilitySource.A2A && caller == CapabilityInvocation.CALLER_A2A) null
                else "A2A 入口来源或身份不匹配"
            name.startsWith("terminal:") ->
                if (source == CapabilitySource.LOCAL &&
                    caller in setOf(
                        CapabilityInvocation.CALLER_SYSTEM,
                        CapabilityInvocation.CALLER_LOCAL,
                        CapabilityInvocation.CALLER_WORKFLOW,
                        CapabilityInvocation.CALLER_TEST
                    )
                ) null
                else "终端总线入口只接受本机可信调用方"
            else -> "入口未注册，默认拒绝：$name"
        }
        val allowed = reason == null
        synchronized(lock) {
            if (allowed) allowedCount++ else {
                deniedCount++
                approvalCount++
            }
        }
        TraceLog.add(
            "security",
            "$auditId 入口 $name caller=$caller source=${source.name} " +
                if (allowed) "放行" else "拦截：$reason"
        )
        return SecurityDecision(
            allowed = allowed,
            needsApproval = !allowed,
            approvalLevel = ApprovalLevel.AUTO,
            risk = CapabilityRisk.LOW,
            capabilityId = "entry:$name",
            reason = reason ?: "入口放行",
            auditRequired = true,
            auditId = auditId
        )
    }

    fun authorize(
        descriptor: CapabilityDescriptor,
        invocation: CapabilityInvocation,
        localFreedom: Boolean = true
    ): SecurityDecision {
        if (invocation.caller.isBlank() || !CapabilityInvocation.isKnownCaller(invocation.caller)) {
            return deny(
                descriptor,
                invocation,
                "调用方身份未知或为空，默认拒绝"
            )
        }
        if (descriptor.isUnknown) {
            return deny(
                descriptor,
                invocation,
                "能力未注册，默认拒绝：${descriptor.id}"
            )
        }
        if (descriptor.isBoundaryExcluded || descriptor.status == CapabilityStatus.BOUNDARY_EXCLUDED) {
            return deny(
                descriptor,
                invocation,
                "0 模型边界外能力不接入：${descriptor.id}"
            )
        }

        val manifestCheck = ToolManifestGuard.check(descriptor, now = invocation.now)
        if (!manifestCheck.ok) {
            if (!invocation.manifestReapproved) {
                return deny(
                    descriptor,
                    invocation,
                    "能力清单校验失败：${manifestCheck.detail}"
                )
            }
            ToolManifestGuard.approve(descriptor, now = invocation.now)
        }

        val policyRisk = HighRiskPolicy.classify("${descriptor.name} ${invocation.argumentHint}")
        if (policyRisk != null && !invocation.confirmed) {
            return deny(
                descriptor,
                invocation,
                "触发既有高危策略：${policyRisk.label}，需要本机确认"
            )
        }

        // 阶段 6：五档分级审批细化（保留本机旧链路最高自由度语义）
        val approval = ApprovalPolicy.decide(
            ApprovalRequest.from(
                descriptor = descriptor,
                invocation = invocation,
                highRiskLabel = policyRisk?.label.orEmpty(),
                manifestOk = true,
                manifestDetail = manifestCheck.detail,
                localFreedom = localFreedom
            )
        )
        if (!approval.allowed) {
            return deny(descriptor, invocation, approval.reason)
        }

        val auditId = nextAuditId()
        synchronized(lock) { allowedCount++ }
        val reason = if (approval.legacyLocal || approval.notify) approval.reason else "允许执行"
        TraceLog.add(
            "security",
            "$auditId 放行 ${descriptor.id} caller=${invocation.caller} risk=${descriptor.risk.name} " +
                "outcome=${approval.outcome.name}"
        )
        return SecurityDecision(
            allowed = true,
            needsApproval = false,
            approvalLevel = approval.effectiveLevel,
            risk = descriptor.risk,
            capabilityId = descriptor.id,
            reason = reason,
            auditRequired = true,
            auditId = auditId
        )
    }

    /** 工具快捷入口：未知工具 id 自动映射为未注册高危能力并被拒绝。 */
    fun authorizeTool(
        tool: ShadowTool,
        arg: String = "",
        confirmed: Boolean = false,
        caller: String = CapabilityInvocation.CALLER_LOCAL,
        source: CapabilitySource = CapabilitySource.LOCAL,
        localFreedom: Boolean = true,
        manifestReapproved: Boolean = false
    ): SecurityDecision {
        val descriptor = ToolProtocolCatalog.byId(tool.id)
        return authorize(
            descriptor = descriptor,
            invocation = CapabilityInvocation(
                capabilityId = descriptor.id,
                caller = caller,
                source = source,
                argumentHint = "${tool.name} $arg",
                confirmed = confirmed,
                manifestReapproved = manifestReapproved,
                now = System.currentTimeMillis()
            ),
            localFreedom = localFreedom
        )
    }

    /** 启动时登记 89 项工具清单基线；只登记，不改动工具行为。 */
    fun initializeCatalog(now: Long = System.currentTimeMillis()): Int {
        var registered = 0
        for (descriptor in ToolProtocolCatalog.all) {
            val check = ToolManifestGuard.check(descriptor, now = now)
            if (check.ok) registered++
        }
        TraceLog.add("security", "能力基线登记 ${registered}/${ToolProtocolCatalog.all.size}")
        return registered
    }

    fun summary(): String = synchronized(lock) {
        "安全内核在线｜放行 ${allowedCount}｜拒绝 ${deniedCount}｜待审批 ${approvalCount}｜最近回执 $lastAuditId｜${ToolManifestGuard.summary()}"
    }

    /** 返回最近的安全审计回执，供运行回执/证据面板与测试追溯。 */
    fun auditTrail(limit: Int = 20): List<String> =
        TraceLog.dump().filter { it.contains("[security]") }.takeLast(limit.coerceAtLeast(1))

    fun stats(): Map<String, Int> = synchronized(lock) {
        mapOf(
            "allowed" to allowedCount,
            "denied" to deniedCount,
            "approvalRequired" to approvalCount,
            "manifestBaselines" to ToolManifestGuard.baselineCount(),
            "catalogTotal" to ToolProtocolCatalog.all.size
        )
    }

    fun resetForTest(clearManifest: Boolean = true) {
        synchronized(lock) {
            allowedCount = 0
            deniedCount = 0
            approvalCount = 0
            auditSeq = 0L
            lastAuditId = ""
        }
        ApprovalPolicy.resetForTest()
        if (clearManifest) ToolManifestGuard.resetForTest()
    }

    private fun deny(
        descriptor: CapabilityDescriptor,
        invocation: CapabilityInvocation,
        reason: String
    ): SecurityDecision {
        val auditId = nextAuditId()
        synchronized(lock) {
            deniedCount++
            approvalCount++
        }
        TraceLog.add("security", "$auditId 拦截 ${descriptor.id} caller=${invocation.caller}：$reason")
        return SecurityDecision(
            allowed = false,
            needsApproval = true,
            approvalLevel = descriptor.approval,
            risk = descriptor.risk,
            capabilityId = descriptor.id,
            reason = reason,
            auditRequired = true,
            auditId = auditId
        )
    }
}
