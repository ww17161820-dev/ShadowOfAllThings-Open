package com.shadow.allthings

import com.shadow.allthings.automation.ActionComposer
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.skill.SkillBinder
import com.shadow.allthings.vision.VisionBlock
import com.shadow.allthings.vision.VisionFrame
import com.shadow.allthings.workflow.AlarmScheduler
import com.shadow.allthings.workflow.TriggerSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionSkillTriggerTest {

    private fun frame(vararg texts: String) = VisionFrame(
        width = 1080,
        height = 2400,
        blocks = texts.mapIndexed { index, text ->
            VisionBlock(text, 0, index * 100, 320, index * 100 + 64, 0.9f)
        }
    )

    @Test
    fun `画面文字支持精确包含与去符号匹配`() {
        val f = frame("开始游戏", "设置 中心", "登录")
        assertEquals("开始游戏", f.find("开始游戏")?.text)
        assertEquals("开始游戏", f.find("开始")?.text)
        assertEquals("设置 中心", f.find("设置中心")?.text)
        assertEquals("登录", f.find("登 录")?.text)
        assertEquals(null, f.find("退出"))
        assertTrue(f.contains("开始"))
    }

    @Test
    fun `画面指纹随文字变化`() {
        val a = frame("开始游戏", "设置")
        val b = frame("开始游戏", "设置")
        val c = frame("开始游戏", "排行榜")
        assertEquals(a.signature(), b.signature())
        assertNotEquals(a.signature(), c.signature())
    }

    @Test
    fun `技能卡参数可替换为新目标`() {
        val recorded = listOf(
            ActionStep(ActionType.OPEN_APP, target = "微信"),
            ActionStep(ActionType.INPUT_TEXT, value = "你好")
        )
        val template = SkillBinder.templatize(recorded, "打开微信然后输入你好")
        assertTrue(SkillBinder.hasParams(template))
        assertTrue(template[0].target.startsWith("{{app="))
        assertTrue(template[1].value.startsWith("{{text="))

        val rendered = SkillBinder.render(template, "打开设置然后输入晚安")
        assertEquals("设置", rendered[0].target)
        assertEquals("晚安", rendered[1].value)
    }

    @Test
    fun `技能参数抽取失败时回退录制默认值`() {
        val template = SkillBinder.templatize(
            listOf(ActionStep(ActionType.INPUT_TEXT, value = "你好")),
            "输入你好"
        )
        val rendered = SkillBinder.render(template, "执行一下")
        assertEquals("你好", rendered[0].value)
    }

    @Test
    fun `条件触发器可解析多个条件`() {
        val spec = TriggerSpec.parse("daily:08:00|net=online|battery>=30|charging=on|screen=微信")
        assertEquals("daily:08:00", spec.schedule)
        assertEquals(4, spec.conditions.size)
        assertEquals(TriggerSpec.Kind.NET, spec.conditions[0].kind)
        assertEquals(TriggerSpec.Kind.BATTERY, spec.conditions[1].kind)
        assertEquals(">=", spec.conditions[1].op)
        assertEquals("30", spec.conditions[1].value)
        assertEquals(TriggerSpec.Kind.CHARGING, spec.conditions[2].kind)
        assertEquals(TriggerSpec.Kind.SCREEN, spec.conditions[3].kind)
        assertEquals("微信", spec.conditions[3].value)
    }

    @Test
    fun `带条件的定时仍能计算下一次触发`() {
        val now = System.currentTimeMillis()
        val next = AlarmScheduler.nextTrigger("daily:23:59|net=online", now)
        assertNotNull(next)
        assertTrue(next!! > now)
        assertEquals(
            now + 15 * 60_000L,
            AlarmScheduler.nextTrigger("interval:15|battery>=20", now)
        )
    }

    @Test
    fun `动作编译支持看图点击与读屏`() {
        val tap = ActionComposer.compose("看图点击开始游戏")
        assertNotNull(tap)
        assertEquals(ActionType.TAP_VISION_TEXT, tap!!.first().type)
        assertEquals("开始游戏", tap.first().target)

        val read = ActionComposer.compose("读屏找登录成功")
        assertNotNull(read)
        assertEquals(ActionType.VISION_READ, read!!.first().type)
        assertEquals("登录成功", read.first().expect)
    }

    @Test
    fun `动作编译支持找图点击图标`() {
        val tap = ActionComposer.compose("找图点击开始游戏")
        assertNotNull(tap)
        assertEquals(ActionType.TAP_TEMPLATE, tap!!.first().type)
        assertEquals("开始游戏", tap.first().target)
    }
}
