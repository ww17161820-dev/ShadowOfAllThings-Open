package com.shadow.allthings.dialog

import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.model.ChatRequest
import com.shadow.allthings.model.ChatRuntime
import com.shadow.allthings.model.ModelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 大脑路由门禁：模型可用才接管，任何异常/协议不合规都必须回落规则大脑，且打断必须 ≤100ms。
 */
class ModelBrainTest {

    private class FakeLocal : Brain {
        var calls = 0
        override fun reply(input: String): BrainReply {
            calls++
            return BrainReply("本地兜底：$input", ShadowIntent.UNKNOWN, source = "local")
        }

        override fun parseForUi(input: String): NluResult =
            NluResult(ShadowIntent.SEARCH_KB, 0.8, mapOf("query" to input), input)

        override fun pendingQuestion(): String? = null

        override fun resetDialogue() {}
    }

    private class ScriptedRuntime(
        private val output: String,
        private val broken: Boolean = false
    ) : ChatRuntime {
        var requests = 0
        override val label: String get() = "scripted"
        override fun complete(request: ChatRequest): String {
            requests++
            if (broken) throw IllegalStateException("boom")
            return output
        }

        override fun stream(request: ChatRequest, onDelta: (String) -> Unit, isCancelled: () -> Boolean): String {
            requests++
            if (broken) throw IllegalStateException("boom")
            onDelta(output)
            return output
        }
    }

    private class SlowRuntime : ChatRuntime {
        override val label: String get() = "slow"
        @Volatile var startedAt = 0L
        @Volatile var stoppedAt = 0L
        override fun complete(request: ChatRequest): String = ""
        override fun stream(request: ChatRequest, onDelta: (String) -> Unit, isCancelled: () -> Boolean): String {
            startedAt = System.currentTimeMillis()
            while (System.currentTimeMillis() - startedAt < 3_000) {
                if (isCancelled()) {
                    stoppedAt = System.currentTimeMillis()
                    break
                }
                onDelta("字")
                Thread.sleep(5)
            }
            return ""
        }
    }

    private val entries = listOf(
        KnowledgeEntry(1, KnowledgeLibrary.TROUBLESHOOTING, "应用闪退排障", KnowledgeStage.L2, listOf("闪退"), "先清缓存再复现", source = "排障体系"),
        KnowledgeEntry(2, KnowledgeLibrary.TROUBLESHOOTING, "协程结构化并发", KnowledgeStage.L3, listOf("协程"), "用 supervisorScope 隔离失败", source = "知识库")
    )

    private fun brain(
        runtime: ChatRuntime,
        enabled: Boolean = true,
        baseUrl: String = "http://127.0.0.1:8080",
        local: FakeLocal = FakeLocal()
    ): ModelBrain = ModelBrain(
        local = local,
        recall = { _, _ -> entries },
        config = { ModelConfig(enabled = enabled, baseUrl = baseUrl, model = "qwen0.6b") },
        runtimeFactory = { runtime }
    )

    @Test
    fun `未启用模型时直接走本地规则大脑`() {
        val runtime = ScriptedRuntime("""{"say":"模型说的","plan":[],"citations":[1]}""")
        val local = FakeLocal()
        val reply = brain(runtime, enabled = false, local = local).reply("你好")
        assertEquals(1, local.calls)
        assertEquals(0, runtime.requests)
        assertTrue(reply.text.startsWith("本地兜底"))
        assertEquals("local", reply.source)
    }

    @Test
    fun `启用但未配置地址时回落且不发请求`() {
        val runtime = ScriptedRuntime("""{"say":"模型说的","plan":[],"citations":[1]}""")
        val reply = brain(runtime, baseUrl = "").reply("你好")
        assertEquals(0, runtime.requests)
        assertTrue(reply.text.startsWith("本地兜底"))
    }

    @Test
    fun `合法模型输出接管回答并带回引用与动作`() {
        val runtime = ScriptedRuntime(
            """{"say":"先清缓存再复现。","plan":[{"type":"OPEN_APP","target":"设置","expect":"进入设置"}],"citations":[1]}"""
        )
        val model = brain(runtime)
        val reply = model.reply("应用闪退怎么办")
        assertEquals("先清缓存再复现。", reply.text)
        assertEquals("model", reply.source)
        assertEquals(1, reply.citations.size)
        assertEquals("应用闪退排障", reply.citations[0].title)
        assertEquals(1, reply.actions.size)
        assertEquals(ShadowIntent.SEARCH_KB, reply.intent)
        assertTrue(model.lastRoute().startsWith("model:"))
    }

    @Test
    fun `模型无引用时回答被标记为推断`() {
        val reply = brain(ScriptedRuntime("""{"say":"大概是缓存问题。","plan":[],"citations":[]}"""))
            .reply("为什么闪退")
        assertTrue(reply.text.startsWith(com.shadow.allthings.model.ModelProtocol.INFERENCE_MARK))
        assertEquals("model", reply.source)
    }

    @Test
    fun `协议不合规与推理异常都回落本地大脑`() {
        val local = FakeLocal()
        val badProtocol = brain(ScriptedRuntime("我觉得是缓存问题，直接说结论。"), local = local)
        assertTrue(badProtocol.reply("为什么闪退").text.startsWith("本地兜底"))
        assertTrue(badProtocol.lastRoute().contains("PROTOCOL"))

        val broken = brain(ScriptedRuntime("", broken = true), local = local)
        assertTrue(broken.reply("为什么闪退").text.startsWith("本地兜底"))
        assertTrue(broken.lastRoute().contains("MODEL_ERROR"))
        assertEquals(2, local.calls)
    }

    @Test
    fun `流式增量回调与打断在100毫秒内生效`() {
        val slow = SlowRuntime()
        val model = brain(slow)
        val deltas = java.util.concurrent.atomic.AtomicInteger(0)
        var result: BrainReply? = null
        val worker = Thread {
            result = model.replyStreaming("讲个长答案") { deltas.incrementAndGet() }
        }
        worker.start()
        val waitUntil = System.currentTimeMillis() + 2_000
        while (slow.startedAt == 0L && System.currentTimeMillis() < waitUntil) {
            Thread.sleep(5)
        }
        assertTrue("推理端未启动", slow.startedAt > 0L)
        val bargeAt = System.currentTimeMillis()
        assertTrue("流式生成期间打断必须返回 true", model.bargeIn())
        worker.join(3_000)
        assertFalse("打断后线程必须退出", worker.isAlive)
        assertTrue("打断后必须已停止读取", slow.stoppedAt > 0L)
        assertTrue("打断延迟 ${slow.stoppedAt - bargeAt}ms 超过 100ms", slow.stoppedAt - bargeAt <= 100)
        assertTrue(deltas.get() > 0)
        // 打断属于未完成回答：必须回落规则大脑，不能把半截内容当结果
        assertTrue(result!!.text.startsWith("本地兜底"))
        assertTrue(model.lastRoute().contains("BARGE_IN"))
        assertFalse(model.bargeIn())
    }
}
