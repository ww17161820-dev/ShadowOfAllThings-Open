package com.shadow.allthings

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.world.owm.CompetenceOutcome
import com.shadow.allthings.world.owm.OwmCompetenceMap
import com.shadow.allthings.world.owm.OwmConfidence
import com.shadow.allthings.world.owm.OwmPrototypeStore
import com.shadow.allthings.world.owm.OwmReflectionStore
import com.shadow.allthings.world.owm.OwmStateTable
import com.shadow.allthings.world.owm.OwmWorkingMemory
import com.shadow.allthings.world.owm.OwmWorldBrain
import com.shadow.allthings.world.owm.UiPrimitiveLexicon
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 世界大脑 L7 守卫（对照 Soar 工作记忆 / 僵局报告）：
 *  · 工作记忆：容量 7 项、越碰越牢、久不用衰减掉出、目标不被淘汰；
 *  · 回忆：刚在这类界面做成功过的动作可以马上再用，失败的不算；
 *  · 能力地图：哪类界面会、哪类不会，如实记账；知识换版清零重记；
 *  · 接线：这些都不是摆设——观察/决策/落盘/生命舱都要真的用上。
 */
class OwmMetaCognitionTest {

    private fun el(
        text: String = "",
        viewId: String = "",
        top: Int = 0,
        cls: String = "android.widget.Button"
    ): UiElement = UiElement(
        text = text, desc = "", viewId = viewId, className = cls,
        clickable = true, editable = false, focused = false, enabled = true,
        left = 0, top = top, right = 100, bottom = top + 40, depth = 0
    )

    private fun snap(pkg: String, fp: String, vararg elements: UiElement): ScreenSnapshot =
        ScreenSnapshot(pkg, elements.toList(), fp)

    private fun brain(dir: File? = null, autoSaveEvery: Int = 12): OwmWorldBrain {
        val d = dir?.also { it.mkdirs() }
        return OwmWorldBrain(
            UiPrimitiveLexicon(d?.let { File(it, "lexicon.json") }),
            OwmStateTable(d?.let { File(it, "state_table.json") }),
            OwmConfidence(d?.let { File(it, "confidence.json") }),
            reflection = OwmReflectionStore(d?.let { File(it, "reflections.json") }),
            autoSaveEvery = autoSaveEvery,
            prototypes = OwmPrototypeStore(d?.let { File(it, "prototypes.json") }),
            competence = OwmCompetenceMap(d?.let { File(it, "competence.json") })
        )
    }

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir"))
        while (!File(dir, "settings.gradle.kts").isFile) {
            dir = dir.parentFile ?: return File(".")
        }
        return dir
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private val settingsA = snap(
        "com.demo", "fp-a1",
        el(text = "设置", viewId = "com.demo:id/settings", top = 10),
        el(text = "搜索", viewId = "com.demo:id/search", top = 20)
    )
    private val settingsC = snap(
        "com.demo", "fp-c1",
        el(text = "设置", viewId = "com.demo:id/pref", top = 10),
        el(text = "搜索", viewId = "com.demo:id/query", top = 20)
    )
    private val confirmPage = snap(
        "com.demo", "fp-tx",
        el(text = "确认", viewId = "com.demo:id/ok", top = 10)
    )

    private val tap = "tap_text:设置"
    private val t0 = 1_700_000_000_000L

    // ===== 工作记忆 =====

    @Test
    fun `工作记忆_容量七项_满了淘汰最淡的_目标不被淘汰`() {
        val wm = OwmWorkingMemory()
        wm.setGoal("打开设置", t0)
        for (i in 1..10) wm.push(OwmWorkingMemory.KIND_ACTION, "act_$i|cls$i", "✓ act_$i", t0 + i)
        assertEquals("容量封顶 7 项", OwmWorkingMemory.CAPACITY, wm.size())
        assertNotNull("目标不能被淘汰", wm.goal())
        assertNull("最淡的旧动作应被淘汰", wm.get(OwmWorkingMemory.KIND_ACTION, "act_1|cls1"))
        assertNotNull("刚放进去的还在", wm.get(OwmWorkingMemory.KIND_ACTION, "act_10|cls10"))
    }

    @Test
    fun `工作记忆_反复触碰更强_久不用衰减掉出`() {
        val wm = OwmWorkingMemory(tauMs = 1_000L)
        wm.push(OwmWorkingMemory.KIND_ACTION, "a|x", "✓ a", t0)
        wm.push(OwmWorkingMemory.KIND_ACTION, "a|x", "✓ a", t0)
        val item = wm.get(OwmWorkingMemory.KIND_ACTION, "a|x")!!
        assertEquals("碰两次强度累积", 2.0, item.strength, 1e-9)
        assertTrue(wm.activation(item, t0) > 1.5)
        assertTrue("三倍时间常数后激活低于 0.1", wm.activation(item, t0 + 3_000) < 0.1)
        assertTrue("四倍时间常数后激活低于 0.05 阈值", wm.activation(item, t0 + 4_000) < 0.05)
        assertEquals("太淡的会被 prune 掉", 1, wm.prune(t0 + 4_000))
        assertEquals(0, wm.size())
    }

