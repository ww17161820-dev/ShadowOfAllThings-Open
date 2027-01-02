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
        assertTrue("UiState 必须由连接页控制器投影", vm.contains("linkController.uiState(hub)"))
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
    fun `Link 页状态与引擎交互已按 feature 边界拆入独立控制器`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        val ctrl = read("app/src/main/java/com/shadow/allthings/ui/controllers/LinkPageController.kt")
        // 控制器持有该页全部读取状态并产出唯一不可变 UiState
        assertTrue("控制器必须产出 LinkUiState", ctrl.contains("fun uiState(hub: GlobalUiStateHub.State): LinkUiState"))
        for (field in listOf(
            "devices = devices", "scanning = scanning", "manualAddress = manualAddress",
            "linkProbes = linkProbes", "haUrl = haUrl", "haToken = haToken", "haEntities = haEntities",
            "haStatus = haStatus", "haBusy = haBusy", "mdnsBusy = mdnsBusy",
            "tailscaleAvailable = tailscaleAvailable", "tailscaleNote = tailscaleNote",
            "ros2Url = ros2Url", "ros2Status = ros2Status",
            "a11yGranted = hub.a11yGranted", "taskBusy = hub.task.busy", "skillTotal = hub.skillTotal"
        )) {
            assertTrue("控制器投影缺少 $field", ctrl.contains(field))
        }
        for (state in listOf(
            "var devices by mutableStateOf", "var scanning by mutableStateOf",
            "var manualAddress by mutableStateOf", "var linkProbes by mutableStateOf",
            "private var haStatus by mutableStateOf", "private var haEntities by mutableStateOf",
            "private var ros2Status by mutableStateOf", "private var tailscaleNote by mutableStateOf"
        )) {
            assertTrue("连接页状态必须由控制器持有：$state", ctrl.contains(state))
        }
        // 控制器承担全部引擎交互
        for (op in listOf(
            "runtime().link.scanLan()", "runtime().link.probe(", "SocketProbe.probe(",
            "rt.ha.ping()", "rt.ha.states()", "rt.ha.toggle(entity)", "rt.ha.callService(",
            "rt.mdns.discover(", "TailscaleProbe.probe()", "ros2Client.connect(", "RosbridgeClient.parseMessage("
        )) {
            assertTrue("引擎交互必须迁入控制器：$op", ctrl.contains(op))
        }
        // ViewModel 不再持有连接页读取状态
        for (leftover in listOf(
            "var devices by mutableStateOf", "var scanning by mutableStateOf",
            "var linkProbes by mutableStateOf", "var haStatus by mutableStateOf",
            "var haEntities by mutableStateOf", "var tailscaleAvailable by mutableStateOf",
            "var ros2Status by mutableStateOf", "fallbackRos2Client"
        )) {
            assertFalse("ViewModel 不得再保留连接页状态：$leftover", vm.contains(leftover))
        }
        assertTrue("ViewModel 必须通过按页控制器转发", vm.contains("LinkPageController("))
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
