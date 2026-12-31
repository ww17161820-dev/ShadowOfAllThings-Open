package com.shadow.allthings.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mika TaskGate 暂停/继续/无人值守超时 + ApkClaw 分级压缩的逐条落地验收。 */
class SentinelAndCompactionTest {

    @Test
    fun `用户待处理时暂停并在继续后恢复且计数`() {
        val s = AgentLoopSentinel()
        s.pauseForUser("请选择打开方式", 1_000L)
        assertTrue(s.isWaitingForUser())
        val g = s.gate("首页", "tap:确定")
        assertFalse(g.allowed)
        assertEquals(GateReason.WAITING_USER, g.reason)
        assertTrue(g.hint.contains("请选择打开方式"))
        s.resume()
        assertEquals(1, s.resumeCount())
        assertTrue(s.gate("首页", "tap:确定").allowed)
    }

    @Test
    fun `无人值守等待超时有上限不会无限挂起`() {
        val s = AgentLoopSentinel()
        s.pauseForUser("等待解锁", 10_000L)
        assertFalse(s.unattendedTimedOut(10_000L + 5_000L))
        assertTrue(s.unattendedTimedOut(10_000L + AgentLoopSentinel.UNATTENDED_RESUME_TIMEOUT_MS))
    }

    @Test
    fun `运行中途锁屏会标记需重读屏幕`() {
        val s = AgentLoopSentinel()
        s.commit("首页", "tap:搜索")
        assertFalse(s.recoveredMidRun())
        s.onScreenLocked(true)
        assertEquals(GateReason.SCREEN_LOCKED, s.gate("首页", "tap:搜索").reason)
        assertTrue(s.recoveredMidRun())
        assertTrue(s.consumeRecoveredMidRun())
        assertFalse(s.recoveredMidRun())
        s.onScreenLocked(false)
        assertTrue(s.gate("首页", "tap:搜索").allowed)
    }

    @Test
    fun `最近三轮原样保护更早轮次折叠为占位符与一行摘要`() {
        val turns = ArrayList<ContextTurn>()
        turns += ContextTurn("tool", "首页屏树", observation = true)
        for (i in 1..5) {
            turns += ContextTurn("assistant", "动作$i")
            turns += ContextTurn("tool", "{\"isSuccess\":true,\"data\":\"第${i}步结果\"}")
            turns += ContextTurn("tool", "屏幕$i", observation = true)
        }
        val out = ContextCompactor.compactRounds(turns, keepRecentRounds = 3)
        // 最近 3 轮（动作3/4/5）原样保留
        assertTrue(out.any { it.content == "动作5" })
        assertTrue(out.last().content == "屏幕5")
        assertTrue(out.any { it.content == "屏幕3" })
        // 早期轮次观察折叠，assistant 文本保留，工具输出压成一行 ✓ 摘要
        assertTrue(out.any { it.content == ContextCompactor.OBSERVATION_PLACEHOLDER })
        assertTrue(out.none { it.content == "屏幕1" })
        assertTrue(out.any { it.content.startsWith("✓ 第1步结果") })
        assertTrue(out.any { it.content == "动作1" })
    }

    @Test
    fun `工具结果压缩保留成败语义`() {
        assertEquals("✓ 点击成功", ContextCompactor.summarizeToolResult("{\"isSuccess\":true,\"data\":\"点击成功\"}"))
        assertTrue(
            ContextCompactor.summarizeToolResult("{\"isSuccess\":false,\"error\":\"找不到节点\"}", 10)
                .startsWith("✗ ")
        )
        assertEquals("短文本", ContextCompactor.summarizeToolResult("短文本"))
        val long = "x".repeat(120)
        assertTrue(ContextCompactor.summarizeToolResult(long).length <= 82)
    }

    @Test
    fun `模型可输出完成声明但解析为 Done 而非成功`() {
        val d = UniversalExperienceLoop.parseDecision("{\"action\":\"done\",\"text\":\"已看到设置页\"}")
        assertTrue(d is UniversalExperienceLoop.Decision.Done)
        assertEquals("已看到设置页", (d as UniversalExperienceLoop.Decision.Done).summary)
        assertTrue(UniversalExperienceLoop.learn(
            UniversalExperienceLoop.Understanding(emptyList(), emptyList(), emptyList(), emptyList(), null, emptySet()),
            "打开设置", d, "待验收"
        ).contains("待独立验收"))
    }
}
