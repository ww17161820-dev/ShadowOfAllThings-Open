package com.shadow.allthings

import com.shadow.allthings.digital.ActionAttemptOutcome
import com.shadow.allthings.digital.ActionRecovery
import com.shadow.allthings.digital.ActionSpec
import com.shadow.allthings.digital.BodySnapshot
import com.shadow.allthings.digital.DigitalLifeController
import com.shadow.allthings.digital.DigitalLifeState
import com.shadow.allthings.digital.DigitalPersona
import com.shadow.allthings.digital.DigitalPlanner
import com.shadow.allthings.digital.LifePhase
import com.shadow.allthings.digital.RecoveryKind
import com.shadow.allthings.digital.ScreenCriterion
import com.shadow.allthings.digital.StepStatus
import com.shadow.allthings.digital.TaskStatus
import com.shadow.allthings.digital.UnifiedScreenState
import com.shadow.allthings.digital.VerifiedActionLoop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DigitalLifeTest {

    @Test
    fun `博士人格会先追问信息不足并统一为冷静口吻`() {
        assertTrue(DigitalPersona.clarifyQuestion("打开")!!.contains("请说明要打开"))
        assertTrue(DigitalPersona.clarifyQuestion("搜索。")!!.contains("请说明要查询"))
        assertTrue(DigitalPersona.clarifyQuestion("发消息")!!.contains("发送对象"))
        assertNull(DigitalPersona.clarifyQuestion("打开设置"))
        assertNull(DigitalPersona.clarifyQuestion("帮我查知识库：协程"))

        val styled = DigitalPersona.style("✅ 已打开设置")
        assertTrue(styled.startsWith("完成："))
        assertTrue(DigitalPersona.style("没听清要跑哪个工具，再说一次？").contains("工具编号"))
        assertTrue(DigitalPersona.style("没听清你说什么").contains("信息不足"))
        assertTrue(DigitalPersona.greeting().contains("博士"))
    }

    @Test
    fun `生命阶段由真实活动与身体状态共同推导`() {
        val healthy = BodySnapshot(batteryPercent = 88, availableMemMb = 1800, online = true, accessibilityReady = true)
        val tired = BodySnapshot(batteryPercent = 9, availableMemMb = 1800, online = true)
        assertEquals(
            LifePhase.LISTENING,
            DigitalLifeState.derivePhase(false, false, true, false, null, healthy)
        )
        assertEquals(LifePhase.THINKING, DigitalLifeState.derivePhase(true, false, false, false, null, healthy))
        assertEquals(LifePhase.ACTING, DigitalLifeState.derivePhase(false, true, false, false, null, healthy))
        assertEquals(LifePhase.SPEAKING, DigitalLifeState.derivePhase(false, false, false, true, null, healthy))
        assertEquals(LifePhase.TIRED, DigitalLifeState.derivePhase(false, false, false, false, null, tired))

        val failed = DigitalPlanner.plan(
            "打开设置", listOf(ActionSpec("OPEN_APP", "设置"))
        )!!.finish(false, "失败")
        assertEquals(LifePhase.ERROR, DigitalLifeState.derivePhase(false, false, false, false, failed, healthy))
        val done = failed.finish(true, "完成")
        assertEquals(LifePhase.DONE, DigitalLifeState.derivePhase(false, false, false, false, done, healthy))
    }

    @Test
    fun `规则规划器把动作拆成可验证步骤`() {
        val task = DigitalPlanner.plan(
            "打开设置并连接 WLAN",
            actions = listOf(
                ActionSpec("OPEN_APP", "设置"),
                ActionSpec("TAP_TEXT", "WLAN", expect = "WLAN")
            )
        )
        assertNotNull(task)
        assertEquals(2, task!!.steps.size)
        assertTrue(task.steps[0].criterion.contains("界面"))
        assertTrue(task.steps[1].criterion.contains("WLAN"))
        assertNull(DigitalPlanner.plan("你好", intent = "GREETING"))

        val skill = DigitalPlanner.plan("用上次的方法打开设置", skillTitle = "打开设置")
        assertEquals(1, skill!!.steps.size)
        assertTrue(skill.title.contains("上次"))
        val script = DigitalPlanner.plan("运行 python 打印时间", hasScript = true, scriptRuntime = "python")
        assertTrue(script!!.steps[0].title.contains("python"))
        val schedule = DigitalPlanner.plan("每天 8:00 发日报", hasSchedule = true, scheduleDaily = true)
        assertTrue(schedule!!.steps[1].title.contains("每天"))
    }

    @Test
    fun `统一屏幕状态融合页面与弹窗加载特征并可校验成功条件`() {
        val obs = UnifiedScreenState.from(
            packageName = "com.android.settings",
            labels = listOf("WLAN", "蓝牙", "取消", "允许"),
            clickableCount = 3,
            editableCount = 0,
            fingerprint = "fp-1"
        )
        assertEquals("系统设置", obs.pageName)
        assertTrue(obs.summary.contains("系统设置"))
        assertTrue(obs.hasDialog)
        assertFalse(obs.loading)
        assertTrue(ScreenCriterion("com.android.settings", mustContain = listOf("WLAN")).verify(obs))
        assertFalse(ScreenCriterion(forbidContain = listOf("允许")).verify(obs))
        assertTrue(UnifiedScreenState.from("com.tencent.mm", listOf("正在加载"), 0, 0, "fp").loading)
        assertFalse(ScreenCriterion(mustContain = listOf("不存在的文字")).verify(obs))
        assertFalse(ScreenCriterion(mustContain = listOf("WLAN")).verify(null))
    }

    @Test
    fun `动作恢复策略区分权限清库与界面假成功`() {
        val permission = ActionRecovery.classify("无障碍服务未开启：请先开启", verified = false, ok = false)
        assertEquals(RecoveryKind.PERMISSION, permission.kind)
        assertFalse(permission.retryable)
        assertTrue(permission.advice.contains("无障碍"))

        val noEffect = ActionRecovery.classify("假成功：动作执行了但界面没有任何变化", verified = false, ok = false)
        assertEquals(RecoveryKind.NO_EFFECT, noEffect.kind)
        assertTrue(noEffect.retryable)

        val missing = ActionRecovery.classify("未找到目标控件", verified = false, ok = false)
        assertEquals(RecoveryKind.NOT_FOUND, missing.kind)
        assertTrue(missing.retryable)

        val success = ActionRecovery.classify("已打开设置", verified = true, ok = true)
        assertEquals(RecoveryKind.NONE, success.kind)
        assertEquals("已完成", success.label)
        assertTrue(ActionRecovery.report("打开设置", "已打开设置", verified = true, ok = true).startsWith("已完成："))
        assertTrue(ActionRecovery.report("打开设置", "假成功：界面没有变化", verified = false, ok = false).contains("建议"))
    }

    @Test
    fun `总控管理任务生命周期与眼睛状态`() {
        val controller = DigitalLifeController()
        val plan = DigitalPlanner.plan("打开设置", listOf(ActionSpec("OPEN_APP", "设置")))!!
        val started = controller.begin(plan)
        assertEquals(StepStatus.ACTIVE, started.steps[0].status)
        assertEquals(0f, started.progress, 0.001f)

        val advice = controller.applyActionResult(false, "假成功：界面没有变化", verified = false)
        assertEquals(RecoveryKind.NO_EFFECT, advice.kind)
        assertEquals(TaskStatus.FAILED, controller.task!!.status)
        assertEquals(StepStatus.FAILED, controller.task!!.steps[0].status)
        assertTrue(controller.lastAdvice.contains("重试"))

        controller.begin(plan)
        controller.applyActionResult(true, "已打开设置", verified = true)
        assertEquals(TaskStatus.DONE, controller.task!!.status)
        assertEquals(1f, controller.task!!.progress, 0.001f)
        assertEquals(StepStatus.DONE, controller.task!!.steps[0].status)

        val obs = UnifiedScreenState.from("com.android.settings", listOf("设置"), 1, 0, "fp")
        controller.observeScreen(obs)
        assertTrue(controller.screenNote.contains("系统设置"))
        controller.observeScreen(null)
        assertTrue(controller.screenNote.contains("未读取"))

        val inactive = DigitalLifeController()
        assertNull(inactive.finishIfActive(true, "没有活动任务"))
        inactive.begin(plan)
        assertNotNull(inactive.finishIfActive(true, "已完成", verified = true))
        assertEquals(TaskStatus.DONE, inactive.task!!.status)
        assertNull(inactive.finishIfActive(false, "重复落结果不会覆盖"))
        assertEquals(TaskStatus.DONE, inactive.task!!.status)
    }

    @Test
    fun `真实动作闭环按界面文字校验并只在安全动作上重试一次`() = runBlocking {
        val loop = VerifiedActionLoop(maxAttempts = 2, retryDelayMs = 0, pause = {})
        val target = listOf(ActionSpec("TAP_TEXT", "WLAN", expect = "WLAN"))
        val page1 = UnifiedScreenState.from("com.android.settings", listOf("设置"), 1, 0, "fp-1")
        val page2 = UnifiedScreenState.from("com.android.settings", listOf("设置", "WLAN"), 2, 0, "fp-2")
        var calls = 0
        val retried = loop.run(
            title = "打开 WLAN",
            actions = target,
            observe = { if (calls >= 2) page2 else page1 },
            execute = {
                calls++
                ActionAttemptOutcome(true, "点击完成", verified = false)
            }
        )
        assertTrue(retried.ok)
        assertTrue(retried.verified)
        assertEquals(2, retried.attempts)
        assertTrue(retried.report.contains("第 2 次"))

        // 有副作用的动作（发消息）校验失败时绝不整链重跑来重复发送
        var chatCalls = 0
        val chat = loop.run(
            title = "给张三发消息",
            actions = listOf(ActionSpec("CHAT", "张三", expect = "已发送")),
            observe = { page1 },
            execute = {
                chatCalls++
                ActionAttemptOutcome(true, "已发送", verified = false)
            }
        )
        assertFalse(chat.ok)
        assertEquals(1, chat.attempts)
        assertEquals(1, chatCalls)
        assertEquals(RecoveryKind.NO_EFFECT, chat.advice.kind)

        // 没有 expect 的视觉动作：界面指纹完全没变，同样判假成功
        var visualCalls = 0
        val same = UnifiedScreenState.from("com.android.settings", listOf("设置"), 1, 0, "same")
        val noEffect = loop.run(
            title = "点击设置",
            actions = listOf(ActionSpec("TAP_TEXT", "设置")),
            observe = { same },
            execute = {
                visualCalls++
                ActionAttemptOutcome(true, "点击完成", verified = false)
            }
        )
        assertFalse(noEffect.ok)
        assertEquals(2, visualCalls)
        assertEquals(2, noEffect.attempts)
        assertEquals(RecoveryKind.NO_EFFECT, noEffect.advice.kind)
        assertTrue(noEffect.report.contains("建议"))
    }

    @Test
    fun `失败归类区分界面无法确认与真正的高风险确认`() {
        val unverified = ActionRecovery.classify("未找到可验证界面，无法确认「WLAN」", verified = false, ok = false)
        assertEquals(RecoveryKind.NOT_FOUND, unverified.kind)
        assertTrue(unverified.retryable)

        val risk = ActionRecovery.classify("检测到高风险：转账资金，需要本机确认后执行", verified = false, ok = false)
        assertEquals(RecoveryKind.RISK, risk.kind)
        assertFalse(risk.retryable)
    }

    @Test
    fun `界面校验只看最终期望，且高风险动作不自动重试`() = runBlocking {
        val loop = VerifiedActionLoop(maxAttempts = 2, retryDelayMs = 0, pause = {})
        val before = UnifiedScreenState.from("com.tencent.mm", listOf("微信"), 1, 0, "fp-1")
        val after = UnifiedScreenState.from("com.tencent.mm", listOf("发现", "朋友圈"), 2, 0, "fp-2")
        var calls = 0
        val multi = loop.run(
            title = "打开微信并进入发现",
            actions = listOf(
                ActionSpec("OPEN_APP", "微信", expect = "微信"),
                ActionSpec("TAP_TEXT", "发现", expect = "发现")
            ),
            observe = { if (calls >= 1) after else before },
            execute = {
                calls++
                ActionAttemptOutcome(true, "已进入发现", verified = false)
            }
        )
        assertTrue(multi.ok)
        assertTrue(multi.verified)
        assertEquals(1, multi.attempts)

        var riskyCalls = 0
        val risky = loop.run(
            title = "确认支付",
            actions = listOf(ActionSpec("TAP_TEXT", "确认支付", expect = "支付成功")),
            observe = { before },
            execute = {
                riskyCalls++
                ActionAttemptOutcome(true, "已点击", verified = false)
            },
            allowRetry = false
        )
        assertFalse(risky.ok)
        assertEquals(1, risky.attempts)
        assertEquals(1, riskyCalls)
    }

    @Test
    fun `眼睛观察状态与任务推进边界保持一致`() {
        val controller = DigitalLifeController()
        assertFalse(controller.hasObservation)
        val obs = UnifiedScreenState.from("com.android.settings", listOf("设置"), 1, 0, "fp")
        controller.observeScreen(obs)
        assertTrue(controller.hasObservation)
        controller.observeScreen(null)
        assertFalse(controller.hasObservation)

        val task = DigitalPlanner.plan(
            "打开设置并滑动",
            actions = listOf(ActionSpec("OPEN_APP", "设置"), ActionSpec("SWIPE", "向下"))
        )!!
        val started = task.markActive(0)
        val next = started.markActive(1)
        assertEquals(StepStatus.DONE, next.steps[0].status)
        assertEquals(StepStatus.ACTIVE, next.steps[1].status)
        assertEquals(1, next.activeIndex)
        assertEquals(0.5f, next.progress, 0.001f)
    }

    @Test
    fun `博士口吻改写不改动代码块内容并覆盖滑动成功条件`() {
        val raw = "✅ 已完成\n```kotlin\nval s = \"✅ 没听清\"\n```\n没听清"
        val styled = DigitalPersona.style(raw)
        assertTrue(styled.startsWith("完成："))
        assertTrue(styled.contains("val s = \"✅ 没听清\""))
        assertTrue(styled.contains("信息不足"))
        assertFalse(styled.contains("✅ 已完成"))

        val scroll = DigitalPlanner.plan("下滑屏幕", listOf(ActionSpec("SCROLL_FORWARD", "向下")))!!
        assertFalse(scroll.steps[0].criterion.contains("返回成功"))
        assertTrue(scroll.steps[0].criterion.contains("界面"))
    }
}
