package com.shadow.allthings.autonomy

import com.shadow.allthings.digital.AutonomyLevel

/**
 * 4.5.0 全局自治状态与安全闸门：
 *  - 默认 L2，不自动升级；
 *  - 只有用户显式开启 longTermEnabled 且等级为 L3/L4 时才允许后台心跳；
 *  - killSwitch 为全局一键急停，优先级高于一切循环与执行。
 */
object AutonomyStateHolder {
    @Volatile var level: AutonomyLevel = AutonomyLevel.L2
        private set
    @Volatile var longTermEnabled: Boolean = false
        private set
    @Volatile var killSwitch: Boolean = false
        private set
    @Volatile var circuitOpen: Boolean = false
        private set
    @Volatile var consecutiveFailures: Int = 0
        private set
    @Volatile var lastTickAt: Long = 0L
        private set

    fun setLevel(next: AutonomyLevel) {
        level = next
        if (next != AutonomyLevel.L3 && next != AutonomyLevel.L4) {
            longTermEnabled = false
            resetCircuit()
        }
    }

    fun setLongTermEnabled(enabled: Boolean): Boolean {
        if (enabled && level != AutonomyLevel.L3 && level != AutonomyLevel.L4) return false
        longTermEnabled = enabled
        if (!enabled) {
            // 关闭长期自主不自动清零急停，但允许下次显式恢复
        }
        return longTermEnabled
    }

    fun setKillSwitch(paused: Boolean) {
        killSwitch = paused
    }

    fun toggleKillSwitch(): Boolean {
        killSwitch = !killSwitch
        return killSwitch
    }

    /** 记录一次循环动作结果；连续失败达到阈值触发熔断。 */
    fun recordLoopOutcome(ok: Boolean, threshold: Int = 3): Boolean {
        if (ok) {
            consecutiveFailures = 0
            return false
        }
        consecutiveFailures++
        if (consecutiveFailures >= threshold) circuitOpen = true
        return circuitOpen
    }

    fun markTick(now: Long) {
        lastTickAt = now
    }

    fun openCircuit() {
        circuitOpen = true
    }

    fun resetCircuit() {
        circuitOpen = false
        consecutiveFailures = 0
    }

    /** 仅供单测与显式重置使用。 */
    fun resetForTest() {
        level = AutonomyLevel.L2
        longTermEnabled = false
        killSwitch = false
        circuitOpen = false
        consecutiveFailures = 0
        lastTickAt = 0L
    }
}
