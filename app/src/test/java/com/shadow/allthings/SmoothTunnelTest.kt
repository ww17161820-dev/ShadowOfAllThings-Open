package com.shadow.allthings

import com.shadow.allthings.debug.DebugGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v5.6.7-smooth：真机通道丝滑化 + 批量动作不绕过铁血门禁 + 启动竞态清理。 */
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
        assertTrue(tunnel.contains("sleepQuietly(40)"))
        assertTrue(tunnel.contains("sleepQuietly(150)"))
        assertTrue(tunnel.contains("2000"))
        assertFalse(tunnel.contains("sleepQuietly(400)"))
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
}
