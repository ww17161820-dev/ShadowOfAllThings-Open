package com.shadow.allthings.voice

import com.shadow.allthings.embodiment.VoiceLoopState
import com.shadow.allthings.runtime.SessionTurnCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 语音回合门禁：会话互斥、全局有界并发、语音抢占，及在语音入口的真实接入。 */
class VoiceTurnGateTest {

    @Test
    fun `同会话互斥与全局并发上限`() {
        val g = VoiceTurnGate("s1", SessionTurnCoordinator(maxConcurrent = 2))
        assertTrue(g.verify().isEmpty())
        assertTrue(g.acquire(VoiceTurnSource.VOICE).allowed)
        val blocked = g.acquire(VoiceTurnSource.TIMER)
        assertFalse(blocked.allowed)
        assertTrue(blocked.recovery().contains("语音"))
        assertEquals(1, g.activeCount())
        assertEquals(VoiceTurnSource.VOICE, g.owner())
        assertTrue(g.release())
        assertFalse(g.isActive())
    }

    @Test
    fun `全局并发上限生效且不同会话互不干扰`() {
        val g = VoiceTurnGate("s1", SessionTurnCoordinator(maxConcurrent = 2))
        assertTrue(g.acquire(VoiceTurnSource.VOICE).allowed)
        assertTrue(g.acquire(VoiceTurnSource.TIMER, "s2").allowed)
        assertFalse(g.acquire(VoiceTurnSource.MCP, "s3").allowed)
        assertTrue(g.isActive())
        assertTrue(g.isActive("s2"))
        g.release(); g.release("s2")
        assertEquals(0, g.activeCount())
    }

    @Test
    fun `语音可抢占定时任务但非语音来源不得抢占语音`() {
        val g = VoiceTurnGate("s1")
        assertTrue(g.acquire(VoiceTurnSource.AUTOMATION).allowed)
        val preempt = g.preempt(VoiceTurnSource.VOICE)
        assertTrue(preempt.allowed)
        assertTrue(preempt.preempted)
        assertEquals(VoiceTurnSource.VOICE, g.owner())
        assertFalse(g.preempt(VoiceTurnSource.MCP).allowed)
        assertEquals(VoiceTurnSource.VOICE, g.owner())
        g.release()
    }

    @Test
    fun `门禁拒绝时语音不启动新一轮且不打翻既有回合`() {
        val g = VoiceTurnGate("s1")
        assertTrue(g.acquire(VoiceTurnSource.TIMER).allowed)
        val fired = ArrayList<VoiceStreamCommand>()
        val c = VoiceStreamCoordinator(emit = { fired += it }, turnGate = g)
        val cmds = c.start()
        assertEquals(VoiceLoopState.IDLE, c.state)
        assertTrue(cmds.any { it.action == VoiceStreamAction.IGNORE_ECHO })
        assertTrue(cmds.none { it.action == VoiceStreamAction.RESUME_LISTEN })
        assertEquals(VoiceTurnSource.TIMER, g.owner())

        // 用户开口打断：语音抢回回合，正常进入监听
        val barge = c.onBargeIn()
        assertTrue(barge.any { it.action == VoiceStreamAction.BARGE_IN })
        assertEquals(VoiceTurnSource.VOICE, g.owner())
        val started = c.start()
        assertTrue(started.any { it.action == VoiceStreamAction.RESUME_LISTEN })
        assertEquals(VoiceLoopState.LISTENING, c.state)
    }

    @Test
    fun `整轮播完才交还回合队列续播期间仍持有`() {
        val g = VoiceTurnGate("s1")
        val c = VoiceStreamCoordinator(turnGate = g)
        c.start()
        assertTrue(g.isActive())
        c.onBrainToken("第一句很长很长很长，", 0L)
        c.onBrainToken("第二句来啦，", 10L)
        c.onBrainDone()
        c.onPlaybackDone()
        assertTrue(g.isActive())
        c.onPlaybackDone()
        assertFalse(g.isActive())
        assertTrue(c.metrics().contains("turnActive=false"))
        assertTrue(c.verify().isEmpty())
    }
}
