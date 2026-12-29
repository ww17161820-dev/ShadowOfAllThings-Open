package com.shadow.allthings.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 五客统一铁律的闸门行为：未授权一律阻断、高危必须管理员确认、
 * 成功但未通过独立校验只能 NOT_VERIFIED，绝不伪装成功。
 */
class FiveHatsTest {

    private val now = 1_700_000_000_000L

    private fun scope(
        target: String,
        expiresAt: Long = now + 60 * 60 * 1000,
        consent: Boolean = true
    ) = AuthorizationScope(
        target = target,
        issuedBy = "客户A 工单 2026-01",
        issuedAt = now - 1000,
        expiresAt = expiresAt,
        writtenConsent = consent
    )

    private fun request(
        kind: HatKind = HatKind.WHITE,
        target: String = "com.example.app",
        action: String = "静态审计",
        scope: AuthorizationScope? = scope(target),
        drill: Boolean = false
    ) = HatRequest(kind, target, action, scope, drill)

    private fun run(
        req: HatRequest = request(),
        admin: Boolean = false,
        result: HatResult = HatResult(true, "执行完成", "证据=ok"),
        verified: Boolean = true,
        audit: MutableList<String> = mutableListOf()
    ): HatOutcome = FiveHats.execute(
        request = req,
        now = now,
        adminConfirmed = admin,
        executor = { result },
        verifier = { _, _ -> verified },
        audit = { stage, detail -> audit.add("$stage|$detail") }
    )

    @Test
    fun blocksWhenScopeMissing() {
        val outcome = run(request(scope = null))
        assertEquals(HatStatus.BLOCKED, outcome.status)
        assertTrue(outcome.detail.contains("授权范围"))
    }

    @Test
    fun blocksWhenTargetMismatch() {
        val outcome = run(request(target = "com.evil.app", scope = scope("com.example.app")))
        assertEquals(HatStatus.BLOCKED, outcome.status)
        assertTrue(outcome.detail.contains("不一致"))
    }

    @Test
    fun blocksWhenExpired() {
        val outcome = run(request(scope = scope("com.example.app", expiresAt = now - 1)))
        assertEquals(HatStatus.BLOCKED, outcome.status)
        assertTrue(outcome.detail.contains("过期"))
    }

    @Test
    fun blocksWhenNoWrittenConsent() {
        val outcome = run(request(scope = scope("com.example.app", consent = false)))
        assertEquals(HatStatus.BLOCKED, outcome.status)
        assertTrue(outcome.detail.contains("书面授权"))
    }

    @Test
    fun blackHatBlockedWithoutDrill() {
        val outcome = run(
            request(kind = HatKind.BLACK, target = "example.com", action = "连通性探测"),
            admin = true
        )
        assertEquals(HatStatus.BLOCKED, outcome.status)
        assertTrue(outcome.detail.contains("演练"))
    }

    @Test
    fun blackHatAllowedInAuthorizedDrill() {
        val outcome = run(
            request(kind = HatKind.BLACK, target = "example.com", action = "非破坏探测", drill = true),
            admin = true,
            result = HatResult(true, "响应码 200", "HTTP=200")
        )
        assertEquals(HatStatus.VERIFIED, outcome.status)
    }

    @Test
    fun highRiskRequiresAdminConfirmation() {
        var executed = false
        val outcome = FiveHats.execute(
            request = request(kind = HatKind.RED, target = "evil.example", action = "IOC 解析"),
            now = now,
            adminConfirmed = false,
            executor = { executed = true; HatResult(true, "ok", "e") },
            verifier = { _, _ -> true },
            audit = { _, _ -> }
        )
        assertEquals(HatStatus.NEEDS_ADMIN, outcome.status)
        assertFalse("未确认前绝不能执行", executed)
    }

    @Test
    fun successWithoutVerificationIsNotVerified() {
        val outcome = run(result = HatResult(true, "看起来成功了", "证据=无"), verified = false)
        assertEquals(HatStatus.NOT_VERIFIED, outcome.status)
        assertTrue(outcome.detail.contains("NOT_VERIFIED"))
        assertFalse(outcome.detail.contains("✅"))
    }

    @Test
    fun executorFailureStaysFailed() {
        val outcome = run(result = HatResult(false, "目标不可达", "HTTP=none"), verified = true)
        assertEquals(HatStatus.FAILED, outcome.status)
    }

    @Test
    fun fullStepsAreAudited() {
        val audit = mutableListOf<String>()
        val outcome = run(audit = audit)
        assertEquals(HatStatus.VERIFIED, outcome.status)
        assertTrue(audit.any { it.startsWith("安全闸门") })
        assertTrue(audit.any { it.startsWith("执行") })
        assertTrue(audit.any { it.startsWith("独立校验") })
        assertEquals(3, outcome.trail.size)
    }

    @Test
    fun catalogCoversAllFiveHats() {
        val kinds = FiveHats.catalog().map { it.kind }
        assertEquals(HatKind.entries.size, kinds.size)
        assertTrue(kinds.containsAll(HatKind.entries))
        // 黑客必须写明"未授权目标一律阻断"
        val black = FiveHats.catalog().first { it.kind == HatKind.BLACK }
        assertTrue(black.banned.contains("未授权"))
    }
}
