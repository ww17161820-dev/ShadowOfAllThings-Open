package com.shadow.allthings.core

import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.runtime.UniversalExperienceLoop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 防卡壳契约：10 条开源验证机制都有有界落点，且交叉自检零问题。 */
class AntiStallPolicyTest {

    @Test
    fun `十条防线齐全且与真实内核交叉自检通过`() {
        val issues = AntiStallPolicy.verify()
        assertTrue(issues.joinToString("; "), issues.isEmpty())
        assertTrue(AntiStallPolicy.guards.size >= 10)
        assertEquals(AntiStallPolicy.guards.size, AntiStallPolicy.guards.map { it.id }.distinct().size)
        assertTrue(AntiStallPolicy.summary().contains("自检：通过"))
    }

    @Test
    fun `关键预算全部有界不是靠无限兜底`() {
        assertTrue(AutomationArchitecture.SINGLE_ACTION_PER_STEP)
        assertTrue(AutomationArchitecture.MAX_REPLAN_PER_TASK in 1..20)
        assertTrue(DurableRunJournal.PERSIST_EVERY in 2..16)
        assertEquals(200, DurableRunJournal.MAX_RECORDS)
        assertTrue(UniversalExperienceLoop.INFER_TIMEOUT_MS in 1_000L..60_000L)
        assertTrue(HeavyWork.parallelism in 2..4)
    }

    @Test
    fun `架构契约自检包含防卡壳策略`() {
        assertTrue(AutomationArchitecture.verify().isEmpty())
        assertTrue(AppArchitecture.verify().isEmpty())
        assertTrue(SmoothRuntime.verify().isEmpty())
    }
}
