package com.shadow.allthings.voice

import com.shadow.allthings.core.SmoothRuntime
import com.shadow.allthings.core.SmoothStage
import com.shadow.allthings.embodiment.BargeInDetector
import com.shadow.allthings.embodiment.EchoSuppressor
import com.shadow.allthings.embodiment.VadConfig
import com.shadow.allthings.embodiment.VadEndpointDetector
import com.shadow.allthings.embodiment.VadEvent
import com.shadow.allthings.embodiment.VoiceLoopState
import com.shadow.allthings.speech.VoicePlaybackState

/**
 * 5.6.0 流式语音编排器：把已有的原生 VAD / 打断 / 回声抑制 / 播放状态串成
 * "边听边断句 → 边出字边切首句 → 首句先合成先出声 → 后续排队 → 随时打断"的闭环。
 *
 * 与通用开源语音助手的丝滑做法一致：首包优先、可取消、状态机驱动、回声与打断共用状态。
 * 本类不持 Android 对象，纯 Kotlin 可单测；命令由 VoiceIo / HandsFreeService 真实执行。
 */

enum class VoiceStreamAction {
    SHOW_PARTIAL,      // 识别部分结果先上屏
    SPEAK,             // 立即播报首句
    ENQUEUE,           // 后续句子排队，不阻塞首声
    CANCEL_QUEUE,      // 取消尚未播报的队列
    STOP_PLAYBACK,     // 停止当前播报
    BEGIN_PLAYBACK,    // 全局播放状态置位（回声抑制依赖）
    END_PLAYBACK,      // 播报结束，恢复监听
    IGNORE_ECHO,       // 自己的声音被当成用户输入，忽略
    BARGE_IN,          // 用户开口打断
    RESUME_LISTEN,     // 恢复采集
    END_OF_SPEECH      // VAD 确认一句话说完
}

data class VoiceStreamCommand(
    val action: VoiceStreamAction,
    val text: String = "",
    val reason: String = ""
)

/** 流式切句：不等全文，token 到达即尝试切出可播片段；首句阈值更短，保证首声尽早。 */
class StreamSentenceSplitter(
    val firstChunkChars: Int = 12,
    val maxChunkChars: Int = 42
) {
    private val buffer = StringBuilder()
    private var emitted = 0
    private val punctuation = "。！？；，、\n.!?;,"

    fun reset() {
        buffer.setLength(0)
        emitted = 0
    }

    fun pending(): String = buffer.toString()

    fun offer(token: String): List<String> {
        if (token.isEmpty()) return emptyList()
        buffer.append(token)
        val out = ArrayList<String>()
        while (true) {
            val s = buffer.toString()
            if (s.isEmpty()) break
            val limit = if (emitted == 0) firstChunkChars else maxChunkChars
            var cut = -1
            for (i in s.indices) {
                if (s[i] in punctuation) { cut = i + 1; break }
            }
            if (cut <= 0 && s.length >= limit) cut = limit
            if (cut <= 0) break
            val piece = s.substring(0, cut).trim()
            buffer.delete(0, cut)
            if (piece.isNotEmpty()) {
                out.add(piece)
                emitted++
            }
        }
        return out
    }

    /** 全文结束时冲刷尾部，保证不吞字。 */
    fun flush(): List<String> {
        val s = buffer.toString().trim()
        buffer.setLength(0)
        if (s.isEmpty()) return emptyList()
        emitted++
        return listOf(s)
    }
}

