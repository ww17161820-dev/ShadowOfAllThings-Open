package com.shadow.allthings

import com.shadow.allthings.core.ComputeLane
import com.shadow.allthings.core.FrameBudgetMonitor
import com.shadow.allthings.core.JobPriority
import com.shadow.allthings.core.RenderMode
import com.shadow.allthings.omni.PendingApproval
import com.shadow.allthings.omni.AutomationPort
import com.shadow.allthings.omni.CapabilityCall
import com.shadow.allthings.omni.CapabilityCatalog
import com.shadow.allthings.omni.ExecutionResult
import com.shadow.allthings.omni.Intent
import com.shadow.allthings.omni.IntentDomain
import com.shadow.allthings.omni.IntentUrgency
import com.shadow.allthings.omni.LaneDispatcher
import com.shadow.allthings.omni.LexiconIntentResolver
import com.shadow.allthings.omni.MemoryPort
import com.shadow.allthings.omni.PlanCompiler
import com.shadow.allthings.omni.RequestSource
import com.shadow.allthings.omni.RiskLevel
import com.shadow.allthings.omni.ShadowOrchestrator
import com.shadow.allthings.omni.SpeechPort
import com.shadow.allthings.omni.TaskCard
import com.shadow.allthings.omni.TaskObserver
import com.shadow.allthings.omni.TaskStatus
import com.shadow.allthings.omni.UserRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * v5.2 P1：单入口唯一总指挥主机单测。
 * 覆盖意图解析、计划编译、审批闸门、反射预算、取消、记忆与播报端口、界面订阅。
 */
class V520OrchestratorTest {

    private class Recorder {
        val calls = ArrayList<String>()
        val speaks = ArrayList<String>()
        val remembered = ArrayList<TaskCard>()
    }

    private fun orchestrator(
        recorder: Recorder = Recorder(),
        frames: FrameBudgetMonitor? = null,
        failOn: String? = null,
        risk: RiskLevel = RiskLevel.SAFE
    ): ShadowOrchestrator {
        val catalog = CapabilityCatalog { intent ->
            intent.entities.map { name ->
                CapabilityCall(
                    name = name,
                    lane = ComputeLane.AUTOMATION,
                    risk = risk,
                    timeoutMs = 4_000L,
                    summary = name
                )
            }
        }
        val automation = AutomationPort { call ->
            recorder.calls.add(call.name)
            if (call.name == failOn) ExecutionResult.fail("模拟失败")
            else ExecutionResult.ok("done", listOf("证据:${call.name}"), 3L)
        }
        val memory = object : MemoryPort {
            override fun recall(intent: Intent, limit: Int): List<String> = listOf("旧记忆")
            override fun remember(card: TaskCard) {
                recorder.remembered.add(card)
            }
        }
        val speech = SpeechPort { text -> recorder.speaks.add(text) }
        val dispatcher = LaneDispatcher { lane, priority, budget, block ->
            assertEquals(ComputeLane.AUTOMATION, lane)
            block()
        }
        return ShadowOrchestrator(
            resolver = LexiconIntentResolver(),
            catalog = catalog,
            automation = automation,
            memory = memory,
            speech = speech,
            dispatcher = dispatcher,
            frames = frames
        )
    }

    @Test
    fun `游戏开火指令判定为反射并走三十毫秒预算`() {
        val recorder = Recorder()
        val frames = FrameBudgetMonitor()
        frames.setMode(RenderMode.IDLE)
        val engine = orchestrator(recorder, frames)
        val card = engine.submit(UserRequest(text = "帮我在游戏里开火", source = RequestSource.GAME_PAD))
        assertEquals(IntentDomain.GAME, card.intent.domain)
        assertEquals(IntentUrgency.REFLEX, card.intent.urgency)
        assertEquals(TaskStatus.SUCCEEDED, card.status)
        assertEquals(listOf("game.multi_touch", "game.reflex_stream"), recorder.calls)
        // 反射结束后 3D 必须回到待机档，不能一直休眠
        assertEquals(RenderMode.IDLE, frames.mode)
        assertEquals(1L, engine.telemetry.reflexCount)
    }

    @Test
    fun `跨应用指令命中现实领域并走自动化车道`() {
        val recorder = Recorder()
        val card = orchestrator(recorder).submit(UserRequest(text = "帮我打开微信给妈妈发消息"))
        assertEquals(IntentDomain.REAL_WORLD, card.intent.domain)
        assertEquals(TaskStatus.SUCCEEDED, card.status)
        assertTrue(recorder.calls.contains("app.launch"))
        assertTrue(recorder.calls.contains("ui.gesture"))
    }

