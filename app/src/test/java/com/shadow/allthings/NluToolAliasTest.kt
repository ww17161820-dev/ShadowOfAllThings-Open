package com.shadow.allthings

import com.shadow.allthings.dialog.NluEngine
import com.shadow.allthings.dialog.ShadowIntent
import com.shadow.allthings.dialog.SpeechFixups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 口语直连工具箱：说了动作名就该执行，而不是回一句"超出词典"。 */
class NluToolAliasTest {

    private val nlu = NluEngine()

    private fun toolId(text: String): String? {
        val r = nlu.parse(text)
        assertEquals("「$text」应判为工具直连，实际 ${r.intent}", ShadowIntent.TOOL_RUN, r.intent)
        return r.slot("tool")
    }

    @Test
    fun 截屏直达35() {
        assertEquals("35", toolId("截屏"))
        assertEquals("35", toolId("帮我截个图"))
    }

    @Test
    fun 回桌面能被理解() {
        // 动作编译器已能编出"回桌面"动作链，走哪条路都算听懂，只要不是 UNKNOWN
        assertTrue(nlu.parse("回桌面").intent != ShadowIntent.UNKNOWN)
    }

    @Test
    fun 通知栏直达33() {
        assertEquals("33", toolId("下拉通知栏"))
    }

    @Test
    fun 读屏能被理解() {
        assertTrue(nlu.parse("屏幕上写了什么").intent != ShadowIntent.UNKNOWN)
    }

    @Test
    fun 前台应用直达37() {
        assertEquals("37", toolId("现在什么应用"))
    }

    @Test
    fun 普通闲聊不误判为工具() {
        assertEquals(ShadowIntent.UNKNOWN, nlu.parse("今天天气怎么样").intent)
    }

    @Test
    fun 最近邻能给出候选() {
        val near = nlu.nearestTools("屏幕上有什么东西")
        assertTrue("应召回至少一个候选", near.isNotEmpty())
        assertEquals(1, near.first().first.id)
    }

    @Test
    fun 同音错字被纠正() {
        assertEquals("打开微信", SpeechFixups.fix("打开威信"))
        assertEquals("截屏", SpeechFixups.fix("接屏"))
        assertEquals("知识库", SpeechFixups.fix("知识裤"))
    }

    @Test
    fun 纠正不误伤正常字() {
        assertEquals("打开设置", SpeechFixups.fix("打开设置"))
    }
}
