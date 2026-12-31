package com.shadow.allthings.runtime

import com.shadow.allthings.core.AgentPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对标 Droidrun / MobileAgent / AppAgent 的通用手机自动化紧反馈环。 */
class UniversalAgentLoopTest {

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
    fun `单步闭环观察执行反思记录阶段齐全`() {
        val loop = UniversalAgentLoop("把这条消息回复给对方")
        loop.verify().let { assertTrue(it.isEmpty()) }
        assertEquals(AgentPhase.OBSERVE, loop.observe(understanding(listOf("公屏", "发送"), listOf("发送"))).phase)
        val p = loop.prompt()
        assertTrue(p.contains("把这条消息回复给对方"))
        assertTrue(p.contains("不使用任何固定坐标脚本"))
        val e = loop.execute("{\"action\":\"tap\",\"label\":\"发送\"}")
        assertEquals(AgentPhase.EXECUTE, e.phase)
        assertTrue(e.decision is UniversalExperienceLoop.Decision.Tap)
        val r = loop.reflect(understanding(listOf("公屏", "已发送"), listOf("已发送")), 500L)
        assertEquals(AgentPhase.REFLECT, r.phase)
        assertTrue(r.diff?.changed == true)
        val rec = loop.record("发送成功")
        assertEquals(AgentPhase.RECORD, rec.phase)
        assertTrue(loop.learnedSkills().isNotEmpty())
        assertEquals(AgentPhase.DONE, loop.finish().phase)
        assertEquals(1, loop.stepCount())
    }

    @Test
    fun `界面无变化触发动态重规划而不是假装成功`() {
        val loop = UniversalAgentLoop("找到设置入口")
        val u = understanding(listOf("首页"), listOf("首页"))
        loop.observe(u)
        loop.execute("{\"action\":\"wait\"}")
        val r = loop.reflect(u, 500L)
        assertTrue(r.reason!!.contains("重规划"))
        assertEquals(1, loop.replanCount())
        assertTrue(loop.metrics().contains("replans=1"))
    }

    @Test
    fun `连续无效动作安全终止`() {
        val loop = UniversalAgentLoop("打开某个页面")
        val u = understanding(listOf("未变化"))
        loop.observe(u)
        repeat(5) {
            loop.execute("{\"action\":\"wait\"}")
            loop.reflect(u, 500L)
        }
        assertEquals(AgentPhase.DONE, loop.phase)
        assertTrue(loop.history().last().reason!!.contains("安全终止"))
    }

    @Test
    fun `命中验证码人脸支付立即暂停交还用户`() {
        val loop = UniversalAgentLoop("完成登录")
        val u = understanding(listOf("请输入验证码")).copy(
            sensitive = setOf(UniversalExperienceLoop.Sensitive.Captcha)
        )
        val s = loop.observe(u)
        assertEquals(AgentPhase.PAUSED, s.phase)
        assertTrue(s.decision is UniversalExperienceLoop.Decision.Pause)
        assertEquals(AgentPhase.PAUSED, loop.execute("{\"action\":\"tap\",\"label\":\"确定\"}").phase)
    }

    @Test
    fun `差分能识别新增与消失的语义锚点`() {
        val a = ScreenFrame(understanding(listOf("首页"), listOf("搜索", "我的")))
        val b = ScreenFrame(understanding(listOf("搜索结果"), listOf("返回", "我的")))
        val d = AgentStateDiff.compare(a, b)
        assertTrue(d.changed)
        assertTrue(d.textChanged)
        assertTrue(d.addedLabels.contains("返回"))
        assertTrue(d.removedLabels.contains("搜索"))
        assertTrue(d.summary().contains("changed=true"))
    }
}
