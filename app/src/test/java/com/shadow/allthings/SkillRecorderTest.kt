package com.shadow.allthings

import com.shadow.allthings.automation.SkillRecorder
import com.shadow.allthings.data.ActionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillRecorderTest {

    private fun e(pkg: String, label: String, at: Long) = SkillRecorder.Event(pkg, label, "", at)

    @Test
    fun `蒸馏出打开App加逐个点击`() {
        val draft = SkillRecorder.distill(
            listOf(
                e("com.tencent.mm", "发现", 1000),
                e("com.tencent.mm", "扫一扫", 2000)
            )
        )!!
        assertEquals("com.tencent.mm", draft.packageName)
        assertEquals(3, draft.steps.size)
        assertEquals(ActionType.OPEN_APP, draft.steps[0].type)
        assertEquals("com.tencent.mm", draft.steps[0].target)
        assertEquals(ActionType.TAP_TEXT, draft.steps[1].type)
        assertEquals("发现", draft.steps[1].target)
        assertEquals("扫一扫", draft.steps[2].target)
        assertEquals(listOf("发现", "扫一扫"), draft.anchors)
    }

    @Test
    fun `本应用点击与空标签全部剔除`() {
        val draft = SkillRecorder.distill(
            listOf(
                e("com.shadow.allthings", "工具箱", 1000),
                e("com.other.app", "", 1100),
                e("com.other.app", "确定", 2000)
            )
        )!!
        assertEquals(2, draft.steps.size)
        assertEquals(2, draft.dropped)
        assertEquals("确认锚点只留有效那条", "确定", draft.anchors.single())
    }

    @Test
    fun `六百毫秒内同类连点只留一次`() {
        val draft = SkillRecorder.distill(
            listOf(
                e("com.game", "开始", 1000),
                e("com.game", "开始", 1150),
                e("com.game", "开始", 1250)
            )
        )!!
        assertEquals(2, draft.steps.size)
        assertEquals(2, draft.dropped)
    }

    @Test
    fun `没有事件返回空`() {
        assertNull(SkillRecorder.distill(emptyList()))
        assertNull(SkillRecorder.distill(listOf(e("com.shadow.allthings", "自点", 1))))
    }

    @Test
    fun `未开始时record不收录`() {
        SkillRecorder.cancel()
        assertTrue(!SkillRecorder.record("com.x", "按钮", null))
        assertEquals(0, SkillRecorder.recordedCount())
    }
}
