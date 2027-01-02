package com.shadow.allthings

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.world.owm.OwmConfidence
import com.shadow.allthings.world.owm.OwmReflectionStore
import com.shadow.allthings.world.owm.OwmStateTable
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
 * 世界大脑 L3 行为：主动探索、自我反思、遗忘曲线、目标规划。
 */
class OwmL3Test {

    private fun el(text: String = "", desc: String = "", viewId: String = "", top: Int = 0): UiElement =
        UiElement(
            text = text, desc = desc, viewId = viewId, className = "android.widget.Button",
            clickable = true, editable = false, focused = false, enabled = true,
            left = 0, top = top, right = 100, bottom = top + 40, depth = 0
        )

    private fun snap(pkg: String, fp: String, vararg elements: UiElement): ScreenSnapshot =
        ScreenSnapshot(pkg, elements.toList(), fp)

    private fun brain() = OwmWorldBrain(UiPrimitiveLexicon(), OwmStateTable(), OwmConfidence())

    @Test
    fun `全新界面先探索，两个动作都学会后转为利用`() {
        val b = brain()
        val from = snap(
            "com.demo", "s0",
            el(text = "确定", viewId = "com.demo:id/confirm", top = 10),
            el(text = "返回", viewId = "com.demo:id/back", top = 20)
        )
        assertEquals(listOf("confirm", "back"), b.signatureOf(from).primitives)

        val d1 = b.act(from)
        assertEquals("explore", d1.mode)
        assertNotNull(d1.action)
        assertTrue("全新状态 novelty 应为 1", d1.novelty > 0.99)

        val toConfirm = snap("com.demo", "s1")
        val toBack = snap("com.demo", "s2")
        repeat(4) { b.observe(from, "tap_confirm", toConfirm, true) }
        repeat(4) { b.observe(from, "tap_back", toBack, true) }

        val d2 = b.act(from)
        assertEquals("exploit", d2.mode)
        assertNotNull(d2.action)
        assertTrue("学会之后置信度应明显抬升", d2.confidence >= 0.7)
    }

    @Test
    fun `同一动作失败两次即被反思否决，成功一次后撤销`() {
        val b = brain()
        val from = snap("com.demo", "s0", el(text = "确定", viewId = "com.demo:id/confirm", top = 10))
        val to = snap("com.demo", "s1")

        val first = b.act(from)
        assertEquals("tap_confirm", first.action)

        b.observe(from, "tap_confirm", to, false, note = "按钮不可用")
        assertEquals("第一次失败还不该拉黑", "explore", b.act(from).mode)

        b.observe(from, "tap_confirm", to, false, note = "按钮不可用")
        val blocked = b.act(from)
        assertEquals("abstain", blocked.mode)
        assertNull(blocked.action)
        assertTrue(blocked.reason.contains("反思"))

        val sig = b.signatureOf(from).hash
        assertNotNull(b.reflection.advise("com.demo", sig, "tap_confirm"))

        b.observe(from, "tap_confirm", to, true)
        assertNull("成功一次应撤销禁用", b.reflection.advise("com.demo", sig, "tap_confirm"))
        assertNotNull("撤销后应重新给动作", b.act(from).action)
    }

    @Test
    fun `反思条目可落盘恢复，并按 TTL 过期`() {
        val dir = Files.createTempDirectory("owm-refl").toFile()
        val file = File(dir, "reflections.json")
        val s1 = OwmReflectionStore(file)
        s1.reflect("com.demo", "sig1", "tap_x", "找不到控件", now = 1_000L)
        val r = s1.reflect("com.demo", "sig1", "tap_x", "找不到控件", now = 2_000L)
        assertTrue(r.avoid)
        assertEquals(2, r.hits)
        assertTrue(s1.save())

        val s2 = OwmReflectionStore(file)
        val loaded = s2.advise("com.demo", "sig1", "tap_x")
        assertNotNull("新实例应从磁盘恢复反思", loaded)
        assertEquals(2, loaded!!.hits)

        s2.prune(now = 2_000L + 8L * 24 * 3600 * 1000)
        assertNull("超过 TTL 的反思应过期", s2.advise("com.demo", "sig1", "tap_x"))
    }

    @Test
    fun `做对一次就永久记住，不因时间遗忘`() {
        val table = OwmStateTable(maxEntries = 100, ttlMs = 0)
        val t0 = 1_700_000_000_000L
        table.record("com.demo", "once", "sig", "tap", "s2", true, now = t0)
        repeat(50) { table.record("com.demo", "habit", "sig", "tap", "h2", true, now = t0) }

        val removed = table.forget(t0 + 365L * 24 * 3600 * 1000)
        assertEquals(0, removed)
        assertTrue("做对一次，一年后仍算知道", table.edge("com.demo", "once", "sig", "tap")!!.known)
        assertNotNull("反复做对的习惯自然留下", table.edge("com.demo", "habit", "sig", "tap"))
    }

