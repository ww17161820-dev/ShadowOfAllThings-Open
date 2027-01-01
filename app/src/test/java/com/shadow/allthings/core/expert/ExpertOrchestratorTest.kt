package com.shadow.allthings.core.expert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 专家团编排回归测试（v5.5.0-minimal）：
 *  - 团长拆解、串行标注、步骤可追踪；
 *  - 工具白名单与顾问型拦截；
 *  - 高风险动作（转账/删除/安装/授权/设置/写文件）必须停在「待你确认」，不得调用执行器；
 *  - 无执行器时只能输出顾问建议 / 未验证，不伪造已执行事实。
 */
class ExpertOrchestratorTest {

    private fun catalog() = ExpertCatalog(ExpertTestSource())

    @Test
    fun gateToolEnforcesWhitelistAndAdvisorBoundary() {
        val c = catalog()
        val tester = c.find("expert:p0:acceptance_tester")!!
        val lead = c.find("expert:p0:delivery_lead")!!
        val retrieval = c.find("expert:p0:retrieval_engineer")!!

        // 顾问型：任何工具都拦截
        val advisorGate = ExpertOrchestrator.gateTool(lead, 64)
        assertFalse(advisorGate.allowed)
        assertTrue(advisorGate.reason.contains("顾问型"))

        // 白名单内且真实存在：放行
        assertTrue(ExpertOrchestrator.gateTool(tester, 64).allowed)

        // 白名单外：拦截（即便该工具真实存在）
        val outside = ExpertOrchestrator.gateTool(retrieval, 64)
        assertFalse(outside.allowed)
        assertTrue(outside.reason.contains("白名单"))

        // 不存在于 ToolRegistry 的工具：fail-closed
        val fake = tester.copy(allowedToolIds = listOf(999999))
        assertFalse(ExpertOrchestrator.gateTool(fake, 999999).allowed)
    }

    @Test
    fun highRiskGoalsRequireConfirmation() {
        val risky = listOf(
            "帮我转账 100 元给张三",
            "把手机里的照片全部删除",
            "帮我安装这个 apk",
            "开启无障碍权限并授予 deviceowner",
            "写入文件覆盖账本",
            "安装卸载那个应用"
        )
        risky.forEach { goal ->
            val screen = ExpertOrchestrator.screenGoal(goal)
            assertTrue("应判定为高风险：$goal -> ${screen.code}", screen.requiresConfirm)
            assertTrue(screen.reason.isNotBlank())
        }
        val safe = ExpertOrchestrator.screenGoal("帮我查一下本地知识库里有什么")
        assertFalse("只读目标不应被判定为高风险：${safe.reason}", safe.requiresConfirm)
    }

    @Test
    fun riskyGoalBlocksExecutorAndStopsAtNeedsConfirm() {
        val c = catalog()
        var invoked = 0
        val executor = ExpertToolExecutor { _, _, _ -> invoked++; "不该被调用" }
        val run = ExpertOrchestrator.run("帮我转账 100 元给张三", c, teamId = "team:delivery", executor = executor)
        assertEquals("高风险目标不得调用任何执行器", 0, invoked)
        assertTrue(run.steps.isNotEmpty())
        assertTrue("应存在待确认步骤", run.steps.any { it.status == ExpertStepStatus.NEEDS_CONFIRM })
        assertTrue(run.steps.filter { it.requiresConfirm }.all { ExpertEvidence.NEEDS_CONFIRM in it.evidence })
        assertTrue(run.remainingRisks.any { it.contains("待你确认") })
        // 安全/QA 复核必须是最后一步，且明确写出未自动执行
        val last = run.steps.last()
        assertEquals("安全 / QA 复核", last.title)
        assertTrue(last.output.contains("未自动执行"))
        assertTrue(run.report.contains("串行"))
        assertTrue(run.report.contains("剩余风险"))
    }

