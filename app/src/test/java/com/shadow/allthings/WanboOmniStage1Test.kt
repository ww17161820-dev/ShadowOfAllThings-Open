package com.shadow.allthings

import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.omni.ApprovalLevel
import com.shadow.allthings.omni.CapabilityDescriptor
import com.shadow.allthings.omni.CapabilityDigest
import com.shadow.allthings.omni.CapabilityEvidence
import com.shadow.allthings.omni.CapabilityInvocation
import com.shadow.allthings.omni.CapabilityLayer
import com.shadow.allthings.omni.CapabilityRisk
import com.shadow.allthings.omni.CapabilitySource
import com.shadow.allthings.omni.CapabilityStatus
import com.shadow.allthings.omni.GoalContract
import com.shadow.allthings.omni.PrivacyMode
import com.shadow.allthings.omni.ToolProtocolCatalog
import com.shadow.allthings.omni.VerificationMode
import com.shadow.allthings.security.AgentSecurityKernel
import com.shadow.allthings.security.ManifestChange
import com.shadow.allthings.security.ToolManifestGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v5.1 阶段 1：能力契约、89 工具协议、清单基线与安全内核单测。
 */
class WanboOmniStage1Test {

    @Before
    fun setUp() {
        AgentSecurityKernel.resetForTest(clearManifest = true)
    }

    @After
    fun tearDown() {
        AgentSecurityKernel.resetForTest(clearManifest = true)
    }

    @Test
    fun `89项工具全部完成协议化且字段完整`() {
        val descriptors = ToolProtocolCatalog.all
        assertEquals(89, descriptors.size)
        assertEquals(89, ToolRegistry.tools.size)
        assertEquals(89, descriptors.map { it.id }.distinct().size)
        assertEquals((1..89).map { "tool:$it" }.toSet(), descriptors.map { it.id }.toSet())

        for (d in descriptors) {
            assertFalse("能力 ${d.id} 不应是未知状态", d.isUnknown)
            assertEquals(CapabilityStatus.READY, d.status)
            assertTrue("名称不能为空", d.name.isNotBlank())
            assertTrue("描述不能为空", d.description.isNotBlank())
            assertTrue("前置条件不能为空", d.preconditions.isNotEmpty())
            assertTrue("后置条件不能为空", d.postconditions.isNotEmpty())
            assertTrue("超时必须大于0", d.timeoutMs > 0)
            assertTrue("重试次数必须大于0", d.maxAttempts > 0)
            assertTrue("回滚说明不能为空", d.rollback.isNotBlank())
            assertTrue("验证方式不能缺失", d.verifier != VerificationMode.NONE)
            assertTrue("层归属不能为空", d.layer.label.isNotBlank())
        }
        val stats = ToolProtocolCatalog.stats()
        assertEquals(89, stats.total)
        assertEquals(89, stats.byLayer.values.sum())
        assertEquals(89, stats.byRisk.values.sum())
        assertEquals(89, stats.byApproval.values.sum())
        assertEquals(89, stats.byLayer[CapabilityLayer.EXECUTION]!! +
            (stats.byLayer[CapabilityLayer.PERCEPTION] ?: 0) +
            (stats.byLayer[CapabilityLayer.COGNITION] ?: 0) +
            (stats.byLayer[CapabilityLayer.MEMORY] ?: 0) +
            (stats.byLayer[CapabilityLayer.RUNTIME] ?: 0) +
            (stats.byLayer[CapabilityLayer.COLLABORATION] ?: 0))
        assertTrue(ToolProtocolCatalog.summary().contains("能力协议 89 项"))
    }

