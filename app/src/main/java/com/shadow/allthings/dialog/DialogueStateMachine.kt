package com.shadow.allthings.dialog

/**
 * 多轮对话状态机：负责追问缺失槽位、承接用户补充、识别话题切换。
 * v1.16.7：90 秒超时、取消词退出、槽位格式校验，避免把“取消/你好”塞进代码或时间槽。
 */
class DialogueStateMachine {

    data class Pending(
        val intent: ShadowIntent,
        val slotKey: String,
        val question: String,
        val baseSlots: Map<String, String>,
        val createdAt: Long = System.currentTimeMillis()
    )

    private var pending: Pending? = null
    private val cancelWords = setOf("取消", "算了", "不用了", "不用", "停", "别弄了", "别做了")

    fun await(intent: ShadowIntent, slotKey: String, question: String, baseSlots: Map<String, String> = emptyMap()) {
        pending = Pending(intent, slotKey, question, baseSlots)
    }

    fun pendingQuestion(): String? = pending?.question

    fun hasPending(): Boolean = pending != null

    fun reset() {
        pending = null
    }

    /** 若存在待填槽位，则把用户这句话作为该槽位的值；取消/超时/明显新指令/格式不符都不会硬塞。 */
    fun consume(parsed: NluResult, now: Long = System.currentTimeMillis()): NluResult {
        val current = pending ?: return parsed
        if (now - current.createdAt > TTL_MS) {
            pending = null
            return parsed
        }
        val raw = parsed.raw.trim()
        if (raw in cancelWords || raw.startsWith("取消")) {
            pending = null
            return NluResult(ShadowIntent.CHITCHAT, 0.95, mapOf("cancelled" to "true"), parsed.raw)
        }
        if (raw.isBlank()) return parsed

        val isNewCommand = parsed.intent != ShadowIntent.UNKNOWN &&
            parsed.intent != ShadowIntent.CHITCHAT &&
            parsed.intent != ShadowIntent.GREETING &&
            parsed.intent != current.intent
        if (isNewCommand) {
            pending = null
            return parsed
        }
        // 追问期间用户说“你好/谢谢”等闲聊：不消费 pending，不把寒暄当代码/时间。
        if (parsed.intent == ShadowIntent.GREETING || parsed.intent == ShadowIntent.CHITCHAT) {
            return parsed
        }
        val value = normalizeSlot(current.slotKey, raw)
        if (value == null) {
            return NluResult(
                ShadowIntent.UNKNOWN, 0.35,
                mapOf("clarify" to "格式没看懂，请重新补充${slotLabel(current.slotKey)}（例如 8:30 或直接给出内容）"),
                parsed.raw
            )
        }
        val slots = HashMap(current.baseSlots)
        slots[current.slotKey] = value
        pending = null
        return NluResult(current.intent, 0.92, slots, parsed.raw)
    }

    private fun slotLabel(key: String): String = when (key) {
        "time" -> "执行时间"
        "goal" -> "任务目标"
        "code" -> "脚本内容"
        else -> "该信息"
    }

    private fun normalizeSlot(key: String, raw: String): String? {
        if (key == "time") {
            val m = Regex("\\d{1,2}[:：]\\d{2}|\\d{1,2}点(?:半|\\d{1,2}分?)?").find(raw) ?: return null
            return m.value.replace('：', ':')
        }
        if (key == "goal" || key == "code") return raw.takeIf { it.isNotBlank() && it !in cancelWords }
        return raw.takeIf { it.isNotBlank() }
    }

    companion object {
        const val TTL_MS = 90_000L
    }
}
