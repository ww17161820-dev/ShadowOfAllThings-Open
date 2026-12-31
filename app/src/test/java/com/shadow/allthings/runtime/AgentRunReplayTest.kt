package com.shadow.allthings.runtime

import com.shadow.allthings.core.AgentPhase
import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.omni.JournalRunStatus
import com.shadow.allthings.omni.JournalStepStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 逐步可回放账本：真实接进通用闭环，且失败点可精确定位。 */
class AgentRunReplayTest {

    private fun understanding(texts: List<String>, anchors: List<String> = emptyList(),
                              sensitive: Set<UniversalExperienceLoop.Sensitive> = emptySet()) =
        UniversalExperienceLoop.Understanding(
            texts = texts,
            iconLabels = emptyList(),
            anchors = anchors.mapIndexed { i, s -> UniversalExperienceLoop.Anchor(s, 0.1f * (i + 1), 0.2f) },
            chatMessages = emptyList(),
            inputBox = null,
            sensitive = sensitive
        )

    @Test
    fun `闭环每一步都实时落运行账本且可逐步回放`() {
        DurableRunJournal.resetForTest()
        val replay = AgentRunReplay("把这条消息回复给对方")
        val loop = UniversalAgentLoop("把这条消息回复给对方", replay = replay)
        loop.observe(understanding(listOf("公屏", "发送"), listOf("发送")))
        loop.prompt()
        loop.execute("{\"action\":\"tap\",\"label\":\"发送\"}")
        loop.reflect(understanding(listOf("公屏", "已发送"), listOf("已发送")), 500L)
        loop.record("发送成功")
        loop.finish()

        assertEquals(loop.history().size, replay.stepCount())
        assertEquals(loop.history().size, replay.replay().size)
        assertTrue(replay.replay().first().startsWith("#0"))
        assertTrue(replay.receipt().contains(replay.runId))
        assertTrue(replay.phaseCoverage().containsAll(
            listOf("OBSERVE", "EXECUTE", "REFLECT", "RECORD", "DONE")))
        assertNull(replay.failurePoint())
        assertTrue(replay.verify().isEmpty())
        assertTrue(loop.verify().isEmpty())
        assertEquals(JournalRunStatus.COMPLETED, DurableRunJournal.get(replay.runId)?.status)
        assertTrue(DurableRunJournal.get(replay.runId)?.steps.orEmpty().any {
            it.verification.name == "VERIFIED" && it.accepted
        })
        DurableRunJournal.resetForTest()
    }

    @Test
    fun `敏感场景暂停被记录为失败点且可从历史补录`() {
        DurableRunJournal.resetForTest()
        val replay = AgentRunReplay("完成登录")
        val loop = UniversalAgentLoop("完成登录", replay = replay)
        val paused = loop.observe(
            understanding(listOf("登录", "支付"), listOf("登录"),
                sensitive = setOf(UniversalExperienceLoop.Sensitive.Payment))
        )
        assertEquals(AgentPhase.PAUSED, paused.phase)
        val point = replay.failurePoint()
        assertNotNull(point)
        assertTrue(point!!.second.contains("敏感"))
        assertEquals(JournalStepStatus.WAITING_INPUT,
            DurableRunJournal.get(replay.runId)?.steps?.get(point.first)?.status)
        assertTrue(replay.replay().any { it.contains("暂停") })

        val rebuilt = AgentRunReplay.fromHistory("完成登录", loop.history())
        assertEquals(loop.history().size, rebuilt.replay().size)
        assertNotNull(rebuilt.failurePoint())
        assertTrue(rebuilt.receipt().contains(rebuilt.runId))
        DurableRunJournal.resetForTest()
    }

    @Test
    fun `无效动作被标记为未验证不冒充成功轨迹`() {
        DurableRunJournal.resetForTest()
        val replay = AgentRunReplay("找到设置入口")
        val loop = UniversalAgentLoop("找到设置入口", replay = replay)
        val u = understanding(listOf("首页"), listOf("首页"))
        loop.observe(u)
        loop.execute("{\"action\":\"tap\",\"label\":\"首页\"}")
        loop.reflect(u, 300L)
        val steps = DurableRunJournal.get(replay.runId)?.steps.orEmpty()
        assertTrue(steps.any { it.status == JournalStepStatus.DONE && !it.accepted })
        assertTrue(replay.replay().any { it.contains("changed=false") })
        assertTrue(replay.verify().isEmpty())
        DurableRunJournal.resetForTest()
    }
}