    @Test
    fun `工具风险分级符合读写与硬件语义`() {
        fun risk(id: Int) = ToolProtocolCatalog.byId(id).risk
        fun approval(id: Int) = ToolProtocolCatalog.byId(id).approval

        assertEquals(CapabilityRisk.LOW, risk(1))       // 读屏
        assertEquals(ApprovalLevel.AUTO, approval(1))
        assertEquals(CapabilityRisk.MEDIUM, risk(2))    // 看图点击文字
        assertEquals(ApprovalLevel.NOTIFY, approval(2))
        assertEquals(CapabilityRisk.HIGH, risk(26))     // Shell
        assertEquals(ApprovalLevel.CONFIRM, approval(26))
        assertEquals(CapabilityRisk.HIGH, risk(41))     // 沙箱脚本
        assertEquals(CapabilityRisk.MEDIUM, risk(56))   // 锻造技能卡
        assertEquals(CapabilityRisk.LOW, risk(57))      // 生命体征
        assertEquals(CapabilityRisk.LOW, risk(67))      // USB 列表
        assertEquals(CapabilityRisk.MEDIUM, risk(68))   // USB 接入
        assertEquals(CapabilityRisk.HIGH, risk(69))     // USB 写入
        assertEquals(CapabilityRisk.HIGH, risk(76))     // 蓝牙 HID 键入
        assertEquals(CapabilityRisk.LOW, risk(85))      // Modbus 读取
        assertEquals(CapabilityRisk.HIGH, risk(86))     // Modbus 写入
        assertEquals(VerificationMode.HARDWARE, ToolProtocolCatalog.byId(69).verifier)
        assertTrue(ToolProtocolCatalog.byId(26).privileged)
        assertFalse(ToolProtocolCatalog.byId(69).reversible)
        assertTrue(ToolProtocolCatalog.byId(1).idempotent)
        assertTrue(ToolProtocolCatalog.byId(1).reversible)
    }

