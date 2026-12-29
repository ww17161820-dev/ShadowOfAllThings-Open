package com.shadow.allthings.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 偏好记忆与屏幕上下文的纯逻辑仿真（JVM，无 Android 依赖）。 */
class PreferenceMemoryTest {

    @Test
    fun `抽取我叫`() {
        val item = PreferenceMemory.extract("你好，我叫李雷，以后多多关照")
        assertEquals("我叫", item?.key)
        assertEquals("李雷", item?.value)
    }

    @Test
    fun `抽取我喜欢并保留动词`() {
        val item = PreferenceMemory.extract("我喜欢跑步和爬山")
        assertEquals("我喜欢", item?.key)
        assertTrue(item?.value?.startsWith("我喜欢") == true)
    }

    @Test
    fun `过短句子不抽取`() {
        assertNull(PreferenceMemory.extract("好的"))
    }

    @Test
    fun `无规则命中返回空`() {
        assertNull(PreferenceMemory.extract("今天天气不错，出去走走"))
    }

    @Test
    fun `屏幕意图识别`() {
        assertTrue(com.shadow.allthings.assistant.ScreenContext.isScreenQuery("这个页面写的什么"))
        assertTrue(com.shadow.allthings.assistant.ScreenContext.isScreenQuery("刚才那个提示是什么意思"))
        assertFalse(com.shadow.allthings.assistant.ScreenContext.isScreenQuery("打开蓝牙"))
    }

    @Test
    fun `低电量提醒只在未充电且冷却后触发`() {
        val now = 100_000_000_000L
        assertTrue(com.shadow.allthings.care.ProactiveWatcher.lowBatteryNudge(15, false, 0, now))
        assertFalse(com.shadow.allthings.care.ProactiveWatcher.lowBatteryNudge(15, true, 0, now))
        assertFalse(com.shadow.allthings.care.ProactiveWatcher.lowBatteryNudge(50, false, 0, now))
        assertFalse(com.shadow.allthings.care.ProactiveWatcher.lowBatteryNudge(15, false, now - 1000, now))
    }

    @Test
    fun `久未互动提醒受冷却约束`() {
        val now = 100_000_000L
        val threeHours = 3 * 60 * 60 * 1000L
        assertTrue(com.shadow.allthings.care.ProactiveWatcher.quietNudge(now - threeHours - 1, 0, now))
        assertFalse(com.shadow.allthings.care.ProactiveWatcher.quietNudge(now - 1000, 0, now))
        assertFalse(com.shadow.allthings.care.ProactiveWatcher.quietNudge(0, 0, now))
    }
}
