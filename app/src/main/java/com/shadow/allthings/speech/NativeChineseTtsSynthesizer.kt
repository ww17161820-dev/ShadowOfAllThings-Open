package com.shadow.allthings.speech

import android.content.Context
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * 纯端侧中文拼音波形合成器：汉字 → 内置拼音字典 → 声母/韵母 → 共振峰谐波叠加 → 16k PCM。
 * 不依赖系统 TTS、不依赖任何外部文件或网络；既作为系统 TTS 全部不可用时的兜底发声引擎，
 * 也用于生成 NativeChineseAsrEngine 的内置声学频谱字典模板。
 */
object NativeChineseTtsSynthesizer {

    const val SAMPLE_RATE = 16000

    data class Syllable(val initial: String, val final: String, val tone: Int)

    private val syllableCache = java.util.concurrent.ConcurrentHashMap<String, ShortArray>()

    private data class Formant(val f1: Double, val f2: Double, val f3: Double)

    private val vowelFormants = mapOf(
        'a' to Formant(800.0, 1200.0, 2600.0),
        'o' to Formant(500.0, 900.0, 2500.0),
        'e' to Formant(500.0, 1450.0, 2500.0),
        'i' to Formant(300.0, 2300.0, 3000.0),
        'u' to Formant(320.0, 780.0, 2400.0),
        'v' to Formant(300.0, 1900.0, 2550.0)
    )

    private val initialOrder = listOf("zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w")

    fun parseSyllable(pinyin: String): Syllable {
        var s = pinyin.lowercase().replace('ü', 'v').trim()
        val tone = if (s.isNotEmpty() && s.last().isDigit()) {
            val d = s.last().digitToInt()
            s = s.dropLast(1)
            if (d in 1..5) d else 5
        } else 5
        val initial = initialOrder.firstOrNull { s.startsWith(it) } ?: ""
        var fin = s.removePrefix(initial)
        // y/w 拼写还原为韵母
        fin = when (initial) {
            "y" -> when (fin) {
                "i", "in", "ing" -> fin
                "u" -> "v"; "ue" -> "ve"; "uan" -> "van"; "un" -> "vn"
                "a" -> "ia"; "e" -> "ie"; "ao" -> "iao"; "ou" -> "iou"
                "an" -> "ian"; "ang" -> "iang"; "ong" -> "iong"; "o" -> "io"
                else -> fin
            }
            "w" -> when (fin) {
                "u" -> "u"; "a" -> "ua"; "o" -> "uo"; "ai" -> "uai"
                "ei" -> "uei"; "an" -> "uan"; "en" -> "uen"; "ang" -> "uang"; "eng" -> "ong"
                else -> fin
            }
            else -> fin
        }
        // j/q/x 后 u 实为 ü
        if (initial in setOf("j", "q", "x") && fin.startsWith("u")) {
            fin = "v" + fin.drop(1)
        }
        return Syllable(initial, fin, tone)
    }

    /** 合成一个音节；toneOverride 可强制声调，用于构建与声调无关的声学模板。 */
    fun synthesizeSyllable(
        pinyin: String,
        rate: Float = 1f,
        toneOverride: Int? = null,
        pitchScale: Float = 1f
    ): ShortArray {
        val syl = parseSyllable(pinyin)
        val tone = toneOverride ?: syl.tone
        val r = rate.coerceIn(0.6f, 1.6f)
        val p = pitchScale.coerceIn(0.7f, 1.4f)
        val key = "${syl.initial}|${syl.final}|$tone|${(r * 100).toInt()}|${(p * 100).toInt()}"
        return syllableCache.getOrPut(key) { renderSyllable(syl, tone, r, p) }
    }

