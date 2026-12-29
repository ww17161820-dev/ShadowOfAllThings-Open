package com.shadow.allthings.digital

/**
 * 数字生命总控的纯状态内核：管理当前任务、生命阶段、身体状态与屏幕观察。
 * Android 侧只负责把真实事件喂进来，所有判断都可在 JVM 单测中复现。
 */
class DigitalLifeController {

    var task: DigitalTask? = null
        private set

    var screenNote: String = "尚未观察屏幕"
        private set

    /** 是否真正读到过一次屏幕；失败观察（null）会重置为 false。 */
    var hasObservation: Boolean = false
        private set

    var lastAdvice: String = ""
        private set
    var lastPolicyDirective: PolicyDirective? = null
        private set

    /** 自适应策略决策落盘到任务卡，保证博士的每一步判断可解释。 */
    fun notePolicyDecision(decision: PolicyDecision): PolicyDecision {
        lastPolicyDirective = decision.directive
        lastAdvice = when (decision.directive) {
            PolicyDirective.ASK_ONE_QUESTION -> decision.clarification.ifBlank { decision.reason }
            PolicyDirective.DISMISS_SAFE_DIALOG -> "自动处理安全弹窗：${decision.dialogText}"
            else -> decision.reason
        }
        return decision
    }

    fun begin(plan: DigitalTask): DigitalTask {
        val started = plan.markActive(0)
        task = started
        lastAdvice = ""
        return started
    }

    fun clear() {
        task = null
        lastAdvice = ""
    }

    fun markAllDone(note: String = "任务完成") {
        task = task?.finish(ok = true, resultNote = note)
    }

    /** 仅在当前任务仍处于 RUNNING 时落结果，供脚本/Swarm/扫描等异步分支复用。 */
    fun finishIfActive(ok: Boolean, detail: String, verified: Boolean = false): RecoveryAdvice? {
        if (task?.status != TaskStatus.RUNNING) return null
        return applyActionResult(ok, detail, verified)
    }

    fun applyActionResult(ok: Boolean, detail: String, verified: Boolean = false): RecoveryAdvice {
        val advice = ActionRecovery.classify(detail, verified, ok)
        lastAdvice = advice.advice
        val current = task
        task = if (current == null) {
            DigitalTask("当前任务", emptyList(), status = if (ok) TaskStatus.DONE else TaskStatus.FAILED, note = detail)
        } else if (ok) {
            current.finish(ok = true, resultNote = detail)
        } else {
            // 动作链内部可能已自行重试过：失败停在第一个未完成步骤
            current.finish(ok = false, resultNote = "${advice.label}：$detail")
        }
        return advice
    }

    fun observeScreen(obs: ScreenObservation?) {
        hasObservation = obs != null
        screenNote = obs?.summary ?: "未读取到屏幕状态"
    }

    fun phase(
        thinking: Boolean,
        busy: Boolean,
        listening: Boolean,
        speaking: Boolean,
        body: BodySnapshot
    ): LifePhase = DigitalLifeState.derivePhase(
        thinking = thinking,
        busy = busy,
        listening = listening,
        speaking = speaking,
        task = task,
        body = body
    )

    fun body(
        batteryPercent: Int,
        charging: Boolean,
        thermalStatus: Int,
        availableMemMb: Long,
        online: Boolean,
        accessibilityReady: Boolean,
        screenReaderReady: Boolean,
        voiceReady: Boolean
    ): BodySnapshot = BodySnapshot(
        batteryPercent = batteryPercent,
        charging = charging,
        thermalStatus = thermalStatus,
        availableMemMb = availableMemMb,
        online = online,
        accessibilityReady = accessibilityReady,
        screenReaderReady = screenReaderReady,
        voiceReady = voiceReady
    )
}
