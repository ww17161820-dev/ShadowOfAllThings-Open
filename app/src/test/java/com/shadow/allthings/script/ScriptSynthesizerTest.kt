package com.shadow.allthings.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 零大模型脚本合成：命中模板必须产出可执行代码，未命中必须老实返回 null。 */
class ScriptSynthesizerTest {

    @Test
    fun `时间类需求命中 Python 模板`() {
        val draft = ScriptSynthesizer.compose("现在几点了")
        assertNotNull(draft)
        assertEquals("python", draft!!.runtime)
        assertTrue(draft.code.contains("datetime"))
        assertEquals("时间日期", draft.template)
    }

    @Test
    fun `词频需求产出可运行 Python`() {
        val draft = ScriptSynthesizer.compose("帮我统计这段文字的词频")
        assertNotNull(draft)
        assertTrue(draft!!.code.contains("Counter"))
    }

    @Test
    fun `网页需求命中正文提纯模板`() {
        val draft = ScriptSynthesizer.compose("把这个网页的正文抓下来提纯")
        assertNotNull(draft)
        assertTrue(draft!!.code.contains("urllib"))
        assertTrue(draft.code.contains("(script|style)"))
    }

    @Test
    fun `明确要 js 时走 QuickJS 模板`() {
        val draft = ScriptSynthesizer.compose("用 js 求个表达式")
        assertNotNull(draft)
        assertEquals("js", draft!!.runtime)
    }

    @Test
    fun `未命中不伪造代码`() {
        assertNull(ScriptSynthesizer.compose("帮我写一个能破解对面 wifi 的脚本"))
        assertNull(ScriptSynthesizer.compose(""))
    }

    @Test
    fun `模板清单非空且不重复`() {
        val names = ScriptSynthesizer.templateNames
        assertTrue(names.size >= 10)
        assertEquals(names.size, names.distinct().size)
    }
}