    @Test
    fun `工作记忆_记住目标与最近动作_上下文一句话可读`() {
        val wm = OwmWorkingMemory()
        wm.setGoal("打开设置里的网络", t0)
        wm.push(OwmWorkingMemory.KIND_SCREEN, "com.demo|search+settings", "search+settings", t0)
        wm.push(OwmWorkingMemory.KIND_ACTION, "$tap|search+settings", OwmWorkingMemory.OK_MARK + tap, t0 + 1)
        wm.push(OwmWorkingMemory.KIND_ACTION, "tap_x|other", OwmWorkingMemory.FAIL_MARK + "tap_x", t0 + 2)
        val ctx = wm.contextText(t0 + 3)
        assertTrue(ctx.contains("目标：打开设置里的网络"))
        assertTrue(ctx.contains("当前：search+settings"))
        assertTrue(ctx.contains("最近："))
        assertTrue(ctx.contains("✓"))
        assertTrue(ctx.contains("✗"))
    }

    @Test
    fun `工作记忆_只回忆成功动作_失败的动作不算`() {
        val wm = OwmWorkingMemory()
        wm.push(OwmWorkingMemory.KIND_ACTION, "tap_bad|cls", OwmWorkingMemory.FAIL_MARK + "tap_bad", t0)
        assertNull("失败的动作不能当回忆", wm.recentSuccess("cls", t0 + 1))
        wm.push(OwmWorkingMemory.KIND_ACTION, "tap_ok|cls", OwmWorkingMemory.OK_MARK + "tap_ok", t0 + 2)
        assertEquals("tap_ok", wm.recentSuccess("cls", t0 + 3))
        assertTrue("太淡了就不算记得", wm.recentSuccess("cls", t0 + 10 * 60 * 1000) == null)
        assertTrue(wm.lastFailed("cls", "tap_bad", t0 + 3))
    }

    // ===== 能力地图 =====

    @Test
    fun `能力地图_成败与弃权如实判定会不会`() {
        val map = OwmCompetenceMap()
        map.observe("com.demo", "clsA", CompetenceOutcome.SUCCESS, t0)
        assertEquals("只成一次还在学", "在学", map.level("com.demo", "clsA"))
        map.observe("com.demo", "clsA", CompetenceOutcome.SUCCESS, t0 + 1)
        assertEquals("成两次才算会", "会", map.level("com.demo", "clsA"))

        map.observe("com.demo", "clsB", CompetenceOutcome.FAIL, t0)
        map.observe("com.demo", "clsB", CompetenceOutcome.FAIL, t0 + 1)
        assertEquals("试两次都不成就是不会", "不会", map.level("com.demo", "clsB"))
        assertTrue(map.weakSpots().any { it.contains("不会") && it.contains("com.demo") })
        assertTrue(map.goodAt().any { it.contains("上手") })

        repeat(3) { map.observe("com.demo", "clsC", CompetenceOutcome.ABSTAIN, t0 + it) }
        assertEquals("连续三次承认不知道也算不会", "不会", map.level("com.demo", "clsC"))
        assertEquals("未知的不瞎判", "未知", map.level("com.demo", "clsZ"))
    }

    @Test
    fun `能力地图_落盘往返_知识换版清零重记`() {
        val dir = Files.createTempDirectory("owm-competence").toFile()
        dir.deleteOnExit()
        val first = OwmCompetenceMap(File(dir, "competence.json"))
        first.observe("com.demo", "clsA", CompetenceOutcome.SUCCESS, t0)
        first.observe("com.demo", "clsA", CompetenceOutcome.SUCCESS, t0 + 1)
        assertTrue(first.save())

        val restarted = OwmCompetenceMap(File(dir, "competence.json"))
        assertEquals("重启仍记得会不会", "会", restarted.level("com.demo", "clsA"))

        assertEquals(1, restarted.reset())
        assertEquals("知识换版后旧账不作数", "未知", restarted.level("com.demo", "clsA"))
    }

    // ===== 世界大脑接线 =====

