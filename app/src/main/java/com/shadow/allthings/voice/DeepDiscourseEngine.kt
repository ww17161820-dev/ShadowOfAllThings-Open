package com.shadow.allthings.voice

import com.shadow.allthings.core.SemanticRouter
import com.shadow.allthings.runtime.ConversationKernel
import java.util.Locale

enum class DiscourseIntent(val label: String) {
    CHAT("闲聊"),
    QUESTION("提问"),
    COMMAND("指令"),
    FOLLOW_UP("追问"),
    CONFIRM("确认"),
    REJECT("拒绝"),
    CANCEL("取消")
}

data class DiscourseEmotion(
    val label: String,
    val intensity: Float,
    val cue: String = ""
)

/** 统一话语状态：一次输入经过抢占、指代、槽位、情绪、语义路由后的最终结果。 */
data class DiscourseState(
    val rawText: String,
    val canonicalText: String,
    val contextualText: String,
    val intent: DiscourseIntent,
    val emotion: DiscourseEmotion,
    val mode: AgileTacticalBrain.Mode,
    val actionKind: AgileTacticalBrain.ActionKind,
    val resolvedReference: Boolean,
    val cancelledPrevious: Boolean,
    val pendingSlotQuestion: String?,
    val pendingSlotExpired: Boolean,
    val pendingSlotFilled: Boolean,
    val prosody: RealtimeHumanDialogEngine.ProsodyPlan,
    val epoch: Long,
    val reasons: List<String>
) {
    val summary: String
        get() = "话语[${intent.label}/${emotion.label}${if (emotion.intensity >= 0.5f) "·强" else ""}] " +
            "模式=${mode.name} 指代=${if (resolvedReference) "已解析" else "原文"}" +
            (pendingSlotQuestion?.let { " 待填槽=$it" } ?: "") +
            (if (cancelledPrevious) " 抢占=是" else "")
}

/**
 * v5.0.0 P1 统一话语引擎：
 * 把 AgileTacticalBrain（抢占/节奏/指代）、RealtimeHumanDialogEngine（指代与韵律）、
 * CoreRuntime.ConversationKernel（槽位 90 秒超时/取消）与 SemanticRouter（多轮上下文补全）
 * 收敛为同一个 [DiscourseState]，主链路只消费这一份状态，避免各器官各说各话。
 *
 * 纯本地规则，不调用任何外部模型或云端接口。
 */
