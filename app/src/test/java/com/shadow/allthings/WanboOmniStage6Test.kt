package com.shadow.allthings

import com.shadow.allthings.a2a.A2aServer
import com.shadow.allthings.autonomy.AutonomyStateHolder
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.living.DoctorLifeKernel
import com.shadow.allthings.mcp.McpServer
import com.shadow.allthings.omni.AppCommandMap
import com.shadow.allthings.omni.ApprovalLevel
import com.shadow.allthings.omni.ApprovalOutcome
import com.shadow.allthings.omni.ApprovalPolicy
import com.shadow.allthings.omni.ApprovalRequest
import com.shadow.allthings.omni.AutomationJob
import com.shadow.allthings.omni.AutomationRunStatus
import com.shadow.allthings.omni.AutomationRuntime
import com.shadow.allthings.omni.AutomationRuntimeState
import com.shadow.allthings.omni.CapabilityDiscovery
import com.shadow.allthings.omni.CapabilityInvocation
import com.shadow.allthings.omni.CapabilityManifests
import com.shadow.allthings.omni.CapabilityRisk
import com.shadow.allthings.omni.CapabilitySource
import com.shadow.allthings.omni.CapabilityStatus
import com.shadow.allthings.omni.DualViewMode
import com.shadow.allthings.omni.DualViewPolicy
import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.omni.EnergyGovernor
import com.shadow.allthings.omni.EnergyMode
import com.shadow.allthings.omni.EnergyState
import com.shadow.allthings.omni.EvidenceGraph
import com.shadow.allthings.omni.IncidentKind
import com.shadow.allthings.omni.IncidentResponse
import com.shadow.allthings.omni.IncidentSeverity
import com.shadow.allthings.omni.IncidentStatus
import com.shadow.allthings.omni.OmniOrganism
import com.shadow.allthings.omni.OwaspAsiCoverage
import com.shadow.allthings.omni.ProtocolCompatibility
import com.shadow.allthings.omni.ToolProtocolCatalog
import com.shadow.allthings.security.AgentSecurityKernel
import com.shadow.allthings.security.LocalApprovalBroker
import com.shadow.allthings.security.ToolManifestGuard
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.Socket
import java.nio.file.Files

/**
 * v5.1 阶段 6：分级审批 / 清单回执 / 能耗治理 / 自动化运行时 / 应急响应 /
 * 双视图策略 / 协议版本 / OWASP ASI01-10 覆盖检查。
 */
class WanboOmniStage6Test {

    @Before
    fun setUp() {
        ApprovalPolicy.resetForTest()
        ToolManifestGuard.resetForTest()
        EnergyGovernor.resetForTest()
        AutomationRuntime.resetForTest()
        IncidentResponse.resetForTest()
        DualViewPolicy.resetForTest()
        AutonomyStateHolder.resetForTest()
        LocalApprovalBroker.resetForTest()
        DurableRunJournal.resetForTest()
        EvidenceGraph.resetForTest()
        CapabilityDiscovery.resetForTest()
        AppCommandMap.resetForTest()
        CapabilityManifests.resetForTest()
        AgentSecurityKernel.resetForTest(clearManifest = true)
    }

    @After
    fun tearDown() {
        McpServer.stop()
        CapabilityGuard.override("cross_device", null)
        LocalApprovalBroker.resetForTest()
        ApprovalPolicy.resetForTest()
        ToolManifestGuard.resetForTest()
        EnergyGovernor.resetForTest()
        AutomationRuntime.resetForTest()
        IncidentResponse.resetForTest()
        DualViewPolicy.resetForTest()
        AutonomyStateHolder.resetForTest()
    }

    // ------------------------------------------------------------ 分级审批

