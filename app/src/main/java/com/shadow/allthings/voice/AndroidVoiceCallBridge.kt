package com.shadow.allthings.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.speech.NativeChineseAsrEngine
import com.shadow.allthings.speech.VoicePlaybackState

/**
 * 真实 Android 通话桥接：
 *  - 无障碍按文字点击「接听/挂断/免提」，电话走系统拨号盘；
 *  - 不读取/不注入系统通话上行下行音频（普通应用无此权限）；
 *  - 对端语音通过外放声学桥接由端侧识别引擎监听，博士回复走端侧/系统 TTS 外放。
 */
class AndroidCallUiBridge(private val context: Context) : AutonomousVoiceCallAgent.CallUiBridge {
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager by lazy { context.getSystemService(AudioManager::class.java) }

    override fun dial(target: String): Boolean {
        val digits = target.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        return runCatching {
            val intent = if (digits.length >= 3) {
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits"))
            } else {
                // 联系人姓名：打开拨号盘后尽最大努力按文字点击搜索/联系人
                Intent(Intent.ACTION_DIAL)
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            // 给拨号盘/联系人页面留出渲染时间，再尝试按文字点击
            handler.postDelayed({
                if (digits.length < 3) {
                    clickFirstLabel("搜索", target)
                    handler.postDelayed({ clickFirstLabel("拨打", target) }, 500)
                } else {
                    clickFirstLabel("拨打", "呼叫")
                }
            }, 800)
            true
        }.getOrDefault(false)
    }

    override fun answer(): Boolean = clickFirstLabel("接听", "接听电话", "接受", "Answer")

    override fun hangUp(): Boolean = clickFirstLabel("挂断", "结束通话", "取消通话", "Hang up")

    override fun speakerOn(): Boolean = runCatching {
        val am = audioManager ?: return false
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.isSpeakerphoneOn = true
        am.isSpeakerphoneOn
    }.getOrDefault(false)

    override fun appHint(): String = "电话/微信/QQ 语音"

    private fun clickFirstLabel(vararg labels: String): Boolean {
        val service = AccessibilityBridge.service() ?: return false
        return runCatching {
            val node = service.findNode { n ->
                val text = "${n.text} ${n.contentDescription}".lowercase()
                labels.any { text.contains(it.lowercase()) }
            } ?: return false
            val clickable = service.clickableAncestor(node) ?: node
            service.clickNode(clickable)
        }.getOrDefault(false)
    }
}

/**
 * 外放声学双工桥：免提外放 ⇄ 麦克风拾音 → NativeChineseAsrEngine 听写对方语音。
 * 停止时释放录音与音频路由；对端音频若无法被麦克风清晰拾取，会在字幕中如实提示。
 */
class AndroidAcousticCallAudioBridge(private val context: Context) : AutonomousVoiceCallAgent.CallAudioBridge {
    private var asr: NativeChineseAsrEngine? = null
    private var audioManager: AudioManager? = null

    override fun start(onRemoteSpeech: (String) -> Unit, onLocalSpeech: (String) -> Unit): Boolean {
        audioManager = context.getSystemService(AudioManager::class.java)
        runCatching {
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager?.isSpeakerphoneOn = true
        }
        val engine = NativeChineseAsrEngine(context)
        engine.onPartial = { partial ->
            if (partial.isNotBlank() && !VoicePlaybackState.speaking) onLocalSpeech(partial)
        }
        engine.onFinal = { text ->
            if (text.isNotBlank() && !VoicePlaybackState.speaking) onRemoteSpeech(text)
        }
        val started = engine.startListening()
        if (!started) return false
        asr = engine
        return true
    }

    override fun stop() {
        runCatching { asr?.stopListening() }
        asr = null
        runCatching {
            audioManager?.isSpeakerphoneOn = false
            audioManager?.mode = AudioManager.MODE_NORMAL
        }
        audioManager = null
    }
}
