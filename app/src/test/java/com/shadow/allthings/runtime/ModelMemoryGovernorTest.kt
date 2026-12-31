package com.shadow.allthings.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelMemoryGovernorTest {

    private fun healthy(immersive: Boolean = false) = ModelMemoryGovernor.MemoryState(
        availMem = 4_000_000_000L,
        totalMem = 8_000_000_000L,
        threshold = 216_000_000L,
        lowMemory = false,
        trimLevel = 0,
        foregroundImmersive = immersive,
    )

    private fun critical() = ModelMemoryGovernor.MemoryState(
        availMem = 150_000_000L,
        totalMem = 8_000_000_000L,
        threshold = 216_000_000L,
        lowMemory = true,
        trimLevel = 15,
        foregroundImmersive = true,
    )

    @Test
    fun `任意应用前台内存健康时大脑轻量常驻不卸载`() {
        assertEquals(ModelMemoryGovernor.Action.KeepLight, ModelMemoryGovernor.decide(healthy(true), true, false))
        assertEquals(ModelMemoryGovernor.Action.KeepLight, ModelMemoryGovernor.decide(healthy(), true, false))
        assertFalse(healthy().critical)
    }

    @Test
    fun `仅系统真实内存告急才降载`() {
        assertEquals(ModelMemoryGovernor.Action.Shed, ModelMemoryGovernor.decide(critical(), true, false))
        assertEquals(ModelMemoryGovernor.Action.Noop, ModelMemoryGovernor.decide(critical(), false, false))
        assertTrue(critical().critical)
        assertTrue(healthy().copy(trimLevel = 15).critical)
        assertTrue(healthy().copy(availMem = 100_000_000L).critical)
    }

    @Test
    fun `对话或看屏请求到达时告急也秒级唤醒`() {
        assertEquals(ModelMemoryGovernor.Action.Wake, ModelMemoryGovernor.decide(critical(), false, true))
        assertEquals(ModelMemoryGovernor.Action.Wake, ModelMemoryGovernor.decide(healthy(), false, true))
    }

    @Test
    fun `轻量档预算随压力收紧`() {
        assertEquals(96, ModelMemoryGovernor.lightTokenBudget(healthy()))
        assertEquals(64, ModelMemoryGovernor.lightTokenBudget(healthy(true)))
        assertEquals(32, ModelMemoryGovernor.lightTokenBudget(critical()))
    }

    @Test
    fun `不含任何包名白名单与硬编码游戏名`() {
        // 决策完全由内存状态驱动，不提供按包名判断的入口
        assertFalse(ModelMemoryGovernor::class.java.methods.any { it.name == "isHeavyGame" })
        assertFalse(ModelMemoryGovernor::class.java.fields.any { it.name == "heavyGamePackages" })
    }
}