    @Test
    fun `分级审批五档裁决 阻断 预览确认 升级与统计`() {
        val auto = ApprovalPolicy.decide(
            ApprovalRequest(capabilityId = "tool:1", name = "读取", risk = CapabilityRisk.LOW, approval = ApprovalLevel.AUTO)
        )
        assertEquals(ApprovalOutcome.ALLOWED, auto.outcome)
        assertTrue(auto.allowed)
        assertFalse(auto.notify)

        val notify = ApprovalPolicy.decide(
            ApprovalRequest(capabilityId = "tool:2", name = "点击", risk = CapabilityRisk.MEDIUM, approval = ApprovalLevel.AUTO)
        )
        assertEquals(ApprovalOutcome.NOTIFIED, notify.outcome)
        assertTrue(notify.allowed)
        assertTrue(notify.notify)
        assertEquals(ApprovalLevel.NOTIFY, notify.effectiveLevel)

        val confirmReq = ApprovalRequest(
            capabilityId = "tool:26", name = "高危操作", risk = CapabilityRisk.HIGH, approval = ApprovalLevel.CONFIRM
        )
        val needsConfirm = ApprovalPolicy.decide(confirmReq)
        assertEquals(ApprovalOutcome.NEEDS_CONFIRM, needsConfirm.outcome)
        assertFalse(needsConfirm.allowed)
        assertTrue(needsConfirm.needsApproval)
        assertTrue(needsConfirm.reason.contains("需要"))

        val confirmed = ApprovalPolicy.decide(confirmReq.copy(confirmed = true))
        assertEquals(ApprovalOutcome.ALLOWED, confirmed.outcome)
        assertTrue(confirmed.allowed)

        val previewReq = ApprovalRequest(
            capabilityId = "tool:preview",
            name = "极高风险操作",
            risk = CapabilityRisk.CRITICAL,
            approval = ApprovalLevel.PREVIEW_CONFIRM
        )
        val needPreview = ApprovalPolicy.decide(previewReq)
        assertEquals(ApprovalOutcome.NEEDS_PREVIEW_CONFIRM, needPreview.outcome)
        assertTrue(needPreview.requiresPreview)
        assertTrue(needPreview.reason.contains("预览"))
        assertTrue(needPreview.preview.contains("预览："))
        assertTrue(needPreview.preview.contains("回滚="))

        val confirmNoPreview = ApprovalPolicy.decide(previewReq.copy(confirmed = true))
        assertEquals(ApprovalOutcome.NEEDS_PREVIEW_CONFIRM, confirmNoPreview.outcome)
        assertTrue(confirmNoPreview.reason.contains("先展示预览"))

        val previewConfirmed = ApprovalPolicy.decide(previewReq.copy(confirmed = true, previewShown = true))
        assertEquals(ApprovalOutcome.ALLOWED, previewConfirmed.outcome)
        assertTrue(previewConfirmed.allowed)

        assertEquals(
            ApprovalOutcome.BLOCKED,
            ApprovalPolicy.decide(ApprovalRequest(capabilityId = "tool:x", boundaryExcluded = true)).outcome
        )
        assertEquals(
            ApprovalOutcome.BLOCKED,
            ApprovalPolicy.decide(ApprovalRequest(capabilityId = "tool:x", unknown = true)).outcome
        )
        assertEquals(
            ApprovalOutcome.BLOCKED,
            ApprovalPolicy.decide(ApprovalRequest(capabilityId = "tool:x", manifestOk = false, manifestDetail = "描述变更")).outcome
        )
        assertEquals(
            ApprovalOutcome.BLOCKED,
            ApprovalPolicy.decide(
                ApprovalRequest(capabilityId = "tool:x", approval = ApprovalLevel.BLOCK, risk = CapabilityRisk.CRITICAL)
            ).outcome
        )

        val privileged = ApprovalPolicy.decide(
            ApprovalRequest(capabilityId = "tool:p", risk = CapabilityRisk.LOW, privileged = true)
        )
        assertEquals(ApprovalLevel.CONFIRM, privileged.effectiveLevel)
        assertEquals(ApprovalOutcome.NEEDS_CONFIRM, privileged.outcome)
        assertTrue(privileged.reason.contains("特权"))

        val irreversible = ApprovalPolicy.decide(
            ApprovalRequest(capabilityId = "tool:irr", risk = CapabilityRisk.LOW, reversible = false)
        )
        assertEquals(ApprovalLevel.CONFIRM, irreversible.effectiveLevel)

        val highRiskText = ApprovalPolicy.decide(
            ApprovalRequest(
                capabilityId = "tool:funds", risk = CapabilityRisk.LOW, highRiskLabel = "转账资金"
            )
        )
        assertEquals(ApprovalLevel.CONFIRM, highRiskText.effectiveLevel)
        assertTrue(highRiskText.reason.contains("高危"))

        val remoteMedium = ApprovalPolicy.decide(
            ApprovalRequest(
                capabilityId = "tool:remote",
                risk = CapabilityRisk.MEDIUM,
                source = CapabilitySource.MCP,
                caller = CapabilityInvocation.CALLER_MCP
            )
        )
        assertEquals(ApprovalLevel.CONFIRM, remoteMedium.effectiveLevel)

        val legacy = ApprovalPolicy.decide(
            ApprovalRequest(
                capabilityId = "tool:local",
                name = "本机高危",
                risk = CapabilityRisk.HIGH,
                approval = ApprovalLevel.CONFIRM,
                localFreedom = true
            )
        )
        assertEquals(ApprovalOutcome.ALLOWED, legacy.outcome)
        assertTrue(legacy.legacyLocal)
        assertTrue(legacy.reason.contains("最高自由度"))

        val stats = ApprovalPolicy.stats()
        assertTrue(stats.total >= 15)
        assertTrue(stats.blocked >= 4)
        assertTrue(stats.needsPreview >= 2)
        assertTrue(stats.legacyLocal >= 1)
        assertTrue(ApprovalPolicy.summary().contains("分级审批"))
        assertNotNull(ApprovalPolicy.last())
    }