    private fun renderSyllable(syl: Syllable, tone: Int, r: Float, pitchScale: Float = 1f): ShortArray {
        val out = ArrayList<Short>(3600)
        appendInitial(out, syl.initial, r)
        val vowels = syl.final.filter { it in vowelFormants }
        val codas = syl.final.filter { it == 'n' || it == 'g' || it == 'm' }
        val vowelSeq = if (vowels.isEmpty()) listOf('e') else vowels.map { it }
        val baseMs = when (vowelSeq.size) {
            1 -> 148.0
            2 -> 104.0
            else -> 86.0
        } / r
        // 声母对韵母起点共振峰的协同发音偏移，减少逐字拼接的机械感
        val shift = when (syl.initial) {
            "b", "p", "m", "f" -> Triple(0.96, 0.64, 0.92)
            "d", "t", "n", "l" -> Triple(0.92, 1.12, 1.02)
            "g", "k", "h" -> Triple(0.94, 0.78, 0.94)
            "j", "q", "x" -> Triple(0.90, 1.34, 1.12)
            "zh", "ch", "sh", "r" -> Triple(0.93, 0.90, 0.97)
            "z", "c", "s" -> Triple(0.94, 1.18, 1.05)
            else -> Triple(1.0, 1.0, 1.0)
        }
        for ((idx, v) in vowelSeq.withIndex()) {
            val start = idx.toDouble() / vowelSeq.size
            val end = (idx + 1.0) / vowelSeq.size
            val f0a = toneAt(tone, start) * pitchScale
            val f0b = toneAt(tone, end) * pitchScale
            val amp = if (idx == 0) 0.64 else 0.5
            val target = vowelFormants[v]!!
            val f = if (idx == 0) {
                Formant(target.f1 * shift.first, target.f2 * shift.second, target.f3 * shift.third)
            } else {
                Formant(target.f1 * 0.98, target.f2 * 0.96, target.f3)
            }
            appendVowel(out, baseMs.toInt(), target, f0a, f0b, amp, f)
        }
        if (codas.isNotEmpty()) {
            val codaMs = (58.0 / r).toInt().coerceAtLeast(26)
            val f0 = toneAt(tone, 1.0) * pitchScale
            val nasal = if (codas.contains('g')) Formant(280.0, 1000.0, 2300.0) else Formant(300.0, 1450.0, 2500.0)
            appendVowel(out, codaMs, nasal, f0, f0 * 0.9, 0.3)
        }
        appendSilence(out, (30 / r).toInt())
        return out.toShortArray()
    }

    /** 文本 → 端侧拼音波形（支持中文、数字、标点停顿、英文按字母读音）。 */
    fun synthesize(
        text: String,
        rate: Float = 1f,
        context: Context? = null,
        maxMs: Int = 60_000,
        pitchScale: Float = 1f
    ): ShortArray {
        val cleaned = text.replace(Regex("[`#*_>\\[\\](){}<>]"), "").trim()
        if (cleaned.isEmpty()) return ShortArray(0)
        val tokens = NativeChineseLexicon.segment(cleaned, context)
        val out = ArrayList<Short>(minOf(maxMs * 16, 16000 * 8))
        val maxSamples = maxMs * 16
        for (tok in tokens) {
            if (out.size >= maxSamples) break
            if (tok.pauseMs > 0) {
                appendSilence(out, (tok.pauseMs / rate.coerceAtLeast(0.6f)).toInt().coerceAtLeast(20))
                continue
            }
            for (syl in tok.pinyin) {
                val pcm = synthesizeSyllable(syl, rate, pitchScale = pitchScale)
                for (s in pcm) {
                    out.add(s)
                    if (out.size >= maxSamples) break
                }
                if (out.size >= maxSamples) break
            }
        }
        return normalizePcm(out.toShortArray())
    }

    /** 自然句间呼吸停顿：在短语/句号处补短静音，降低机械连读感。 */
    fun appendBreathing(pcm: ShortArray, beforeMs: Int = 0, afterMs: Int = 0): ShortArray {
        if (pcm.isEmpty() || (beforeMs <= 0 && afterMs <= 0)) return pcm
        val pre = ArrayList<Short>()
        appendSilence(pre, beforeMs.coerceIn(0, 600))
        val post = ArrayList<Short>()
        appendSilence(post, afterMs.coerceIn(0, 600))
        val out = ShortArray(pre.size + pcm.size + post.size)
        for (i in pre.indices) out[i] = pre[i]
        System.arraycopy(pcm, 0, out, pre.size, pcm.size)
        for (i in post.indices) out[pre.size + pcm.size + i] = post[i]
        return out
    }

