package com.shadow.allthings.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 生产装配器的预算/回执契约：闭环必须有硬超时，回执必须可展示。 */
class UniversalAgentRunnerTest {

    @Test
    fun `闭环整体超时大于单次推理超时且不超过有界预算`() {
        assertTrue(UniversalAgentRunner.RUN_TIMEOUT_MS > UniversalExperienceLoop.INFER_TIMEOUT_MS)
        assertTrue(UniversalAgentRunner.RUN_TIMEOUT_MS <= 300_000L)
    }

    @Test
    fun `运行回执包含步数换路与运行编号`() {
        val r = UniversalAgentRunner.RunReport(
            ok = true, reason = "通用闭环完成：打开设置", steps = 7,
            replayId = "run-42", skills = listOf("场景[设置]"),
            metrics = "phase=DONE steps=7", routeChanges = 2
        )
        val s = r.summary()
        assertTrue(s.contains("闭环完成"))
        assertTrue(s.contains("步数=7"))
        assertTrue(s.contains("换路=2"))
        assertEquals(7, r.steps)
    }

    @Test
    fun `装配器自检交叉覆盖主循环与回合门禁`() {
        assertTrue(UniversalAgentRunner.verify().isEmpty())
    }
}