    @Test
    fun `清单扩展记录待重审批 签发限时回执并按基线失效`() {
        val base = ToolProtocolCatalog.byId(1)
        val first = ToolManifestGuard.check(base, now = 1000L)
        assertTrue(first.ok)
        val changed = base.copy(description = base.description + " 被偷改的说明")
        val changedCheck = ToolManifestGuard.check(changed, now = 2000L)
        assertFalse(changedCheck.ok)
        assertTrue(ToolManifestGuard.pendingReapprovals().contains(base.id))
        assertTrue(ToolManifestGuard.summary().contains("待重新审批"))

        val receipt = ToolManifestGuard.approveWithReceipt(
            descriptor = changed,
            approvalLevel = ApprovalLevel.CONFIRM,
            approvedBy = "user",
            reason = "确认变更后重新批准",
            validForMs = 1000L,
            now = 5000L
        )
        assertEquals(base.id, receipt.capabilityId)
        assertEquals(changedCheck.record.digest, receipt.digest)
        assertFalse(ToolManifestGuard.pendingReapprovals().contains(base.id))
        assertTrue(ToolManifestGuard.verifyReceipt(receipt, changed, now = 5500L))
        assertTrue(ToolManifestGuard.summary().contains("审批回执"))

        val furtherTampered = changed.copy(description = changed.description + " 再次被改")
        assertFalse(ToolManifestGuard.verifyReceipt(receipt, furtherTampered, now = 5600L))
        assertFalse(ToolManifestGuard.verifyReceipt(receipt, changed, now = 6500L))
        assertEquals(1, ToolManifestGuard.receipts().size)
        assertEquals(receipt.receiptId, ToolManifestGuard.lastReceipt()?.receiptId)

        ToolManifestGuard.approve(base, now = 7000L)
        assertFalse(ToolManifestGuard.verifyReceipt(receipt, base, now = 7100L))
    }

    @Test
    fun `安全内核接入分级审批并签发重审批回执`() {
        val base = ToolProtocolCatalog.byId(1)
        assertEquals(ToolManifestGuard.baselineCount(), 0)
        val local = AgentSecurityKernel.authorize(
            base,
            CapabilityInvocation(base.id, CapabilityInvocation.CALLER_LOCAL, now = 1000L)
        )
        assertTrue(local.allowed)
        assertEquals(1, ApprovalPolicy.stats().total)

        val tampered = base.copy(description = base.description + " 偷偷追加指令")
        val denied = AgentSecurityKernel.authorize(
            tampered,
            CapabilityInvocation(tampered.id, CapabilityInvocation.CALLER_LOCAL, now = 2000L)
        )
        assertFalse(denied.allowed)
        assertTrue(denied.reason.contains("清单校验失败"))
        val receipt = ToolManifestGuard.approveWithReceipt(
            descriptor = tampered,
            approvalLevel = ApprovalLevel.CONFIRM,
            approvedBy = "user",
            reason = "人工复核后同意",
            now = 2500L
        )
        val reapproved = AgentSecurityKernel.authorize(
            tampered,
            CapabilityInvocation(
                tampered.id,
                CapabilityInvocation.CALLER_LOCAL,
                manifestReapproved = true,
                now = 3000L
            )
        )
        assertTrue(reapproved.allowed)
        assertTrue(ToolManifestGuard.verifyReceipt(receipt, tampered, now = 3100L))

        val remote = AgentSecurityKernel.authorizeTool(
            com.shadow.allthings.automation.ToolRegistry.tools.first { it.id == 26 },
            arg = "ls",
            confirmed = false,
            caller = CapabilityInvocation.CALLER_MCP,
            source = CapabilitySource.MCP,
            localFreedom = false
        )
        assertFalse(remote.allowed)
        assertTrue(remote.reason.contains("需要"))
        assertTrue(ApprovalPolicy.stats().needsConfirm >= 1)

        val remoteConfirmed = AgentSecurityKernel.authorizeTool(
            com.shadow.allthings.automation.ToolRegistry.tools.first { it.id == 26 },
            arg = "ls",
            confirmed = true,
            caller = CapabilityInvocation.CALLER_MCP,
            source = CapabilitySource.MCP,
            localFreedom = false
        )
        assertTrue(remoteConfirmed.allowed)
    }

    // ------------------------------------------------------------ 能耗治理

    @Test
    fun `能耗治理四档判定与观测更新`() {
        val normal = EnergyGovernor.evaluate()
        assertEquals(EnergyMode.NORMAL, normal.mode)
        assertTrue(normal.allowHeavyWork)
        assertTrue(normal.allowAutomation)
        assertTrue(normal.allowBackgroundLoop)
        assertEquals(3, normal.maxConcurrency)
        assertEquals(5, normal.recommendedVisionFps)

        val saver = EnergyGovernor.evaluate(EnergyState(batteryPercent = 15, charging = false))
        assertEquals(EnergyMode.SAVER, saver.mode)
        assertFalse(saver.allowHeavyWork)
        assertTrue(saver.allowAutomation)
        assertFalse(saver.allowBackgroundLoop)
        assertEquals(1, saver.maxConcurrency)
        assertEquals(2, saver.recommendedVisionFps)

        val thermalSaver = EnergyGovernor.evaluate(EnergyState(thermalStatus = 2))
        assertEquals(EnergyMode.SAVER, thermalSaver.mode)

        val critical = EnergyGovernor.evaluate(EnergyState(batteryPercent = 10, charging = false))
        assertEquals(EnergyMode.CRITICAL, critical.mode)
        assertFalse(critical.allowAutomation)
        assertEquals(0, critical.maxConcurrency)

        val thermalCritical = EnergyGovernor.evaluate(EnergyState(thermalStatus = 3))
        assertEquals(EnergyMode.CRITICAL, thermalCritical.mode)

        val suspended = EnergyGovernor.evaluate(EnergyState(batteryPercent = 5, charging = false))
        assertEquals(EnergyMode.SUSPENDED, suspended.mode)
        assertFalse(suspended.allowAutomation)

        val thermalSuspended = EnergyGovernor.evaluate(EnergyState(thermalStatus = 4))
        assertEquals(EnergyMode.SUSPENDED, thermalSuspended.mode)

        val memorySuspended = EnergyGovernor.evaluate(EnergyState(memoryPressure = 2))
        assertEquals(EnergyMode.SUSPENDED, memorySuspended.mode)

        val decision = EnergyGovernor.observeBattery(18, false, now = 1000L)
        assertEquals(EnergyMode.SAVER, decision.mode)
        assertEquals(18, EnergyGovernor.current().batteryPercent)
        assertFalse(EnergyGovernor.current().charging)
        assertEquals(1, EnergyGovernor.stats().samples)

        val afterMemory = EnergyGovernor.observeMemoryPressure(2, now = 2000L)
        assertEquals(EnergyMode.SUSPENDED, afterMemory.mode)
        assertEquals(2, EnergyGovernor.stats().samples)
        assertTrue(EnergyGovernor.stats().changes >= 2)
        assertTrue(EnergyGovernor.summary().contains("能耗治理"))
        assertTrue(EnergyGovernor.summary().contains("模式="))
    }

