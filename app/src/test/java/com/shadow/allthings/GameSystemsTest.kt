package com.shadow.allthings

import com.shadow.allthings.game.HidMapper
import com.shadow.allthings.game.MultiDisplayController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 游戏底层系统 ⑥ 的纯逻辑单测：HID 映射与虚拟屏尺寸夹取。
 * 真机 VirtualDisplay / Shizuku 需要系统授权，单测只覆盖可判定的部分。
 */
class GameSystemsTest {

    @Test
    fun hid_lookup_ignores_case_and_space() {
        assertNotNull(HidMapper.lookup("a"))
        assertNotNull(HidMapper.lookup(" START "))
        assertEquals("技能一", HidMapper.lookup("x")?.action)
        assertNull(HidMapper.lookup(""))
        assertNull(HidMapper.lookup("Z9"))
    }

    @Test
    fun hid_keys_are_unique() {
        val keys = HidMapper.bindings().map { it.key.lowercase() }
        assertEquals(keys.size, keys.distinct().size)
    }

    @Test
    fun hid_mapping_stays_inside_screen() {
        val binding = HidMapper.Binding("T", "测试", 1.4f, -0.3f)
        val point = HidMapper.toScreen(binding, 1920, 1080)
        assertEquals(1919, point.first)
        assertEquals(0, point.second)
        assertEquals(0 to 0, HidMapper.toScreen(binding, 0, 0))
    }

    @Test
    fun virtual_display_size_is_clamped_and_even() {
        val small = MultiDisplayController.sanitize(10, 10, 10)
        assertEquals(320, small.width)
        assertEquals(320, small.height)
        assertEquals(120, small.dpi)

        val huge = MultiDisplayController.sanitize(9999, 9999, 9999)
        assertEquals(3840, huge.width)
        assertEquals(3840, huge.height)
        assertEquals(640, huge.dpi)

        val odd = MultiDisplayController.sanitize(1281, 721, 240)
        assertEquals(0, odd.width % 2)
        assertEquals(0, odd.height % 2)
        assertTrue(odd.width in 320..3840)
    }
}
