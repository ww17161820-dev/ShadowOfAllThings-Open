package com.shadow.allthings

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.world.owm.OwmConfidence
import com.shadow.allthings.world.owm.OwmStateTable
import com.shadow.allthings.world.owm.OwmWorldBrain
import com.shadow.allthings.world.owm.UiPrimitiveLexicon
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 世界大脑（OWM）最小可验证闭环：
 * 原语词典（可热更新/回滚）→ 状态表（可写/淘汰/落盘）→ 置信度（校准/弃权）。
 */
class OwmWorldBrainTest {

    private fun el(
        text: String = "",
        desc: String = "",
        viewId: String = "",
        cls: String = "android.widget.TextView",
        top: Int = 0
    ): UiElement = UiElement(
        text = text, desc = desc, viewId = viewId, className = cls,
        clickable = true, editable = false, focused = false, enabled = true,
        left = 0, top = top, right = 100, bottom = top + 40, depth = 0
    )

    private fun snap(pkg: String, fp: String, vararg elements: UiElement): ScreenSnapshot =
        ScreenSnapshot(pkg, elements.toList(), fp)

    private fun tempDir(): File = Files.createTempDirectory("owm-test").toFile()

    private fun lexiconJson(version: Int, ids: List<String>): String = JSONObject().apply {
        put("version", version)
        put("updatedAt", 1_700_000_000_000L)
        put("primitives", JSONArray().also { arr ->
            ids.forEach { id ->
                arr.put(JSONObject().apply {
                    put("id", id); put("zh", "原语$id"); put("kind", "action")
                    put("kw", JSONArray(listOf("关键字$id"))); put("roles", JSONArray(listOf("role_$id")))
                })
            }
        })
        put("composites", JSONArray().also { arr ->
            arr.put(JSONObject().apply {
                put("id", "c1"); put("zh", "组合一"); put("seq", JSONArray(listOf(ids[0], ids[1])))
            })
        })
    }.toString()

    // ===== 词典 =====

    @Test
    fun `默认词典50原语12组合，搜索页可抽象成原语序列并命中组合规则`() {
        val lex = UiPrimitiveLexicon()
        assertEquals(50, lex.list().size)
        assertEquals(12, lex.composites().size)
        assertEquals("builtin", lex.source)
        assertEquals(0, lex.version)
        assertTrue(lex.sha().length >= 8)

        val sig = lex.classify(
            listOf(
                el(text = "搜索", viewId = "com.demo:id/search_input", cls = "android.widget.EditText", top = 10),
                el(text = "输入关键词", viewId = "com.demo:id/et_keyword", cls = "android.widget.EditText", top = 20),
                el(viewId = "com.demo:id/recycler_view", cls = "androidx.recyclerview.widget.RecyclerView", top = 30)
            )
        )
        assertEquals(listOf("search", "input", "list"), sig.primitives)
        assertEquals(12, sig.hash.length)
        assertTrue("应命中 搜索→输入→列表", lex.matchComposites(sig).any { it.id == "search_list" })
    }

    @Test
    fun `词典热更新校验通过才替换，坏数据拒绝保留旧版，可回滚可重置`() {
        val dir = tempDir()
        val store = File(dir, "lexicon.json")
        val lex = UiPrimitiveLexicon(store)

        val v7 = lexiconJson(7, listOf("p1", "p2", "p3", "p4", "p5", "p6", "p7", "p8"))
        assertTrue(lex.update(v7))
        assertEquals(7, lex.version)
        assertEquals("update", lex.source)
        assertEquals(8, lex.list().size)
        assertTrue(store.isFile)

        // 坏数据：只有 1 条原语、非法 JSON —— 一律拒绝且不动现状
        assertFalse(lex.update("""{"primitives":[{"id":"a","zh":"甲"}]}"""))
        assertFalse(lex.update("{not json"))
        assertEquals(7, lex.version)
        assertEquals(8, lex.list().size)

        // 新实例从磁盘恢复
        val reopened = UiPrimitiveLexicon(store)
        assertEquals(7, reopened.version)
        assertEquals(8, reopened.list().size)

        // 第二次更新后旧版进 .bak，可回滚
        assertTrue(lex.update(lexiconJson(8, listOf("p1", "p2", "p3", "p4", "p5", "p6", "p7", "p8", "p9"))))
        assertEquals(8, lex.version)
        assertEquals(9, lex.list().size)
        assertTrue(lex.rollback())
        assertEquals(7, lex.version)
        assertEquals(8, lex.list().size)

        // reset 回内置 50 条
        assertTrue(lex.reset())
        assertEquals(0, lex.version)
        assertEquals(50, lex.list().size)
        assertEquals("builtin", lex.source)
    }

