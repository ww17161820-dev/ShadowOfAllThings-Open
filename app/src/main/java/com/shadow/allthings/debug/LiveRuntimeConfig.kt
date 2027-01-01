package com.shadow.allthings.debug

import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * v3.1.1 运行期热更新配置：全部参数可由手机本地或调试通道远程下发热补丁，
 * 写入后立即在内存生效并异步/同步落盘，重启自动恢复；不依赖任何外部模型或云端推理接口。
 */
data class RuntimeConfig(
    /** 语音听写灵敏度：越大越灵敏（阈值按灵敏度缩放）。 */
    val asrSensitivity: Float = 1.0f,
    /** 语音听写静音收句阈值（毫秒）。 */
    val asrSilenceMs: Int = 480,
    /** 播报期间插嘴打断的声学门限（RMS）。 */
    val bargeInThreshold: Double = 1100.0,
    /** 连续多少帧人声判定打断（每帧 20ms）。 */
    val bargeInFrames: Int = 4,
    /** 语音播报音量 0..1。 */
    val ttsVolume: Float = 1.0f,
    /** 语音播报语速 0.5..2.0。 */
    val ttsRate: Float = 1.0f,
    /** 语音引擎偏好：auto / native / system。 */
    val ttsEngine: String = "auto",
    /** 屏幕视觉抓帧频率 1..30 fps。 */
    val visionFps: Int = 5,
    /** 无障碍点按 X 偏移（像素，含拟人随机）。 */
    val a11yTapOffsetX: Int = 0,
    /** 无障碍点按 Y 偏移（像素）。 */
    val a11yTapOffsetY: Int = 0,
    /** 无障碍滑动 Y 偏移（像素）。 */
    val a11ySwipeOffsetY: Int = 0,
    /** 技能执行规则：单技能最大步骤数。 */
    val skillMaxSteps: Int = 12,
    /** 技能执行规则：是否强制校验技能卡签名。 */
    val skillStrictVerify: Boolean = true,
    /** 技能执行规则：失败自动学习是否启用。 */
    val skillAutoLearn: Boolean = true,
    /** 技能执行规则：步骤失败最大重试次数。 */
    val skillRetryCount: Int = 0,
    val revision: Long = 0L,
    val updatedAt: Long = 0L,
    val updatedBy: String = "default"
) {
    fun toMap(): Map<String, String> = linkedMapOf(
        "asr.sensitivity" to asrSensitivity.toString(),
        "asr.silenceMs" to asrSilenceMs.toString(),
        "voice.bargeInThreshold" to bargeInThreshold.toString(),
        "voice.bargeInFrames" to bargeInFrames.toString(),
        "tts.volume" to ttsVolume.toString(),
        "tts.rate" to ttsRate.toString(),
        "tts.engine" to ttsEngine,
        "vision.fps" to visionFps.toString(),
        "a11y.tapOffsetX" to a11yTapOffsetX.toString(),
        "a11y.tapOffsetY" to a11yTapOffsetY.toString(),
        "a11y.swipeOffsetY" to a11ySwipeOffsetY.toString(),
        "skill.maxSteps" to skillMaxSteps.toString(),
        "skill.strictVerify" to skillStrictVerify.toString(),
        "skill.autoLearn" to skillAutoLearn.toString(),
        "skill.retryCount" to skillRetryCount.toString(),
        "meta.revision" to revision.toString(),
        "meta.updatedAt" to updatedAt.toString(),
        "meta.updatedBy" to updatedBy
    )

    companion object {
        val KEY_TOTAL: List<String> = listOf(
            "asr.sensitivity", "asr.silenceMs", "voice.bargeInThreshold", "voice.bargeInFrames",
            "tts.volume", "tts.rate", "tts.engine", "vision.fps",
            "a11y.tapOffsetX", "a11y.tapOffsetY", "a11y.swipeOffsetY",
            "skill.maxSteps", "skill.strictVerify", "skill.autoLearn", "skill.retryCount"
        )
    }
}

data class ConfigPatchResult(
    val ok: Boolean,
    val applied: Map<String, String>,
    val rejected: List<String>,
    val config: RuntimeConfig,
    val note: String
)

/**
 * 热更新配置引擎：纯 JDK 原子落盘 + 监听通知，任意线程安全读写。
 */
