package com.shadow.allthings.universal

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

enum class KeyModifier(val label: String) {
    CTRL("Ctrl"),
    ALT("Alt / Option"),
    SHIFT("Shift"),
    WIN_CMD("Win / Cmd"),
    FN("Fn")
}

/** 桌面组合键解析结果；桌面端由代理执行，手机本机不承诺全局快捷键注入。 */
data class KeyCombo(
    val modifiers: Set<KeyModifier>,
    val key: String
) {
    fun label(): String = (modifiers.map { it.label } + key).joinToString("+")

    fun desktopPayload(): String = buildString {
        append("{\"kind\":\"KEY\",\"key\":\"").append(escapeJson(key)).append("\",\"modifiers\":[")
        append(modifiers.joinToString(",") { "\"${it.name}\"" })
        append("]}")
    }
}

object UniversalKeyParser {
    private val modifierAliases = mapOf(
        "ctrl" to KeyModifier.CTRL, "control" to KeyModifier.CTRL,
        "alt" to KeyModifier.ALT, "option" to KeyModifier.ALT, "opt" to KeyModifier.ALT,
        "shift" to KeyModifier.SHIFT,
        "win" to KeyModifier.WIN_CMD, "cmd" to KeyModifier.WIN_CMD,
        "command" to KeyModifier.WIN_CMD, "meta" to KeyModifier.WIN_CMD, "super" to KeyModifier.WIN_CMD,
        "fn" to KeyModifier.FN
    )

    fun parse(raw: String): KeyCombo? {
        val parts = raw.trim().split(Regex("\\s*\\+\\s*")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        val mods = LinkedHashSet<KeyModifier>()
        for (i in 0 until parts.size - 1) {
            val mod = modifierAliases[parts[i].trim().lowercase()] ?: return null
            mods.add(mod)
        }
        val keyRaw = parts.last().trim()
        if (keyRaw.isBlank()) return null
        // 只允许单个修饰符组成的无效串（如 "CTRL+" 已被过滤后只剩 CTRL，需要拒绝）
        if (parts.size == 1 && modifierAliases.containsKey(keyRaw.lowercase())) return null
        val key = when {
            keyRaw.length == 1 -> keyRaw.uppercase()
            else -> keyRaw.uppercase()
        }
        if (key.length > 24 || key.any { it.isWhitespace() }) return null
        return KeyCombo(mods.toSet(), key)
    }
}

enum class PointerAction(val label: String) {
    CLICK("精确点击"),
    DOUBLE_CLICK("双击"),
    RIGHT_CLICK("右键"),
    DRAG("拖拽"),
    MOVE("移动指针"),
    SCROLL("滚轮"),
    BEZIER_SWIPE("仿生贝塞尔滑动")
}

data class GesturePoint(val x: Float, val y: Float)

data class PointerSpec(
    val action: PointerAction,
    val x: Int,
    val y: Int,
    val endX: Int = x,
    val endY: Int = y,
    val durationMs: Long = 120L,
    val delta: Int = 0
) {
    fun desktopPayload(): String = buildString {
        append("{\"kind\":\"").append(action.name).append("\",\"x\":").append(x)
        append(",\"y\":").append(y)
        if (action == PointerAction.DRAG || action == PointerAction.BEZIER_SWIPE) {
            append(",\"endX\":").append(endX).append(",\"endY\":").append(endY)
        }
        append(",\"durationMs\":").append(durationMs)
        append(",\"delta\":").append(delta).append("}")
    }
}

object PointerPlanner {
    fun doubleClick(x: Int, y: Int): PointerSpec = PointerSpec(PointerAction.DOUBLE_CLICK, x, y)
    fun rightClick(x: Int, y: Int): PointerSpec = PointerSpec(PointerAction.RIGHT_CLICK, x, y)
    fun drag(x: Int, y: Int, endX: Int, endY: Int, durationMs: Long = 420L): PointerSpec =
        PointerSpec(PointerAction.DRAG, x, y, endX, endY, durationMs)
    fun scroll(delta: Int): PointerSpec = PointerSpec(PointerAction.SCROLL, 0, 0, delta = delta)

    fun bezier(
        spec: PointerSpec,
        steps: Int = 24,
        seed: Long = 0L
    ): List<GesturePoint> {
        if (spec.action != PointerAction.BEZIER_SWIPE) return emptyList()
        val count = steps.coerceIn(2, 240)
        val x0 = spec.x.toDouble()
        val y0 = spec.y.toDouble()
        val x3 = spec.endX.toDouble()
        val y3 = spec.endY.toDouble()
        val dx = x3 - x0
        val dy = y3 - y0
        val x1 = x0 + dx * 0.30 + dy * 0.10
        val y1 = y0 + dy * 0.30 - dx * 0.10
        val x2 = x0 + dx * 0.70 - dy * 0.10
        val y2 = y0 + dy * 0.70 + dx * 0.10
        var rng = seed * 6364136223846793005L + 1442695040888963407L
        val out = ArrayList<GesturePoint>(count + 1)
        for (i in 0..count) {
            val t = i.toDouble() / count.toDouble()
            val u = 1.0 - t
            val bx = u.pow(3) * x0 + 3 * u.pow(2) * t * x1 + 3 * u * t * t * x2 + t.pow(3) * x3
            val by = u.pow(3) * y0 + 3 * u.pow(2) * t * y1 + 3 * u * t * t * y2 + t.pow(3) * y3
            rng = rng * 6364136223846793005L + 1442695040888963407L
            val jitterScale = if (i == 0 || i == count) 0.0 else 1.2
            val jx = ((rng ushr 33) % 2001 - 1000) / 1000.0 * jitterScale
            val jy = (sin((i.toDouble() / count) * 4 * PI + seed) * 0.8) * jitterScale
            out.add(GesturePoint((bx + jx).toFloat(), (by + jy).toFloat()))
        }
        // 首尾必须精确落在目标上，方便点击命中校验
        out[0] = GesturePoint(x0.toFloat(), y0.toFloat())
        out[out.lastIndex] = GesturePoint(x3.toFloat(), y3.toFloat())
        return out
    }
}

data class HidTextPlan(
    val supported: Boolean,
    val asciiOnly: String,
    val unsupported: List<Char>,
    val needsAgentIme: Boolean,
    val note: String
)

/** 蓝牙 HID Boot Keyboard 只支持标准 ASCII 键码；中文必须走目标机输入法或桌面代理。 */
object HidTextEncoder {
    private val basicAscii = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 \n-=.,/;'"

    fun plan(text: String): HidTextPlan {
        val unsupported = text.filter { it !in basicAscii }.toList().distinct()
        val ascii = text.filter { it in basicAscii }
        val supported = text.isNotEmpty() && unsupported.isEmpty()
        return HidTextPlan(
            supported = supported,
            asciiOnly = ascii,
            unsupported = unsupported,
            needsAgentIme = !supported,
            note = when {
                text.isEmpty() -> "没有可输入的文本"
                supported -> "可由蓝牙 HID 直接输入（ASCII）"
                else -> "含 HID 键码不支持的字符（如中文/特殊符号），需电脑端输入法或桌面代理剪贴板注入"
            }
        )
    }
}

internal fun escapeJson(raw: String): String = buildString(raw.length + 8) {
    for (c in raw) when {
        c == '\\' -> append("\\\\")
        c == '"' -> append("\\\"")
        c == '\n' -> append("\\n")
        c == '\r' -> append("\\r")
        c == '\t' -> append("\\t")
        c.code < 0x20 -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
}