    // ===== 置信度 =====

    @Test
    fun `置信度小样本弃权，高成功率放行，低成功率弃权`() {
        val c = OwmConfidence()
        assertTrue("0 样本必须弃权", c.decide(0, 0).abstained)
        assertTrue("1 次成功样本不足", c.decide(1, 0).abstained)
        val good = c.decide(5, 1)
        assertFalse(good.abstained)
        assertEquals(0.75, good.confidence, 0.01)
        val bad = c.decide(1, 5)
        assertTrue(bad.abstained)
        // 门限可调
        c.threshold = 0.8
        assertTrue(c.decide(5, 1).abstained)
    }

    @Test
    fun `校准会把过度自信拉回来，且校准表可导出导入`() {
        val c = OwmConfidence()
        val before = c.calibrate(0.9)
        repeat(20) { c.observe(0.9, false) }
        val after = c.calibrate(0.9)
        assertEquals(0.9, before, 0.001)
        assertTrue("20 次全错后校准必须显著下降，实际 $after", after < 0.3)
        assertEquals(20, c.samples())

        val exported = c.export()
        val c2 = OwmConfidence()
        assertTrue(c2.loadJson(exported))
        assertEquals(20, c2.samples())
        assertEquals(after, c2.calibrate(0.9), 0.001)
        assertFalse("箱子数量不符必须拒绝", c2.loadJson("""{"counts":[1],"hits":[1]}"""))
    }

    // ===== 状态表 =====

    @Test
    fun `状态表记录后预测命中，未知状态弃权，同状态两个动作选更稳的那个`() {
        val table = OwmStateTable()
        val conf = OwmConfidence()

        repeat(4) { table.record("com.a", "s1", "sigA", "tap_confirm", "s2", true, now = 1000L + it) }
        table.record("com.a", "s1", "sigA", "tap_confirm", "s2", false, now = 1005L)
        val p = table.predict("com.a", "s1", "sigA", null, conf)
        assertFalse(p.abstained)
        assertEquals("s2", p.target)
        assertEquals("tap_confirm", p.action)
        assertEquals(5, p.samples)

        val unknown = table.predict("com.a", "never-seen", "sigA", null, conf)
        assertTrue(unknown.abstained)
        assertTrue(unknown.reason.contains("状态表"))

        repeat(6) { table.record("com.a", "s1", "sigA", "tap_other", "s3", true, now = 2000L + it) }
        val p2 = table.predict("com.a", "s1", "sigA", null, conf)
        assertEquals("tap_other", p2.action)
        assertEquals("s3", p2.target)

        // 指定动作时只在该动作里选
        val fixed = table.predict("com.a", "s1", "sigA", "tap_confirm", conf)
        assertEquals("tap_confirm", fixed.action)
        assertEquals("s2", fixed.target)
    }

    @Test
    fun `状态表有 TTL 过期与上限淘汰，超过上限淘汰最久未用的`() {
        val table = OwmStateTable(maxEntries = 2, ttlMs = 1_000L)
        table.record("com.a", "s1", "sig", "a", "t1", true, now = 1_000L)
        table.record("com.a", "s2", "sig", "a", "t2", true, now = 2_000L)
        table.record("com.a", "s3", "sig", "a", "t3", true, now = 3_000L)
        assertEquals(2, table.size())

        // 把时间推到 TTL 之后，旧记录全部过期
        table.record("com.a", "s4", "sig", "a", "t4", true, now = 10_000L)
        assertEquals(1, table.size())
        assertNotNull(table.edge("com.a", "s4", "sig", "a"))
    }

