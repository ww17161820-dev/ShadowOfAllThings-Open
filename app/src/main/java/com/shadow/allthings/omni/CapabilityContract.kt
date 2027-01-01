package com.shadow.allthings.omni

import java.security.MessageDigest

/**
 * v5.1 阶段 1：万物能力契约。
 *
 * 把工具、技能、设备与外部适配器统一描述为“输入类型 → 输出类型”的可调用能力，
 * 所有能力必须声明来源、信任级别、风险、审批、幂等、可逆、前置/后置条件与回滚。
 * 这里只做本地确定性建模，不依赖任何外部模型。
 */
enum class CapabilityLayer(val label: String) {
    RUNTIME("运行底座"),
    SECURITY("安全治理"),
    BUS("能力总线"),
    COGNITION("认知知识"),
    PERCEPTION("对话感知"),
    EXECUTION("执行自动化"),
    MEMORY("记忆学习"),
    COLLABORATION("协作同步"),
    EVALUATION("评测观测"),
    DELIVERY("呈现交互")
}

enum class CapabilitySource(val label: String) {
    LOCAL("本机"),
    DEVICE("设备"),
    WEB("网页"),
    EXTERNAL("外部适配器"),
    MCP("MCP"),
    A2A("A2A"),
    SYSTEM("系统")
}

enum class TrustLevel(val label: String) {
    LOCAL_TRUSTED("本地可信"),
    USER_INPUT("用户输入"),
    UNTRUSTED_WEB("不可信网页"),
    UNTRUSTED_TOOL("不可信工具输出"),
    INTER_AGENT("跨智能体")
}

enum class CapabilityRisk(val label: String, val weight: Int) {
    LOW("低", 1),
    MEDIUM("中", 2),
    HIGH("高", 3),
    CRITICAL("极高", 4)
}

enum class ApprovalLevel(val label: String, val weight: Int) {
    AUTO("自动", 0),
    NOTIFY("通知", 1),
    CONFIRM("确认", 2),
    PREVIEW_CONFIRM("预览后明确确认", 3),
    BLOCK("阻断", 4)
}

enum class CapabilityStatus(val label: String) {
    READY("已接入"),
    ADAPTER_READY("适配器可接"),
    NEEDS_DEVICE("待真机"),
    BOUNDARY_EXCLUDED("0模型边界外"),
    UNKNOWN("未注册")
}

enum class VerificationMode(val label: String) {
    NONE("无"),
    READBACK("回读校验"),
    SCREEN("屏幕校验"),
    HARDWARE("硬件回读"),
    TEST("测试校验"),
    POLICY("策略校验"),
    MANUAL("人工确认")
}

enum class PrivacyMode(val label: String) {
    NORMAL("正常"),
    INCOGNITO("本次不记忆"),
    WITHHOLD("暂不引用")
}

/**
 * 能力描述符：任何工具/技能/设备/外部能力进入主链路前必须有一份。
 */
data class CapabilityDescriptor(
    val id: String,
    val layer: CapabilityLayer,
    val name: String,
    val domain: String,
    val source: CapabilitySource = CapabilitySource.LOCAL,
    val trust: TrustLevel = TrustLevel.LOCAL_TRUSTED,
    val risk: CapabilityRisk = CapabilityRisk.LOW,
    val approval: ApprovalLevel = ApprovalLevel.AUTO,
    val status: CapabilityStatus = CapabilityStatus.READY,
    val idempotent: Boolean = true,
    val reversible: Boolean = true,
    val privileged: Boolean = false,
    val timeoutMs: Int = 30_000,
    val maxAttempts: Int = 1,
    val preconditions: List<String> = emptyList(),
    val postconditions: List<String> = emptyList(),
    val verifier: VerificationMode = VerificationMode.READBACK,
    val rollback: String = "无副作用，无需回滚",
    val description: String = "",
    val tags: List<String> = emptyList()
) {
    val requiresApproval: Boolean get() = approval.weight >= ApprovalLevel.CONFIRM.weight
    val isBoundaryExcluded: Boolean get() = status == CapabilityStatus.BOUNDARY_EXCLUDED
    val isUnknown: Boolean get() = status == CapabilityStatus.UNKNOWN

    /** 供清单与能力发现使用的规范化文本，字段顺序固定，保证哈希稳定。 */
    fun canonicalText(): String = listOf(
        id, layer.name, name, domain, source.name, trust.name, risk.name, approval.name,
        status.name, idempotent.toString(), reversible.toString(), privileged.toString(),
        timeoutMs.toString(), maxAttempts.toString(), verifier.name, rollback, description,
        tags.joinToString(","), preconditions.joinToString("|"), postconditions.joinToString("|")
    ).joinToString("\n")
}