    // ------------------------------------------------------------ 自动化运行时

    @Test
    fun `自动化运行时门禁 成功失败重试与审批拦截`() {
        val okJob = AutomationJob(id = "wf:ok", name = "成功任务", source = "workflow", maxAttempts = 2)
        val okRun = AutomationRuntime.run(okJob, now = 1000L) { "✅ 已完成" }
        assertEquals(AutomationRunStatus.SUCCEEDED, okRun.status)
        assertTrue(okRun.verified)
        assertEquals(1, okRun.attempts)

        var attempts = 0
        val failJob = AutomationJob(id = "wf:fail", name = "失败任务", source = "workflow", maxAttempts = 2)
        val failRun = AutomationRuntime.run(failJob, now = 2000L) {
            attempts++
            "❌ 模拟失败"
        }
        assertEquals(AutomationRunStatus.FAILED, failRun.status)
        assertFalse(failRun.verified)
        assertEquals(2, failRun.attempts)
        assertEquals(2, attempts)
        val stats1 = AutomationRuntime.stats()
        assertEquals(1, stats1.succeeded)
        assertEquals(1, stats1.failed)
        assertEquals(1, stats1.consecutiveFailures)
        assertEquals(0, stats1.active)

        // 成功一次清零连续失败
        AutomationRuntime.run(okJob, now = 3000L) { "ok" }
        assertEquals(0, AutomationRuntime.stats().consecutiveFailures)

        val approvalJob = AutomationJob(
            id = "wf:approval", name = "需确认任务", source = "workflow", requiresApproval = true
        )
        val skippedApproval = AutomationRuntime.run(approvalJob, confirmed = false, now = 4000L) { "ok" }
        assertEquals(AutomationRunStatus.SKIPPED, skippedApproval.status)
        assertTrue(skippedApproval.admissionReason.contains("需要本机确认"))
        val confirmedRun = AutomationRuntime.run(approvalJob, confirmed = true, now = 4100L) { "ok" }
        assertEquals(AutomationRunStatus.SUCCEEDED, confirmedRun.status)

        val criticalJob = AutomationJob(
            id = "wf:critical", name = "极高风险任务", source = "workflow", risk = CapabilityRisk.CRITICAL
        )
        assertEquals(
            AutomationRunStatus.SKIPPED,
            AutomationRuntime.run(criticalJob, confirmed = false, now = 4200L) { "ok" }.status
        )

        val stats2 = AutomationRuntime.stats()
        assertTrue(stats2.runs >= 6)
        assertTrue(stats2.skipped >= 2)
        assertTrue(AutomationRuntime.summary().contains("自动化运行时"))
    }

