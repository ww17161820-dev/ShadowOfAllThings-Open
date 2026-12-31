package com.shadow.allthings.runtime

/**
 * 智能体执行哨兵：把 ApkClaw `DefaultAgentService` 的「4 轮 (screenHash, toolCall) 指纹检测」
 * 与 Mika `RunAgentStage.stepGate` 的「每步统一门禁（锁屏 / 接管 / 作废）」合成一个动作前门禁。
 *
 * 铁律：只认屏幕语义指纹与动作签名，不认包名 / 坐标 / App 白名单。
 * 纯 Kotlin 状态机，无 Android 依赖，可 JVM 单测；真机动作由无障碍执行器完成。
 */
enum class GateReason(val label: String) {
    OK("放行"),
    SCREEN_LOCKED("锁屏，禁止动作"),
    USER_TAKEOVER("用户接管中，禁止动作"),
    INVALIDATED("会话已作废"),
    MAX_STEPS("达到最大步数"),
    LOOP_STUCK("重复动作死循环，强制换路")
}

data class StepGate(
    val allowed: Boolean,
    val reason: GateReason,
    val hint: String = ""
)

class AgentLoopSentinel(
    private val window: Int = 4,
    private val maxSteps: Int = 25
) {
    private val recent = ArrayDeque<String>()
    private var executed = 0
    private var locked = false
    private var takeover = false
    private var invalidated = false
    private var routeChanges = 0

    fun onScreenLocked(value: Boolean) { locked = value }
    fun onUserTakeover() { takeover = true }
    fun onUserRelease() { takeover = false; recent.clear() }
    fun invalidate() { invalidated = true }

    fun executedSteps(): Int = executed
    fun routeChanges(): Int = routeChanges
    fun recentFingerprints(): List<String> = recent.toList()

    /** 动作前统一门禁：环境状态优先，其次循环指纹。 */
    fun gate(screenFingerprint: String, toolCall: String): StepGate {
        if (invalidated) return StepGate(false, GateReason.INVALIDATED, "会话已作废，需重新发起任务")
        if (locked) return StepGate(false, GateReason.SCREEN_LOCKED, "等待解锁后再继续")
        if (takeover) return StepGate(false, GateReason.USER_TAKEOVER, "检测到用户接管，暂停自动化")
        if (executed >= maxSteps) return StepGate(false, GateReason.MAX_STEPS, "已达最大步数，安全终止")
        val fp = signature(screenFingerprint, toolCall)
        if (window > 1 && recent.size >= window - 1 && recent.all { it == fp }) {
            routeChanges++
            return StepGate(false, GateReason.LOOP_STUCK, forceRouteChange())
        }
        return StepGate(true, GateReason.OK)
    }

    /** 动作真实执行后登记指纹。 */
    fun commit(screenFingerprint: String, toolCall: String) {
        executed++
        recent.addLast(signature(screenFingerprint, toolCall))
        while (recent.size > window) recent.removeFirst()
    }

    /** 强制换路提示：拼进下一轮端侧提示，逼本地模型不再重复同一动作。 */
    fun forceRouteChange(): String =
        "连续 ${window} 轮「同一界面 + 同一动作」无进展，禁止重复该动作；" +
            "改走：返回上一页 / 换同义锚点 / 滚动翻页 / 视觉 OCR 重新定位 / 交还用户。"

    fun reset() {
        recent.clear()
        executed = 0
        locked = false
        takeover = false
        invalidated = false
        routeChanges = 0
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (window < 2) issues += "循环检测窗口过小"
        if (maxSteps <= 0) issues += "最大步数异常"
        if (forceRouteChange().isBlank()) issues += "缺少强制换路提示"
        return issues
    }

    private fun signature(screen: String, call: String): String =
        "${screen.take(400)}→${call.take(160)}"
}
