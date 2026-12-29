package com.shadow.allthings

import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.automation.ActionComposer
import com.shadow.allthings.automation.ScreenFingerprint
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.dialog.DialogueStateMachine
import com.shadow.allthings.dialog.NluEngine
import com.shadow.allthings.dialog.NluResult
import com.shadow.allthings.dialog.ShadowIntent
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.swarm.ResourceGuard
import com.shadow.allthings.swarm.ResourceLevel
import com.shadow.allthings.swarm.ResourceSnapshot
import com.shadow.allthings.swarm.SubTaskKind
import com.shadow.allthings.swarm.TaskPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationCoreTest {

    @Test
    fun `动作编译支持多步组合`() {
        val steps = ActionComposer.compose("打开微信然后点击搜索再输入你好")
        assertNotNull(steps)
        val types = steps!!.map { it.type }
        assertTrue(types.contains(ActionType.OPEN_APP))
        assertTrue(types.contains(ActionType.TAP_TEXT))
        assertTrue(types.contains(ActionType.INPUT_TEXT))
        assertEquals(ActionType.INPUT_TEXT, types.last())
    }

    @Test
    fun `动作编译拒绝非指令文本`() {
        assertEquals(null, ActionComposer.compose("今天天气不错"))
        assertEquals(ActionType.BACK, ActionComposer.compose("返回")!!.first().type)
    }

    @Test
    fun `动作链JSON可无损往返`() {
        val steps = listOf(
            ActionStep(ActionType.OPEN_APP, target = "设置"),
            ActionStep(ActionType.TAP_TEXT, target = "搜索", expect = "搜索"),
            ActionStep(ActionType.INPUT_TEXT, value = "你好")
        )
        val decoded = ActionCodec.decode(ActionCodec.encode(steps))
        assertEquals(steps, decoded)
    }

    @Test
    fun `屏幕指纹对内容与包名敏感`() {
        val a = UiElement("设置", "", "id/btn", "Button", true, false, false, true, 0, 0, 100, 50, 3)
        val before = ScreenFingerprint.of("com.android.settings", listOf(a))
        val same = ScreenFingerprint.of("com.android.settings", listOf(a.copy()))
        val changedText = ScreenFingerprint.of("com.android.settings", listOf(a.copy(text = "搜索")))
        val changedPkg = ScreenFingerprint.of("com.tencent.mm", listOf(a))
        assertEquals(before, same)
        assertNotEquals(before, changedText)
        assertNotEquals(before, changedPkg)
    }

    @Test
    fun `任务拆解识别复合子任务`() {
        val plan = TaskPlanner().plan("查一下排障方案并且写脚本验证")
        assertEquals(2, plan.subtasks.size)
        assertEquals(SubTaskKind.KNOWLEDGE, plan.subtasks[0].kind)
        assertEquals(SubTaskKind.SCRIPT, plan.subtasks[1].kind)
    }

    @Test
    fun `资源守卫按电量温度内存降路`() {
        val full = ResourceGuard.policyOf(ResourceSnapshot(80, false, 0, 2048))
        assertEquals(ResourceLevel.FULL, full.level)
        assertEquals(3, full.maxParallel)

        val degraded = ResourceGuard.policyOf(ResourceSnapshot(25, false, 0, 2048))
        assertEquals(ResourceLevel.DEGRADED, degraded.level)
        assertEquals(2, degraded.maxParallel)

        val critical = ResourceGuard.policyOf(ResourceSnapshot(80, false, 3, 2048))
        assertEquals(ResourceLevel.CRITICAL, critical.level)
        assertFalse(critical.allowAutomation)
        assertEquals(1, critical.maxParallel)
    }

    @Test
    fun `脚本闸门拦截越权能力`() {
        assertFalse(ScriptGuard.inspect("import os\nos.system('ls')", "python").allowed)
        assertFalse(ScriptGuard.inspect("print(open('/etc/passwd').read())", "python").allowed)
        assertTrue(ScriptGuard.inspect("print(sum(range(1, 101)))", "python").allowed)
        assertFalse(ScriptGuard.inspect("java.lang.Runtime.getRuntime()", "js").allowed)
        assertTrue(ScriptGuard.inspect("console.log('hi')", "js").allowed)
    }

    @Test
    fun `多轮对话追问与话题切换`() {
        val machine = DialogueStateMachine()
        machine.await(ShadowIntent.SCHEDULE, "time", "几点执行？")
        assertTrue(machine.hasPending())

        val filled = machine.consume(NluResult(ShadowIntent.UNKNOWN, 0.2, raw = "8:30"))
        assertEquals(ShadowIntent.SCHEDULE, filled.intent)
        assertEquals("8:30", filled.slot("time"))
        assertFalse(machine.hasPending())

        machine.await(ShadowIntent.SCHEDULE, "time", "几点执行？")
        val switched = machine.consume(NluResult(ShadowIntent.SEARCH_KB, 0.9, raw = "查知识库：排障"))
        assertEquals(ShadowIntent.SEARCH_KB, switched.intent)
        assertFalse(machine.hasPending())
    }

    @Test
    fun `中文分词与检索打分`() {
        val engine = NluEngine()
        assertTrue(engine.parse("协程的结构化并发原理是什么").intent == ShadowIntent.SEARCH_KB)
        val scoreTitle = com.shadow.allthings.data.TextTokens.score(
            "协程", "协程与结构化并发", emptyList(), "并发内容"
        )
        val scoreBody = com.shadow.allthings.data.TextTokens.score(
            "协程", "内存与GC", emptyList(), "协程协程协程"
        )
        assertTrue(scoreTitle > scoreBody)
    }

    @Test
    fun `定时排程能解析每日与间隔触发`() {
        val now = System.currentTimeMillis()
        val daily = com.shadow.allthings.workflow.AlarmScheduler.nextTrigger("daily:23:59", now)
        assertNotNull(daily)
        assertTrue(daily!! > now)
        assertTrue(daily - now <= 24 * 3600_000L)
        assertEquals(now + 30 * 60_000L, com.shadow.allthings.workflow.AlarmScheduler.nextTrigger("interval:30", now))
        assertEquals(null, com.shadow.allthings.workflow.AlarmScheduler.nextTrigger("manual", now))
    }
}
