package com.shadow.allthings.omni

import com.shadow.allthings.runtime.UniversalExperienceLoop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 动作前安全网 + 会话级仅本次允许。 */
class SafetyNetTest {

    private fun u(texts: List<String>, sensitive: Set<UniversalExperienceLoop.Sensitive> = emptySet()) =
        UniversalExperienceLoop.Understanding(
            texts = texts,
            iconLabels = emptyList(),
            anchors = emptyList(),
            chatMessages = emptyList(),
            inputBox = null,
            sensitive = sensitive
        )

    @Test
    fun `普通动作直接放行`() {
        val a = SafetyNet.inspect(u(listOf("首页", "搜索")), "tap:搜索", "打开搜索")
        assertEquals(SafetyNet.Verdict.SAFE, a.verdict)
        assertTrue(SafetyNet.verify().isEmpty())
    }

    @Test
    fun `人机验证与敏感场景一律阻断`() {
        assertEquals(SafetyNet.Verdict.BLOCK,
            SafetyNet.inspect(u(listOf("请输入验证码")), "tap:确定", "登录").verdict)
        assertEquals(SafetyNet.Verdict.BLOCK,
            SafetyNet.inspect(u(listOf("登录"), setOf(UniversalExperienceLoop.Sensitive.Payment)),
                "tap:确定", "登录").verdict)
    }

    @Test
    fun `不可逆破坏阻断而资金动作需本机确认`() {
        assertEquals(SafetyNet.Verdict.BLOCK,
            SafetyNet.inspect(u(listOf("设置")), "恢复出厂设置", "清理").verdict)
        assertEquals(SafetyNet.Verdict.CONFIRM,
            SafetyNet.inspect(u(listOf("订单")), "确认付款", "下单").verdict)
        assertEquals(SafetyNet.Verdict.CONFIRM,
            SafetyNet.inspect(u(listOf("登录")), "type:密码", "登录").verdict)
    }

    @Test
    fun `批量复核任一阻断即整体阻断`() {
        val a = SafetyNet.inspectAll(u(listOf("首页")), listOf("tap:搜索", "恢复出厂设置"))
        assertEquals(SafetyNet.Verdict.BLOCK, a.verdict)
    }

    @Test
    fun `会话级仅本次允许不污染其他会话且可清除`() {
        ApprovalPolicy.resetForTest()
        val base = ApprovalRequest(
            capabilityId = "cap.confirm",
            approval = ApprovalLevel.CONFIRM,
            risk = CapabilityRisk.HIGH,
            sessionId = "session-A"
        )
        assertEquals(ApprovalOutcome.NEEDS_CONFIRM, ApprovalPolicy.evaluate(base).outcome)
        ApprovalPolicy.grantOnce("session-A", "cap.confirm")
        assertEquals(ApprovalOutcome.ALLOWED, ApprovalPolicy.evaluate(base).outcome)
        assertTrue(ApprovalPolicy.evaluate(base).reason.contains("仅本次"))
        // 别的会话不共享授权
        assertEquals(ApprovalOutcome.NEEDS_CONFIRM,
            ApprovalPolicy.evaluate(base.copy(sessionId = "session-B")).outcome)
        // 清除会话后回到需确认
        ApprovalPolicy.clearSession("session-A")
        assertEquals(ApprovalOutcome.NEEDS_CONFIRM, ApprovalPolicy.evaluate(base).outcome)
        assertEquals(0, ApprovalPolicy.onceGrantCount())
    }
}
