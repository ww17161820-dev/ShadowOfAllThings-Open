package com.shadow.allthings.universal

enum class MacroStepKind(val label: String) {
    TAP("点击控件"),
    INPUT("输入文本"),
    SCROLL("滚动"),
    SWIPE("滑动"),
    KEY("键盘组合键"),
    WAIT("等待")
}

data class MacroStep(
    val kind: MacroStepKind,
    val target: String = "",
    val value: String = "",
    val x: Int = 0,
    val y: Int = 0,
    val endX: Int = 0,
    val endY: Int = 0,
    val durationMs: Long = 200L,
    val keyCombo: String = ""
) {
    fun describe(): String = when (kind) {
        MacroStepKind.TAP -> "点击「$target」"
        MacroStepKind.INPUT -> "向「$target」输入 ${value.length} 字"
        MacroStepKind.SCROLL -> "滚动 ${if (value.isNotBlank()) value else "1"} 格"
        MacroStepKind.SWIPE -> "从 ($x,$y) 滑到 ($endX,$endY)，${durationMs}ms"
        MacroStepKind.KEY -> "按键 $keyCombo"
        MacroStepKind.WAIT -> "等待 ${durationMs}ms"
    }

    /** 回放前风险扫描只看目标/数值，不记录密码明文。 */
    fun riskText(): String = "$target $value $keyCombo"
}

data class UniversalMacro(
    val id: String,
    val name: String,
    val platform: A11yPlatform = A11yPlatform.ANDROID,
    val steps: List<MacroStep> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
) {
    val hasRisk: Boolean get() = steps.any { A11yRiskGuard.classify(it.riskText()) != A11yRisk.NONE }
}

class UniversalMacroRecorder {
    @Volatile
    var recording: Boolean = false
        private set

    private val buffer = ArrayList<MacroStep>()

    fun start() {
        buffer.clear()
        recording = true
    }

    fun cancel() {
        recording = false
        buffer.clear()
    }

    fun recordedCount(): Int = synchronized(this) { buffer.size }

    fun recordTap(label: String): Boolean = synchronized(this) {
        if (!recording) return false
        val anchor = label.trim()
        if (anchor.isBlank()) return false
        if (buffer.size >= MAX_STEPS) return false
        buffer.add(MacroStep(MacroStepKind.TAP, target = anchor.take(60)))
        true
    }

    fun recordInput(label: String, text: String, isPassword: Boolean = false): Boolean = synchronized(this) {
        if (!recording || isPassword) return false
        val anchor = label.trim()
        val content = text.trim()
        if (anchor.isBlank() || content.isBlank()) return false
        if (buffer.size >= MAX_STEPS) return false
        buffer.add(MacroStep(MacroStepKind.INPUT, target = anchor.take(60), value = content.take(200)))
        true
    }

    fun recordScroll(delta: Int): Boolean = synchronized(this) {
        if (!recording || buffer.size >= MAX_STEPS) return false
        buffer.add(MacroStep(MacroStepKind.SCROLL, value = delta.coerceIn(-10, 10).toString()))
        true
    }

    fun recordSwipe(x: Int, y: Int, endX: Int, endY: Int, durationMs: Long = 360L): Boolean = synchronized(this) {
        if (!recording || buffer.size >= MAX_STEPS) return false
        buffer.add(MacroStep(MacroStepKind.SWIPE, x = x, y = y, endX = endX, endY = endY, durationMs = durationMs.coerceIn(40L, 5000L)))
        true
    }

    fun recordKey(combo: String): Boolean = synchronized(this) {
        if (!recording || buffer.size >= MAX_STEPS) return false
        val parsed = UniversalKeyParser.parse(combo) ?: return false
        buffer.add(MacroStep(MacroStepKind.KEY, keyCombo = parsed.label()))
        true
    }

    fun recordWait(ms: Long): Boolean = synchronized(this) {
        if (!recording || buffer.size >= MAX_STEPS) return false
        buffer.add(MacroStep(MacroStepKind.WAIT, durationMs = ms.coerceIn(10L, 30_000L)))
        true
    }

    fun stop(name: String = "无障碍宏", platform: A11yPlatform = A11yPlatform.ANDROID): UniversalMacro? = synchronized(this) {
        recording = false
        if (buffer.isEmpty()) {
            buffer.clear()
            return null
        }
        val macro = UniversalMacro(
            id = "macro-${System.currentTimeMillis()}",
            name = name.ifBlank { "无障碍宏" },
            platform = platform,
            steps = buffer.toList()
        )
        buffer.clear()
        macro
    }

    companion object {
        const val MAX_STEPS = 80
    }
}

/** 开关控制引擎：单/多开关顺序扫描、循环高亮、触发当前项；纯状态机可单测。 */
class SwitchScanEngine(
    items: List<String>,
    val autoScanMs: Long = 1200L
) {
    private val scanItems = items.map { it.trim() }.filter { it.isNotBlank() }
    private var cursor = -1

    val size: Int get() = scanItems.size
    val currentIndex: Int get() = cursor
    val currentItem: String? get() = scanItems.getOrNull(cursor)
    val active: Boolean get() = scanItems.isNotEmpty()

    fun next(): String? {
        if (scanItems.isEmpty()) {
            cursor = -1
            return null
        }
        cursor = if (cursor < 0 || cursor >= scanItems.lastIndex) 0 else cursor + 1
        return scanItems[cursor]
    }

    fun trigger(): String? = currentItem

    fun select(index: Int): String? {
        if (index !in scanItems.indices) return null
        cursor = index
        return scanItems[cursor]
    }

    fun reset() {
        cursor = -1
    }
}
