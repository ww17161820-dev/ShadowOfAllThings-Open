package com.shadow.allthings.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 端侧中文声学前端：16kHz 单声道 PCM → 预加重 / 分帧 / 汉明窗 / FFT / Mel 滤波 / DCT → MFCC。
 * 纯 Kotlin 实现，不依赖任何外部模型文件，JVM 单测与 Android 真机共用同一份算法。
 */
object ChineseSpeechDsp {

    const val SAMPLE_RATE = 16000
    const val FRAME_LEN = 400       // 25ms
    const val HOP = 160             // 10ms
    const val FFT_SIZE = 512
    const val MEL_BANDS = 26
    const val MFCC_COEFFS = 12      // 去掉 c0，保留 c1..c12

    private val hamming = FloatArray(FRAME_LEN) { i ->
        (0.54 - 0.46 * cos(2.0 * PI * i / (FRAME_LEN - 1))).toFloat()
    }

    private val melFilters: Array<FloatArray> by lazy { buildMelFilters() }

    private val dctMatrix: Array<FloatArray> by lazy {
        Array(MFCC_COEFFS + 1) { k ->
            FloatArray(MEL_BANDS) { n ->
                (cos(PI * k * (n + 0.5) / MEL_BANDS) * sqrt(2.0 / MEL_BANDS)).toFloat()
            }
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * kotlin.math.log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (Math.pow(10.0, mel / 2595.0) - 1.0)

    private fun buildMelFilters(): Array<FloatArray> {
        val lowMel = hzToMel(0.0)
        val highMel = hzToMel(SAMPLE_RATE / 2.0)
        val points = DoubleArray(MEL_BANDS + 2) { i ->
            melToHz(lowMel + (highMel - lowMel) * i / (MEL_BANDS + 1)) * FFT_SIZE / SAMPLE_RATE
        }
        return Array(MEL_BANDS) { m ->
            FloatArray(FFT_SIZE / 2 + 1) { bin ->
                val left = points[m]
                val center = points[m + 1]
                val right = points[m + 2]
                val v = when {
                    bin < left || bin > right -> 0.0
                    bin <= center -> (bin - left) / (center - left).coerceAtLeast(1e-9)
                    else -> (right - bin) / (right - center).coerceAtLeast(1e-9)
                }
                v.toFloat()
            }
        }
    }

    /** 计算一段 PCM 的 MFCC（帧 × 12），并做倒谱均值归一化以抵消声道差异。 */
    fun mfcc(pcm: ShortArray): Array<FloatArray> {
        if (pcm.size < FRAME_LEN) return emptyArray()
        val frames = ((pcm.size - FRAME_LEN) / HOP) + 1
        val out = Array(frames) { FloatArray(MFCC_COEFFS) }
        val re = FloatArray(FFT_SIZE)
        val im = FloatArray(FFT_SIZE)
        val pre = FloatArray(FRAME_LEN)
        for (f in 0 until frames) {
            val start = f * HOP
            var prev = 0f
            for (i in 0 until FRAME_LEN) {
                val x = pcm[start + i] / 32768f
                pre[i] = (x - 0.97f * prev) * hamming[i]
                prev = x
            }
            java.util.Arrays.fill(re, 0f)
            java.util.Arrays.fill(im, 0f)
            System.arraycopy(pre, 0, re, 0, FRAME_LEN)
            fft(re, im)
            val mel = FloatArray(MEL_BANDS)
            for (m in 0 until MEL_BANDS) {
                val filter = melFilters[m]
                var sum = 0f
                for (k in 1..FFT_SIZE / 2) {
                    val power = re[k] * re[k] + im[k] * im[k]
                    sum += power * filter[k]
                }
                mel[m] = log10((sum + 1e-10f).toDouble()).toFloat()
            }
            for (c in 1..MFCC_COEFFS) {
                val row = dctMatrix[c]
                var sum = 0f
                for (m in 0 until MEL_BANDS) sum += mel[m] * row[m]
                out[f][c - 1] = sum
            }
        }
        cmvn(out)
        return out
    }

    private fun cmvn(frames: Array<FloatArray>) {
        if (frames.isEmpty()) return
        val mean = FloatArray(MFCC_COEFFS)
        for (fr in frames) for (c in 0 until MFCC_COEFFS) mean[c] += fr[c]
        for (c in 0 until MFCC_COEFFS) mean[c] /= frames.size
        val variance = FloatArray(MFCC_COEFFS)
        for (fr in frames) for (c in 0 until MFCC_COEFFS) {
            val d = fr[c] - mean[c]
            variance[c] += d * d
        }
        for (c in 0 until MFCC_COEFFS) {
            variance[c] = sqrt(variance[c] / frames.size).coerceAtLeast(1e-3f)
            for (fr in frames) fr[c] = (fr[c] - mean[c]) / variance[c]
        }
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang).toFloat()
            val wi = kotlin.math.sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var curR = 1f
                var curI = 0f
                for (k in 0 until len / 2) {
                    val uR = re[i + k]
                    val uI = im[i + k]
                    val vR = re[i + k + len / 2] * curR - im[i + k + len / 2] * curI
                    val vI = re[i + k + len / 2] * curI + im[i + k + len / 2] * curR
                    re[i + k] = uR + vR
                    im[i + k] = uI + vI
                    re[i + k + len / 2] = uR - vR
                    im[i + k + len / 2] = uI - vI
                    val nextR = curR * wr - curI * wi
                    curI = curR * wi + curI * wr
                    curR = nextR
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** DTW 动态时间规整：L1 距离 + Sakoe-Chiba 约束，返回归一化路径代价（越小越像）。 */
    fun dtw(a: Array<FloatArray>, b: Array<FloatArray>): Float {
        if (a.isEmpty() || b.isEmpty()) return Float.MAX_VALUE
        val n = a.size
        val m = b.size
        val window = maxOf(12, kotlin.math.abs(n - m) + 8)
        val inf = 1e9f
        val prev = FloatArray(m + 1) { inf }
        val cur = FloatArray(m + 1) { inf }
        prev[0] = 0f
        for (i in 1..n) {
            java.util.Arrays.fill(cur, inf)
            val lo = maxOf(1, i - window)
            val hi = minOf(m, i + window)
            if (lo > 1) cur[lo - 1] = inf
            for (j in lo..hi) {
                val cost = frameCost(a[i - 1], b[j - 1])
                val best = minOf(prev[j], cur[j - 1], prev[j - 1])
                cur[j] = cost + best
            }
            System.arraycopy(cur, 0, prev, 0, m + 1)
        }
        return prev[m] / (n + m)
    }

    private fun frameCost(x: FloatArray, y: FloatArray): Float {
        var sum = 0f
        for (c in 0 until MFCC_COEFFS) {
            val d = x[c] - y[c]
            sum += if (d < 0f) -d else d
        }
        return sum / MFCC_COEFFS
    }

    fun rms(pcm: ShortArray, from: Int = 0, to: Int = pcm.size): Double {
        val n = (to - from).coerceAtLeast(1)
        var sum = 0.0
        for (i in from until to) {
            val v = pcm[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / n)
    }

    /** 去掉首尾静音，保留语音主体。 */
    fun trimSilence(pcm: ShortArray, thresholdRms: Double = 180.0): ShortArray {
        if (pcm.isEmpty()) return pcm
        var start = 0
        while (start + 320 <= pcm.size && rms(pcm, start, start + 320) < thresholdRms) start += 160
        var end = pcm.size
        while (end - 320 >= start && rms(pcm, end - 320, end) < thresholdRms) end -= 160
        if (end <= start + 800) return ShortArray(0)
        return pcm.copyOfRange(start, end)
    }
}
