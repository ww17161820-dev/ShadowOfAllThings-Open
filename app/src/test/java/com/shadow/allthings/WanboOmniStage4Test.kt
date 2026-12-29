package com.shadow.allthings

import com.shadow.allthings.automation.ScreenFingerprint
import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.automation.VisualDemonstrationLearner
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.living.DoctorLifeKernel
import com.shadow.allthings.memory.UiStructureMemory
import com.shadow.allthings.omni.AppCommandAction
import com.shadow.allthings.omni.AppCommandMap
import com.shadow.allthings.omni.AppCommandStep
import com.shadow.allthings.omni.ApprovalLevel
import com.shadow.allthings.omni.CapabilityDiscovery
import com.shadow.allthings.omni.CapabilityLayer
import com.shadow.allthings.omni.CapabilityManifests
import com.shadow.allthings.omni.CapabilityRisk
import com.shadow.allthings.omni.CapabilitySource
import com.shadow.allthings.omni.CapabilityStatus
import com.shadow.allthings.omni.DiscoveryEntry
import com.shadow.allthings.omni.DiscoveryKind
import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.omni.EvidenceGraph
import com.shadow.allthings.omni.ManifestCapability
import com.shadow.allthings.omni.ManifestVerification
import com.shadow.allthings.omni.OmniOrganism
import com.shadow.allthings.omni.RouteChannel
import com.shadow.allthings.omni.RouteEnvironment
import com.shadow.allthings.omni.RouteRequest
import com.shadow.allthings.omni.StructuredRoutePlanner
import com.shadow.allthings.omni.ToolProtocolCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * v5.1 阶段 4：能力发现 / 结构化路由 / 应用命令地图 / 能力护照。
 */
class WanboOmniStage4Test {

    @Before
    fun setUp() {
        CapabilityDiscovery.resetForTest()
        AppCommandMap.resetForTest()
        CapabilityManifests.resetForTest()
        DurableRunJournal.resetForTest()
        EvidenceGraph.resetForTest()
    }

    @Test
    fun `能力发现按词法与同义词命中工具并给出理由`() {
        val res = CapabilityDiscovery.search("截屏", limit = 5)
        val best = res.best
        assertNotNull(best)
        val hit = res.candidates.firstOrNull { it.entry.id == "tool:35" }
        assertNotNull(hit)
        assertTrue(hit!!.reasons.any { it.contains("来源=") })
        assertTrue(hit.reasons.any { it.contains("风险=") })
        assertTrue(hit.reasons.any { it.contains("审批") })
        assertTrue(res.summary().contains("首选"))
        assertTrue(res.render().contains("tool") || res.render().contains("工具"))

        val syn = CapabilityDiscovery.search("截图", limit = 10)
        assertTrue(syn.expandedTerms.contains("截屏"))
        assertTrue(
            syn.candidates.any { c ->
                c.entry.id == "tool:35" && c.reasons.any { it.contains("同义词") }
            }
        )
    }

