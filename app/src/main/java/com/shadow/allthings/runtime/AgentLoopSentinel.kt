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
    WAITING_USER("等待用户处理后继续"),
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
    private val maxSteps: Int = 256
) {
    private val recent = ArrayDeque<String>()
    private var executed = 0
    private var locked = false
    private var takeover = false
    private var invalidated = false
    private var routeChanges = 0

    /** 对标 Mika `TaskGate`：用户在场需要亲手处理时暂停，记暂停原因与「继续」次数，不靠猜。 */
    private var pausedForUser: String? = null
    private var waitingSinceMs = -1L
    private var resumes = 0
    /** 运行中途才发生锁屏（已执行过至少一步）：调用方应作废按旧屏准备好的动作并重读屏幕。 */
    private var recoveredMidRun = false

    fun onScreenLocked(value: Boolean) {
        if (value && executed > 0) recoveredMidRun = true
        locked = value
    }
    fun onUserTakeover() { takeover = true }
    fun onUserRelease() { takeover = false; recent.clear() }
    fun invalidate() { invalidated = true }

    /** 暂停并等用户亲手处理（如系统选择框/授权弹窗）；[atMs] 用于无人值守超时判定。 */
    fun pauseForUser(why: String, atMs: Long = System.currentTimeMillis()) {
        pausedForUser = why
        waitingSinceMs = atMs
    }

    /** 用户点了「继续」：只对点击之后开始的等待有效，同时清除接管与暂停。 */
    fun resume() {
        resumes++
        takeover = false
        pausedForUser = null
        waitingSinceMs = -1L
        recent.clear()
    }

    fun resumeCount(): Int = resumes
    fun isWaitingForUser(): Boolean = pausedForUser != null
    fun waitingReason(): String? = pausedForUser
    fun recoveredMidRun(): Boolean = recoveredMidRun
    fun consumeRecoveredMidRun(): Boolean {
        val v = recoveredMidRun
        recoveredMidRun = false
        return v
    }

    /** 无人值守任务等「继续」有上限，避免没人在场时无限挂起（与 Mika UNATTENDED_RESUME_TIMEOUT_MS 一致）。 */
    fun unattendedTimedOut(nowMs: Long, timeoutMs: Long = UNATTENDED_RESUME_TIMEOUT_MS): Boolean =
        pausedForUser != null && waitingSinceMs > 0 && nowMs - waitingSinceMs >= timeoutMs

    fun executedSteps(): Int = executed
    fun routeChanges(): Int = routeChanges
    fun recentFingerprints(): List<String> = recent.toList()

    /** 动作前统一门禁：环境状态优先，其次循环指纹。 */
    fun gate(screenFingerprint: String, toolCall: String): StepGate {
        if (invalidated) return StepGate(false, GateReason.INVALIDATED, "会话已作废，需重新发起任务")
        if (locked) {
            if (executed > 0) recoveredMidRun = true
            return StepGate(false, GateReason.SCREEN_LOCKED, "等待解锁后再继续")
        }
        val waiting = pausedForUser
        if (waiting != null) return StepGate(false, GateReason.WAITING_USER, "等待用户处理：$waiting，处理完点继续")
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
        pausedForUser = null
        waitingSinceMs = -1L
        resumes = 0
        recoveredMidRun = false
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (window < 2) issues += "循环检测窗口过小"
        if (maxSteps <= 0) issues += "最大步数异常"
        if (forceRouteChange().isBlank()) issues += "缺少强制换路提示"
        if (UNATTENDED_RESUME_TIMEOUT_MS <= 0) issues += "无人值守暂停超时异常"
        return issues
    }

    private fun signature(screen: String, call: String): String =
        "${screen.take(400)}→${call.take(160)}"

    companion object {
        /** 与 Mika `TaskGate.UNATTENDED_RESUME_TIMEOUT_MS` 一致：无人在场最多等 10 分钟「继续」。 */
        const val UNATTENDED_RESUME_TIMEOUT_MS = 10 * 60_000L
    }
}
