package com.shadow.allthings.automation

/**
 * 失败回读自评（对齐 Mobile-Agent-v3.5 的 Reflector）：
 * 不猜原因，只把「发生了什么 + 屏幕现在是什么样 + 下一步该换哪条路」写成结构化诊断，
 * 交给错题本沉淀，夜间蒸馏时再聚合成新技能卡。
 *
 * 纯 Kotlin，可在 JVM 单测直接验证。
 */
object Reflector {

    /**
     * 标准化失败枚举（驱动精确重试与重规划，而不是靠自然语言猜）。
     * 顺序即严重度：越靠后越接近「人工接手」。
     */
    enum class FailureCause(val label: String) {
        ELEMENT_NOT_FOUND("目标控件不存在"),
        NO_EFFECT("动作生效但界面无变化"),
        TIMEOUT("等待超时"),
        BLOCKED_BY_POPUP("被弹窗/广告遮挡"),
        PERMISSION_DENIED("权限不足或被系统拦截"),
        UNKNOWN("未知失败")
    }

    /** 从执行器返回的原始描述里归因；无法归因时诚实返回 UNKNOWN。 */
    fun causeOf(detail: String): FailureCause = when {
        detail.contains("无障碍服务未开启") || detail.contains("权限") || detail.contains("被网关拦截") ||
            detail.contains("安全窗口") || detail.contains("Shizuku") -> FailureCause.PERMISSION_DENIED
        detail.contains("弹窗") || detail.contains("广告") || detail.contains("遮挡") -> FailureCause.BLOCKED_BY_POPUP
        detail.contains("超时") || detail.contains("timeout", true) -> FailureCause.TIMEOUT
        detail.contains("假成功") || detail.contains("没有任何变化") -> FailureCause.NO_EFFECT
        detail.contains("找不到") || detail.contains("未找到") || detail.contains("不存在") ||
            detail.contains("目标控件不存在") -> FailureCause.ELEMENT_NOT_FOUND
        else -> FailureCause.UNKNOWN
    }

    enum class Verdict(val label: String) {
        NO_ACCESSIBILITY("无障碍未就绪"),
        STILL_ON_SAME_PAGE("界面没变（疑似假成功）"),
        TARGET_MISSING("目标控件不存在"),
        UNKNOWN("未知失败")
    }

    /**
     * 生成失败诊断。
     * @param detail 执行器返回的原始失败描述
     * @param outline 当前屏幕的语义编号清单（可为空）
     */
    fun diagnose(
        goal: String,
        stepLabel: String,
        detail: String,
        outline: String
    ): String {
        val verdict = verdictOf(detail)
        val screen = outline.trim().replace("\n", "；").take(120)
        val advice = when (verdict) {
            Verdict.NO_ACCESSIBILITY -> "先引导用户开启无障碍，再重跑本步"
            Verdict.STILL_ON_SAME_PAGE -> "改用视觉 OCR 定位或滚动翻页后重试"
            Verdict.TARGET_MISSING -> "换同义文案（近义词/图标）或退回上一页重进"
            Verdict.UNKNOWN -> "降低步长：先回读屏幕，再决定下一步"
        }
        return buildString {
            append("【自评】").append(verdict.label)
            append("｜目标：").append(goal.take(30))
            append("｜卡在：").append(stepLabel.take(30))
            append("｜原始：").append(detail.ifBlank { "执行器未返回原因（需查 logcat/诊断页）" }.take(60))
            if (screen.isNotEmpty()) append("｜屏幕：").append(screen)
            append("｜建议：").append(advice)
        }
    }

    fun verdictOf(detail: String): Verdict = when {
        detail.contains("无障碍") -> Verdict.NO_ACCESSIBILITY
        detail.contains("假成功") || detail.contains("没有任何变化") || detail.contains("未变化") ->
            Verdict.STILL_ON_SAME_PAGE
        detail.contains("找不到") || detail.contains("未找到") || detail.contains("不存在") ||
            detail.contains("NO_TARGET") -> Verdict.TARGET_MISSING
        else -> Verdict.UNKNOWN
    }

    /** 诊断是否值得沉淀进错题本：无障碍没开属于环境问题，不算技能缺陷。 */
    fun worthRecording(verdict: Verdict): Boolean = verdict != Verdict.NO_ACCESSIBILITY
}
