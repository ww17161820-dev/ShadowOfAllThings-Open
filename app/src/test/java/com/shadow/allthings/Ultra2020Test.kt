package com.shadow.allthings

import com.shadow.allthings.core.Redactor
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.runtime.AutonomousLoop
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.skill.SkillBinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.0.2-ultra：P0 语义高危 / 循环占位符 / 脱敏 / 失败步补偿 验收测试。 */
class Ultra2020Test {

    // -------- P0-1 只读查询必须绿灯 --------

    @Test
    fun `read only queries stay green`() {
        assertNull(HighRiskPolicy.classify("查转账记录"))
        assertNull(HighRiskPolicy.classify("看余额"))
        assertNull(HighRiskPolicy.classify("打开支付宝"))
        assertNull(HighRiskPolicy.classify("查询支付宝余额"))
        assertNull(HighRiskPolicy.classify("转账记录在哪看"))
        assertTrue(HighRiskPolicy.isGreenLight("查一下我的账单"))
    }

    // -------- P0-1 转账组合语义 --------

    @Test
    fun `funds transfer combos are caught`() {
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("转100元给张三"))
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("给张三转500块"))
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("发200红包"))
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("帮我转账 100 元给妈妈"))
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("扫码付款给商家"))
        assertNull(HighRiskPolicy.classify("转账限额是多少"))
    }

    // -------- P0-2 清库词表 --------

    @Test
    fun `clear database vocabulary is complete`() {
        listOf("删除数据库", "清空全部数据", "清除数据", "格式化数据库", "drop database", "清空数据库").forEach {
            assertEquals(it, HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify(it))
        }
        assertNull(HighRiskPolicy.classify("数据库怎么备份"))
    }

    // -------- P0-5 repeat 循环块 --------

    @Test
    fun `repeat marker expands next step and inline step`() {
        val steps = listOf(
            ActionStep(ActionType.TAP_TEXT, target = "下一步"),
            ActionStep(ActionType.TAP_TEXT, target = "{{repeat:3}}"),
            ActionStep(ActionType.SWIPE, target = ""),
            ActionStep(ActionType.INPUT_TEXT, target = "", value = "{{repeat:2}}你好")
        )
        val out = SkillBinder.expandRepeat(steps)
        assertEquals(1 + 3 + 2, out.size)
        assertEquals(ActionType.SWIPE, out[1].type)
        assertEquals(ActionType.SWIPE, out[3].type)
        assertEquals("你好", out.last().value)
        // 2.0.5：越界不再静默截断，而是明确报错 + unresolved 可检出
        val bad = listOf(ActionStep(ActionType.BACK, target = "{{repeat:99}}"), ActionStep(ActionType.HOME))
        var threw = false
        try {
            SkillBinder.expandRepeat(bad)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(SkillBinder.unresolved(bad).any { it.startsWith("repeat:99") })
    }

    // -------- P1 脱敏补齐 --------

    @Test
    fun `redactor covers api keys id plates wechat and qq`() {
        val raw = "key=ghp_abcdefghijklmnopqrstuvwxyz0123 sk-1234567890abcdef " +
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9 身份证 110101800101123 " +
            "车牌 京A12345 微信：abc12345 QQ：123456789"
        val out = Redactor.redact(raw)
        assertFalse(out.contains("ghp_"))
        assertFalse(out.contains("sk-1234"))
        assertFalse(out.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(out.contains("110101800101123"))
        assertFalse(out.contains("京A12345"))
        assertFalse(out.contains("abc12345"))
        assertFalse(out.contains("123456789"))
        assertTrue(out.contains("[密钥]"))
        assertTrue(out.contains("[身份证]"))
        assertTrue(out.contains("[车牌]"))
        assertTrue(out.contains("[微信号]"))
        assertTrue(out.contains("[QQ号]"))
    }

    // -------- P1 失败步也要补偿 --------

    @Test
    fun `autonomous loop compensates the failed step itself`() {
        val acted = ArrayList<ActionStep>()
        val hooks = object : AutonomousLoop.Hooks {
            override suspend fun observe() = AutonomousLoop.Observation("fp", "com.demo")
            override suspend fun plan(goal: String, observation: AutonomousLoop.Observation?, attempt: Int) =
                AutonomousLoop.Plan(listOf(ActionStep(ActionType.TAP_TEXT, target = "致命按钮")))
            override suspend fun act(step: ActionStep): com.shadow.allthings.data.ActionResult {
                acted.add(step)
                // 首个动作永远失败，验证失败步也被补偿
                return com.shadow.allthings.data.ActionResult(
                    step.type != ActionType.TAP_TEXT, "fail"
                )
            }
            override suspend fun verify(goal: String, observation: AutonomousLoop.Observation?) = false
            override fun compensate(step: ActionStep) = ActionStep(ActionType.BACK)
        }
        val outcome = kotlinx.coroutines.runBlocking { AutonomousLoop.run("x", hooks, maxAttempts = 2) }
        assertFalse(outcome.ok)
        assertEquals(2, outcome.attempts)
        // 每轮：1 次失败动作 + 1 次补偿动作
        assertEquals(4, acted.size)
        assertEquals(2, outcome.compensation.size)
        assertEquals(ActionType.BACK, acted.last().type)
    }
}
