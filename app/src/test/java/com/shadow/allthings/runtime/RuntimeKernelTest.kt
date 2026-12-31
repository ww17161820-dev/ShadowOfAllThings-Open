package com.shadow.allthings.runtime

import com.shadow.allthings.core.AgentPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.6.1 运行时内核：循环哨兵 / 上下文压缩 / 会话串行，及其在通用闭环中的真实接入。 */
class RuntimeKernelTest {

    private fun understanding(texts: List<String>, anchors: List<String> = emptyList()) =
        UniversalExperienceLoop.Understanding(
            texts = texts,
            iconLabels = emptyList(),
            anchors = anchors.mapIndexed { i, s -> UniversalExperienceLoop.Anchor(s, 0.1f * (i + 1), 0.2f) },
            chatMessages = emptyList(),
            inputBox = null,
            sensitive = emptySet()
        )

    @Test
    fun `哨兵在四轮同屏同动作后强制换路`() {
        val s = AgentLoopSentinel(window = 4, maxSteps = 25)
        assertTrue(s.verify().isEmpty())
        val fp = "首页|搜索|我的"
        repeat(3) {
            assertTrue(s.gate(fp, "tap:搜索").allowed)
            s.commit(fp, "tap:搜索")
        }
        val blocked = s.gate(fp, "tap:搜索")
        assertFalse(blocked.allowed)
        assertEquals(GateReason.LOOP_STUCK, blocked.reason)
        assertTrue(blocked.hint.contains("禁止重复"))
        assertEquals(1, s.routeChanges())
        // 换一个动作即解除
        assertTrue(s.gate(fp, "tap:我的").allowed)
    }

    @Test
    fun `哨兵尊重锁屏接管与会话作废`() {
        val s = AgentLoopSentinel()
        s.onScreenLocked(true)
        assertEquals(GateReason.SCREEN_LOCKED, s.gate("a", "tap:x").reason)
        s.onScreenLocked(false)
        s.onUserTakeover()
        assertEquals(GateReason.USER_TAKEOVER, s.gate("a", "tap:x").reason)
        s.onUserRelease()
        s.invalidate()
        assertEquals(GateReason.INVALIDATED, s.gate("a", "tap:x").reason)
    }

    @Test
    fun `哨兵达到最大步数安全终止`() {
        val s = AgentLoopSentinel(maxSteps = 2)
        s.commit("a", "tap:x")
        s.commit("a", "tap:y")
        assertEquals(GateReason.MAX_STEPS, s.gate("a", "tap:z").reason)
        assertEquals(2, s.executedSteps())
    }

    @Test
    fun `死循环换路指令会注入下一轮端侧提示`() {
        val loop = UniversalAgentLoop("找到设置入口")
        val u = understanding(listOf("首页"), listOf("首页"))
        loop.observe(u)
        repeat(3) {
            loop.execute("{\"action\":\"tap\",\"label\":\"首页\"}")
            loop.reflect(u, 500L)
        }
        loop.execute("{\"action\":\"tap\",\"label\":\"首页\"}")
        assertTrue(loop.prompt().contains("强制换路"))
        assertTrue(loop.forcedRouteHint().contains("禁止重复"))
        // 界面真的变了以后解除换路
        loop.reflect(understanding(listOf("设置页"), listOf("返回")), 1000L)
        assertEquals("", loop.forcedRouteHint())
        assertEquals(AgentPhase.REFLECT, loop.phase)
    }

    @Test
    fun `观察占位符只留最新屏树`() {
        val turns = listOf(
            ContextTurn("user", "目标"),
            ContextTurn("tool", "屏树1", true),
            ContextTurn("assistant", "动作1"),
            ContextTurn("tool", "屏树2", true),
            ContextTurn("assistant", "动作2"),
            ContextTurn("tool", "屏树3", true)
        )
        val out = ContextCompactor.compactObservations(turns, 1)
        assertTrue(out.any { it.content == ContextCompactor.OBSERVATION_PLACEHOLDER })
        assertTrue(out.last().content == "屏树3")
        assertTrue(out.count { it.observation } == 2)
        assertTrue(out.size < turns.size)
    }

    @Test
    fun `旧步骤分块摘要与预算裁剪`() {
        val steps = (1..13).map { "第${it}步点击按钮" }
        val chunks = ContextCompactor.chunkHistory(steps, 6)
        assertEquals(3, chunks.size)
        assertTrue(chunks.first().contains("第1-6步摘要"))
        assertTrue(ContextCompactor.estimateTokens("中文abc") >= 3)
        val fit = ContextCompactor.fitBudget(listOf("旧提示", "新提示"), 3)
        assertTrue(fit.contains("新提示"))
        assertFalse(fit.contains("旧提示"))
        assertTrue(ContextCompactor.verify().isEmpty())
    }

    @Test
    fun `同会话回合互斥且全局并发有界`() {
        val c = SessionTurnCoordinator(maxConcurrent = 2)
        assertTrue(c.verify().isEmpty())
        assertTrue(c.tryBegin("s1"))
        assertFalse(c.tryBegin("s1")) // 同会话第二回合被挡
        assertTrue(c.tryBegin("s2"))
        assertFalse(c.tryBegin("s3")) // 全局已满
        c.end("s1")
        assertTrue(c.tryBegin("s3"))
        assertEquals(2, c.activeCount())
        assertFalse(c.tryBegin(""))
    }

    @Test
    fun `通用闭环自检覆盖新增内核`() {
        assertTrue(UniversalAgentLoop("目标").verify().isEmpty())
    }
}