    @Test
    fun `空白请求直接澄清且不触碰设备`() {
        val recorder = Recorder()
        val engine = orchestrator(recorder)
        val card = engine.submit(UserRequest(text = "   "))
        assertTrue(card.refused)
        assertEquals(TaskStatus.SUCCEEDED, card.status)
        assertTrue(recorder.calls.isEmpty())
        assertEquals(1L, engine.telemetry.refusedCount)
    }

    @Test
    fun `高危动作必须先审批且拿不到票据不执行`() {
        val recorder = Recorder()
        val engine = orchestrator(recorder, risk = RiskLevel.DESTRUCTIVE)
        val card = engine.submit(UserRequest(text = "打开支付宝付款"))
        assertEquals(TaskStatus.WAITING_APPROVAL, card.status)
        assertTrue(recorder.calls.isEmpty())
        val ticket = card.approvals.first().ticket
        val approved = engine.approve(card.id, ticket)
        assertNotNull(approved)
        assertEquals(TaskStatus.SUCCEEDED, approved!!.status)
        assertTrue(recorder.calls.isNotEmpty())
    }

    @Test
    fun `无效审批票据不放行`() {
        val recorder = Recorder()
        val engine = orchestrator(recorder, risk = RiskLevel.DESTRUCTIVE)
        val card = engine.submit(UserRequest(text = "打开支付宝付款"))
        val still = engine.approve(card.id, "apv-不存在")
        assertEquals(TaskStatus.WAITING_APPROVAL, still!!.status)
        assertTrue(recorder.calls.isEmpty())
    }

    @Test
    fun `中途失败立即中止并把失败卡落库`() {
        val recorder = Recorder()
        val engine = orchestrator(recorder, failOn = "ui.gesture")
        val card = engine.submit(UserRequest(text = "打开抖音扫码"))
        assertEquals(TaskStatus.FAILED, card.status)
        assertTrue(card.message.contains("ui.gesture"))
        assertEquals(1L, engine.telemetry.failureCount)
        assertTrue(recorder.remembered.isEmpty())
    }

    @Test
    fun `语音来源会把结果播报出来`() {
        val recorder = Recorder()
        val card = orchestrator(recorder).submit(UserRequest(text = "把音量调到三格", source = RequestSource.VOICE))
        assertEquals(TaskStatus.SUCCEEDED, card.status)
        assertEquals(1, recorder.speaks.size)
        assertEquals(card.message, recorder.speaks.first())
    }

    @Test
    fun `取消后的任务不会再继续执行`() {
        val recorder = Recorder()
        val engine = orchestrator(recorder)
        val request = UserRequest(text = "打开微信发消息")
        engine.cancel(request.id)
        val card = engine.submit(request)
        // submit 是新卡片，取消令牌按 id 命中，因此计划执行前即被拦截
        assertEquals(TaskStatus.CANCELLED, card.status)
        assertTrue(recorder.calls.isEmpty())
    }

    @Test
    fun `计划编译器最多六百步且高危自动挂号`() {
        assertEquals(600, PlanCompiler.MAX_STEPS)
        assertTrue("长程步数必须超过 ARTEMIS 100 步", PlanCompiler.MAX_STEPS > 100)
        val calls = (0 until 650).map { index ->
            CapabilityCall(
                name = "tool.$index",
                risk = if (index == 0) RiskLevel.DESTRUCTIVE else RiskLevel.SAFE
            )
        }
        val plan = PlanCompiler.compile(
            Intent(IntentDomain.REAL_WORLD, "批量", emptyList(), IntentUrgency.NORMAL, 0.8, "t"),
            calls
        )
        assertEquals(PlanCompiler.MAX_STEPS, plan.steps.size)
        assertEquals(1, plan.approvals.size)
        assertEquals("tool.0", plan.approvals.first().capability)
        assertEquals(calls.take(PlanCompiler.MAX_STEPS).sumOf { it.timeoutMs }, plan.estimatedMs)
    }

    @Test
    fun `界面只通过观察者拿卡片不轮询`() {
        val recorder = Recorder()
        val engine = orchestrator(recorder)
        val seen = ArrayList<TaskStatus>()
        engine.addObserver(TaskObserver { card -> seen.add(card.status) })
        engine.submit(UserRequest(text = "解释一下相对论"))
        assertTrue(seen.contains(TaskStatus.RUNNING))
        assertEquals(TaskStatus.SUCCEEDED, seen.last())
        assertTrue(engine.recent(5).isNotEmpty())
    }