    @Test
    fun `世界大脑_观察后上下文与能力地图同步更新`() {
        val b = brain()
        b.setGoal("进入设置", t0)
        b.observe(settingsA, tap, confirmPage, ok = true, now = t0 + 1)
        assertTrue(b.contextText(t0 + 2).contains("目标：进入设置"))
        assertTrue(b.contextText(t0 + 2).contains("最近："))
        assertTrue(b.summaryText().contains("能力地图"))
        assertEquals("在学", b.competenceOf("com.demo", b.screenClass(settingsA)))
        assertTrue(b.stats()["workingMemory"] == 1 || (b.stats()["workingMemory"] as Int) >= 1)
    }

    @Test
    fun `世界大脑_状态表没经验时先按工作记忆回忆刚成功的动作`() {
        val b = brain()
        b.observe(settingsA, tap, confirmPage, ok = true, now = t0)
        val decision = b.act(settingsC, null, now = t0 + 1_000)
        assertEquals("应回忆刚成功的同类动作", tap, decision.action)
        assertEquals("recall", decision.mode)
        assertTrue("理由写明来自工作记忆", decision.reason.contains("工作记忆"))
    }

    @Test
    fun `世界大脑_反复弃权记到能力地图_承认这类界面不会`() {
        val b = brain()
        // 同一界面上同一动作失败两次 → 反思否决 → 之后 act 直接弃权
        b.observe(settingsA, tap, confirmPage, ok = false, now = t0)
        b.observe(settingsA, tap, confirmPage, ok = false, now = t0 + 1)
        repeat(3) { i ->
            val d = b.act(settingsA, tap, now = t0 + 2 + i)
            assertNull("被反思否决时必须弃权", d.action)
            assertEquals("abstain", d.mode)
        }
        assertEquals("不会", b.competenceOf("com.demo", b.screenClass(settingsA)))
        assertTrue(b.weakSpots().isNotEmpty())
    }

    @Test
    fun `世界大脑_词典换版后能力账本清零_工作记忆清空`() {
        val b = brain()
        b.setGoal("目标A", t0)
        b.observe(settingsA, tap, confirmPage, ok = true, now = t0 + 1)
        assertTrue("换版前有记忆", b.working.size() > 0)
        assertTrue(b.competence.size() > 0)

        val updated = JSONObject(b.lexicon.export()).apply {
            put("version", 9)
            put("updatedAt", t0 + 5)
        }.toString()
        assertTrue(b.updateLexicon(updated))
        assertEquals("词典换版 → 能力账本清零", 0, b.competence.size())
        assertEquals("词典换版 → 工作记忆清空", 0, b.working.size())
    }

    @Test
    fun `跨层接线守卫_工作记忆_能力地图_生命舱`() {
        val wm = read("app/src/main/java/com/shadow/allthings/world/owm/OwmWorkingMemory.kt")
        assertTrue(wm.contains("const val CAPACITY = 7"))
        assertTrue(wm.contains("fun activation("))
        assertTrue(wm.contains("fun recentSuccess("))
        assertTrue(wm.contains("fun contextText("))

        val comp = read("app/src/main/java/com/shadow/allthings/world/owm/OwmCompetence.kt")
        assertTrue(comp.contains("enum class CompetenceOutcome"))
        assertTrue(comp.contains("const val LEVEL_WEAK = \"不会\""))
        assertTrue(comp.contains("fun weakSpots("))
        assertTrue(comp.contains("fun reset(): Int"))

        val brainSrc = read("app/src/main/java/com/shadow/allthings/world/owm/OwmWorldBrain.kt")
        assertTrue("观察时写工作记忆", brainSrc.contains("working.push("))
        assertTrue("观察时记能力账", brainSrc.contains("competence.observe("))
        assertTrue("决策时用工作记忆回忆", brainSrc.contains("working.recentSuccess("))
        assertTrue("换版时清能力账与工作记忆", brainSrc.contains("competence.reset()") && brainSrc.contains("working.clear()"))
        assertTrue("能力账要落盘", brainSrc.contains("competence.save()"))
        assertTrue("能力账文件独立", brainSrc.contains("\"competence.json\""))
        assertTrue("对外暴露弱项与上下文", brainSrc.contains("fun weakSpots(") && brainSrc.contains("fun contextText("))

        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue(vm.contains("worldBrainWeak"))
        assertTrue(vm.contains("worldBrainContext"))
        assertTrue(vm.contains("appRuntime.owm.weakSpots(3)"))
        assertTrue(vm.contains("appRuntime.owm.contextText()"))

        val panel = read("app/src/main/java/com/shadow/allthings/ui/components/WorldLivingPanel.kt")
        assertTrue("生命舱展示此刻记得什么", panel.contains("此刻记得："))
        assertTrue("生命舱展示它自己承认还不会", panel.contains("它自己承认还不会"))
    }
}
