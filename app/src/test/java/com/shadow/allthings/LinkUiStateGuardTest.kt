package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E：Link 页已收敛为「单一不可变 UiState + 状态下流 + 事件上行」。
 */
class LinkUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun page(): String = read("app/src/main/java/com/shadow/allthings/ui/pages/LinkScreen.kt")

    @Test
    fun `LinkUiState 必须是不可变 data class`() {
        val state = read("app/src/main/java/com/shadow/allthings/ui/state/LinkUiState.kt")
        assertTrue("必须是 data class", state.contains("data class LinkUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf("devices", "scanning", "manualAddress", "linkProbes", "haUrl", "haToken", "haEntities", "haStatus", "haBusy", "mdnsBusy", "tailscaleAvailable", "tailscaleNote", "ros2Url", "ros2Status", "hub")) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
        assertTrue("孪生节点必须由真实设备派生", state.contains("devices.take(12)"))
    }

    @Test
    fun `ViewModel 暴露 Link 单一 UiState 与事件方法`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("必须暴露 linkUiState", vm.contains("val linkUiState: LinkUiState by derivedStateOf"))
        assertTrue("事件方法缺失：onManualAddressChange", vm.contains("fun onManualAddressChange("))
        val block = vm.substringAfter("val linkUiState: LinkUiState by derivedStateOf").take(700)
        assertTrue("必须汇总设备", block.contains("devices = devices"))
        assertTrue("必须汇总协议探活", block.contains("linkProbes = linkProbes"))
        assertTrue("必须汇总全库口径", block.contains("hub = hub"))
    }

    @Test
    fun `LinkScreen 只读 UiState 不直读零散状态`() {
        val p = page()
        assertTrue("必须取单一 UiState", p.contains("val ui = vm.linkUiState"))
        for (bad in listOf("vm.devices", "vm.scanning", "vm.manualAddress", "vm.linkProbes", "vm.haUrl", "vm.haToken", "vm.haEntities", "vm.haStatus", "vm.haBusy", "vm.mdnsBusy", "vm.tailscaleAvailable", "vm.tailscaleNote", "vm.ros2Url", "vm.ros2Status", "vm.hub")) {
            assertFalse("LinkScreen 不得再直接读 $bad（必须读 ui.）", p.contains(bad))
        }
        assertFalse("页面不得直接写状态：vm.manualAddress =", p.contains("vm.manualAddress ="))
        assertTrue("手动地址输入必须读 UiState", p.contains("value = ui.manualAddress"))
        assertTrue("手动地址输入必须走事件方法", p.contains("vm.onManualAddressChange(it)"))
    }

    @Test
    fun `Link 三个状态消费组件都从单一 UiState 取状态`() {
        val p = page()
        for (fn in listOf("fun LinkScreen(", "private fun UniversalAdapterCard(vm: ShadowViewModel)", "private fun HardwareDirectCard(vm: ShadowViewModel)", "private fun HomeAssistantCard(vm: ShadowViewModel)")) {
            val idx = p.indexOf(fn)
            assertTrue("组件必须存在：$fn", idx >= 0)
            val body = p.substring(idx, minOf(p.length, idx + 300))
            assertTrue("组件 $fn 必须从单一 UiState 取状态", body.contains("val ui = vm.linkUiState"))
        }
    }
}
