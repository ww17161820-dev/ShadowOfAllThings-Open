package com.shadow.allthings.model

import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import org.json.JSONArray
import org.json.JSONObject

/** 送给模型的检索证据条目（来自七大知识库/对话百科/技能卡）。 */
data class Citation(val index: Int, val title: String, val source: String, val excerpt: String)

/**
 * 模型结构化输出：
 * `{"say": "...", "plan": [{"type": "...", "target": "...", "value": "...", "expect": "..."}], "citations": [1,2]}`
 */
data class ParsedAnswer(
    val ok: Boolean,
    val say: String = "",
    val steps: List<ActionStep> = emptyList(),
    val citations: List<Int> = emptyList(),
    val inferred: Boolean = false,
    val error: String = ""
)

/**
 * 结构化对话协议：约束模型必须返回 say/plan/citations 三段式 JSON。
 *
 * 三条硬规则：
 * 1. 没有任何引用（citations 为空）时，回答必须以“以下是我的推断”明示，不允许把推断说成事实；
 * 2. plan 里的动作类型只接受真实可执行的 [ActionType]，未知类型直接丢弃，不让模型凭空造动作；
 * 3. 解析失败必须明确失败（ok=false），由上层回落到规则大脑，不允许把半截文本当成功。
 */
object ModelProtocol {

    const val INFERENCE_MARK = "以下是我的推断"

    fun systemPrompt(persona: String): String = buildString {
        appendLine("你是「博士」，运行在用户手机本地的数字生命。回答用自然、简洁的第一人称中文，不要客套模板腔。")
        appendLine("只能依据给定的检索证据作答；证据不足时必须先写「$INFERENCE_MARK：」，再说明推断依据。")
        appendLine("需要动手操作手机时，在 plan 里给出动作序列；不需要动手时 plan 留空数组。")
        appendLine("动作类型仅限：${ActionType.values().joinToString(", ") { it.name }}。")
        appendLine("严格只输出一个 JSON 对象，不要代码块、不要多余解释：")
        appendLine("{\"say\":\"给用户看的话\",\"plan\":[{\"type\":\"TAP_TEXT\",\"target\":\"搜索\",\"value\":\"\",\"expect\":\"进入搜索页\"}],\"citations\":[1,2]}")
        appendLine("citations 填证据编号；没有任何证据时填 []。")
        if (persona.isNotBlank()) {
            appendLine("以下是用户长期人格设定，回答口吻与偏好要与之保持一致：")
            appendLine(persona.take(600))
        }
    }

    fun userPrompt(
        question: String,
        slots: Map<String, String> = emptyMap(),
        citations: List<Citation> = emptyList(),
        history: List<String> = emptyList()
    ): String = buildString {
        if (history.isNotEmpty()) {
            appendLine("最近对话：")
            history.takeLast(6).forEach { appendLine("- $it") }
        }
        if (slots.isNotEmpty()) {
            appendLine("已知槽位：" + slots.entries.joinToString("；") { "${it.key}=${it.value}" })
        }
        appendLine("检索证据（共 ${citations.size} 条）：")
        if (citations.isEmpty()) {
            appendLine("（无）")
        } else {
            citations.forEach { c ->
                appendLine("[${c.index}] ${c.title}（${c.source}）：${c.excerpt.replace('\n', ' ').take(160)}")
            }
        }
        appendLine("用户这句话：$question")
        appendLine("请按系统提示的 JSON schema 作答。")
    }

    fun parse(raw: String, maxSteps: Int = 600): ParsedAnswer {
        val text = raw.trim()
        if (text.isEmpty()) return ParsedAnswer(false, error = "EMPTY_OUTPUT")
        val json = extractJson(text) ?: return ParsedAnswer(false, error = "PROTOCOL_INVALID")
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return ParsedAnswer(false, error = "JSON_BROKEN")
        var say = obj.optString("say").trim()
        if (say.isEmpty()) return ParsedAnswer(false, error = "SAY_MISSING")
        val steps = parsePlan(obj.optJSONArray("plan"), maxSteps)
        val cited = parseCitations(obj.optJSONArray("citations"))
        val inferred = cited.isEmpty()
        if (inferred && !say.startsWith(INFERENCE_MARK)) {
            say = "$INFERENCE_MARK：$say"
        }
        return ParsedAnswer(true, say, steps, cited, inferred)
    }

    private fun parsePlan(array: JSONArray?, maxSteps: Int): List<ActionStep> {
        if (array == null || array.length() == 0) return emptyList()
        val out = ArrayList<ActionStep>()
        for (i in 0 until minOf(array.length(), maxSteps)) {
            val item = array.optJSONObject(i) ?: continue
            val type = toActionType(item.optString("type")) ?: continue
            out.add(
                ActionStep(
                    type = type,
                    target = item.optString("target"),
                    value = item.optString("value"),
                    expect = item.optString("expect")
                )
            )
        }
        return out
    }

    private fun parseCitations(array: JSONArray?): List<Int> {
        if (array == null || array.length() == 0) return emptyList()
        val out = LinkedHashSet<Int>()
        for (i in 0 until array.length()) {
            val value = when (val raw = array.opt(i)) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull() ?: 0
                else -> 0
            }
            if (value > 0) out.add(value)
        }
        return out.toList()
    }

    /** 从可能带代码块/前后缀的文本里抠出第一个完整的 JSON 对象。 */
    fun extractJson(text: String): String? {
        var start = text.indexOf('{')
        while (start >= 0) {
            var depth = 0
            var inString = false
            var escaped = false
            for (i in start until text.length) {
                val c = text[i]
                if (inString) {
                    when {
                        escaped -> escaped = false
                        c == '\\' -> escaped = true
                        c == '"' -> inString = false
                    }
                } else {
                    when (c) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) return text.substring(start, i + 1)
                        }
                    }
                }
            }
            start = text.indexOf('{', start + 1)
        }
        return null
    }

    private val aliases: Map<String, ActionType> = buildMap {
        ActionType.values().forEach { put(it.name.uppercase(), it) }
        put("CLICK", ActionType.TAP_TEXT)
        put("TAP", ActionType.TAP_TEXT)
        put("点击", ActionType.TAP_TEXT)
        put("输入", ActionType.INPUT_TEXT)
        put("打开", ActionType.OPEN_APP)
        put("返回", ActionType.BACK)
        put("滑动", ActionType.SWIPE)
        put("等待", ActionType.WAIT)
        put("回桌面", ActionType.HOME)
    }

    fun toActionType(raw: String): ActionType? = aliases[raw.trim().uppercase()]
}
