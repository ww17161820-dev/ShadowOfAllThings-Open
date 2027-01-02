package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E：把 ViewModel 的零散状态收敛成「每页一个不可变 UiState、状态下流、事件上行」。
 * 批次 F4：SubjectScreen 已迁入 :feature:subject，页面只读模块自有的 SubjectUiState，
 * 跨页全局口径由 app 侧扁平投影；事件通过 SubjectActions 上行到 ViewModel。
 */
class SubjectUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun subjectScreen(): String =
        read("feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt")

    private fun subjectRoute(): String =
        read("app/src/main/java/com/shadow/allthings/ui/SubjectRoute.kt")

    @Test
    fun `SubjectUiState 必须是不可变 data class`() {
        val state = read("feature/subject/src/main/java/com/shadow/feature/subject/SubjectUiState.kt")
        assertTrue("必须是 data class", state.contains("data class SubjectUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf(
            "messages", "thinking", "chainSteps", "chainTitle", "chainExpanded", "digitalTask", "digitalScreenNote",
            "input", "partialText", "voiceHint", "handsFreeOn", "councilRoundOpen", "councilCatalogAutoOpen",
            "expertCenterOpen", "universalA11yOpen", "pinnedExpertName", "expertPickerOpen"
        )) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
    }

    private fun subjectController(): String =
        read("app/src/main/java/com/shadow/allthings/ui/controllers/SubjectPageController.kt")

    @Test
    fun `ViewModel 通过 derivedStateOf 暴露单一 UiState`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue(
            "ViewModel 必须暴露 subjectUiState（按控制器投影）",
            vm.contains("val subjectUiState: SubjectUiState by derivedStateOf { subjectController.uiState() }")
        )
        val block = subjectController().substringAfter("fun uiState(): SubjectUiState =").take(1400)
        for (field in listOf(
            "messages = messages", "thinking = thinking", "chainSteps = chainSteps", "chainTitle = chainTitle",
            "chainExpanded = chainExpanded", "digitalTask = digitalTask", "digitalScreenNote = digitalScreenNote",
            "input = input", "partialText = partialText", "voiceHint = voiceHint", "handsFreeOn = handsFreeOn",
            "councilRoundOpen = councilRoundOpen", "councilCatalogAutoOpen = councilCatalogAutoOpen",
            "expertCenterOpen = expertCenterOpen", "universalA11yOpen = universalA11yOpen",
            "pinnedExpertName = pinnedExpert?.name", "expertPickerOpen = expertPickerOpen"
        )) {
            assertTrue("subjectUiState 必须汇总 $field", block.contains(field))
        }
        assertTrue("折叠块切换必须是事件上行方法", vm.contains("fun toggleChainExpanded()"))
        assertTrue("输入变更必须是事件上行方法", vm.contains("override fun onInputChange(value: String)"))
        assertTrue("ViewModel 必须实现 SubjectActions", vm.contains("SubjectActions") && vm.contains("ArsenalActions {"))
    }

    @Test
    fun `Subject 页状态与引擎交互已按 feature 边界拆入独立控制器`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        val ctrl = subjectController()
        // 页面读取状态必须由控制器持有
        for (state in listOf(
            "var messages by mutableStateOf", "var input by mutableStateOf", "var thinking by mutableStateOf",
            "var partialText by mutableStateOf", "var voiceHint by mutableStateOf",
            "var chainSteps by mutableStateOf", "var chainExpanded by mutableStateOf",
            "var chainTitle by mutableStateOf", "var digitalTask by mutableStateOf",
            "var digitalScreenNote by mutableStateOf", "var handsFreeOn by mutableStateOf",
            "var councilRoundOpen by mutableStateOf", "var councilCatalogAutoOpen by mutableStateOf",
            "var universalA11yOpen by mutableStateOf", "var expertCenterOpen by mutableStateOf",
            "var expertCenterQuery by mutableStateOf", "var expertTeamReport by mutableStateOf",
            "var expertTeamRunning by mutableStateOf", "var pinnedExpert by mutableStateOf",
            "var expertPickerOpen by mutableStateOf"
        )) {
            assertTrue("Subject 状态必须由控制器持有：$state", ctrl.contains(state))
        }
        // 专家域引擎交互必须迁入控制器
        for (op in listOf(
            "ExpertCenterRepository(", "searchResident(", "runWorkbench(", "runTeam(", "ExpertWorkbench.Outcome"
        )) {
            assertTrue("引擎交互必须迁入控制器：$op", ctrl.contains(op))
        }
        // ViewModel 不得残留 Subject 读取状态与专家引擎实现
        for (leftover in listOf(
            "var messages by mutableStateOf", "var input by mutableStateOf", "var thinking by mutableStateOf",
            "var partialText by mutableStateOf", "var voiceHint by mutableStateOf",
            "var chainSteps by mutableStateOf", "var chainExpanded by mutableStateOf",
            "var chainTitle by mutableStateOf", "var digitalTask by mutableStateOf",
            "var digitalScreenNote by mutableStateOf", "var handsFreeOn by mutableStateOf",
            "var councilRoundOpen by mutableStateOf", "var councilCatalogAutoOpen by mutableStateOf",
            "var universalA11yOpen by mutableStateOf", "var expertCenterOpen by mutableStateOf",
            "var expertCenterQuery by mutableStateOf", "var pinnedExpert by mutableStateOf",
            "var expertPickerOpen by mutableStateOf", "ExpertCenterRepository(", "expertCenterRepo"
        )) {
            assertFalse("ViewModel 不得再保留 Subject 实现：$leftover", vm.contains(leftover))
        }
        assertTrue("ViewModel 必须通过按页控制器转发", vm.contains("SubjectPageController("))
        assertTrue("ViewModel 必须转发 SubjectActions", vm.contains("subjectController.toggleChainExpanded()"))
    }

    @Test
    fun `SubjectScreen 只读 UiState 不直读零散状态`() {
        val page = subjectScreen()
        assertTrue("主函数必须取单一 UiState", page.contains("val ui = state"))
        for (bad in listOf(
            "vm.messages", "vm.thinking", "vm.chainSteps", "vm.digitalTask", "vm.digitalScreenNote",
            "vm.chainTitle", "vm.chainExpanded", "vm.input", "vm.partialText", "vm.voiceHint",
            "vm.handsFreeOn", "vm.councilRoundOpen", "vm.expertPickerOpen"
        )) {
            assertFalse("SubjectScreen 不得再直接读 $bad（必须读 ui.）", page.contains("$bad"))
        }
        assertTrue("列表必须用 UiState 的消息", page.contains("items = ui.messages"))
        assertTrue("自动滚动必须看 UiState", page.contains("if (ui.isEmpty) return@LaunchedEffect"))
        assertFalse("页面模块不得持有 ViewModel 类型", page.contains("ShadowViewModel"))
    }

    @Test
    fun `子组件接收 UiState 参数且折叠切换走事件方法`() {
        val page = subjectScreen()
        assertTrue(
            "ThinkingChainBar 必须接收 UiState + Actions 参数",
            page.contains("private fun ThinkingChainBar(ui: SubjectUiState, actions: SubjectActions)")
        )
        assertTrue(
            "DigitalTaskCard 必须接收 UiState 参数",
            page.contains("private fun DigitalTaskCard(ui: SubjectUiState)")
        )
        assertTrue(
            "ChatInputBar 必须接收 UiState + Actions 参数",
            page.contains("private fun ChatInputBar(ui: SubjectUiState, actions: SubjectActions, onOpenMore: () -> Unit)")
        )
        assertTrue("折叠切换必须调用 actions.toggleChainExpanded()", page.contains("actions.toggleChainExpanded()"))
        assertFalse("页面不得直接给 chainExpanded 赋值", page.contains("ui.chainExpanded ="))
    }

    @Test
    fun `页面模块不反向依赖 app 且路由壳注入跨页组件`() {
        val gradle = read("feature/subject/build.gradle.kts")
        assertTrue("必须走 shadow.android.library", gradle.contains("id(\"shadow.android.library\")"))
        assertFalse("feature 模块不得依赖 app", gradle.contains("project(\":app\")"))
        assertFalse("feature 模块不得依赖其它 feature", gradle.contains("project(\":feature:"))
        assertTrue("feature 模块必须依赖设计系统", gradle.contains("project(\":core:designsystem\")"))
        val route = subjectRoute()
        assertTrue("路由壳必须接入唯一状态条", route.contains("CrossPageStatusStrip(vm, \"home\")"))
        assertTrue("路由壳必须挂终端小窗", route.contains("TerminalWindow(Modifier.fillMaxWidth())"))
        assertTrue("路由壳必须注入议会圆桌", route.contains("CouncilRoundtableContent("))
        assertTrue("路由壳必须注入功能中心", route.contains("FunctionCenterPanel("))
        assertTrue("路由壳必须注入世界活体面板", route.contains("WorldLivingPanel(vm, inlineCouncil = true)"))
        assertTrue("路由壳必须注入快捷入口", route.contains("ApexQuickPills("))
        assertFalse(
            "旧页面不得回流 app",
            File(repoRoot(), "app/src/main/java/com/shadow/allthings/ui/pages/SubjectScreen.kt").exists()
        )
        assertFalse(
            "旧 UiState 不得回流 app",
            File(repoRoot(), "app/src/main/java/com/shadow/allthings/ui/state/SubjectUiState.kt").exists()
        )
    }
}
