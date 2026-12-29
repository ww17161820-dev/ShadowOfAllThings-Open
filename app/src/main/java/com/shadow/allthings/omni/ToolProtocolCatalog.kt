package com.shadow.allthings.omni

import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ToolRegistry

/**
 * v5.1 阶段 1：89 项原生工具的统一能力协议目录。
 *
 * 只做确定性分类与描述，不改变工具原有执行逻辑；未知工具默认按极高风险处理，
 * 由 AgentSecurityKernel 拒绝或要求重新审批。
 */
data class ToolProtocolStats(
    val total: Int,
    val byLayer: Map<CapabilityLayer, Int>,
    val byRisk: Map<CapabilityRisk, Int>,
    val byApproval: Map<ApprovalLevel, Int>,
    val privileged: Int
) {
    fun summary(): String = buildString {
        append("能力协议 ").append(total).append(" 项")
        append("｜风险 低").append(byRisk[CapabilityRisk.LOW] ?: 0)
        append("/中").append(byRisk[CapabilityRisk.MEDIUM] ?: 0)
        append("/高").append(byRisk[CapabilityRisk.HIGH] ?: 0)
        append("/极高").append(byRisk[CapabilityRisk.CRITICAL] ?: 0)
        append("｜需确认 ").append((byApproval[ApprovalLevel.CONFIRM] ?: 0) + (byApproval[ApprovalLevel.PREVIEW_CONFIRM] ?: 0))
        append("｜特权 ").append(privileged)
    }
}

object ToolProtocolCatalog {

    private val built: List<CapabilityDescriptor> by lazy {
        ToolRegistry.tools.sortedBy { it.id }.map { describe(it) }
    }

    private val byIdIndex: Map<Int, CapabilityDescriptor> by lazy {
        ToolRegistry.tools.associate { it.id to describe(it) }
    }

    val all: List<CapabilityDescriptor> get() = built

    fun byId(id: Int): CapabilityDescriptor =
        byIdIndex[id] ?: unknown(id)

    fun findByCapabilityId(capabilityId: String): CapabilityDescriptor? =
        built.firstOrNull { it.id == capabilityId }

    fun describe(tool: ShadowTool): CapabilityDescriptor {
        val risk = riskOf(tool)
        val approval = approvalOf(risk)
        val privileged = tool.needsPrivilege || tool.kind == ShadowTool.Kind.PRIVILEGE
        val readOnly = isReadOnly(tool)
        val idempotent = readOnly || (tool.kind == ShadowTool.Kind.A11Y && tool.spec == "wait")
        val reversible = readOnly || (tool.kind == ShadowTool.Kind.A11Y && tool.spec == "wait")
        return CapabilityDescriptor(
            id = "tool:${tool.id}",
            layer = layerOf(tool),
            name = tool.name,
            domain = tool.domain,
            source = sourceOf(tool),
            trust = TrustLevel.LOCAL_TRUSTED,
            risk = risk,
            approval = approval,
            status = CapabilityStatus.READY,
            idempotent = idempotent,
            reversible = reversible,
            privileged = privileged,
            timeoutMs = timeoutOf(tool),
            maxAttempts = if (readOnly) 2 else 1,
            preconditions = preconditionsOf(tool),
            postconditions = postconditionsOf(tool, readOnly),
            verifier = verifierOf(tool, readOnly),
            rollback = rollbackOf(tool, readOnly),
            description = "${tool.kind.label}·${tool.domain}：${tool.name}" +
                tool.hint.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty(),
            tags = listOf(tool.kind.label, tool.domain, tool.spec)
        )
    }