    @Test
    fun `能力发现支持注册条目与提供者并过滤边界外能力`() {
        CapabilityDiscovery.registerEntries(
            listOf(
                DiscoveryEntry(
                    id = "custom:flow",
                    kind = DiscoveryKind.WORKFLOW,
                    name = "月度复盘流程",
                    summary = "汇总月度数据并复盘",
                    domain = "运营",
                    tags = listOf("复盘", "月报"),
                    layer = CapabilityLayer.EXECUTION,
                    risk = CapabilityRisk.MEDIUM,
                    approval = ApprovalLevel.NOTIFY
                )
            )
        )
        CapabilityDiscovery.attachProvider("skills") { q, n ->
            listOf(
                DiscoveryEntry(
                    id = "skill:1",
                    kind = DiscoveryKind.SKILL,
                    name = "危险技能 $q",
                    summary = "执行任意命令",
                    risk = CapabilityRisk.CRITICAL,
                    approval = ApprovalLevel.BLOCK,
                    status = CapabilityStatus.BOUNDARY_EXCLUDED
                ),
                DiscoveryEntry(
                    id = "skill:2",
                    kind = DiscoveryKind.SKILL,
                    name = "安全技能 $q",
                    summary = "整理文档",
                    risk = CapabilityRisk.MEDIUM,
                    approval = ApprovalLevel.NOTIFY
                )
            ).take(n)
        }
        val all = CapabilityDiscovery.search("复盘", limit = 10)
        val custom = all.candidates.firstOrNull { it.entry.id == "custom:flow" }
        assertNotNull(custom)
        assertTrue(custom!!.reasons.any { it.contains("工作流") })

        val skillHits = CapabilityDiscovery.search("文档", limit = 10, kinds = setOf(DiscoveryKind.SKILL))
        val safeHit = skillHits.candidates.firstOrNull { it.entry.id == "skill:2" }
        assertNotNull(safeHit)
        assertTrue(safeHit!!.reasons.any { it.contains("提供者=skills") })

        val filtered = CapabilityDiscovery.search(
            "文档", limit = 10,
            kinds = setOf(DiscoveryKind.SKILL),
            excludeUnsafe = true
        )
        assertTrue(filtered.candidates.none { it.entry.id == "skill:1" })
        assertTrue(filtered.candidates.any { it.entry.id == "skill:2" })

        val stats = CapabilityDiscovery.stats()
        assertTrue(stats.totalEntries >= 90)
        assertEquals(1, stats.providers)
        assertTrue(CapabilityDiscovery.summary().contains("能力发现索引"))
    }

    @Test
    fun `能力发现邻居扩展沿同域与同标签扩散`() {
        val neighbors = CapabilityDiscovery.neighborsOf("tool:20")
        assertTrue(neighbors.isNotEmpty())
        assertTrue(neighbors.all { it.domain == "操控" })
        assertTrue(neighbors.first().id == "tool:19" || neighbors.first().id == "tool:21")

        val res = CapabilityDiscovery.search("微信", limit = 12)
        assertEquals("tool:20", res.candidates.first().entry.id)
        assertTrue(
            res.candidates.any { c ->
                c.entry.id != "tool:20" && c.reasons.any { it.contains("图邻居") }
            }
        )
    }

    @Test
    fun `结构化优先路由按关键词与通道优先级选择`() {
        val all = RouteEnvironment(
            structuredReady = true, terminalReady = true,
            a11yReady = true, visionReady = true, exploreAllowed = true
        )
        val structured = StructuredRoutePlanner.plan(RouteRequest("查一下知识库：应用闪退排障", env = all))
        assertEquals(RouteChannel.STRUCTURED_COMMAND, structured.primary.channel)
        assertTrue(structured.primary.capabilityId.startsWith("tool:"))
        assertTrue(structured.primary.reason.isNotBlank())
        assertTrue(structured.fallback.isNotEmpty())

        val terminal = StructuredRoutePlanner.plan(RouteRequest("用 shell 执行 wm size", env = all))
        assertEquals(RouteChannel.TERMINAL_CLI, terminal.primary.channel)

        val a11y = StructuredRoutePlanner.plan(RouteRequest("打开微信并点击发送", env = all))
        assertEquals(RouteChannel.ACCESSIBILITY, a11y.primary.channel)

        val vision = StructuredRoutePlanner.plan(RouteRequest("识别截图里的文字", env = all))
        assertEquals(RouteChannel.VISION_OCR, vision.primary.channel)

        val question = StructuredRoutePlanner.plan(RouteRequest("什么是量子纠缠", env = all))
        assertEquals(RouteChannel.STRUCTURED_COMMAND, question.primary.channel)
    }