    /** 音量软归一：让所有回复保持稳定响度，同时预留峰值余量避免削波。 */
    private fun normalizePcm(pcm: ShortArray): ShortArray {
        if (pcm.isEmpty()) return pcm
        var sum = 0.0
        var peak = 0
        for (s in pcm) {
            val v = s.toInt()
            sum += v.toDouble() * v
            val a = kotlin.math.abs(v)
            if (a > peak) peak = a
        }
        val rms = kotlin.math.sqrt(sum / pcm.size)
        if (rms < 1.0) return pcm
        val target = 1800.0
        var gain = (target / rms).coerceIn(0.55, 2.4)
        if (peak * gain > 28000.0) gain = 28000.0 / peak
        if (kotlin.math.abs(gain - 1.0) < 0.03) return pcm
        return ShortArray(pcm.size) { i ->
            (pcm[i] * gain).toInt().coerceIn(-32767, 32767).toShort()
        }
    }

    private fun toneAt(tone: Int, t: Double): Double = when (tone) {
        1 -> 210.0
        2 -> 170.0 + 80.0 * t
        3 -> 190.0 - 45.0 * sin(PI * t) + 15.0 * t
        4 -> 255.0 - 90.0 * t
        else -> 185.0
    }

    private fun appendInitial(out: MutableList<Short>, initial: String, rate: Float) {
        when (initial) {
            "" -> {}
            "b", "d", "g" -> {
                appendSilence(out, (14 / rate).toInt())
                appendNoise(out, (22 / rate).toInt(), when (initial) { "b" -> 900.0; "d" -> 2800.0; else -> 1900.0 }, 0.32)
            }
            "p", "t", "k" -> {
                appendNoise(out, (65 / rate).toInt(), when (initial) { "p" -> 1000.0; "t" -> 3200.0; else -> 2000.0 }, 0.4)
            }
            "m", "n" -> {
                val f = if (initial == "m") Formant(280.0, 900.0, 2300.0) else Formant(300.0, 1500.0, 2500.0)
                appendVowel(out, (55 / rate).toInt(), f, 190.0, 180.0, 0.22)
            }
            "l", "r" -> appendVowel(out, (48 / rate).toInt(), vowelFormants['e']!!, 190.0, 190.0, 0.26)
            "f" -> appendNoise(out, (75 / rate).toInt(), 4200.0, 0.28)
            "h" -> appendNoise(out, (75 / rate).toInt(), 1500.0, 0.25)
            "j", "q", "x", "z", "c", "s", "zh", "ch", "sh" -> {
                val center = when (initial) {
                    "x", "sh" -> 3800.0
                    "s" -> 5600.0
                    "q", "ch" -> 3100.0
                    "j", "zh" -> 2400.0
                    "c" -> 4600.0
                    else -> 3600.0
                }
                val dur = if (initial in setOf("j", "q", "x", "zh", "ch", "sh")) 70 else 85
                appendNoise(out, (dur / rate).toInt(), center, 0.33)
            }
            "y" -> appendVowel(out, (42 / rate).toInt(), vowelFormants['i']!!, 200.0, 200.0, 0.3)
            "w" -> appendVowel(out, (42 / rate).toInt(), vowelFormants['u']!!, 190.0, 190.0, 0.3)
        }
    }

