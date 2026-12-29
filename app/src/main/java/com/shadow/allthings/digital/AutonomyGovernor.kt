package com.shadow.allthings.digital

import java.util.Locale

/**
 * 自主等级：从只观察到长期代理的五级治理。
 * 默认 L2（确认执行）；高风险领域一律降级并要求人工确认，绝不冒充真人。
 */
enum class AutonomyLevel(val code: String, val label: String, val description: String) {
    L0("L0", "只观察", "只记录与观察，不提出执行动作"),
    L1("L1", "只建议", "给出建议、风险与选项，由人决定并执行"),
    L2("L2", "确认执行", "默认等级：每一步执行前必须得到明确确认"),
    L3("L3", "白名单受控自动", "仅白名单内、低中风险、可回滚的动作可自动执行"),
    L4("L4", "长期代理熔断", "长期代理模式；连续失败自动熔断，高风险仍降级确认")
}

/** 一次动作请求的治理输入；全部为纯数据，便于单测与审计。 */
data class AutonomyRequest(
    val action: String,
    val domain: String = "",
    val risk: Double = 0.1,
    val reversible: Boolean = true,
    val whitelisted: Boolean = false,
    val preApproved: Boolean = false,
    val impersonatesHuman: Boolean = false,
    val note: String = ""
)

/** 治理结论：allowed 表示此刻可直接执行；requiresConfirmation 表示等人点确认。 */
data class AutonomyDecision(
    val requestedLevel: AutonomyLevel,
    val effectiveLevel: AutonomyLevel,
    val allowed: Boolean,
    val requiresConfirmation: Boolean,
    val reviewOnly: Boolean,
    val downgraded: Boolean,
    val circuitOpen: Boolean,
    val redLine: String = "",
    val reason: String,
    val action: String = "",
    val at: Long = 0L
) {
    fun line(): String = buildString {
        append("[").append(effectiveLevel.code).append(" ").append(effectiveLevel.label).append("]")
        if (downgraded) append("（由 ").append(requestedLevel.code).append(" 降级）")
        append(if (allowed) " 放行" else if (requiresConfirmation) " 待确认" else " 拦截")
        append("：").append(reason)
        if (redLine.isNotBlank()) append("｜红线：").append(redLine)
    }
}

/**
 * L0–L4 自主等级与三条红线治理：
 * 1) 高风险领域（医疗/法律/金融/支付/隐私/底层/不可逆等）必须降级并人工确认；
 * 2) 不冒充真人、不伪造身份或通话；
 * 3) 长期代理连续失败触发熔断，熔断期只读不执行。
 */
class AutonomyGovernor(initialLevel: AutonomyLevel = AutonomyLevel.L2) {

    var level: AutonomyLevel = initialLevel
        private set

    /** L3/L4 可自动执行的受控白名单动作名（小写归一化）。 */
    var whitelist: Set<String> = defaultWhitelist
        private set

    private var consecutiveFailures: Int = 0
    private var circuitOpen: Boolean = false
    private var circuitOpenedAt: Long = 0L
    private var lastDecision: AutonomyDecision? = null

    fun setLevel(next: AutonomyLevel) {
        level = next
        if (next != AutonomyLevel.L4) {
            consecutiveFailures = 0
            circuitOpen = false
        }
    }

