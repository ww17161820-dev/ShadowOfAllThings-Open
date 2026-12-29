package com.shadow.allthings.ui.controllers

import com.shadow.allthings.core.Onboarding

/**
 * 无障碍授权引导 + 首次启动 3 步新手指引控制器（纯状态转换逻辑，可单测）。
 */
object A11yOnboardingController {

    data class Transition(val becameReady: Boolean, val selfCheckLine: String?)

    /**
     * 从系统无障碍设置页返回时调用：由未授权→已授权时触发一次自检并返回写入【实时执行日志】的文案。
     */
    fun onResume(wasReady: Boolean, nowReady: Boolean, selfCheck: () -> String): Transition {
        if (!nowReady) return Transition(false, null)
        if (wasReady) return Transition(false, null)
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("A11yOnboarding") { selfCheck() }
            .getOrElse { "自检异常：${it.message ?: it.javaClass.simpleName}" }
        return Transition(true, "【无障碍自检】授权成功后自动体检：$result")
    }

    fun steps(): List<Onboarding.Step> = Onboarding.steps

    fun shouldShowGuide(a11yReady: Boolean): Boolean = !a11yReady

    fun onboardingVisible(done: Boolean): Boolean = !done
}