    @Test
    fun `结构化路由按环境降级并识别高危审批与已学习命令`() {
        val noA11y = RouteEnvironment(
            structuredReady = true, terminalReady = false,
            a11yReady = false, visionReady = true, exploreAllowed = true
        )
        val fallbackPlan = StructuredRoutePlanner.plan(RouteRequest("点击发送", env = noA11y))
        assertEquals(RouteChannel.VISION_OCR, fallbackPlan.primary.channel)
        assertTrue(fallbackPlan.fallback.contains(RouteChannel.STRUCTURED_COMMAND))

        val disabled = RouteEnvironment(
            structuredReady = false, terminalReady = false,
            a11yReady = false, visionReady = false, exploreAllowed = true
        )
        val explorePlan = StructuredRoutePlanner.plan(RouteRequest("点击发送", env = disabled))
        assertEquals(RouteChannel.EXPLORE, explorePlan.primary.channel)

        val none = disabled.copy(exploreAllowed = false)
        val noPlan = StructuredRoutePlanner.plan(RouteRequest("点击发送", env = none))
        assertEquals(RouteChannel.UNROUTABLE, noPlan.primary.channel)
        assertFalse(noPlan.primary.available)

        val all = RouteEnvironment(
            structuredReady = true, terminalReady = true,
            a11yReady = true, visionReady = true, exploreAllowed = true
        )
        val risky = StructuredRoutePlanner.plan(RouteRequest("用 shell 强行停止微信", env = all))
        assertEquals(RouteChannel.TERMINAL_CLI, risky.primary.channel)
        assertTrue(risky.primary.requiresApproval)
        assertTrue(risky.summary().contains("需确认"))

        AppCommandMap.record(
            packageName = "com.demo.shop",
            goal = "提交订单",
            steps = listOf(AppCommandStep(AppCommandAction.TAP_TEXT, target = "提交订单")),
            now = 100L
        )
        val learned = StructuredRoutePlanner.plan(
            RouteRequest(goal = "提交订单", packageName = "com.demo.shop", env = all)
        )
        assertEquals(RouteChannel.STRUCTURED_COMMAND, learned.primary.channel)
        assertTrue(learned.primary.reason.contains("已学习确定性命令"))
        assertTrue(learned.primary.stepsHint.isNotEmpty())
    }

    @Test
    fun `应用命令地图从界面快照沉淀语义并生成确定性命令`() {
        val elements = listOf(
            UiElement("订单确认", "", "tv_title", "TextView", false, false, false, true, 40, 40, 600, 100, 2),
            UiElement("提交订单", "确认支付", "btn_submit", "Button", true, false, false, true, 100, 200, 300, 280, 5),
            UiElement("搜索框", "搜索", "et_search", "EditText", true, true, false, true, 100, 400, 600, 470, 5),
            UiElement("返回", "", "btn_back", "ImageButton", true, false, false, true, 10, 10, 90, 70, 4)
        )
        val snap = ScreenSnapshot(
            "com.demo.shop", elements,
            ScreenFingerprint.of("com.demo.shop", elements), capturedAt = 100L
        )
        val mem = UiStructureMemory(null)
        AppCommandMap.attachMemory(mem)
        val map = AppCommandMap.rememberScreen(snap, title = "订单确认", now = 1000L)
        assertEquals("订单确认", map.title)
        assertTrue(map.anchors.contains("提交订单"))
        assertTrue(map.anchors.contains("搜索框"))
        assertTrue(map.editableAnchors.contains("搜索框"))
        assertTrue(map.navigation.contains("返回"))
        assertEquals(4, map.elementCount)
        assertTrue(map.summary().contains("锚点"))

        val cmd = AppCommandMap.buildCommandFromScreen("com.demo.shop", "点击提交订单", snap, now = 1010L)
        assertNotNull(cmd)
        assertEquals(AppCommandAction.TAP_TEXT, cmd!!.steps.first().action)
        assertEquals("提交订单", cmd.steps.first().target)
        assertTrue(cmd.deterministic)
        assertTrue(cmd.anchors.contains("提交订单"))
        assertTrue(cmd.render().contains("TAP_TEXT"))

        val inputCmd = AppCommandMap.buildCommandFromScreen("com.demo.shop", "在搜索框输入 天气", snap, now = 1020L)
        assertNotNull(inputCmd)
        assertTrue(inputCmd!!.steps.any { it.action == AppCommandAction.INPUT && it.target == "天气" })
        assertTrue(inputCmd.deterministic)

        assertNull(AppCommandMap.buildCommandFromScreen("com.demo.shop", "点击不存在的按钮XYZ", snap, now = 1030L))
        assertEquals(1, AppCommandMap.screensOf("com.demo.shop").size)
        assertNotNull(AppCommandMap.screenMap("com.demo.shop"))
    }

