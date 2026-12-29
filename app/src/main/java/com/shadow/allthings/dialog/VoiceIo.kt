package com.shadow.allthings.dialog

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.shadow.allthings.core.SettingsStore
import com.shadow.allthings.speech.NativeChineseTtsEngine
import com.shadow.allthings.speech.VoicePlaybackState
import java.util.Locale

/**
 * 双向实时语音：NativeChineseTtsEngine 负责系统多引擎扫描 + 媒体通道 + 内置拼音波形兜底；
 * 系统 SpeechRecognizer 与 NativeChineseAsrEngine 并轨听写，谁先给出可靠结果就采用谁。
 */
class VoiceIo(private val context: Context) {

    private var recognizer: SpeechRecognizer? = null
    private var barge: MechaVoice.BargeIn? = null
    private val main = Handler(Looper.getMainLooper())
    private val ttsEngine = NativeChineseTtsEngine(context)

    var onBargeIn: (() -> Unit)? = null

    @Volatile
    var isSpeaking: Boolean = false
        private set

    @Volatile
    var isListening: Boolean = false
        private set

    var onPartial: ((String) -> Unit)? = null
    var onFinal: ((String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    init {
        ttsEngine.onStart = {
            isSpeaking = true
            main.post { startBargeIn() }
        }
        ttsEngine.onDone = {
            isSpeaking = false
            stopBargeIn()
            VoicePlaybackState.end()
        }
        ttsEngine.onError = { message ->
            isSpeaking = false
            stopBargeIn()
            VoicePlaybackState.end()
            onError?.invoke(message)
        }
        ttsEngine.init()
    }

    fun ttsStatus(): String = ttsEngine.status()
    fun ttsEngineLabel(): String = ttsEngine.engineLabel

    fun speak(
        text: String,
        settings: SettingsStore,
        flush: Boolean = true,
        sceneHint: com.shadow.allthings.voice.VoiceScene? = null
    ) {
        if (!settings.voiceEnabled) return
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("voice_dialog")) return
        // v3.1.1 热更新：音量/语速/引擎选择每次播报实时读取，修改后 0 秒生效
        val live = com.shadow.allthings.debug.LiveRuntimeConfig.current()
        val baseRate = if (live.revision > 0L) live.ttsRate else settings.speechRate
        val plan = if (com.shadow.allthings.core.CapabilityGuard.isOn("voice_persona")) {
            com.shadow.allthings.voice.EmotionalVoiceEngine.plan(text, sceneHint, baseRate)
        } else null
        val styled = if (plan != null) {
            com.shadow.allthings.voice.EmotionalVoiceEngine.withPauses(plan.styledText, plan.scene)
        } else text
        val clean = styled.replace(Regex("[`#*_>]"), "").take(420)
        if (clean.isBlank()) return
        stopSpeaking()
        // 博士拟人韵律：沉稳节奏 + 问句上扬 + 长句呼吸停顿
        val prosody = com.shadow.allthings.voice.RealtimeHumanDialogEngine()
            .planProsody(clean, plan?.rate ?: baseRate)
        VoicePlaybackState.begin(prosody.text)
        ttsEngine.speak(
            prosody.styledText,
            flush,
            prosody.rate,
            prosody.pitch,
            live.ttsVolume,
            live.ttsEngine == "native"
        )
    }

    private fun startBargeIn() {
        if (barge?.isRunning == true) return
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return
        barge = MechaVoice.BargeIn {
            stopSpeaking()
            onBargeIn?.invoke()
        }.also { it.start() }
    }

    private fun stopBargeIn() {
        runCatching { barge?.stop() }
        barge = null
    }

    fun stopSpeaking() {
        stopBargeIn()
        ttsEngine.stop()
        VoicePlaybackState.end()
        isSpeaking = false
    }

    fun canRecognize(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    /** 必须在主线程调用。 */
    fun startListening() {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("voice_dialog")) {
            onError?.invoke("语音对话能力卡已关闭（CapabilityGuard: voice_dialog）")
            return
        }
        if (!canRecognize()) {
            onError?.invoke("系统语音服务不可用，已切换内置端侧中文识别引擎")
            return
        }
        stopSpeaking()
        main.post {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(listener)
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.SIMPLIFIED_CHINESE.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VoiceIo") {
                recognizer?.startListening(intent)
                isListening = true
            }.onFailure {
                isListening = false
                onError?.invoke("语音识别启动失败：${it.message}")
            }
        }
    }

    fun stopListening() {
        isListening = false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VoiceIo") { recognizer?.stopListening() }
    }

    fun cancelListening() {
        isListening = false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VoiceIo") { recognizer?.cancel() }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            isListening = false
        }

        override fun onError(error: Int) {
            isListening = false
            val message = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "录音出错"
                SpeechRecognizer.ERROR_CLIENT -> "识别客户端异常"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "缺少麦克风权限"
                SpeechRecognizer.ERROR_NETWORK -> "识别引擎需要网络"
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "识别网络超时"
                SpeechRecognizer.ERROR_NO_MATCH -> "没听清，再说一次"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "识别器忙"
                SpeechRecognizer.ERROR_SERVER -> "识别服务异常"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有检测到语音"
                else -> "语音识别错误($error)"
            }
            onError?.invoke(message)
        }

        override fun onResults(results: Bundle?) {
            isListening = false
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            if (text.isNotBlank()) onFinal?.invoke(text)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            if (text.isNotBlank()) onPartial?.invoke(text)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    companion object {
        private const val TAG = "ShadowVoice"
    }
}
