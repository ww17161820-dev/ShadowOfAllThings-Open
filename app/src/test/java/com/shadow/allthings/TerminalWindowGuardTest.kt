package com.shadow.allthings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.shadow.allthings.terminal.ShadowLocalTerminal

/**
 * 批次 C 架构守卫：聊天内嵌黑色终端小窗（真实终端记录 + 运行态 + 工具总线写入）。
 */
class TerminalWindowGuardTest {

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir"))
        for (i in 0 until 5) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile ?: return File(".")
        }
        return File(".")
    }

    private fun src(relative: String): String =
        File(repoRoot(), "app/src/main/java/com/shadow/allthings/$relative").readText(Charsets.UTF_8)

    @Test
    fun `终端小窗组件存在，用等宽字体读真实终端并可展开收起`() {
        val comp = src("ui/components/TerminalWindow.kt")
        assertTrue("缺 TerminalWindow 组件", comp.contains("fun TerminalWindow("))
        assertTrue("终端必须黑底等宽字体", comp.contains("FontFamily.Monospace"))
        assertTrue("必须读真实终端记录", comp.contains("ShadowLocalTerminal.recent("))
        assertTrue("必须读真实运行计数", comp.contains("ShadowLocalTerminal.runningCount()"))
        assertTrue("必须可展开收起", comp.contains("if (open)") && comp.contains("收起") && comp.contains("展开"))
        assertTrue("必须显示运行中/待命状态", comp.contains("终端运行中") && comp.contains("终端待命"))
    }

    @Test
    fun `SubjectScreen 已内嵌终端小窗`() {
        // 批次 F4：SubjectScreen 已迁入 :feature:subject，终端小窗由 app 侧 SubjectRoute 注入终端槽位
        val route = src("ui/SubjectRoute.kt")
        val page = File(repoRoot(), "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText()
        assertTrue("对话页必须挂终端小窗", route.contains("TerminalWindow(Modifier.fillMaxWidth())"))
        assertTrue("页面模块必须预留终端小窗插槽", page.contains("terminalWindow()"))
        assertFalse("不得把终端小窗再内联进主函数", page.contains("@Composable\nprivate fun TerminalWindow("))
    }

    @Test
    fun `工具总线每次调用都写入终端记录`() {
        val bus = src("omni/ShadowToolCallBus.kt")
        assertTrue("工具调用必须落进终端小窗记录", bus.contains("ShadowLocalTerminal.note("))
        assertTrue("记录必须带真实耗时", bus.contains("System.currentTimeMillis() - startedAt"))
    }

    @Test
    fun `终端记录可按时间聚合、带时间戳，运行计数对外可读`() {
        ShadowLocalTerminal.note("guard", "echo 批次C", true, 12)
        ShadowLocalTerminal.note("guard2", "shadow_kb_search", false, 5)
        val recent = ShadowLocalTerminal.recent(10)
        assertTrue("跨会话记录必须聚合", recent.any { it.command == "echo 批次C" && it.at > 0L })
        assertTrue("失败记录必须保留", recent.any { it.command == "shadow_kb_search" && !it.ok })
        assertEquals(0, ShadowLocalTerminal.runningCount())
    }

    @Test
    fun `深度思考折叠块实时展示工具调用步骤`() {
        val vm = src("ui/ShadowViewModel.kt")
        assertTrue("工具调用结果必须推进思考链步骤", vm.contains("toolStepsForChain"))
        assertTrue("工具步骤必须标明工具名与成功失败", vm.contains("🔧 "))
        // 批次 F4：SubjectScreen 已迁入 :feature:subject；批次 E：标题与展开态已收敛进 SubjectUiState
        val page = File(repoRoot(), "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText()
        assertTrue("思考链标题必须显示为深度思考折叠块", page.contains("ui.chainDisplayTitle"))
        assertTrue("思考块必须可点击展开收起（事件上行）", page.contains("actions.toggleChainExpanded()"))
    }
}
