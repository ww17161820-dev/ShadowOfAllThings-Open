package com.shadow.allthings.speech

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID

/**
 * 端侧中文语音合成引擎（NativeChineseTtsEngine）：
 * 1) 自动扫描 vivo / 讯飞 / 小爱 / 华为 / 小米 / Google / 系统全部 TTS 引擎并逐个探测中文支持；
 * 2) 统一使用 USAGE_MEDIA 媒体通道 + AudioFocus 申请播报；
 * 3) 若设备没有任何可用系统 TTS，自动切换到内置纯端侧中文拼音波形合成兜底，绝不哑巴。
 */
class NativeChineseTtsEngine(context: Context) {

    enum class Mode { INITIALIZING, SYSTEM_TTS, NATIVE_FALLBACK }

    @Volatile
    var mode: Mode = Mode.INITIALIZING
        private set

    @Volatile
    var engineLabel: String = "速度扫描语音引擎中…"
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var isSpeaking: Boolean = false
        private set

    var onStart: (() -> Unit)? = null
    var onDone: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private data class Pending(
        val text: String,
        val flush: Boolean,
        val rate: Float,
        val pitch: Float = 1f,
        val volume: Float = 1f,
        val preferNative: Boolean = false
    )

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audioManager by lazy { appContext.getSystemService(AudioManager::class.java) }
    private var tts: TextToSpeech? = null
    private var focusRequest: AudioFocusRequest? = null
    private var pending: Pending? = null
    private var candidates: List<String?> = emptyList()
    private var candidateIndex = 0
    private var initToken = 0
    private var initTimeout: Runnable? = null
    private var started = false
    private var fallbackThread: Thread? = null
    private var fallbackTrack: AudioTrack? = null
    private val fallbackLock = Object()
    private var fallbackGeneration = 0
    private var speakWatchdog: Runnable? = null

