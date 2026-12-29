package com.shadow.allthings

import com.shadow.allthings.assistant.HubOrgans
import com.shadow.allthings.assistant.OmniAssistantHub
import com.shadow.allthings.automation.ScreenFingerprint
import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.automation.UnknownUiNavigator
import com.shadow.allthings.core.SemanticRouter
import com.shadow.allthings.lab.OmniDisciplineLab
import com.shadow.allthings.memory.UiStructureMemory
import com.shadow.allthings.vision.HandEyeLoop
import com.shadow.allthings.voice.EmotionalVoiceEngine
import com.shadow.allthings.voice.BargeInDetector
import com.shadow.allthings.voice.VoiceDuplex
import com.shadow.allthings.voice.VoiceScene
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.16.6-ultra 三大短板抹平：语义泛化路由 / 陌生界面探索 / 150ms 全双工与韵律。 */
class Ultra1166Test {

    // ---------------- 1. 语义泛化路由 ----------------

    @Test
    fun `口语不含标准关键词也能语义路由到对应学科`() {
        assertEquals("math_symbolic", OmniDisciplineLab.route("帮我算一下这条曲线切线的斜率")?.id)
        assertEquals("law_contract", OmniDisciplineLab.route("房东说不退押金合法吗")?.id)
        assertEquals("medical_health", OmniDisciplineLab.route("去医院开的药能不能一起吃")?.id)
        assertEquals("db_sql_diag", OmniDisciplineLab.route("这张数据表查起来特别慢怎么提速")?.id)
        assertNull(OmniDisciplineLab.route("你好"))
    }

    @Test
    fun `字符Ngram相似度与同义词扩展可量化`() {
        val a = SemanticRouter.ngramSimilarity("微积分求导", "微积分求导数")
        val b = SemanticRouter.ngramSimilarity("微积分求导", "合同违约金")
        assertTrue(a > 0.5)
        assertTrue(a > b)
        val expanded = SemanticRouter.expandTerms("切线斜率")
        assertTrue(expanded.contains("导数") && expanded.contains("微积分"))
    }

    @Test
    fun `多轮上下文指代自动补全`() {
        val prev = "求导数 x^3 在 x=2 的导数值"
        val q = "再算一个 x=3 的例子"
        assertTrue(SemanticRouter.needsContext(q))
        val completed = SemanticRouter.complete(q, listOf(prev))
        // 2.1.1 P1-7：本轮新参数 x=3 必须覆盖上一轮的 x=2
        assertTrue(completed.contains("求导数 x^3"))
        assertTrue(completed.contains("x=3"))
        assertFalse(completed.contains("x=2"))
        assertEquals("math_symbolic", OmniDisciplineLab.route(q, listOf(prev))?.id)
        assertNull(OmniDisciplineLab.route(q))
    }

    @Test
    fun `低置信度联网才触发四阶求知`() {
        val high = OmniDisciplineLab.routeDetailed("求导数 x^3 在 x=2 的导数值")
        assertTrue(high.confidence >= SemanticRouter.HIGH_CONFIDENCE)
        assertFalse(SemanticRouter.shouldEscalate(high.confidence, true, true))
        assertTrue(SemanticRouter.shouldEscalate(0.40, online = true, questionLike = true))
        assertFalse(SemanticRouter.shouldEscalate(0.40, online = false, questionLike = true))
        assertFalse(SemanticRouter.shouldEscalate(0.40, online = true, questionLike = false))
        val semantic = OmniDisciplineLab.routeDetailed("房东说不退押金合法吗")
        assertTrue(semantic.confidence >= SemanticRouter.MIN_ROUTE)
        assertTrue(semantic.source.contains("semantic"))
    }

    // ---------------- 2. 陌生界面自主探索导航器 ----------------

    private class FakeOrgans : HubOrgans {
        val pages = ArrayList<String>()
        override fun gotoPage(key: String): String? { pages.add(key); return "已切到「$key」页。" }
        override fun runTool(id: Int): String? = null
        override fun selfCheck(): String = "自检完成。"
        override fun cleanUp(): String = "已清理。"
        override fun vitals(): String = "电量 88%。"
        override fun captureScreen(): String = "已截屏。"
        override fun runSkillCard(goal: String): String? = null
        override fun runExplore(goal: String): String? = null
        override fun lookupKnowledge(query: String): String? = null
    }

    @Test
    fun `助手中枢语义器官路由接受口语`() {
        OmniAssistantHub.cancel()
        val organs = FakeOrgans()
        OmniAssistantHub.organs = organs
        val first = OmniAssistantHub.submit("帮我上上网")
        assertEquals(OmniAssistantHub.Level.ORGAN, first.level)
        val second = OmniAssistantHub.submit("我想连一下家里的智能灯泡")
        assertEquals(OmniAssistantHub.Level.ORGAN, second.level)
        assertEquals(listOf("browser", "link"), organs.pages)
        OmniAssistantHub.organs = null
        OmniAssistantHub.cancel()
    }

    private fun element(
        text: String, desc: String, viewId: String, left: Int, top: Int, right: Int, bottom: Int
    ) = UiElement(text, desc, viewId, "Button", true, false, false, true, left, top, right, bottom, 3)

    private fun snapshot(pkg: String, els: List<UiElement>) =
        ScreenSnapshot(pkg, els, ScreenFingerprint.of(pkg, els))

