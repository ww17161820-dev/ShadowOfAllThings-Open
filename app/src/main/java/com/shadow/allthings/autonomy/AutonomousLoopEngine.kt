package com.shadow.allthings.autonomy

import com.shadow.allthings.digital.AutonomyGovernor
import com.shadow.allthings.digital.AutonomyRequest
import com.shadow.allthings.digital.BodySnapshot

/** 后台心跳候选动作：默认低风险、可回滚，由治理器审批。 */
data class LoopCandidate(
    val action: String,
    val toolName: String = "",
    val arg: String = "",
    val domain: String = "",
    val risk: Double = 0.08,
    val reversible: Boolean = true,
    val whitelisted: Boolean = true,
    val source: String = ""
)

enum class LoopTickStatus {
    EXECUTED, IDLE, SKIPPED_KILL_SWITCH, SKIPPED_DISABLED, SKIPPED_BODY, FUSED
}

data class LoopTickResult(
    val status: LoopTickStatus,
    val reason: String,
    val executed: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    val circuitOpen: Boolean = false,
    val paused: Boolean = false,
    val at: Long = 0L
) {
    fun line(): String = "[${status.name}] $reason" +
        if (executed.isNotEmpty()) "｜执行 ${executed.size} 项" else "" +
        if (skipped.isNotEmpty()) "｜跳过 ${skipped.size} 项" else ""
}

/**
 * 受控长期自主循环引擎（纯逻辑、可单测）：
 *  - L3/L4 + 用户开启长期自主才运行；
 *  - 急停、低电量、高温、熔断优先短路；
 *  - 每个动作都必须经过 AutonomyGovernor；高风险仍不自动执行；
 *  - 连续失败达到阈值自动熔断，直到显式复位。
 */
class AutonomousLoopEngine(
    private val governor: AutonomyGovernor = AutonomyGovernor(AutonomyStateHolder.level),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val bodyProvider: () -> BodySnapshot? = { null },
    private val candidateProvider: () -> List<LoopCandidate> = { emptyList() },
    private val executor: suspend (LoopCandidate) -> String = { "✅ 本地低功耗巡检完成" },
    private val maxPerTick: Int = 3,
    private val failureThreshold: Int = 3
) {
    suspend fun tick(now: Long = clock()): LoopTickResult {
        AutonomyStateHolder.markTick(now)
        if (AutonomyStateHolder.killSwitch) {
            return LoopTickResult(
                LoopTickStatus.SKIPPED_KILL_SWITCH,
                "全局一键急停已开启，所有自主心跳立即暂停",
                circuitOpen = AutonomyStateHolder.circuitOpen,
                paused = true,
                at = now
            )
        }
        val level = AutonomyStateHolder.level
        if (governor.level != level) governor.setLevel(level)
        // 熔断优先于“长期自主未开启”，确保熔断后持续明确显示 FUSED，直到显式复位
        if (AutonomyStateHolder.circuitOpen || governor.isCircuitOpen(now)) {
            return LoopTickResult(
                LoopTickStatus.FUSED,
                "连续失败触发熔断，暂停自动执行；需显式复位",
                circuitOpen = true,
                paused = AutonomyStateHolder.killSwitch,
                at = now
            )
        }
        if ((level != com.shadow.allthings.digital.AutonomyLevel.L3 &&
                level != com.shadow.allthings.digital.AutonomyLevel.L4) ||
            !AutonomyStateHolder.longTermEnabled
        ) {
            return LoopTickResult(
                LoopTickStatus.SKIPPED_DISABLED,
                "长期自主循环未启用（当前 ${level.code}；仅 L3/L4 且显式开启后运行）",
                circuitOpen = AutonomyStateHolder.circuitOpen,
                at = now
            )
        }
        val body = bodyProvider()
        if (body != null) {
            val hot = body.thermalStatus >= 4
            val lowBattery = body.batteryPercent <= 15 && !body.charging
            if (hot || lowBattery) {
                return LoopTickResult(
                    LoopTickStatus.SKIPPED_BODY,
                    if (hot) "高温降载：跳过本轮长期自主心跳" else "低电量省电：跳过本轮长期自主心跳",
                    circuitOpen = AutonomyStateHolder.circuitOpen,
                    at = now
                )
            }
        }
        val candidates = candidateProvider().take(maxPerTick.coerceAtLeast(1))
        if (candidates.isEmpty()) {
            return LoopTickResult(LoopTickStatus.IDLE, "暂无未闭环承诺或外设变化需要巡检", at = now)
        }
        val executed = ArrayList<String>()
        val skipped = ArrayList<String>()
        for (candidate in candidates) {
            if (AutonomyStateHolder.killSwitch) {
                skipped.add("${candidate.action}：急停中断")
                break
            }
            val decision = governor.evaluate(
                AutonomyRequest(
                    action = candidate.action,
                    domain = candidate.domain,
                    risk = candidate.risk,
                    reversible = candidate.reversible,
                    whitelisted = candidate.whitelisted,
                    preApproved = false,
                    note = candidate.source
                ),
                now
            )
            if (!decision.allowed) {
                skipped.add("${candidate.action}：${if (decision.requiresConfirmation) "待人工确认" else decision.reason}")
                continue
            }
            val result = runCatching { executor(candidate) }.getOrElse { "❌ ${it.message ?: "执行异常"}" }
            val ok = result.startsWith("✅") || result.startsWith("已") || result.startsWith("完成")
            executed.add("${candidate.action} -> ${result.replace("\n", " ").take(80)}")
            val governorOpen = governor.recordOutcome(ok, now)
            val loopOpen = AutonomyStateHolder.recordLoopOutcome(ok, failureThreshold)
            if (governorOpen || loopOpen) {
                AutonomyStateHolder.openCircuit()
                AutonomyStateHolder.setLongTermEnabled(false)
                return LoopTickResult(
                    LoopTickStatus.FUSED,
                    "连续失败达到阈值，自动熔断并暂停长期自主；需人工复位",
                    executed = executed,
                    skipped = skipped,
                    circuitOpen = true,
                    at = now
                )
            }
        }
        return LoopTickResult(
            status = if (executed.isNotEmpty()) LoopTickStatus.EXECUTED else LoopTickStatus.IDLE,
            reason = if (executed.isNotEmpty()) "本轮受控巡检完成 ${executed.size} 项" else "候选动作均需人工确认，未自动执行",
            executed = executed,
            skipped = skipped,
            circuitOpen = AutonomyStateHolder.circuitOpen,
            at = now
        )
    }

    fun resetFuse() {
        governor.resetCircuit()
        AutonomyStateHolder.resetCircuit()
    }
}
