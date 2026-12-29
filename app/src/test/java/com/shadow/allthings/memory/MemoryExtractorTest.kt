package com.shadow.allthings.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 记忆抽取器：只记明确陈述，不猜；这层是纯函数，可直接跑 JVM 单测。 */
class MemoryExtractorTest {

    @Test
    fun `抽取偏好事实`() {
        val drafts = MemoryExtractor.extract("我喜欢安静一点的环境")
        assertTrue(drafts.any { it.kind == MemoryKind.PREFERENCE && it.value == "安静一点的环境" })
    }

    @Test
    fun `抽取联系人但排除设置等非人名`() {
        val drafts = MemoryExtractor.extract("给张三发消息说晚点到")
        assertTrue(drafts.any { it.kind == MemoryKind.CONTACT && it.subject == "张三" })
        val falsePositive = MemoryExtractor.extract("找设置一下")
        assertFalse(falsePositive.any { it.kind == MemoryKind.CONTACT })
    }

    @Test
    fun `指令归一化去掉客套与标点`() {
        assertEquals("打开设置", MemoryExtractor.normalizeCommand("请帮我打开设置。"))
        assertEquals("明天8点提醒我", MemoryExtractor.normalizeCommand("麻烦明天8点提醒我！"))
        assertNull(MemoryExtractor.normalizeCommand("嗯"))
    }

    @Test
    fun `关键词二元切分与英文整词`() {
        val tokens = MemoryExtractor.keywords("打开微信 MQTT")
        assertTrue(tokens.contains("微信"))
        assertTrue(tokens.contains("mqtt"))
        assertFalse(tokens.contains("打"))
    }

    @Test
    fun `相关度 联系人高于经验且无关为零`() {
        val query = MemoryExtractor.keywords("给张三发消息").toSet()
        val contact = MemoryItem(kind = MemoryKind.CONTACT, subject = "张三", value = "张三", hits = 1)
        val exp = MemoryItem(kind = MemoryKind.EXPERIENCE, subject = "给张三发消息", value = "打开微信 → 搜索", hits = 1)
        val unrelated = MemoryItem(kind = MemoryKind.PREFERENCE, subject = "喜欢", value = "安静", hits = 9)
        assertTrue(MemoryExtractor.score(query, contact) > MemoryExtractor.score(query, exp))
        assertEquals(0, MemoryExtractor.score(query, unrelated))
    }
}
