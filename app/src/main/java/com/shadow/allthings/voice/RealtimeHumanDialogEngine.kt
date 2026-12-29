package com.shadow.allthings.voice

import kotlin.math.max

/**
 * 全双工拟人实时对话内核（RealtimeHumanDialogEngine）。
 *
 * 四态状态机：听（LISTENING）→ 想（THINKING）→ 说（SPEAKING）→ 打断（BARGE_IN）。
 * 100% 纯本地闭环：不包含任何外部协议插槽、云端接口或第三方服务调用。
 */
class RealtimeHumanDialogEngine(
    private val baseThreshold: Double = 1100.0,
    private val maxHistory: Int = 6
) {
    enum class Phase { IDLE, LISTENING, THINKING, SPEAKING, BARGE_IN }

    data class ProsodyPlan(
        val text: String,
        val styledText: String,
        val rate: Float,
        val pitch: Float,
        val breathBeforeMs: Int,
        val isQuestion: Boolean,
        val segments: List<String>
    )

    data class Turn(
        val raw: String,
        val resolved: String,
        val reply: String?,
        val interrupted: Boolean,
        val bargeInMs: Long
    )

    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    @Volatile
    var lastBargeInMs: Long = 0L
        private set

    var onPhaseChanged: ((Phase) -> Unit)? = null
    var onStopSpeaking: (() -> Unit)? = null
    var onSpeak: ((ProsodyPlan) -> Unit)? = null
    var onTurn: ((Turn) -> Unit)? = null

    /** 纯本地博士大脑回调；由本地知识库/职业卡/全学科引擎生成回答，不走任何外部接口。 */
    var askLocalBrain: ((resolved: String, history: List<String>) -> String?)? = null

    private val detector = BargeInDetector(baseThreshold)
    private val history = ArrayList<String>()
    private val turns = ArrayList<Turn>()
    private val entities = ArrayList<String>()

    fun turns(): List<Turn> = turns.toList()
    fun history(): List<String> = history.toList()

    private fun transition(next: Phase) {
        if (phase != next) {
            phase = next
            onPhaseChanged?.invoke(next)
        }
    }

    fun startListening() {
        detector.reset()
        transition(Phase.LISTENING)
    }

    fun stop() {
        onStopSpeaking?.invoke()
        transition(Phase.IDLE)
    }

    fun onPlaybackFinished() {
        if (phase == Phase.SPEAKING) {
            detector.reset()
            transition(Phase.LISTENING)
        }
    }

    /** 播报期间逐帧喂入 20ms RMS；连续 4 帧确认用户开口，立即触发打断并切回倾听。 */
    fun feedPlaybackRms(rms: Double): Boolean {
        if (phase != Phase.SPEAKING) return false
        if (detector.feed(rms)) {
            lastBargeInMs = detector.onsetLatencyMs()
            interruptAndListen()
            return true
        }
        return false
    }

    fun interruptAndListen(): Long {
        val latency = detector.onsetLatencyMs()
        lastBargeInMs = latency
        transition(Phase.BARGE_IN)
        onStopSpeaking?.invoke()
        detector.reset()
        transition(Phase.LISTENING)
        return latency
    }

    /**
     * 用户说完一句：处理省略/指代 → 思考 → 输出带韵律的播报计划。
     * 返回完整 Turn；若正在思考/播报中调用，会先按插嘴打断处理。
     */
    fun submitUserUtterance(raw: String): Turn {
        val text = raw.trim()
        if (text.isEmpty()) return Turn("", "", null, false, lastBargeInMs)
        if (phase == Phase.SPEAKING) {
            interruptAndListen()
        }
        val resolved = resolveReference(text, history)
        rememberEntities(resolved)
        transition(Phase.THINKING)
        val reply = askLocalBrain?.invoke(resolved, history.toList())?.takeIf { it.isNotBlank() }
        val finalReply = reply ?: fallbackReply(resolved)
        history.add("用户：$text")
        history.add("博士：${finalReply.take(80)}")
        while (history.size > maxHistory * 2) history.removeAt(0)
        val plan = planProsody(finalReply)
        transition(Phase.SPEAKING)
        onSpeak?.invoke(plan)
        val turn = Turn(text, resolved, finalReply, interrupted = false, bargeInMs = lastBargeInMs)
        turns.add(turn)
        onTurn?.invoke(turn)
        return turn
    }

    fun emitSystemDisclosure(text: String): ProsodyPlan {
        val plan = planProsody(text)
        transition(Phase.SPEAKING)
        onSpeak?.invoke(plan)
        return plan
    }

    private fun fallbackReply(resolved: String): String =
        if (resolved.contains("?") || resolved.contains("？") || resolved.contains("吗")) {
            "我听到了，正在本地为你推演这个问题，你可以继续补充细节。"
        } else {
            "收到，我按刚才的上下文继续处理。"
        }

    private fun rememberEntities(text: String) {
        val patterns = listOf(
            Regex("(?:打开|启动|发给|打电话给|联系|找)([\\u4e00-\\u9fffA-Za-z0-9]{1,10})"),
            Regex("(?:把|将)([\\u4e00-\\u9fffA-Za-z0-9]{1,10})(?:发|转|存|打开)")
        )
        for (p in patterns) {
            p.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.length in 1..10 }?.let { e ->
                entities.remove(e)
                entities.add(e)
                while (entities.size > 8) entities.removeAt(0)
            }
        }
    }

    /**
     * 省略指代理解："把这个发给他"、"照刚才那样再来一遍"、"它"、"刚才那个"。
     * 优先从本轮与历史里抽取最近实体/上一句意图，解析成自包含指令。
     */
    fun resolveReference(raw: String, previous: List<String>): String {
        val text = raw.trim()
        val lastLine = previous.lastOrNull().orEmpty()
        val lastUser = previous.lastOrNull { it.startsWith("用户：") }?.removePrefix("用户：").orEmpty()
        val entity = entities.lastOrNull() ?: extractEntity(lastUser).orEmpty()
        val resolved = when {
            Regex("(照刚才那样|按刚才那样|再来一遍|重复刚才|再来一次)").containsMatchIn(text) ->
                "重复刚才的操作：${lastUser.ifBlank { lastLine.ifBlank { "上一步操作" } }}"
            text.contains("把这个") || text.contains("把它") && text.contains("发") ->
                if (entity.isNotBlank()) "把刚才提到的${entity}发给他" else "把刚才的内容发给他"
            text.contains("发给他") || text.contains("发给她") || text.contains("发给他") ->
                if (entity.isNotBlank()) "把${entity}发给他" else "把刚才的内容发给他"
            text.contains("打开它") ->
                if (entity.isNotBlank()) "打开${entity}" else text
            else -> text
        }
        return resolved
    }

    private fun extractEntity(text: String): String? {
        val m = Regex("(?:打开|启动|发给|给)([\\u4e00-\\u9fffA-Za-z0-9]{1,10})").find(text)
        return m?.groupValues?.getOrNull(1)?.trim()
    }

    /**
     * 博士韵律规划：默认沉稳节奏（0.92x），问句语调上扬，长句插入呼吸停顿与句间留白。
     */
    fun planProsody(text: String, baseRate: Float = 0.92f): ProsodyPlan {
        val clean = text.trim()
        val isQuestion = clean.contains("？") || clean.contains("?") ||
            clean.endsWith("吗") || clean.endsWith("呢") || clean.endsWith("么")
        val rate = baseRate.coerceIn(0.65f, 1.35f)
        val pitch = if (isQuestion) 1.12f else 0.96f
        val segments = splitWithBreath(clean)
        val styled = segments.joinToString("，") {
            if (isQuestion && it == segments.last()) "$it？" else it
        }.replace("，，", "，").replace("？，", "？")
        return ProsodyPlan(
            text = clean,
            styledText = styled,
            rate = rate,
            pitch = pitch,
            breathBeforeMs = if (segments.size > 1) 150 else 90,
            isQuestion = isQuestion,
            segments = segments
        )
    }

    private fun splitWithBreath(text: String): List<String> {
        val raw = text.split(Regex("(?<=[。！？；，,!?;])")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for (part in raw) {
            if (part.length <= 18) {
                out.add(part)
            } else {
                var i = 0
                while (i < part.length) {
                    val end = minOf(part.length, i + 16)
                    out.add(part.substring(i, end))
                    i = end
                }
            }
        }
        return out.ifEmpty { listOf(text) }
    }

    companion object {
        fun currentThreshold(base: Double = 1100.0): Double = max(0.0, base)
    }
}