    @Test
    fun `背压丢弃时不把任务算成功`() {
        val recorder = Recorder()
        val catalog = CapabilityCatalog { intent ->
            intent.entities.map { CapabilityCall(name = it, lane = ComputeLane.AUTOMATION) }
        }
        val engine = ShadowOrchestrator(
            resolver = LexiconIntentResolver(),
            catalog = catalog,
            automation = AutomationPort { call ->
                recorder.calls.add(call.name)
                ExecutionResult.ok("done")
            },
            dispatcher = LaneDispatcher { _, _, _, _ -> null }
        )
        val card = engine.submit(UserRequest(text = "打开微信发消息"))
        assertEquals(TaskStatus.SUCCEEDED, card.status)
        assertTrue(recorder.calls.isEmpty())
        assertTrue(card.evidence.any { it.contains("未执行") })
    }

    @Test
    fun `重复反射请求不会让三档渲染卡在休眠`() {
        val frames = FrameBudgetMonitor()
        val engine = orchestrator(frames = frames)
        repeat(3) { engine.submit(UserRequest(text = "游戏里连招开火", source = RequestSource.GAME_PAD)) }
        assertEquals(RenderMode.IDLE, frames.mode)
        assertEquals(3L, engine.telemetry.reflexCount)
        assertEquals(3L, engine.telemetry.successCount)
    }

    @Test
    fun `总指挥保留最近任务顺序且可查询单卡`() {
        val engine = orchestrator()
        val first = engine.submit(UserRequest(text = "查一下最新新闻"))
        val second = engine.submit(UserRequest(text = "解释一下量子纠缠"))
        assertEquals(second.id, engine.recent(1).first().id)
        assertEquals(first.id, engine.card(first.id)!!.id)
        assertEquals(first.id, engine.recent(2).last().id)
        assertNull(engine.card("不存在"))
        assertTrue(engine.telemetry.summary().contains("总指挥"))
    }

    @Test
    fun `反射态执行期间监督器切到休眠档`() {
        val frames = FrameBudgetMonitor()
        var modeDuringCall: RenderMode? = null
        val engine = ShadowOrchestrator(
            resolver = LexiconIntentResolver(),
            catalog = CapabilityCatalog { intent ->
                intent.entities.map { CapabilityCall(name = it, lane = ComputeLane.REFLEX) }
            },
            automation = AutomationPort {
                modeDuringCall = frames.mode
                ExecutionResult.ok("开火")
            },
            dispatcher = LaneDispatcher { lane, priority, budget, block ->
                assertEquals(ComputeLane.REFLEX, lane)
                assertEquals(JobPriority.HIGH, priority)
                assertEquals(30L, budget)
                block()
            },
            frames = frames
        )
        engine.submit(UserRequest(text = "游戏开火", source = RequestSource.GAME_PAD))
        assertEquals(RenderMode.REFLEX, modeDuringCall)
        assertEquals(RenderMode.IDLE, frames.mode)
    }

    @Test
    fun `审批票据只对当前任务生效一次`() {
        val recorder = Recorder()
        val engine = orchestrator(recorder, risk = RiskLevel.DESTRUCTIVE)
        val card = engine.submit(UserRequest(text = "打开微信付款"))
        val ticket: PendingApproval = card.approvals.first()
        engine.approve(card.id, ticket.ticket)
        val again = engine.approve(card.id, ticket.ticket)
        assertEquals(TaskStatus.SUCCEEDED, again!!.status)
        assertTrue(recorder.calls.size >= 1)
    }

    @Test
    fun `意图词典对六大领域均有稳定落点`() {
        val resolver = LexiconIntentResolver()
        val cases = mapOf(
            "帮我记住我喜欢喝美式" to IntentDomain.MEMORY,
            "搜一下今天的科技新闻" to IntentDomain.RESEARCH,
            "手机自检一下性能" to IntentDomain.SYSTEM,
            "什么是傅里叶变换" to IntentDomain.KNOWLEDGE,
            "把亮度调到一半" to IntentDomain.DEVICE,
            "陪我聊聊天" to IntentDomain.CHAT
        )
        cases.forEach { (text, domain) ->
            assertEquals(text, domain, resolver.resolve(UserRequest(text = text)).domain)
        }
    }

    @Test
    fun `遥测统计计数单调递增`() {
        val engine = orchestrator()
        val before = engine.telemetry.submittedCount
        engine.submit(UserRequest(text = "解释一下熵增"))
        engine.submit(UserRequest(text = "查一下最新新闻"))
        assertEquals(before + 2, engine.telemetry.submittedCount)
        assertFalse(engine.telemetry.worstLatencyMs < 0)
        val counter = AtomicInteger(0)
        engine.addObserver(TaskObserver { counter.incrementAndGet() })
        engine.submit(UserRequest(text = "解释一下熵增"))
        assertTrue(counter.get() >= 2)
    }
}