class DeepDiscourseEngine(
    private val brain: AgileTacticalBrain = AgileTacticalBrain(),
    private val dialog: RealtimeHumanDialogEngine = RealtimeHumanDialogEngine(),
    private val session: String = "main",
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private var last: DiscourseState? = null
    private val recent = ArrayDeque<String>()

    fun lastState(): DiscourseState? = synchronized(lock) { last }

    fun history(): List<String> = synchronized(lock) { recent.toList() }

    fun reset() {
        synchronized(lock) {
            last = null
            recent.clear()
        }
        brain.reset()
        ConversationKernel.clearPending(session)
    }

    /** 绑定一个待填槽；由上层在信息不全时调用，超时/取消由本引擎统一裁决。 */
    fun bindPending(
        intent: String,
        slotKey: String,
        question: String,
        baseSlots: Map<String, String> = emptyMap(),
        validator: (String) -> Boolean = { it.isNotBlank() }
    ) = ConversationKernel.await(session, intent, slotKey, question, baseSlots, validator)

    fun analyze(
        rawText: String,
        source: String = "chat",
        history: List<String> = emptyList(),
        busy: Boolean = false,
        now: Long = clock()
    ): DiscourseState {
        val raw = rawText.trim()
        val bucket = synchronized(lock) {
            history.takeLast(6).forEach { h -> if (h.isNotBlank() && recent.lastOrNull() != h) recent.addLast(h) }
            while (recent.size > 12) recent.removeFirst()
            recent.toList()
        }
        // 1) 槽位优先：取消/超时/填写都要在语义路由之前定论
        var expired = false
        var filled = false
        var pending = ConversationKernel.pendingQuestion(session)
        var effectiveRaw = raw
        var slotNote = ""
        if (pending != null) {
            when (val r = ConversationKernel.resolvePending(session, raw, now)) {
                is ConversationKernel.PendingResult.Expired -> {
                    expired = true
                    pending = null
                    slotNote = "待填槽已超时，按新输入处理"
                }
                is ConversationKernel.PendingResult.Cancelled -> {
                    pending = null
                    slotNote = "用户取消待填槽"
                }
                is ConversationKernel.PendingResult.Filled -> {
                    filled = true
                    pending = null
                    effectiveRaw = r.value
                    slotNote = "待填槽已填写：${r.intent}=${r.value}"
                }
                is ConversationKernel.PendingResult.Rejected -> {
                    slotNote = "待填槽校验未通过：${r.reason}"
                }
                null -> Unit
            }
        }
        // 2) 抢占 + 节奏 + 指代（AgileTacticalBrain）
        val decision = brain.submit(
            AgileTacticalBrain.Input(effectiveRaw, source = source, timestampMs = now),
            busy = busy,
            extraHistory = bucket
        )
        // 3) RealtimeHumanDialogEngine 的二轮指代解析（仅当战术脑未改写时兜底）
        val dialogResolved = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DeepDiscourseEngine") {
            dialog.resolveReference(effectiveRaw, bucket)
        }.getOrDefault(effectiveRaw)
        val canonical = decision.effectiveText.ifBlank {
            if (dialogResolved.isNotBlank()) dialogResolved else effectiveRaw
        }
        val resolvedRef = decision.resolvedReference || canonical != effectiveRaw || dialogResolved != effectiveRaw
        // 4) 语义路由多轮补全（「那它呢」「再算一个」接回上一轮主题）
        val contextual = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DeepDiscourseEngine") {
            SemanticRouter.complete(canonical, bucket)
        }.getOrDefault(canonical)
        // 5) 情绪与意图
        val emotion = detectEmotion(effectiveRaw)
        val intent = classifyIntent(effectiveRaw, canonical, decision.actionKind)
        val prosody = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DeepDiscourseEngine") {
            brain.planProsody(canonical, decision)
        }.getOrElse {
            RealtimeHumanDialogEngine.ProsodyPlan(canonical, canonical, decision.speechRate, 1f, decision.maxBreathMs, false, listOf(canonical))
        }
        val reasons = ArrayList<String>(decision.reasons)
        if (slotNote.isNotBlank()) reasons.add(slotNote)
        val state = DiscourseState(
            rawText = raw,
            canonicalText = canonical,
            contextualText = contextual,
            intent = intent,
            emotion = emotion,
            mode = decision.mode,
            actionKind = decision.actionKind,
            resolvedReference = resolvedRef,
            cancelledPrevious = decision.cancelledPrevious,
            pendingSlotQuestion = pending,
            pendingSlotExpired = expired,
            pendingSlotFilled = filled,
            prosody = prosody,
            epoch = decision.epoch,
            reasons = reasons.distinct()
        )
        synchronized(lock) {
            last = state
            if (raw.isNotBlank() && recent.lastOrNull() != raw) {
                recent.addLast(raw)
                while (recent.size > 12) recent.removeFirst()
            }
        }
        return state
    }

    private fun classifyIntent(raw: String, canonical: String, action: AgileTacticalBrain.ActionKind): DiscourseIntent {
        val t = raw.trim()
        return when {
            action == AgileTacticalBrain.ActionKind.CANCEL -> DiscourseIntent.CANCEL
            t in setOf("好", "好的", "可以", "行", "确认", "对", "嗯", "没问题", "就这样") -> DiscourseIntent.CONFIRM
            t in setOf("不", "不要", "不行", "算了", "不用", "拒绝", "取消") -> DiscourseIntent.REJECT
            SemanticRouter.needsContext(t) -> DiscourseIntent.FOLLOW_UP
            t.contains("?") || t.contains("？") || Regex("(吗|呢|什么|为什么|怎么|如何|多少|哪|是否|能不能|可不可以)$").containsMatchIn(t) ||
                t.contains("为什么") || t.contains("怎么") || t.contains("如何") || t.contains("是什么") || t.contains("吗") ->
                DiscourseIntent.QUESTION
            action == AgileTacticalBrain.ActionKind.EXECUTE || action == AgileTacticalBrain.ActionKind.SWITCH ||
                action == AgileTacticalBrain.ActionKind.CALL || canonical.startsWith("打开") || canonical.startsWith("帮我") ||
                canonical.startsWith("生成") || canonical.startsWith("自造") || canonical.startsWith("训练") ->
                DiscourseIntent.COMMAND
            else -> DiscourseIntent.CHAT
        }
    }

    private fun detectEmotion(text: String): DiscourseEmotion {
        val table = listOf(
            Triple("焦急", listOf("急", "快", "赶紧", "来不及", "马上", "立刻", "救命", "快停"), 0.9f),
            Triple("气愤", listOf("气死", "烦死", "什么破", "垃圾", "受不了", "离谱", "为什么还"), 0.8f),
            Triple("低落", listOf("难过", "伤心", "算了", "没意思", "累", "崩溃", "坚持不住", "不想"), 0.7f),
            Triple("开心", listOf("哈哈", "太好了", "不错", "棒", "开心", "谢谢", "厉害", "赞"), 0.7f),
            Triple("疑惑", listOf("为什么", "怎么回事", "什么意思", "不懂", "怎么还", "?", "？"), 0.5f)
        )
        var best = DiscourseEmotion("平静", 0.2f)
        for ((label, cues, base) in table) {
            val hit = cues.firstOrNull { text.contains(it) }
            if (hit != null) {
                val intensity = (base + if (text.contains("！") || text.contains("!")) 0.1f else 0f).coerceAtMost(1f)
                if (intensity > best.intensity) best = DiscourseEmotion(label, intensity, hit)
            }
        }
        return best
    }

    companion object {
        /** 情绪化输入的自然回应前缀（供主链路拼接，不替代真实任务答复）。 */
        fun empathyPrefix(emotion: DiscourseEmotion): String? = when {
            emotion.label == "焦急" && emotion.intensity >= 0.6f -> "我在，先别急。"
            emotion.label == "气愤" && emotion.intensity >= 0.6f -> "我在听，先把你遇到的卡点说清楚。"
            emotion.label == "低落" -> "我在，先陪你缓一口气。"
            emotion.label == "疑惑" -> "我先把上下文接上，再给你明确结论。"
            else -> null
        }
    }
}
