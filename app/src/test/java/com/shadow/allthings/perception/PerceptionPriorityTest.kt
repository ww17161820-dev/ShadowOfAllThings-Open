package com.shadow.allthings.perception

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 感知优先级铁律：无障碍 → 结构记忆 → OCR → 模板，命中一级即止，后级不得覆盖；
 * 全空必须如实返回空与原因。
 */
class PerceptionPriorityTest {

    private fun node(text: String, x: Int = 100, y: Int = 200, source: PerceptionSource = PerceptionSource.ACCESSIBILITY) =
        PerceptionNode(text, source, x, y, x + 80, y + 40)

    @Test
    fun `无障碍命中后就不再采用后级`() {
        var ocrCalls = 0
        val outcome = PerceptionPriority.fuse { source ->
            when (source) {
                PerceptionSource.ACCESSIBILITY -> listOf(node("发送"))
                PerceptionSource.OCR -> {
                    ocrCalls++
                    listOf(node("别的文字", source = PerceptionSource.OCR))
                }
                else -> emptyList()
            }
        }
        assertEquals(PerceptionSource.ACCESSIBILITY, outcome.source)
        assertEquals(1, outcome.nodes.size)
        assertEquals("发送", outcome.nodes.first().text)
        assertTrue("后级不得被调用", ocrCalls == 0)
        assertTrue(outcome.trace.any { it.contains("后级不再采用") })
    }

    @Test
    fun `无障碍为空时降到结构记忆再降到OCR`() {
        val memoryOnly = PerceptionPriority.fuse { source ->
            if (source == PerceptionSource.STRUCTURE_MEMORY) listOf(node("我的", source = source)) else emptyList()
        }
        assertEquals(PerceptionSource.STRUCTURE_MEMORY, memoryOnly.source)

        val ocrOnly = PerceptionPriority.fuse { source ->
            if (source == PerceptionSource.OCR) listOf(node("微信", source = source)) else emptyList()
        }
        assertEquals(PerceptionSource.OCR, ocrOnly.source)
    }

    @Test
    fun `四级全空如实返回空`() {
        val outcome = PerceptionPriority.fuse { emptyList() }
        assertTrue(outcome.empty)
        assertNull(outcome.source)
        assertTrue(outcome.trace.last().contains("不编造控件"))
        assertTrue(outcome.summary().contains("感知为空"))
    }

    @Test
    fun `某一级抛异常不拖垮整条链`() {
        val outcome = PerceptionPriority.fuse { source ->
            if (source == PerceptionSource.ACCESSIBILITY) error("无障碍树读取失败")
            if (source == PerceptionSource.TEMPLATE) listOf(node("图标", source = source)) else emptyList()
        }
        assertEquals(PerceptionSource.TEMPLATE, outcome.source)
        assertTrue(outcome.trace.any { it.contains("异常") })
    }

    @Test
    fun `第N个区域按阅读顺序取`() {
        val nodes = listOf(
            node("底部按钮", 100, 1200),
            node("标题", 60, 80),
            node("第二行", 60, 160)
        )
        val outcome = PerceptionOutcome(nodes.sortedWith(PerceptionPriority.readingOrder), PerceptionSource.ACCESSIBILITY, emptyList())
        assertEquals("标题", outcome.ordinal(1)?.text)
        assertEquals("第二行", outcome.ordinal(2)?.text)
        assertEquals("底部按钮", outcome.ordinal(3)?.text)
        assertNull(outcome.ordinal(9))
    }

    @Test
    fun `查找优先精确再包含`() {
        val outcome = PerceptionOutcome(
            listOf(node("确认支付"), node("确认"), node("取消")),
            PerceptionSource.ACCESSIBILITY,
            emptyList()
        )
        assertEquals("确认", outcome.find("确认")?.text)
        assertEquals("确认支付", outcome.find("支付")?.text)
        assertNull(outcome.find("不存在的按钮"))
    }
}