    @Test
    fun `遗忘只清不知道的边，做对过的边不因长期不用而删`() {
        val table = OwmStateTable(maxEntries = 100, ttlMs = 0)
        val t0 = 1_700_000_000_000L
        val day = 86_400_000L

        // 成功一次 → 记 success，并且算"知道"
        table.record("com.demo", "ok", "sig", "tap", "ok2", true, now = t0)
        val knownEdge = table.edge("com.demo", "ok", "sig", "tap")!!
        assertTrue(knownEdge.known)
        assertEquals(1, knownEdge.success)
        assertEquals(0, knownEdge.unknown)

        // 失败两次 → 不算知道，记 unknown=2
        repeat(2) { table.record("com.demo", "no", "sig", "tap", "no2", false, now = t0) }
        val unknownEdge = table.edge("com.demo", "no", "sig", "tap")!!
        assertFalse(unknownEdge.known)
        assertEquals(0, unknownEdge.success)
        assertEquals(2, unknownEdge.unknown)

        // 只失败过一次的边 → unknown=1，不应被当成"确认不知道"
        table.record("com.demo", "one", "sig", "tap", "one2", false, now = t0)
        assertEquals(1, table.edge("com.demo", "one", "sig", "tap")!!.unknown)

        val removed = table.forget(t0 + 30 * day)
        assertEquals(1, removed)
        assertNotNull("做对过的边永久记住，不因时间删", table.edge("com.demo", "ok", "sig", "tap"))
        assertNull("反复确认不知道的边应清掉", table.edge("com.demo", "no", "sig", "tap"))
        assertNotNull("只失败一次不算确认不知道，不删", table.edge("com.demo", "one", "sig", "tap"))
    }

    @Test
    fun `方式变了：做对过的路连续失败两次退回不知道，再成功一次恢复`() {
        val b = brain()
        val t0 = 1_700_000_000_000L
        val from = snap("com.demo", "s0", el(text = "确定", viewId = "com.demo:id/confirm", top = 10))
        val to = snap("com.demo", "s1")
        val sig = b.signatureOf(from).hash

        b.observe(from, "tap_confirm", to, true, now = t0)
        assertTrue(b.table.edge("com.demo", "s0", sig, "tap_confirm")!!.known)

        b.observe(from, "tap_confirm", to, false, now = t0 + 1_000, note = "界面改了")
        assertTrue("失败一次还不算方式变了", b.table.edge("com.demo", "s0", sig, "tap_confirm")!!.known)

        b.observe(from, "tap_confirm", to, false, now = t0 + 2_000, note = "界面改了")
        val stale = b.table.edge("com.demo", "s0", sig, "tap_confirm")!!
        assertFalse(stale.known)
        assertTrue(stale.stale)

        assertTrue(
            "方式变了的边不再当知道，预测应弃权",
            b.predict(from, "tap_confirm", now = t0 + 2_500).abstained
        )

        b.observe(from, "tap_confirm", to, true, now = t0 + 3_000)
        val back = b.table.edge("com.demo", "s0", sig, "tap_confirm")!!
        assertTrue("再成功一次恢复知道", back.known)
        assertFalse(back.stale)
    }

    @Test
    fun `知识换版（词典更新）后，旧的实践结论退回不知道，重新验证才恢复`() {
        val b = brain()
        val from = snap("com.demo", "s0", el(text = "确定", viewId = "com.demo:id/confirm", top = 10))
        val to = snap("com.demo", "s1")
        val sig = b.signatureOf(from).hash

        b.observe(from, "tap_confirm", to, true, now = 1_000L)
        assertTrue(b.table.edge("com.demo", "s0", sig, "tap_confirm")!!.known)

        // 知识更新：换一版词典（版本变化 → 指纹变化）
        val updated = JSONObject(b.lexicon.export()).apply {
            put("version", 2)
            put("updatedAt", 2_000L)
        }.toString()
        assertTrue(b.updateLexicon(updated))

        val after = b.table.edge("com.demo", "s0", sig, "tap_confirm")!!
        assertFalse("知识换了版本，旧结论不再是知道", after.known)
        assertEquals("历史成功率保留不丢", 1, after.success)
        assertTrue("实践要跟着知识更新：此时预测应弃权", b.predict(from, "tap_confirm", now = 3_000L).abstained)

        // 按新知识重新验证一次 → 恢复知道
        b.observe(from, "tap_confirm", to, true, now = 4_000L)
        assertTrue(b.table.edge("com.demo", "s0", sig, "tap_confirm")!!.known)
    }

    @Test
    fun `目标规划：在已知状态表里 BFS 出动作序列，未知目标返回 null`() {
        val b = brain()
        val t0 = 1_700_000_000_000L
        b.table.record("com.demo", "A", "sig", "tap_x", "B", true, now = t0)
        b.table.record("com.demo", "B", "sig", "tap_y", "C", true, now = t0)

        val here = snap("com.demo", "A")
        assertEquals(listOf("tap_x", "tap_y"), b.plan(here, "C"))
        assertNull("目标不在表里应诚实返回 null", b.plan(here, "Z"))
        assertEquals(emptyList<String>(), b.plan(here, "A"))
    }
}
