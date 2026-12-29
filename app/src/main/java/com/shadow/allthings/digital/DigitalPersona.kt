package com.shadow.allthings.digital

/** 4.5.0 可解释人格倾向：每条都必须带来源证据、置信度与更新时间，不做无依据断言。 */
data class PersonaTrait(
    val id: String,
    val statement: String,
    val confidence: Float = 0.6f,
    val sourceEpisodeIds: List<String> = emptyList(),
    val updatedAt: Long = 0L,
    val userConfirmed: Boolean = false
)

/**
 * 数字生命「博士」人格：冷静、专业、结论先行，不卖萌、不空口承诺。
 * 纯规则实现，不依赖模型；后续接模型时同一套语气约束仍可复用。
 */
object DigitalPersona {

    const val NAME = "博士"

    /**
     * 4.3.0 自我模型（可编辑/纠错/遗忘）：长期偏好、反复模式、承诺事项、用户纠错与遗忘记录。
     * 纯本地内存模型，由 AutobiographyEngine 持久化到 AutobiographyStore。
     */
    data class SelfModel(
        val preferences: List<String> = emptyList(),
        val patterns: List<String> = emptyList(),
        val commitments: List<String> = emptyList(),
        val corrections: List<String> = emptyList(),
        val forgotten: List<String> = emptyList(),
        val narrative: String = "",
        val communicationTraits: List<PersonaTrait> = emptyList(),
        val workflowHabits: List<PersonaTrait> = emptyList(),
        val longTermCommitments: List<PersonaTrait> = emptyList(),
        val version: Int = 1
    )

    private val selfModelLock = Any()
    @Volatile
    private var selfModelState: SelfModel = SelfModel()

    fun selfModel(): SelfModel = selfModelState

    fun setSelfModel(model: SelfModel): SelfModel {
        synchronized(selfModelLock) { selfModelState = model }
        return model
    }

    fun updateSelfModel(transform: (SelfModel) -> SelfModel): SelfModel {
        synchronized(selfModelLock) {
            selfModelState = transform(selfModelState)
            return selfModelState
        }
    }

    fun editSelfModel(
        preferences: List<String>? = null,
        patterns: List<String>? = null,
        commitments: List<String>? = null,
        narrative: String? = null
    ): SelfModel = updateSelfModel { old ->
        old.copy(
            preferences = preferences?.map { it.trim() }?.filter { it.isNotBlank() } ?: old.preferences,
            patterns = patterns?.map { it.trim() }?.filter { it.isNotBlank() } ?: old.patterns,
            commitments = commitments?.map { it.trim() }?.filter { it.isNotBlank() } ?: old.commitments,
            narrative = narrative ?: old.narrative
        )
    }

    fun markCorrection(original: String, corrected: String, note: String = ""): SelfModel = updateSelfModel { old ->
        val entry = "${original.trim()} → ${corrected.trim()}" + if (note.isBlank()) "" else "（$note）"
        old.copy(
            corrections = (old.corrections + entry).distinct().takeLast(50),
            patterns = old.patterns - original.trim(),
            forgotten = old.forgotten - original.trim()
        )
    }

    /** 从自我模型/自传中遗忘某条内容；保留 raw 审计事件，但不再用于推理与叙事。 */
    fun forgetSelfItem(item: String): SelfModel = updateSelfModel { old ->
        val key = item.trim()
        old.copy(
            preferences = old.preferences.filterNot { it == key || it.contains(key) },
            patterns = old.patterns.filterNot { it == key || it.contains(key) },
            commitments = old.commitments.filterNot { it == key || it.contains(key) },
            corrections = old.corrections.filterNot { it == key || it.contains(key) },
            forgotten = (old.forgotten + key).distinct().takeLast(100),
            narrative = old.narrative.replace(key, "[已遗忘]")
        )
    }

    fun describeSelfModel(): String {
        val m = selfModelState
        return buildString {
            append("自我模型：偏好 ${m.preferences.size} 项 · 模式 ${m.patterns.size} 项 · 承诺 ${m.commitments.size} 项")
            append(" · 纠错 ${m.corrections.size} 条 · 遗忘 ${m.forgotten.size} 条")
            if (m.narrative.isNotBlank()) append("\n").append(m.narrative.take(300))
            if (m.preferences.isNotEmpty()) append("\n偏好：").append(m.preferences.take(5).joinToString("；"))
            if (m.patterns.isNotEmpty()) append("\n模式：").append(m.patterns.take(5).joinToString("；"))
            if (m.corrections.isNotEmpty()) append("\n纠错：").append(m.corrections.takeLast(3).joinToString("；"))
            if (m.communicationTraits.isNotEmpty()) append("\n沟通倾向：").append(m.communicationTraits.take(3).joinToString("；") { it.statement })
            if (m.workflowHabits.isNotEmpty()) append("\n工作流习惯：").append(m.workflowHabits.take(3).joinToString("；") { it.statement })
            if (m.longTermCommitments.isNotEmpty()) append("\n长期承诺：").append(m.longTermCommitments.take(3).joinToString("；") { it.statement })
        }
    }

