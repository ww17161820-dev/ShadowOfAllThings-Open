package com.shadow.allthings.voice

import android.os.Handler
import android.os.Looper
import com.shadow.allthings.core.SettingsStore
import com.shadow.allthings.dialog.VoiceIo
import com.shadow.allthings.diagnostics.ErrorCenter

/**
 * 语音入口装配器：把 `VoiceStreamCoordinator` + `VoiceTurnGate` + `SessionTurnCoordinator`
 * 真正接到 `VoiceIo` 上，而不是只在 `ShadowApp` 的契约自检里 new 一个丢掉。
 *
 * 对标开源里已在手机上跑通的丝滑语音：
 * · MobileClaw `VoiceInput`/`TextToSpeech`：部分结果先上屏、AudioFocus、队列 flush；
 * · PalmClaw `SessionTurnCoordinator`：同会话互斥 + 全局有界并发；
 * · Operit 语音唤醒触发 + 并行会话；ARTEMIS 反应式首句先出声。
 *
 * 关键取舍：播报队列由 Coordinator 自己持有，Bridge 只做命令分发；
 * 不在播报期间反复 acquire 会话，避免语音长期占住互斥回合把自动化闭环饿死。
 */
object VoiceStreamBridge {

    /** 延迟取主线程 Handler：JVM 单测 / 无 Looper 环境不抛 "not mocked"，命令分发降级为同步。 */
    private val main: Handler? by lazy {
        ErrorCenter.runCatching("VoiceStreamBridge") { Handler(Looper.getMainLooper()) }.getOrNull()
    }
    val gate = VoiceTurnGate()

    private var voice: VoiceIo? = null
    private var settings: SettingsStore? = null
    private var onPartialText: (String) -> Unit = {}
    private var onNotice: (String) -> Unit = {}

    /** 是否允许「恢复采集」命令真的启动识别，避免最终文本已入主链路后又抢听。 */
    @Volatile
    private var allowResume = false

    private val coordinator = VoiceStreamCoordinator(
        emit = { cmd -> dispatch(cmd) },
        turnGate = gate
    )

    /** 由 ShadowApp 在 VoiceIo 初始化后调用；只接部分结果与打断，最终文本仍由 ViewModel 处理。 */
    fun attach(
        voiceIo: VoiceIo,
        settingsStore: SettingsStore,
        onPartial: (String) -> Unit,
        onNotice: (String) -> Unit = {}
    ) {
        voice = voiceIo
        settings = settingsStore
        onPartialText = onPartial
        this.onNotice = onNotice
        voiceIo.onPartial = { text -> coordinator.onAsrPartial(text) }
        voiceIo.onBargeIn = { coordinator.onBargeIn() }
    }

    /** 开始一轮聆听：拿会话回合执行权，并清空上一轮残留队列。 */
    fun beginTurn(): TurnVerdict {
        allowResume = true
        coordinator.start()
        val v = gate.preempt(VoiceTurnSource.VOICE)
        if (!v.allowed) onNotice(v.recovery())
        return v
    }

    /** 用户最终文本入口：语音可抢占其他来源的回合，但不允许反向抢占语音。 */
    fun onUserFinal(text: String): TurnVerdict {
        allowResume = false
        val v = gate.preempt(VoiceTurnSource.VOICE)
        if (!v.allowed) onNotice(v.recovery())
        // 最终文本已上屏，清空部分结果展示
        return v
    }

    /**
     * 播报：把整段回答交给切句器，首句立刻出声、后续句排队，不等全文生成完。
     * 由 `ShadowViewModel.speakAsDigital` 真实调用，取代直接 `VoiceIo.speak`。
     */
    fun speak(text: String) {
        if (text.isBlank()) return
        coordinator.onBrainToken(text)
        coordinator.onBrainDone()
    }

    /** 一段播完：出队续播或交还会话回合；由播报结束回调驱动。 */
    fun notifyPlaybackDone() = coordinator.onPlaybackDone()

    /** 用户主动打断（外部入口，与 VoiceIo 内置 barge-in 双保险）。 */
    fun onBargeIn() = run { allowResume = true; coordinator.onBargeIn() }

    fun metrics(): String = coordinator.metrics() + " gateActive=${gate.activeCount()}"

    fun verify(): List<String> = coordinator.verify() + gate.verify()

    private fun dispatch(cmd: VoiceStreamCommand) {
        val v = voice ?: return
        val s = settings ?: return
        ErrorCenter.runCatching("VoiceStreamBridge") {
            when (cmd.action) {
                VoiceStreamAction.SHOW_PARTIAL -> onPartialText(cmd.text)
                VoiceStreamAction.SPEAK -> if (cmd.text.isNotBlank()) v.speak(cmd.text, s)
                VoiceStreamAction.ENQUEUE -> Unit // Coordinator 自己持队列，无需重复缓存
                VoiceStreamAction.STOP_PLAYBACK, VoiceStreamAction.CANCEL_QUEUE -> v.stopSpeaking()
                VoiceStreamAction.RESUME_LISTEN -> {
                    val resume = Runnable {
                        ErrorCenter.runCatching("VoiceStreamBridge") {
                            // 只在「确实需要恢复采集」且当前没在听/没在播时启动，避免与最终文本入口抢听
                            if (allowResume && !v.isListening && !v.isSpeaking) v.startListening()
                        }
                    }
                    val h = main
                    if (h != null) h.post(resume) else resume.run()
                }
                VoiceStreamAction.BEGIN_PLAYBACK, VoiceStreamAction.END_PLAYBACK,
                VoiceStreamAction.IGNORE_ECHO, VoiceStreamAction.BARGE_IN,
                VoiceStreamAction.END_OF_SPEECH -> Unit
            }
        }
    }
}
