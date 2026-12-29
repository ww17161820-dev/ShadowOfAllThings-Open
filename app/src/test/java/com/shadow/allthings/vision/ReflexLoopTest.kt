package com.shadow.allthings.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 毫秒级反射快通道的决策内核：过期帧、低置信、普通模式、冷却与节流，全部必须拒绝；
 * 超预算必须如实记账，不许把慢路径说成毫秒级。
 */
class ReflexLoopTest {

    private var clock = 10_000L
    private var advanceOnRead = 0L

    private val fakeNow: () -> Long = {
        val v = clock
        clock += advanceOnRead
        v
    }

    private fun target(id: String = "skill", score: Float = 0.9f, ageMs: Long = 0L) =
        ReflexTarget(id, id, 320, 640, score, clock - ageMs)

    @Test
    fun `新鲜高置信目标在热模式立刻开火`() {
        val loop = ReflexLoop(now = fakeNow)
        val decision = loop.decide(listOf(target()), ReflexMode.HOT)
        assertTrue(decision.reason, decision.fired)
        assertEquals("skill", decision.target?.id)
        assertEquals(1, loop.fires)
        assertEquals(0, loop.rejects)
    }

    @Test
    fun `过期帧不开火`() {
        val loop = ReflexLoop(now = fakeNow)
        val decision = loop.decide(listOf(target(ageMs = 600L)), ReflexMode.HOT)
        assertFalse(decision.fired)
        assertTrue(decision.reason.contains("过期") || decision.reason.contains("置信不足"))
        assertEquals(0, loop.fires)
    }

    @Test
    fun `置信不足不开火`() {
        val loop = ReflexLoop(now = fakeNow)
        val decision = loop.decide(listOf(target(score = 0.42f)), ReflexMode.HOT)
        assertFalse(decision.fired)
        assertEquals(0, loop.fires)
    }

    @Test
    fun `空候选如实拒绝而不是编造坐标`() {
        val loop = ReflexLoop(now = fakeNow)
        val decision = loop.decide(emptyList(), ReflexMode.HOT)
        assertFalse(decision.fired)
        assertEquals(null, decision.target)
        assertTrue(decision.reason.contains("没有任何候选目标"))
    }

    @Test
    fun `普通模式只给建议不自动开火`() {
        val loop = ReflexLoop(now = fakeNow)
        val decision = loop.decide(listOf(target()), ReflexMode.NORMAL)
        assertFalse(decision.fired)
        assertTrue(decision.reason.contains("只给建议"))
        assertEquals(0, loop.rejects)
    }

    @Test
    fun `关闭模式一律不开火`() {
        val loop = ReflexLoop(now = fakeNow)
        assertFalse(loop.decide(listOf(target()), ReflexMode.OFF).fired)
    }

    @Test
    fun `单目标冷却期内不重复开火`() {
        val loop = ReflexLoop(now = fakeNow, cooldownMs = 320L, minGapMs = 0L)
        assertTrue(loop.decide(listOf(target()), ReflexMode.HOT).fired)
        clock += 100L
        val second = loop.decide(listOf(target()), ReflexMode.HOT)
        assertFalse(second.fired)
        assertTrue(second.reason.contains("冷却"))
        clock += 400L
        assertTrue(loop.decide(listOf(target()), ReflexMode.HOT).fired)
    }

    @Test
    fun `全局最小间隔与每秒上限都生效`() {
        val loop = ReflexLoop(now = fakeNow, cooldownMs = 0L, minGapMs = 90L, maxFiresPerSecond = 2)
        assertTrue(loop.decide(listOf(target("a")), ReflexMode.HOT).fired)
        clock += 10L
        assertFalse(loop.decide(listOf(target("b")), ReflexMode.HOT).fired)
        clock += 100L
        assertTrue(loop.decide(listOf(target("c")), ReflexMode.HOT).fired)
        clock += 100L
        val third = loop.decide(listOf(target("d")), ReflexMode.HOT)
        assertFalse(third.fired)
        assertTrue(third.reason.contains("每秒开火已达上限"))
    }

    @Test
    fun `决策超出预算如实记账`() {
        val loop = ReflexLoop(budgetMs = 30L, now = fakeNow)
        advanceOnRead = 41L
        val decision = loop.decide(listOf(target()), ReflexMode.HOT)
        advanceOnRead = 0L
        assertTrue(decision.fired)
        assertTrue(decision.costMs >= 30L)
        assertEquals(1, loop.overBudget)
        assertTrue(decision.reason.contains("超预算"))
        assertTrue(loop.summary().contains("超预算 1 次"))
    }

    @Test
    fun `重置后统计与冷却全部清空`() {
        val loop = ReflexLoop(now = fakeNow)
        loop.decide(listOf(target()), ReflexMode.HOT)
        loop.reset()
        assertEquals(0, loop.fires)
        assertEquals(0, loop.rejects)
        assertTrue(loop.decide(listOf(target()), ReflexMode.HOT).fired)
    }
}
