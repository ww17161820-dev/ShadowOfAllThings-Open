package com.shadow.allthings.perception

import com.shadow.allthings.vision.VisionBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 版面分析：行/段/区域的归并与「第 N 个区域」编号必须稳定可复现。 */
class OcrLayoutTest {

    private fun block(text: String, left: Int, top: Int, right: Int, bottom: Int, conf: Float = 0.9f) =
        VisionBlock(text, left, top, right, bottom, conf)

    @Test
    fun `同一水平带的文字块归并为一行`() {
        val lines = OcrLayout.lines(
            listOf(
                block("订单", 0, 100, 90, 130),
                block("详情", 110, 102, 200, 128),
                block("下一页", 0, 200, 120, 232)
            )
        )
        assertEquals(2, lines.size)
        assertEquals("订单 详情", lines[0].text)
        assertEquals(0, lines[0].left)
        assertEquals(200, lines[0].right)
        assertEquals("下一页", lines[1].text)
    }

    @Test
    fun `紧邻的行合成同一区域_远距离行独立成区`() {
        val regions = OcrLayout.regions(
            listOf(
                block("标题", 20, 100, 300, 130),
                block("第一行正文", 20, 140, 300, 168),
                block("底部按钮", 20, 600, 300, 640)
            )
        )
        assertEquals(2, regions.size)
        assertEquals(1, regions[0].index)
        assertEquals(2, regions[0].lineCount)
        assertTrue(regions[0].text.contains("标题"))
        assertTrue(regions[0].text.contains("第一行正文"))
        assertEquals("底部按钮", regions[1].text)
    }

    @Test
    fun `区域数量上限通过合并最近段实现`() {
        val blocks = (0 until 6).map { i ->
            block("段$i", 20, 100 + i * 120, 300, 130 + i * 120)
        }
        val regions = OcrLayout.regions(blocks, maxRegions = 2)
        assertEquals(2, regions.size)
        assertEquals(6, regions.sumOf { it.lineCount })
        assertTrue(regions.all { it.lineCount >= 1 })
        assertTrue(regions[0].text.isNotBlank() && regions[1].text.isNotBlank())
    }

    @Test
    fun `按序号取区域与描述`() {
        val regions = OcrLayout.regions(
            listOf(
                block("甲", 10, 100, 200, 130),
                block("乙", 10, 400, 200, 430)
            )
        )
        assertEquals("乙", OcrLayout.pick(regions, 2)?.text)
        assertNull(OcrLayout.pick(regions, 5))
        val text = OcrLayout.describe(regions)
        assertTrue(text.contains("区域1"))
        assertTrue(text.contains("区域2"))
    }

    @Test
    fun `空输入如实返回空版面`() {
        assertTrue(OcrLayout.lines(emptyList()).isEmpty())
        assertTrue(OcrLayout.regions(emptyList()).isEmpty())
        assertTrue(OcrLayout.describe(emptyList()).contains("无文本区域"))
    }
}
