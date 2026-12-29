package com.shadow.allthings.embodiment

import kotlin.math.abs

data class VadConfig(
    val frameMs: Int = 20,
    val speechThresholdRms: Double = 650.0,
    val noiseMultiplier: Double = 2.8,
    val calibrationFrames: Int = 8,
    val silenceMs: Int = 500,
    val minSpeechMs: Int = 160,
    val bargeInThresholdRms: Double = 1400.0,
    val bargeInFrames: Int = 4,
    val echoWindowMs: Long = 3000L,
    val echoOverlapThreshold: Double = 0.6
) {
    val bargeInLatencyMs: Int get() = frameMs * bargeInFrames
}

enum class VadEvent { NONE, SPEECH_START, SPEECH_END }

/**
 * 纯原生零模型 VAD 端点检测：
 * · 20ms 帧能量 RMS + 自适应底噪校准；
 * · 连续静音 500ms 判定一句话结束；
 * · 通过过零率（ZCR）辅助过滤明显非语音的持续高频噪声。
 */
class VadEndpointDetector(val config: VadConfig = VadConfig()) {
    private var noiseFloor = 250.0
    private var calibrated = 0
    var inSpeech: Boolean = false
        private set
    private var speechStartedAt = 0L
    private var lastSpeechAt = 0L
    private var speechFrames = 0

    fun reset() {
        noiseFloor = 250.0
        calibrated = 0
        inSpeech = false
        speechStartedAt = 0L
        lastSpeechAt = 0L
        speechFrames = 0
    }

    fun threshold(): Double = maxOf(config.speechThresholdRms, noiseFloor * config.noiseMultiplier)

    fun process(rms: Double, zeroCrossingRate: Double, nowMs: Long): VadEvent {
        val energy = rms.coerceAtLeast(0.0)
        if (calibrated < config.calibrationFrames) {
            // 安静期更新底噪，防止开机瞬间环境声把底噪拉爆
            if (energy < threshold() || calibrated == 0) noiseFloor = noiseFloor * 0.7 + energy * 0.3
            calibrated++
            return VadEvent.NONE
        }
        // 极高过零率（>0.42）判定为尖锐非人声/风噪，按静音处理
        val speechLike = energy >= threshold() && zeroCrossingRate <= 0.42
        if (speechLike) {
            if (!inSpeech) {
                inSpeech = true
                speechStartedAt = nowMs
                speechFrames = 0
            }
            lastSpeechAt = nowMs
            speechFrames++
            return if (speechFrames == 1) VadEvent.SPEECH_START else VadEvent.NONE
        }
        if (inSpeech) {
            val silentMs = nowMs - lastSpeechAt
            if (silentMs >= config.silenceMs) {
                val speechMs = lastSpeechAt - speechStartedAt + config.frameMs
                inSpeech = false
                speechFrames = 0
                return if (speechMs >= config.minSpeechMs) VadEvent.SPEECH_END else {
                    // 太短的咔哒声不算一句话
                    inSpeech = false
                    VadEvent.NONE
                }
            }
        }
        return VadEvent.NONE
    }
}

/** 播报期间开口打断：4 帧 × 20ms = 80ms 判定，目标 <100ms。 */
class BargeInDetector(private val config: VadConfig = VadConfig()) {
    private var loudFrames = 0

    fun reset() {
        loudFrames = 0
    }

    fun feed(rms: Double, zeroCrossingRate: Double): Boolean {
        val speechLike = rms >= config.bargeInThresholdRms && zeroCrossingRate <= 0.42
        if (speechLike) {
            loudFrames++
            if (loudFrames >= config.bargeInFrames) {
                loudFrames = 0
                return true
            }
        } else {
            loudFrames = 0
        }
        return false
    }

    val latencyMs: Int get() = config.bargeInLatencyMs
}

class EchoSuppressor(private val config: VadConfig = VadConfig()) {
    private var lastSpoken: String = ""
    private var lastSpokenAt: Long = 0L

    fun noteSpoken(text: String, nowMs: Long) {
        lastSpoken = text.filter { it.isLetterOrDigit() }
        lastSpokenAt = nowMs
    }

    fun clear() {
        lastSpoken = ""
        lastSpokenAt = 0L
    }

    fun isEcho(transcript: String, nowMs: Long): Boolean {
        if (lastSpoken.isEmpty()) return false
        if (nowMs - lastSpokenAt > config.echoWindowMs) return false
        val a = transcript.filter { it.isLetterOrDigit() }
        if (a.isEmpty()) return false
        val overlap = a.count { it in lastSpoken }
        return overlap.toDouble() / a.length >= config.echoOverlapThreshold
    }
}

enum class VoiceLoopState { IDLE, LISTENING, USER_SPEAKING, PROCESSING, SPEAKING }
enum class VoiceEventType {
    SPEECH_START, END_OF_SPEECH, PARTIAL, FINAL, TTS_STARTED, TTS_STOPPED,
    LISTEN_RESUMED, BARGE_IN, IGNORED_ECHO
}

data class VoiceLoopEvent(
    val type: VoiceEventType,
    val text: String = "",
    val latencyMs: Int = 0,
    val at: Long = 0L
)

