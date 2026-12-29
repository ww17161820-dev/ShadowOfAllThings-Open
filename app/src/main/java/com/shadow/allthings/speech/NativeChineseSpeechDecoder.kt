package com.shadow.allthings.speech

import android.content.Context
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 端侧声学解码器：把 MFCC 声学特征与内置中文声学频谱字典（短语 + 410 个普通话音节）做 DTW 匹配。
 * 全部在本地计算，不访问网络、不读取任何外部文件。
 */
object NativeChineseSpeechDecoder {

    data class DecodeResult(
        val text: String,
        val confidence: Float,
        val pinyin: String,
        val mode: String
    )

    data class Template(
        val text: String,
        val syllables: List<String>,
        val features: Array<FloatArray>,
        val signature: FloatArray
    )

    @Volatile
    private var phraseTemplates: List<Template> = emptyList()

    @Volatile
    private var syllableTemplates: Map<String, Array<FloatArray>> = emptyMap()

    @Volatile
    private var built = false

    @Synchronized
    fun ensureBuilt(context: Context? = null): Boolean {
        if (built && phraseTemplates.isNotEmpty()) return true
        NativeChineseLexicon.ensureLoaded(context)
        val list = ArrayList<Template>()
        for ((phrase, syllables) in NativeChineseLexicon.phraseMap()) {
            // 同时保留声调无关模板与自然声调模板：
            // 前者适配不同说话人声调，后者贴近正常朗读/口语的基频轮廓。
            val pcmNeutral = NativeChineseTtsSynthesizer.templatePcmForPhrase(syllables)
            val featNeutral = ChineseSpeechDsp.mfcc(pcmNeutral)
            if (featNeutral.isNotEmpty()) {
                list.add(Template(phrase, syllables, featNeutral, signature(featNeutral)))
            }
            val pcmNatural = NativeChineseTtsSynthesizer.templatePcmForNaturalPhrase(syllables)
            val featNatural = ChineseSpeechDsp.mfcc(pcmNatural)
            if (featNatural.isNotEmpty()) {
                list.add(Template(phrase, syllables, featNatural, signature(featNatural)))
            }
        }
        phraseTemplates = list
        built = true
        return list.isNotEmpty()
    }

    /** 24 维帧统计签名：用于先粗筛候选短语，再进行精确 DTW。 */
    private fun signature(frames: Array<FloatArray>): FloatArray {
        if (frames.isEmpty()) return FloatArray(24)
        val dim = 12
        val mean = FloatArray(dim)
        for (f in frames) for (c in 0 until dim) mean[c] += f[c]
        for (c in 0 until dim) mean[c] /= frames.size
        val std = FloatArray(dim)
        for (f in frames) for (c in 0 until dim) {
            val d = f[c] - mean[c]
            std[c] += d * d
        }
        for (c in 0 until dim) std[c] = kotlin.math.sqrt(std[c] / frames.size)
        return mean + std
    }