/**
 * 一次目标契约：约束、假设、成功判据、禁止动作与预算在开始时冻结。
 * 后续 AgentLoop 只能追加新的观察，不能偷偷改掉原始约束。
 */
data class GoalContract(
    val id: String,
    val goal: String,
    val constraints: List<String> = emptyList(),
    val assumptions: List<String> = emptyList(),
    val successCriteria: List<String> = emptyList(),
    val forbiddenActions: List<String> = emptyList(),
    val privacyMode: PrivacyMode = PrivacyMode.NORMAL,
    val maxSteps: Int = 600,
    val maxMillis: Long = 60_000L,
    val maxEnergyCost: Int = 100
)

/** 调用上下文：谁在调、从哪来、是否已确认、对应哪次运行。 */
data class CapabilityInvocation(
    val capabilityId: String,
    val caller: String = CALLER_LOCAL,
    val source: CapabilitySource = CapabilitySource.LOCAL,
    val argumentHint: String = "",
    val confirmed: Boolean = false,
    val manifestReapproved: Boolean = false,
    val runId: String = "",
    val now: Long = 1L
) {
    companion object {
        const val CALLER_LOCAL = "local-user"
        const val CALLER_WORKFLOW = "workflow"
        const val CALLER_DAG = "dag"
        const val CALLER_MCP = "mcp"
        const val CALLER_A2A = "a2a"
        const val CALLER_SYSTEM = "system"
        const val CALLER_TEST = "test"

        private val knownCallers = setOf(
            CALLER_LOCAL, CALLER_WORKFLOW, CALLER_DAG, CALLER_MCP,
            CALLER_A2A, CALLER_SYSTEM, CALLER_TEST
        )

        fun isKnownCaller(caller: String): Boolean = caller in knownCallers
    }
}

/**
 * 证据记录：上下文里的每一段都应能回答“来自哪、何时、怎么变换、何时失效”。
 */
data class CapabilityEvidence(
    val id: String,
    val source: String,
    val version: String = "1",
    val capturedAt: Long = 0L,
    val transformation: String = "exact",
    val confidence: Float = 1f,
    val trust: TrustLevel = TrustLevel.LOCAL_TRUSTED,
    val staleAfter: Long? = null,
    val invalidatedBy: String = "",
    val summary: String = ""
) {
    fun isStale(now: Long): Boolean = staleAfter != null && now > staleAfter
}

enum class VerificationOutcome(val label: String) {
    VERIFIED("已验证"),
    FAILED("失败"),
    UNVERIFIED("未验证"),
    PARTIAL("部分验证")
}

data class VerificationResult(
    val outcome: VerificationOutcome,
    val detail: String,
    val evidenceIds: List<String> = emptyList(),
    val at: Long = 0L
) {
    val passed: Boolean get() = outcome == VerificationOutcome.VERIFIED
}

data class RollbackResult(
    val attempted: Boolean,
    val success: Boolean,
    val detail: String
)

/** 安全内核的统一裁决结果。 */
data class SecurityDecision(
    val allowed: Boolean,
    val needsApproval: Boolean,
    val approvalLevel: ApprovalLevel,
    val risk: CapabilityRisk,
    val capabilityId: String,
    val reason: String,
    val auditRequired: Boolean = true,
    /** 运行回执编号：对应 TraceLog 里的安全审计条目，便于后续证据链追溯。 */
    val auditId: String = ""
)

/** 稳定 SHA-256 摘要工具，供能力清单与描述哈希使用。 */
object CapabilityDigest {
    fun sha256(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
