package com.shadow.allthings

import com.shadow.allthings.living.DoctorLifeKernel
import com.shadow.allthings.omni.AgentLoopResult
import com.shadow.allthings.omni.AgentLoopStatus
import com.shadow.allthings.omni.AgentStepResult
import com.shadow.allthings.omni.AgentStepSpec
import com.shadow.allthings.omni.CapabilityDescriptor
import com.shadow.allthings.omni.CapabilityEvidence
import com.shadow.allthings.omni.CapabilityLayer
import com.shadow.allthings.omni.DeterministicAgentLoop
import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.omni.GoalContract
import com.shadow.allthings.omni.JournalRunStatus
import com.shadow.allthings.omni.JournalStep
import com.shadow.allthings.omni.JournalStepStatus
import com.shadow.allthings.omni.RollbackResult
import com.shadow.allthings.omni.VerificationMode
import com.shadow.allthings.omni.VerificationOutcome
import com.shadow.allthings.omni.VerificationResult
import com.shadow.allthings.omni.VerifyLoop
import com.shadow.allthings.omni.VerifyRequest
import com.shadow.allthings.swarm.DagNode
import com.shadow.allthings.swarm.NodeResult
import com.shadow.allthings.swarm.ResourceLevel
import com.shadow.allthings.swarm.ResourcePolicy
import com.shadow.allthings.swarm.SubTaskKind
import com.shadow.allthings.swarm.SwarmDag
import com.shadow.allthings.swarm.SwarmDagRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class WanboOmniStage2Test {

    @Before
    fun setUp() {
        DurableRunJournal.resetForTest()
        VerifyLoop.resetForTest()
    }

    @Test
    fun `运行日志记录步骤 等待输入 恢复与验收缓存`() {
        val rec = DurableRunJournal.start("整理资料", source = "test", now = 100L)
        DurableRunJournal.recordStep(
            rec.runId,
            JournalStep(index = 0, nodeId = "read", title = "读资料", status = JournalStepStatus.DONE, accepted = true, verification = VerificationOutcome.VERIFIED),
            now = 110L
        )
        DurableRunJournal.waitForInput(rec.runId, "需要补充日期", now = 120L)
        assertEquals("input_required", DurableRunJournal.mcpTaskStatus(rec.runId))
        assertEquals(JournalRunStatus.WAITING_INPUT, DurableRunJournal.get(rec.runId)?.status)
        assertNotNull(DurableRunJournal.resumeWithInput(rec.runId, "2026-12-27", now = 130L))
        assertNull(DurableRunJournal.markAccepted(rec.runId, "运行中不能补验收", now = 135L))
        DurableRunJournal.updateStatus(
            rec.runId,
            JournalRunStatus.COMPLETED,
            accepted = false,
            acceptanceSummary = "完成但未验收",
            now = 140L
        )
        assertFalse(DurableRunJournal.cacheEligible(rec.runId))
        val accepted = DurableRunJournal.markAccepted(rec.runId, "主机证据通过", now = 160L)
        assertNotNull(accepted)
        assertTrue(DurableRunJournal.cacheEligible(rec.runId))
        assertEquals("completed", DurableRunJournal.mcpTaskStatus(rec.runId))
        assertEquals("主机证据通过", DurableRunJournal.mcpTaskJson(rec.runId)?.optString("acceptanceSummary"))
        assertTrue(DurableRunJournal.summary().contains("已验收 1"))
        assertTrue(DurableRunJournal.formatReceipt(rec.runId).contains("已验收=是"))
    }

    @Test
    fun `运行日志可落盘并在重启后恢复`() {
        val file = File.createTempFile("shadow-run-journal-test", ".json")
        try {
            DurableRunJournal.attachStorage(file)
            val rec = DurableRunJournal.start("持久化任务", source = "test", now = 100L)
            DurableRunJournal.recordStep(
                rec.runId,
                JournalStep(index = 0, nodeId = "step", title = "步骤", status = JournalStepStatus.DONE, accepted = true, verification = VerificationOutcome.VERIFIED),
                now = 110L
            )
            DurableRunJournal.updateStatus(rec.runId, JournalRunStatus.COMPLETED, accepted = true, acceptanceSummary = "已验证", now = 120L)

            // 模拟重启：内存清空后从磁盘重新加载
            DurableRunJournal.resetForTest()
            DurableRunJournal.attachStorage(file)
            val loaded = DurableRunJournal.get(rec.runId)
            assertNotNull(loaded)
            assertEquals(JournalRunStatus.COMPLETED, loaded?.status)
            assertTrue(loaded?.accepted == true)
            assertEquals(1, loaded?.steps?.size)
            assertTrue(loaded?.cacheEligible == true)
        } finally {
            DurableRunJournal.resetForTest()
            file.delete()
        }
    }

    @Test
    fun `验证循环区分未验证 失败 主机确认与自定义验证器`() {
        val descriptor = CapabilityDescriptor("tool:1", CapabilityLayer.PERCEPTION, "读屏", "vision", verifier = VerificationMode.READBACK)
        val none = VerifyLoop.verify(descriptor.copy(verifier = VerificationMode.NONE), "s1", "看起来成功")
        assertEquals(VerificationOutcome.UNVERIFIED, none.outcome)

        val failed = VerifyLoop.verify(descriptor, "s1", "❌ 执行失败")
        assertEquals(VerificationOutcome.FAILED, failed.outcome)

        val unverified = VerifyLoop.verify(descriptor, "s1", "返回了文本")
        assertEquals(VerificationOutcome.UNVERIFIED, unverified.outcome)

        val host = VerifyLoop.verify(
            descriptor, "s1", "返回了文本", hostConfirmed = true,
            evidence = listOf(CapabilityEvidence(id = "ev1", source = "screen", transformation = "host-verified"))
        )
        assertEquals(VerificationOutcome.VERIFIED, host.outcome)
        assertTrue(host.evidenceIds.contains("ev1"))

        VerifyLoop.register(VerificationMode.TEST) { req: VerifyRequest ->
            VerificationResult(
                outcome = if (req.observation.contains("PASS")) VerificationOutcome.VERIFIED else VerificationOutcome.FAILED,
                detail = "测试断言",
                at = req.now
            )
        }
        assertEquals(
            VerificationOutcome.VERIFIED,
            VerifyLoop.verify(descriptor.copy(verifier = VerificationMode.TEST), "s2", "PASS").outcome
        )
        assertEquals(
            VerificationOutcome.FAILED,
            VerifyLoop.verify(descriptor.copy(verifier = VerificationMode.TEST), "s2", "FAIL").outcome
        )
        // 验证器异常按失败处理，不能默认成功
        VerifyLoop.register(VerificationMode.TEST) { throw IllegalStateException("boom") }
        assertEquals(
            VerificationOutcome.FAILED,
            VerifyLoop.verify(descriptor.copy(verifier = VerificationMode.TEST), "s2", "PASS").outcome
        )
    }

    @Test
    fun `执行闭环全部步骤通过主机验证才验收`() = runBlocking {
        val loop = DeterministicAgentLoop(clock = { 1000L })
        val result = loop.run(
            GoalContract(id = "g1", goal = "测试闭环", maxSteps = 5),
            listOf(
                AgentStepSpec(
                    id = "read",
                    title = "读取",
                    expected = "ok",
                    hostConfirmed = true,
                    execute = { AgentStepResult(true, "读取成功") }
                ),
                AgentStepSpec(
                    id = "write",
                    title = "写入",
                    hostConfirmed = true,
                    execute = { AgentStepResult(true, "写入成功") }
                )
            )
        )
        assertEquals(AgentLoopStatus.COMPLETED, result.status)
        assertTrue(result.accepted)
        assertEquals(2, result.steps.size)
        assertTrue(result.steps.all { it.accepted && it.verification == VerificationOutcome.VERIFIED })
        assertTrue(DurableRunJournal.cacheEligible(result.runId))
        val rec = DurableRunJournal.get(result.runId)
        assertEquals(JournalRunStatus.COMPLETED, rec?.status)
        assertTrue(rec?.accepted == true)
    }

    @Test
    fun `执行闭环无主机证据不能算成功`() = runBlocking {
        val loop = DeterministicAgentLoop(clock = { 2000L })
        val result = loop.run(
            GoalContract(id = "g2", goal = "未验证任务", maxSteps = 5),
            listOf(
                AgentStepSpec(
                    id = "look",
                    title = "查找",
                    hostConfirmed = false,
                    execute = { AgentStepResult(true, "工具说完成了") }
                )
            )
        )
        assertEquals(AgentLoopStatus.FAILED, result.status)
        assertFalse(result.accepted)
        assertEquals(VerificationOutcome.UNVERIFIED, result.steps.single().verification)
        assertEquals(JournalStepStatus.UNVERIFIED, result.steps.single().status)
        assertFalse(DurableRunJournal.cacheEligible(result.runId))
    }

    @Test
    fun `执行闭环失败重试后成功并记录最终尝试次数`() = runBlocking {
        var tries = 0
        val loop = DeterministicAgentLoop(clock = { 3000L })
        val result = loop.run(
            GoalContract(id = "g3", goal = "重试任务", maxSteps = 5),
            listOf(
                AgentStepSpec(
                    id = "flaky",
                    title = "不稳定步骤",
                    hostConfirmed = true,
                    maxAttempts = 2,
                    execute = {
                        tries++
                        if (tries == 1) AgentStepResult(false, "", "第一次失败")
                        else AgentStepResult(true, "第二次成功")
                    }
                )
            )
        )
        assertEquals(2, tries)
        assertEquals(AgentLoopStatus.COMPLETED, result.status)
        assertTrue(result.accepted)
        assertEquals(2, result.steps.single().attempt)
        assertTrue(result.steps.single().accepted)
    }

    @Test
    fun `执行闭环等待输入时保留检查点`() = runBlocking {
        val loop = DeterministicAgentLoop(clock = { 4000L })
        val result = loop.run(
            GoalContract(id = "g4", goal = "需要补充信息", maxSteps = 5),
            listOf(
                AgentStepSpec(
                    id = "ask",
                    title = "确认日期",
                    hostConfirmed = true,
                    execute = { AgentStepResult(false, "未执行", needsInput = "请提供截止日期") }
                )
            )
        )
        assertEquals(AgentLoopStatus.WAITING_INPUT, result.status)
        assertFalse(result.accepted)
        assertEquals("请提供截止日期", DurableRunJournal.get(result.runId)?.inputRequest)
        assertEquals("input_required", DurableRunJournal.mcpTaskStatus(result.runId))
    }

    @Test
    fun `执行闭环失败时逆序补偿已完成步骤`() = runBlocking {
        val rollbackCalls = ArrayList<String>()
        val loop = DeterministicAgentLoop(clock = { 5000L })
        val result = loop.run(
            GoalContract(id = "g5", goal = "回滚任务", maxSteps = 5),
            listOf(
                AgentStepSpec(
                    id = "prepare",
                    title = "准备",
                    hostConfirmed = true,
                    execute = { AgentStepResult(true, "准备完成") },
                    compensate = { ctx, _ ->
                        rollbackCalls.add(ctx.stepId)
                        RollbackResult(true, true, "已撤销准备")
                    }
                ),
                AgentStepSpec(
                    id = "commit",
                    title = "提交",
                    hostConfirmed = true,
                    execute = { AgentStepResult(false, "", "提交失败") }
                )
            )
        )
        assertEquals(listOf("prepare"), rollbackCalls)
        assertEquals(AgentLoopStatus.ROLLED_BACK, result.status)
        assertFalse(result.accepted)
        assertEquals(JournalRunStatus.ROLLED_BACK, DurableRunJournal.get(result.runId)?.status)
        assertTrue(result.steps.any { it.nodeId == "rollback:prepare" && it.rollback?.success == true })
        assertFalse(DurableRunJournal.cacheEligible(result.runId))
    }

    @Test
    fun `执行闭环超过步骤预算时直接失败`() = runBlocking {
        val loop = DeterministicAgentLoop(clock = { 6000L })
        val result = loop.run(
            GoalContract(id = "g6", goal = "超预算", maxSteps = 1),
            listOf(
                AgentStepSpec("a", "A", hostConfirmed = true, execute = { AgentStepResult(true, "A") }),
                AgentStepSpec("b", "B", hostConfirmed = true, execute = { AgentStepResult(true, "B") })
            )
        )
        assertEquals(AgentLoopStatus.FAILED, result.status)
        assertTrue(result.message.contains("超过契约预算"))
        assertFalse(result.accepted)
        assertFalse(DurableRunJournal.cacheEligible(result.runId))
    }

    @Test
    fun `生命内核回合写入持久化运行日志`() {
        val kernel = DoctorLifeKernel()
        val turn = kernel.begin("自检", source = "test", now = 7000L)
        assertTrue(turn.runId.isNotBlank())
        assertEquals(JournalRunStatus.RUNNING, DurableRunJournal.get(turn.runId)?.status)
        kernel.finish(turn, "自检完成", ok = true, now = 7100L)
        val rec = DurableRunJournal.get(turn.runId)
        assertEquals(JournalRunStatus.COMPLETED, rec?.status)
        assertTrue(rec?.accepted == true)
        assertEquals(1, rec?.steps?.size)
        assertEquals(JournalStepStatus.DONE, rec?.steps?.single()?.status)
        kernel.discourse.reset()
    }

    @Test
    fun `DAG 执行器自动写入运行日志且不冒充已验收`() = runBlocking {
        val policy = ResourcePolicy(ResourceLevel.FULL, 2, true, "stage2 test")
        val runner = SwarmDagRunner { policy }
        val dag = SwarmDag(
            "stage2 DAG",
            listOf(
                DagNode("a", "步骤A", emptySet(), SubTaskKind.GENERIC, "a"),
                DagNode("b", "步骤B", setOf("a"), SubTaskKind.GENERIC, "b")
            )
        )
        val result = runner.run(dag) { node -> NodeResult(true, "done ${node.id}") }
        assertTrue(result.ok)
        val run = DurableRunJournal.snapshot().lastOrNull()
        assertNotNull(run)
        assertEquals(JournalRunStatus.COMPLETED, run?.status)
        assertFalse(run?.accepted == true)
        assertTrue((run?.steps?.size ?: 0) >= 2)
        assertTrue(run?.steps?.all { it.accepted.not() } == true)
    }

    @Test
    fun `MCP Tasks 状态映射与取消`() {
        val rec = DurableRunJournal.start("长任务", source = "mcp", now = 8000L)
        assertEquals("working", DurableRunJournal.mcpTaskStatus(rec.runId))
        DurableRunJournal.waitForInput(rec.runId, "请确认", now = 8010L)
        assertEquals("input_required", DurableRunJournal.mcpTaskStatus(rec.runId))
        assertEquals("input_required", DurableRunJournal.mcpTaskJson(rec.runId)?.optString("status"))
        DurableRunJournal.cancel(rec.runId, "取消测试", now = 8020L)
        assertEquals("cancelled", DurableRunJournal.mcpTaskStatus(rec.runId))
        val json = DurableRunJournal.mcpTaskJson(rec.runId)
        assertNotNull(json)
        assertEquals("cancelled", json?.optString("status"))
        assertEquals("取消测试", json?.optString("error"))
    }
}
