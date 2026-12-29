package com.shadow.allthings.dream

import com.shadow.allthings.data.MistakeEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 梦境复盘只做"反哺已有技能卡"，谱系判断必须可预测。 */
class DreamkeeperTest {

    private fun mistake(goal: String, reason: String, hits: Int, at: Long = 1L) =
        MistakeEntry(id = at, goal = goal, reason = reason, steps = "[]", hits = hits, createdAt = at)

    @Test
    fun `超时类失败给等待补丁`() {
        val lessons = Dreamkeeper.analyze(listOf(mistake("打开微信", "等待超时，画面未出现", 3)))
        assertEquals(1, lessons.size)
        assertEquals("wait", lessons.first().patch)
    }

    @Test
    fun `找不到节点类失败给读屏补丁`() {
        val lessons = Dreamkeeper.analyze(listOf(mistake("点击搜索", "找不到节点文字", 2)))
        assertEquals("vision", lessons.first().patch)
    }

    @Test
    fun `权限类失败不改卡`() {
        val lessons = Dreamkeeper.analyze(listOf(mistake("截屏", "无障碍未授权", 5)))
        assertEquals("permission", lessons.first().patch)
        assertTrue(lessons.first().advice.contains("权限"))
    }

    @Test
    fun `同类目标聚合且按失败次数排序`() {
        val lessons = Dreamkeeper.analyze(
            listOf(
                mistake("A", "找不到", 1, 10),
                mistake("A", "找不到", 4, 20),
                mistake("B", "超时", 2, 30)
            )
        )
        assertEquals(2, lessons.size)
        assertEquals("A", lessons.first().goal)
        assertEquals(5, lessons.first().hits)
    }

    @Test
    fun `空错题本返回空结论`() {
        assertTrue(Dreamkeeper.analyze(emptyList()).isEmpty())
    }
}