    @Test
    fun `应用命令地图复用界面结构记忆并转换探索与示教`() {
        val mem = UiStructureMemory(null)
        AppCommandMap.attachMemory(mem)
        val record = AppCommandMap.record(
            packageName = "com.demo.chat",
            goal = "发送消息",
            steps = listOf(AppCommandStep(AppCommandAction.TAP_TEXT, target = "发送")),
            now = 200L
        )
        assertNotNull(record)
        val persisted = mem.recallNavPath("com.demo.chat", "发送消息")
        assertNotNull(persisted)
        AppCommandMap.clearCacheForTest()
        val restored = AppCommandMap.resolve("com.demo.chat", "发送消息")
        assertNotNull(restored)
        assertEquals("发送", restored!!.steps.first().target)
        assertEquals("ui-structure-memory", restored.source)

        val explorerCmd = AppCommandMap.recordExplorer(
            "com.demo.chat", "打开联系人",
            listOf(
                ActionStep(ActionType.TAP_TEXT, target = "通讯录"),
                ActionStep(ActionType.SWIPE, value = "0,-900"),
                ActionStep(ActionType.BACK)
            ),
            now = 300L
        )
        assertNotNull(explorerCmd)
        assertEquals(
            listOf(AppCommandAction.TAP_TEXT, AppCommandAction.SWIPE_UP, AppCommandAction.BACK),
            explorerCmd!!.steps.map { it.action }
        )
        assertTrue(explorerCmd.deterministic)

        val feature = VisualDemonstrationLearner.Feature(
            text = "发送", desc = "发送消息", viewId = "btn_send", className = "Button",
            bounds = VisualDemonstrationLearner.Box(100, 200, 200, 260)
        )
        val demoStep = VisualDemonstrationLearner.DemoStep(
            index = 0,
            kind = VisualDemonstrationLearner.GestureKind.TAP,
            points = listOf(
                VisualDemonstrationLearner.TouchEvent(0, 150f, 230f, 0L),
                VisualDemonstrationLearner.TouchEvent(1, 150f, 230f, 60L)
            ),
            beforeSig = "a", afterSig = "b",
            startFeature = feature, endFeature = feature,
            normalizedStartX = 0.5f, normalizedStartY = 0.5f,
            normalizedEndX = 0.5f, normalizedEndY = 0.5f,
            durationMs = 60L
        )
        val card = VisualDemonstrationLearner.SkillCard(
            name = "发送消息示教", packageName = "com.demo.chat",
            screenWidth = 1080, screenHeight = 1920,
            steps = listOf(demoStep), anchors = listOf("发送"),
            generalized = true, json = "{}"
        )
        val demoCmd = AppCommandMap.fromSkillCard(card, now = 400L)
        assertNotNull(demoCmd)
        assertEquals(AppCommandAction.TAP_TEXT, demoCmd!!.steps.first().action)
        assertEquals("发送", demoCmd.steps.first().target)
        assertTrue(demoCmd.deterministic)
        assertTrue(demoCmd.confidence >= 0.9f)
        assertTrue(AppCommandMap.summary().contains("应用命令地图"))
    }

