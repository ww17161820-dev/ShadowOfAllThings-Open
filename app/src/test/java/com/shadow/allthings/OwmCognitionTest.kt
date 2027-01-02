package com.shadow.allthings

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.world.owm.OwmConfidence
import com.shadow.allthings.world.owm.OwmPrototypeStore
import com.shadow.allthings.world.owm.OwmReflectionStore
import com.shadow.allthings.world.owm.OwmStateTable
import com.shadow.allthings.world.owm.OwmWorldBrain
import com.shadow.allthings.world.owm.UiPrimitiveLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 世界大脑 L5/L6 守卫（对照 ACT-R / Soar / NARS）：
 *  · ACT-R 式记忆强度：越用越牢、久不用变淡，反复做对后巩固进长期记忆且不再衰减；
 *  · 做对过仍永久保留（强度只管排序与提示，不删"知道"）；
 *  · Soar chunking 式原型规则：跨多个不同界面做对后，抽象成「这类界面怎么办」，
 *    在没见过的界面上也能先按它出手；
 *  · 单个界面的成功不推广（防过拟合）；连续失败/知识换版 → 原型退回待重验。
 */
class OwmCognitionTest {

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
            prototypes = OwmPrototypeStore(d?.let { File(it, "prototypes.json") })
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

    // 三个"设置页"：原语构成相同（search+settings 类），文字/布局/指纹都不同
    private val settingsA = snap(
        "com.demo", "fp-a1",
        el(text = "设置", viewId = "com.demo:id/settings", top = 10),
        el(text = "搜索", viewId = "com.demo:id/search", top = 20)
    )
    private val settingsB = snap(
        "com.demo", "fp-b1",
        el(text = "查找", viewId = "com.demo:id/search_box", top = 10),
        el(text = "设置", viewId = "com.demo:id/setting_entry", top = 20)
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
    private val day = 24L * 3600 * 1000

    // ===== L5：记忆强度与巩固（ACT-R）=====

    @Test
    fun `强度_每次实践累积_久不用衰减_巩固后不衰减`() {
        val table = OwmStateTable()
        table.record("p", "f", "s", "tap", "t", ok = true, now = t0)
        val e1 = table.edge("p", "f", "s", "tap")!!
        assertEquals("一次实践强度 = 1", 1.0, e1.strength, 1e-9)
        assertFalse("做对一次还不巩固", e1.consolidated)
        assertTrue(
            "一周后衰减到 1/e 附近",
            table.activation(e1, t0 + 7 * day) in 0.30..0.40
        )

        // 同一时刻再做对两次 → 累计 3 次成功 → 巩固
        table.record("p", "f", "s", "tap", "t", ok = true, now = t0 + 1)
        table.record("p", "f", "s", "tap", "t", ok = true, now = t0 + 2)
        val e3 = table.edge("p", "f", "s", "tap")!!
        assertEquals(3, e3.success)
        assertTrue("做对三次即巩固", e3.consolidated)
        assertEquals(
            "巩固进长期记忆后不再随时间衰减",
            e3.strength,
            table.activation(e3, t0 + 60 * day),
            1e-9
        )
    }

    @Test
    fun `强度_只影响排序与提示_做对过永久保留`() {
        val table = OwmStateTable()
        table.record("p", "f", "s", "tap", "t", ok = true, now = t0)
        table.record("p", "f", "s", "tap", "t", ok = true, now = t0 + 1)
        val removed = table.forget(t0 + 365 * day)
        assertEquals("一年不用也不删做对过的边", 0, removed)
        assertNotNull(table.edge("p", "f", "s", "tap"))
        assertEquals(1, table.stats()["known"])
    }

    @Test
    fun `强度_同样成败次数时最近练过的排在前面`() {
        val table = OwmStateTable()
        val conf = OwmConfidence()
        table.record("p", "f", "s", "act_old", "t", ok = true, now = t0)
        table.record("p", "f", "s", "act_new", "t", ok = true, now = t0 + 6 * day)
        val pred = table.predict("p", "f", "s", null, conf, t0 + 6 * day)
        assertEquals("同样 1 次成功，最近练的动作应排前", "act_new", pred.action)
    }

    @Test
    fun `强度_导出加载往返保留_旧版本文件按成败回填`() {
        val table = OwmStateTable()
        table.record("p", "f", "s", "tap", "t", ok = true, now = t0)
        table.record("p", "f", "s", "tap", "t", ok = true, now = t0 + 1)
        table.record("p", "f", "s", "tap", "t", ok = true, now = t0 + 2)
        val json = table.export()
        assertTrue("导出必须带强度字段", json.contains("\"st\"") && json.contains("\"c\""))

        val reopened = OwmStateTable()
        assertTrue(reopened.loadJson(json))
        val e = reopened.edge("p", "f", "s", "tap")!!
        assertEquals(3, e.success)
        assertEquals(3.0, e.strength, 0.05)
        assertTrue(e.consolidated)
        assertEquals(t0 + 2, e.strengthAt)

        // 旧版本文件（没有 st/sta/c）：按成功/失败次数回填强度与巩固标记
        val legacy = """{"version":1,"lexSha":"","edges":[
            {"pkg":"p","from":"f","sig":"s","action":"tap","to":"t","s":4,"f":1,"t":$t0,"u":0}
        ]}"""
        val old = OwmStateTable()
        assertTrue(old.loadJson(legacy))
        val oe = old.edge("p", "f", "s", "tap")!!
        assertEquals("旧文件按 成功1.0/失败0.25 回填", 4.25, oe.strength, 1e-9)
        assertEquals(t0, oe.strengthAt)
        assertTrue("旧文件成功>=3 视为已巩固", oe.consolidated)
    }

    // ===== L6：原型抽象与规则固化（Soar chunking）=====

    @Test
    fun `界面类_同原语构成不同文字布局归为同一类`() {
        val b = brain()
        val clsA = b.screenClass(settingsA)
        val clsB = b.screenClass(settingsB)
        val clsC = b.screenClass(settingsC)
        assertTrue("原语类不能为空", clsA.isNotBlank())
        assertEquals("设置A 与 设置B 应同类", clsA, clsB)
        assertEquals("设置C 也同类", clsA, clsC)
        assertTrue("设置页与确认页不同类", clsA != b.screenClass(confirmPage))
    }

    @Test
    fun `原型_单个界面反复成功不推广_跨两个界面才固化`() {
        val b = brain()
        repeat(3) { b.observe(settingsA, tap, confirmPage, ok = true, now = t0 + it) }
        var pred = b.predict(settingsC, tap, now = t0 + 10)
        assertTrue("只在一个界面上成功过，不得直接推广", pred.abstained)
        assertFalse(pred.generalized)

        // 第二个不同界面也做对 → 跨 2 个界面、共 4 次成功 → 固化
        b.observe(settingsB, tap, confirmPage, ok = true, now = t0 + 11)
        pred = b.predict(settingsC, tap, now = t0 + 12)
        assertFalse("跨两个界面验证后应能按原型给出动作", pred.abstained)
        assertTrue("命中必须标记为原型规则", pred.generalized)
        assertEquals(tap, pred.action)
        assertTrue("理由里写清原型证据", pred.reason.contains("原型规则"))
        assertNotNull("原型规则带上目标界面类", pred.toClass)
        assertTrue(pred.samples >= 3)
    }

    @Test
    fun `原型_已验证界面仍走精确状态表_原型只作回退`() {
        val b = brain()
        repeat(3) { b.observe(settingsA, tap, confirmPage, ok = true, now = t0 + it) }
        b.observe(settingsB, tap, confirmPage, ok = true, now = t0 + 11)
        val exact = b.predict(settingsA, tap, now = t0 + 12)
        assertFalse(exact.abstained)
        assertFalse("精确命中不应标成原型", exact.generalized)
        assertEquals("fp-tx", exact.target)
    }

    @Test
    fun `原型_连续失败两次退回待重验_再成功恢复`() {
        val store = OwmPrototypeStore()
        val conf = OwmConfidence()
        val cls = "search+settings"
        store.observe("com.demo", cls, tap, "confirm", "fp-a", ok = true, now = t0)
        store.observe("com.demo", cls, tap, "confirm", "fp-b", ok = true, now = t0 + 1)
        store.observe("com.demo", cls, tap, "confirm", "fp-c", ok = true, now = t0 + 2)
        assertNotNull("未失效前应能预测", store.predict("com.demo", cls, tap, conf, t0 + 3))

        store.observe("com.demo", cls, tap, "confirm", "fp-b", ok = false, now = t0 + 4)
        store.observe("com.demo", cls, tap, "confirm", "fp-c", ok = false, now = t0 + 5)
        assertTrue("连续两次失败就不该再当铁律", store.predict("com.demo", cls, tap, conf, t0 + 6) == null)

        store.observe("com.demo", cls, tap, "confirm", "fp-c", ok = true, now = t0 + 7)
        assertNotNull("重新做对一次即恢复", store.predict("com.demo", cls, tap, conf, t0 + 8))
    }

    @Test
    fun `原型_知识换版后全部退回待重验`() {
        val store = OwmPrototypeStore()
        val conf = OwmConfidence()
        val cls = "search+settings"
        repeat(3) { store.observe("com.demo", cls, tap, "confirm", "fp-$it", ok = true, now = t0 + it) }
        assertNotNull(store.predict("com.demo", cls, tap, conf, t0 + 10))

        assertEquals(1, store.invalidateAll())
        assertTrue("词典换版后必须重新验证", store.predict("com.demo", cls, tap, conf, t0 + 11) == null)

        store.observe("com.demo", cls, tap, "confirm", "fp-x", ok = true, now = t0 + 12)
        assertNotNull("新知识下再验证成功即可恢复", store.predict("com.demo", cls, tap, conf, t0 + 13))
    }

    @Test
    fun `原型_自动落盘后重启仍可跨界面预测`() {
        val dir = Files.createTempDirectory("owm-prototype").toFile()
        dir.deleteOnExit()

        val first = brain(dir, autoSaveEvery = 3)
        first.observe(settingsA, tap, confirmPage, ok = true, now = t0)
        first.observe(settingsA, tap, confirmPage, ok = true, now = t0 + 1)
        first.observe(settingsB, tap, confirmPage, ok = true, now = t0 + 2)
        assertTrue("一批自动落盘已触发", File(dir, "prototypes.json").isFile)

        val restarted = brain(dir)
        restarted.load()
        val pred = restarted.predict(settingsC, tap, now = t0 + 3)
        assertFalse(pred.abstained)
        assertTrue("重启后原型仍在", pred.generalized)
    }

    // ===== 跨层接线守卫 =====

    @Test
    fun `跨层接线守卫_状态表_世界大脑_原型_生命舱`() {
        val table = read("app/src/main/java/com/shadow/allthings/world/owm/OwmStateTable.kt")
        assertTrue("边必须带强度", table.contains("val strength: Double"))
        assertTrue("边必须带巩固标记", table.contains("val consolidated: Boolean"))
        assertTrue("强度衰减用激活函数", table.contains("fun activation(edge: OwmEdge, now: Long): Double"))
        assertTrue("巩固阈值", table.contains("CONSOLIDATE_AFTER = 3"))
        assertTrue("导出保留强度", table.contains("put(\"st\", e.strength)"))
        assertTrue("旧文件回填强度", table.contains("optDouble(\"st\", Double.NaN)"))
        assertTrue("遗忘不得删做对过的边", table.contains("e.known -> false"))

        val proto = read("app/src/main/java/com/shadow/allthings/world/owm/OwmPrototypes.kt")
        assertTrue(proto.contains("data class OwmPrototypeRule"))
        assertTrue("必须要求跨界面验证", proto.contains("distinctStates >= MIN_STATES"))
        assertTrue(proto.contains("fun predict("))
        assertTrue(proto.contains("fun invalidateAll()"))
        assertTrue(proto.contains("MAX_STATES"))

        val brainSrc = read("app/src/main/java/com/shadow/allthings/world/owm/OwmWorldBrain.kt")
        assertTrue("观察时累计原型", brainSrc.contains("prototypes.observe("))
        assertTrue("预测时原型回退", brainSrc.contains("prototypes.predict("))
        assertTrue("知识换版清原型", brainSrc.contains("prototypes.invalidateAll()"))
        assertTrue("原型必须落盘", brainSrc.contains("prototypes.save()"))
        assertTrue("原型必须可加载", brainSrc.contains("prototypes.load()"))
        assertTrue("原型文件独立存放", brainSrc.contains("\"prototypes.json\""))
        assertTrue("摘要要展示巩固与原型", brainSrc.contains("巩固") && brainSrc.contains("原型规则"))

        val panel = read("app/src/main/java/com/shadow/allthings/ui/components/WorldLivingPanel.kt")
        assertTrue("生命舱展示世界大脑摘要", panel.contains("vm.worldBrainSummary"))
    }
}