    @Test
    fun `未知界面排序结合语义图标布局并屏蔽高危按钮`() {
        val search = element("", "", "iv_search", 900, 80, 1020, 180)
        val pay = element("立即支付", "", "btn_pay", 300, 2050, 780, 2200)
        val next = element("下一步", "", "btn_next", 300, 1200, 780, 1350)
        val snap = snapshot("com.unknown.shop", listOf(pay, next, search))
        val ranked = UnknownUiNavigator.rank(snap, "搜索", width = 1080, height = 2400)
        assertTrue(ranked.isNotEmpty())
        assertEquals("搜索", ranked.first().label)
        assertTrue(ranked.none { it.label.contains("支付") })
        assertTrue(ranked.first().score > ranked.last().score)
    }

    @Test
    fun `陌生界面多步探索成功并沉淀路径`() = runBlocking {
        val search = element("", "", "iv_search", 900, 80, 1020, 180)
        val initial = snapshot("com.unknown.shop", listOf(search))
        val goalScreen = snapshot("com.unknown.shop", listOf(
            element("商品列表", "", "tv_title", 200, 200, 900, 300)
        ))
        var current = initial
        var learnedPkg = ""
        var learnedActions: List<String> = emptyList()
        var taps = 0
        val result = UnknownUiNavigator.run(
            goal = "打开商品列表",
            maxSteps = 4,
            maxPaths = 1,
            snapshot = { current },
            tap = { taps++; current = goalScreen; true },
            back = { false },
            idle = {},
            onLearned = { pkg, actions -> learnedPkg = pkg; learnedActions = actions }
        )
        assertTrue(result.success)
        assertTrue(result.learned)
        assertEquals(1, taps)
        assertEquals("com.unknown.shop", learnedPkg)
        assertEquals(listOf("搜索"), learnedActions)
        val candidate = UnknownUiNavigator.rank(initial, "搜索").first()
        val target = HandEyeLoop.unknownTarget(candidate)
        assertEquals(960, target.x)
        assertEquals(130, target.y)
    }

    @Test
    fun `陌生界面点错自动返回换路且不假成功`() = runBlocking {
        val bad = element("广告甲", "", "btn_ad", 100, 1000, 400, 1100)
        val initial = snapshot("com.unknown.app", listOf(bad))
        var backCalls = 0
        val result = UnknownUiNavigator.run(
            goal = "打开商品列表",
            maxSteps = 2,
            maxPaths = 2,
            maxDeadTaps = 1,
            snapshot = { initial },
            tap = { false },
            back = { backCalls++; true },
            idle = {}
        )
        assertFalse(result.success)
        assertTrue(backCalls >= 2)
        assertEquals(2, result.pathsTried)
    }

    @Test
    fun `探索路径可永久沉淀并召回`() {
        val mem = UiStructureMemory(null)
        assertTrue(mem.rememberNavPath("com.demo.app", "打开设置", listOf("我的", "设置")))
        assertEquals(listOf("我的", "设置"), mem.recallNavPath("com.demo.app", "打开设置"))
        val target = HandEyeLoop.unknownTarget(
            UnknownUiNavigator.Candidate(
                element("下一步", "", "btn_next", 300, 1200, 780, 1350),
                0.9, "下一步", null, "test"
            ),
            attempt = 3
        )
        assertTrue(kotlin.math.abs(target.x - 540) <= 12)
        assertTrue(kotlin.math.abs(target.y - 1275) <= 12)
    }

    // ---------------- 3. 150ms 全双工打断与拟人韵律 ----------------

    @Test
    fun `人声开口150毫秒内确认打断`() {
        val frames = List(8) { 120.0 } + List(4) { 1600.0 }
        val r = VoiceDuplex.detect(frames)
        assertTrue(r.triggered)
        assertEquals(80L, r.onsetMs)
        assertTrue(VoiceDuplex.isWithinTarget(r.onsetMs))
        val quiet = VoiceDuplex.detect(List(12) { 300.0 })
        assertFalse(quiet.triggered)
        val detector = BargeInDetector()
        assertFalse(detector.feed(1300.0))
        assertFalse(detector.feed(1300.0))
        assertFalse(detector.feed(1300.0))
        assertTrue(detector.feed(1300.0))
        assertEquals(80L, detector.onsetLatencyMs())
        assertTrue(VoiceDuplex.isWithinTarget(detector.onsetLatencyMs()))
    }

    @Test
    fun `长句自动注入自然换气与场景韵律`() {
        val long = "请解释量子纠缠的原理以及它在现代通信和量子计算中的具体应用场景并且说明为什么观察会改变结果"
        val prosody = EmotionalVoiceEngine.applyProsody(long, VoiceScene.LECTURE)
        assertTrue(prosody.breathCount > 0)
        assertTrue(prosody.text.contains("，"))
        assertTrue(prosody.note.contains("换气"))
        assertTrue(prosody.pausesMs.isNotEmpty())
        val plan = EmotionalVoiceEngine.plan(long, VoiceScene.LECTURE)
        assertTrue(plan.breathCount > 0)
        assertTrue(plan.styleNote.contains("换气"))
        val alert = EmotionalVoiceEngine.plan("电池过热", VoiceScene.ALERT)
        assertTrue(alert.breathCount == 0)
        assertTrue(alert.rate > plan.rate)
    }
}