    private fun signatureDistance(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) sum += kotlin.math.abs(a[i] - b[i])
        return sum / a.size
    }

    private fun shortlistPhraseTemplates(feat: Array<FloatArray>, limit: Int, partial: Boolean): List<Template> {
        val sig = signature(feat)
        val pool = phraseTemplates.filter { t ->
            if (t.features.size < 4) return@filter false
            if (partial) t.features.size <= feat.size * 3 else true
        }
        if (pool.size <= limit) return pool
        return pool.asSequence()
            .map { t ->
                val lenPenalty = kotlin.math.abs(t.features.size - feat.size).toFloat() / maxOf(t.features.size, feat.size)
                t to (signatureDistance(sig, t.signature) + lenPenalty * 0.35f)
            }
            .sortedBy { it.second }
            .take(limit)
            .map { it.first }
            .toList()
    }

    @Synchronized
    private fun ensureSyllableTemplates(context: Context? = null) {
        if (syllableTemplates.isNotEmpty()) return
        NativeChineseLexicon.ensureLoaded(context)
        val map = HashMap<String, Array<FloatArray>>()
        for (syl in NativeChineseLexicon.allBaseSyllables(context)) {
            val pcm = NativeChineseTtsSynthesizer.templatePcmForSyllable(syl)
            val feat = ChineseSpeechDsp.mfcc(pcm)
            if (feat.isNotEmpty()) map[syl] = feat
        }
        syllableTemplates = map
    }

    fun templateCount(): Int {
        ensureBuilt()
        return phraseTemplates.size
    }

    fun syllableCount(): Int {
        ensureSyllableTemplates()
        return syllableTemplates.size
    }

    fun decode(pcm: ShortArray, context: Context? = null): DecodeResult {
        if (!ensureBuilt(context)) {
            return DecodeResult("", 0f, "", "empty-dictionary")
        }
        val trimmed = ChineseSpeechDsp.trimSilence(pcm, 140.0)
        if (trimmed.size < 1600) return DecodeResult("", 0f, "", "too-short")
        val feat = ChineseSpeechDsp.mfcc(trimmed)
        if (feat.size < 4) return DecodeResult("", 0f, "", "too-short")

        var bestPhrase: Template? = null
        var bestDist = Float.MAX_VALUE
        for (t in shortlistPhraseTemplates(feat, 64, partial = false)) {
            if (abs(feat.size - t.features.size) > maxOf(50, maxOf(feat.size, t.features.size))) continue
            val d = ChineseSpeechDsp.dtw(feat, t.features)
            if (d < bestDist) {
                bestDist = d
                bestPhrase = t
            }
        }
        // 短句/指令优先走短语声学模板；距离越小越可信
        if (bestPhrase != null && bestDist <= PHRASE_ACCEPT) {
            val conf = (1f - bestDist / (PHRASE_ACCEPT * 1.25f)).coerceIn(0.35f, 0.99f)
            return DecodeResult(bestPhrase.text, conf, bestPhrase.syllables.joinToString(" "), "phrase")
        }

        // 自由口语：按音节切分 + 410 音节频谱字典解码，再映射常用汉字
        ensureSyllableTemplates(context)
        if (syllableTemplates.isEmpty()) return DecodeResult("", 0f, "", "no-syllable")
        val durationMs = trimmed.size * 1000 / ChineseSpeechDsp.SAMPLE_RATE
        val estimate = (durationMs / 235.0).roundToInt().coerceIn(1, 18)
        var bestScore = Float.MAX_VALUE
        var bestPinyin: List<String> = emptyList()
        for (count in (estimate - 1).coerceAtLeast(1)..(estimate + 1).coerceAtMost(18)) {
            val pinyin = ArrayList<String>(count)
            var total = 0f
            for (k in 0 until count) {
                val start = feat.size * k / count
                val end = maxOf(start + 2, feat.size * (k + 1) / count)
                if (end > feat.size) break
                val chunk = feat.copyOfRange(start, end)
                var bestSyl = ""
                var bestSylDist = Float.MAX_VALUE
                for ((syl, tmpl) in syllableTemplates) {
                    val d = ChineseSpeechDsp.dtw(chunk, tmpl)
                    if (d < bestSylDist) {
                        bestSylDist = d
                        bestSyl = syl
                    }
                }
                if (bestSyl.isBlank()) break
                pinyin.add(bestSyl)
                total += bestSylDist
            }
            val avg = if (pinyin.isEmpty()) Float.MAX_VALUE else total / pinyin.size
            if (avg < bestScore) {
                bestScore = avg
                bestPinyin = pinyin
            }
        }
        if (bestPinyin.isEmpty() || bestScore > SYLLABLE_ACCEPT) {
            return DecodeResult("", 0f, bestPinyin.joinToString(" "), "reject")
        }
        val text = NativeChineseLexicon.composeFromPinyin(bestPinyin, context)
        if (text.isBlank()) return DecodeResult("", 0f, bestPinyin.joinToString(" "), "reject")
        val conf = (1f - bestScore / (SYLLABLE_ACCEPT * 1.3f)).coerceIn(0.2f, 0.8f)
        return DecodeResult(text, conf, bestPinyin.joinToString(" "), "syllable")
    }

    /** 仅做短语级快速匹配，用于说话过程中的实时部分结果。 */
    fun decodePartial(pcm: ShortArray, context: Context? = null): DecodeResult {
        if (!ensureBuilt(context)) return DecodeResult("", 0f, "", "empty-dictionary")
        val trimmed = ChineseSpeechDsp.trimSilence(pcm, 140.0)
        if (trimmed.size < 2400) return DecodeResult("", 0f, "", "too-short")
        val feat = ChineseSpeechDsp.mfcc(trimmed)
        if (feat.size < 5) return DecodeResult("", 0f, "", "too-short")
        var best: Template? = null
        var bestDist = Float.MAX_VALUE
        for (t in shortlistPhraseTemplates(feat, 48, partial = true)) {
            // 部分结果允许模板比当前音频更长（前缀匹配），只限制过短模板
            if (t.features.size < 4) continue
            if (t.features.size > feat.size * 3) continue
            val d = ChineseSpeechDsp.dtw(feat, t.features)
            if (d < bestDist) {
                bestDist = d
                best = t
            }
        }
        if (best == null || bestDist > PHRASE_ACCEPT * 1.35f) return DecodeResult("", 0f, "", "reject")
        val conf = (1f - bestDist / (PHRASE_ACCEPT * 1.6f)).coerceIn(0.2f, 0.85f)
        return DecodeResult(best.text, conf, best.syllables.joinToString(" "), "partial")
    }

    // 阈值通过端侧合成模板与真机录音校准；可在单测中固定验证。
    private const val PHRASE_ACCEPT = 1.65f
    private const val SYLLABLE_ACCEPT = 2.15f

    /** 供测试/诊断读取内部模板规模。 */
    fun diagnostics(): String {
        ensureBuilt()
        return "phraseTemplates=${phraseTemplates.size}, syllableTemplates=${syllableTemplates.size}"
    }
}
