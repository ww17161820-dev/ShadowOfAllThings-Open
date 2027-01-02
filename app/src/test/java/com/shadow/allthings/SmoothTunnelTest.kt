package com.shadow.allthings

import com.shadow.allthings.debug.DebugGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v5.6.10-keyfix：真机通道 keep-alive 背靠背轮询 + 精确文字优先 + 批量动作不绕过铁血门禁 + 启动竞态清理。 */
class SmoothTunnelTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "app/src/main/java").exists() && d.parentFile != null) d = d.parentFile!!
        return d
    }

    // 批次 F2：多模块后源码可能落在 core/* / feature/*，按 app 优先、模块次之的顺序定位
    private fun src(rel: String): String {
        val root = repoRoot()
        val candidates = buildList {
            add(File(root, "app/src/main/java/com/shadow/allthings/$rel"))
            listOf("core", "feature").forEach { group ->
                File(root, group).listFiles()?.sortedBy { it.name }?.forEach {
                    add(File(it, "src/main/java/com/shadow/allthings/$rel"))
                    add(File(it, "src/main/kotlin/com/shadow/allthings/$rel"))
                }
            }
        }
        return (candidates.firstOrNull { it.isFile } ?: candidates.first()).readText()
    }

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
        val app = src("core/ShadowApp.kt") + src("core/ShadowRuntime.kt")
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
        assertTrue(src("ui/ShadowViewModel.kt").contains("fun refreshVitals() {\n        if (!appRuntime.ready) return"))
        assertTrue(src("ui/ShadowViewModel.kt").contains("if (appRuntime.ready) resourceNote = appRuntime.guard.currentPolicy().note"))
        // 极简首页不再在页面层直接读 AppGraph.world，冷启动守卫集中在 ViewModel
        assertFalse(File(repoRoot(), "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText().contains("AppGraph.world.graphSnapshot"))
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
        // 5.6.14 起钉死 V2+V3：显式关闭 v1、开启 v3（厂商安装器兼容且支持密钥轮换）
        assertTrue(gradle.contains("isV1SigningEnabled = false"))
        assertTrue(gradle.contains("isV2SigningEnabled = true"))
        assertTrue(gradle.contains("enableV3Signing = true"))
        assertTrue(gradle.contains("versionCode = (System.getenv(\"SHADOW_VERSION_CODE\") ?: \"50508\")"))
        assertTrue(gradle.contains("\"5.6.10-keyfix\""))
    }

    @Test
    fun tunnel_refreshes_rotated_key_without_restart() {
        val tunnel = src("debug/PublicRelayTunnel.kt")
        assertTrue(tunnel.contains("var effectiveKey = key"))
        assertTrue(tunnel.contains("keyProvider()"))
        assertTrue(tunnel.contains("cachedKey = freshKey"))
        assertTrue(tunnel.contains("encryptResponse(response, effectiveKey)"))
    }

    @Test
    fun minimal_flat_black_ui_has_no_white_on_white_pills_or_decorative_strips() {
        val visuals = src("ui/holo/HoloVisuals.kt")
        assertTrue(visuals.contains("val MinimalSurface = Color(0xFF15181D)"))
        assertTrue(visuals.contains("val MinimalInk = Color(0xFFF2F3F5)"))
        val frame = src("ui/components/MinimalPageFrame.kt")
        assertFalse(frame.contains("SemanticTemplateBar(page)"))
        // 批次 F4：SubjectScreen 已迁入 :feature:subject
        val home = File(repoRoot(), "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText()
        assertFalse(home.contains("BrainStatusStrip(vm)"))
        assertFalse(home.contains("看屏理解 · 端侧决策 · 现学现记"))
        // 5.6.11 一屏一事：首页一级只承载对话，功能入口全部收进二级；全局平面黑无卡片
        val shell = src("ui/components/MinimalShell.kt")
        assertTrue(shell.contains("Box(modifier = modifier.background(ShadowVoid), content = content)"))
        assertFalse(shell.substringAfter("fun MinimalPageShell(").substringBefore("MinimalFlatCard").contains("RoundedCornerShape"))
        val root = src("ui/RootScreen.kt")
        val bottom = root.substringAfter("private fun ShadowBottomBar(")
            .substringBefore("private fun ConfirmPill(")
        assertFalse(bottom.contains("RoundedCornerShape"))
        assertFalse(bottom.contains("p.icon"))
        val common = src("ui/components/Common.kt")
        assertTrue(common.contains(".height(1.dp)"))
        assertFalse(common.substringAfter("fun MinimalCard(").substringBefore("fun Pill(").contains("RoundedCornerShape"))
    }
}
