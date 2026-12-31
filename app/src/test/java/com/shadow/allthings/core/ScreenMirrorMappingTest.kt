package com.shadow.allthings.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 小窗同步映射单测：小窗里点哪里，真机就点哪里。
 * 覆盖等比缩放、居中留黑反算、黑边不注入、非法参数、边界钳制。
 */
class ScreenMirrorMappingTest {

    @Test
    fun sameSizeWindowMapsOneToOne() {
        val p = ScreenMirrorMapping.map(1080f, 2400f, 1080, 2400, 300f, 700f)!!
        assertEquals(300f, p.first, 0.01f)
        assertEquals(700f, p.second, 0.01f)
    }

    @Test
    fun windowCenterMapsToScreenCenter() {
        // 小窗 92×68dp @2x = 184×136px；整屏 1080×2400（等比 Fit：高撑满、左右留黑）
        val p = ScreenMirrorMapping.map(184f, 136f, 1080, 2400, 92f, 68f)!!
        assertEquals(540f, p.first, 0.5f)
        assertEquals(1200f, p.second, 0.5f)
    }

    @Test
    fun letterboxClickIsIgnored() {
        // 上面小窗左右各留黑约 61px，点在最左侧黑边里 → 不注入
        assertNull(ScreenMirrorMapping.map(184f, 136f, 1080, 2400, 5f, 68f))
        assertNull(ScreenMirrorMapping.map(184f, 136f, 1080, 2400, 180f, 68f))
    }

    @Test
    fun portraitFrameInLandscapeWindowKeepsCenter() {
        val p = ScreenMirrorMapping.map(400f, 200f, 1080, 2400, 200f, 100f)!!
        assertEquals(540f, p.first, 0.5f)
        assertEquals(1200f, p.second, 0.5f)
    }

    @Test
    fun cornersMapToScreenEdges() {
        val w = 184f
        val h = 136f
        val scale = minOf(w / 1080f, h / 2400f)
        val ox = (w - 1080f * scale) / 2f
        val eps = 0.001f
        val topLeft = ScreenMirrorMapping.map(w, h, 1080, 2400, ox + eps, eps)!!
        assertEquals(0f, topLeft.first, 1.5f)
        assertEquals(0f, topLeft.second, 1.5f)
        val bottomRight = ScreenMirrorMapping.map(
            w, h, 1080, 2400, ox + 1080f * scale - eps, 2400f * scale - eps
        )!!
        assertEquals(1079f, bottomRight.first, 1.5f)
        assertEquals(2399f, bottomRight.second, 1.5f)
    }

    @Test
    fun invalidParametersReturnNull() {
        assertNull(ScreenMirrorMapping.map(0f, 100f, 1080, 2400, 1f, 1f))
        assertNull(ScreenMirrorMapping.map(100f, 0f, 1080, 2400, 1f, 1f))
        assertNull(ScreenMirrorMapping.map(100f, 100f, 0, 2400, 1f, 1f))
        assertNull(ScreenMirrorMapping.map(100f, 100f, 1080, 0, 1f, 1f))
    }
}
