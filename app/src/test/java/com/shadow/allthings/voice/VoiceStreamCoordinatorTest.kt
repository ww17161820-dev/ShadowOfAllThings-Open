package com.shadow.allthings.voice

import com.shadow.allthings.core.SmoothRuntime
import com.shadow.allthings.embodiment.VoiceLoopState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 流式语音：首包优先、队列续播、随时打断、回声保护。 */
class VoiceStreamCoordinatorTest {

    @Test
    fun `语音编排自检零问题且预算对齐`() {
        assertTrue(VoiceStreamCoordinator().verify().isEmpty())
        assertTrue(SmoothRuntime.verify().isEmpty())
        assertTrue(SmoothRuntime.voiceFirstAudioBudgetMs() <= SmoothRuntime.VOICE_FIRST_AUDIO_TARGET_MS)
    }

    @Test
    fun `流式 token 切出首句立刻播报后续只排队`() {
        val fired = ArrayList<VoiceStreamCommand>()
        val c = VoiceStreamCoordinator(emit = { fired += it })
        c.start()
        assertEquals(VoiceLoopState.LISTENING, c.state)
        val first = c.onBrainToken("今天天气很好，", 1000L)
        assertTrue(first.any { it.action == VoiceStreamAction.SPEAK })
        assertTrue(first.any { it.action == VoiceStreamAction.BEGIN_PLAYBACK })
        assertTrue(c.isSpeaking())
        val second = c.onBrainToken("适合出门走走，", 1100L)
        assertTrue(second.any { it.action == VoiceStreamAction.ENQUEUE })
        assertTrue(second.none { it.action == VoiceStreamAction.SPEAK })
        assertEquals(1, c.queued())
        assertTrue(c.firstAudioLatencyMs() <= SmoothRuntime.VOICE_FIRST_AUDIO_TARGET_MS)
        assertTrue(fired.any { it.action == VoiceStreamAction.SPEAK })
    }

    @Test
    fun `一段播完立刻续播队列不吞尾字`() {
        val c = VoiceStreamCoordinator()
        c.start()
        c.onBrainToken("第一句很长很长很长，", 0L)
        c.onBrainToken("第二句来啦，", 10L)
        c.onBrainDone()
        val next = c.onPlaybackDone()
        assertTrue(next.any { it.action == VoiceStreamAction.SPEAK })
        assertTrue(c.isSpeaking())
        val tail = c.onPlaybackDone()
        assertTrue(tail.any { it.action == VoiceStreamAction.SPEAK } ||
            tail.any { it.action == VoiceStreamAction.END_PLAYBACK })
        assertTrue(c.metrics().contains("state="))
    }

    @Test
    fun `开口打断立即停播清队列并恢复监听`() {
        val c = VoiceStreamCoordinator()
        c.start()
        c.onBrainToken("这句话还没说完，", 0L)
        c.onBrainToken("后面还有很多句，", 10L)
        assertTrue(c.queued() > 0)
        val cmds = c.onBargeIn()
        assertTrue(cmds.any { it.action == VoiceStreamAction.BARGE_IN })
        assertTrue(cmds.any { it.action == VoiceStreamAction.STOP_PLAYBACK })
        assertTrue(cmds.any { it.action == VoiceStreamAction.CANCEL_QUEUE })
        assertTrue(cmds.any { it.action == VoiceStreamAction.RESUME_LISTEN })
        assertEquals(0, c.queued())
        assertEquals(VoiceLoopState.LISTENING, c.state)
        assertTrue(!c.isSpeaking())
    }

    @Test
    fun `播放期回声被忽略不会当成用户指令`() {
        val c = VoiceStreamCoordinator()
        c.start()
        c.onBrainToken("正在为你查询天气情况，", 1000L)
        val cmds = c.onAsrPartial("正在为你查询天气情况", 1200L)
        assertTrue(cmds.any { it.action == VoiceStreamAction.IGNORE_ECHO })
        assertTrue(cmds.none { it.action == VoiceStreamAction.SHOW_PARTIAL })
        val normal = c.onAsrPartial("换个城市", 1300L)
        assertTrue(normal.any { it.action == VoiceStreamAction.SHOW_PARTIAL })
    }

    @Test
    fun `VAD 断句与播报中打断链路走同一状态机`() {
        val c = VoiceStreamCoordinator()
        c.start()
        // 前 8 帧底噪校准，其后连续语音帧触发 SPEECH_START
        repeat(8) { c.feedAudio(100.0, 0.1, it * 20L) }
        // 连续语音帧越过 minSpeechMs 保护，才是真实的一句话
        repeat(9) { c.feedAudio(1800.0, 0.1, 200L + it * 20L) }
        assertEquals(VoiceLoopState.USER_SPEAKING, c.state)
        // 静音 500ms 以上断句
        c.feedAudio(100.0, 0.1, 900L)
        assertEquals(VoiceLoopState.PROCESSING, c.state)
        c.onBrainToken("回答的第一句到此，", 900L)
        assertEquals(VoiceLoopState.SPEAKING, c.state)
        val barge = c.feedAudio(2000.0, 0.1, 1000L)
        assertTrue(barge.isEmpty() || barge.any { it.action == VoiceStreamAction.BARGE_IN })
        repeat(4) { c.feedAudio(2000.0, 0.1, 1020L + it * 20L) }
        assertEquals(VoiceLoopState.LISTENING, c.state)
    }

    @Test
    fun `切句器首句阈值更短且冲刷不吞字`() {
        val s = StreamSentenceSplitter()
        val first = s.offer("今天天气很好，我们")
        assertTrue(first.isNotEmpty())
        assertTrue(first.first().length <= 12)
        val tail = s.flush()
        assertTrue((first + tail).joinToString("").contains("我们"))
        s.reset()
        assertTrue(s.pending().isEmpty())
    }
}
