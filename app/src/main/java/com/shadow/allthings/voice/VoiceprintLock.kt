package com.shadow.allthings.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 轻量端侧声纹锁：分帧能量 + 过零率构成 16 维特征，余弦相似度比对。
 *
 * 诚实标注：这不是安全级声纹（不做 i-vector / ECAPA 模型），
 * 只用于「区分是不是机主在说话」，阈值默认 0.90，误拒时可在设置里重新录入。
 */
object VoiceprintLock {

    private const val PREFS = "shadow_voiceprint"
    private const val KEY_TEMPLATE = "template"
    private const val KEY_ENROLLED_AT = "enrolled_at"

    fun features(pcm: ShortArray): FloatArray {
        if (pcm.size < 64) return FloatArray(0)
        val frames = 8
        val size = pcm.size / frames
        if (size <= 1) return FloatArray(0)
        val out = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val start = f * size
            val end = if (f == frames - 1) pcm.size else start + size
            var energy = 0.0
            var zc = 0
            for (i in start until end) {
                val v = pcm[i].toDouble() / 32768.0
                energy += v * v
                if (i > start && (pcm[i] >= 0) != (pcm[i - 1] >= 0)) zc++
            }
            val n = (end - start).coerceAtLeast(1)
            out[f * 2] = sqrt(energy / n).toFloat()
            out[f * 2 + 1] = zc.toFloat() / n
        }
        var norm = 0.0
        for (v in out) norm += v * v
        norm = sqrt(norm)
        if (norm > 1e-9) for (i in out.indices) out[i] = (out[i] / norm).toFloat()
        return out
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        if (na < 1e-9 || nb < 1e-9) return 0.0
        return dot / (sqrt(na) * sqrt(nb))
    }

    /** 录制一段 PCM（16kHz / 单声道 / 16bit）。需要 RECORD_AUDIO 权限。 */
    fun capture(millis: Int = 1600): ShortArray {
        // P2-33：时长钳制在 200..10_000ms，负值/超大值都不会崩
        val ms = millis.coerceIn(200, 10_000)
        val rate = 16000
        val min = AudioRecord.getMinBufferSize(
            rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(rate)
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VoiceprintLock") {
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) return@runCatching ShortArray(0)
            val total = rate * ms / 1000
            val buffer = ShortArray(total)
            var offset = 0
            try {
                recorder.startRecording()
                while (offset < total) {
                    val read = recorder.read(buffer, offset, total - offset)
                    if (read <= 0) break
                    offset += read
                }
                buffer.copyOf(offset)
            } finally {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VoiceprintLock") { recorder.stop() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VoiceprintLock") { recorder.release() }
            }
        }.getOrDefault(ShortArray(0))
    }

    /**
     * P2-33：录入声纹前先做人声能量校验。
     *
     * 静音（全零）向量归一化后可能是 NaN 或接近零的无效模板，一旦录入会让真人语音永久被拒；
     * 这里要求向量范数足够大、过零率非零、且有声段占比达标。
     */
    fun enroll(context: Context, pcm: ShortArray): Boolean {
        if (pcm.size < 64) return false
        if (!hasVoiceEnergy(pcm)) return false
        val vector = features(pcm)
        if (vector.isEmpty()) return false
        var norm = 0.0
        for (v in vector) {
            if (!v.isFinite()) return false
            norm += v.toDouble() * v
        }
        if (sqrt(norm) < 1e-3) return false
        val text = vector.joinToString(",")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TEMPLATE, text)
            .putLong(KEY_ENROLLED_AT, System.currentTimeMillis())
            .apply()
        return true
    }

    /** 是否包含真实人声能量（拒绝全零静音向量）。 */
    fun hasVoiceEnergy(pcm: ShortArray): Boolean {
        if (pcm.isEmpty()) return false
        var energy = 0.0
        var nonzero = 0
        for (s in pcm) {
            val v = s.toDouble() / 32768.0
            energy += v * v
            if (s != 0.toShort()) nonzero++
        }
        if (nonzero == 0) return false
        val rms = sqrt(energy / pcm.size)
        return rms > 0.002 && speechRatio(pcm) >= 0.01
    }

    fun enabled(context: Context): Boolean =
        !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TEMPLATE, null).isNullOrBlank()

    /** 返回相似度；未录入返回 -1。 */
    fun verify(context: Context, pcm: ShortArray): Double {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TEMPLATE, null) ?: return -1.0
        val template = saved.split(",").mapNotNull { it.toFloatOrNull() }.toFloatArray()
        val current = features(pcm)
        if (current.isEmpty()) return 0.0
        return cosine(template, current)
    }

    fun lastVerifiedAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("last_verified_at", 0L)

    fun markVerified(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("last_verified_at", System.currentTimeMillis()).apply()
    }

    fun speechRatio(pcm: ShortArray): Double {
        if (pcm.isEmpty()) return 0.0
        var loud = 0
        for (s in pcm) if (abs(s.toInt()) > 1200) loud++
        return loud.toDouble() / pcm.size
    }
}
