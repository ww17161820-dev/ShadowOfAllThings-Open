package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E：Knowledge 页已收敛为「单一不可变 UiState + 状态下流 + 事件上行」。
 */
class KnowledgeUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun page(): String = read("app/src/main/java/com/shadow/allthings/ui/pages/KnowledgeScreen.kt")

    @Test
    fun `KnowledgeUiState 必须是不可变 data class`() {
        val state = read("app/src/main/java/com/shadow/allthings/ui/state/KnowledgeUiState.kt")
        assertTrue("必须是 data class", state.contains("data class KnowledgeUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf("library", "stage", "subTag", "query", "results", "selectedEntry", "loading", "note", "trusted", "tiers", "distillTopic", "distillBusy", "distillLines", "distillOpen", "hub")) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
    }

    @Test
    fun `ViewModel 暴露 Knowledge 单一 UiState 与事件方法`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("必须暴露 knowledgeUiState", vm.contains("val knowledgeUiState: KnowledgeUiState by derivedStateOf"))
        for (m in listOf("fun onKbQueryChange(", "fun selectEntry(", "fun clearSelectedEntry()", "fun onDistillTopicChange(", "fun closeDistill()")) {
            assertTrue("事件方法缺失：$m", vm.contains(m))
        }
        val block = vm.substringAfter("val knowledgeUiState: KnowledgeUiState by derivedStateOf").take(700)
        assertTrue("必须汇总检索词", block.contains("query = kbQuery"))
        assertTrue("必须汇总检索结果", block.contains("results = kbResults"))
        assertTrue("必须汇总全库口径", block.contains("hub = hub"))
    }

    @Test
    fun `KnowledgeScreen 只读 UiState 不直读零散状态`() {
        val p = page()
        assertTrue("必须取单一 UiState", p.contains("val ui = vm.knowledgeUiState"))
        for (bad in listOf("vm.kbQuery", "vm.kbResults", "vm.kbLoading", "vm.kbNote", "vm.kbTrusted", "vm.kbTiers", "vm.library", "vm.stage", "vm.subTag", "vm.selectedEntry", "vm.showDistill", "vm.distillTopic", "vm.distillBusy", "vm.distillLines", "vm.hub")) {
            assertFalse("KnowledgeScreen 不得再直接读 $bad（必须读 ui.）", p.contains("$bad"))
        }
        for (write in listOf("vm.kbQuery =", "vm.selectedEntry =", "vm.distillTopic =", "vm.showDistill =")) {
            assertFalse("页面不得直接写状态：$write（必须走事件方法）", p.contains(write))
        }
        assertTrue("检索框必须读 UiState", p.contains("value = ui.query"))
        assertTrue("检索框输入必须走事件方法", p.contains("vm.onKbQueryChange(it)"))
    }

    @Test
    fun `Knowledge 五个组件都从单一 UiState 取状态`() {
        val p = page()
        for (fn in listOf("fun KnowledgeScreen(vm: ShadowViewModel)", "private fun DistillDialog(vm: ShadowViewModel)", "private fun KnowledgeShelfHeader(vm: ShadowViewModel)", "private fun KnowledgeLabStrip(vm: ShadowViewModel, onOpenLab: (String) -> Unit)", "private fun KnowledgeSearchRow(vm: ShadowViewModel, onOpenEvolution: () -> Unit)", "private fun KnowledgeEntryDialog(vm: ShadowViewModel)")) {
            val idx = p.indexOf(fn)
            assertTrue("组件必须存在：$fn", idx >= 0)
            val body = p.substring(idx, minOf(p.length, idx + 500))
            assertTrue("组件 $fn 必须从单一 UiState 取状态", body.contains("val ui = vm.knowledgeUiState"))
        }
    }
}
