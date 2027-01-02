package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E / F4：Link 页收敛为「单一不可变 UiState + 动作契约」，并已迁入 :feature:link。
 * app 侧只负责从全局唯一状态源派生态并实现 LinkActions。
 */
class LinkUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private val featureDir = "feature/link/src/main/java/com/shadow/feature/link/"

    private fun page(): String = read(featureDir + "LinkScreen.kt")

    @Test
    fun `LinkUiState 必须是不可变 data class 且由 feature 模块自有`() {
        val state = read(featureDir + "LinkUiState.kt")
        assertTrue("必须是 data class", state.contains("data class LinkUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf(
            "devices", "scanning", "manualAddress", "linkProbes", "haUrl", "haToken", "haEntities",
            "haStatus", "haBusy", "mdnsBusy", "tailscaleAvailable", "tailscaleNote", "ros2Url",
            "ros2Status", "a11yGranted", "taskBusy", "skillTotal"
        )) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
        assertFalse("UiState 不得反向依赖 app 的 GlobalUiStateHub", state.contains("GlobalUiStateHub"))
        assertTrue("孪生节点必须由真实设备派生", state.contains("devices.take(12)"))
    }

    @Test
    fun `ViewModel 暴露 Link 单一 UiState 并实现动作契约`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("ViewModel 必须实现 feature 动作契约", vm.contains("AndroidViewModel(app), BrowserActions, LinkActions"))
        assertTrue("必须暴露 linkUiState", vm.contains("val linkUiState: LinkUiState by derivedStateOf"))
        val block = vm.substringAfter("val linkUiState: LinkUiState by derivedStateOf").take(900)
        assertTrue("必须汇总设备", block.contains("devices = devices"))
        assertTrue("必须汇总协议探活", block.contains("linkProbes = linkProbes"))
        assertTrue("必须从 hub 派生授权口径", block.contains("a11yGranted = h.a11yGranted"))
        assertTrue("必须从 hub 派生任务态", block.contains("taskBusy = h.task.busy"))
        assertTrue("必须从 hub 派生技能总数", block.contains("skillTotal = h.skillTotal"))
        for (fn in listOf(
            "override fun onManualAddressChange(", "override fun probe(", "override fun scanLan()",
            "override fun onResume()", "override fun probeProtocol(", "override fun fillDebugInput(",
            "override fun sendText(", "override fun refreshTailscale()", "override fun connectRos2(",
            "override fun disconnectRos2()", "override fun publishRos2(", "override fun subscribeRos2(",
            "override fun saveHa(", "override fun discoverHa()", "override fun disconnectHa()",
            "override fun toggleHa(", "override fun runHaScene("
        )) {
            assertTrue("动作必须由 ViewModel 实现：缺少 $fn", vm.contains(fn))
        }
    }

    @Test
    fun `LinkScreen 只读 UiState 与 Actions 不得直读 app 层`() {
        val p = page()
        assertTrue("必须取单一 UiState", p.contains("val ui = state"))
        for (bad in listOf("vm.", "ShadowViewModel", "ShadowRuntime", "AppGraph", "GlobalUiStateHub", "ui.hub")) {
            assertFalse("LinkScreen 不得直接依赖 $bad", p.contains(bad))
        }
        assertTrue("手动地址输入必须读 UiState", p.contains("value = ui.manualAddress"))
        assertTrue("手动地址输入必须走动作契约", p.contains("actions.onManualAddressChange(it)"))
        assertTrue("状态条必须走插槽", p.contains("statusStrip()"))
        assertTrue("设备连接清单必须走插槽", p.contains("twinCard()"))
        val module = read("feature/link/build.gradle.kts")
        assertTrue("feature 模块必须用 Android Library 约定插件", module.contains("shadow.android.library"))
        assertFalse("feature 模块不得依赖 app", module.contains(":app"))
    }

    @Test
    fun `Link 三个状态消费组件都从单一 UiState 取状态`() {
        val p = page()
        for (fn in listOf(
            "fun LinkScreen(",
            "private fun UniversalAdapterCard(state: LinkUiState, actions: LinkActions)",
            "private fun HardwareDirectCard(state: LinkUiState, actions: LinkActions)",
            "private fun HomeAssistantCard(state: LinkUiState, actions: LinkActions)"
        )) {
            val idx = p.indexOf(fn)
            assertTrue("组件必须存在：$fn", idx >= 0)
            val body = p.substring(idx, minOf(p.length, idx + 300))
            assertTrue("组件 $fn 必须从单一 UiState 取状态", body.contains("val ui = state"))
        }
    }
}
