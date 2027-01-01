package com.shadow.allthings

import com.shadow.allthings.debug.DebugGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v5.6.9-installfix：真机通道 keep-alive 背靠背轮询 + 精确文字优先 + 批量动作不绕过铁血门禁 + 启动竞态清理。 */
class SmoothTunnelTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "app/src/main/java").exists() && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun src(rel: String): String =
        File(repoRoot(), "app/src/main/java/com/shadow/allthings/$rel").readText()

    @Test
    fun tunnel_poll_is_tightened_but_bounded() {
        val tunnel = src("debug/PublicRelayTunnel.kt")
        assertFalse(tunnel.contains("sleepQuietly(40)"))
        assertFalse(tunnel.contains("sleepQuietly(400)"))
        assertFalse(tunnel.contains("conn.disconnect()"))
        assertTrue(tunnel.contains("\"Connection\", \"keep-alive\""))
        assertTrue(tunnel.contains("sleepQuietly(150)"))
        assertTrue(tunnel.contains("2000"))
        assertTrue(tunnel.contains("cachedKey"))
        assertTrue(tunnel.contains("private fun waitForKey"))
    }

    @Test
    fun batch_executes_via_real_gate_and_never_bypasses_iron_gate() {
        val app = src("core/ShadowApp.kt")
        assertTrue(app.contains("\"batch\" ->"))
        assertTrue(app.contains("com.shadow.allthings.debug.DebugGate.check("))
        assertTrue(app.contains("steps.length() > 8"))
        assertTrue(app.contains("铁血门禁 403，批量中止"))
        // 铁血门禁对批量子步中的支付/转账/密码关键词照常 403
        assertNotNull(DebugGate.check("POST", "/v1/debug/control", "", "{\"action\":\"click_text\",\"text\":\"支付\"}", emptyMap()))
        assertNotNull(DebugGate.check("POST", "/v1/debug/control", "", "{\"action\":\"input\",\"text\":\"转账\"}", emptyMap()))
        assertNotNull(DebugGate.check("POST", "/v1/debug/control", "", "{\"action\":\"input\",\"text\":\"密码\"}", emptyMap()))
        assertEquals(null, DebugGate.check("POST", "/v1/debug/control", "", "{\"action\":\"foreground\"}", emptyMap()))
    }

    @Test
    fun ui_startup_race_no_longer_logs_uninitialized_errors() {
        assertTrue(src("ui/ShadowViewModel.kt").contains("fun refreshVitals() {\n        if (!AppGraph.ready) return"))
        assertTrue(src("ui/ShadowViewModel.kt").contains("if (AppGraph.ready) resourceNote = AppGraph.guard.currentPolicy().note"))
        assertTrue(src("ui/pages/SubjectScreen.kt").contains("if (com.shadow.allthings.core.AppGraph.ready)"))
    }

    @Test
    fun tap_text_prefers_exact_match_to_avoid_navigation_misclick() {
        val a11y = src("automation/AccessibilityBridge.kt")
        assertTrue(a11y.contains("ActionType.TAP_TEXT -> {"))
        assertTrue(a11y.contains("精确文字优先"))
        assertTrue(a11y.contains("text.equals(a.trim(), true)"))
        assertTrue(a11y.contains("exact || tapNode"))
    }

    @Test
    fun release_uses_classic_signing_identical_to_5_6_6() {
        val gradle = File(repoRoot(), "app/build.gradle.kts").readText()
        assertTrue(gradle.contains("shadow-release.jks"))
        // 与 5.6.6 可安装版完全一致：不额外启用 v1 签名
        assertFalse(gradle.contains("isV1SigningEnabled"))
        assertFalse(gradle.contains("isV3SigningEnabled"))
        assertTrue(gradle.contains("versionCode = (System.getenv(\"SHADOW_VERSION_CODE\") ?: \"50507\")"))
        assertTrue(gradle.contains("\"5.6.9-installfix\""))
    }
}