    /** 未注册能力一律按极高风险处理，禁止静默执行。 */
    fun unknown(toolId: Int, name: String = "未注册工具"): CapabilityDescriptor =
        CapabilityDescriptor(
            id = "tool:$toolId",
            layer = CapabilityLayer.EXECUTION,
            name = name,
            domain = "未知",
            source = CapabilitySource.LOCAL,
            trust = TrustLevel.UNTRUSTED_TOOL,
            risk = CapabilityRisk.CRITICAL,
            approval = ApprovalLevel.PREVIEW_CONFIRM,
            status = CapabilityStatus.UNKNOWN,
            idempotent = false,
            reversible = false,
            privileged = true,
            timeoutMs = 0,
            maxAttempts = 0,
            preconditions = listOf("必须先注册能力协议"),
            postconditions = listOf("无"),
            verifier = VerificationMode.NONE,
            rollback = "禁止执行",
            description = "未注册能力：默认拒绝",
            tags = listOf("未注册")
        )

    fun stats(): ToolProtocolStats = ToolProtocolStats(
        total = built.size,
        byLayer = built.groupingBy { it.layer }.eachCount(),
        byRisk = built.groupingBy { it.risk }.eachCount(),
        byApproval = built.groupingBy { it.approval }.eachCount(),
        privileged = built.count { it.privileged }
    )

    fun summary(): String = stats().summary()

    private fun layerOf(tool: ShadowTool): CapabilityLayer = when (tool.kind) {
        ShadowTool.Kind.VISION -> CapabilityLayer.PERCEPTION
        ShadowTool.Kind.A11Y -> CapabilityLayer.EXECUTION
        ShadowTool.Kind.PRIVILEGE -> CapabilityLayer.EXECUTION
        ShadowTool.Kind.SCRIPT -> CapabilityLayer.EXECUTION
        ShadowTool.Kind.REPO -> if (tool.spec in setOf(
                "dex-search", "dex-stats", "dex-domains", "kb-search", "tools"
            )) CapabilityLayer.COGNITION else CapabilityLayer.MEMORY
        ShadowTool.Kind.SYSTEM -> when (tool.spec) {
            "vitals", "memory-guard", "policy" -> CapabilityLayer.RUNTIME
            "network", "lan-scan", "devices" -> CapabilityLayer.COLLABORATION
            "evolution" -> CapabilityLayer.MEMORY
            "kb-count" -> CapabilityLayer.COGNITION
            else -> CapabilityLayer.PERCEPTION
        }
        ShadowTool.Kind.HARDWARE -> CapabilityLayer.EXECUTION
    }

    private fun sourceOf(tool: ShadowTool): CapabilitySource = when (tool.kind) {
        ShadowTool.Kind.VISION, ShadowTool.Kind.A11Y,
        ShadowTool.Kind.PRIVILEGE, ShadowTool.Kind.HARDWARE -> CapabilitySource.DEVICE
        else -> CapabilitySource.LOCAL
    }

    private fun riskOf(tool: ShadowTool): CapabilityRisk {
        if (isReadOnly(tool)) {
            return if (tool.spec == "shizuku-probe") CapabilityRisk.MEDIUM else CapabilityRisk.LOW
        }
        return when (tool.kind) {
            ShadowTool.Kind.VISION -> CapabilityRisk.MEDIUM
            ShadowTool.Kind.A11Y -> CapabilityRisk.MEDIUM
            ShadowTool.Kind.PRIVILEGE -> CapabilityRisk.HIGH
            ShadowTool.Kind.SCRIPT -> CapabilityRisk.HIGH
            ShadowTool.Kind.REPO -> CapabilityRisk.MEDIUM
            ShadowTool.Kind.SYSTEM -> CapabilityRisk.LOW
            ShadowTool.Kind.HARDWARE -> when (tool.spec) {
                "usb-open", "usb-close", "ble-connect", "mqtt-connect", "mqtt-subscribe" ->
                    CapabilityRisk.MEDIUM
                "usb-write", "ble-write", "bt-hid-text", "bt-hid-mouse", "ir-send",
                "mqtt-publish", "modbus-write", "serial-ch9329", "serial-esp32" ->
                    CapabilityRisk.HIGH
                else -> CapabilityRisk.MEDIUM
            }
        }
    }

