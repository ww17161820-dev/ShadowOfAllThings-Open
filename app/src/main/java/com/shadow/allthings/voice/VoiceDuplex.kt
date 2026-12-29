package com.shadow.allthings.voice

import kotlin.math.max

/**
 * 1.16.6 全双工语音打断内核（纯 Kotlin 可单测）。
 *
 * 20ms 一帧、连续 4 帧（80ms）确认人声开口，加读帧与回调开销后仍控制在 150ms 内；
 * 前 8 帧低能量自动校准环境底噪，避免嘈杂环境误打断 TTS。
 */
data class BargeInResult(
    val triggered: Boolean,
    val onsetMs: Long,
    val framesFed: Int,
    val thresholdUsed: Double
)

class BargeInDetector(
    private val baseThreshold: Double = 1100.0,
    val frameMs: Int = VoiceDuplex.FRAME_MS,
    val requiredFrames: Int = VoiceDuplex.REQUIRED_FRAMES,
    private val calibrateFrames: Int = 8
) {
    private var hot = 0
    private var noiseSum = 0.0
    private var noiseCount = 0

    fun reset() {
        hot = 0
        noiseSum = 0.0
        noiseCount = 0
    }

    /** 自适应门限：至少基础门限，底噪高时抬到 2.8 倍底噪。 */
    fun currentThreshold(): Double {
        val floor = if (noiseCount >= calibrateFrames && noiseCount > 0) noiseSum / noiseCount else 0.0
        return max(baseThreshold, floor * 2.8)
    }

    /** 喂入一帧短时 RMS；返回 true 表示连续人声帧达到确认数，应立即切断 TTS。 */
    fun feed(rms: Double): Boolean {
        val th = currentThreshold()
        if (rms > th) {
            hot++
            return hot >= requiredFrames.coerceAtLeast(1)
        }
        if (noiseCount < calibrateFrames) {
            noiseSum += rms.coerceAtLeast(0.0)
            noiseCount++
        }
        if (hot > 0) hot--
        return false
    }

    fun onsetLatencyMs(): Long = hot.toLong() * frameMs
}

object VoiceDuplex {
    const val TARGET_BARGE_IN_MS = 150L
    const val FRAME_MS = 20
    const val REQUIRED_FRAMES = 4

    /** 离线验证一段 RMS 帧序列的打断延迟，便于单测与日志核验。 */
    fun detect(frames: List<Double>, baseThreshold: Double = 1100.0): BargeInResult {
        val detector = BargeInDetector(baseThreshold)
        frames.forEachIndexed { i, rms ->
            if (detector.feed(rms)) {
                return BargeInResult(
                    triggered = true,
                    onsetMs = detector.onsetLatencyMs(),
                    framesFed = i + 1,
                    thresholdUsed = detector.currentThreshold()
                )
            }
        }
        return BargeInResult(false, 0L, frames.size, detector.currentThreshold())
    }

    fun isWithinTarget(onsetMs: Long): Boolean = onsetMs in 1L..TARGET_BARGE_IN_MS
}
