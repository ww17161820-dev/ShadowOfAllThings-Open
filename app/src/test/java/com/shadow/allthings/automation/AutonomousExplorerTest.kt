package com.shadow.allthings.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutonomousExplorerTest {

    private fun item(index: Int, label: String) = ElementIndex.Item(
        index,
        UiElement(
            text = label, desc = "", viewId = "id/$label", className = "android.widget.Button",
            clickable = true, editable = false, focused = false, enabled = true,
            left = 0, top = index * 100, right = 100, bottom = index * 100 + 60, depth = 2
        )
    )

    @Test
    fun `前进词得分高于普通按钮`() {
        assertTrue(AutonomousExplorer.score("下一步") > AutonomousExplorer.score("关于我们"))
        assertTrue(AutonomousExplorer.score("同意并继续") > 0)
        assertEquals(0, AutonomousExplorer.score("随机文字"))
    }

    @Test
    fun `候选排序把前进按钮排在前面`() {
        val list = listOf(item(1, "关于我们"), item(2, "跳过"), item(3, "开始使用"))
        val ranked = AutonomousExplorer.rankCandidates(list)
        assertTrue(ranked.first().element.label in setOf("跳过", "开始使用"))
        assertEquals("关于我们", ranked.last().element.label)
    }

    @Test
    fun `已试过的标签会被过滤`() {
        val list = listOf(item(1, "下一步"), item(2, "继续"))
        val ranked = AutonomousExplorer.rankCandidates(list, setOf("下一步"))
        assertEquals(listOf("继续"), ranked.map { it.element.label })
    }

    @Test
    fun `目标关键词出现即视为到达`() {
        assertTrue(AutonomousExplorer.isGoalReached("登录微信", "[1] 微信（按钮）"))
        assertFalse(AutonomousExplorer.isGoalReached("登录微信", "[1] 支付宝（按钮）"))
    }

    @Test
    fun `目标关键词会剔除动作词与虚词`() {
        val keys = AutonomousExplorer.goalKeywords("帮我打开并下载微信")
        assertTrue(keys.contains("微信"))
        assertFalse(keys.contains("打开"))
        assertFalse(keys.contains("下载"))
    }
}
