package com.shadow.allthings.planner

import com.shadow.allthings.automation.Reflector
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三层规划链：候选 → 符号校验（补前置）→ 执行；失败按标准枚举重规划，最多 2 次后移交人工。
 */
class LayeredPlannerTest {

    private val facts = ScreenFacts(
        packageName = "com.tencent.mm",
        texts = listOf("微信", "发送"),
        hasEditable = true,
        installedApps = listOf("com.tencent.mm", "com.taobao.taobao")
    )

    @Test
    fun `屏上没有目标时先补一步滚动而不是硬点`() {
        val plan = LayeredPlanner.plan(
            "打开设置项",
            listOf(ActionStep(ActionType.TAP_TEXT, target = "设置")),
            facts
        )
        assertTrue(plan.executable)
        assertEquals(2, plan.steps.size)
        assertEquals(ActionType.SCROLL_FORWARD, plan.steps.first().type)
        assertEquals(ActionType.TAP_TEXT, plan.steps.last().type)
        assertEquals(1, plan.inserted.size)
    }

    @Test
    fun `屏上已有目标不重复补前置`() {
        val plan = LayeredPlanner.plan(
            "发消息",
            listOf(ActionStep(ActionType.TAP_TEXT, target = "发送")),
            facts
        )
        assertEquals(1, plan.steps.size)
        assertTrue(plan.inserted.isEmpty())
    }

    @Test
    fun `没有可输入控件时先点输入框`() {
        val plan = LayeredPlanner.plan(
            "填手机号",
            listOf(ActionStep(ActionType.INPUT_TEXT, target = "手机号", value = "13800000000")),
            facts.copy(hasEditable = false, texts = listOf("微信"))
        )
        assertTrue(plan.executable)
        assertEquals(ActionType.TAP_TEXT, plan.steps.first().type)
        assertEquals(ActionType.INPUT_TEXT, plan.steps.last().type)
    }

    @Test
    fun `空输入与未安装应用直接驳回`() {
        val rejected = LayeredPlanner.plan(
            "乱填",
            listOf(
                ActionStep(ActionType.INPUT_TEXT, target = "手机号", value = ""),
                ActionStep(ActionType.OPEN_APP, target = "com.not.installed"),
                ActionStep(ActionType.OPEN_URL, target = "ftp://example.com")
            ),
            facts
        )
        assertFalse(rejected.executable)
        assertEquals(3, rejected.rejected.size)
        assertTrue(rejected.report().contains("驳回"))
    }

    @Test
    fun `超出最大步数的候选被拒绝`() {
        val plan = LayeredPlanner.plan(
            "两步",
            listOf(
                ActionStep(ActionType.BACK),
                ActionStep(ActionType.HOME)
            ),
            facts,
            maxSteps = 1
        )
        assertEquals(1, plan.steps.size)
        assertEquals(1, plan.rejected.size)
        assertTrue(plan.rejected.first().reason.contains("最大步数"))
    }

    @Test
    fun `找不到控件时换识屏点击`() {
        val replan = LayeredPlanner.replan(
            ActionStep(ActionType.TAP_TEXT, target = "确定"),
            Reflector.FailureCause.ELEMENT_NOT_FOUND,
            attempt = 1
        )
        assertFalse(replan.handToHuman)
        assertEquals(ActionType.TAP_VISION_TEXT, replan.step?.type)
        assertEquals("确定", replan.step?.target)
    }

    @Test
    fun `无变化时升级为模板或视觉`() {
        val fromText = LayeredPlanner.replan(
            ActionStep(ActionType.TAP_TEXT, target = "确定"),
            Reflector.FailureCause.NO_EFFECT,
            attempt = 1
        )
        assertEquals(ActionType.TAP_VISION_TEXT, fromText.step?.type)
        val fromVision = LayeredPlanner.replan(
            ActionStep(ActionType.TAP_VISION_TEXT, target = "确定"),
            Reflector.FailureCause.NO_EFFECT,
            attempt = 1
        )
        assertEquals(ActionType.TAP_TEMPLATE, fromVision.step?.type)
    }

    @Test
    fun `权限不足直接移交人工_重规划超限也移交`() {
        val denied = LayeredPlanner.replan(
            ActionStep(ActionType.TAP_TEXT, target = "确定"),
            Reflector.FailureCause.PERMISSION_DENIED,
            attempt = 1
        )
        assertTrue(denied.handToHuman)
        val exhausted = LayeredPlanner.replan(
            ActionStep(ActionType.TAP_TEXT, target = "确定"),
            Reflector.FailureCause.TIMEOUT,
            attempt = 3,
            maxReplan = 2
        )
        assertTrue(exhausted.handToHuman)
    }

    @Test
    fun `失败归因覆盖五类标准枚举`() {
        assertEquals(Reflector.FailureCause.ELEMENT_NOT_FOUND, Reflector.causeOf("找不到目标控件"))
        assertEquals(Reflector.FailureCause.NO_EFFECT, Reflector.causeOf("假成功：动作执行了但界面没有任何变化"))
        assertEquals(Reflector.FailureCause.BLOCKED_BY_POPUP, Reflector.causeOf("疑似弹窗遮挡"))
        assertEquals(Reflector.FailureCause.PERMISSION_DENIED, Reflector.causeOf("无障碍服务未开启"))
        assertEquals(Reflector.FailureCause.TIMEOUT, Reflector.causeOf("等待超时"))
        assertEquals(Reflector.FailureCause.UNKNOWN, Reflector.causeOf("别的问题"))
    }

    @Test
    fun `重规划一次后成功`() = runBlocking {
        var calls = 0
        val runner = LayeredRunner(
            facts = { facts },
            execute = { step ->
                calls++
                if (step.type == ActionType.TAP_TEXT) "找不到目标：确定" else null
            }
        )
        val outcome = runner.run("点确认", listOf(ActionStep(ActionType.TAP_TEXT, target = "发送")))
        assertTrue(outcome.detail, outcome.ok)
        assertEquals(2, outcome.attempts)
        assertEquals(2, calls)
        assertTrue(outcome.trace.any { it.contains("ELEMENT") || it.contains("换") })
    }

    @Test
    fun `连续失败最终移交人工并留痕`() = runBlocking {
        val runner = LayeredRunner(
            facts = { facts },
            execute = { "找不到目标：" + it.target },
            maxReplan = 2
        )
        val outcome = runner.run("点确button", listOf(ActionStep(ActionType.TAP_TEXT, target = "发送")))
        assertFalse(outcome.ok)
        assertEquals(3, outcome.attempts)
        assertTrue(outcome.detail.contains("移交人工"))
        assertTrue(outcome.trace.size >= 4)
    }

    @Test
    fun `权限失败不浪费重试次数`() = runBlocking {
        val runner = LayeredRunner(facts = { facts }, execute = { "无障碍服务未开启" })
        val outcome = runner.run("点发送", listOf(ActionStep(ActionType.TAP_TEXT, target = "发送")))
        assertFalse(outcome.ok)
        assertEquals(1, outcome.attempts)
        assertTrue(outcome.detail.contains("移交人工"))
    }

    @Test
    fun `计划不可执行时不做任何动作`() = runBlocking {
        var calls = 0
        val runner = LayeredRunner(facts = { facts }, execute = { calls++; null })
        val outcome = runner.run("打开不存在的应用", listOf(ActionStep(ActionType.OPEN_APP, target = "com.not.installed")))
        assertFalse(outcome.ok)
        assertEquals(0, calls)
        assertEquals(0, outcome.attempts)
    }
}
