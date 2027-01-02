package com.shadow.allthings

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.world.owm.OwmConfidence
import com.shadow.allthings.world.owm.OwmReflectionStore
import com.shadow.allthings.world.owm.OwmStateTable
import com.shadow.allthings.world.owm.OwmWorldBrain
import com.shadow.allthings.world.owm.UiPrimitiveLexicon
import org.junit.Assert.assertEquals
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
    fun `遗忘曲线：偶发一次的成功会淡出，反复强化的习惯能留下`() {
        val table = OwmStateTable(maxEntries = 100, ttlMs = 0)
        val t0 = 1_700_000_000_000L
        table.record("com.demo", "weak", "sig", "tap", "w2", true, now = t0)
        repeat(50) { table.record("com.demo", "strong", "sig", "tap", "s2", true, now = t0) }

        val removed = table.forget(t0 + 30L * 24 * 3600 * 1000)
        assertEquals(1, removed)
        assertNull(table.edge("com.demo", "weak", "sig", "tap"))
        assertNotNull("常用习惯应留下", table.edge("com.demo", "strong", "sig", "tap"))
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
