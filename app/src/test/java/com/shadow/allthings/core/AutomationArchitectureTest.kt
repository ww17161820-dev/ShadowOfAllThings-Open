package com.shadow.allthings.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 全世界开源对标的手机自动化架构契约不变量。 */
class AutomationArchitectureTest {

    @Test
    fun `开源对标架构自检零问题`() {
        assertTrue(AutomationArchitecture.verify().isEmpty())
    }

    @Test
    fun `对标覆盖龙虾与手机端主流开源项目`() {
        val projects = BenchmarkOrigin.entries.map { it.project }.toSet()
        listOf("OpenClaw", "AppAgent", "Droidrun", "Mobile-Agent v2/v3", "AutoDroid", "UI-TARS", "AndroidWorld")
            .forEach { assertTrue("缺少对标 $it", projects.contains(it)) }
        assertTrue(BenchmarkOrigin.entries.size >= 12)
        BenchmarkOrigin.entries.forEach {
            assertTrue(it.idea.isNotBlank())
            assertTrue(it.ourLanding.isNotBlank())
        }
    }

    @Test
    fun `单动作紧反馈闭环阶段完整且敏感动作暂停`() {
        val phases = AgentPhase.entries
        assertEquals(AgentPhase.OBSERVE, phases.first())
        assertEquals(AgentPhase.DONE, phases.last())
        assertTrue(phases.contains(AgentPhase.REFLECT))
        assertTrue(phases.contains(AgentPhase.RECORD))
        assertTrue(phases.contains(AgentPhase.PAUSED))
        assertTrue(AutomationArchitecture.SINGLE_ACTION_PER_STEP)
        assertTrue(AutomationArchitecture.MAX_REPLAN_PER_TASK > 0)
        assertTrue(AutomationArchitecture.STABILIZE_MS > 0)
    }

    @Test
    fun `丝滑预算与自动化架构交叉一致`() {
        assertTrue(SmoothRuntime.verify().isEmpty())
        assertTrue(SmoothRuntime.voiceFirstAudioBudgetMs() <= SmoothRuntime.VOICE_FIRST_AUDIO_TARGET_MS)
        assertTrue(SmoothRuntime.budget(SmoothStage.VOICE_BARGE_IN).budgetMs <=
            com.shadow.allthings.voice.VoiceDuplex.TARGET_BARGE_IN_MS)
        assertTrue(SmoothRuntime.resolve(true, true, 90, false, 0).tier == SmoothnessTier.FULL)
        assertTrue(SmoothRuntime.resolve(false, true, 90, false, 0).tier == SmoothnessTier.SAVER)
        assertTrue(SmoothRuntime.resolve(true, true, 10, false, 0).tier == SmoothnessTier.SAVER)
    }

    @Test
    fun `摘要可读且不含空落地项`() {
        val s = AutomationArchitecture.summary()
        assertTrue(s.contains("OpenClaw"))
        assertTrue(s.contains("Droidrun"))
        assertTrue(s.contains("单动作紧反馈"))
        assertTrue(SmoothRuntime.summary().contains("语音流式"))
    }
}
