package com.shadow.allthings.universal

data class CaptionLine(
    val text: String,
    val language: String = "zh",
    val isFinal: Boolean = false,
    val at: Long = System.currentTimeMillis()
)

data class SoundEvent(
    val kind: String,
    val label: String,
    val confidence: Float,
    val recognizedByModel: Boolean,
    val note: String = ""
)

data class CaptionSnapshot(
    val active: Boolean,
    val modelReady: Boolean,
    val state: A11yModuleState,
    val lines: List<CaptionLine>,
    val soundEvent: SoundEvent? = null,
    val note: String = ""
) {
    val text: String get() = lines.joinToString(" ") { it.text }
}

/**
 * 听觉无障碍内置管线：
 * · 启用本地声学增强时：接收自研 ASR/声音事件输出并实时上屏；
 * · 未启用时：如实降级为「本地基础字幕管线 + 响度异常提醒」，绝不假装已具备完整双语字幕/环境声识别。
 */
class UniversalCaptionEngine {

    @Volatile
    var active: Boolean = false
        private set

    @Volatile
    var modelReady: Boolean = false
        private set

    private val lines = ArrayList<CaptionLine>()

    @Volatile
    private var soundEvent: SoundEvent? = null

    @Volatile
    private var note: String = "字幕与声音事件引擎待命"

    fun start(offlineModelReady: Boolean): CaptionSnapshot {
        active = true
        modelReady = offlineModelReady
        note = if (offlineModelReady) {
            "本地声学字幕/声音事件增强已就绪"
        } else {
            "未启用本地声学识别增强：当前仅基础字幕管线与响度异常提醒，完整双语字幕与环境声识别需本地声学增强"
        }
        return snapshot()
    }

    fun stop(): CaptionSnapshot {
        active = false
        note = "字幕/声音事件引擎已停止"
        return snapshot()
    }

    fun state(): A11yModuleState = when {
        !modelReady -> A11yModuleState.NEEDS_MODEL
        active -> A11yModuleState.READY
        else -> A11yModuleState.READY
    }

    fun snapshot(): CaptionSnapshot = CaptionSnapshot(
        active = active,
        modelReady = modelReady,
        state = state(),
        lines = synchronized(this) { lines.toList() },
        soundEvent = soundEvent,
        note = note
    )

    fun acceptTranscript(text: String, language: String = "zh", isFinal: Boolean = false): CaptionSnapshot {
        if (!active) return snapshot()
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isBlank()) return snapshot()
        synchronized(this) {
            val last = lines.lastOrNull()
            if (last != null && last.language == language && !last.isFinal) {
                lines[lines.lastIndex] = last.copy(text = clean, isFinal = isFinal, at = System.currentTimeMillis())
            } else {
                lines.add(CaptionLine(clean.take(240), language, isFinal))
            }
            while (lines.size > 60) lines.removeAt(0)
        }
        return snapshot()
    }

    /**
     * 无模型时只做响度异常提醒；有模型时也标注由模型识别。
     * 这里不把基础响度硬说成门铃/婴儿哭等具体语义事件。
     */
    fun observeAudio(amplitudeDb: Double, peakHz: Double = 0.0): CaptionSnapshot {
        if (!active) return snapshot()
        if (amplitudeDb >= -12.0) {
            soundEvent = if (modelReady) {
                SoundEvent("loud_sound", "响度异常（本地声学通道）", 0.75f, true, "峰值 ${"%.1f".format(amplitudeDb)} dB")
            } else {
                SoundEvent("loud_sound", "突发大声（基础响度提醒）", 0.35f, false, "未加载本地声学增强包，仅响度阈值提醒，峰值 ${"%.1f".format(amplitudeDb)} dB")
            }
        }
        return snapshot()
    }

    fun pushSoundEvent(kind: String, label: String, confidence: Float): CaptionSnapshot {
        if (!active) return snapshot()
        val c = confidence.coerceIn(0f, 1f)
        soundEvent = SoundEvent(kind, label, c, modelReady, if (modelReady) "本地声学识别" else "未加载本地声学增强，结果需人工复核")
        return snapshot()
    }

    fun clear() {
        synchronized(this) { lines.clear() }
        soundEvent = null
    }
}