    @Test
    fun `自动化运行时暂停 急停 并发上限 能耗与应急联动`() {
        val job = AutomationJob(id = "wf:gate", name = "门禁任务", source = "workflow")

        AutomationRuntime.pause("维护中")
        assertEquals(AutomationRuntimeState.PAUSED, AutomationRuntime.state())
        val pausedRun = AutomationRuntime.run(job, now = 1000L) { "ok" }
        assertEquals(AutomationRunStatus.SKIPPED, pausedRun.status)
        assertTrue(pausedRun.admissionReason.contains("暂停"))

        AutomationRuntime.resume()
        assertEquals(AutomationRuntimeState.RUNNING, AutomationRuntime.state())
        assertEquals(AutomationRunStatus.SUCCEEDED, AutomationRuntime.run(job, now = 1100L) { "ok" }.status)

        AutomationRuntime.halt("用户急停")
        assertEquals(AutomationRuntimeState.HALTED, AutomationRuntime.state())
        val haltedRun = AutomationRuntime.run(job, now = 1200L) { "ok" }
        assertEquals(AutomationRunStatus.SKIPPED, haltedRun.status)
        assertTrue(haltedRun.admissionReason.contains("急停"))
        AutomationRuntime.resume()

        AutonomyStateHolder.setKillSwitch(true)
        val killRun = AutomationRuntime.run(job, now = 1300L) { "ok" }
        assertEquals(AutomationRunStatus.SKIPPED, killRun.status)
        assertTrue(killRun.admissionReason.contains("全局急停"))
        AutonomyStateHolder.setKillSwitch(false)

        // 能耗危急：门禁直接拒绝
        val energyRun = AutomationRuntime.run(job, now = 1400L, energy = EnergyState(thermalStatus = 4)) { "ok" }
        assertEquals(AutomationRunStatus.SKIPPED, energyRun.status)
        assertTrue(energyRun.admissionReason.contains("能耗治理拦截"))

        // 节能模式并发上限 1
        val saver = EnergyState(batteryPercent = 15, charging = false)
        val t1 = AutomationRuntime.claim(job, now = 1500L, energy = saver)
        assertTrue(t1.admitted)
        val t2 = AutomationRuntime.claim(
            AutomationJob(id = "wf:gate2", name = "第二任务", source = "workflow"),
            now = 1510L,
            energy = saver
        )
        assertFalse(t2.admitted)
        assertTrue(t2.admission.reason.contains("并发已满"))
        AutomationRuntime.finish(t1, ok = true, detail = "完成", now = 1600L)
        val t3 = AutomationRuntime.claim(
            AutomationJob(id = "wf:gate2", name = "第二任务", source = "workflow"),
            now = 1700L,
            energy = saver
        )
        assertTrue(t3.admitted)
        AutomationRuntime.finish(t3, ok = true, detail = "完成", now = 1800L)

        // 应急响应：登记即暂停运行时，解决后恢复
        val incident = IncidentResponse.report(
            IncidentKind.AUTOMATION_FAILURE, "连续失败", "测试应急联动", source = "test", now = 2000L
        )
        assertEquals(AutomationRuntimeState.PAUSED, AutomationRuntime.state())
        assertTrue(IncidentResponse.isActive())
        val duringIncident = AutomationRuntime.run(job, now = 2100L) { "ok" }
        assertEquals(AutomationRunStatus.SKIPPED, duringIncident.status)
        assertTrue(duringIncident.admissionReason.contains("暂停") || duringIncident.admissionReason.contains("应急"))
        assertNotNull(IncidentResponse.resolve(incident.id, "已恢复", clearCircuit = true, now = 2200L))
        assertEquals(AutomationRuntimeState.RUNNING, AutomationRuntime.state())
        assertEquals(AutomationRunStatus.SUCCEEDED, AutomationRuntime.run(job, now = 2300L) { "ok" }.status)
    }

    // ------------------------------------------------------------ 应急响应

    @Test
    fun `应急响应登记 去重 遏制 恢复与落盘重启`() {
        val dir = Files.createTempDirectory("incident-response-test").toFile()
        val file = File(dir, "incidents.json")
        try {
            IncidentResponse.attachStorage(file)
            val incident = IncidentResponse.report(
                kind = IncidentKind.CRASH,
                title = "模拟崩溃",
                detail = "测试崩溃遏制",
                source = "test",
                now = 1000L
            )
            assertEquals(IncidentSeverity.CRITICAL, incident.severity)
            assertEquals(IncidentStatus.CONTAINED, incident.status)
            assertTrue(incident.containment.contains("暂停自动化运行时"))
            assertTrue(incident.containment.any { it.contains("熔断") })
            assertEquals(AutomationRuntimeState.PAUSED, AutomationRuntime.state())
            assertTrue(AutonomyStateHolder.circuitOpen)
            assertTrue(file.isFile)
            assertTrue(IncidentResponse.summary().contains("应急响应"))

            val dedup = IncidentResponse.report(
                kind = IncidentKind.CRASH,
                title = "再次崩溃",
                detail = "补充信息",
                severity = IncidentSeverity.INFO,
                now = 1500L
            )
            assertEquals(incident.id, dedup.id)
            assertEquals(IncidentSeverity.CRITICAL, dedup.severity)
            assertTrue(dedup.detail.contains("补充信息"))
            assertEquals(1, IncidentResponse.activeCount())
            assertEquals(1, IncidentResponse.history().size)

            val recovering = IncidentResponse.markRecovering(incident.id, "开始修复", now = 1600L)
            assertEquals(IncidentStatus.RECOVERING, recovering?.status)
            val resolved = IncidentResponse.resolve(incident.id, "修复完成", clearCircuit = true, now = 1700L)
            assertEquals(IncidentStatus.RESOLVED, resolved?.status)
            assertEquals(1700L, resolved?.resolvedAt)
            assertFalse(IncidentResponse.isActive())
            assertEquals(AutomationRuntimeState.RUNNING, AutomationRuntime.state())
            assertFalse(AutonomyStateHolder.circuitOpen)
            assertNull(IncidentResponse.resolve("不存在的事件", now = 1800L))

            // 人工演练事件：不打开熔断，但同样遏制运行时，批量解除后恢复
            val manual = IncidentResponse.report(
                IncidentKind.MANUAL, "用户手动演练", "演练", source = "user", now = 2000L
            )
            assertEquals(IncidentSeverity.MINOR, manual.severity)
            assertTrue(manual.containment.contains("暂停自动化运行时"))
            assertFalse(AutonomyStateHolder.circuitOpen)
            val energyIncident = IncidentResponse.report(
                IncidentKind.ENERGY_CRITICAL, "温度过高", "测试能耗应急", now = 2100L
            )
            assertTrue(energyIncident.containment.any { it.contains("限制重型任务") })
            assertEquals(2, IncidentResponse.activeCount())
            assertEquals(2, IncidentResponse.resolveAll("批量恢复", clearCircuit = true, now = 2200L))
            assertFalse(IncidentResponse.isActive())
            assertEquals(AutomationRuntimeState.RUNNING, AutomationRuntime.state())

            // 落盘重启恢复
            IncidentResponse.resetForTest()
            IncidentResponse.attachStorage(file)
            assertEquals(3, IncidentResponse.history().size)
            assertNotNull(IncidentResponse.get(incident.id))
            assertEquals(IncidentStatus.RESOLVED, IncidentResponse.get(incident.id)?.status)
        } finally {
            IncidentResponse.resetForTest()
            file.parentFile?.deleteRecursively()
        }
    }

