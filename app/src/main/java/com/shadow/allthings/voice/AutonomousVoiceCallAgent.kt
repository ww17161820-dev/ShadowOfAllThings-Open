package com.shadow.allthings.voice

/**
 * 原生全双工语音通话与社交代聊器官（AutonomousVoiceCallAgent）。
 *
 * 真实边界：
 *  - 仅允许用户显式下达「替我打电话 / 接听语音跟对方聊 / 代聊」指令后启动，绝不自动外呼；
 *  - 拨打/接听/挂断/免提由无障碍 UI 桥接与系统音频路由完成；
 *  - 对端语音通过「外放声学桥接」进入端侧听写，博士回复由端侧合成外放；
 *  - 对方涉及转账、付款、验证码、密码、隐私等敏感内容时立刻静音并请求主人接管。
 */
class AutonomousVoiceCallAgent(
    private val ui: CallUiBridge? = null,
    private val speak: (String) -> Unit = {},
    private val stopSpeaking: () -> Unit = {},
    private val onStateChanged: (() -> Unit)? = null,
    private val onSafetyMute: ((keyword: String) -> Unit)? = null
) {
    enum class CallState { IDLE, DIALING, RINGING, BRIDGING, TAKEN_OVER, MUTED_FOR_CONFIRM, ENDED }
    enum class Speaker { REMOTE, LOCAL, ASSISTANT, SYSTEM }

    data class Subtitle(val speaker: Speaker, val text: String, val at: Long, val sensitive: Boolean = false)

    data class StartResult(val ok: Boolean, val state: CallState, val message: String)

    interface CallUiBridge {
        fun dial(target: String): Boolean
        fun answer(): Boolean
        fun hangUp(): Boolean
        fun speakerOn(): Boolean
        fun appHint(): String = "电话/社交语音"
    }

    /** 供真机接入的声学双工桥：启动外放 + 端侧听写 + 端侧播报，停止时释放音频路由。 */
    interface CallAudioBridge {
        fun start(onRemoteSpeech: (String) -> Unit, onLocalSpeech: (String) -> Unit): Boolean
        fun stop()
    }

    @Volatile
    var state: CallState = CallState.IDLE
        private set

    @Volatile
    var target: String = ""
        private set

    @Volatile
    var disclosed: Boolean = false
        private set

    @Volatile
    var mutedReason: String = ""
        private set

    var brain: ((String) -> String)? = null
    var audioBridge: CallAudioBridge? = null

    private val subtitleLog = ArrayList<Subtitle>()
    private var startedAt = 0L

    val isActive: Boolean
        get() = state == CallState.DIALING || state == CallState.RINGING ||
            state == CallState.BRIDGING || state == CallState.TAKEN_OVER

    fun subtitles(): List<Subtitle> = synchronized(subtitleLog) { subtitleLog.toList() }

    private fun setState(next: CallState) {
        state = next
        onStateChanged?.invoke()
    }

    private fun addSubtitle(speaker: Speaker, text: String, sensitive: Boolean = false) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        synchronized(subtitleLog) {
            subtitleLog.add(Subtitle(speaker, clean.take(240), System.currentTimeMillis(), sensitive))
            while (subtitleLog.size > 200) subtitleLog.removeAt(0)
        }
        onStateChanged?.invoke()
    }

    /**
     * 只接受机主显式指令。返回 ok=false 时绝不产生任何拨号动作。
     */
    fun startByUserCommand(command: String): StartResult {
        val cmd = command.trim()
        if (cmd.isEmpty()) return StartResult(false, state, "没有收到机主指令")
        if (!looksExplicit(cmd)) {
            return StartResult(
                false, state,
                "未启动代聊：必须由机主明确说「替我打电话 / 接听语音跟对方聊 / 代聊」"
            )
        }
        val isAnswer = cmd.contains("接听") || cmd.contains("接电话") || cmd.contains("接语音")
        val parsed = parseTarget(cmd)
        target = parsed
        startedAt = System.currentTimeMillis()
        synchronized(subtitleLog) { subtitleLog.clear() }
        disclosed = false
        mutedReason = ""
        setState(CallState.DIALING)
        val ok = if (isAnswer) {
            ui?.answer() ?: true
        } else {
            if (parsed.isBlank()) {
                setState(CallState.IDLE)
                return StartResult(false, CallState.IDLE, "没识别到要打给谁，请说「替我打给张三」")
            }
            ui?.dial(parsed) ?: true
        }
        if (!ok) {
            setState(CallState.IDLE)
            return StartResult(false, CallState.IDLE, "无障碍通话界面操作失败，请确认已开启看屏操控")
        }
        val speakerOk = ui?.speakerOn() ?: true
        addSubtitle(Speaker.SYSTEM, if (isAnswer) "已接听 ${speakerLabel()}" else "正在呼叫 $parsed（${speakerLabel()}）")
        addSubtitle(
            Speaker.SYSTEM,
            if (speakerOk) "已请求开启免提外放声学桥接（必要时请手动点免提）" else "请手动点开免提，否则无法听到对方"
        )
        setState(if (isAnswer) CallState.BRIDGING else CallState.RINGING)
        val bridgeOk = audioBridge?.start({ remote -> onRemoteUtterance(remote) }, { local -> onLocalUtterance(local) })
        if (bridgeOk == false) {
            addSubtitle(Speaker.SYSTEM, "声学桥接未启动：请检查麦克风权限与免提")
        }
        if (state == CallState.RINGING) setState(CallState.BRIDGING)
        // 开头必须声明智能助手辅助
        speakOpeningDisclosure()
        return StartResult(true, state, "已由机主指令启动语音通话代聊（${speakerLabel()}）")
    }

    private fun speakerLabel(): String = ui?.appHint() ?: "电话/社交语音"

    fun speakOpeningDisclosure() {
        if (disclosed) return
        disclosed = true
        val text = DISCLOSURE
        addSubtitle(Speaker.ASSISTANT, text)
        speak(text)
    }

    /** 对端说话：先过安全红线；安全时进入博士大脑生成回复并开口播报。 */
    fun onRemoteUtterance(raw: String): String? {
        if (state == CallState.TAKEN_OVER) {
            addSubtitle(Speaker.REMOTE, raw)
            return null
        }
        if (state != CallState.BRIDGING && state != CallState.RINGING) return null
        if (!disclosed) speakOpeningDisclosure()
        val text = raw.trim()
        if (text.isEmpty()) return null
        val token = CallSafetyGuard.detect(text)
        if (token != null) {
            engageSafetyMute(token, text)
            return null
        }
        addSubtitle(Speaker.REMOTE, text)
        val reply = brain?.invoke(text)?.takeIf { it.isNotBlank() }
            ?: "我记下了，稍后请机主本人和您确认。"
        if (state == CallState.BRIDGING) {
            addSubtitle(Speaker.ASSISTANT, reply)
            speak(reply)
        }
        return reply
    }

    fun onLocalUtterance(raw: String) {
        if (!isActive) return
        val text = raw.trim()
        if (text.isEmpty()) return
        addSubtitle(Speaker.LOCAL, text)
        if (state == CallState.TAKEN_OVER) return
    }

    private fun engageSafetyMute(keyword: String, incoming: String) {
        mutedReason = keyword
        stopSpeaking()
        addSubtitle(Speaker.REMOTE, "（已触发安全保护，原文暂不处理）", sensitive = true)
        addSubtitle(Speaker.SYSTEM, "检测到敏感事项「$keyword」：已立刻静音，请主人亲自接管确认", sensitive = true)
        setState(CallState.MUTED_FOR_CONFIRM)
        onSafetyMute?.invoke(keyword)
    }

    /** 主人一键接管：助手停止发声，通话保留。 */
    fun ownerTakeover() {
        stopSpeaking()
        mutedReason = ""
        addSubtitle(Speaker.SYSTEM, "主人已接管通话，助手保持静音")
        setState(CallState.TAKEN_OVER)
    }

    /** 主人在敏感弹窗确认继续，由助手回复。 */
    fun ownerConfirmContinue() {
        mutedReason = ""
        addSubtitle(Speaker.SYSTEM, "主人已确认，可继续由助手辅助")
        setState(CallState.BRIDGING)
    }

    fun endCall() {
        stopSpeaking()
        audioBridge?.stop()
        ui?.hangUp()
        addSubtitle(Speaker.SYSTEM, "通话已结束")
        setState(CallState.ENDED)
        setState(CallState.IDLE)
    }

    private fun looksExplicit(cmd: String): Boolean {
        val triggers = listOf("替我打电话", "帮我打电话", "替我打给", "帮我打给", "帮我拨", "替我拨",
            "接听语音", "接电话", "帮我接", "代聊", "跟对方聊", "替我跟", "替我聊")
        return triggers.any { cmd.contains(it) } || Regex("(?:替我|帮我)?打给[\\u4e00-\\u9fffA-Za-z0-9]{1,10}").containsMatchIn(cmd)
    }

    private fun parseTarget(cmd: String): String {
        val patterns = listOf(
            Regex("(?:打给|拨给|打电话给|联系)([\\u4e00-\\u9fffA-Za-z0-9]{1,12})"),
            Regex("(?:跟|和)([\\u4e00-\\u9fffA-Za-z0-9]{1,12})(?:聊|通话|说话)"),
            Regex("(?:给)([\\u4e00-\\u9fffA-Za-z0-9]{1,12})(?:打|拨|发)")
        )
        for (p in patterns) {
            p.find(cmd)?.groupValues?.getOrNull(1)?.trim()?.let { v ->
                if (v.isNotBlank() && v !in setOf("我", "他", "她", "对方", "电话")) return v
            }
        }
        return ""
    }

    companion object {
        const val DISCLOSURE =
            "您好，我是万物之影智能助手，正在协助机主与您通话，全程由机主授权并随时可以接管。"
    }
}

/** 通话安全红线：命中即静音，不做任何自动应答。 */
object CallSafetyGuard {
    private val WORDS = listOf(
        "转账", "付款", "支付", "汇款", "收款", "红包", "借钱", "验证码", "校验码", "动态码",
        "密码", "支付密码", "银行卡", "卡号", "身份证", "安全码", "cvv", "CVV", "验证身份",
        "扫码", "二维码", "私钥", "助记词", "人脸识别", "刷脸", "验证一下", "点这个链接",
        "下载软件", "共享屏幕", "屏幕共享", "隐私", "开房记录", "通讯录", "相册"
    )

    fun detect(text: String): String? {
        val lower = text.lowercase()
        return WORDS.firstOrNull { lower.contains(it.lowercase()) }
    }
}
