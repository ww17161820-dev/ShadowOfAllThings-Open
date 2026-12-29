package com.shadow.allthings

import com.shadow.allthings.dialog.NluEngine
import com.shadow.allthings.dialog.ShadowIntent
import com.shadow.allthings.data.KnowledgeLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NluEngineTest {

    private val nlu = NluEngine()

    @Test
    fun `打开应用组合句被识别为屏幕动作`() {
        val result = nlu.parse("打开设置然后点击搜索再输入你好")
        assertEquals(ShadowIntent.OPEN_APP, result.intent)
        assertEquals("设置", result.slot("app"))
    }

    @Test
    fun `知识库检索能识别库与查询词`() {
        val result = nlu.parse("查一下知识库：应用闪退")
        assertEquals(ShadowIntent.SEARCH_KB, result.intent)
        assertEquals(KnowledgeLibrary.TROUBLESHOOTING.key, result.slot("library"))
        assertEquals("应用闪退", result.slot("query"))
    }

    @Test
    fun `中文时间抽取_晚上九点半`() {
        assertEquals("21:30", nlu.extractTime("每天晚上九点半提醒我"))
        assertEquals("08:05", nlu.extractTime("早上八点零五分"))
        assertEquals("20:00", nlu.extractTime("晚上8点"))
    }

    @Test
    fun `定时意图带时间槽`() {
        val result = nlu.parse("每天 8:30 执行早报")
        assertEquals(ShadowIntent.SCHEDULE, result.intent)
        assertEquals("08:30", result.slot("time"))
    }

    @Test
    fun `局域网扫描意图`() {
        assertEquals(ShadowIntent.SCAN_LAN, nlu.parse("扫描局域网设备").intent)
        assertEquals(
            ShadowIntent.DEVICE_PROBE,
            nlu.parse("连接 192.168.1.10:8123").intent
        )
    }

    @Test
    fun `脚本意图带运行时`() {
        val result = nlu.parse("用 python 打印当前时间")
        assertEquals(ShadowIntent.SCRIPT, result.intent)
        assertEquals("python", result.slot("runtime"))
    }

    @Test
    fun `自我介绍与帮助`() {
        assertEquals(ShadowIntent.SELF_INTRO, nlu.parse("你是谁").intent)
        assertEquals(ShadowIntent.HELP, nlu.parse("你能做什么").intent)
        assertEquals(ShadowIntent.STATUS, nlu.parse("自检").intent)
    }

    @Test
    fun `高危清库意图`() {
        val result = nlu.parse("清空记忆")
        assertEquals(ShadowIntent.CLEAR_MEMORY, result.intent)
        assertTrue(result.confidence > 0.9)
    }
}
