package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E：把 ViewModel 的零散状态收敛成「每页一个不可变 UiState、状态下流、事件上行」。
 * 批次 F4：ArsenalScreen 已迁入 :feature:arsenal，页面只读模块自有的投影式 ArsenalUiState，
 * 12 个页签的读取状态由 app 侧 ViewModel 投影；交互通过 ArsenalActions 上行到 ViewModel。
 */
class ArsenalUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun page(): String =
        read("feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt")

    private fun route(): String =
        read("app/src/main/java/com/shadow/allthings/ui/ArsenalRoute.kt")

    @Test
    fun `ArsenalUiState 必须是不可变 data class`() {
        val state = read("feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalUiState.kt")
        assertTrue("必须是 data class", state.contains("data class ArsenalUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf(
            "arsenalTab", "skills", "mistakes", "tools", "workflows", "audits", "industryCards", "toolResults",
            "shadowTools", "privilege", "dexStats", "dexDetail", "careerResults", "hatKindKey", "hatKinds",
            "hatCatalog", "hatOutcomes", "gamePlanText", "visionFrame", "templates", "hub"
        )) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
    }

    @Test
    fun `ViewModel 通过 derivedStateOf 暴露投影式 UiState 并实现 ArsenalActions`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("ViewModel 必须暴露 arsenalUiState", vm.contains("val arsenalUiState: ArsenalUiState by derivedStateOf"))
        assertTrue("ViewModel 必须实现 ArsenalActions", vm.contains("ArsenalActions {"))
        val block = vm.substringAfter("val arsenalUiState: ArsenalUiState by derivedStateOf").take(4200)
        for (field in listOf(
            "skills = skills.map { it.toArsenalUi() }",
            "toolResults = toolResults",
            "hatKinds = arsenalHatKinds()",
            "hatCatalog = arsenalHatCatalog()",
            "hub = com.shadow.feature.arsenal.ArsenalHubUi("
        )) {
            assertTrue("arsenalUiState 必须投影 $field", block.contains(field))
        }
        for (m in listOf(
            "override fun selectArsenalTab(", "override fun showDexDetail(", "override fun clearDexDetail()",
            "override fun onGameMaxRoundsChange(", "override fun onGamePlanTextChange(",
            "override fun onGameGoalSceneChange(", "override fun onVisionQueryChange(",
            "override fun onToolArgChange(", "override fun selectHatKind(",
            "override fun onHatTargetChange(", "override fun onHatActionChange(",
            "override fun onHatScopeNoteChange(", "override fun onHatMinutesTextChange(",
            "override fun onHatDrillChange(", "override fun onHatConsentChange("
        )) {
            assertTrue("事件方法缺失：$m", vm.contains(m))
        }
    }

    @Test
    fun `ArsenalScreen 只读 UiState 不直读零散状态`() {
        val p = page()
        assertTrue("必须取单一 UiState", p.contains("val ui = state"))
        for (bad in listOf(
            "vm.arsenalTab", "vm.skills", "vm.mistakes", "vm.tools", "vm.workflows", "vm.audits",
            "vm.industryCards", "vm.recordingDemo", "vm.recordedSteps", "vm.toolResults", "vm.toolArg",
            "vm.toolOutput", "vm.shadowTools", "vm.privilege", "vm.dexQuery", "vm.dexResults", "vm.dexDetail",
            "vm.dexStats", "vm.dexReady", "vm.careerQuery", "vm.careerResults", "vm.careerBusy",
            "vm.hatKind", "vm.hatTarget", "vm.hatAction", "vm.hatScopeNote", "vm.hatMinutesText", "vm.hatDrill",
            "vm.hatConsent", "vm.hatOutcomes", "vm.hatBusy", "vm.hatGateHint", "vm.gameMaxRounds",
            "vm.gamePlanText", "vm.gameGoalScene", "vm.gameRunning", "vm.gameScene", "vm.gameRound", "vm.gameLog",
            "vm.visionReady", "vm.visionBusy", "vm.visionFrame", "vm.visionBitmap", "vm.visionError",
            "vm.visionQuery", "vm.templates", "vm.templateHits", "vm.templateStatus", "vm.templateMatchName", "vm.hub"
        )) {
            assertFalse("ArsenalScreen 不得再直接读 $bad（必须读 ui.）", p.contains(bad))
        }
        for (write in listOf(
            "ui.arsenalTab", "ui.dexDetail", "ui.gameMaxRounds", "ui.gamePlanText",
            "ui.gameGoalScene", "ui.visionQuery", "ui.toolArg", "ui.hatKindKey", "ui.hatTarget",
            "ui.hatAction", "ui.hatScopeNote", "ui.hatMinutesText", "ui.hatDrill", "ui.hatConsent"
        )) {
            val assign = Regex("${Regex.escape(write)}\\s*=(?!=)")
            assertFalse("页面不得直接写状态：$write =（必须走事件方法）", assign.containsMatchIn(p))
        }
        assertFalse("页面模块不得持有 ViewModel 类型", p.contains("ShadowViewModel"))
        assertTrue("页签切换必须走事件契约", p.contains("actions.selectArsenalTab("))
        assertTrue("五客身份切换必须走事件契约", p.contains("actions.selectHatKind("))
    }

    @Test
    fun `Arsenal 状态消费组件都从单一 UiState 取状态且走 Actions`() {
        val p = page()
        for (fn in listOf(
            "fun ArsenalScreen(",
            "private fun SkillList(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun MistakeList(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun ToolList(state: ArsenalUiState, actions: ArsenalActions, onCreate: () -> Unit, onPipeline: () -> Unit)",
            "private fun WorkflowList(state: ArsenalUiState, actions: ArsenalActions, onCreate: () -> Unit)",
            "private fun AuditList(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun GamePanel(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun VisionPanel(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun SkillDexPanel(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun IndustryCardsPanel(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun CareerPanel(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun ToolBoxPanel(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun ToolPrivilegeCard(state: ArsenalUiState, actions: ArsenalActions)",
            "private fun FiveHatsPanel("
        )) {
            val idx = p.indexOf(fn)
            assertTrue("组件必须存在：$fn", idx >= 0)
            val body = p.substring(idx, minOf(p.length, idx + 400))
            assertTrue("组件 $fn 必须从单一 UiState 取状态", body.contains("val ui = state"))
        }
    }

    @Test
    fun `页面模块不反向依赖 app 且路由壳注入跨页组件`() {
        val gradle = read("feature/arsenal/build.gradle.kts")
        assertTrue("必须走 shadow.android.library", gradle.contains("id(\"shadow.android.library\")"))
        assertFalse("feature 模块不得依赖 app", gradle.contains("project(\":app\")"))
        assertFalse("feature 模块不得依赖其它 feature", gradle.contains("project(\":feature:"))
        assertTrue("feature 模块必须依赖设计系统", gradle.contains("project(\":core:designsystem\")"))
        val route = route()
        assertTrue("路由壳必须接入唯一状态条", route.contains("CrossPageStatusStrip(vm, \"arsenal\")"))
        assertTrue("路由壳必须注入能力轮盘", route.contains("Spatial3DMode.TACTICAL_WHEEL"))
        assertTrue("路由壳必须注入无障碍方位辅助", route.contains("AccessibilityBridge.gameSmoothTurn("))
        assertFalse(
            "旧页面不得回流 app",
            File(repoRoot(), "app/src/main/java/com/shadow/allthings/ui/pages/ArsenalScreen.kt").exists()
        )
        assertFalse(
            "旧 UiState 不得回流 app",
            File(repoRoot(), "app/src/main/java/com/shadow/allthings/ui/state/ArsenalUiState.kt").exists()
        )
    }
}
