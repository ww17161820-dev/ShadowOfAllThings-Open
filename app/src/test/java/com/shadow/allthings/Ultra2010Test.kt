package com.shadow.allthings

import com.shadow.allthings.bus.AutomationEventBus
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.planner.SymbolicPlanner
import com.shadow.allthings.runtime.AutonomousLoop
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.skill.SkillBinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.0.1-ultra：唯一权威源 / 语义高危 / 沙箱 / 事件总线 / 自主闭环 验收测试。 */
class Ultra2010Test {

    // ---------------- 唯一权威数据源 ----------------

    @Test
    fun `hub keeps preset and self-built skills separated`() {
        GlobalUiStateHub.resetForTest()
        val s = GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Counts(selfSkills = 7, sevenLibrary = 588438, encyclopedia = 420000, careers = 14640)
        )
        assertEquals(GlobalUiStateHub.PRESET_SKILL_COUNT, s.presetSkills)
        assertEquals(7, s.selfSkills)
        assertEquals(9588, s.skillTotal)
        assertEquals(588438, s.sevenLibraryCount)
        assertEquals(420000, s.encyclopediaCount)
        assertEquals(1008438, s.knowledgeTotal)
        assertEquals(14640, s.careerCount)
        assertEquals(GlobalUiStateHub.Phase.READY, s.phase)
    }

    @Test
    fun `hub unifies a11y state and task readiness`() {
        GlobalUiStateHub.resetForTest()
        GlobalUiStateHub.reduce(GlobalUiStateHub.Action.A11yChanged(true, "已授权"))
        val busy = GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Task("合成技能", ready = false, detail = "执行中"))
        assertTrue(busy.a11yGranted)
        assertTrue(busy.task.busy)
        val done = GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Task("合成技能", ready = true))
        assertFalse(done.task.busy)
        assertTrue(done.revision > busy.revision)
    }

    @Test
    fun `hub reports empty and error phases`() {
        GlobalUiStateHub.resetForTest()
        val empty = GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Counts(sevenLibrary = 0, encyclopedia = 0))
        assertEquals(GlobalUiStateHub.Phase.EMPTY, empty.phase)
        GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Fail("镜像损坏"))
        assertEquals(GlobalUiStateHub.Phase.ERROR, GlobalUiStateHub.current.phase)
        assertEquals("镜像损坏", GlobalUiStateHub.current.error)
        GlobalUiStateHub.resetForTest()
    }

    // ---------------- 高危语义 ----------------

    @Test
    fun `opening alipay must stay green`() {
        assertNull(HighRiskPolicy.classify("打开支付宝"))
        assertNull(HighRiskPolicy.classify("查一下支付宝余额"))
        assertNull(HighRiskPolicy.classify("启动微信支付"))
        assertTrue(HighRiskPolicy.isGreenLight("打开支付宝"))
    }

    @Test
    fun `real funds transfer still requires confirmation`() {
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("帮我转账 100 元给妈妈"))
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("扫码付款 88 元"))
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("清空数据库"))
        assertEquals(HighRiskKind.UNSIGNED_LOWLEVEL, HighRiskPolicy.classify("未签名强行接入底层通道"))
        assertNull(HighRiskPolicy.classify("打开微信"))
    }

    // ---------------- 沙箱静态度量 ----------------

    @Test
    fun `script guard blocks python introspection and js prototype escape`() {
        assertFalse(ScriptGuard.inspect("x = ().__class__.__bases__[0].__subclasses__()", "python").allowed)
        assertFalse(ScriptGuard.inspect("var c = this.constructor.constructor('return 1')()", "js").allowed)
        assertFalse(ScriptGuard.inspect("Java.type('java.lang.Runtime')", "js").allowed)
        // 注释与字符串里的说明不算越权
        assertTrue(ScriptGuard.inspect("# 不要写 __class__ 这种东西\nprint(1+1)", "python").allowed)
        assertTrue(ScriptGuard.inspect("var s = 'constructor.constructor'; console.log(s.length)", "js").allowed)
    }

    // ---------------- 无人值守事件总线 ----------------

    @Test
    fun `automation bus matches trigger conditions`() {
        val netEvent = AutomationEventBus.Event(AutomationEventBus.Kind.NETWORK, "system", online = true)
        assertTrue(AutomationEventBus.satisfied("manual|net=online", netEvent))
        assertFalse(AutomationEventBus.satisfied("manual|net=offline", netEvent))

        val battery = AutomationEventBus.Event(AutomationEventBus.Kind.BATTERY, "system", batteryPercent = 18, charging = false)
        assertTrue(AutomationEventBus.satisfied("manual|battery<=20", battery))
        assertFalse(AutomationEventBus.satisfied("manual|battery>=80", battery))

        val notification = AutomationEventBus.Event(AutomationEventBus.Kind.NOTIFICATION, "notification", "打卡提醒")
        assertTrue(AutomationEventBus.satisfied("manual|notify=打卡", notification))

        val appSwitch = AutomationEventBus.Event(AutomationEventBus.Kind.APP_SWITCH, "a11y", packageName = "com.tencent.mm")
        assertTrue(AutomationEventBus.satisfied("manual|app=tencent", appSwitch))
        AutomationEventBus.resetForTest()
    }

    // ---------------- 自主闭环：验真失败必须回滚 ----------------

    @Test
    fun `autonomous loop replans then compensates in reverse order`() {
        val acted = ArrayList<ActionStep>()
        val hooks = object : AutonomousLoop.Hooks {
            var attempts = 0
            override suspend fun observe(): AutonomousLoop.Observation =
                AutonomousLoop.Observation("fp$attempts", "com.demo")
            override suspend fun plan(
                goal: String,
                observation: AutonomousLoop.Observation?,
                attempt: Int
            ): AutonomousLoop.Plan {
                attempts = attempt
                return AutonomousLoop.Plan(
                    listOf(
                        ActionStep(ActionType.TAP_TEXT, target = "按钮$attempt")
                    )
                )
            }
            override suspend fun act(step: ActionStep): com.shadow.allthings.data.ActionResult {
                acted.add(step)
                return com.shadow.allthings.data.ActionResult(true, "ok")
            }
            override suspend fun verify(goal: String, observation: AutonomousLoop.Observation?) = false
            override fun compensate(step: ActionStep) = ActionStep(ActionType.BACK)
        }
        val outcome = kotlinx.coroutines.runBlocking { AutonomousLoop.run("完成目标", hooks, maxAttempts = 3) }
        assertFalse(outcome.ok)
        assertEquals(3, outcome.attempts)
        // 每轮 1 步执行 + 1 步补偿，共 6 次动作
        assertEquals(6, acted.size)
        assertEquals(ActionType.BACK, acted.last().type)
        assertTrue(outcome.compensation.size == 3)
    }

    // ---------------- 占位符与符号规划 ----------------

    @Test
    fun `skill binder reports unresolved placeholders instead of stale values`() {
        val rendered = SkillBinder.render(
            listOf(ActionStep(ActionType.OPEN_APP, target = "{{app}}")),
            goal = "随便说一句"
        )
        assertTrue(SkillBinder.unresolved(rendered).contains("app"))
        val filled = SkillBinder.render(
            listOf(ActionStep(ActionType.OPEN_APP, target = "{{app}}")),
            goal = "打开设置"
        )
        assertTrue(SkillBinder.unresolved(filled).isEmpty())
    }

    @Test
    fun `symbolic planner never fabricates form values`() {
        val fields = listOf(
            SymbolicPlanner.FormField("name", SymbolicPlanner.FieldType.TEXT),
            SymbolicPlanner.FormField("phone", SymbolicPlanner.FieldType.PHONE)
        )
        assertNull(SymbolicPlanner.solveCsp(fields))
        val plan = SymbolicPlanner.plan("帮我填个表", formFields = fields)
        assertTrue(plan.steps.isEmpty())
        assertTrue(plan.needsClarification?.contains("name") == true)
    }
}
