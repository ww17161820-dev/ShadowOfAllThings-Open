package com.shadow.allthings

import com.shadow.allthings.core.ReasoningChain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 8 步思维链：确定性、可审计，高危动作必须触发确认闸门。 */
class ReasoningChainTest {

    @Test
    fun traceAlwaysHasEightSteps() {
        val trace = ReasoningChain.trace("打开微信")
        assertEquals(8, trace.steps.size)
        assertEquals((1..8).toList(), trace.steps.map { it.index })
        assertEquals(
            listOf("感知", "归一", "意图", "槽位", "记忆", "推演", "风险闸门", "验收"),
            trace.steps.map { it.name }
        )
    }

    @Test
    fun normalizesFillersAndDetectsIntent() {
        val trace = ReasoningChain.trace("请帮我打开微信")
        assertEquals("OPEN", trace.steps.first { it.index == 3 }.result)
        assertFalse(trace.risky)
    }

    @Test
    fun riskyActionRequiresConfirmation() {
        val trace = ReasoningChain.trace("清空所有聊天记录")
        assertTrue(trace.risky)
        assertTrue(trace.steps.first { it.index == 7 }.result.startsWith("需确认"))
    }

    @Test
    fun authorizedRiskyActionIsPassedWithAudit() {
        val trace = ReasoningChain.trace("已授权演练：对 example.com 做攻击面清点")
        assertFalse(trace.risky)
        assertTrue(trace.steps.first { it.index == 7 }.result.contains("留痕"))
    }

    @Test
    fun sameInputSameTrace() {
        val a = ReasoningChain.trace("搜索 劳动法").summary
        val b = ReasoningChain.trace("搜索 劳动法").summary
        assertEquals(a, b)
    }
}
