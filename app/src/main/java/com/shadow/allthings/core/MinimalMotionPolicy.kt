package com.shadow.allthings.core

/**
 * 呈现策略下沉到 core 层：可单测、与渲染无关，符合"能力与策略在注册表/网域层，UI 只消费状态"。
 * 息屏、后台、低电、高温逐级降级，保证极简界面在任何设备上都丝滑省电。
 *
 * 字段名沿用历史契约，保证既有能力卡与探针无需改写。
 */
data class MinimalMotionPolicy(
    val animate: Boolean,
    val particleCount: Int,
    val flowAlpha: Float,
    val pulse: Boolean,
    val reason: String
)

object MinimalMotionPolicyResolver {
    fun resolve(
        appVisible: Boolean,
        screenOn: Boolean,
        batteryPercent: Int,
        charging: Boolean,
        thermalStatus: Int
    ): MinimalMotionPolicy {
        if (!screenOn) return MinimalMotionPolicy(false, 0, 0f, false, "息屏/锁屏：暂停纯视觉动画")
        if (!appVisible) return MinimalMotionPolicy(false, 0, 0f, false, "应用后台：暂停纯视觉动画")
        if (thermalStatus >= 4) return MinimalMotionPolicy(false, 4, 0.25f, false, "高温降载：冻结动画")
        if (!charging && batteryPercent <= 15) return MinimalMotionPolicy(false, 6, 0.3f, false, "低电量省电：冻结动画")
        if (!charging && batteryPercent <= 35) return MinimalMotionPolicy(true, 12, 0.55f, false, "省电模式：降低刷新频率")
        return MinimalMotionPolicy(true, 36, 1f, true, "正常状态")
    }
}