class LiveRuntimeConfig(
    private val file: File? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private var state: RuntimeConfig = RuntimeConfig()
    private val listeners = CopyOnWriteArrayList<(RuntimeConfig) -> Unit>()

    init {
        if (file != null && file.isFile) load()
    }

    fun current(): RuntimeConfig = synchronized(lock) { state }

    fun addListener(listener: (RuntimeConfig) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (RuntimeConfig) -> Unit) {
        listeners.remove(listener)
    }

    fun load(): Boolean {
        val f = file ?: return false
        if (!f.isFile) return false
        return runCatching {
            val map = LinkedHashMap<String, String>()
            f.readLines(Charsets.UTF_8).forEach { raw ->
                val line = raw.trim()
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val idx = line.indexOf('=')
                if (idx > 0) map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
            val parsed = parse(map, state, clock(), "disk", bumpRevision = false)
            synchronized(lock) { state = parsed }
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun save(): Boolean {
        val f = file ?: return true
        val snap = current()
        return runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write("# shadow live runtime config v3.1.1\n".toByteArray(Charsets.UTF_8))
                snap.toMap().forEach { (k, v) -> out.write("$k=$v\n".toByteArray(Charsets.UTF_8)) }
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    /** 应用一组热补丁键值；非法值被拒绝并逐项说明，合法值立即生效并通知监听者。 */
    fun applyPatch(
        patch: Map<String, String>,
        source: String = "debug",
        now: Long = clock()
    ): ConfigPatchResult {
        if (patch.isEmpty()) {
            return ConfigPatchResult(false, emptyMap(), emptyList(), current(), "补丁为空")
        }
        val applied = LinkedHashMap<String, String>()
        val rejected = ArrayList<String>()
        val next: RuntimeConfig
        synchronized(lock) {
            val parsed = parse(patch, state, now, source, bumpRevision = false)
            // parse 会把未出现在 patch 的 rejection 信息放这里，这里再按字段比对计算 applied
            val before = state.toMap()
            val after = parsed.toMap()
            for (key in RuntimeConfig.KEY_TOTAL) {
                if (before[key] != after[key]) applied[key] = after[key].orEmpty()
            }
            if (applied.isEmpty()) {
                rejected.addAll(parseRejections(patch))
                return ConfigPatchResult(false, emptyMap(), rejected.distinct(), state, "没有可应用的有效参数")
            }
            next = parsed.copy(
                revision = state.revision + 1L,
                updatedAt = now,
                updatedBy = source.take(48).ifBlank { "debug" }
            )
            state = next
        }
        save()
        for (l in listeners) runCatching { l(next) }
        rejected.addAll(parseRejections(patch))
        return ConfigPatchResult(
            ok = true,
            applied = applied,
            rejected = rejected.distinct(),
            config = next,
            note = "已热更新 ${applied.size} 项（revision=${next.revision}）"
        )
    }

    fun reset(source: String = "reset", now: Long = clock()): ConfigPatchResult {
        val next = RuntimeConfig(
            revision = current().revision + 1L,
            updatedAt = now,
            updatedBy = source.take(48).ifBlank { "reset" }
        )
        synchronized(lock) { state = next }
        save()
        for (l in listeners) runCatching { l(next) }
        return ConfigPatchResult(true, next.toMap(), emptyList(), next, "已恢复默认配置")
    }

    private fun parseRejections(patch: Map<String, String>): List<String> {
        val out = ArrayList<String>()
        for ((rawKey, rawValue) in patch) {
            val key = canonicalKey(rawKey)
            val v = rawValue.trim()
            val ok = when (key) {
                "asr.sensitivity" -> v.toFloatOrNull()?.let { it in 0.2f..2.5f } == true
                "asr.silenceMs" -> v.toIntOrNull()?.let { it in 120..2000 } == true
                "voice.bargeInThreshold" -> v.toDoubleOrNull()?.let { it in 200.0..4000.0 } == true
                "voice.bargeInFrames" -> v.toIntOrNull()?.let { it in 2..20 } == true
                "tts.volume" -> v.toFloatOrNull()?.let { it in 0f..1f } == true
                "tts.rate" -> v.toFloatOrNull()?.let { it in 0.5f..2.0f } == true
                "tts.engine" -> v.lowercase() in setOf("auto", "native", "system")
                "vision.fps" -> v.toIntOrNull()?.let { it in 1..30 } == true
                "a11y.tapOffsetX", "a11y.tapOffsetY" -> v.toIntOrNull()?.let { it in -80..80 } == true
                "a11y.swipeOffsetY" -> v.toIntOrNull()?.let { it in -200..200 } == true
                "skill.maxSteps" -> v.toIntOrNull()?.let { it in 1..256 } == true
                "skill.strictVerify", "skill.autoLearn" -> v.lowercase() in setOf("true", "false", "1", "0", "yes", "no", "on", "off")
                "skill.retryCount" -> v.toIntOrNull()?.let { it in 0..3 } == true
                else -> false
            }
            if (!ok) out.add("${rawKey.trim()}=$v")
        }
        return out
    }

    private fun parse(
        map: Map<String, String>,
        base: RuntimeConfig,
        now: Long,
        source: String,
        bumpRevision: Boolean
    ): RuntimeConfig {
        var c = base
        for ((rawKey, rawValue) in map) {
            val key = canonicalKey(rawKey)
            val v = rawValue.trim()
            c = when (key) {
                "asr.sensitivity" -> v.toFloatOrNull()?.takeIf { it in 0.2f..2.5f }?.let { c.copy(asrSensitivity = it) } ?: c
                "asr.silenceMs" -> v.toIntOrNull()?.takeIf { it in 120..2000 }?.let { c.copy(asrSilenceMs = it) } ?: c
                "voice.bargeInThreshold" -> v.toDoubleOrNull()?.takeIf { it in 200.0..4000.0 }?.let { c.copy(bargeInThreshold = it) } ?: c
                "voice.bargeInFrames" -> v.toIntOrNull()?.takeIf { it in 2..20 }?.let { c.copy(bargeInFrames = it) } ?: c
                "tts.volume" -> v.toFloatOrNull()?.takeIf { it in 0f..1f }?.let { c.copy(ttsVolume = it) } ?: c
                "tts.rate" -> v.toFloatOrNull()?.takeIf { it in 0.5f..2.0f }?.let { c.copy(ttsRate = it) } ?: c
                "tts.engine" -> v.lowercase().takeIf { it in setOf("auto", "native", "system") }?.let { c.copy(ttsEngine = it) } ?: c
                "vision.fps" -> v.toIntOrNull()?.takeIf { it in 1..30 }?.let { c.copy(visionFps = it) } ?: c
                "a11y.tapOffsetX" -> v.toIntOrNull()?.takeIf { it in -80..80 }?.let { c.copy(a11yTapOffsetX = it) } ?: c
                "a11y.tapOffsetY" -> v.toIntOrNull()?.takeIf { it in -80..80 }?.let { c.copy(a11yTapOffsetY = it) } ?: c
                "a11y.swipeOffsetY" -> v.toIntOrNull()?.takeIf { it in -200..200 }?.let { c.copy(a11ySwipeOffsetY = it) } ?: c
                "skill.maxSteps" -> v.toIntOrNull()?.takeIf { it in 1..256 }?.let { c.copy(skillMaxSteps = it) } ?: c
                "skill.strictVerify" -> v.lowercase().takeIf { it in setOf("true", "false", "1", "0", "yes", "no", "on", "off") }
                    ?.let { c.copy(skillStrictVerify = it in setOf("true", "1", "yes", "on")) } ?: c
                "skill.autoLearn" -> v.lowercase().takeIf { it in setOf("true", "false", "1", "0", "yes", "no", "on", "off") }
                    ?.let { c.copy(skillAutoLearn = it in setOf("true", "1", "yes", "on")) } ?: c
                "skill.retryCount" -> v.toIntOrNull()?.takeIf { it in 0..3 }?.let { c.copy(skillRetryCount = it) } ?: c
                "meta.revision" -> v.toLongOrNull()?.let { c.copy(revision = it) } ?: c
                "meta.updatedAt" -> v.toLongOrNull()?.let { c.copy(updatedAt = it) } ?: c
                "meta.updatedBy" -> c.copy(updatedBy = v.take(48))
                else -> c
            }
        }
        return if (bumpRevision) c.copy(revision = base.revision + 1L, updatedAt = now, updatedBy = source) else c
    }

    private fun canonicalKey(raw: String): String {
        val k = raw.trim().lowercase().replace("_", "").replace("-", "").replace(".", "")
        return when (k) {
            "asrsensitivity", "voiceasrsensitivity", "listensensitivity" -> "asr.sensitivity"
            "asrsilencems", "silencems", "silenceinterruptms", "asrsilence" -> "asr.silenceMs"
            "bargeinthreshold", "voicebargeinthreshold", "silenceinterruptthreshold", "interruptthreshold" -> "voice.bargeInThreshold"
            "bargeinframes", "voicebargeinframes" -> "voice.bargeInFrames"
            "ttsvolume", "voicevolume", "speakervolume" -> "tts.volume"
            "ttsrate", "speechrate", "voicerate" -> "tts.rate"
            "ttsengine", "voiceengine", "speechengine" -> "tts.engine"
            "visionfps", "screenvisionfps", "capturefps", "framefps", "visionframefps" -> "vision.fps"
            "a11ytapoffsetx", "tapoffsetx", "clickoffsetx" -> "a11y.tapOffsetX"
            "a11ytapoffsety", "tapoffsety", "clickoffsety" -> "a11y.tapOffsetY"
            "a11yswipeoffsety", "swipeoffsety" -> "a11y.swipeOffsetY"
            "skillmaxsteps", "maxsteps" -> "skill.maxSteps"
            "skillstrictverify", "strictverify" -> "skill.strictVerify"
            "skillautolean", "skillautolearn", "autolearn" -> "skill.autoLearn"
            "skillretrycount", "retrycount" -> "skill.retryCount"
            "metarevision" -> "meta.revision"
            "metaupdatedat" -> "meta.updatedAt"
            "metaupdatedby" -> "meta.updatedBy"
            else -> raw.trim()
        }
    }

    companion object {
        @Volatile
        private var global: LiveRuntimeConfig = LiveRuntimeConfig()

        fun current(): RuntimeConfig = global.current()

        fun instance(): LiveRuntimeConfig = global

        fun install(instance: LiveRuntimeConfig) {
            global = instance
        }
    }
}