    private fun appendVowel(
        out: MutableList<Short>,
        ms: Int,
        target: Formant,
        f0Start: Double,
        f0End: Double,
        amp: Double,
        start: Formant = target
    ) {
        val n = (ms * SAMPLE_RATE / 1000).coerceAtLeast(20)
        var phase = 0.0
        var seed = (ms * 31 + target.f1.toInt() * 131 + target.f2.toInt()).toLong() or 1L
        val fade = (n * 0.12).toInt().coerceAtLeast(8)
        val bw = 105.0
        val harmonics = 26
        for (i in 0 until n) {
            val t = i.toDouble() / (n - 1).coerceAtLeast(1)
            // 前 24% 做共振峰过渡，模拟声母到韵母的协同发音
            val kt = (t / 0.24).coerceIn(0.0, 1.0)
            val f1 = start.f1 + (target.f1 - start.f1) * kt
            val f2 = start.f2 + (target.f2 - start.f2) * kt
            val f3 = start.f3 + (target.f3 - start.f3) * kt
            val f0Base = f0Start + (f0End - f0Start) * t
            val f0 = f0Base * (1.0 + 0.006 * sin(2.0 * PI * 5.4 * t))
            phase += 2.0 * PI * f0 / SAMPLE_RATE
            var s = 0.0
            for (k in 1..harmonics) {
                val fk = f0 * k
                val a1 = 1.0 / (1.0 + ((fk - f1) / bw).pow(2))
                val a2 = 0.62 / (1.0 + ((fk - f2) / (bw * 1.3)).pow(2))
                val a3 = 0.34 / (1.0 + ((fk - f3) / (bw * 1.6)).pow(2))
                s += (a1 + a2 + a3) * sin(k * phase) / (1.0 + 0.04 * k)
            }
            s = s / 3.1
            // 轻微气声，避免纯谐波叠加过于尖锐
            seed = seed * 1664525L + 1013904223L
            val noise = (((seed ushr 16) and 0x7fff) / 32768.0 - 0.5) * 0.035
            s += noise
            val env = when {
                i < fade -> i.toDouble() / fade
                i > n - fade -> (n - i).toDouble() / fade
                else -> 1.0
            }
            val sample = (s * amp * env * 0.85 * 32767.0)
            out.add(sample.coerceIn(-32767.0, 32767.0).toInt().toShort())
        }
    }

    private fun appendNoise(out: MutableList<Short>, ms: Int, centerHz: Double, amp: Double) {
        val n = (ms * SAMPLE_RATE / 1000).coerceAtLeast(10)
        val rnd = Random(0x5EED + ms + centerHz.toInt())
        var lp = 0.0
        var bp = 0.0
        val w = (2.0 * PI * centerHz / SAMPLE_RATE).coerceIn(0.05, 2.8)
        val alpha = sin(w) / 1.8
        val a0 = 1.0 + alpha
        val b0 = alpha / a0
        val b2 = -alpha / a0
        val a1 = -2.0 * cos(w) / a0
        val a2 = (1.0 - alpha) / a0
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        val fade = 5
        for (i in 0 until n) {
            val x = rnd.nextDouble(-1.0, 1.0)
            val y = b0 * x + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            lp += 0.2 * (x - lp)
            bp = y * 0.7 + lp * 0.3
            val env = when {
                i < fade -> i.toDouble() / fade
                i > n - fade -> (n - i).toDouble() / fade
                else -> 1.0
            }
            val sample = bp * amp * env * 32767.0
            out.add(sample.coerceIn(-32767.0, 32767.0).toInt().toShort())
        }
    }

    private fun appendSilence(out: MutableList<Short>, ms: Int) {
        val n = (ms.coerceAtLeast(0) * SAMPLE_RATE / 1000)
        repeat(n.coerceAtMost(48000)) { out.add(0) }
    }

    /** 计算内置声学模板时使用：强制一声调，规避不同说话人声调差异。 */
    fun templatePcmForSyllable(baseSyllable: String): ShortArray =
        synthesizeSyllable(baseSyllable, rate = 1f, toneOverride = 1)

    fun templatePcmForPhrase(syllables: List<String>): ShortArray =
        buildPhrasePcm(syllables, toneOverride = 1)

    /** 自然声调短语模板：贴近正常朗读与口语的声调轮廓。 */
    fun templatePcmForNaturalPhrase(syllables: List<String>): ShortArray =
        buildPhrasePcm(syllables, toneOverride = null)

    private fun buildPhrasePcm(syllables: List<String>, toneOverride: Int?): ShortArray {
        val out = ArrayList<Short>(8000)
        for (s in syllables) {
            val pcm = synthesizeSyllable(s, rate = 1f, toneOverride = toneOverride)
            for (v in pcm) out.add(v)
        }
        return normalizePcm(out.toShortArray())
    }
}