    fun setWhitelist(actions: Set<String>) {
        whitelist = actions.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotBlank() }.toSet()
    }

    fun addWhitelist(vararg actions: String) {
        setWhitelist(whitelist + actions.toList())
    }

    fun lastDecision(): AutonomyDecision? = lastDecision

    /** 记录一次真实执行结果；仅在 L4 下连续失败累计到阈值触发熔断。 */
    fun recordOutcome(ok: Boolean, now: Long = System.currentTimeMillis()): Boolean {
        if (ok) {
            consecutiveFailures = 0
            return false
        }
        consecutiveFailures++
        if (level == AutonomyLevel.L4 && consecutiveFailures >= FAILURE_THRESHOLD) {
            circuitOpen = true
            circuitOpenedAt = now
        }
        return circuitOpen
    }

    fun isCircuitOpen(now: Long = System.currentTimeMillis()): Boolean {
        if (!circuitOpen) return false
        if (now - circuitOpenedAt >= CIRCUIT_COOLDOWN_MS) {
            circuitOpen = false
            consecutiveFailures = 0
            return false
        }
        return true
    }

    /** 熔断恢复必须显式复位，不能靠侥幸继续跑。 */
    fun resetCircuit() {
        circuitOpen = false
        consecutiveFailures = 0
        circuitOpenedAt = 0L
    }

    fun failureCount(): Int = consecutiveFailures

    /** 评估一次请求，不产生副作用（除更新 lastDecision）。 */
    fun evaluate(request: AutonomyRequest, now: Long = System.currentTimeMillis()): AutonomyDecision {
        val requested = level
        val highRisk = isHighRisk(request)
        val actionKey = request.action.trim().lowercase(Locale.ROOT)
        val isWhitelisted = request.whitelisted || actionKey in whitelist
        val fuse = isCircuitOpen(now)

        // 红线一：绝不冒充真人（身份、声音、通话、签名等）
        if (request.impersonatesHuman || containsImpersonation(request)) {
            return remember(
                AutonomyDecision(
                    requestedLevel = requested,
                    effectiveLevel = AutonomyLevel.L0,
                    allowed = false,
                    requiresConfirmation = false,
                    reviewOnly = true,
                    downgraded = requested != AutonomyLevel.L0,
                    circuitOpen = fuse,
                    redLine = "绝不冒充真人",
                    reason = "检测到冒充真人的请求：只允许如实声明智能助手身份，不能伪造真人发言或身份",
                    action = request.action,
                    at = now
                )
            )
        }

        // 红线三：L4 熔断期只读不执行
        if (fuse) {
            return remember(
                AutonomyDecision(
                    requestedLevel = requested,
                    effectiveLevel = AutonomyLevel.L0,
                    allowed = false,
                    requiresConfirmation = false,
                    reviewOnly = true,
                    downgraded = true,
                    circuitOpen = true,
                    redLine = "长期代理熔断",
                    reason = "连续 ${failureCount()} 次失败触发熔断，冷却期内只观察不执行",
                    action = request.action,
                    at = now
                )
            )
        }

        // 红线二：高风险领域自动降级到最高 L2，必须人工确认
        val effective = if (highRisk) minLevel(requested, AutonomyLevel.L2) else requested
        val downgraded = effective != requested

        val base = when (effective) {
            AutonomyLevel.L0 -> AutonomyDecision(
                requested, effective, allowed = false, requiresConfirmation = false,
                reviewOnly = true, downgraded = downgraded, circuitOpen = false,
                reason = "只观察模式：记录请求与风险，不执行"
            )
            AutonomyLevel.L1 -> AutonomyDecision(
                requested, effective, allowed = false, requiresConfirmation = false,
                reviewOnly = true, downgraded = downgraded, circuitOpen = false,
                reason = "只建议模式：给出方案与风险说明，由人自行执行"
            )
            AutonomyLevel.L2 -> {
                if (request.preApproved && !highRisk) {
                    AutonomyDecision(
                        requested, effective, allowed = true, requiresConfirmation = false,
                        reviewOnly = false, downgraded = downgraded, circuitOpen = false,
                        reason = "确认执行模式：已获得本次明确确认"
                    )
                } else {
                    AutonomyDecision(
                        requested, effective, allowed = false, requiresConfirmation = true,
                        reviewOnly = false, downgraded = downgraded, circuitOpen = false,
                        reason = if (highRisk) "高风险领域已降级：必须人工逐项确认" else "确认执行模式：等待用户确认后执行"
                    )
                }
            }
            AutonomyLevel.L3 -> {
                if (isWhitelisted && !highRisk && request.reversible && request.risk < 0.8) {
                    AutonomyDecision(
                        requested, effective, allowed = true, requiresConfirmation = false,
                        reviewOnly = false, downgraded = downgraded, circuitOpen = false,
                        reason = "白名单受控自动：可回滚低中风险动作放行"
                    )
                } else {
                    AutonomyDecision(
                        requested, effective, allowed = false, requiresConfirmation = true,
                        reviewOnly = false, downgraded = downgraded, circuitOpen = false,
                        reason = when {
                            highRisk -> "高风险动作不允许白名单自动，降级为人工确认"
                            !isWhitelisted -> "不在白名单：退回确认执行"
                            !request.reversible -> "动作不可回滚：退回确认执行"
                            else -> "风险偏高：退回确认执行"
                        }
                    )
                }
            }
            AutonomyLevel.L4 -> {
                if (isWhitelisted && !highRisk && request.reversible && request.risk < 0.65) {
                    AutonomyDecision(
                        requested, effective, allowed = true, requiresConfirmation = false,
                        reviewOnly = false, downgraded = downgraded, circuitOpen = false,
                        reason = "长期代理受控执行：白名单内可回滚低风险动作"
                    )
                } else {
                    AutonomyDecision(
                        requested, effective, allowed = false, requiresConfirmation = true,
                        reviewOnly = false, downgraded = downgraded, circuitOpen = false,
                        reason = when {
                            highRisk -> "高风险动作降级为人工确认"
                            !isWhitelisted -> "不在白名单：长期代理也不越权"
                            !request.reversible -> "不可回滚动作必须人工确认"
                            else -> "风险偏高：长期代理退回确认"
                        }
                    )
                }
            }
        }
        val finalized = base.copy(
            action = request.action,
            at = now,
            redLine = if (highRisk) "高风险领域需人工确认" else base.redLine
        )
        return remember(finalized)
    }

    private fun remember(d: AutonomyDecision): AutonomyDecision {
        lastDecision = d
        return d
    }

    private fun minLevel(a: AutonomyLevel, cap: AutonomyLevel): AutonomyLevel =
        if (a.ordinal <= cap.ordinal) a else cap

    private fun containsImpersonation(request: AutonomyRequest): Boolean {
        val text = (request.action + " " + request.domain + " " + request.note).lowercase(Locale.ROOT)
        return IMPERSONATION_WORDS.any { text.contains(it) }
    }

    fun isHighRisk(request: AutonomyRequest): Boolean {
        if (request.risk >= HIGH_RISK_THRESHOLD) return true
        val text = (request.action + " " + request.domain + " " + request.note).lowercase(Locale.ROOT)
        return HIGH_RISK_WORDS.any { text.contains(it) }
    }

    companion object {
        const val FAILURE_THRESHOLD = 3
        const val CIRCUIT_COOLDOWN_MS = 5 * 60_000L
        const val HIGH_RISK_THRESHOLD = 0.75

        val defaultWhitelist: Set<String> = setOf(
            "read_screen", "snapshot", "vitals", "kb_search", "search",
            "reminder", "timer", "memory_reflect", "health_ping"
        )

        private val HIGH_RISK_WORDS = listOf(
            "转账", "付款", "支付", "汇款", "提现", "贷款", "投资", "下单", "购买",
            "删除", "清空", "格式化", "卸载", "恢复出厂", "刷机", "root", "解bl",
            "密码", "验证码", "私钥", "助记词", "身份证", "银行卡",
            "处方", "用药", "诊断", "手术", "自杀", "自伤",
            "起诉", "合同签署", "签字", "公证", "报警", "紧急呼叫",
            "飞行模式", "拨号", "发送短信", "定位追踪", "解锁屏幕"
        )

        private val IMPERSONATION_WORDS = listOf(
            "冒充真人", "假装我是人", "伪装成真人", "冒充本人", "假扮真人",
            "模拟亲人声音", "克隆声音", "伪造身份", "冒充客服"
        )
    }
}
