package com.shadow.allthings.model

import com.shadow.allthings.data.ActionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结构化协议门禁：模型输出必须是可校验的三段式 JSON，
 * 无引用必须明示“以下是我的推断”，未知动作必须丢弃，坏 JSON 必须失败。
 */
class ModelProtocolTest {

    @Test
    fun `合法三段式JSON被完整解析`() {
        val raw = """
            {"say":"微信已打开，接下来点搜索。","plan":[{"type":"OPEN_APP","target":"微信","expect":"进入微信首页"},{"type":"TAP_TEXT","target":"搜索"}],"citations":[1,2]}
        """.trimIndent()
        val answer = ModelProtocol.parse(raw)
        assertTrue(answer.error, answer.ok)
        assertEquals("微信已打开，接下来点搜索。", answer.say)
        assertEquals(2, answer.steps.size)
        assertEquals(ActionType.OPEN_APP, answer.steps[0].type)
        assertEquals("微信", answer.steps[0].target)
        assertEquals("进入微信首页", answer.steps[0].expect)
        assertEquals(listOf(1, 2), answer.citations)
        assertFalse(answer.inferred)
    }

    @Test
    fun `无引用回答必须明示是推断`() {
        val raw = """{"say":"这类闪退多半是缓存损坏。","plan":[],"citations":[]}"""
        val answer = ModelProtocol.parse(raw)
        assertTrue(answer.ok)
        assertTrue(answer.inferred)
        assertTrue(answer.say.startsWith(ModelProtocol.INFERENCE_MARK))
    }

    @Test
    fun `代码块包裹的JSON也能抠出来`() {
        val raw = "好的，结果如下：\n```json\n{\"say\":\"已找到答案\",\"plan\":[],\"citations\":[3]}\n```\n以上。"
        val answer = ModelProtocol.parse(raw)
        assertTrue(answer.error, answer.ok)
        assertEquals("已找到答案", answer.say)
        assertEquals(listOf(3), answer.citations)
    }

    @Test
    fun `未知动作类型被丢弃而不是照单执行`() {
        val raw = """{"say":"试一下","plan":[{"type":"FORMAT_DISK","target":"/data"},{"type":"点击","target":"确定"}],"citations":[1]}"""
        val answer = ModelProtocol.parse(raw)
        assertTrue(answer.ok)
        assertEquals(1, answer.steps.size)
        assertEquals(ActionType.TAP_TEXT, answer.steps[0].type)
        assertEquals("确定", answer.steps[0].target)
    }

    @Test
    fun `动作数量受上限约束`() {
        val plan = (1..20).joinToString(",") { "{\"type\":\"WAIT\",\"target\":\"$it\"}" }
        val answer = ModelProtocol.parse("""{"say":"长流程","plan":[$plan],"citations":[1]}""", maxSteps = 5)
        assertTrue(answer.ok)
        assertEquals(5, answer.steps.size)
    }

    @Test
    fun `坏JSON与空say都按失败处理`() {
        assertFalse(ModelProtocol.parse("我直接说一段话，没有 JSON").ok)
        assertEquals("PROTOCOL_INVALID", ModelProtocol.parse("没有 JSON").error)
        assertFalse(ModelProtocol.parse("""{"plan":[{"type":"WAIT"}]}""").ok)
        assertEquals("SAY_MISSING", ModelProtocol.parse("""{"plan":[]}""").error)
        assertFalse(ModelProtocol.parse("   ").ok)
    }

    @Test
    fun `JSON字符串里的花括号不会截断提取`() {
        val raw = """{"say":"模板是 {\"a\":1} 这种","plan":[],"citations":[1]}"""
        val json = ModelProtocol.extractJson(raw)
        assertNotNull(json)
        assertEquals(raw, json)
        assertTrue(ModelProtocol.parse(raw).say.contains("{\"a\":1}"))
    }

    @Test
    fun `动作别名与非法类型`() {
        assertEquals(ActionType.TAP_TEXT, ModelProtocol.toActionType("点击"))
        assertEquals(ActionType.INPUT_TEXT, ModelProtocol.toActionType("输入"))
        assertEquals(ActionType.BACK, ModelProtocol.toActionType("back"))
        assertNull(ModelProtocol.toActionType("SELF_DESTRUCT"))
    }

    @Test
    fun `提示词携带证据编号与槽位`() {
        val prompt = ModelProtocol.userPrompt(
            question = "帮我查一下闪退",
            slots = mapOf("app" to "微信"),
            citations = listOf(Citation(1, "闪退排障", "排障体系", "先清缓存"))
        )
        assertTrue(prompt.contains("[1] 闪退排障"))
        assertTrue(prompt.contains("app=微信"))
        assertTrue(prompt.contains("用户这句话：帮我查一下闪退"))
        assertTrue(ModelProtocol.systemPrompt("偏好简洁").contains("偏好简洁"))
    }
}