    @Test
    fun `能力护照签发 导出导入与验签闭环`() {
        val manifest = CapabilityManifests.issueLocal(
            now = 1000L,
            capabilityIds = listOf("tool:1", "tool:26", "tool:50")
        )
        assertEquals(3, manifest.capabilities.size)
        assertTrue(manifest.signature.isNotBlank())
        assertTrue(manifest.bodyHash.isNotBlank())
        assertTrue(manifest.permissions.any { it.contains("tool:26") })
        assertTrue(manifest.constraints.isNotEmpty())
        val v = CapabilityManifests.verify(manifest, now = 1100L)
        assertTrue(v.valid)
        assertTrue(v.hashOk && v.signatureOk)
        assertFalse(v.expired)
        assertTrue(v.summary().contains("验签通过"))

        val text = CapabilityManifests.exportText(manifest)
        assertTrue(text.contains(CapabilityManifests.FORMAT_VERSION))
        val imported = CapabilityManifests.importText(text)
        assertNotNull(imported)
        assertEquals(manifest.manifestId, imported!!.manifestId)
        assertEquals(manifest.signature, imported.signature)
        assertEquals(manifest.capabilities.size, imported.capabilities.size)
        assertTrue(CapabilityManifests.verify(imported, now = 1200L).valid)
        assertTrue(manifest.summary().contains("能力护照"))
    }

    @Test
    fun `能力护照篡改 过期 未知能力与目录变更均可检出`() {
        val manifest = CapabilityManifests.issueLocal(
            now = 1000L, ttlMillis = 500L,
            capabilityIds = listOf("tool:1", "tool:26")
        )
        val expired = CapabilityManifests.verify(manifest, now = 1600L)
        assertFalse(expired.valid)
        assertTrue(expired.expired)
        assertTrue(expired.reasons.any { it.contains("过期") })

        val modified = manifest.copy(name = manifest.name + "已改")
        val tampered = CapabilityManifests.verify(modified, now = 1200L)
        assertFalse(tampered.valid)
        assertFalse(tampered.hashOk)
        assertFalse(tampered.signatureOk)

        val textTampered = CapabilityManifests.exportText(manifest).replace("version=1.0", "version=2.0")
        val importedTampered = CapabilityManifests.importText(textTampered)
        assertNotNull(importedTampered)
        val vTampered: ManifestVerification = CapabilityManifests.verify(importedTampered!!, now = 1200L)
        assertFalse(vTampered.valid)
        assertFalse(vTampered.hashOk)

        val unknownCap = ManifestCapability(
            capabilityId = "tool:999",
            name = "幽灵工具",
            version = "1",
            layer = CapabilityLayer.EXECUTION,
            risk = CapabilityRisk.HIGH,
            approval = ApprovalLevel.CONFIRM,
            descriptorHash = "deadbeef"
        )
        val withUnknown = CapabilityManifests.sign(
            com.shadow.allthings.omni.CapabilityManifest(
                manifestId = "p-unknown", name = "测试", version = "1",
                publisher = "test", source = CapabilitySource.LOCAL, issuedAt = 1000L,
                capabilities = listOf(unknownCap)
            )
        )
        val vUnknown = CapabilityManifests.verify(withUnknown, now = 1100L)
        assertFalse(vUnknown.valid)
        assertTrue(vUnknown.unknownCapabilities.contains("tool:999"))

        val known = ManifestCapability.fromDescriptor(ToolProtocolCatalog.findByCapabilityId("tool:1")!!)
        val changed = known.copy(descriptorHash = "0".repeat(64))
        val withChanged = CapabilityManifests.sign(
            com.shadow.allthings.omni.CapabilityManifest(
                manifestId = "p-changed", name = "测试", version = "1",
                publisher = "test", source = CapabilitySource.LOCAL, issuedAt = 1000L,
                capabilities = listOf(changed)
            )
        )
        val vChanged = CapabilityManifests.verify(withChanged, now = 1100L)
        assertFalse(vChanged.valid)
        assertTrue(vChanged.tamperedCapabilities.contains("tool:1"))
    }

