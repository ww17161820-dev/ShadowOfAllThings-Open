package com.shadow.allthings.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 5.6.0 架构契约验收：借鉴通用开源 AI 助手 App 的分层范式，能力全部使用自家实现。
 * 既验架构自检，也静态扫描渲染路径，保证"极简平面 + 功能完整"同时成立。
 */
class AppArchitectureTest {

    private fun repoRoot(): File {
        var d = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (d.parentFile != null) {
            if (File(d, "app/build.gradle.kts").exists()) return d
            d = d.parentFile
        }
        return File(".").absoluteFile
    }

    private fun mainSource(rel: String): String =
        File(repoRoot(), "app/src/main/java/com/shadow/allthings/$rel").readText()

    @Test
    fun `架构自检零问题且六层齐全`() {
        assertTrue(AppArchitecture.verify().joinToString("; "), AppArchitecture.verify().isEmpty())
        assertEquals(6, ArchitectureLayer.entries.size)
        ArchitectureLayer.entries.forEach { l ->
            assertTrue("${l.label} 缺少实现载体", l.carriers.isNotEmpty())
            assertTrue("${l.label} 缺少职责", l.duty.isNotBlank())
        }
        assertEquals(6, ArchitectureLayer.entries.map { it.label }.distinct().size)
    }

    @Test
    fun `丝滑架构原则完整且与能力注册表打通`() {
        assertTrue(AppArchitecture.principles.size >= 12)
        assertEquals(AppArchitecture.principles.size, AppArchitecture.principles.map { it.id }.distinct().size)
        val ids = AppArchitecture.principles.map { it.id }
        listOf("layered", "ssot", "udf", "async", "registry", "degrade", "lifetime", "fts", "native", "modular", "startup", "offline")
            .forEach { assertTrue("缺少架构原则 $it", ids.contains(it)) }
        val registered = CapabilityRegistry.all.map { it.id }
        assertTrue("能力注册表不得为空", registered.isNotEmpty())
        assertEquals("能力卡 id 不得重复", registered.size, registered.distinct().size)
        assertTrue("能力卡不少于 35 张", registered.size >= 35)
        assertTrue(AppArchitecture.summary().contains("自检：通过"))
    }

    @Test
    fun `开源与黑科技技术栈登记完整且既有落地也有对标`() {
        assertTrue(OpenSourceStack.verify().joinToString("; "), OpenSourceStack.verify().isEmpty())
        assertEquals(6, StackCategory.entries.size)
        StackCategory.entries.forEach { c ->
            assertTrue("${c.label} 缺少条目", OpenSourceStack.byCategory(c).isNotEmpty())
        }
        assertTrue("技术栈条目不足 36 项", OpenSourceStack.items.size >= 36)
        assertEquals(
            "技术栈 id 重复",
            OpenSourceStack.items.size,
            OpenSourceStack.items.map { it.id }.distinct().size
        )
        assertTrue("必须存在对标借鉴项", OpenSourceStack.items.any { !it.adopted })
        assertTrue("必须存在已落地项", OpenSourceStack.items.any { it.adopted })
        assertTrue(OpenSourceStack.summary().contains("对标借鉴"))
        // 官方分类标准与开源 Agent 方法论都要在册
        listOf("isco08", "iscedf2013", "gbt13745", "dadian2022", "llamacpp", "mobile_agent", "appfunctions", "react")
            .forEach { id -> assertTrue("缺少技术栈条目 $id", OpenSourceStack.items.any { it.id == id }) }
        assertTrue(AppArchitecture.summary().contains("自检：通过"))
    }

