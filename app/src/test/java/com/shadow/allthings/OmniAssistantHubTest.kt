package com.shadow.allthings

import com.shadow.allthings.assistant.AssistantCore
import com.shadow.allthings.assistant.HubOrgans
import com.shadow.allthings.assistant.OmniAssistantHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 助手中枢的五级路由测试：全部用假器官跑，不需要真机、不需要数据库。
 */
class OmniAssistantHubTest {

    private class FakeOrgans : HubOrgans {
        val pages = ArrayList<String>()
        val tools = ArrayList<Int>()
        var knowledge: ((String) -> String?)? = null
        var skill: ((String) -> String?)? = null
        var explore: ((String) -> String?)? = null

        override fun gotoPage(key: String): String? {
            pages.add(key)
            return "已切到「$key」页。"
        }

        override fun runTool(id: Int): String? {
            tools.add(id)
            return "工具 #$id 已下发。"
        }

        override fun selfCheck(): String = "自检完成。"

        override fun cleanUp(): String = "已释放画面缓存。"

        override fun vitals(): String = "电量 88%。"

        override fun captureScreen(): String = "已发起截屏授权。"

        override fun runSkillCard(goal: String): String? = skill?.invoke(goal)

        override fun runExplore(goal: String): String? = explore?.invoke(goal)

        override fun lookupKnowledge(query: String): String? = knowledge?.invoke(query)
    }

    private lateinit var organs: FakeOrgans

    @Before
    fun setUp() {
        AssistantCore.reset()
        OmniAssistantHub.cancel()
        OmniAssistantHub.organs = null
        organs = FakeOrgans()
        OmniAssistantHub.organs = organs
    }

    @Test
    fun 口语清洗去掉语气词并按同义词归一() {
        assertEquals("打开微信", AssistantCore.normalize("麻烦你帮我点开微信吧"))
        assertEquals("搜索协程", AssistantCore.normalize("帮我查一下协程啊"))
        assertEquals("点击开始游戏", AssistantCore.normalize("请点一下开始游戏，谢谢"))
    }

    @Test
    fun 只说动词会追问并在下一轮拼接执行() {
        val first = OmniAssistantHub.submit("搜索")
        assertTrue(first.pending)
        assertTrue(first.text.contains("要搜什么"))

        organs.knowledge = { query -> "命中：$query" }
        val second = OmniAssistantHub.submit("协程结构化并发")
        assertEquals(OmniAssistantHub.Level.KNOWLEDGE, second.level)
        assertTrue(second.text.contains("协程结构化并发"))
        assertNull(OmniAssistantHub.pendingQuestion())
    }

    @Test
    fun 取消能中断待办() {
        OmniAssistantHub.submit("打开")
        val reply = OmniAssistantHub.submit("算了")
        assertEquals(OmniAssistantHub.Level.DIALOGUE, reply.level)
        assertTrue(reply.text.contains("不做了"))
        assertNull(OmniAssistantHub.pendingQuestion())
    }

    @Test
    fun 肌肉记忆先于其它级别() {
        organs.skill = { goal -> "肌肉记忆命中：$goal" }
        val reply = OmniAssistantHub.submit("点外卖")
        assertEquals(OmniAssistantHub.Level.MUSCLE, reply.level)
    }

    @Test
    fun 纯打开指令不抢技能卡() {
        organs.skill = { "不该被调用" }
        // 没有 Android Context，系统设置与应用都拉不起来，最终应落到兜底而不是技能卡
        val reply = OmniAssistantHub.submit("打开一个根本不存在的应用xyz")
        assertTrue(reply.level != OmniAssistantHub.Level.MUSCLE)
    }

    @Test
    fun 器官调度能切到浏览器页() {
        val reply = OmniAssistantHub.submit("进入浏览器")
        assertEquals(OmniAssistantHub.Level.ORGAN, reply.level)
        assertEquals(listOf("browser"), organs.pages)
    }

    @Test
    fun 清理与体征走器官() {
        assertTrue(OmniAssistantHub.submit("清理一下缓存").text.contains("已释放"))
        assertTrue(OmniAssistantHub.submit("看看电量").text.contains("88%"))
    }

    @Test
    fun 工具箱直连() {
        val reply = OmniAssistantHub.submit("截屏")
        assertEquals(OmniAssistantHub.Level.ORGAN, reply.level) // 内部功能先命中
    }

    @Test
    fun 完全没听懂时给可执行的示例() {
        val reply = OmniAssistantHub.submit("嗯那个啥天气不错")
        assertTrue(reply.text.contains("接不住"))
    }

    @Test
    fun 事件总线记录每次问答() {
        val before = OmniAssistantHub.history().size
        OmniAssistantHub.submit("自检")
        assertTrue(OmniAssistantHub.history().size > before)
    }
}