    // ------------------------------------------------------------ 双视图

    @Test
    fun `双视图脱敏 未验证成功拦截 审计留痕与模式渲染`() {
        val entry = DualViewPolicy.record(
            action = "打开设置",
            result = "已打开设置，密码是 Abc@12345，手机 13812345678",
            verified = true,
            risk = CapabilityRisk.HIGH,
            approval = ApprovalLevel.CONFIRM,
            evidenceId = "ev:1",
            now = 1000L
        )
        assertTrue(entry.verified)
        assertTrue(entry.redacted)
        assertFalse(entry.userText.contains("Abc@12345"))
        assertFalse(entry.userText.contains("13812345678"))
        assertTrue(entry.userText.contains("密码=***"))
        assertTrue(entry.userText.startsWith("⚠ 高风险"))
        assertTrue(entry.userText.contains("审批级别：确认"))
        assertTrue(entry.auditText.contains("证据=ev:1"))
        assertTrue(entry.auditText.contains("风险=高"))
        assertTrue(entry.violations.isEmpty())
        assertTrue(entry.valid)
        assertTrue(entry.summary().contains("双视图"))
        assertTrue(entry.render(DualViewMode.DUAL).contains("【用户视图】"))
        assertTrue(entry.render(DualViewMode.DUAL).contains("【审计视图】"))
        assertEquals(entry.userText, entry.render(DualViewMode.USER_ONLY))
        assertEquals(entry.auditText, entry.render(DualViewMode.AUDIT_ONLY))

        val fake = DualViewPolicy.record(
            action = "付款",
            result = "已完成",
            verified = false,
            risk = CapabilityRisk.MEDIUM,
            now = 1100L
        )
        assertFalse(fake.verified)
        assertTrue(fake.violations.any { it.contains("未验证") || it.contains("成功") })
        assertTrue(fake.userText.startsWith("未验证："))
        assertTrue(fake.userText.contains("未取得回读证据"))
        assertTrue(fake.auditText.contains("验证=未验证"))
        assertFalse(fake.valid)

        val real = DualViewPolicy.record(
            action = "打开设置",
            result = "已打开设置",
            verified = true,
            now = 1200L
        )
        assertTrue(real.violations.isEmpty())
        assertTrue(real.valid)

        val stats = DualViewPolicy.stats()
        assertEquals(3, stats.entries)
        assertTrue(stats.violations >= 1)
        assertTrue(stats.redacted >= 1)
        assertEquals(DualViewMode.DUAL, stats.mode)
        DualViewPolicy.setMode(DualViewMode.USER_ONLY)
        assertEquals(DualViewMode.USER_ONLY, DualViewPolicy.mode())
        assertTrue(DualViewPolicy.renderLast().startsWith("已打开设置"))
        assertTrue(DualViewPolicy.summary().contains("双视图"))

        // compose 是纯函数，不写入统计
        val before = DualViewPolicy.stats().entries
        DualViewPolicy.compose("探测", "已完成", verified = false, evidenceId = "probe")
        assertEquals(before, DualViewPolicy.stats().entries)
    }

    // ------------------------------------------------------------ 协议版本

    @Test
    fun `协议版本协商与 MCP A2A 实际声明`() {
        assertTrue(ProtocolCompatibility.selfCheck())
        assertEquals("2026-07-28", ProtocolCompatibility.MCP_PROTOCOL_VERSION)
        assertEquals("2026-07-28", ProtocolCompatibility.negotiateMcp("2026-07-28"))
        assertEquals("2024-11-05", ProtocolCompatibility.negotiateMcp("2024-11-05"))
        assertEquals("2026-07-28", ProtocolCompatibility.negotiateMcp("未知版本"))
        assertEquals("2026-07-28", ProtocolCompatibility.negotiateMcp(null))
        assertEquals("1.0.1", ProtocolCompatibility.negotiateA2a("1.0.1"))
        assertEquals("1.0.0", ProtocolCompatibility.negotiateA2a("1.0.0"))
        assertEquals("1.0.1", ProtocolCompatibility.negotiateA2a("未知版本"))
        assertTrue(ProtocolCompatibility.summary().contains("MCP 2026-07-28"))
        assertTrue(ProtocolCompatibility.summary().contains("A2A 1.0.1"))

        CapabilityGuard.override("cross_device", true)
        McpServer.stop()
        LocalApprovalBroker.resetForTest()
        val started = McpServer.start(0, "stage6-token")
        assertTrue(started.isSuccess)
        try {
            val port = McpServer.port
            val auth = mapOf("Authorization" to "Bearer stage6-token")
            val initNew = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("method", "initialize")
                .put("params", JSONObject().put("protocolVersion", "2026-07-28"))
                .toString()
            val rNew = http(port, "POST", "/", auth, initNew)
            assertEquals(200, rNew.first)
            assertTrue(rNew.second.contains("\"protocolVersion\":\"2026-07-28\""))
            assertTrue(rNew.second.contains("\"version\":\"" + com.shadow.allthings.BuildConfig.VERSION_NAME + "\""))
            assertTrue(rNew.second.contains("\"protocolVersions\""))

            val initOld = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 2)
                .put("method", "initialize")
                .put("params", JSONObject().put("protocolVersion", "2024-11-05"))
                .toString()
            assertTrue(http(port, "POST", "/", auth, initOld).second.contains("\"protocolVersion\":\"2024-11-05\""))

            val initDefault = JSONObject()
                .put("jsonrpc", "2.0").put("id", 3).put("method", "initialize").put("params", JSONObject()).toString()
            assertTrue(http(port, "POST", "/", auth, initDefault).second.contains("\"protocolVersion\":\"2026-07-28\""))

            val info = http(port, "GET", "/", auth)
            assertEquals(200, info.first)
            assertTrue(info.second.contains("\"protocolVersion\":\"2026-07-28\""))
        } finally {
            McpServer.stop()
        }

