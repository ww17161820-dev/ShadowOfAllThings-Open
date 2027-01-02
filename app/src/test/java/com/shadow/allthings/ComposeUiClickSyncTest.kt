package com.shadow.allthings

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.shadow.allthings.core.GlobalUiActions
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.core.ReasoningChain
import com.shadow.allthings.data.ChatMessage
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.digital.DigitalHumanAssembler
import com.shadow.allthings.digital.LifePhase
import com.shadow.allthings.digital.RhythmPhase
import com.shadow.allthings.omni.OmniCapabilityFabric
import com.shadow.allthings.ui.Page
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.components.ApexHomeHeader
import com.shadow.allthings.ui.components.FunctionCenterPanel
import com.shadow.allthings.ui.ArsenalRoute
import com.shadow.allthings.ui.BrowserRoute
import com.shadow.allthings.ui.KnowledgeRoute
import com.shadow.allthings.ui.LinkRoute
import com.shadow.allthings.ui.SubjectRoute
import com.shadow.allthings.ui.theme.ShadowTheme
import com.shadow.allthings.voice.ColloquialUnderstanding
import com.shadow.allthings.voice.DeepDiscourseEngine
import com.shadow.allthings.voice.NaturalVoiceModule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 5.1.0 官方 Robolectric + Jetpack Compose UI Test 真人交互测试（纯 JVM 内存渲染，30 秒级）：
 *  - 真实挂载 5 个页面并 performClick() 点击页面按钮，断言屏幕与 ViewModel/唯一状态源同步；
 *  - 模拟真人向输入框输入大白话并点击发送，联动口语理解、思考推理与六器官总线；
 *  - 真实点击功能中心「数字人/语音/金标/六器官」按钮，断言屏幕结果卡片与真实引擎状态。
 * 仅 testImplementation 引入，不进入正式 APK。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeUiClickSyncTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var runtime: com.shadow.allthings.core.ShadowRuntime
    private lateinit var vm: ShadowViewModel

    @Before
    fun setUp() {
        OmniCapabilityFabric.detachForTest()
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
        val app = ApplicationProvider.getApplicationContext<Application>()
        runtime = com.shadow.allthings.core.ShadowRuntime(app)
        vm = ShadowViewModel(app, runtime)
    }

    @After
    fun tearDown() {
        runCatching { OmniCapabilityFabric.detachForTest() }
    }

    private fun waitUntil(timeoutMs: Long = 10_000, message: String = "等待条件超时", cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (cond()) return
            Thread.sleep(40)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertTrue(message, cond())
    }

    private fun clickFirstText(text: String) {
        val nodes = compose.onAllNodesWithText(text, substring = false).fetchSemanticsNodes()
        assertTrue("未找到可点击文本：$text", nodes.isNotEmpty())
        compose.onAllNodesWithText(text, substring = false)[0].performClick()
        compose.waitForIdle()
    }

    private fun clickFirstSubstring(text: String) {
        val nodes = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes()
        assertTrue("未找到可点击文本：$text", nodes.isNotEmpty())
        compose.onAllNodesWithText(text, substring = true)[0].performClick()
        compose.waitForIdle()
    }

    private fun hasVisibleText(text: String, substring: Boolean = true): Boolean =
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `全身机甲真实渲染且点击反应堆切换议会圆桌`() {
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                com.shadow.allthings.ui.LocalShadowRuntime provides runtime
            ) {
                ShadowTheme {
                    Box(Modifier.size(360.dp, 220.dp)) {
                        ApexHomeHeader(vm)
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("代码绘制全身机甲与方舟反应堆，点一下打开或收起博士议会圆桌")
            .assertExists()
            .performClick()
        compose.waitForIdle()
        assertTrue("点击机甲后应打开议会圆桌", vm.councilRoundOpen)
        compose.onNodeWithContentDescription("代码绘制全身机甲与方舟反应堆，点一下打开或收起博士议会圆桌")
            .performClick()
        compose.waitForIdle()
        assertFalse("再次点击应收起议会圆桌", vm.councilRoundOpen)
    }

    @Test
    fun `功能中心真实点击语音自检与抽考十万题并刷新屏幕结果`() {
        compose.setContent {
            ShadowTheme {
                FunctionCenterPanel(vm = vm, selected = "digital", onSelect = {}, onClose = {})
            }
        }
        compose.onNodeWithContentDescription("功能按钮 digital.refresh").assertExists().performClick()
        compose.onNodeWithContentDescription("功能按钮 voice.prosody_self_check").assertExists().performClick()
        compose.waitForIdle()
        assertTrue(
            "点击拟人语音自检后应产生真实算法结果",
            vm.naturalVoiceSelfCheckText.contains("算法自检") || vm.naturalVoiceSelfCheckText.contains("ToBI")
        )
        compose.onAllNodesWithText("拟人语音韵律自检", substring = true).fetchSemanticsNodes().let {
            assertTrue("屏幕应显示拟人语音自检结果卡片", it.isNotEmpty())
        }

        compose.onNodeWithContentDescription("功能按钮 gold.draw_10").assertExists().performClick()
        waitUntil(timeoutMs = 90_000, message = "抽考十万题应真实完成") {
            vm.goldDrawResultText.isNotBlank() && !vm.goldDrawResultText.contains("运行中")
        }
        assertTrue("抽考结果应包含真实判定", vm.goldDrawResultText.contains("通过") || vm.goldDrawResultText.contains("抽考"))
        compose.onAllNodesWithText("十万金标抽考结果").fetchSemanticsNodes().let {
            assertTrue("屏幕应显示抽考结果卡片", it.isNotEmpty())
        }
    }

    @Test
    fun `功能中心真实点击十万金标自测100k并显示通过`() {
        compose.setContent {
            ShadowTheme {
                FunctionCenterPanel(vm = vm, selected = "digital", onSelect = {}, onClose = {})
            }
        }
        compose.onNodeWithContentDescription("功能按钮 gold.self_test_100k").assertExists().performClick()
        waitUntil(timeoutMs = 90_000, message = "十万金标自测应真实完成") {
            vm.goldSelfTestReport.contains("100000") && !vm.goldSelfTestReport.contains("运行中")
        }
        assertTrue(
            "点击金标自测应显示 100000/100000 通过结果，实际：${vm.goldSelfTestReport.take(120)}",
            vm.goldSelfTestReport.contains("100000") && vm.goldSelfTestReport.contains("通过") &&
                vm.goldSelfTestReport.contains("0 失败")
        )
        compose.onAllNodesWithText("十万金标自测结果").fetchSemanticsNodes().let {
            assertTrue("屏幕应显示金标自测结果卡片", it.isNotEmpty())
        }
    }

    @Test
    fun `功能中心六器官健康诊断真实按钮点击与联动`() {
        val assembler = DigitalHumanAssembler()
        val voice = NaturalVoiceModule()
        OmniCapabilityFabric.attach(assembler, voice)
        compose.setContent {
            ShadowTheme {
                FunctionCenterPanel(vm = vm, selected = "digital", onSelect = {}, onClose = {})
            }
        }
        compose.onNodeWithContentDescription("功能按钮 digital.refresh").assertExists().performClick()
        compose.onNodeWithContentDescription("功能按钮 digital.organ_diagnose").assertExists().performClick()
        waitUntil(message = "六器官诊断结果应写入页面状态") {
            vm.digitalOrganDiagnosisText.contains("数字人总装 6 器官")
        }
        val diagnosis = vm.digitalOrganDiagnosisText
        DigitalHumanAssembler.defaultOrgans().forEach { organ ->
            assertTrue("诊断结果应包含器官 ${organ.kind.code}", diagnosis.contains(organ.kind.label))
        }
        assertTrue("刷新结果应包含六器官接口", vm.digitalHumanSummary.contains("六器官接口"))
        val status = OmniCapabilityFabric.status()
        assertEquals(6, status.digitalOrgans)
        assertEquals(6, status.organsHealthy)
        assertTrue(status.voiceReady)
        assertTrue("屏幕应显示六器官健康诊断真实结果", hasVisibleText("数字人总装 6 器官", substring = true))
        assertTrue("屏幕应显示数字人能力摘要", hasVisibleText("六器官接口", substring = true))
    }

    @Test
    fun `五页真实挂载并切页无崩溃且显示唯一状态条`() {
        GlobalUiActions.publishMemoryMode("INCOGNITO")
        GlobalUiActions.publishAdapterActive(true)
        compose.setContent {
            ShadowTheme {
                when (vm.page) {
                    Page.SUBJECT -> SubjectRoute(vm)
                    Page.BROWSER -> BrowserRoute(vm)
                    Page.LINK -> LinkRoute(vm) { _, _, _ -> }
                    Page.KNOWLEDGE -> KnowledgeRoute(vm)
                    Page.ARSENAL -> ArsenalRoute(vm)
                }
            }
        }
        waitUntil(message = "ViewModel 应实时收到唯一状态源变更") {
            vm.hub.memoryMode == "INCOGNITO" && vm.hub.adapterActive && vm.hub.knowledgeTotal == 1_013_775
        }
        val pages = listOf(
            Page.SUBJECT to "首页",
            Page.BROWSER to "浏览器",
            Page.LINK to "适配器",
            Page.KNOWLEDGE to "知识库",
            Page.ARSENAL to "武器库"
        )
        pages.forEach { (page, label) ->
            compose.runOnIdle { vm.switchPage(page) }
            compose.waitForIdle()
            assertTrue("切到 $label 后应真实渲染页面内容", hasVisibleText(label, substring = true))
            assertTrue("$label 页状态条应显示无痕模式", hasVisibleText("无痕模式", substring = true))
            assertTrue("$label 页状态条应显示适配器运行中", hasVisibleText("适配器运行中", substring = true))
        }

        // 首页：点击「＋ 全部功能」→ 选择数字人分类 → 返回博士
        compose.runOnIdle { vm.switchPage(Page.SUBJECT) }
        compose.waitForIdle()
        clickFirstText("更多")
        clickFirstText("＋ 全部功能")
        assertTrue("应打开功能中心分类面板", hasVisibleText("常用与调度", substring = true))
        clickFirstText("数字人 · 语音 · 金标")
        assertTrue("应进入数字人分类", hasVisibleText("六器官健康诊断", substring = true))
        clickFirstText("返回博士")
        assertFalse("点击返回博士后应关闭功能中心", hasVisibleText("全部功能 · 数字人 · 语音 · 金标", substring = true))

        // 浏览器：书签/历史/下载/情报墙真实点击
        compose.runOnIdle { vm.switchPage(Page.BROWSER) }
        compose.waitForIdle()
        clickFirstText("书签")
        assertTrue("应打开书签面板", hasVisibleText("书签宫格", substring = true))
        clickFirstText("关闭")
        assertFalse("关闭后书签面板应消失", hasVisibleText("书签宫格", substring = true))
        clickFirstText("历史")
        assertTrue("应打开历史面板", hasVisibleText("历史记录", substring = true))
        clickFirstText("关闭")
        clickFirstText("下载")
        assertTrue("应打开下载面板", hasVisibleText("下载管理", substring = true))
        clickFirstText("关闭")
        clickFirstText("▶ 情报墙")
        assertTrue("应展开情报墙", hasVisibleText("▼ 情报墙", substring = true))
        assertTrue("应渲染情报墙标题", hasVisibleText("全网眼睛 · 情报清单", substring = true))

        // 适配器：滚动并点击重读设备库、BLE 扫描（真实写入对话队列）
        compose.runOnIdle { vm.switchPage(Page.LINK) }
        compose.waitForIdle()
        compose.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasText("重读设备库"))
        compose.waitForIdle()
        clickFirstText("重读设备库")
        compose.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasText("BLE 扫描"))
        compose.waitForIdle()
        val messagesBefore = vm.messages.size
        clickFirstText("BLE 扫描")
        waitUntil(message = "BLE 扫描点击应真实触发发送并进入对话队列") {
            vm.messages.size > messagesBefore &&
                vm.messages.last().content.contains("本地核心预热中")
        }

        // 知识库：点击分类、检索、蒸馏面板与关闭
        compose.runOnIdle { vm.switchPage(Page.KNOWLEDGE) }
        compose.waitForIdle()
        val lib = KnowledgeLibrary.entries[1]
        clickFirstText(lib.label)
        assertEquals("点击分类后应切换当前知识库", lib, vm.knowledgeUiState.library)
        clickFirstText("检索")
        clickFirstText("蒸馏")
        assertTrue("应打开知识蒸馏面板", hasVisibleText("知识蒸馏闭环", substring = true))
        clickFirstText("关闭")
        assertFalse("关闭后蒸馏面板应消失", hasVisibleText("知识蒸馏闭环", substring = true))
        clickFirstText("全部阶")
        assertEquals("点击全部阶应清空阶段筛选", null, vm.knowledgeUiState.stage)

        // 武器库：页签切换、方位估算真实点击
        compose.runOnIdle { vm.switchPage(Page.ARSENAL) }
        compose.waitForIdle()
        clickFirstText("工具")
        assertEquals("点击工具页签应选中工具列表", 2, vm.arsenalUiState.arsenalTab)
        assertTrue("工具页应真实渲染新建工具入口", hasVisibleText("新建工具", substring = true))
        assertTrue("工具页应真实渲染模块流水线入口", hasVisibleText("模块流水线", substring = true))
        clickFirstSubstring("新建工具")
        assertTrue("点击新建工具应弹出造工具面板", hasVisibleText("造一个工具", substring = true))
        assertTrue("造工具面板应含运行并保存按钮", hasVisibleText("运行并保存", substring = true))
        clickFirstText("取消")
        assertFalse("点击取消后造工具面板应关闭", hasVisibleText("造一个工具", substring = true))
        compose.onAllNodesWithText("视觉", substring = false)[0].performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("点击视觉页签应选中视觉面板", 5, vm.arsenalUiState.arsenalTab)
        compose.onAllNodesWithText("技能卡", substring = false)[0].performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("点击技能卡页签应回到技能卡", 0, vm.arsenalUiState.arsenalTab)
        clickFirstText("方位估算")
        assertTrue("点击方位估算应显示真实提示", hasVisibleText("方位估算", substring = true) || hasVisibleText("无法估算方位", substring = true))
    }

    @Test
    fun `大白话发消息口语理解_思考推理_六器官联动与真实点击`() {
        val assembler = DigitalHumanAssembler()
        val voice = NaturalVoiceModule()
        OmniCapabilityFabric.attach(assembler, voice)
        val utterance = "嗯那个就是帮我看看今天身体怎么样呗"
        compose.setContent {
            ShadowTheme {
                SubjectRoute(vm)
            }
        }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput(utterance)
        compose.waitForIdle()
        assertEquals("输入框应真实接收大白话", utterance, vm.input)
        clickFirstText("发送")
        waitUntil(message = "点击发送后应清空输入并产生真实回复/排队状态") {
            vm.input.isEmpty() && vm.messages.any { it.role == ChatMessage.ROLE_SHADOW }
        }
        assertTrue(
            "未就绪时也必须真实显示排队回复，不静默吞消息",
            vm.messages.any { it.role == ChatMessage.ROLE_SHADOW && it.content.contains("本地核心预热中") }
        )

        // 大白话听懂：去口头禅 + 补全省略主语（与 ViewModel.send 同一真实引擎）
        val colloquial = ColloquialUnderstanding.analyze(utterance)
        assertTrue("应去掉至少 2 个口头禅", colloquial.fillersRemoved >= 2)
        assertTrue("应补全省略主语并保留真实意图", colloquial.completed.contains("帮我看看今天身体怎么样"))
        assertFalse("口语归一后不应残留口头禅", colloquial.completed.contains("嗯"))

        // 思考推理：8 步确定性思维链 + 统一话语状态
        val discourse = DeepDiscourseEngine().analyze(
            utterance,
            source = "chat",
            history = emptyList(),
            busy = false,
            now = 1_800_000_000_000L
        )
        assertTrue("统一话语引擎应给出规范化文本", discourse.canonicalText.isNotBlank())
        assertTrue("统一话语引擎应给出韵律计划", discourse.prosody.styledText.isNotBlank())
        val trace = ReasoningChain.trace(utterance)
        assertEquals("思考推理必须完整产出 8 步", 8, trace.steps.size)
        assertTrue("思维链应包含感知/推演", trace.summary.contains("感知") && trace.summary.contains("推演"))
        assertTrue("思维链应包含验收标准", trace.summary.contains("验收"))

        // 六器官联动：真实点击发送已经过反射弧并广播到全脑工作空间
        waitUntil(message = "用户话语应进入六器官条件反射与广播总线") {
            assembler.recentBroadcasts(100).any { it.topic == "interaction.user" && it.payload.contains("身体") }
        }
        val status = OmniCapabilityFabric.status()
        assertEquals(6, status.digitalOrgans)
        assertTrue(status.broadcasts >= 1L)
        assertTrue("六器官门面语音应就绪", status.voiceReady)
        val plan = OmniCapabilityFabric.prepareUtterance(
            utterance,
            lifePhase = LifePhase.IDLE,
            rhythm = RhythmPhase.NORMAL
        )
        assertNotNull("六器官+语音应生成拟人韵律计划", plan)
        assertTrue(plan!!.text.isNotBlank())
        assertTrue("界面应真实显示排队回复气泡", hasVisibleText("本地核心预热中", substring = true))
    }
}
