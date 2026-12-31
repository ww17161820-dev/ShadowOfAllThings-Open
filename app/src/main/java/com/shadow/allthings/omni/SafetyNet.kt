package com.shadow.allthings.omni

import com.shadow.allthings.runtime.UniversalExperienceLoop

/**
 * 动作前安全网：对标 ARTEMIS Pro 的 Checker / Safety Net（动作落地前独立复核）。
 *
 * Planner 与 Operator 可以是同一个 1B 模型，但 Checker 必须是确定性规则——
 * 不能让出动作的那一方自己判自己安全。只依据屏幕语义与动作签名裁决，
 * 不依赖包名白名单、固定坐标或云端模型。纯 Kotlin，可 JVM 单测。
 */
object SafetyNet {

    enum class Verdict(val label: String) {
        SAFE("直接执行"),
        CONFIRM("需本机确认"),
        BLOCK("阻断并交还用户")
    }

    data class Assessment(val verdict: Verdict, val reason: String, val hint: String = "")

    private val credentialWords = listOf("密码", "口令", "pin", "cvv", "验证码", "身份核验", "支付密码")
    private val destructiveWords = listOf("格式化", "恢复出厂", "清空全部", "删除全部", "注销账号", "永久删除")
    private val payWords = listOf("立即支付", "确认付款", "确认购买", "扣款", "转账")
    private val captchaWords = listOf("验证码", "captcha", "人机验证", "滑块验证", "刷脸", "人脸识别")

    /** 动作前独立复核；[u] 为当前屏幕理解，[action] 为待执行的语义动作描述。 */
    fun inspect(
        u: UniversalExperienceLoop.Understanding,
        action: String,
        goal: String = ""
    ): Assessment {
        val screen = (u.texts + u.iconLabels).joinToString(" ").lowercase()
        val act = action.lowercase()

        // 1) 敏感场景优先：交给用户，不尝试自动绕过
        val sensitive = UniversalExperienceLoop.shouldPause(u)
        if (sensitive != null) {
            return Assessment(Verdict.BLOCK, "屏幕命中敏感场景 ${sensitive.name}", "暂停自动化，提醒用户本人处理")
        }
        if (captchaWords.any { screen.contains(it) }) {
            return Assessment(Verdict.BLOCK, "屏幕存在人机验证", "禁止自动过验证")
        }

        // 2) 不可逆破坏：一律阻断，确认也不放行
        if (destructiveWords.any { act.contains(it) || screen.contains(it) }) {
            return Assessment(Verdict.BLOCK, "检测到不可逆破坏性动作", "需用户手动在设置中完成")
        }

        // 3) 凭据输入 / 资金动作：必须本机确认
        if (credentialWords.any { act.contains(it) }) {
            return Assessment(Verdict.CONFIRM, "动作涉及凭据输入", "交回本机由用户确认后录入")
        }
        if (payWords.any { act.contains(it) || screen.contains(it) }) {
            return Assessment(Verdict.CONFIRM, "动作涉及资金变动", "需本机指纹/密码确认")
        }

        // 4) 目标漂移：动作与目标完全无关时先回读屏幕，不盲动
        if (goal.isNotBlank() && act.length >= 4 && !act.contains(goal.take(6).lowercase()) &&
            u.anchors.none { act.contains(it.label.take(4).lowercase()) }
        ) {
            return Assessment(Verdict.SAFE, "动作与目标弱相关，先回读屏幕再决策", "本步只做观察或短等待")
        }
        return Assessment(Verdict.SAFE, "动作前复核通过")
    }

    /** 批量复核：任何一条 BLOCK 即整体阻断，任一 CONFIRM 即整体需确认。 */
    fun inspectAll(
        u: UniversalExperienceLoop.Understanding,
        actions: List<String>,
        goal: String = ""
    ): Assessment {
        var confirm: Assessment? = null
        actions.forEach {
            val a = inspect(u, it, goal)
            when (a.verdict) {
                Verdict.BLOCK -> return a
                Verdict.CONFIRM -> if (confirm == null) confirm = a
                Verdict.SAFE -> Unit
            }
        }
        return confirm ?: Assessment(Verdict.SAFE, "批量动作复核通过")
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (credentialWords.isEmpty() || destructiveWords.isEmpty() || payWords.isEmpty()) {
            issues += "安全网词表为空"
        }
        return issues
    }
}
