package com.shadow.allthings

import com.shadow.allthings.bus.NerveBus
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.migrate.KnowledgeImage
import com.shadow.allthings.web.Readability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeCapabilitiesTest {

    // ---------- 网页正文提纯 ----------
    @Test
    fun `提纯丢弃脚本导航并保留长段落`() {
        val html = """
            <html><head><title>攻略标题</title>
            <script>var evil = '恶意脚本' ;</script>
            <style>.a{color:red}</style></head>
            <body><nav>首页 登录 注册</nav>
            <article><h1>第一步</h1>
            <p>这是一段足够长的正文内容，用来验证提纯逻辑会保留真正有价值的段落而不是导航。</p>
            <p>第二段同样足够长，包含具体操作步骤与注意事项，应当被完整保留下来供后续检索使用。</p>
            </article><footer>版权信息</footer></body></html>
        """.trimIndent()
        val art = Readability.extract(html)
        assertEquals("攻略标题", art.title)
        assertTrue(art.text.contains("足够长的正文内容"))
        assertTrue(art.text.contains("第二段同样足够长"))
        assertTrue(!art.text.contains("恶意脚本"))
        assertTrue(!art.text.contains("版权信息"))
        assertTrue(art.chars > 40)
    }

    @Test
    fun `JS 字符串还原处理转义`() {
        val raw = "\"<p>\\u4e2d\\u6587 \\\"引号\\\" \\n 换行</p>\""
        val text = Readability.fromJsString(raw)
        assertTrue(text.contains("中文"))
        assertTrue(text.contains("\"引号\""))
        assertTrue(text.contains("\n"))
    }

    @Test
    fun `空网页不崩且返回空正文`() {
        val art = Readability.extract("")
        assertEquals("", art.title)
        assertEquals(0, art.chars)
    }

    // ---------- 便携知识镜像 ----------
    private fun sampleSkill() = SkillCard(
        id = 7L, name = "打开微信扫一扫", goal = "扫码",
        keywords = listOf("扫码", "扫一扫"),
        steps = "[{\"type\":\"OPEN_APP\"}]",
        successCount = 3, failCount = 1, avgMs = 820,
        createdAt = 1_700_000_000_000, lastUsed = 1_700_000_100_000
    )

    private fun sampleEntry() = KnowledgeEntry(
        id = 9L, library = KnowledgeLibrary.SECURITY,
        title = "端口排查", stage = KnowledgeStage.values().first(),
        tags = listOf("排障"), content = "先用 netstat 看监听端口"
    )

    @Test
    fun `知识镜像加解密往返一致`() {
        val plain = KnowledgeImage.build(listOf(sampleSkill()), listOf(sampleEntry()))
        val sealed = KnowledgeImage.seal(plain, "shadow-pass")
        val payload = KnowledgeImage.open(sealed, "shadow-pass")
        assertNotNull(payload)
        assertEquals(1, payload!!.skills.size)
        assertEquals("打开微信扫一扫", payload.skills[0].name)
        assertEquals(listOf("扫码", "扫一扫"), payload.skills[0].keywords)
        assertEquals(1, payload.knowledge.size)
        assertEquals("端口排查", payload.knowledge[0].title)
    }

    @Test
    fun `口令错误解不开`() {
        val sealed = KnowledgeImage.seal(KnowledgeImage.build(listOf(sampleSkill()), emptyList()), "right-pass")
        assertNull(KnowledgeImage.open(sealed, "wrong-pass"))
    }

    @Test
    fun `被篡改的镜像校验失败`() {
        val sealed = KnowledgeImage.seal(KnowledgeImage.build(listOf(sampleSkill()), emptyList()), "pw-pass")
        sealed[sealed.size - 4] = (sealed[sealed.size - 4] + 7).toByte()
        assertNull(KnowledgeImage.open(sealed, "pw-pass"))
    }

    // ---------- 神经总线 ----------
    @Test
    fun `总线记录最后信号与在线模块`() {
        NerveBus.emit(NerveBus.Kind.ACTION, "test", "点了一下")
        assertEquals(NerveBus.Kind.ACTION, NerveBus.lastSignal?.kind)
        assertEquals("test", NerveBus.lastSignal?.source)
        NerveBus.attach("vision")
        assertTrue(NerveBus.onlineModules().contains("vision"))
        NerveBus.detach("vision")
        assertTrue(!NerveBus.onlineModules().contains("vision"))
    }
}