    @Test
    fun `状态表可导出、可合并导入、坏数据返回负一`() {
        val table = OwmStateTable()
        repeat(3) { table.record("com.a", "s1", "sig", "go", "s2", true, now = 100L) }
        val json = table.export()

        val other = OwmStateTable()
        val merged = other.mergeJson(json)
        assertEquals(1, merged)
        val e = other.edge("com.a", "s1", "sig", "go")
        assertNotNull(e)
        assertEquals(3, e!!.success)

        // 再合并一次：统计累加
        assertEquals(1, other.mergeJson(json))
        assertEquals(6, other.edge("com.a", "s1", "sig", "go")!!.success)

        assertEquals(-1, other.mergeJson("{bad"))
        assertEquals(-1, other.mergeJson("""{"noEdges":true}"""))
    }

    // ===== 世界大脑门面 =====

    @Test
    fun `世界大脑 observe 回写后能预测，落盘重开数据仍在`() {
        val dir = tempDir()
        val brain = OwmWorldBrain(
            UiPrimitiveLexicon(File(dir, "lexicon.json")),
            OwmStateTable(File(dir, "state_table.json")),
            OwmConfidence(File(dir, "confidence.json"), 10)
        )
        val from = snap(
            "com.demo", "fp-search",
            el(text = "搜索", viewId = "com.demo:id/search_input", cls = "android.widget.EditText", top = 10)
        )
        val to = snap(
            "com.demo", "fp-list",
            el(viewId = "com.demo:id/recycler_view", cls = "androidx.recyclerview.widget.RecyclerView", top = 10)
        )
        repeat(4) { brain.observe(from, "tap_search", to, ok = true, now = 10_000L + it) }

        val pred = brain.predict(from, now = 20_000L)
        assertFalse("4 次成功不应弃权", pred.abstained)
        assertEquals("fp-list", pred.target)
        assertEquals("tap_search", pred.action)
        assertTrue(pred.confidence >= 0.7)

        val stats = brain.stats()
        assertEquals(1, stats["entries"])
        assertEquals(4, stats["calibrationSamples"])
        assertEquals(50, stats["primitives"])

        // 落盘 → 重开 → 统计与预测都在
        brain.save()
        val reopened = OwmWorldBrain(
            UiPrimitiveLexicon(File(dir, "lexicon.json")),
            OwmStateTable(File(dir, "state_table.json")),
            OwmConfidence(File(dir, "confidence.json"), 10)
        )
        reopened.load()
        assertEquals(1, reopened.stats()["entries"])
        val pred2 = reopened.predict(from, now = 21_000L)
        assertFalse(pred2.abstained)
        assertEquals("fp-list", pred2.target)
    }

    @Test
    fun `世界大脑换词典后同一屏的原语签名随之变化`() {
        val brain = OwmWorldBrain(UiPrimitiveLexicon(), OwmStateTable(), OwmConfidence())
        val screen = snap("com.demo", "fp1", el(text = "搜索", viewId = "com.demo:id/search_input", cls = "android.widget.EditText"))
        val before = brain.signatureOf(screen)
        assertEquals("search", before.primitives.first())

        val custom = JSONObject().apply {
            put("version", 3)
            put("primitives", JSONArray().also { arr ->
                (1..8).forEach { i ->
                    arr.put(JSONObject().apply {
                        put("id", "x$i"); put("zh", "自定义$i")
                        put("kw", JSONArray(listOf("搜索")))
                        put("roles", JSONArray(listOf("search")))
                    })
                }
            })
        }.toString()
        assertTrue(brain.updateLexicon(custom))
        val after = brain.signatureOf(screen)
        assertEquals("x1", after.primitives.first())
        assertEquals(3, brain.stats()["lexiconVersion"])

        assertTrue(brain.resetLexicon())
        assertEquals("search", brain.signatureOf(screen).primitives.first())
    }
}