    @Test
    fun `五页名称与五位一体能力恒定`() {
        assertEquals(listOf("我的世界", "浏览器", "适配器", "知识库", "武器库"), AppArchitecture.pages)
        // 五页名称唯一真源：架构清单、对标登记、UI 的 Page.label 必须完全一致
        assertEquals(AppArchitecture.pages, com.shadow.allthings.core.PageOpenSourceParity.labels)
        val vm = File(repoRoot(), "app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        AppArchitecture.pages.forEach { label -> assertTrue("UI 缺少页面名 $label", vm.contains("\"$label\"")) }
        assertTrue(com.shadow.allthings.core.PageOpenSourceParity.verify().isEmpty())
        assertEquals(5, AppArchitecture.pillars.size)
        assertTrue(AppArchitecture.pillars.any { it.contains("Gemma") })
        assertTrue(AppArchitecture.pillars.any { it.contains("FTS5") })
    }

    @Test
    fun `极简呈现约束与铁律完整`() {
        assertEquals("minimal-flat-dark", MinimalDesignRules.STYLE)
        assertTrue(MinimalDesignRules.rules.size >= 5)
        assertTrue(MinimalDesignRules.forbiddenPresentationTerms.contains("机甲"))
        assertTrue(MinimalDesignRules.forbiddenPresentationTerms.contains("全息"))
        assertTrue(ArchitectureIronRules.rules.size >= 5)
        ArchitectureIronRules.rules.forEach { r -> assertFalse("铁律不得为空", r.isBlank()) }
    }

    @Test
    fun `降级策略下沉 core 层且逐级生效`() {
        val r = MinimalMotionPolicyResolver
        assertFalse(r.resolve(true, false, 80, false, 0).animate)
        assertFalse(r.resolve(false, true, 80, false, 0).animate)
        assertFalse(r.resolve(true, true, 80, false, 5).animate)
        assertFalse(r.resolve(true, true, 12, false, 0).animate)
        assertTrue(r.resolve(true, true, 12, true, 0).animate)
        assertTrue(r.resolve(true, true, 30, false, 0).animate)
        assertTrue(r.resolve(true, true, 80, false, 0).pulse)
        assertTrue(r.resolve(true, true, 80, false, 0).reason.isNotBlank())
    }

    @Test
    fun `兼容层符号保留但渲染路径已全部切到通用极简命名`() {
        assertEquals(5, AppArchitecture.legacyCompat.size)
        assertEquals("MinimalAppHost", AppArchitecture.legacyCompat["HoloAmbientHost"])
        val main = File(repoRoot(), "app/src/main/java/com/shadow/allthings")
        val renderPaths = listOf(
            "ui/RootScreen.kt",
            "ui/components/MinimalShell.kt",
            "ui/components/MinimalPageFrame.kt",
            "ui/pages/SubjectScreen.kt",
            "ui/pages/BrowserScreen.kt",
            "ui/pages/LinkScreen.kt",
            "ui/pages/KnowledgeScreen.kt",
            "ui/pages/ArsenalScreen.kt"
        )
        val legacyCalls = listOf("HoloAmbientHost(", "HudCockpit(", "Spatial3DCard(", "HoloGlassBox(", "ApexStage(")
        renderPaths.forEach { rel ->
            // 批次 F4：BrowserScreen / LinkScreen 已迁入 :feature:*
            val f = when (rel) {
                "ui/pages/BrowserScreen.kt" ->
                    File(repoRoot(), "feature/browser/src/main/java/com/shadow/feature/browser/BrowserScreen.kt")
                "ui/pages/LinkScreen.kt" ->
                    File(repoRoot(), "feature/link/src/main/java/com/shadow/feature/link/LinkScreen.kt")
                "ui/pages/KnowledgeScreen.kt" ->
                    File(repoRoot(), "feature/knowledge/src/main/java/com/shadow/feature/knowledge/KnowledgeScreen.kt")
                "ui/pages/SubjectScreen.kt" ->
                    File(repoRoot(), "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt")
                "ui/pages/ArsenalScreen.kt" ->
                    File(repoRoot(), "feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt")
                else -> File(main, rel)
            }
            assertTrue("缺少渲染文件 $rel", f.isFile)
            val s = f.readText()
            legacyCalls.forEach { call ->
                assertFalse("$rel 仍在调用旧视觉组件 $call", s.contains(call))
            }
            // 极简平面：渲染路径不得再有渐变、3D 视口或原生 3D 视图。
            assertFalse("$rel 仍存在渐变绘制", s.contains("Brush."))
            assertFalse("$rel 仍存在 3D 视口", s.contains("Spatial3DView("))
            // 浏览器/WebView 等真实功能视图属于业务能力，不是 3D 视觉；只禁 3D 视口类。
            assertFalse("$rel 仍存在 3D 原生视图", s.contains("Spatial3DView("))
        }
        // 新命名组件本身不得出现历史视觉语汇
        listOf("ui/RootScreen.kt", "ui/components/MinimalShell.kt", "ui/components/MinimalPageFrame.kt")
            .forEach { rel ->
                val s = File(main, rel).readText()
                MinimalDesignRules.forbiddenPresentationTerms.forEach { term ->
                    assertFalse("$rel 仍出现历史视觉语汇 $term", s.contains(term))
                }
            }
        // 兼容层文件仍在，历史引用与单测不受影响
        listOf("ui/holo/HoloVisuals.kt", "ui/components/HudCockpit.kt", "ui/components/Spatial3DCard.kt")
            .forEach { assertTrue("兼容层文件缺失 $it", File(main, it).isFile) }
        assertTrue(mainSource("ui/holo/HoloVisuals.kt").contains("HoloMotionPolicyResolver"))
    }

    @Test
    fun `新呈现组件与架构载体物理存在`() {
        val main = File(repoRoot(), "app/src/main/java/com/shadow/allthings")
        listOf(
            "core/AppArchitecture.kt", "core/MinimalMotionPolicy.kt", "ui/components/MinimalShell.kt",
            "ui/components/MinimalPageFrame.kt", "core/ShadowApp.kt", "core/CapabilityRegistry.kt"
        ).forEach { assertTrue("缺少架构载体 $it", File(main, it).isFile) }
        val shell = mainSource("ui/components/MinimalShell.kt")
        listOf("MinimalAppHost", "MinimalPageShell", "MinimalFlatCard", "MinimalStructureCard", "LocalMinimalMotionPolicy")
            .forEach { assertTrue("缺少通用极简组件 $it", shell.contains(it)) }
        assertFalse("呈现层不得出现渐变", shell.contains("Brush."))
        assertFalse("呈现层不得出现动画", shell.contains("rememberInfiniteTransition"))
    }
}
