package com.shadow.allthings.digital

import kotlinx.coroutines.delay

/** 单次动作尝试的真实执行结果（由 Android 层适配传入）。 */
data class ActionAttemptOutcome(
    val ok: Boolean,
    val detail: String,
    val verified: Boolean = false
)

/** 一整轮「先观察 → 执行 → 再观察校验 → 必要时有限重试」的结论。 */
data class ActionLoopOutcome(
    val ok: Boolean,
    val verified: Boolean,
    val detail: String,
    val attempts: Int,
    val advice: RecoveryAdvice,
    val report: String
)

/**
 * 数字生命手脚的真实闭环（纯规则、无 Android 依赖）：
 * 1) 执行前后都通过 [observe] 抓当前屏幕；动作声明了 expect 时，界面必须真的出现该文字；
 * 2) 执行器自称成功但既无界面验证、界面指纹又完全没变时，判为「假成功」；
 * 3) 失败按 [ActionRecovery] 分类；仅对可安全重试的导航/点击类动作自动重试一次；
 * 4) 最终返回博士口吻的可读报告。
 */
class VerifiedActionLoop(
    private val maxAttempts: Int = 2,
    private val retryDelayMs: Long = 350L,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val policy: AdaptiveExecutionPolicy = AdaptiveExecutionPolicy()
) {

    suspend fun run(
        title: String,
        actions: List<ActionSpec>,
        observe: suspend () -> ScreenObservation?,
        execute: suspend (Int) -> ActionAttemptOutcome,
        allowRetry: Boolean = true,
        onRetry: (Int) -> Unit = {},
        fallback: (suspend (Int) -> ActionAttemptOutcome)? = null
    ): ActionLoopOutcome {
        // expect 是每一步的期望；最终屏幕只需满足最后一条非空 expect，避免前面页面的文字已经消失造成误判
        val finalExpect = actions.asReversed().firstOrNull { it.expect.isNotBlank() }?.expect?.trim().orEmpty()
        val expected = if (finalExpect.isBlank()) emptyList() else listOf(finalExpect)
        val criterion = ScreenCriterion(mustContain = expected)
        val visual = actions.any { it.type.uppercase() in VISUAL_EFFECT_TYPES }
        val retryAllowed = actions.all { it.type.uppercase() !in NON_IDEMPOTENT_TYPES }

        var before = observe()
        // 纯加载中：像真人一样有限等待后重看屏幕，超时则诚实失败（带弹窗按钮的页面不是纯加载，交给策略处理）
        var waited = 0
        while (before != null && before.loading && !before.hasDialog && waited < policy.maxWaits) {
            val decision = policy.decide(PolicyContext(observation = before, waitedCount = waited))
            if (decision.directive != PolicyDirective.WAIT) break
            pause(decision.waitMs)
            waited++
            before = observe()
        }
        if (before != null && before.loading && !before.hasDialog) {
            val detail = "界面仍在加载中，已等待 ${waited} 次后超时"
            val advice = ActionRecovery.classify(detail, verified = false, ok = false)
            return ActionLoopOutcome(false, false, detail, 0, advice, ActionRecovery.report(title, detail, false, false))
        }
        var attempt = 0
        var useFallback = false
        var lastOk = false
        var lastVerified = false
        var lastDetail = "动作未执行"
        var lastAdvice = ActionRecovery.classify("动作未执行", verified = false, ok = false)
        val history = ArrayList<String>()

        while (true) {
            attempt++
            if (attempt > 1) onRetry(attempt)
            val raw = if (useFallback && fallback != null) fallback(attempt) else execute(attempt)
            val after = observe()
            val evaluated = evaluate(raw, expected, criterion, visual, before, after)
            lastOk = evaluated.first
            lastVerified = evaluated.second
            lastDetail = evaluated.third
            lastAdvice = ActionRecovery.classify(lastDetail, lastVerified, lastOk)
            if (lastOk) break
            history.add("第${attempt}次：${lastDetail.take(80)}")
            val decision = policy.decide(
                PolicyContext(
                    observation = after,
                    ok = false,
                    verified = false,
                    failureDetail = lastDetail,
                    attempt = attempt,
                    maxAttempts = maxAttempts,
                    allowRetry = allowRetry && retryAllowed,
                    hasFallback = fallback != null && !useFallback
                )
            )
            if (decision.directive == PolicyDirective.RETRY) {
                pause(retryDelayMs)
                before = after ?: observe()
                continue
            }
            if (decision.directive == PolicyDirective.FALLBACK && fallback != null && !useFallback) {
                useFallback = true
                pause(retryDelayMs)
                before = after ?: observe()
                continue
            }
            break
        }

        val detail = when {
            lastOk && attempt > 1 -> "${lastDetail}（第 $attempt 次尝试通过界面验证）"
            !lastOk && attempt > 1 ->
                "${lastDetail}（已自动重试 ${attempt - 1} 次仍未通过；首次：${history.firstOrNull()?.take(60).orEmpty()}）"
            else -> lastDetail
        }
        val report = ActionRecovery.report(title, detail, lastVerified, lastOk)
        return ActionLoopOutcome(lastOk, lastVerified, detail, attempt, lastAdvice, report)
    }

    private fun evaluate(
        raw: ActionAttemptOutcome,
        expected: List<String>,
        criterion: ScreenCriterion,
        visual: Boolean,
        before: ScreenObservation?,
        after: ScreenObservation?
    ): Triple<Boolean, Boolean, String> {
        if (!raw.ok) return Triple(false, false, raw.detail.ifBlank { "动作执行失败" })
        if (expected.isNotEmpty() && after == null && !raw.verified) {
            return Triple(false, false, "未找到可验证界面，无法确认「${expected.joinToString("、")}」")
        }
        if (expected.isNotEmpty() && after != null && !criterion.verify(after)) {
            val missing = expected.filter { !after.contains(it) }
            return Triple(false, false, "假成功：动作执行后界面没有出现「${missing.joinToString("、")}」")
        }
        val expectedVerified = expected.isNotEmpty() && after != null && criterion.verify(after)
        val fingerprintsUnchanged = before != null && after != null &&
            before.fingerprint.isNotBlank() && before.fingerprint == after.fingerprint
        if (!raw.verified && !expectedVerified && visual && fingerprintsUnchanged) {
            return Triple(false, false, "假成功：动作执行了但界面没有任何变化")
        }
        val verified = raw.verified || expectedVerified
        val detail = if (expectedVerified && !raw.verified) {
            "${raw.detail}（界面出现「${expected.joinToString("、")}」）"
        } else {
            raw.detail
        }
        return Triple(true, verified, detail)
    }

    companion object {
        private val VISUAL_EFFECT_TYPES = setOf(
            "TAP_TEXT", "TAP_ID", "TAP_DESC", "TAP_POINT", "SWIPE", "SCROLL_FORWARD", "BACK", "HOME",
            "OPEN_APP", "OPEN_URL", "INPUT_TEXT", "TAP_VISION_TEXT", "TAP_TEMPLATE", "SCREENSHOT_CHECK"
        )

        /** 会对外产生副作用或不可逆的动作：失败后不自动整链重跑，避免重复发消息/下单/脚本。 */
        private val NON_IDEMPOTENT_TYPES = setOf(
            "CHAT", "NOTIFY", "HTTP", "SCRIPT", "INPUT_TEXT"
        )
    }
}