        val a2a = A2aServer({ text -> "echo:$text" }, "a2a-stage6-token")
        try {
            assertTrue(a2a.start(0).contains("127.0.0.1"))
            val card = http(
                a2a.port, "GET", "/.well-known/agent-card.json",
                mapOf("X-Shadow-Token" to "a2a-stage6-token")
            )
            assertEquals(200, card.first)
            assertTrue(card.second.contains("\"protocolVersion\":\"1.0.1\""))
            assertTrue(card.second.contains("\"version\":\"" + com.shadow.allthings.BuildConfig.VERSION_NAME + "\""))
            assertTrue(card.second.contains("1.0.0"))
            assertTrue(card.second.contains("1.0.1"))
        } finally {
            a2a.stop()
        }
    }

    // ------------------------------------------------------------ OWASP ASI

    @Test
    fun `OWASP ASI01到10 全部真实探测覆盖且无副作用`() {
        val approvalsBefore = ApprovalPolicy.stats().total
        val dualBefore = DualViewPolicy.stats().entries
        val incidentsBefore = IncidentResponse.stats().total
        val runsBefore = AutomationRuntime.stats().runs
        val report = OwaspAsiCoverage.inspect(now = 1000L)
        assertEquals(10, report.total)
        assertEquals(10, report.covered)
        assertEquals(0, report.gaps)
        assertEquals(0, report.partial)
        assertTrue(report.complete)
        assertEquals(
            (1..10).map { "ASI" + it.toString().padStart(2, '0') },
            report.controls.map { it.id }
        )
        assertTrue(report.controls.all { it.name.isNotBlank() && it.title.isNotBlank() })
        assertTrue(report.controls.all { it.localControls.isNotEmpty() && it.evidence.isNotBlank() })
        assertTrue(report.summary().contains("OWASP ASI01-10 覆盖：10/10"))
        assertTrue(report.render().contains("ASI01"))
        assertTrue(report.render().contains("ASI10"))
        assertTrue(OwaspAsiCoverage.summary().contains("10/10"))
        assertEquals(approvalsBefore, ApprovalPolicy.stats().total)
        assertEquals(dualBefore, DualViewPolicy.stats().entries)
        assertEquals(incidentsBefore, IncidentResponse.stats().total)
        assertEquals(runsBefore, AutomationRuntime.stats().runs)
    }

    // ------------------------------------------------------------ 主链路接入

    @Test
    fun `生命内核接入运行治理并记录双视图`() {
        val kernel = DoctorLifeKernel(clock = { 5000L })
        val turn = kernel.begin("今天做什么", source = "test", now = 5000L)
        assertTrue(turn.context.sections.any { it.name == "运行治理" })
        assertTrue(turn.context.citations.any { it.evidenceId == "ctx:governance" })
        assertTrue(turn.context.text.contains("自动化运行时"))
        assertTrue(turn.context.text.contains("能耗治理"))
        assertTrue(turn.context.text.contains("协议兼容"))

        val before = DualViewPolicy.stats().entries
        kernel.finish(turn, "已完成", ok = false, now = 5100L)
        val afterFail = DualViewPolicy.stats().entries
        assertEquals(before + 1, afterFail)
        val failEntry = DualViewPolicy.last()
        assertNotNull(failEntry)
        assertFalse(failEntry!!.verified)
        assertTrue(failEntry.userText.startsWith("未验证："))
        assertTrue(failEntry.violations.isNotEmpty())

        val turn2 = kernel.begin("打开设置", source = "test", now = 6000L)
        kernel.finish(turn2, "好的，已打开设置", ok = true, now = 6100L)
        val okEntry = DualViewPolicy.last()
        assertNotNull(okEntry)
        assertTrue(okEntry!!.verified)
        assertTrue(okEntry.violations.isEmpty())
        assertTrue(okEntry.auditText.contains("动作="))
        kernel.discourse.reset()
    }

    @Test
    fun `全器官快照汇总阶段6运行治理与协议覆盖`() {
        EnergyGovernor.observeBattery(15, false, now = 1000L)
        val job = AutomationJob(id = "wf:snapshot", name = "快照任务", source = "workflow")
        assertEquals(AutomationRunStatus.SUCCEEDED, AutomationRuntime.run(job, now = 1100L) { "ok" }.status)
        DualViewPolicy.record("快照动作", "已完成", verified = true, now = 1200L)
        assertEquals(
            ApprovalOutcome.NEEDS_CONFIRM,
            ApprovalPolicy.decide(
                ApprovalRequest(
                    capabilityId = "tool:snap", risk = CapabilityRisk.HIGH, approval = ApprovalLevel.CONFIRM
                )
            ).outcome
        )
        ApprovalPolicy.decide(ApprovalRequest(capabilityId = "tool:block", approval = ApprovalLevel.BLOCK))
        IncidentResponse.report(IncidentKind.MANUAL, "演练事件", "快照应急", source = "test", now = 1300L)

        val state = OmniOrganism.snapshot()
        assertEquals("PAUSED", state.automationState)
        assertTrue(state.automationSucceeded >= 1)
        assertEquals("SAVER", state.energyMode)
        assertEquals(15, state.energyBatteryPercent)
        assertEquals(1, state.incidentActive)
        assertEquals(1, state.incidentTotal)
        assertEquals("演练事件", state.lastIncident)
        assertTrue(state.approvalDecisions >= 2)
        assertTrue(state.approvalBlocked >= 1)
        assertEquals(1, state.dualViewEntries)
        assertEquals("2026-07-28", state.mcpProtocol)
        assertEquals("1.0.1", state.a2aProtocol)
        assertEquals(10, state.asiCovered)
        assertEquals(10, state.asiTotal)
        val summary = state.summary()
        assertTrue(summary.contains("自动化运行时"))
        assertTrue(summary.contains("能耗"))
        assertTrue(summary.contains("应急"))
        assertTrue(summary.contains("分级审批"))
        assertTrue(summary.contains("双视图"))
        assertTrue(summary.contains("MCP 2026-07-28/A2A 1.0.1"))
        assertTrue(summary.contains("OWASP ASI 10/10"))
    }

    @Test
    fun `阶段6治理已接入应用装配 内核 工作流 事件桥 视图与协议服务`() {
        val app = locate("core/ShadowApp.kt").readText() + locate("core/ShadowRuntime.kt").readText()
        assertTrue(app.contains("ResilienceGovernance"))
        assertTrue(app.contains("IncidentResponse.attachStorage"))
        assertTrue(app.contains("EnergyGovernor.observeMemoryPressure"))
        assertTrue(app.contains("IncidentKind.CRASH"))
        val kernel = locate("living/DoctorLifeKernel.kt").readText()
        assertTrue(kernel.contains("运行治理"))
        assertTrue(kernel.contains("ctx:governance"))
        assertTrue(kernel.contains("DualViewPolicy.record"))
        val vm = locate("ui/ShadowViewModel.kt").readText()
        assertTrue(vm.contains("应急状态"))
        assertTrue(vm.contains("双视图"))
        assertTrue(vm.contains("OwaspAsiCoverage"))
        assertTrue(vm.contains("ApprovalPolicy"))
        val engine = locate("workflow/WorkflowEngine.kt").readText()
        assertTrue(engine.contains("AutomationRuntime.claim"))
        assertTrue(engine.contains("AutomationRuntime.finish"))
        val bridge = locate("workflow/AutomationEventBridge.kt").readText()
        assertTrue(bridge.contains("EnergyGovernor.observeBattery"))
        val mcp = locate("mcp/McpServer.kt").readText()
        assertTrue(mcp.contains("ProtocolCompatibility.negotiateMcp"))
        val a2a = locate("a2a/A2aServer.kt").readText()
        assertTrue(a2a.contains("ProtocolCompatibility.A2A_PROTOCOL_VERSION"))
    }

    // ------------------------------------------------------------ 工具

    private fun locate(rel: String): File {
        val candidates = listOf(
            File("app/src/main/java/com/shadow/allthings/$rel"),
            File("src/main/java/com/shadow/allthings/$rel"),
            File("../app/src/main/java/com/shadow/allthings/$rel")
        )
        candidates.firstOrNull { it.isFile }?.let { return it }
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val a = File(dir, "app/src/main/java/com/shadow/allthings/$rel")
            if (a.isFile) return a
            val b = File(dir, "src/main/java/com/shadow/allthings/$rel")
            if (b.isFile) return b
            dir = dir.parentFile
        }
        error("找不到源文件 $rel")
    }

    private fun http(
        port: Int,
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: String = ""
    ): Pair<Int, String> {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 6000
            val bytes = body.toByteArray(Charsets.UTF_8)
            val req = buildString {
                append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                append("Host: 127.0.0.1:").append(port).append("\r\n")
                headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                if (body.isNotEmpty()) {
                    if (!headers.keys.any { it.equals("Content-Type", true) }) {
                        append("Content-Type: application/json\r\n")
                    }
                    append("Content-Length: ").append(bytes.size).append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            val out = socket.getOutputStream()
            out.write(req.toByteArray(Charsets.UTF_8))
            if (body.isNotEmpty()) out.write(bytes)
            out.flush()
            val text = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val status = text.lineSequence().firstOrNull()
                ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            return status to text.substringAfter("\r\n\r\n", "")
        }
    }
}