    @Test
    fun leadDecomposesAndAllStepsAreSerialAndTraceable() {
        val c = catalog()
        val run = ExpertOrchestrator.run("帮我把这个想法做成方案", c, teamId = "team:delivery")
        val lead = run.steps.first()
        assertTrue(lead.title.contains("团长拆解"))
        assertTrue(lead.output.contains("目标："))
        assertTrue(lead.output.contains("串行"))
        assertEquals(ExpertEvidence.MODEL_ADVICE, lead.evidence.first())
        assertTrue("所有步骤必须标串行", run.steps.all { it.mode == "串行" })
        // 步骤序号连续可追踪
        assertEquals((1..run.steps.size).toList(), run.steps.map { it.index })
        assertTrue(run.report.contains("【专家团"))
        assertTrue(run.report.contains("证据："))
        assertEquals("team:delivery", run.teamId)
    }

    @Test
    fun withoutExecutorNoStepClaimsExecutedFact() {
        val c = catalog()
        val run = ExpertOrchestrator.run("帮我检查本地知识库", c, teamId = "team:engineering", executor = null)
        val workSteps = run.steps.filter { it.title != "安全 / QA 复核" }
        assertTrue(
            "无执行器时不得出现「已执行事实」",
            workSteps.none { ExpertEvidence.EXECUTED_FACT in it.evidence }
        )
        assertTrue(workSteps.none { it.status == ExpertStepStatus.DONE && it.title.contains("工具执行") })
        assertTrue(run.remainingRisks.any { it.contains("没有真实工具执行结果") })
        assertTrue(run.report.contains("未验证") || run.report.contains("顾问建议"))
    }

    @Test
    fun whitelistedToolRunsAndIsRecordedAsExecutedFact() {
        val c = catalog()
        val calls = ArrayList<Pair<String, Int>>()
        val executor = ExpertToolExecutor { expert, toolId, _ ->
            calls += expert.id to toolId
            "只读结果#$toolId"
        }
        val run = ExpertOrchestrator.run("检查应用状态", c, teamId = "team:engineering", executor = executor)
        assertTrue("白名单内工具应被真实调用", calls.isNotEmpty())
        calls.forEach { (expertId, toolId) ->
            val expert = c.find(expertId)!!
            assertTrue("只能调用本人白名单工具", toolId in expert.allowedToolIds)
            assertFalse("顾问型不得调用工具", expert.advisoryOnly)
        }
        val toolStep = run.steps.firstOrNull { it.title.contains("工具执行") }
        assertTrue("应记录工具执行步骤", toolStep != null)
        assertTrue(ExpertEvidence.EXECUTED_FACT in toolStep!!.evidence)
        assertEquals(ExpertStepStatus.DONE, toolStep.status)
        assertTrue(toolStep.output.contains("只读结果#"))
    }

    @Test
    fun contentTeamAlsoBindsRealLocalExecution() {
        val c = catalog()
        val calls = ArrayList<String>()
        val workbench: (ExpertEntry, String) -> ExpertWorkbench.Outcome = { e, g ->
            calls += e.id
            ExpertWorkbench.Outcome(true, "全体专家大会诊", "会诊：$g", ExpertEvidence.LOCAL_KB)
        }
        val run = ExpertOrchestrator.run("写一段产品介绍", c, teamId = "team:content", workbench = workbench)
        assertTrue("内容团成员也必须走真实执行器", calls.isNotEmpty())
        val advisory = run.steps.filter { it.status == ExpertStepStatus.ADVISORY }
        assertTrue("不再输出空转顾问建议步骤", advisory.isEmpty())
        assertTrue("内容团成员全部绑定真实能力", c.find("expert:p0:copy_director")!!.bound)
        assertTrue(run.steps.any { it.title.contains("会诊") || it.title.contains("工作台") })
    }

    @Test
    fun emptyGoalDoesNotFabricateSteps() {
        val run = ExpertOrchestrator.run("   ", catalog(), teamId = "team:delivery")
        assertTrue(run.steps.isEmpty())
        assertTrue(run.report.contains("目标为空"))
        assertTrue(run.remainingRisks.any { it.contains("目标为空") })
    }

    @Test
    fun unknownTeamIdFallsBackToAdhocWithoutCrash() {
        val run = ExpertOrchestrator.run("帮我检查一下", catalog(), teamId = "team:unknown")
        assertTrue(run.steps.isNotEmpty())
        assertEquals("team:adhoc", run.teamId)
        assertTrue(run.report.contains("串行"))
    }
}
