package com.shadow.allthings.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对标开源后的内核必须真的接进主链路，不能变成只被自检引用的死代码。 */
class LiveWiringContractTest {

    @Test
    fun `活代码清单覆盖全部 11 个内核且逐条有生产入口与开源对标`() {
        val k = LiveWiringContract.kernels
        assertTrue("清单至少 11 条，实际 ${k.size}", k.size >= 11)
        assertEquals("内核名不得重复", k.size, k.distinctBy { it.name }.size)
        k.forEach {
            assertTrue("${it.name} 缺生产入口", it.productionEntry.isNotBlank())
            assertTrue("${it.name} 缺开源对标", it.openSourceAnchor.isNotBlank())
        }
        val names = k.map { it.name }
        listOf(
            "UniversalAgentRunner", "UniversalAgentLoop", "AgentLoopSentinel", "ContextCompactor",
            "SafetyNet", "AgentRunReplay", "ToolContracts", "VoiceStreamBridge", "VoiceTurnGate",
            "SessionTurnCoordinator", "AntiStallPolicy"
        ).forEach { assertTrue("$it 不在活代码清单", it in names) }
    }

    @Test
    fun `活代码契约自检通过`() {
        val issues = LiveWiringContract.verify()
        assertTrue("活代码契约异常: ${issues.joinToString("; ")}", issues.isEmpty())
    }

    @Test
    fun `装配器与语音编排自检通过且不写盘`() {
        assertTrue(com.shadow.allthings.runtime.UniversalAgentRunner.verify().isEmpty())
        assertTrue(com.shadow.allthings.voice.VoiceStreamBridge.verify().isEmpty())
    }
}
