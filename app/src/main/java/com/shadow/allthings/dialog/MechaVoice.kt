package com.shadow.allthings.dialog

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 机械声带：给系统 TTS 加一层低频共振，做出"低沉、干净"的机甲质感；
 * 同时提供能量型 VAD，用于播报时随时开口打断（半双工插嘴）。
 *
 * 说明：这不是神经网络 VAD，是短时能量 + 过零率的门限检测，
 * 好处是零依赖、零模型、CPU 占用极低；坏处是嘈杂环境下可能误触发。
 */
object MechaVoice {

    private const val TAG = "MechaVoice"

    /**
     * 低频搁架滤波（biquad low-shelf）：把 250Hz 以下抬 3–5dB，2kHz 以上略压，
     * 听感就从"手机喇叭念稿"变成"胸腔共振"。
     */
    fun lowShelf(input: ShortArray, sampleRate: Int = 22050, gainDb: Float = 4.5f, freq: Float = 240f): ShortArray {
        if (input.isEmpty()) return input
        val a = Math.pow(10.0, gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sampleRate
        val cosw = cos(w0)
        val sinw = sin(w0)
        val alpha = sinw / 2.0 * sqrt(2.0)
        val beta = 2.0 * sqrt(a) * alpha

        val b0 = a * ((a + 1) - (a - 1) * cosw + beta)
        val b1 = 2 * a * ((a - 1) - (a + 1) * cosw)
        val b2 = a * ((a + 1) - (a - 1) * cosw - beta)
        val a0 = (a + 1) + (a - 1) * cosw + beta
        val a1 = -2 * ((a - 1) + (a + 1) * cosw)
        val a2 = (a + 1) + (a - 1) * cosw - beta

        val nb0 = b0 / a0
        val nb1 = b1 / a0
        val nb2 = b2 / a0
        val na1 = a1 / a0
        val na2 = a2 / a0

        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        val out = ShortArray(input.size)
        for (i in input.indices) {
            val x = input[i] / 32768.0
            val y = nb0 * x + nb1 * x1 + nb2 * x2 - na1 * y1 - na2 * y2
            x2 = x1; x1 = x
            y2 = y1; y1 = y
            // 软限幅，避免低频提升后削顶爆音
            val shaped = (y / (1.0 + abs(y))).coerceIn(-1.0, 1.0)
            out[i] = (shaped * 30000).toInt().toShort()
        }
        return out
    }

    /**
     * 开口即打断（1.16.6 全双工极速版）：20ms 帧、连续 4 帧（80ms）确认人声开口，
     * 加读帧/回调开销仍 <150ms；前 8 帧自动校准环境底噪。
     * 调用方负责申请 RECORD_AUDIO；未授权时 start() 直接返回 false。
     */
    class BargeIn(
        private val threshold: Double = 1100.0,
        private val onSpeech: () -> Unit
    ) {
        private var record: AudioRecord? = null
        private var thread: Thread? = null

        @Volatile
        private var running = false

        /** 最近一次实测确认延迟（毫秒），供日志/真机验收查看。 */
        @Volatile
        var lastOnsetMs: Long = 0L
            private set

        val isRunning: Boolean get() = running

        @SuppressLint("MissingPermission")
        fun start(): Boolean {
            if (running) return true
            val min = AudioRecord.getMinBufferSize(
                16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            val recorder = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MechaVoice") {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    16_000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, 6400)
                )
            }.onFailure { Log.w(TAG, "VAD 录音器创建失败", it) }.getOrNull() ?: return false
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return false
            }
            record = recorder
            running = true
            lastOnsetMs = 0L
            thread = Thread({
                // 16kHz 下 320 采样 = 20ms，配合 4 帧确认理论 80ms，远低于 150ms 目标
                val frame = ShortArray(320)
                val detector = com.shadow.allthings.voice.BargeInDetector(threshold)
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MechaVoice") { recorder.startRecording() }
                while (running) {
                    val read = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MechaVoice") { recorder.read(frame, 0, frame.size) }.getOrDefault(0)
                    if (read <= 0) continue
                    var sum = 0.0
                    for (i in 0 until read) {
                        val v = frame[i].toDouble()
                        sum += v * v
                    }
                    val rms = sqrt(sum / read)
                    if (detector.feed(rms)) {
                        lastOnsetMs = detector.onsetLatencyMs()
                        detector.reset()
                        running = false
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MechaVoice") { onSpeech() }
                    }
                }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MechaVoice") { recorder.stop() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MechaVoice") { recorder.release() }
            }, "shadow-bargein").apply { isDaemon = true; start() }
            return true
        }

        fun stop() {
            running = false
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MechaVoice") { thread?.interrupt() }
            thread = null
            record = null
        }
    }
}
