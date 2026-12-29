package com.shadow.allthings.automation

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 任务记事本：从屏幕文字里抓验证码/订单号/金额，并回填到输入模板。 */
class TaskNotesTest {

    @After
    fun tearDown() = TaskNotes.clear()

    @Test
    fun extractCodeOrderAndPrice() {
        val screen = "您的验证码是 483920，5 分钟内有效。订单号：A1B2C3D4E5，应付 ¥199.00"
        TaskNotes.observe(screen)
        assertEquals("483920", TaskNotes.get("验证码"))
        assertEquals("A1B2C3D4E5", TaskNotes.get("订单号"))
        assertEquals("199.00", TaskNotes.get("金额"))
    }

    @Test
    fun resolveFillsPlaceholders() {
        TaskNotes.observe("验证码：7721")
        assertEquals("输入 7721 并提交", TaskNotes.resolve("输入 {验证码} 并提交"))
    }

    @Test
    fun missingPlaceholderStaysLiteral() {
        assertEquals("订单 {订单号}", TaskNotes.resolve("订单 {订单号}"))
        assertNull(TaskNotes.get("订单号"))
    }

    @Test
    fun blankTextDoesNotPolluteNotes() {
        assertEquals(0, TaskNotes.observe("   "))
        assertTrue(TaskNotes.all().isEmpty())
    }

    @Test
    fun summaryNeverLeaksSecret() {
        TaskNotes.observe("验证码 556677")
        val s = TaskNotes.summary()
        assertTrue(s.contains("验证码=已记录"))
        assertTrue("摘要不得回显验证码明文", !s.contains("556677"))
    }
}
