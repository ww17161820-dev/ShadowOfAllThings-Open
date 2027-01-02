package com.shadow.allthings.automation

import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import org.json.JSONArray
import org.json.JSONObject

/** 动作链的 JSON 编解码，用于技能卡、工作流与错题本持久化。 */
object ActionCodec {

    fun encode(steps: List<ActionStep>): String {
        val array = JSONArray()
        steps.forEach { s ->
            array.put(
                JSONObject().apply {
                    put("type", s.type.name)
                    put("target", s.target)
                    put("value", s.value)
                    put("x", s.x)
                    put("y", s.y)
                    put("duration", s.durationMs)
                    put("expect", s.expect)
                }
            )
        }
        return array.toString()
    }

    /**
     * 2.1.1 P2-26：严格解码。
     *  · 未知或缺失的动作类型直接丢弃该步（绝不静默降级为 WAIT 造成「假执行」）；
     *  · 等待时长钳制在 0..60_000ms，防负数/天文数字卡死主线程。
     */
    fun decode(raw: String): List<ActionStep> {
        if (raw.isBlank()) return emptyList()
        val array = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionCodec") { JSONArray(raw) }.getOrElse { return emptyList() }
        val out = ArrayList<ActionStep>(array.length())
        for (i in 0 until array.length()) {
            val obj = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionCodec") { array.getJSONObject(i) }.getOrNull() ?: continue
            val typeName = obj.optString("type").trim()
            if (typeName.isEmpty()) continue
            val type = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionCodec") {
                ActionType.valueOf(typeName)
            }.getOrNull() ?: continue
            out.add(
                ActionStep(
                    type = type,
                    target = obj.optString("target"),
                    value = obj.optString("value"),
                    x = obj.optInt("x"),
                    y = obj.optInt("y"),
                    durationMs = obj.optLong("duration").coerceIn(0L, 60_000L),
                    expect = obj.optString("expect")
                )
            )
        }
        return out
    }

    fun describe(steps: List<ActionStep>): String = steps.joinToString(" → ") { s ->
        val target = pretty(s.target)
        when (s.type) {
            ActionType.TAP_TEXT -> "点击「$target」"
            ActionType.TAP_DESC -> "点按描述「$target」"
            ActionType.TAP_ID -> "点按控件 $target"
            ActionType.TAP_POINT -> "点按坐标(${s.x},${s.y})"
            ActionType.TAP_VISION_TEXT -> "看图点击「$target」"
            ActionType.TAP_TEMPLATE -> "找图点击「$target」"
            ActionType.VISION_READ -> "读屏${if (s.expect.isBlank()) "" else "（等「${pretty(s.expect)}」）"}"
            ActionType.SWIPE -> if (RelativeSwipe.isRelative(s)) {
                when {
                    s.value.startsWith("-1") -> "相对左滑一屏"
                    s.value.startsWith("1") -> "相对右滑一屏"
                    s.value.startsWith("0,-") -> "相对上滑一屏"
                    else -> "相对下滑一屏"
                }
            } else "滑动(${s.x},${s.y})"
            ActionType.SCROLL_FORWARD -> "列表下滑"
            ActionType.BACK -> "返回"
            ActionType.HOME -> "回桌面"
            ActionType.OPEN_APP -> "打开「$target」"
            ActionType.OPEN_URL -> "打开网址 ${pretty(target)}"
            ActionType.INPUT_TEXT -> "输入「${pretty(s.value)}」"
            ActionType.WAIT -> "等待${s.durationMs}ms"
            ActionType.SCREENSHOT_CHECK -> "屏幕校验${if (s.expect.isBlank()) "" else "「${s.expect}」"}"
            ActionType.SCRIPT -> "脚本${s.value.ifBlank { s.target }}"
            ActionType.CHAT -> "对话：$target"
            ActionType.HTTP -> "请求 $target"
            ActionType.NOTIFY -> "通知：$target"
        }
    }

    /** 技能参数占位符 {{text=默认值}} 在界面上显示为「默认值」，避免吓到用户。 */
    private val placeholder = Regex("\\{\\{(\\w+)=([^}]*)\\}\\}")

    /** 2.1.1 P2-26：裸变量 {{phone}} 与中文变量 {{金额=100}} 也要识别。 */
    private val barePlaceholder = Regex("\\{\\{\\s*([\\w\\u4e00-\\u9fa5]+)(?:\\s*=\\s*[^}]*)?\\s*\\}\\}")

    fun pretty(raw: String): String = placeholder.replace(raw) { it.groupValues[2] }

    fun hasPlaceholders(steps: List<ActionStep>): Boolean =
        steps.any {
            barePlaceholder.containsMatchIn(it.target) || barePlaceholder.containsMatchIn(it.value)
        }
}
