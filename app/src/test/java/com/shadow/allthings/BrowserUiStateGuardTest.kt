package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E / F4：Browser 页收敛为「单一不可变 UiState + 动作契约」，并已迁入 :feature:browser。
 * app 侧只负责从 GlobalUiStateHub 派生态并实现 BrowserActions。
 */
class BrowserUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private val featureDir = "feature/browser/src/main/java/com/shadow/feature/browser/"

    private fun page(): String = read(featureDir + "BrowserScreen.kt")

    @Test
    fun `BrowserUiState 必须是不可变 data class 且由 feature 模块自有`() {
        val state = read(featureDir + "BrowserUiState.kt")
        assertTrue("必须是 data class", state.contains("data class BrowserUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf("a11yGranted", "taskBusy", "taskLabel", "knowledgeTotal", "networkOnline")) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
        assertFalse("UiState 不得反向依赖 app 的 GlobalUiStateHub", state.contains("GlobalUiStateHub"))
    }

    @Test
    fun `ViewModel 暴露 Browser 单一 UiState 并实现动作契约`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("ViewModel 必须实现 feature 动作契约", vm.contains("AndroidViewModel(app), BrowserActions"))
        assertTrue("必须暴露 browserUiState", vm.contains("val browserUiState: BrowserUiState by derivedStateOf"))
        val block = vm.substringAfter("val browserUiState: BrowserUiState by derivedStateOf").take(500)
        assertTrue("必须从 hub 派生授权口径", block.contains("a11yGranted = h.a11yGranted"))
        assertTrue("必须从 hub 派生任务态", block.contains("taskBusy = h.task.busy"))
        assertTrue("必须从 hub 派生全库计数", block.contains("knowledgeTotal = h.knowledgeTotal"))
        assertTrue("必须汇总网络状态", block.contains("networkOnline = network.online"))
        assertTrue("动作必须由 ViewModel 实现", vm.contains("override fun ingestWebPage(") && vm.contains("override fun note("))
    }

    @Test
    fun `BrowserScreen 只读 UiState 与 Actions 不得直读 app 层`() {
        val p = page()
        assertTrue("必须取单一 UiState", p.contains("val ui = state"))
        assertTrue("入库动作必须走动作契约", p.contains("actions.ingestWebPage("))
        assertTrue("提示动作必须走动作契约", p.contains("actions.note("))
        for (bad in listOf("vm.hub", "vm.network", "ShadowViewModel", "ShadowRuntime", "AppGraph")) {
            assertFalse("BrowserScreen 不得直接依赖 $bad", p.contains(bad))
        }
        assertTrue("授权口径必须读 UiState", p.contains("ui.a11yGranted"))
        assertTrue("网络状态必须读 UiState", p.contains("ui.networkOnline"))
        val module = read("feature/browser/build.gradle.kts")
        assertTrue("feature 模块必须用 Android Library 约定插件", module.contains("shadow.android.library"))
        assertFalse("feature 模块不得依赖 app", module.contains(":app"))
    }
}
