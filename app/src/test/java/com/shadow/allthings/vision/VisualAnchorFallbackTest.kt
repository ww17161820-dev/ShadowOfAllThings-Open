package com.shadow.allthings.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯视觉回落链的确定性单测：不依赖真机、不依赖 Android 渲染、不调模型。 */
class VisualAnchorFallbackTest {

    private fun c(label: String, score: Float = 0.9f, x: Float = 10f, y: Float = 20f) =
        VisualAnchorFallback.Candidate(label, x, y, score, "ocr")

    @Test
    fun exactIconLabelWinsByVisualAnchor() {
        val plan = VisualAnchorFallback.plan(
            "攻击", listOf(c("攻击", 0.92f, 80f, 160f)), false, 0f, 0f, 1080, 2400
        )
        assertTrue(plan is VisualAnchorFallback.Plan.Visual)
        val hit = (plan as VisualAnchorFallback.Plan.Visual).candidate
        assertEquals("攻击", hit.label)
        assertEquals(80f, hit.x)
    }

    @Test
    fun containsAndPunctuationNormalizationMatch() {
        val hit = VisualAnchorFallback.plan(
            "确 定", listOf(c("确定！", 0.8f)), false, 0f, 0f, 1080, 2400
        )
        assertTrue(hit is VisualAnchorFallback.Plan.Visual)
    }

    @Test
    fun lowScoreOrUnrelatedLabelDoesNotCountAsHit() {
        val low = VisualAnchorFallback.plan(
            "确定", listOf(c("确定", 0.5f)), true, 0.5f, 0.5f, 1080, 2400
        )
        // 低分不当锚点，但节点失明时仍可走坐标回落（这是设计内的最后一路）
        assertTrue(low is VisualAnchorFallback.Plan.Coordinate)
        val unrelated = VisualAnchorFallback.plan(
            "设置", listOf(c("攻击", 0.95f)), false, 0.5f, 0.5f, 1080, 2400
        )
        assertTrue(unrelated is VisualAnchorFallback.Plan.None)
    }

    @Test
    fun coordinateFallbackOnlyWhenNodeBlindAndNormalizedLegal() {
        val blindLegal = VisualAnchorFallback.plan(
            "任意", emptyList(), true, 0.25f, 0.75f, 1080, 2400
        )
        assertTrue(blindLegal is VisualAnchorFallback.Plan.Coordinate)
        assertEquals(270f, (blindLegal as VisualAnchorFallback.Plan.Coordinate).x)
        assertEquals(1800f, blindLegal.y)

        assertTrue(
            VisualAnchorFallback.plan("任意", emptyList(), false, 0.25f, 0.75f, 1080, 2400)
                is VisualAnchorFallback.Plan.None
        )
        assertTrue(
            VisualAnchorFallback.plan("任意", emptyList(), true, 1.5f, 0.75f, 1080, 2400)
                is VisualAnchorFallback.Plan.None
        )
        assertTrue(
            VisualAnchorFallback.plan("任意", emptyList(), true, 0.25f, 0.75f, 0, 0)
                is VisualAnchorFallback.Plan.None
        )
    }

    @Test
    fun screenMappingIsExplicitAndRejectsInvalidSizes() {
        val pt = VisualAnchorFallback.toScreen(180f, 200f, 360, 800, 1080, 2400)
        assertNotNull(pt)
        assertEquals(540f, pt!!.first, 0.01f)
        assertEquals(600f, pt.second, 0.01f)
        assertNull(VisualAnchorFallback.toScreen(1f, 1f, 0, 0, 1080, 2400))
        assertNull(VisualAnchorFallback.toScreen(-1f, 1f, 360, 800, 1080, 2400))
        assertNull(VisualAnchorFallback.toScreen(400f, 1f, 360, 800, 1080, 2400))
    }

    @Test
    fun blankLabelNeverTaps() {
        assertTrue(
            VisualAnchorFallback.plan("", listOf(c("确定")), true, 0.5f, 0.5f, 1080, 2400)
                is VisualAnchorFallback.Plan.None
        )
    }

    @Test
    fun liveContractVerifyIsClean() {
        val issues = VisualAnchorFallback.verify()
        assertTrue("视觉回落契约自检不应有问题：$issues", issues.isEmpty())
        assertFalse(VisualAnchorFallback.MIN_SCORE < 0.5f)
    }
}
