package com.shadow.allthings.omni

/**
 * v5.1 阶段 6：本地能耗治理器。
 *
 * 只看本机事实（电量、充电状态、温度档位、内存压力），决定当前允许的自动化强度：
 * 并发上限、是否允许重型任务、推荐视觉帧率、是否允许后台循环。
 * 不读取云端画像，不调用外部模型，所有判定纯确定性可单测。
 */
enum class EnergyMode(val label: String) {
    NORMAL("正常"),
    SAVER("节能"),
    CRITICAL("危急"),
    SUSPENDED("暂停重负载")
}

data class EnergyState(
    val batteryPercent: Int = 100,
    val charging: Boolean = true,
    /** 0 正常，1 轻微，2 中等，3 严重，4 危急。 */
    val thermalStatus: Int = 0,
    /** 0 正常，1 内存紧张，2 内存濒危。 */
    val memoryPressure: Int = 0,
    val activeAutomation: Int = 0,
    val updatedAt: Long = 0L
) {
    fun normalized(): EnergyState = copy(
        batteryPercent = batteryPercent.coerceIn(0, 100),
        thermalStatus = thermalStatus.coerceIn(0, 4),
        memoryPressure = memoryPressure.coerceIn(0, 2),
        activeAutomation = activeAutomation.coerceAtLeast(0)
    )
}

data class EnergyDecision(
    val mode: EnergyMode,
    val allowHeavyWork: Boolean,
    val allowAutomation: Boolean,
    val allowBackgroundLoop: Boolean,
    val maxConcurrency: Int,
    val recommendedVisionFps: Int,
    val reason: String
) {
    fun summary(): String = buildString {
        append("能耗治理：模式=").append(mode.label)
        append("｜重型任务=").append(if (allowHeavyWork) "允许" else "禁止")
        append("｜自动化=").append(if (allowAutomation) "允许" else "禁止")
        append("｜并发上限=").append(maxConcurrency)
        append("｜建议视觉帧率=").append(recommendedVisionFps).append("fps")
        append("｜").append(reason)
    }
}

data class EnergyStats(
    val mode: EnergyMode,
    val batteryPercent: Int,
    val charging: Boolean,
    val thermalStatus: Int,
    val memoryPressure: Int,
    val samples: Int,
    val changes: Int,
    val lastReason: String
) {
    fun summary(): String = buildString {
        append("能耗治理：模式=").append(mode.label)
        append("｜电量 ").append(batteryPercent).append("%")
        append(if (charging) "（充电中）" else "")
        append("｜温度档 ").append(thermalStatus)
        append("｜内存压力 ").append(memoryPressure)
        append("｜采样 ").append(samples).append(" 次")
        append("｜切换 ").append(changes).append(" 次")
    }
}

object EnergyGovernor {

    private val lock = Any()
    private var state: EnergyState = EnergyState()
    private var samples = 0
    private var changes = 0
    private var lastMode: EnergyMode = EnergyMode.NORMAL
    private var lastReason: String = "能耗正常，允许自动化与重负载"

    fun current(): EnergyState = synchronized(lock) { state }

    fun evaluate(input: EnergyState = current()): EnergyDecision {
        val s = input.normalized()
        val mode: EnergyMode
        val allowHeavy: Boolean
        val allowAutomation: Boolean
        val allowLoop: Boolean
        val maxConcurrency: Int
        val fps: Int
        val reason: String
        when {
            s.thermalStatus >= 4 || (s.batteryPercent <= 5 && !s.charging) || s.memoryPressure >= 2 -> {
                mode = EnergyMode.SUSPENDED
                allowHeavy = false
                allowAutomation = false
                allowLoop = false
                maxConcurrency = 0
                fps = 1
                reason = "温度危急/内存濒危/电量濒竭，暂停自动化与重负载"
            }
            s.thermalStatus >= 3 || (s.batteryPercent <= 10 && !s.charging) -> {
                mode = EnergyMode.CRITICAL
                allowHeavy = false
                allowAutomation = false
                allowLoop = false
                maxConcurrency = 0
                fps = 1
                reason = "温度过高或电量极低，停止自动化与重型任务"
            }
            s.thermalStatus >= 2 || s.memoryPressure >= 1 ||
                (s.batteryPercent <= 20 && !s.charging) || s.batteryPercent <= 15 -> {
                mode = EnergyMode.SAVER
                allowHeavy = false
                allowAutomation = true
                allowLoop = false
                maxConcurrency = 1
                fps = 2
                reason = "节能模式：仅允许单路轻量自动化"
            }
            else -> {
                mode = EnergyMode.NORMAL
                allowHeavy = true
                allowAutomation = true
                allowLoop = true
                maxConcurrency = 3
                fps = 5
                reason = "能耗正常，允许自动化与重负载"
            }
        }
        return EnergyDecision(
            mode = mode,
            allowHeavyWork = allowHeavy,
            allowAutomation = allowAutomation,
            allowBackgroundLoop = allowLoop,
            maxConcurrency = maxConcurrency,
            recommendedVisionFps = fps,
            reason = reason
        )
    }

    fun setState(next: EnergyState, now: Long = System.currentTimeMillis()): EnergyDecision {
        val normalized = next.copy(updatedAt = if (next.updatedAt > 0L) next.updatedAt else now).normalized()
        val decision = evaluate(normalized)
        synchronized(lock) {
            state = normalized
            samples++
            lastReason = decision.reason
            if (decision.mode != lastMode) {
                changes++
                lastMode = decision.mode
            }
        }
        com.shadow.allthings.diagnostics.TraceLog.add(
            "energy",
            "模式=${decision.mode.name} 电量=${normalized.batteryPercent}% 充电=${normalized.charging} " +
                "温度=${normalized.thermalStatus} 内存=${normalized.memoryPressure}"
        )
        return decision
    }

    fun update(now: Long = System.currentTimeMillis(), transform: (EnergyState) -> EnergyState): EnergyDecision =
        setState(transform(current()), now)

    fun observeBattery(percent: Int, charging: Boolean, now: Long = System.currentTimeMillis()): EnergyDecision =
        update(now) { it.copy(batteryPercent = percent, charging = charging) }

    fun observeMemoryPressure(level: Int, now: Long = System.currentTimeMillis()): EnergyDecision =
        update(now) { it.copy(memoryPressure = level) }

    fun observeThermal(status: Int, now: Long = System.currentTimeMillis()): EnergyDecision =
        update(now) { it.copy(thermalStatus = status) }

    fun stats(): EnergyStats = synchronized(lock) {
        EnergyStats(
            mode = evaluate(state).mode,
            batteryPercent = state.batteryPercent,
            charging = state.charging,
            thermalStatus = state.thermalStatus,
            memoryPressure = state.memoryPressure,
            samples = samples,
            changes = changes,
            lastReason = lastReason
        )
    }

    fun summary(): String = synchronized(lock) {
        val decision = evaluate(state)
        "能耗治理：模式=${decision.mode.label}｜电量 ${state.batteryPercent}%" +
            (if (state.charging) "充电中" else "电池供电") +
            "｜温度档 ${state.thermalStatus}｜内存压力 ${state.memoryPressure}" +
            "｜并发上限 ${decision.maxConcurrency}｜${decision.reason}"
    }

    fun resetForTest() {
        synchronized(lock) {
            state = EnergyState()
            samples = 0
            changes = 0
            lastMode = EnergyMode.NORMAL
            lastReason = "能耗正常，允许自动化与重负载"
        }
    }
}