    private fun approvalOf(risk: CapabilityRisk): ApprovalLevel = when (risk) {
        CapabilityRisk.LOW -> ApprovalLevel.AUTO
        CapabilityRisk.MEDIUM -> ApprovalLevel.NOTIFY
        CapabilityRisk.HIGH -> ApprovalLevel.CONFIRM
        CapabilityRisk.CRITICAL -> ApprovalLevel.PREVIEW_CONFIRM
    }

    private fun isReadOnly(tool: ShadowTool): Boolean {
        val readSpecs = setOf(
            "read", "signature", "contains", "numbers", "blocks", "summary", "frame-info", "expect",
            "status", "screencap", "dump-ui", "foreground", "wm-size", "getprop",
            "dex-search", "dex-stats", "dex-domains", "kb-search", "skills", "mistakes",
            "audits", "workflows", "tools",
            "vitals", "memory-guard", "policy", "network", "lan-scan", "devices",
            "evolution", "kb-count", "foreground-app", "snapshot",
            "usb-list", "usb-read", "ble-scan", "ble-read", "sensor-status",
            "shizuku-probe", "mqtt-status", "modbus-read", "hw-status"
        )
        return tool.spec in readSpecs
    }

    private fun timeoutOf(tool: ShadowTool): Int = when (tool.kind) {
        ShadowTool.Kind.SCRIPT -> 30_000
        ShadowTool.Kind.HARDWARE -> 30_000
        ShadowTool.Kind.PRIVILEGE -> 30_000
        ShadowTool.Kind.VISION -> 20_000
        ShadowTool.Kind.A11Y -> if (tool.spec == "wait") 15_000 else 20_000
        else -> 10_000
    }

    private fun preconditionsOf(tool: ShadowTool): List<String> = buildList {
        when (tool.kind) {
            ShadowTool.Kind.VISION -> add("视觉/截图服务就绪")
            ShadowTool.Kind.A11Y -> add("无障碍服务就绪")
            ShadowTool.Kind.PRIVILEGE -> add("特权通道可用")
            ShadowTool.Kind.SCRIPT -> {
                add("执行网关放行")
                add("脚本通过 ScriptGuard 检查")
            }
            ShadowTool.Kind.REPO -> add("知识库/技能库就绪")
            ShadowTool.Kind.SYSTEM -> add("系统服务就绪")
            ShadowTool.Kind.HARDWARE -> add("对应硬件连接或权限可用")
        }
        if (tool.needsPrivilege) add("调用方具备特权能力租约")
    }

    private fun postconditionsOf(tool: ShadowTool, readOnly: Boolean): List<String> =
        if (readOnly) listOf("返回结果可被记录与核对") else listOf("动作结果可回读或明确报告失败")

    private fun verifierOf(tool: ShadowTool, readOnly: Boolean): VerificationMode = when {
        readOnly -> VerificationMode.READBACK
        tool.kind == ShadowTool.Kind.VISION -> VerificationMode.SCREEN
        tool.kind == ShadowTool.Kind.A11Y -> VerificationMode.SCREEN
        tool.kind == ShadowTool.Kind.PRIVILEGE -> VerificationMode.SCREEN
        tool.kind == ShadowTool.Kind.SCRIPT -> VerificationMode.TEST
        tool.kind == ShadowTool.Kind.REPO -> VerificationMode.READBACK
        tool.kind == ShadowTool.Kind.SYSTEM -> VerificationMode.POLICY
        tool.kind == ShadowTool.Kind.HARDWARE -> VerificationMode.HARDWARE
        else -> VerificationMode.NONE
    }

    private fun rollbackOf(tool: ShadowTool, readOnly: Boolean): String = when {
        readOnly -> "只读操作，无副作用"
        tool.kind == ShadowTool.Kind.HARDWARE -> "硬件动作无自动回滚；失败保留回读值与错误记录"
        tool.kind == ShadowTool.Kind.SCRIPT -> "由执行网关做逆序补偿；无持久副作用时无需回滚"
        else -> "无自动回滚；失败写入 TraceLog 并停止后续步骤"
    }
}
