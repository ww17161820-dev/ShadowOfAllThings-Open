package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E：把 ViewModel 的零散状态收敛成「每页一个不可变 UiState、状态下流、事件上行」。
 * 第一批先收 Subject（对话首页）：页面只读 SubjectUiState，不再散读 ViewModel 的 mutableStateOf。
 */
class SubjectUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun subjectScreen(): String =
        read("app/src/main/java/com/shadow/allthings/ui/pages/SubjectScreen.kt")

    @Test
    fun `SubjectUiState 必须是不可变 data class`() {
        val state = read("app/src/main/java/com/shadow/allthings/ui/state/SubjectUiState.kt")
        assertTrue("必须是 data class", state.contains("data class SubjectUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf("messages", "thinking", "chainSteps", "chainTitle", "chainExpanded", "digitalTask", "digitalScreenNote")) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
    }

    @Test
    fun `ViewModel 通过 derivedStateOf 暴露单一 UiState`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("ViewModel 必须暴露 subjectUiState", vm.contains("val subjectUiState: SubjectUiState by derivedStateOf"))
        val block = vm.substringAfter("val subjectUiState: SubjectUiState by derivedStateOf").take(700)
        for (field in listOf("messages = messages", "thinking = thinking", "chainSteps = chainSteps", "chainTitle = chainTitle", "chainExpanded = chainExpanded", "digitalTask = digitalTask", "digitalScreenNote = digitalScreenNote")) {
            assertTrue("subjectUiState 必须汇总 $field", block.contains(field))
        }
        assertTrue("折叠块切换必须是事件上行方法", vm.contains("fun toggleChainExpanded()"))
    }

    @Test
    fun `SubjectScreen 只读 UiState 不直读零散状态`() {
        val page = subjectScreen()
        assertTrue("主函数必须取单一 UiState", page.contains("val ui = vm.subjectUiState"))
        for (bad in listOf("vm.messages", "vm.thinking", "vm.chainSteps", "vm.digitalTask", "vm.digitalScreenNote", "vm.chainTitle", "vm.chainExpanded")) {
            assertFalse("SubjectScreen 不得再直接读 $bad（必须读 ui.）", page.contains("$bad"))
        }
        assertTrue("列表必须用 UiState 的消息", page.contains("items = ui.messages"))
        assertTrue("自动滚动必须看 UiState", page.contains("if (ui.isEmpty) return@LaunchedEffect"))
    }

    @Test
    fun `子组件接收 UiState 参数且折叠切换走事件方法`() {
        val page = subjectScreen()
        assertTrue("ThinkingChainBar 必须接收 UiState 参数", page.contains("private fun ThinkingChainBar(vm: ShadowViewModel, ui: SubjectUiState)"))
        assertTrue("DigitalTaskCard 必须接收 UiState 参数", page.contains("private fun DigitalTaskCard(vm: ShadowViewModel, ui: SubjectUiState)"))
        assertTrue("折叠切换必须调用 vm.toggleChainExpanded()", page.contains("vm.toggleChainExpanded()"))
        assertFalse("页面不得直接给 chainExpanded 赋值", page.contains("vm.chainExpanded ="))
    }
}