    @Test
    fun `未知工具默认极高风险且被安全内核拒绝`() {
        val unknown = ToolProtocolCatalog.byId(9999)
        assertTrue(unknown.isUnknown)
        assertEquals(CapabilityRisk.CRITICAL, unknown.risk)
        assertEquals(ApprovalLevel.PREVIEW_CONFIRM, unknown.approval)

        val tool = ShadowTool(9999, "影子工具", "未知", ShadowTool.Kind.SYSTEM, "x")
        val decision = AgentSecurityKernel.authorizeTool(tool)
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("未注册"))
        assertEquals(CapabilityRisk.CRITICAL, decision.risk)
    }

    @Test
    fun `清单基线首次登记后描述或约束变化必须重新审批`() {
        val base = ToolProtocolCatalog.byId(1)
        val first = ToolManifestGuard.check(base, now = 1000L)
        assertTrue(first.ok)
        assertEquals(ManifestChange.NEW_BASELINE, first.change)
        assertFalse(first.requiresReapproval)

        val same = ToolManifestGuard.check(base, now = 2000L)
        assertTrue(same.ok)
        assertEquals(ManifestChange.NONE, same.change)
        assertFalse(same.requiresReapproval)

        val changedDesc = base.copy(description = base.description + " 被偷改的指引")
        val descCheck = ToolManifestGuard.check(changedDesc, now = 3000L)
        assertFalse(descCheck.ok)
        assertEquals(ManifestChange.DESCRIPTION_CHANGED, descCheck.change)
        assertTrue(descCheck.requiresReapproval)

        val changedSchema = base.copy(risk = CapabilityRisk.HIGH, approval = ApprovalLevel.CONFIRM)
        val schemaCheck = ToolManifestGuard.check(changedSchema, now = 4000L)
        assertFalse(schemaCheck.ok)
        assertTrue(schemaCheck.requiresReapproval)
        assertTrue(
            schemaCheck.change == ManifestChange.SCHEMA_CHANGED ||
                schemaCheck.change == ManifestChange.DESCRIPTION_AND_SCHEMA_CHANGED
        )

        val approved = ToolManifestGuard.approve(changedDesc, now = 5000L)
        assertEquals("tool:1", approved.capabilityId)
        val afterApprove = ToolManifestGuard.check(changedDesc, now = 6000L)
        assertTrue(afterApprove.ok)
        assertEquals(ManifestChange.NONE, afterApprove.change)
    }

    @Test
    fun `清单基线可落盘并在重启后识别变更`() {
        val file = java.io.File.createTempFile("shadow-manifest-test", ".tsv")
        try {
            ToolManifestGuard.resetForTest()
            ToolManifestGuard.attachStorage(file)
            val base = ToolProtocolCatalog.byId(1)
            val first = ToolManifestGuard.check(base, now = 1000L)
            assertTrue(first.ok)
            assertEquals(ManifestChange.NEW_BASELINE, first.change)
            assertTrue(file.length() > 0)

            // 模拟重启：进程内基线清空，从磁盘重新加载
            ToolManifestGuard.resetForTest()
            ToolManifestGuard.attachStorage(file)
            val reloaded = ToolManifestGuard.check(base, now = 2000L)
            assertTrue(reloaded.ok)
            assertEquals(ManifestChange.NONE, reloaded.change)

            val changed = base.copy(description = base.description + " 更新后的描述")
            val afterChange = ToolManifestGuard.check(changed, now = 3000L)
            assertFalse(afterChange.ok)
            assertEquals(ManifestChange.DESCRIPTION_CHANGED, afterChange.change)
        } finally {
            ToolManifestGuard.resetForTest()
            file.delete()
        }
    }

    @Test
    fun `安全内核校验身份与能力边界`() {
        val descriptor = ToolProtocolCatalog.byId(1)
        val badCaller = CapabilityInvocation(
            capabilityId = descriptor.id,
            caller = "未知调用方",
            source = CapabilitySource.LOCAL,
            now = 1000L
        )
        val denied = AgentSecurityKernel.authorize(descriptor, badCaller)
        assertFalse(denied.allowed)
        assertTrue(denied.reason.contains("身份"))

        val excluded = descriptor.copy(
            id = "tool:excluded",
            status = CapabilityStatus.BOUNDARY_EXCLUDED,
            description = "边界外测试"
        )
        val excludedDecision = AgentSecurityKernel.authorize(
            excluded,
            CapabilityInvocation(
                capabilityId = excluded.id,
                caller = CapabilityInvocation.CALLER_LOCAL,
                source = CapabilitySource.LOCAL,
                now = 1000L
            )
        )
        assertFalse(excludedDecision.allowed)
        assertTrue(excludedDecision.reason.contains("边界外"))
    }

    @Test
    fun `本机最高自由度放行但远程高危与清单篡改会拦截`() {
        val shell = ToolRegistry.tools.first { it.id == 26 }
        val local = AgentSecurityKernel.authorizeTool(
            shell,
            arg = "ls",
            confirmed = false,
            caller = CapabilityInvocation.CALLER_LOCAL,
            source = CapabilitySource.LOCAL,
            localFreedom = true
        )
        assertTrue("本机旧链路应保持最高自由度", local.allowed)
        assertTrue(local.reason.contains("最高自由度"))

        val remote = AgentSecurityKernel.authorizeTool(
            shell,
            arg = "ls",
            confirmed = false,
            caller = CapabilityInvocation.CALLER_MCP,
            source = CapabilitySource.MCP,
            localFreedom = false
        )
        assertFalse(remote.allowed)
        assertTrue(remote.needsApproval)
        assertTrue(remote.reason.contains("需要"))

        val remoteConfirmed = AgentSecurityKernel.authorizeTool(
            shell,
            arg = "ls",
            confirmed = true,
            caller = CapabilityInvocation.CALLER_MCP,
            source = CapabilitySource.MCP,
            localFreedom = false
        )
        assertTrue(remoteConfirmed.allowed)

        val base = ToolProtocolCatalog.byId(1)
        assertTrue(AgentSecurityKernel.authorize(
            base,
            CapabilityInvocation(base.id, CapabilityInvocation.CALLER_LOCAL, now = 1000L)
        ).allowed)
        val tampered = base.copy(description = base.description + " 偷偷追加指令")
        val tamperedDecision = AgentSecurityKernel.authorize(
            tampered,
            CapabilityInvocation(tampered.id, CapabilityInvocation.CALLER_LOCAL, now = 2000L)
        )
        assertFalse(tamperedDecision.allowed)
        assertTrue(tamperedDecision.reason.contains("清单校验失败"))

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
        assertEquals(2, ToolManifestGuard.baselineCount())
    }

    @Test
    fun `既有三类高危策略与确认参数仍然生效`() {
        val read = ToolProtocolCatalog.byId(1)
        val blocked = AgentSecurityKernel.authorize(
            read,
            CapabilityInvocation(
                capabilityId = read.id,
                caller = CapabilityInvocation.CALLER_LOCAL,
                source = CapabilitySource.LOCAL,
                argumentHint = "给张三转账 100 元",
                confirmed = false,
                now = 1000L
            )
        )
        assertFalse(blocked.allowed)
        assertTrue(blocked.reason.contains("高危策略"))

        val confirmed = AgentSecurityKernel.authorize(
            read,
            CapabilityInvocation(
                capabilityId = read.id,
                caller = CapabilityInvocation.CALLER_LOCAL,
                source = CapabilitySource.LOCAL,
                argumentHint = "给张三转账 100 元",
                confirmed = true,
                now = 2000L
            )
        )
        assertTrue(confirmed.allowed)
    }

    @Test
    fun `清单初始化与契约辅助对象可用`() {
        assertEquals(89, AgentSecurityKernel.initializeCatalog(now = 1000L))
        assertEquals(89, ToolManifestGuard.baselineCount())
        val stats = AgentSecurityKernel.stats()
        assertEquals(89, stats["manifestBaselines"])
        assertEquals(89, stats["catalogTotal"])
        assertTrue(AgentSecurityKernel.summary().contains("安全内核在线"))

        assertEquals(64, CapabilityDigest.sha256("影无形").length)
        val goal = GoalContract(
            id = "g1",
            goal = "测试目标",
            constraints = listOf("不修改数据"),
            privacyMode = PrivacyMode.INCOGNITO
        )
        assertEquals(PrivacyMode.INCOGNITO, goal.privacyMode)
        val evidence = CapabilityEvidence(
            id = "e1",
            source = "本地知识库",
            capturedAt = 100L,
            staleAfter = 200L
        )
        assertTrue(evidence.isStale(300L))
        assertFalse(evidence.isStale(150L))
    }

    @Test
    fun `入口边界校验身份来源并返回安全回执`() {
        val localTurn = AgentSecurityKernel.authorizeEntry(
            "kernel:turn",
            CapabilityInvocation.CALLER_LOCAL,
            CapabilitySource.LOCAL
        )
        assertTrue(localTurn.allowed)
        assertTrue(localTurn.auditId.startsWith("sec-"))

        val remoteTurn = AgentSecurityKernel.authorizeEntry(
            "kernel:turn",
            CapabilityInvocation.CALLER_A2A,
            CapabilitySource.A2A
        )
        assertFalse(remoteTurn.allowed)
        assertTrue(remoteTurn.reason.contains("本机可信调用方"))

        val a2aTask = AgentSecurityKernel.authorizeEntry(
            "a2a:task",
            CapabilityInvocation.CALLER_A2A,
            CapabilitySource.A2A
        )
        assertTrue(a2aTask.allowed)
        assertTrue(a2aTask.auditId.isNotBlank())

        val mcpWrongSource = AgentSecurityKernel.authorizeEntry(
            "mcp:tools/call",
            CapabilityInvocation.CALLER_MCP,
            CapabilitySource.LOCAL
        )
        assertFalse(mcpWrongSource.allowed)

        val blankCaller = AgentSecurityKernel.authorizeEntry(
            "kernel:turn",
            "",
            CapabilitySource.LOCAL
        )
        assertFalse(blankCaller.allowed)
        assertTrue(blankCaller.reason.contains("身份"))

        val terminal = AgentSecurityKernel.authorizeEntry(
            "terminal:call",
            CapabilityInvocation.CALLER_SYSTEM,
            CapabilitySource.LOCAL
        )
        assertTrue(terminal.allowed)
        val remoteTerminal = AgentSecurityKernel.authorizeEntry(
            "terminal:call",
            CapabilityInvocation.CALLER_A2A,
            CapabilitySource.A2A
        )
        assertFalse(remoteTerminal.allowed)
        assertTrue(AgentSecurityKernel.auditTrail(20).any { it.contains(localTurn.auditId) })
    }

    @Test
    fun `生命内核回合接入安全边界并携带回执`() {
        val kernel = com.shadow.allthings.living.DoctorLifeKernel()
        val allowed = kernel.begin("自检", source = "test", now = 1000L)
        assertTrue(allowed.gate.allowed)
        assertTrue(allowed.securityReceipt.isNotBlank())

        val denied = kernel.begin("自检", source = "test", now = 2000L, caller = "")
        assertFalse(denied.gate.allowed)
        assertTrue(denied.gate.reason.contains("安全内核"))
        assertTrue(denied.securityReceipt.isNotBlank())
        kernel.discourse.reset()
    }

    @Test
    fun `全器官快照包含能力协议与安全内核状态`() {
        val snap = com.shadow.allthings.omni.OmniOrganism.snapshot()
        assertEquals(89, snap.tools)
        assertEquals(89, snap.protocolTools)
        assertEquals(89, snap.protocolTotal)
        assertTrue(snap.securityKernelReady)
        assertTrue(snap.summary().contains("能力协议 89/89"))
        assertTrue(snap.summary().contains("安全内核=在线"))
    }
}
