package com.shadow.allthings.voice

import android.Manifest
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shadow.allthings.assistant.OmniAssistantHub
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.core.ShadowApp
import com.shadow.allthings.speech.NativeChineseAsrEngine
import com.shadow.allthings.speech.NativeChineseTtsEngine
import com.shadow.allthings.speech.VoicePlaybackState
import java.util.Locale

/**
 * 全双工免提服务：
 * - 听：NativeChineseAsrEngine 内置声学频谱字典端侧实时听写（主链路）+ 系统可用语音服务并轨（有则用，无则不依赖）；
 * - 想：识别文字实时回调主界面进入博士大脑主链路（onUserSpeech）；界面不在时回退 OmniAssistantHub；
 * - 说：NativeChineseTtsEngine 自动扫描全部系统 TTS 并以媒体通道播报，系统无 TTS 时切内置拼音波形合成兜底。
 * 无 Google 服务的国行 vivo 同样开箱即用，绝不静默失败。
 */
class HandsFreeService : Service() {

    /** 免提服务不依赖静态单例：首次使用时从 Hilt 入口取注入运行时。 */
    private val runtime by lazy { runtimeFrom(this) }

    private val handler = Handler(Looper.getMainLooper())
    private var asr: NativeChineseAsrEngine? = null
    private var tts: NativeChineseTtsEngine? = null
    private var systemRecognizer: SpeechRecognizer? = null
    private var audioManager: AudioManager? = null
    private var wantRun = false
    private var systemRestartRunnable: Runnable? = null
    @Volatile
    private var lastHandledText = ""
    @Volatile
    private var lastHandledAt = 0L
    private var systemErrorStreak = 0