    private val mediaAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            stop()
        }
    }

    fun init() {
        synchronized(this) {
            if (started) return
            started = true
        }
        candidates = discoverEngines()
        main.post { tryNextEngine() }
    }

    fun status(): String = when (mode) {
        Mode.SYSTEM_TTS -> "系统 TTS 已就绪（$engineLabel，媒体通道）"
        Mode.NATIVE_FALLBACK -> "内置端侧中文拼音波形合成已就绪（$engineLabel，媒体通道）"
        Mode.INITIALIZING -> "正在扫描系统 TTS 引擎并准备内置音源…"
    }

    /** 立即发声；系统 TTS 失败时自动切换到内置拼音波形合成，保证一定有声音。 */
    fun speak(
        text: String,
        flush: Boolean = true,
        rate: Float = 1f,
        pitch: Float = 1f,
        volume: Float = 1f,
        preferNative: Boolean = false
    ) {
        val clean = sanitize(text)
        if (clean.isBlank()) return
        if (!started) init()
        VoicePlaybackState.begin(clean)
        val vol = volume.coerceIn(0f, 1f)
        when (mode) {
            Mode.SYSTEM_TTS -> if (preferNative) speakNativeFallback(clean, rate, pitch, vol)
                else speakSystemOrFallback(clean, flush, rate, pitch, vol)
            Mode.NATIVE_FALLBACK -> speakNativeFallback(clean, rate, pitch, vol)
            Mode.INITIALIZING -> pending = Pending(clean, flush, rate, pitch, vol, preferNative)
        }
    }

    fun stop() {
        runCatching { tts?.stop() }
        stopNativeFallback()
        main.removeCallbacksAndMessages(null)
        pending = null
        val was = isSpeaking
        isSpeaking = false
        VoicePlaybackState.end()
        abandonFocus()
        if (was) main.post { onDone?.invoke() }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun discoverEngines(): List<String?> {
        val out = LinkedHashSet<String?>()
        runCatching {
            val def = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.TTS_DEFAULT_SYNTH)
            if (!def.isNullOrBlank()) out.add(def)
        }
        runCatching {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            appContext.packageManager.queryIntentServices(intent, 0).forEach { ri ->
                ri.serviceInfo?.packageName?.takeIf { it.isNotBlank() }?.let { out.add(it) }
            }
        }
        // 国产 ROM 常见 TTS 包名补充（即使包可见性受限也能主动探测）
        listOf(
            "com.vivo.tts", "com.vivo.voiceassist", "com.vivo.ai.tts",
            "com.iflytek.speechcloud", "com.iflytek.tts", "com.iflytek.xiri",
            "com.xiaomi.mibrain.speech", "com.xiaomi.tts", "com.miui.tts",
            "com.huawei.tts", "com.hihonor.tts", "com.samsung.android.tts",
            "com.oppo.tts", "com.coloros.tts", "com.oplus.tts", "com.baidu.tts",
            "com.google.android.tts", "com.android.tts"
        ).forEach { out.add(it) }
        // 最后用系统默认入口兜底
        out.add(null)
        return out.toList()
    }

    private fun tryNextEngine() {
        if (mode == Mode.SYSTEM_TTS) return
        if (candidateIndex >= candidates.size) {
            activateFallback("没有探测到可用的中文系统 TTS 引擎")
            return
        }
        val pkg = candidates[candidateIndex++]
        val token = ++initToken
        val label = pkg ?: "系统默认 TTS"
        engineLabel = "探测 $label"
        runCatching { tts?.shutdown() }
        tts = null
        val callback = TextToSpeech.OnInitListener { status ->
            main.post { onEngineInit(token, pkg, status) }
        }
        val created = runCatching {
            if (pkg != null) TextToSpeech(appContext, callback, pkg)
            else TextToSpeech(appContext, callback)
        }.getOrNull()
        if (created == null) {
            tryNextEngine()
            return
        }
        tts = created
        val timeout = Runnable {
            if (initToken == token && mode != Mode.SYSTEM_TTS) {
                Log.w(TAG, "TTS 初始化超时：$label")
                runCatching { tts?.shutdown() }
                tts = null
                tryNextEngine()
            }
        }
        initTimeout = timeout
        main.postDelayed(timeout, 2400)
    }

    private fun onEngineInit(token: Int, pkg: String?, status: Int) {
        if (token != initToken || mode == Mode.SYSTEM_TTS) return
        initTimeout?.let { main.removeCallbacks(it) }
        initTimeout = null
        val engine = tts
        if (status != TextToSpeech.SUCCESS || engine == null) {
            runCatching { engine?.shutdown() }
            tts = null
            tryNextEngine()
            return
        }
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NativeChineseTtsEngine") {
            engine.setAudioAttributes(mediaAttrs)
            var lang = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                lang = engine.setLanguage(Locale.CHINA)
            }
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                lang = engine.setLanguage(Locale.CHINESE)
            }
            lang != TextToSpeech.LANG_MISSING_DATA && lang != TextToSpeech.LANG_NOT_SUPPORTED
        }.getOrDefault(false)
        if (!ok) {
            runCatching { engine.shutdown() }
            tts = null
            tryNextEngine()
            return
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (!isSpeaking) {
                    isSpeaking = true
                    main.post { onStart?.invoke() }
                }
            }

            override fun onDone(utteranceId: String?) {
                finishSpeaking()
            }

            @Deprecated("兼容旧版")
            override fun onError(utteranceId: String?) {
                finishSpeaking()
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                finishSpeaking()
            }
        })
        tts = engine
        mode = Mode.SYSTEM_TTS
        engineLabel = pkg ?: "系统默认 TTS 引擎"
        lastError = null
        Log.i(TAG, "已选用系统 TTS：$engineLabel（媒体通道）")
        pending?.let { p ->
            pending = null
            speakSystemOrFallback(p.text, p.flush, p.rate, p.pitch, p.volume)
        }
    }

    private fun activateFallback(reason: String) {
        mode = Mode.NATIVE_FALLBACK
        engineLabel = "内置端侧中文拼音波形合成"
        lastError = reason
        Log.w(TAG, "$reason；启用内置端侧中文拼音波形合成")
        pending?.let { p ->
            pending = null
            if (p.preferNative) speakNativeFallback(p.text, p.rate, p.pitch, p.volume)
            else speakSystemOrFallback(p.text, p.flush, p.rate, p.pitch, p.volume)
        }
    }

    private fun speakSystemOrFallback(
        text: String,
        flush: Boolean,
        rate: Float,
        pitch: Float = 1f,
        volume: Float = 1f
    ) {
        val engine = tts
        if (engine == null || mode != Mode.SYSTEM_TTS) {
            speakNativeFallback(text, rate, pitch, volume)
            return
        }
        stopNativeFallback()
        requestFocus()
        ensureAudibleMediaVolume()
        runCatching { engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f)) }
        runCatching { engine.setPitch(pitch.coerceIn(0.7f, 1.4f)) }
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f)) }
        val utteranceId = "native-tts-" + UUID.randomUUID()
        val result = runCatching {
            engine.speak(text, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, params, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) {
            Log.w(TAG, "系统 TTS speak 返回失败($result)，切换内置波形合成")
            speakNativeFallback(text, rate, pitch, volume)
            return
        }
        if (!isSpeaking) {
            isSpeaking = true
            onStart?.invoke()
        }
        speakWatchdog?.let { main.removeCallbacks(it) }
        val wd = Runnable {
            if (isSpeaking && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NativeChineseTtsEngine") {
                    engine.isSpeaking
                }.getOrDefault(false).not()) {
                Log.w(TAG, "系统 TTS 无回调，切换内置波形合成")
                runCatching { engine.stop() }
                isSpeaking = false
                speakNativeFallback(text, rate, pitch, volume)
            }
        }
        speakWatchdog = wd
        main.postDelayed(wd, 3600)
    }

    private fun speakNativeFallback(text: String, rate: Float, pitch: Float = 1f, volume: Float = 1f) {
        runCatching { tts?.stop() }
        ensureAudibleMediaVolume()
        requestFocus()
        val gen: Int
        synchronized(fallbackLock) {
            fallbackGeneration++
            gen = fallbackGeneration
            fallbackThread?.interrupt()
        }
        isSpeaking = true
        onStart?.invoke()
        val thread = Thread({
            var track: AudioTrack? = null
            try {
                val basePcm = NativeChineseTtsSynthesizer.appendBreathing(
                    NativeChineseTtsSynthesizer.synthesize(text, rate, appContext, pitchScale = pitch),
                    beforeMs = 70, afterMs = 40
                )
                val vol = volume.coerceIn(0f, 1f)
                val pcm = if (vol >= 0.999f) basePcm else ShortArray(basePcm.size) { i ->
                    (basePcm[i] * vol).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                if (pcm.isEmpty()) {
                    main.post { if (gen == fallbackGeneration) finishSpeaking() }
                    return@Thread
                }
                val minBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)
                track = AudioTrack.Builder()
                    .setAudioAttributes(mediaAttrs)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                synchronized(fallbackLock) { fallbackTrack = track }
                track.play()
                var offset = 0
                val chunk = 2048
                while (offset < pcm.size) {
                    if (gen != fallbackGeneration || Thread.currentThread().isInterrupted) break
                    val n = minOf(chunk, pcm.size - offset)
                    val written = track.write(pcm, offset, n)
                    if (written <= 0) break
                    offset += written
                }
                // 等待最后缓冲区播放完（可被 stop 打断）
                val remainMs = ((pcm.size - offset) * 1000L / SAMPLE_RATE).coerceAtLeast(40L)
                var waited = 0L
                while (waited < remainMs + 90 && gen == fallbackGeneration && !Thread.currentThread().isInterrupted) {
                    Thread.sleep(30)
                    waited += 30
                }
                if (gen == fallbackGeneration) {
                    runCatching { track.stop() }
                    main.post { if (gen == fallbackGeneration) finishSpeaking() }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "内置波形合成播放失败", t)
                main.post {
                    if (gen == fallbackGeneration) {
                        lastError = "内置语音合成播放失败：${t.message}"
                        finishSpeaking()
                        onError?.invoke(lastError!!)
                    }
                }
            } finally {
                synchronized(fallbackLock) {
                    if (fallbackTrack === track) fallbackTrack = null
                }
                runCatching { track?.release() }
            }
        }, "native-tts-fallback").apply { isDaemon = true; start() }
        synchronized(fallbackLock) { fallbackThread = thread }
    }

    private fun stopNativeFallback() {
        synchronized(fallbackLock) {
            fallbackGeneration++
            fallbackThread?.interrupt()
            fallbackThread = null
        }
        val t = synchronized(fallbackLock) { fallbackTrack.also { fallbackTrack = null } }
        runCatching { t?.pause() }
        runCatching { t?.flush() }
        runCatching { t?.stop() }
        runCatching { t?.release() }
    }

    private fun finishSpeaking() {
        speakWatchdog?.let { main.removeCallbacks(it) }
        speakWatchdog = null
        val was = isSpeaking
        isSpeaking = false
        VoicePlaybackState.end()
        abandonFocus()
        if (was) onDone?.invoke()
    }

    private fun requestFocus() {
        val am = audioManager ?: return
        runCatching {
            abandonFocus()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(mediaAttrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        }
    }

    private fun abandonFocus() {
        val am = audioManager
        val req = focusRequest
        focusRequest = null
        if (am != null && req != null) runCatching { am.abandonAudioFocusRequest(req) }
    }

    private fun ensureAudibleMediaVolume() {
        val am = audioManager ?: return
        runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (max > 0 && cur <= 0) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, (max / 3).coerceAtLeast(1), 0)
            }
        }
    }

    private fun sanitize(text: String): String {
        val clean = text
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[`#*_>\\[\\](){}<>|]"), " ")
            .replace(Regex("https?://\\S+"), " 链接 ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return clean.take(420)
    }

    companion object {
        private const val TAG = "NativeChineseTts"
        private const val SAMPLE_RATE = 16000
    }
}
