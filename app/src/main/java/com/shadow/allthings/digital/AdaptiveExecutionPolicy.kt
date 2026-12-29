package com.shadow.allthings.digital

/** 自适应执行策略：遇到加载/弹窗/失败/缺参时，像真人一样判断下一步，而不是死板卡死或假成功。 */
enum class PolicyDirective {
    PROCEED, WAIT, DISMISS_SAFE_DIALOG, RETRY, FALLBACK, ASK_ONE_QUESTION, FAIL, DONE
}

data class PolicyContext(
    val observation: ScreenObservation? = null,
    val ok: Boolean = false,
    val verified: Boolean = false,
    val failureDetail: String = "",
    val attempt: Int = 1,
    val maxAttempts: Int = 2,
    val allowRetry: Boolean = true,
    val hasFallback: Boolean = false,
    val missingParam: String? = null,
    val waitedCount: Int = 0
)

data class PolicyDecision(
    val directive: PolicyDirective,
    val reason: String = "",
    val waitMs: Long = 0L,
    val dialogText: String = "",
    val clarification: String = ""
)

/**
 * 纯规则策略：
 * - 加载中有限等待，不无限卡死；
 * - 安全弹窗自动点安全按钮；涉及 3 类红线或清空数据的弹窗绝不自动点；
 * - 失败按可重试性决定重试/备选/诚实失败；
 * - 缺关键参数只问一句最短确认；
 * - 成功必须 verified，未验证不算完成。
 */
class AdaptiveExecutionPolicy(
    val maxWaits: Int = 3,
    val waitMs: Long = 350L
) {
    private val dangerousWords = listOf("转账", "付款", "支付", "清空数据库", "删库", "恢复出厂", "未签名")
    private val safeDismiss = listOf("稍后", "取消", "关闭", "知道了", "跳过", "不再提示", "以后再说")
    private val safeAllow = listOf("仅在使用中允许", "始终允许", "允许", "授予", "同意", "继续")

    fun decide(ctx: PolicyContext): PolicyDecision {
        if (!ctx.missingParam.isNullOrBlank()) {
            val p = ctx.missingParam.trim()
            val q = when {
                p.contains("时间") -> "什么时间？"
                p.contains("收件人") || p.contains("发给谁") -> "发给谁？"
                p.contains("应用") -> "打开什么？"
                p.contains("设备") -> "要遥控什么设备？"
                p.contains("内容") -> "要处理的内容是什么？"
                else -> "还差${p}，请补充"
            }
            return PolicyDecision(PolicyDirective.ASK_ONE_QUESTION, "信息不足，先问一句", clarification = q)
        }
        val obs = ctx.observation
        if (obs?.loading == true) {
            return if (ctx.waitedCount < maxWaits) {
                PolicyDecision(PolicyDirective.WAIT, "界面加载中，等待后重看", waitMs = waitMs)
            } else {
                PolicyDecision(PolicyDirective.FAIL, "界面持续加载超时（已等待 ${ctx.waitedCount} 次）")
            }
        }
        if (obs?.hasDialog == true) {
            val all = obs.texts.joinToString(" ")
            val risky = dangerousWords.any { all.contains(it) }
            if (!risky) {
                val dismiss = safeAllow.firstOrNull { btn -> obs.texts.any { it.trim() == btn } }
                    ?: safeDismiss.firstOrNull { btn -> obs.texts.any { it.trim() == btn } }
                if (dismiss != null) {
                    return PolicyDecision(PolicyDirective.DISMISS_SAFE_DIALOG, "检测到安全弹窗，自动处理「$dismiss」", dialogText = dismiss)
                }
            }
            // 危险弹窗不自动点击：能取消就取消，否则直接停下汇报
            if (!risky) {
                val cancel = safeDismiss.firstOrNull { btn -> all.contains(btn) }
                if (cancel != null) return PolicyDecision(PolicyDirective.DISMISS_SAFE_DIALOG, "自动关闭无关弹窗「$cancel」", dialogText = cancel)
            }
            return PolicyDecision(PolicyDirective.FAIL, "检测到涉及资金/清库/未签名的弹窗，禁止自动点击")
        }
        if (ctx.ok && ctx.verified) {
            return PolicyDecision(PolicyDirective.DONE, "已通过真实验证")
        }
        if (ctx.ok && !ctx.verified) {
            return PolicyDecision(PolicyDirective.FAIL, "执行器声称成功但无法验证，拒绝假成功")
        }
        // 失败分支：按可重试性判断
        val advice = ActionRecovery.classify(ctx.failureDetail, verified = ctx.verified, ok = ctx.ok)
        if (advice.kind == RecoveryKind.RISK || advice.kind == RecoveryKind.PERMISSION) {
            return PolicyDecision(PolicyDirective.FAIL, advice.advice)
        }
        if (ctx.allowRetry && advice.retryable && ctx.attempt < ctx.maxAttempts) {
            return PolicyDecision(PolicyDirective.RETRY, "失败可重试：${advice.label}")
        }
        if (ctx.hasFallback) {
            return PolicyDecision(PolicyDirective.FALLBACK, "主路径失败，切换备选路径")
        }
        return PolicyDecision(PolicyDirective.FAIL, "无法继续：${advice.advice}")
    }

    fun shouldAutoDismiss(text: String): Boolean = !dangerousWords.any { text.contains(it) } &&
        (safeAllow + safeDismiss).any { text.contains(it) }
}
