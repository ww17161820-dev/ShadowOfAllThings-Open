package com.shadow.allthings.digital

/** 从既有动作步骤抽取出的纯数据，避免规划器依赖 Android 类型。 */
data class ActionSpec(
    val type: String,
    val target: String = "",
    val value: String = "",
    val expect: String = ""
)

/**
 * 纯规则规划器：把用户目标/已有动作拆成可展示、可验证的步骤。
 * 复杂任务走 SwarmDag/LocalBrain；这里负责数字生命的任务卡与成功条件。
 */
object DigitalPlanner {

    private val VISUAL_EFFECT_TYPES = setOf(
        "TAP_TEXT", "TAP_ID", "TAP_DESC", "TAP_POINT", "SWIPE", "SCROLL_FORWARD", "BACK", "HOME",
        "OPEN_APP", "OPEN_URL", "INPUT_TEXT", "TAP_VISION_TEXT", "TAP_TEMPLATE",
        "SCREENSHOT_CHECK"
    )

    private val PASSIVE_INTENTS = setOf(
        "GREETING", "CHITCHAT", "TIME_DATE", "STATUS", "SELF_INTRO", "HELP", "UNKNOWN"
    )

    fun plan(
        input: String,
        actions: List<ActionSpec> = emptyList(),
        skillTitle: String? = null,
        hasScript: Boolean = false,
        scriptRuntime: String? = null,
        hasSchedule: Boolean = false,
        scheduleDaily: Boolean = false,
        intent: String = ""
    ): DigitalTask? {
        val goal = input.trim().replace(Regex("\\s+"), " ")
        val title = if (goal.length > 28) goal.take(28) + "…" else goal.ifBlank { "当前任务" }

        if (actions.isNotEmpty()) {
            val steps = actions.take(6).mapIndexed { index, action ->
                val effect = action.expect.isNotBlank() ||
                    action.type in VISUAL_EFFECT_TYPES || action.type == "SCRIPT" || action.type == "HTTP"
                TaskStep(
                    title = describeAction(action, index),
                    criterion = when {
                        action.expect.isNotBlank() -> "界面出现「${action.expect.take(20)}」"
                        effect -> "动作后界面状态发生变化"
                        else -> "命令执行返回成功"
                    }
                )
            }
            return DigitalTask(title, steps)
        }
        if (!skillTitle.isNullOrBlank()) {
            return DigitalTask(
                title,
                listOf(TaskStep("复用技能卡：${skillTitle.take(24)}", "技能轨迹执行结果通过验证"))
            )
        }
        if (hasScript) {
            val rt = scriptRuntime?.ifBlank { "python" } ?: "python"
            return DigitalTask(
                title,
                listOf(TaskStep("在沙箱中运行 $rt 脚本", "脚本返回成功结果且无越权"))
            )
        }
        if (hasSchedule) {
            val period = if (scheduleDaily) "每天" else "一次性"
            return DigitalTask(
                title,
                listOf(
                    TaskStep("解析时间与执行目标", "时间与目标均有效"),
                    TaskStep("写入${period}定时工作流", "工作流写入后回读成功")
                )
            )
        }
        if (intent == "SEARCH_KB" || intent == "LIST_KB") {
            return DigitalTask(
                title,
                listOf(
                    TaskStep("解析问题与知识库范围", "问题关键词明确"),
                    TaskStep("检索本地加密知识库", "返回可引用条目"),
                    TaskStep("整理并生成答复", "答复包含来源或明确无命中")
                )
            )
        }
        if (intent in PASSIVE_INTENTS) return null

        // 无动作但带明确意图：只给轻量目标卡
        return DigitalTask(
            title,
            listOf(
                TaskStep("理解目标与约束", "意图明确"),
                TaskStep("执行处理并校验结果", "结果可验证"),
                TaskStep("汇报结论", "给出明确结果或失败原因")
            )
        )
    }

    private fun describeAction(action: ActionSpec, index: Int): String {
        val target = action.target.trim().take(24)
        return when (action.type.uppercase()) {
            "OPEN_APP" -> "打开应用：${target.ifBlank { "目标应用" }}"
            "OPEN_URL" -> "打开链接：${target.ifBlank { "目标地址" }}"
            "TAP_TEXT", "TAP_DESC", "TAP_ID", "TAP_VISION_TEXT", "TAP_TEMPLATE" ->
                "点击「${target.ifBlank { "目标控件" }}」"
            "TAP_POINT" -> "点击坐标：${target.ifBlank { "当前目标" }}"
            "SWIPE" -> "执行滑动：${target.ifBlank { "屏幕手势" }}"
            "BACK" -> "返回上一页"
            "HOME" -> "回到桌面"
            "INPUT_TEXT" -> "输入内容：${action.value.trim().take(16).ifBlank { "文本" }}"
            "WAIT" -> "等待界面稳定"
            "SCREENSHOT_CHECK", "VISION_READ" -> "读取并校验屏幕"
            "SCRIPT" -> "运行脚本"
            "CHAT" -> "发送消息"
            "NOTIFY" -> "发送通知"
            "HTTP" -> "发起网络请求"
            else -> "步骤 ${index + 1}：${action.type.lowercase()}"
        }
    }
}