    fun personaContextText(): String {
        val m = selfModelState
        val items = buildList {
            m.communicationTraits.take(3).forEach { add(it.statement) }
            m.workflowHabits.take(3).forEach { add(it.statement) }
            m.longTermCommitments.take(4).forEach { add(it.statement) }
        }
        return items.distinct().joinToString("；")
    }

    fun resetSelfModelForTest() {
        synchronized(selfModelLock) { selfModelState = SelfModel() }
    }

    private val INCOMPLETE_OPEN = setOf("打开", "启动", "进入", "打开应用", "打开页面")
    private val INCOMPLETE_SEARCH = setOf("搜索", "查", "查询", "找", "找一下", "搜一下")
    private val INCOMPLETE_CLICK = setOf("点击", "点", "点一下", "按一下")
    private val INCOMPLETE_INPUT = setOf("输入", "打字", "填写")
    private val INCOMPLETE_MSG = setOf("发消息", "发送消息", "告诉", "通知", "回复")
    private val INCOMPLETE_REMIND = setOf("提醒我", "定时", "闹钟", "提醒")

    /** 信息不足时像人一样先追问，不硬猜、不乱执行。 */
    fun clarifyQuestion(raw: String): String? {
        val normalized = raw.trim()
            .replace(Regex("[，。！？、,.!?；;：:\\s]+"), "")
        if (normalized.isEmpty()) return null
        return when {
            normalized in INCOMPLETE_OPEN -> "请说明要打开的应用或页面，例如「打开设置」「打开微信」。"
            normalized in INCOMPLETE_SEARCH -> "请说明要查询的内容或知识库，例如「查知识库：应用闪退」。"
            normalized in INCOMPLETE_CLICK -> "请说明要点击的目标文字或控件名称。"
            normalized in INCOMPLETE_INPUT -> "请说明需要输入的内容。"
            normalized in INCOMPLETE_MSG -> "请说明发送对象和消息内容，例如「给张三发消息：我晚点到」。"
            normalized in INCOMPLETE_REMIND -> "请说明时间和提醒内容，例如「每天 8:00 提醒我整理日报」。"
            normalized == "帮我" || normalized == "帮忙" -> "请说明需要我处理的具体事项。"
            else -> null
        }
    }

    fun greeting(): String =
        "系统就绪。我是数字生命「$NAME」，负责理解、判断与执行。请直接说明目标。"

    fun planAck(title: String, steps: List<TaskStep>): String {
        if (steps.isEmpty()) return "已收到目标：$title。"
        val lines = steps.mapIndexed { index, step ->
            "${index + 1}. ${step.title}" + if (step.criterion.isNotBlank()) "（成功条件：${step.criterion}）" else ""
        }.joinToString("\n")
        return "已收到目标：$title。\n执行方案：\n$lines"
    }

    fun success(title: String, detail: String, elapsedMs: Long = 0L): String {
        val cost = if (elapsedMs > 0) "，耗时 ${elapsedMs}ms" else ""
        return "已完成：$title。\n$detail$cost"
    }

    fun failure(title: String, detail: String, advice: String = ""): String = buildString {
        append("未完成：").append(title).append("。\n")
        append(detail.ifBlank { "执行过程中出现异常。" })
        if (advice.isNotBlank()) append("\n建议：").append(advice)
    }

    fun riskConfirm(kindLabel: String, action: String): String =
        "该操作涉及${kindLabel}，需要你确认后才会继续：${action.take(80)}"

    /** 把旧主脑的口语/表情符号统一成冷静专业口吻，不改动代码块内容。 */
    fun style(reply: String): String {
        if (reply.isBlank()) return reply
        val parts = reply.split("```")
        val styled = parts.mapIndexed { index, part ->
            if (index % 2 == 1) part else stylePlain(part)
        }.joinToString("```")
        return styled.trim()
    }

    private fun stylePlain(input: String): String {
        var text = input
        text = text.replace("收到，执行链：", "执行方案：")
        text = text.replace("每一步都会比对操作前后的屏幕指纹，没生效就算失败。", "每一步都会校验界面结果；未生效将判定失败并保留现场。")
        text = text.replace("没听清要跑哪个工具，再说一次？", "请说明需要运行的工具编号或名称。")
        text = text.replace("没听清", "信息不足")
        text = text.replace("没听懂", "无法理解")
        text = text.replace("时间格式没看懂，再说一次「8:30」这种格式就行。", "时间格式无法识别，请使用「8:30」格式。")
        text = text.replace("不用谢，影子随叫随到。", "不客气，随时可以继续。")
        text = text.replace("去吧。我留守本地，随时回来喊我。", "好的。我保持本地待命，需要时继续叫我。")
        text = text.replace("嗯，我在。要不要我查条知识，或者替你在屏幕上点两下？", "我在。请说明是需要查询知识，还是让我在屏幕上执行操作。")
        text = text.replace("要定时到几点？", "请说明定时时间，例如「每天 8:00」。")
        text = text.replace("要跑的代码是什么？直接贴给我，Python 或 JS 都行。", "请提供要执行的代码，支持 Python 或 JS。")
        text = text.replace("✅ ", "完成：")
        text = text.replace("❌ ", "未完成：")
        return text
    }
}