class VoiceStreamCoordinator(
    val config: VadConfig = VadConfig(),
    private val splitter: StreamSentenceSplitter = StreamSentenceSplitter(),
    private val emit: (VoiceStreamCommand) -> Unit = {},
    /** 会话回合门禁：传入后语音与定时任务/MCP/自动化闭环共用互斥回合，默认关闭以兼容既有调用。 */
    private val turnGate: VoiceTurnGate? = null
) {
    val vad = VadEndpointDetector(config)
    val bargeIn = BargeInDetector(config)
    val echo = EchoSuppressor(config)

    private val queue = ArrayDeque<String>()
    private var speaking = false
    private var brainStartAt = 0L
    private var lastFirstAudioLatencyMs = 0L

    var state: VoiceLoopState = VoiceLoopState.IDLE
        private set

    private fun fire(vararg cmds: VoiceStreamCommand): List<VoiceStreamCommand> {
        cmds.forEach(emit)
        return cmds.toList()
    }

    private fun fire(cmds: List<VoiceStreamCommand>): List<VoiceStreamCommand> {
        cmds.forEach(emit)
        return cmds
    }

    /** 开一轮会话：先拿会话回合执行权，再清空队列与状态、恢复采集。 */
    fun start(): List<VoiceStreamCommand> {
        val verdict = turnGate?.acquire(VoiceTurnSource.VOICE)
        if (verdict != null && !verdict.allowed) {
            state = VoiceLoopState.IDLE
            return fire(VoiceStreamCommand(VoiceStreamAction.IGNORE_ECHO, reason = verdict.recovery()))
        }
        state = VoiceLoopState.LISTENING
        vad.reset(); bargeIn.reset(); echo.clear(); splitter.reset()
        queue.clear(); speaking = false; brainStartAt = 0L
        return fire(
            VoiceStreamCommand(VoiceStreamAction.CANCEL_QUEUE, reason = "新一轮会话"),
            VoiceStreamCommand(VoiceStreamAction.RESUME_LISTEN)
        )
    }

    /** 20ms 音频帧：断句、播报中打断共用同一条链路。 */
    fun feedAudio(rms: Double, zeroCrossingRate: Double, nowMs: Long): List<VoiceStreamCommand> {
        if (state == VoiceLoopState.IDLE || state == VoiceLoopState.PROCESSING) return emptyList()
        if (state == VoiceLoopState.SPEAKING) {
            if (bargeIn.feed(rms, zeroCrossingRate)) return onBargeIn()
            return emptyList()
        }
        return when (vad.process(rms, zeroCrossingRate, nowMs)) {
            VadEvent.SPEECH_START -> {
                state = VoiceLoopState.USER_SPEAKING
                emptyList()
            }
            VadEvent.SPEECH_END -> {
                state = VoiceLoopState.PROCESSING
                brainStartAt = nowMs
                fire(VoiceStreamCommand(VoiceStreamAction.END_OF_SPEECH, reason = "VAD 断句确认"))
            }
            else -> emptyList()
        }
    }

    /** 识别部分结果：先上屏，同时做回声判定，绝不把 TTS 自己的声音当用户指令。 */
    fun onAsrPartial(text: String, nowMs: Long = System.currentTimeMillis()): List<VoiceStreamCommand> {
        if (text.isBlank()) return emptyList()
        if (echo.isEcho(text, nowMs) || VoicePlaybackState.isRecentEcho(text)) {
            return fire(VoiceStreamCommand(VoiceStreamAction.IGNORE_ECHO, text, "播放期回声"))
        }
        return fire(VoiceStreamCommand(VoiceStreamAction.SHOW_PARTIAL, text))
    }

    /** 端侧推理流式 token：切出首句立刻播，后续只排队，不阻塞首声。 */
    fun onBrainToken(token: String, nowMs: Long = System.currentTimeMillis()): List<VoiceStreamCommand> {
        if (token.isEmpty()) return emptyList()
        if (brainStartAt == 0L) brainStartAt = nowMs
        val chunks = splitter.offer(token)
        if (chunks.isEmpty()) return emptyList()
        val out = ArrayList<VoiceStreamCommand>()
        chunks.forEach { piece ->
            if (!speaking && queue.isEmpty()) {
                speaking = true
                state = VoiceLoopState.SPEAKING
                echo.noteSpoken(piece, nowMs)
                VoicePlaybackState.begin(piece)
                lastFirstAudioLatencyMs = (nowMs - brainStartAt).coerceAtLeast(0L)
                out += VoiceStreamCommand(VoiceStreamAction.BEGIN_PLAYBACK, piece)
                out += VoiceStreamCommand(VoiceStreamAction.SPEAK, piece, "首句优先合成")
            } else {
                queue.addLast(piece)
                out += VoiceStreamCommand(VoiceStreamAction.ENQUEUE, piece, "后续句排队")
            }
        }
        return fire(out)
    }

    /** 全文生成完毕：冲刷尾字，不吞内容。 */
    fun onBrainDone(): List<VoiceStreamCommand> {
        val out = ArrayList<VoiceStreamCommand>()
        for (piece in splitter.flush()) {
            if (!speaking && queue.isEmpty()) {
                speaking = true
                VoicePlaybackState.begin(piece)
                out += VoiceStreamCommand(VoiceStreamAction.BEGIN_PLAYBACK, piece)
                out += VoiceStreamCommand(VoiceStreamAction.SPEAK, piece, "尾段补播")
            } else {
                queue.addLast(piece)
                out += VoiceStreamCommand(VoiceStreamAction.ENQUEUE, piece, "尾段排队")
            }
        }
        return fire(out)
    }

    /** 一段播完：立刻出队下一段，保持连续不停顿。 */
    fun onPlaybackDone(): List<VoiceStreamCommand> {
        if (queue.isEmpty()) {
            speaking = false
            VoicePlaybackState.end()
            echo.clear()
            turnGate?.release() // 整轮播完才交还回合，队列续播期间仍持有互斥
            if (state != VoiceLoopState.IDLE) state = VoiceLoopState.LISTENING
            vad.reset(); bargeIn.reset()
            return fire(
                VoiceStreamCommand(VoiceStreamAction.END_PLAYBACK),
                VoiceStreamCommand(VoiceStreamAction.RESUME_LISTEN)
            )
        }
        val next = queue.removeFirst()
        echo.noteSpoken(next, System.currentTimeMillis())
        VoicePlaybackState.begin(next)
        return fire(VoiceStreamCommand(VoiceStreamAction.SPEAK, next, "队列续播"))
    }

    /** 用户开口打断：先抢回会话回合，再停播、清队列、恢复监听，全链路 ≤ 预算。 */
    fun onBargeIn(): List<VoiceStreamCommand> {
        turnGate?.preempt(VoiceTurnSource.VOICE)
        queue.clear(); speaking = false; splitter.reset()
        VoicePlaybackState.end()
        echo.clear(); vad.reset(); bargeIn.reset()
        state = VoiceLoopState.LISTENING
        return fire(
            VoiceStreamCommand(VoiceStreamAction.BARGE_IN, reason = "${config.bargeInLatencyMs}ms 开口确认"),
            VoiceStreamCommand(VoiceStreamAction.STOP_PLAYBACK),
            VoiceStreamCommand(VoiceStreamAction.CANCEL_QUEUE, reason = "用户打断"),
            VoiceStreamCommand(VoiceStreamAction.RESUME_LISTEN)
        )
    }

    fun queued(): Int = queue.size
    fun isSpeaking(): Boolean = speaking
    fun firstAudioLatencyMs(): Long = lastFirstAudioLatencyMs

    fun metrics(): String =
        "state=$state queued=${queue.size} speaking=$speaking " +
            "firstAudioMs=$lastFirstAudioLatencyMs targetMs=${SmoothRuntime.VOICE_FIRST_AUDIO_TARGET_MS} " +
            "bargeInMs=${config.bargeInLatencyMs} turnActive=${turnGate?.isActive() ?: false}"

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        issues += turnGate?.verify() ?: VoiceTurnGate().verify()
        if (config.bargeInLatencyMs > SmoothRuntime.budget(SmoothStage.VOICE_BARGE_IN).budgetMs) {
            issues += "打断延迟劣于全局预算"
        }
        if (!SmoothRuntime.budget(SmoothStage.TTS_FIRST_PACKET).streaming) issues += "TTS 首包未启用流式"
        val s = StreamSentenceSplitter()
        val first = s.offer("今天天气很好，我们")
        if (first.isEmpty()) issues += "首句未提前切出"
        val joined = (first + s.flush()).joinToString("")
        if (!joined.contains("今天天气") || !joined.contains("我们")) issues += "切句器吞字"
        return issues
    }
}
