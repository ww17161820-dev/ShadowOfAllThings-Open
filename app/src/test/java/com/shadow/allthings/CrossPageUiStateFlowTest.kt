package com.shadow.allthings

import com.shadow.allthings.core.CrossPageUiModels
import com.shadow.allthings.core.GlobalUiActions
import com.shadow.allthings.core.GlobalUiStateHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 5.1.0 跨页面 UI 状态流联动测试：
 * 后台动作写入唯一权威源后，五个页面消费的 UiState 必须同步更新；
 * 同时扫描五页源码，防止退回局部 remember 假状态或写死静态列表。
 */
class CrossPageUiStateFlowTest {

    @Test
    fun `后台状态变化后五页展示模型同步更新`() {
        GlobalUiStateHub.resetForTest()
        GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Counts(
                selfSkills = 0,
                presetSkills = GlobalUiStateHub.PRESET_SKILL_COUNT,
                sevenLibrary = GlobalUiStateHub.SEVEN_LIBRARY_COUNT,
                encyclopedia = GlobalUiStateHub.ENCYCLOPEDIA_COUNT,
                careers = GlobalUiStateHub.CAREER_CARD_COUNT
            )
        )
        GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Task(label = "扫描局域网", ready = false, detail = "发现设备中")
        )
        // 后台操作：开启无痕模式 + 启动适配器扫描
        GlobalUiActions.publishMemoryMode("INCOGNITO")
        GlobalUiActions.publishAdapterActive(true)

        val first = CrossPageUiModels.derive(GlobalUiStateHub.current)
        val pages = listOf("home", "arsenal", "knowledge", "browser", "link")
        assertEquals(5, first.all().size)
        pages.forEach { id ->
            val ui = first.forPage(id)
            assertEquals(id, ui.pageId)
            assertEquals("无痕模式", ui.memoryModeLabel)
            assertEquals("INCOGNITO", ui.memoryMode)
            assertTrue(ui.adapterActive)
            assertEquals("适配器运行中", ui.adapterLabel)
            assertTrue(ui.taskBusy)
            assertEquals("扫描局域网", ui.taskLabel)
            assertEquals(9581, ui.skillTotal)
            assertEquals(1013775, ui.knowledgeTotal)
            assertEquals(14640, ui.careerCount)
            assertEquals(35, ui.capabilityCards)
            assertTrue(ui.summary.contains("无痕模式"))
            assertTrue(ui.summary.contains("适配器运行中"))
            assertTrue(ui.summary.contains("任务执行中"))
        }
        val rev1 = first.home.revision

        // 第二次后台操作：恢复正常记忆 + 扫描结束 + 任务完成
        GlobalUiActions.publishMemoryMode("NORMAL")
        GlobalUiActions.publishAdapterActive(false)
        GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Task(label = "扫描局域网", ready = true, detail = "发现 0 台")
        )
        val second = CrossPageUiModels.derive(GlobalUiStateHub.current)
        pages.forEach { id ->
            val ui = second.forPage(id)
            assertEquals("正常记忆", ui.memoryModeLabel)
            assertFalse(ui.adapterActive)
            assertEquals("适配器待命", ui.adapterLabel)
            assertFalse(ui.taskBusy)
            assertTrue(ui.summary.contains("任务待机"))
            assertTrue(ui.revision > rev1)
        }
        // Broadcast Action 同步推送到 StateFlow（与 ViewModel 收集链路一致）
        assertEquals("task", GlobalUiStateHub.current.lastAction)
    }

    @Test
    fun `五页全部接入唯一状态源且无局部写死假状态`() {
        val root = repoRoot()
        fun read(path: String) = File(root, path).readText()
        val pages = mapOf(
            "home" to "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt",
            "arsenal" to "feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt",
            "knowledge" to "feature/knowledge/src/main/java/com/shadow/feature/knowledge/KnowledgeScreen.kt",
            "browser" to "feature/browser/src/main/java/com/shadow/feature/browser/BrowserScreen.kt",
            "link" to "feature/link/src/main/java/com/shadow/feature/link/LinkScreen.kt"
        )
        // 批次 F4：已迁入 :feature:* 的页面只声明状态条插槽，由 app 路由壳注入唯一状态条
        val featureRoutes = mapOf(
            "browser" to "app/src/main/java/com/shadow/allthings/ui/BrowserRoute.kt",
            "link" to "app/src/main/java/com/shadow/allthings/ui/LinkRoute.kt",
            "knowledge" to "app/src/main/java/com/shadow/allthings/ui/KnowledgeRoute.kt",
            "home" to "app/src/main/java/com/shadow/allthings/ui/SubjectRoute.kt",
            "arsenal" to "app/src/main/java/com/shadow/allthings/ui/ArsenalRoute.kt"
        )
        pages.forEach { (id, path) ->
            if (id in featureRoutes) {
                assertTrue("页面 $id 必须预留唯一状态条插槽", read(path).contains("statusStrip()"))
                assertTrue(
                    "$id 路由壳必须接入唯一状态条",
                    read(featureRoutes.getValue(id)).contains("CrossPageStatusStrip(vm, \"$id\")")
                )
            } else {
                assertTrue("页面 $id 必须接入唯一状态条", read(path).contains("CrossPageStatusStrip(vm, \"$id\")"))
            }
        }
        val capDeck = read("app/src/main/java/com/shadow/allthings/ui/components/CapabilityDeck.kt")
        assertFalse("能力面板禁止一次性 remember 静态快照", capDeck.contains("remember { runCatching { OmniCapabilityFabric.status() }"))
        assertTrue("能力面板必须跟随全局状态刷新", capDeck.contains("remember(vm.hub.revision)"))

        val knowledge = read(pages.getValue("knowledge"))
        assertFalse("知识星云禁止写死假词条兜底", knowledge.contains("临床医疗\", \"法律法规\""))
        assertTrue("知识星云必须绑定真实检索结果", knowledge.contains("ui.results.take(48).map { it.title }"))

        // 批次 F4：LinkScreen 已迁入 :feature:link，第 35 卡设备清单由 app 路由壳从 UiState 绑定真实设备
        val linkRoute = read("app/src/main/java/com/shadow/allthings/ui/LinkRoute.kt")
        assertFalse("数字孪生禁止写死假设备", linkRoute.contains("桌面端 HID"))
        assertTrue("数字孪生必须绑定真实设备", linkRoute.contains("val twinTargets = state.twinTargets"))

        val hub = read("app/src/main/java/com/shadow/allthings/core/GlobalUiStateHub.kt")
        assertTrue(hub.contains("val memoryMode: String"))
        assertTrue(hub.contains("val adapterActive: Boolean"))
    }

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(6) {
            if (File(dir, "app").isDirectory && File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile ?: return@repeat
        }
        return File(System.getProperty("user.dir") ?: ".").absoluteFile
    }
}
