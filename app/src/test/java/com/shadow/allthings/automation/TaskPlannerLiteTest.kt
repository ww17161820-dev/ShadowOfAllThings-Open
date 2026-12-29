package com.shadow.allthings.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 轻量规划器：拆句稳定、预算有限、不制造无限重试。 */
class TaskPlannerLiteTest {

    @Test
    fun splitsByConnectors() {
        val subs = TaskPlannerLite.plan("打开微信，然后搜索张三，再发消息")
        assertEquals(listOf("打开微信", "搜索张三", "发消息"), subs.map { it.text })
        assertEquals(listOf(1, 2, 3), subs.map { it.index })
    }

    @Test
    fun singleClauseStillReturnsOne() {
        assertEquals(1, TaskPlannerLite.plan("打开设置").size)
        assertEquals("打开设置", TaskPlannerLite.plan("请帮我打开设置").first().text)
    }

    @Test
    fun capsTooManySubGoals() {
        val goal = (1..12).joinToString("，") { "步骤$it" }
        assertEquals(8, TaskPlannerLite.plan(goal, max = 8).size)
    }

    @Test
    fun retryBudgetIsBounded() {
        assertTrue(TaskPlannerLite.shouldRetry(0))
        assertTrue(TaskPlannerLite.shouldRetry(1))
        assertFalse(TaskPlannerLite.shouldRetry(2))
        assertFalse(TaskPlannerLite.shouldReplan(2))
    }

    @Test
    fun blankGoalGivesEmptyPlan() {
        assertTrue(TaskPlannerLite.plan("   ").isEmpty())
    }
}
