package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E：Browser 页已收敛为「单一不可变 UiState + 状态下流」。
 */
class BrowserUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun page(): String = read("app/src/main/java/com/shadow/allthings/ui/pages/BrowserScreen.kt")

    @Test
    fun `BrowserUiState 必须是不可变 data class`() {
        val state = read("app/src/main/java/com/shadow/allthings/ui/state/BrowserUiState.kt")
        assertTrue("必须是 data class", state.contains("data class BrowserUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf("hub", "networkOnline")) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
    }

    @Test
    fun `ViewModel 暴露 Browser 单一 UiState`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("必须暴露 browserUiState", vm.contains("val browserUiState: BrowserUiState by derivedStateOf"))
        val block = vm.substringAfter("val browserUiState: BrowserUiState by derivedStateOf").take(300)
        assertTrue("必须汇总全库口径", block.contains("hub = hub"))
        assertTrue("必须汇总网络状态", block.contains("networkOnline = network.online"))
    }

    @Test
    fun `BrowserScreen 只读 UiState 不直读零散状态`() {
        val p = page()
        assertTrue("必须取单一 UiState", p.contains("val ui = vm.browserUiState"))
        for (bad in listOf("vm.hub", "vm.network")) {
            assertFalse("BrowserScreen 不得再直接读 $bad（必须读 ui.）", p.contains(bad))
        }
        assertTrue("授权口径必须读 UiState", p.contains("ui.a11yGranted"))
        assertTrue("网络状态必须读 UiState", p.contains("ui.networkOnline"))
    }
}