/**
 * 连续语音总状态机：
 * 监听 → 说话 → 500ms 静音断句 → 交给博士 → TTS 播报 → 播报中 80ms VAD 打断 → 自动恢复监听。
 * 纯状态机不直接持有 Android 音频设备，便于 JVM 精确测试延迟与回声。
 */
class NativeVoiceLoop(
    val config: VadConfig = VadConfig()
) {
    val vad = VadEndpointDetector(config)
    val bargeIn = BargeInDetector(config)
    val echo = EchoSuppressor(config)

    var state: VoiceLoopState = VoiceLoopState.IDLE
        private set
    var lastEvent: VoiceLoopEvent? = null
        private set
    private val events = ArrayList<VoiceLoopEvent>()

    fun history(): List<VoiceLoopEvent> = events.toList()

    fun start(): VoiceLoopEvent {
        state = VoiceLoopState.LISTENING
        vad.reset(); bargeIn.reset(); echo.clear()
        return emit(VoiceLoopEvent(VoiceEventType.LISTEN_RESUMED, at = now()))
    }

    fun stop(): VoiceLoopEvent {
        state = VoiceLoopState.IDLE
        vad.reset(); bargeIn.reset()
        return emit(VoiceLoopEvent(VoiceEventType.TTS_STOPPED, at = now()))
    }

    fun feedAudio(rms: Double, zeroCrossingRate: Double, nowMs: Long): VoiceLoopEvent? {
        if (state == VoiceLoopState.IDLE || state == VoiceLoopState.PROCESSING) return null
        if (state == VoiceLoopState.SPEAKING) {
            if (bargeIn.feed(rms, zeroCrossingRate)) {
                state = VoiceLoopState.LISTENING
                vad.reset()
                echo.clear()
                return emit(VoiceLoopEvent(VoiceEventType.BARGE_IN, "", bargeIn.latencyMs, nowMs))
            }
            return null
        }
        return when (vad.process(rms, zeroCrossingRate, nowMs)) {
            VadEvent.SPEECH_START -> {
                state = VoiceLoopState.USER_SPEAKING
                emit(VoiceLoopEvent(VoiceEventType.SPEECH_START, "", at = nowMs))
            }
            VadEvent.SPEECH_END -> {
                state = VoiceLoopState.PROCESSING
                emit(VoiceLoopEvent(VoiceEventType.END_OF_SPEECH, "", config.silenceMs, nowMs))
            }
            VadEvent.NONE -> null
        }
    }

    fun onSpeechPartial(text: String, nowMs: Long): VoiceLoopEvent? {
        if (text.isBlank()) return null
        val clean = text.trim()
        if (state == VoiceLoopState.SPEAKING) {
            if (echo.isEcho(clean, nowMs)) {
                return emit(VoiceLoopEvent(VoiceEventType.IGNORED_ECHO, clean, at = nowMs))
            }
            // 非回声人声立即打断播报（与 VAD 80ms 打断双保险）
            bargeIn.reset()
            echo.clear()
            vad.reset()
            state = VoiceLoopState.LISTENING
            return emit(VoiceLoopEvent(VoiceEventType.BARGE_IN, clean, 0, nowMs))
        }
        if (state == VoiceLoopState.IDLE) state = VoiceLoopState.LISTENING
        if (state == VoiceLoopState.PROCESSING) return null
        state = VoiceLoopState.USER_SPEAKING
        return emit(VoiceLoopEvent(VoiceEventType.PARTIAL, clean, at = nowMs))
    }

    fun onSpeechFinal(text: String, nowMs: Long): VoiceLoopEvent? {
        if (text.isBlank()) return null
        val clean = text.trim()
        if (state == VoiceLoopState.SPEAKING) {
            if (echo.isEcho(clean, nowMs)) {
                return emit(VoiceLoopEvent(VoiceEventType.IGNORED_ECHO, clean, at = nowMs))
            }
            state = VoiceLoopState.LISTENING
            bargeIn.reset(); echo.clear(); vad.reset()
            return emit(VoiceLoopEvent(VoiceEventType.BARGE_IN, clean, 0, nowMs))
        }
        state = VoiceLoopState.PROCESSING
        return emit(VoiceLoopEvent(VoiceEventType.FINAL, clean, at = nowMs))
    }

    fun onTtsStart(text: String, nowMs: Long): VoiceLoopEvent {
        state = VoiceLoopState.SPEAKING
        echo.noteSpoken(text, nowMs)
        bargeIn.reset()
        return emit(VoiceLoopEvent(VoiceEventType.TTS_STARTED, text, at = nowMs))
    }

    fun onTtsDone(nowMs: Long): VoiceLoopEvent {
        if (state == VoiceLoopState.SPEAKING) {
            state = VoiceLoopState.LISTENING
            vad.reset(); bargeIn.reset()
            return emit(VoiceLoopEvent(VoiceEventType.LISTEN_RESUMED, at = nowMs))
        }
        return emit(VoiceLoopEvent(VoiceEventType.TTS_STOPPED, at = nowMs))
    }

    private fun emit(event: VoiceLoopEvent): VoiceLoopEvent {
        lastEvent = event
        if (events.size > 200) events.removeAt(0)
        events.add(event)
        return event
    }

    private fun now(): Long = System.currentTimeMillis()
}