    private val systemListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isNotBlank() && !VoicePlaybackState.speaking) onPartial?.invoke(text)
        }

        override fun onError(error: Int) {
            if (!wantRun) return
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                fail("麦克风权限不足，免提已停止")
                return
            }
            systemErrorStreak++
            // 系统识别失败不打断内置端侧引擎；仅做温和重试
            if (systemErrorStreak <= 3) scheduleSystemRestart(1600)
        }

        override fun onResults(results: Bundle?) {
            systemErrorStreak = 0
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isNotEmpty() && !VoicePlaybackState.speaking) handle(text, "系统识别")
            if (wantRun) scheduleSystemRestart(600)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        startForeground(NOTIFICATION_ID, buildNotification())
        audioManager = getSystemService(AudioManager::class.java)
        tts = NativeChineseTtsEngine(this).also { engine ->
            engine.init()
            engine.onDone = {
                if (wantRun && asr?.isListening != true) startNativeAsr()
            }
        }
        asr = NativeChineseAsrEngine(this).also { engine ->
            engine.onBargeIn = {
                runCatching { tts?.stop() }
                runCatching { runtime.voice.stopSpeaking() }
                runCatching { systemRecognizer?.cancel() }
            }
            engine.onPartial = { text ->
                if (wantRun && !VoicePlaybackState.speaking) onPartial?.invoke(text)
            }
            engine.onFinal = { text ->
                if (wantRun && !VoicePlaybackState.speaking && !isEcho(text)) {
                    handle(text, "内置端侧引擎")
                }
            }
            engine.onError = { err ->
                Log.w(TAG, "Native ASR error: $err")
                if (wantRun && asr?.isListening != true) {
                    handler.postDelayed({ if (wantRun) startNativeAsr() }, 900)
                }
            }
        }
        onState?.invoke(true, null)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        wantRun = true
        startListening()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        wantRun = false
        running = false
        onState?.invoke(false, null)
        systemRestartRunnable?.let { handler.removeCallbacks(it) }
        systemRestartRunnable = null
        runCatching { systemRecognizer?.stopListening() }
        runCatching { systemRecognizer?.destroy() }
        systemRecognizer = null
        runCatching { asr?.stopListening() }
        asr = null
        runCatching { tts?.shutdown() }
        tts = null
        runCatching { audioManager?.mode = AudioManager.MODE_NORMAL }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun startListening() {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("voice_dialog")) {
            fail("语音对话能力卡已关闭（CapabilityGuard: voice_dialog）")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            fail("麦克风权限不足，免提已停止")
            return
        }
        runCatching {
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
        }
        if (!startNativeAsr()) {
            // 内置引擎因硬件/权限失败时再退回系统识别；两者都不可用才明确报错
            if (!startSystemRecognizer()) {
                fail("内置端侧中文识别引擎启动失败：${asr?.lastError ?: "麦克风不可用"}")
            }
        } else {
            // 并轨调用系统可用语音服务（存在则同时听，无 Google 服务也不影响内置引擎）
            startSystemRecognizer()
        }
    }

    private fun startNativeAsr(): Boolean {
        val engine = asr ?: return false
        if (engine.isListening) return true
        return engine.startListening()
    }

    private fun startSystemRecognizer(): Boolean {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return false
        runCatching {
            if (systemRecognizer == null) {
                systemRecognizer = SpeechRecognizer.createSpeechRecognizer(this).also {
                    it.setRecognitionListener(systemListener)
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.SIMPLIFIED_CHINESE.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            systemRecognizer?.startListening(intent)
            return true
        }.onFailure {
            Log.w(TAG, "系统语音服务不可用：${it.message}")
        }
        return false
    }

    private fun scheduleSystemRestart(delayMs: Long) {
        if (!wantRun) return
        systemRestartRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (wantRun && !VoicePlaybackState.speaking) startSystemRecognizer()
        }
        systemRestartRunnable = r
        handler.postDelayed(r, delayMs)
    }

    private fun handle(text: String, source: String) {
        val now = System.currentTimeMillis()
        if (text.length < 1) return
        if (text == lastHandledText && now - lastHandledAt < 1200) return
        if (isEcho(text)) return
        lastHandledText = text
        lastHandledAt = now
        Log.i(TAG, "[$source] $text")
        // 优先直通主界面博士大脑：用户气泡实时入主聊天区、主链路生成回复并走媒体通道 TTS
        val uiHandler = onUserSpeech
        if (uiHandler != null) {
            onUserSpeech?.invoke(text)
            return
        }
        // 界面不在（后台服务）时回退本地助手中枢，仍会实时播报并记录
        Thread({
            val reply = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandsFreeService") {
                OmniAssistantHub.submit(text, OmniAssistantHub.Source.VOICE)
            }.getOrNull()
            val answer = reply?.text ?: "这句我还接不住"
            handler.post {
                onAssistantReply?.invoke(text, answer)
                tts?.speak(answer)
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandsFreeService") {
                runtime.memory.audit("免提对话", "「${text.take(30)}」→ ${answer.take(40)}")
            }
        }, "hands-free-brain").start()
    }

    private fun isEcho(text: String): Boolean {
        if (VoicePlaybackState.isRecentEcho(text)) return true
        val last = VoicePlaybackState.lastSpoken
        if (last.isEmpty()) return false
        val a = text.filter { it.isLetterOrDigit() }
        val b = last.filter { it.isLetterOrDigit() }
        if (a.isEmpty() || b.isEmpty()) return false
        val overlap = a.count { it in b }
        return overlap.toFloat() / a.length >= 0.55f
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandsFreeService") {
            runtime.memory.audit("免提监听", message)
        }
        onState?.invoke(false, message)
        stopSelf()
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, ShadowApp.CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("万物之影 · 免提监听中")
            .setContentText("端侧中文听写 + 语音播报已开启，直接说话即可")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    companion object {
        private const val TAG = "HandsFree"
        private const val NOTIFICATION_ID = 7311

        @Volatile
        var running: Boolean = false
            private set

        /** 识别出的用户文字 → 主界面博士大脑（实时入聊天区并生成回复）。 */
        @Volatile
        var onUserSpeech: ((String) -> Unit)? = null

        /** 识别过程实时部分文字 → 主界面输入框/状态提示。 */
        @Volatile
        var onPartial: ((String) -> Unit)? = null

        /** 无界面时的助手回复 → 聊天记录。 */
        @Volatile
        var onAssistantReply: ((user: String, reply: String) -> Unit)? = null

        /** 服务状态/失败原因回传 UI，避免“界面显示已开、实际没说话也没提示”。 */
        @Volatile
        var onState: ((running: Boolean, message: String?) -> Unit)? = null

        fun start(context: Context) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandsFreeService") {
                val intent = Intent(context, HandsFreeService::class.java)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandsFreeService") {
                context.stopService(Intent(context, HandsFreeService::class.java))
            }
        }
    }
}
