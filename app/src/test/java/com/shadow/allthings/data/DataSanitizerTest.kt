package com.shadow.allthings.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataSanitizerTest {

    @Test
    fun `剥除维基 HTML 标签残留`() {
        val s = DataSanitizer.cleanText("<div>南亚</div> <table style=\"width: 100%\"><tr><td>包括8个国家</td></tr></table>")
        assertEquals("南亚 包括8个国家", s.replace(Regex("\\s+"), " ").trim())
        assertFalse(s.contains("<div>"))
        assertFalse(s.contains("</table>"))
    }

    @Test
    fun `剥除整页 HTML 文档声明与注释`() {
        val s = DataSanitizer.cleanText("<!DOCTYPE html>\n<html><!-- 注释 --><body><h1>城市：波士顿</h1></body></html>")
        assertEquals("城市：波士顿", s.replace(Regex("\\s+"), " ").trim())
        assertFalse(s.contains("DOCTYPE"))
        assertFalse(s.contains("<!--"))
    }

    @Test
    fun `HTML 实体解码成正常字符`() {
        assertEquals("A & B <C> 你好", DataSanitizer.cleanText("A &amp; B &lt;C&gt; &#20320;&#22909;"))
        assertEquals("疑問驚嘆號", DataSanitizer.cleanText("疑問驚嘆號&nbsp;").trim())
    }

    @Test
    fun `标点连打压平`() {
        assertEquals("真的吗！", DataSanitizer.cleanText("真的吗！！！！"))
        assertEquals("好的，", DataSanitizer.cleanText("好的，，，，"))
    }

    @Test
    fun `控制字符清除但保留换行`() {
        assertEquals("第一行\n第二行", DataSanitizer.cleanText("第一行\u0001\u0002\n第二行\u0007"))
    }

    @Test
    fun `少量损坏字符逐条修复保留而不是整行丢弃`() {
        assertFalse(DataSanitizer.isPureGarbage("这里\uFFFD有\uFFFD损坏"))
        assertEquals("这里有损坏", DataSanitizer.cleanText("这里\uFFFD有\uFFFD损坏"))
        assertFalse(DataSanitizer.isPureGarbage("文本\u0003含控制符"))
        assertEquals("文本含控制符", DataSanitizer.cleanText("文本\u0003含控制符"))
        assertFalse(DataSanitizer.isPureGarbage("这是完全正常的一段中文知识正文。"))
        assertFalse(DataSanitizer.isPureGarbage("第一点———第二点：正常中文破折号不是乱码"))
    }

    @Test
    fun `纯乱码垃圾碎片才删除`() {
        assertTrue(DataSanitizer.isPureGarbage("ä¸­æ–‡ 乱码"))
        assertEquals("", DataSanitizer.cleanText("ä¸­æ–‡"))
        assertEquals(0.0, DataSanitizer.qualityFactor("ä¸­æ–‡"), 0.0001)
    }

    @Test
    fun `模板占位符识别并降权`() {
        assertTrue(DataSanitizer.hasPlaceholder("專案實作紀錄：{專案名稱}"))
        assertTrue(DataSanitizer.hasPlaceholder("TODO: Complete the explanation"))
        assertEquals(0.4, DataSanitizer.qualityFactor("示例：{名称}"), 0.0001)
        assertEquals(1.0, DataSanitizer.qualityFactor("修复后的正常正文"), 0.0001)
        assertEquals(1.0, DataSanitizer.qualityFactor("规范条目正文"), 0.0001)
    }

    @Test
    fun `技术占位符与泛型不是 HTML 标签 必须原样保留`() {
        val s = "ssh -p <port> -i <key> <user>@<host> \"<command>\"；topic/<device>/cmd；<groupId>"
        assertEquals(s, DataSanitizer.cleanText(s, preserveCode = true))
        assertEquals("List<T> 与 <id> <name> <url> 不能丢", DataSanitizer.cleanText("List<T> 与 <id> <name> <url> 不能丢"))
    }

    @Test
    fun `代码缩进与行内对齐空格必须保留`() {
        val code = "def run():\n    steps = CARD[\"sop_steps\"]\n    checks = [{\"step\": i + 1, \"done\": False}]\n    return checks"
        assertEquals(code, DataSanitizer.cleanText(code, preserveCode = true))
        assertEquals(code, DataSanitizer.cleanText(code))
    }

    @Test
    fun `正常正文不会被净化改写`() {
        val s = "牛顿第二定律：物体的加速度与所受合外力成正比，与质量成反比。"
        assertEquals(s, DataSanitizer.cleanText(s))
    }
}