    @Test
    fun `能力护照持久化 落盘后可重新加载并校验`() {
        val dir = Files.createTempDirectory("manifest-test").toFile()
        val file = File(dir, "manifests.dat")
        try {
            CapabilityManifests.attachStorage(file)
            val m1 = CapabilityManifests.issueLocal(now = 1000L, capabilityIds = listOf("tool:1"))
            val m2 = CapabilityManifests.issueLocal(now = 2000L, capabilityIds = listOf("tool:26"))
            assertTrue(CapabilityManifests.save(m1))
            assertTrue(CapabilityManifests.save(m2))
            assertTrue(file.isFile)
            val stats = CapabilityManifests.stats(now = 2500L)
            assertEquals(2, stats.stored)
            assertEquals(2, stats.valid)
            assertEquals(0, stats.expired)

            CapabilityManifests.detachStorageForTest()
            CapabilityManifests.attachStorage(file)
            assertEquals(2, CapabilityManifests.storedCount())
            val loaded = CapabilityManifests.load(m1.manifestId)
            assertNotNull(loaded)
            assertTrue(CapabilityManifests.verify(loaded!!, now = 2500L).valid)

            val passport = CapabilityManifests.ensureLocalPassport(now = 2600L)
            assertTrue(CapabilityManifests.verify(passport, now = 2600L).valid)
            assertTrue(CapabilityManifests.stats(now = 2600L).valid >= 3)
            assertTrue(CapabilityManifests.summary(now = 2600L).contains("能力护照"))
        } finally {
            CapabilityManifests.resetForTest()
            file.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun `生命内核接入路由计划并进入上下文与引用`() {
        val kernel = DoctorLifeKernel(
            routeEnvironmentProvider = {
                RouteEnvironment(
                    structuredReady = true, terminalReady = false,
                    a11yReady = true, visionReady = true, exploreAllowed = true
                )
            }
        )
        val turn = kernel.begin("点击发送", source = "test", now = 5000L)
        assertNotNull(turn.route)
        assertEquals(RouteChannel.ACCESSIBILITY, turn.route!!.primary.channel)
        assertTrue(turn.context.sections.any { it.name == "路由计划" })
        assertTrue(
            turn.context.citations.any { it.sectionName == "路由计划" && it.evidenceId == "ctx:route" }
        )
        assertTrue(turn.summary().contains("路由=无障碍"))
        assertTrue(turn.summary().contains("生命内核回合"))

        val structuredTurn = kernel.begin("查一下知识库：闪退排障", source = "test", now = 5100L)
        assertEquals(RouteChannel.STRUCTURED_COMMAND, structuredTurn.route?.primary?.channel)
        assertTrue(structuredTurn.context.text.contains("路由="))

        kernel.finish(turn, "完成", ok = true, now = 5200L)
        kernel.finish(structuredTurn, "完成", ok = true, now = 5300L)
        kernel.discourse.reset()
    }

    @Test
    fun `全器官快照汇总能力发现 应用命令地图与能力护照`() {
        CapabilityDiscovery.registerEntries(
            listOf(DiscoveryEntry(id = "cap:test", name = "测试能力", kind = DiscoveryKind.CAPABILITY))
        )
        val elements = listOf(
            UiElement("按钮", "btn", "id/btn", "Button", true, false, false, true, 0, 0, 10, 10, 1)
        )
        val snap = ScreenSnapshot("com.demo.ui", elements, ScreenFingerprint.of("com.demo.ui", elements))
        AppCommandMap.rememberScreen(snap, "首页", now = 100L)
        AppCommandMap.buildCommandFromScreen("com.demo.ui", "打开设置", snap, now = 110L, persist = false)
        val passport = CapabilityManifests.issueLocal(now = 1000L, capabilityIds = listOf("tool:1"))
        CapabilityManifests.save(passport)

        val state = OmniOrganism.snapshot()
        assertTrue(state.discoveryEntries >= 90)
        assertEquals(1, state.appScreenMaps)
        assertEquals(1, state.appCommands)
        assertEquals(1, state.manifestPassports)
        assertEquals(1, state.manifestValid)
        assertTrue(state.summary().contains("能力发现"))
        assertTrue(state.summary().contains("应用命令地图"))
        assertTrue(state.summary().contains("能力护照"))
    }
}
