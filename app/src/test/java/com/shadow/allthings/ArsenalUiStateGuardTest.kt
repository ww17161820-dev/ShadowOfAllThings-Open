package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 E：Arsenal（军械库）已收敛为「单一不可变 UiState + 状态下流 + 事件上行」。
 */
class ArsenalUiStateGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun page(): String = read("app/src/main/java/com/shadow/allthings/ui/pages/ArsenalScreen.kt")

    @Test
    fun `ArsenalUiState 必须是不可变 data class`() {
        val state = read("app/src/main/java/com/shadow/allthings/ui/state/ArsenalUiState.kt")
        assertTrue("必须是 data class", state.contains("data class ArsenalUiState("))
        assertFalse("UiState 内不得出现可变 var 字段", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(state))
        for (field in listOf("arsenalTab", "skills", "mistakes", "tools", "workflows", "audits", "industryCards", "toolResults", "shadowTools", "privilege", "dexStats", "dexDetail", "careerResults", "hatKind", "hatOutcomes", "gamePlanText", "visionFrame", "templates", "hub")) {
            assertTrue("UiState 必须包含字段 $field", state.contains("val $field:"))
        }
    }

    @Test
    fun `ViewModel 暴露 Arsenal 单一 UiState 与事件方法`() {
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("必须暴露 arsenalUiState", vm.contains("val arsenalUiState: ArsenalUiState by derivedStateOf"))
        for (m in listOf(
            "fun selectArsenalTab(", "fun showDexDetail(", "fun clearDexDetail()",
            "fun onGameMaxRoundsChange(", "fun onGamePlanTextChange(", "fun onGameGoalSceneChange(",
            "fun onVisionQueryChange(", "fun onToolArgChange(", "fun selectHatKind(",
            "fun onHatTargetChange(", "fun onHatActionChange(", "fun onHatScopeNoteChange(",
            "fun onHatMinutesTextChange(", "fun onHatDrillChange(", "fun onHatConsentChange("
        )) {
            assertTrue("事件方法缺失：$m", vm.contains(m))
        }
        val block = vm.substringAfter("val arsenalUiState: ArsenalUiState by derivedStateOf").take(4200)
        assertTrue("必须汇总技能卡", block.contains("skills = skills"))
        assertTrue("必须汇总工具结果", block.contains("toolResults = toolResults"))
        assertTrue("必须汇总全库口径", block.contains("hub = hub"))
    }

    @Test
    fun `ArsenalScreen 只读 UiState 不直读零散状态`() {
        val p = page()
        assertTrue("必须取单一 UiState", p.contains("val ui = vm.arsenalUiState"))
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
            "vm.arsenalTab =", "vm.dexDetail =", "vm.gameMaxRounds =", "vm.gamePlanText =",
            "vm.gameGoalScene =", "vm.visionQuery =", "vm.toolArg =", "vm.hatKind =", "vm.hatTarget =",
            "vm.hatAction =", "vm.hatScopeNote =", "vm.hatMinutesText =", "vm.hatDrill =", "vm.hatConsent ="
        )) {
            assertFalse("页面不得直接写状态：$write（必须走事件方法）", p.contains(write))
        }
        assertTrue("页签切换必须走事件方法", p.contains("vm.selectArsenalTab(index)"))
        assertTrue("五客身份切换必须走事件方法", p.contains("vm.selectHatKind(kind)"))
    }

    @Test
    fun `Arsenal 十四个状态消费组件都从单一 UiState 取状态`() {
        val p = page()
        for (fn in listOf(
            "fun ArsenalScreen(", "private fun SkillList(vm: ShadowViewModel)", "private fun MistakeList(vm: ShadowViewModel)",
            "private fun ToolList(vm: ShadowViewModel, onCreate: () -> Unit, onPipeline: () -> Unit)",
            "private fun WorkflowList(vm: ShadowViewModel, onCreate: () -> Unit)",
            "private fun AuditList(vm: ShadowViewModel)", "private fun GamePanel(vm: ShadowViewModel)",
            "private fun VisionPanel(vm: ShadowViewModel)", "private fun SkillDexPanel(vm: ShadowViewModel)",
            "private fun IndustryCardsPanel(vm: ShadowViewModel)", "private fun CareerPanel(vm: ShadowViewModel)",
            "private fun ToolBoxPanel(vm: ShadowViewModel)", "private fun ToolPrivilegeCard(vm: ShadowViewModel)",
            "private fun FiveHatsPanel("
        )) {
            val idx = p.indexOf(fn)
            assertTrue("组件必须存在：$fn", idx >= 0)
            val body = p.substring(idx, minOf(p.length, idx + 400))
            assertTrue("组件 $fn 必须从单一 UiState 取状态", body.contains("val ui = vm.arsenalUiState"))
        }
    }
}
