package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E / F4：Knowledge 页收敛为「单一不可变 UiState + 动作契约」，并已迁入 :feature:knowledge。
 * app 侧只负责从全局唯一状态源派生态、投影实验室清单，并实现 KnowledgeActions。
 */
class KnowledgeUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private val featureDir = "feature/knowledge/src/main/java/com/shadow/feature/knowledge/"

    private fun page(): String = read(featureDir + "KnowledgeScreen.kt")

    @Test
    fun `KnowledgeUiState 必须是不可变 data class 且由 feature 模块自有`() {
        val state = read(featureDir + "KnowledgeUiState.kt")
        assertTrue("必须是 data class", state.contains("data class KnowledgeUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf(
            "library", "stage", "subTag", "query", "results", "selectedEntry", "loading", "note",
            "trusted", "tiers", "distillTopic", "distillBusy", "distillLines", "distillOpen",
            "hubLoading", "hubError", "sevenLibraryCount", "encyclopediaCount", "knowledgeTotal",
            "labEnabled", "labs"
        )) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
        assertFalse("UiState 不得反向依赖 app 的 GlobalUiStateHub", state.contains("GlobalUiStateHub"))
        assertFalse("UiState 不得反向依赖 app 的实验室引擎", state.contains("OmniDisciplineLab"))
    }

    @Test
    fun `ViewModel 暴露 Knowledge 单一 UiState 并实现动作契约`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("ViewModel 必须实现 feature 动作契约", vm.contains("KnowledgeActions"))
        assertTrue("必须暴露 knowledgeUiState", vm.contains("val knowledgeUiState: KnowledgeUiState by derivedStateOf"))
        assertTrue("UiState 必须由知识库控制器投影", vm.contains("knowledgeController.uiState(hub, ::capabilityOn)"))
        for (m in listOf(
            "override fun onKbQueryChange(", "override fun selectEntry(", "override fun clearSelectedEntry()",
            "override fun onDistillTopicChange(", "override fun closeDistill()", "override fun selectLibrary(",
            "override fun selectStage(", "override fun selectSubTag(", "override fun searchKb()",
            "override fun openDistill()", "override fun runKnowledgeDistill()", "override fun speakText("
        )) {
            assertTrue("动作必须由 ViewModel 实现：缺少 $m", vm.contains(m))
        }
    }

    @Test
    fun `Knowledge 页状态与引擎交互已按 feature 边界拆入独立控制器`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        val ctrl = read("app/src/main/java/com/shadow/allthings/ui/controllers/KnowledgePageController.kt")
        // 控制器产出唯一不可变 UiState，并包含全部页面读取字段
        assertTrue("控制器必须产出 KnowledgeUiState", ctrl.contains("fun uiState(hub: GlobalUiStateHub.State, capabilityOn: (String) -> Boolean): KnowledgeUiState"))
        for (field in listOf(
            "library = library", "stage = stage", "subTag = subTag", "query = kbQuery", "results = kbResults",
            "selectedEntry = selectedEntry", "loading = kbLoading", "note = kbNote", "trusted = kbTrusted",
            "tiers = kbTiers", "distillTopic = distillTopic", "distillBusy = distillBusy",
            "distillLines = distillLines", "distillOpen = showDistill",
            "hubLoading = hub.phase == GlobalUiStateHub.Phase.LOADING", "hubError = hub.error",
            "sevenLibraryCount = hub.sevenLibraryCount", "encyclopediaCount = hub.encyclopediaCount",
            "knowledgeTotal = hub.knowledgeTotal", "labEnabled = labOn", "labs = if (labOn)"
        )) {
            assertTrue("控制器投影缺少 $field", ctrl.contains(field))
        }
        // 知识库状态必须由控制器持有
        for (state in listOf(
            "var library by mutableStateOf", "var stage by mutableStateOf", "var subTag by mutableStateOf",
            "var kbQuery by mutableStateOf", "var kbResults by mutableStateOf",
            "var selectedEntry by mutableStateOf", "var kbLoading by mutableStateOf",
            "var kbNote by mutableStateOf", "var kbTrusted by mutableIntStateOf",
            "var kbTiers by mutableStateOf", "var distillTopic by mutableStateOf",
            "var distillBusy by mutableStateOf", "var distillLines by mutableStateOf",
            "var showDistill by mutableStateOf"
        )) {
            assertTrue("知识库状态必须由控制器持有：$state", ctrl.contains(state))
        }
        // 引擎交互必须迁入控制器
        for (op in listOf(
            "runtime().knowledge", "list(library, stage, subTag)", "search(kbQuery, library, stage, 40, subTag)",
            "countOf(library)", "countTrusted(library)", "tierCounts(library)",
            "KnowledgeDistiller(", "DistillPlan(", "WikipediaCollector()", "ShadowLabVerifier()", "KnowledgeSink("
        )) {
            assertTrue("引擎交互必须迁入控制器：$op", ctrl.contains(op))
        }
        // ViewModel 不得残留知识库读取状态与直连引擎实现
        for (leftover in listOf(
            "var library by mutableStateOf", "var kbQuery by mutableStateOf", "var kbResults by mutableStateOf",
            "var selectedEntry by mutableStateOf", "var kbNote by mutableStateOf", "var kbTrusted by mutableIntStateOf",
            "var kbTiers by mutableStateOf", "var distillTopic by mutableStateOf", "var showDistill by mutableStateOf",
            "KnowledgeDistiller(", "DistillPlan("
        )) {
            assertFalse("ViewModel 不得再保留知识库实现：$leftover", vm.contains(leftover))
        }
        assertTrue("ViewModel 必须通过按页控制器转发", vm.contains("KnowledgePageController("))
    }

    @Test
    fun `KnowledgeScreen 只读 UiState 与 Actions 不得直读 app 层`() {
        val p = page()
        assertTrue("必须取单一 UiState", p.contains("val ui = state"))
        for (bad in listOf("vm.", "ShadowViewModel", "ShadowRuntime", "AppGraph", "GlobalUiStateHub", "OmniDisciplineLab", "EvolutionEngine")) {
            assertFalse("KnowledgeScreen 不得直接依赖 $bad", p.contains(bad))
        }
        assertTrue("检索框必须读 UiState", p.contains("value = ui.query"))
        assertTrue("检索框输入必须走动作契约", p.contains("actions.onKbQueryChange(it)"))
        assertTrue("状态条必须走插槽", p.contains("statusStrip()"))
        assertTrue("知识图谱卡必须走插槽", p.contains("nebulaCard("))
        assertTrue("分子结构卡必须走插槽", p.contains("moleculeCard("))
        val module = read("feature/knowledge/build.gradle.kts")
        assertTrue("feature 模块必须用 Android Library 约定插件", module.contains("shadow.android.library"))
        assertFalse("feature 模块不得依赖 app", module.contains(":app"))
    }

    @Test
    fun `Knowledge 五个组件都从单一 UiState 取状态`() {
        val p = page()
        for (fn in listOf(
            "fun KnowledgeScreen(",
            "private fun DistillDialog(state: KnowledgeUiState, actions: KnowledgeActions)",
            "private fun KnowledgeShelfHeader(state: KnowledgeUiState, actions: KnowledgeActions)",
            "private fun KnowledgeLabStrip(state: KnowledgeUiState, actions: KnowledgeActions, onOpenLab: (String) -> Unit)",
            "private fun KnowledgeSearchRow(state: KnowledgeUiState, actions: KnowledgeActions, onOpenEvolution: () -> Unit)",
            "private fun KnowledgeEntryDialog(state: KnowledgeUiState, actions: KnowledgeActions)"
        )) {
            val idx = p.indexOf(fn)
            assertTrue("组件必须存在：$fn", idx >= 0)
            val body = p.substring(idx, minOf(p.length, idx + 500))
            assertTrue("组件 $fn 必须从单一 UiState 取状态", body.contains("val ui = state"))
        }
    }
}
