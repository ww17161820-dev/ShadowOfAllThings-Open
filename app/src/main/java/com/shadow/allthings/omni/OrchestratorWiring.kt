package com.shadow.allthings.omni

import android.content.Context
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.automation.HumanGestureEngine
import com.shadow.allthings.automation.MultiPointerArbiter
import com.shadow.allthings.automation.MultiTouchGestureController
import com.shadow.allthings.automation.MultiTouchPlanner
import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ShizukuMultiTouch
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.automation.TouchPoint
import com.shadow.allthings.core.ComputeLane
import com.shadow.allthings.core.JobPriority
import com.shadow.allthings.core.RuntimeCore
import com.shadow.allthings.game.GameCommand
import com.shadow.allthings.game.GameLayout
import com.shadow.allthings.game.GameReflexChannel
import com.shadow.allthings.game.ReflexFastPath
import com.shadow.allthings.memory.EvolutionMemoryPort
import com.shadow.allthings.memory.MemoryEvolutionRuntime
import com.shadow.allthings.memory.MemoryTier
import com.shadow.allthings.speech.NativeChineseTtsEngine
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * v5.2 P1 接线：把单入口总指挥接到「真工具 / 真车道 / 真手势 / 真语音 / 三级记忆」。
 *
 * 没有任何写死回执：
 *  · 每一次能力调用都会落到 [ToolRegistry] 的 89 项真实工具，或落到 P4 多指手势引擎；
 *  · 工具返回以 ❌ 开头即判定失败并原样上报，绝不粉饰成功；
 *  · 记忆写入走三级记忆中心（新闻永不入永久库）。
 */
object OrchestratorWiring {

    @Volatile
    private var tts: NativeChineseTtsEngine? = null

    /** 真车道调度：主线程只等结果，重活全在 16 线程内核里跑。 */
    fun dispatcher(): LaneDispatcher = LaneDispatcher { lane, priority, budgetMs, block ->
        val wait = (budgetMs * 4).coerceIn(600L, 20_000L)
        RuntimeCore.runAwait(lane, priority, queueTimeoutMs = 0L, waitMs = wait) { block() }
    }

    /**
     * 能力目录：把意图翻成真实工具规格。
     * 名称即 [ShadowTool.spec]，参数放在 args["arg"]。
     */
    fun catalog(): CapabilityCatalog = CapabilityCatalog { intent ->
        when (intent.domain) {
            IntentDomain.KNOWLEDGE -> listOf(
                call("kb-search", intent.utterance, ComputeLane.IO_SEARCH, RiskLevel.SAFE, "七大知识库检索")
            )
            IntentDomain.RESEARCH -> listOf(
                call("dex-search", intent.utterance, ComputeLane.NET, RiskLevel.SAFE, "全网技能检索"),
                call("kb-search", intent.utterance, ComputeLane.IO_SEARCH, RiskLevel.SAFE, "知识库交叉核对")
            )
            IntentDomain.DEVICE -> listOf(
                call("vitals", "", ComputeLane.SYSTEM, RiskLevel.SAFE, "读取设备真实状态"),
                call("foreground-app", "", ComputeLane.SYSTEM, RiskLevel.SAFE, "确认当前前台应用")
            )
            IntentDomain.REAL_WORLD -> realWorldCalls(intent)
            IntentDomain.GAME -> listOf(
                call("game.multi_touch", intent.utterance, ComputeLane.REFLEX, RiskLevel.SENSITIVE, "多指并发操控")
            )
            IntentDomain.MEMORY -> listOf(
                call("memory.evolve", intent.utterance, ComputeLane.SYSTEM, RiskLevel.SAFE, "三级记忆写入")
            )
            IntentDomain.SYSTEM -> listOf(
                call("vitals", "", ComputeLane.SYSTEM, RiskLevel.SAFE, "生命体征"),
                call("policy", "", ComputeLane.SYSTEM, RiskLevel.SAFE, "资源调度策略")
            )
            IntentDomain.CHAT -> listOf(
                call("read", "", ComputeLane.OCR, RiskLevel.SAFE, "读屏获取上下文")
            )
        }
    }

    /** 现实跨应用：只下发真实存在的无障碍工具，识别不到应用名就先读屏再如实说明。 */
    private fun realWorldCalls(intent: Intent): List<CapabilityCall> {
        val text = intent.utterance
        val calls = ArrayList<CapabilityCall>()
        val app = KNOWN_APPS.firstOrNull { text.contains(it) }
        if (app != null) {
            calls.add(call("open-app", app, ComputeLane.AUTOMATION, RiskLevel.SENSITIVE, "打开 $app"))
        } else {
            calls.add(call("read", "", ComputeLane.OCR, RiskLevel.SAFE, "读屏提取当前界面文字"))
        }
        QUOTED.find(text)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { target ->
            calls.add(call("tap-text", target, ComputeLane.AUTOMATION, RiskLevel.SENSITIVE, "点击「$target」"))
        }
        return calls
    }

    private fun call(
        spec: String,
        arg: String,
        lane: ComputeLane,
        risk: RiskLevel,
        summary: String
    ): CapabilityCall = CapabilityCall(
        name = spec,
        lane = lane,
        risk = risk,
        timeoutMs = if (risk == RiskLevel.DESTRUCTIVE) 12_000L else 6_000L,
        args = mapOf("arg" to arg),
        summary = summary
    )

    /** 真执行器：工具参数为空时回落到工具自带默认参数。 */
    fun automation(context: Context): AutomationPort = AutomationPort { call ->
        when (call.name) {
            "game.multi_touch" -> dispatchGame(context, call)
            "memory.evolve" -> evolveMemory(call)
            else -> runTool(call, com.shadow.allthings.core.runtimeFrom(context))
        }
    }

    private fun runTool(call: CapabilityCall, runtime: com.shadow.allthings.core.ShadowRuntime): ExecutionResult {
        val arg = call.args["arg"].orEmpty()
        val tool = ToolRegistry.tools.firstOrNull { it.spec == call.name && (arg.isBlank() || it.arg == arg) }
            ?: ToolRegistry.tools.firstOrNull { it.spec == call.name }
        if (tool == null) {
            return ExecutionResult.fail("工具清单中不存在 ${call.name}，已拒绝下发")
        }
        val startedAt = System.currentTimeMillis()
        val output = runCatching {
            runBlocking { ToolRegistry.execute(tool = tool, runtime = runtime, arg = arg, confirmed = true) }
        }.getOrElse { "❌ ${tool.name} 执行异常：${it.message ?: it.javaClass.simpleName}" }
        val latency = System.currentTimeMillis() - startedAt
        val ok = !output.startsWith("❌")
        return ExecutionResult(
            ok = ok,
            detail = output.take(400),
            evidence = listOf("${tool.name}#${tool.id}：${output.take(180)}"),
            latencyMs = latency
        )
    }

    private fun evolveMemory(call: CapabilityCall): ExecutionResult {
        val text = call.args["arg"].orEmpty().trim()
        if (text.isBlank()) return ExecutionResult.fail("记忆写入内容为空")
        val result = MemoryEvolutionRuntime.ingest(
            tier = MemoryTier.HABIT,
            title = text.take(40),
            content = text,
            tags = listOf("习惯", "语音沉淀"),
            sourceUrl = "local://habit"
        )
        return ExecutionResult(
            ok = result.changed,
            detail = result.summary(),
            evidence = listOf(result.summary())
        )
    }

    /**
     * 大型 3D 游戏：P4 多指并发手势。
     * 优先无障碍连续笔画（可保持摇杆长按），Shizuku 就绪时并行注入，失败如实上报。
     */
    private fun dispatchGame(context: Context, call: CapabilityCall): ExecutionResult {
        val text = call.args["arg"].orEmpty()
        val metrics = context.resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(320f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(480f)
        val layout = GameLayout(
            stickCenter = TouchPoint(w * 0.16f, h * 0.78f),
            stickRadius = minOf(w, h) * 0.12f,
            lookAnchor = TouchPoint(w * 0.80f, h * 0.52f),
            fireButton = TouchPoint(w * 0.86f, h * 0.80f),
            skillSlots = listOf(TouchPoint(w * 0.72f, h * 0.86f), TouchPoint(w * 0.62f, h * 0.90f))
        )
        val command = gameCommandOf(text)
        val channel = GAME_CHANNEL
        val bundle = channel.compose(command, layout, nowMs = System.currentTimeMillis())
        val steps = GESTURE_ENGINE.toMultiTouchSteps(bundle.gesture)
        val violations = MultiTouchPlanner.validate(steps)
        if (violations.isNotEmpty()) {
            return ExecutionResult.fail("手势体检未通过：${violations.joinToString("；")}")
        }
        val startedAt = System.nanoTime()
        // 反射动作期间三维画面直接休眠，把 GPU 与整帧预算让给游戏；动作结束立即恢复
        com.shadow.allthings.spatial.RenderGovernor.onReflex(true)
        try {
        val service = AccessibilityBridge.service()
        if (service != null) {
            val latch = CountDownLatch(1)
            var ok = false
            var message = "无障碍通道未回调"
            val controller = MultiTouchGestureController()
            val dispatched = controller.dispatch(service, steps) { result, detail ->
                ok = result
                message = detail
                latch.countDown()
            }
            if (!dispatched) {
                return ExecutionResult.fail("无障碍手势未下发：${controller.lastError ?: "未知原因"}")
            }
            latch.await(1_500L, TimeUnit.MILLISECONDS)
            val latency = (System.nanoTime() - startedAt) / 1_000_000L
            REFLEX.record(
                com.shadow.allthings.game.ReflexTiming(
                    captureMs = 0,
                    detectMs = 0,
                    decideMs = bundle.composedMs.toInt(),
                    dispatchMs = latency.toInt()
                )
            )
            return ExecutionResult(
                ok = ok,
                detail = if (ok) "多指并发已落屏：${bundle.channels.joinToString("+") { it.label }}" else message,
                evidence = listOf(bundle.summary(), "无障碍回执：$message"),
                latencyMs = latency
            )
        }
        val report = ShizukuMultiTouch.dispatch(bundle.gesture)
        val latency = (System.nanoTime() - startedAt) / 1_000_000L
        REFLEX.record(
            com.shadow.allthings.game.ReflexTiming(0, 0, bundle.composedMs.toInt(), latency.toInt())
        )
        return ExecutionResult(
            ok = report.ok,
            detail = report.summary(),
            evidence = listOf(bundle.summary(), report.summary()),
            latencyMs = latency
        )
        } finally {
            com.shadow.allthings.spatial.RenderGovernor.onReflex(false)
        }
    }

    private fun gameCommandOf(text: String): GameCommand {
        val fire = listOf("开火", "射击", "攻击", "放技能", "瞬狙", "拉枪").any { text.contains(it) }
        val move = listOf("走", "移动", "前进", "后退", "摇杆", "跑").any { text.contains(it) }
        val look = listOf("视角", "转", "看", "镜头").any { text.contains(it) }
        val skills = if (text.contains("技能")) listOf(0) else emptyList()
        return GameCommand(
            stickDx = if (move) 0.85f else 0f,
            stickDy = when {
                text.contains("后退") -> 0.7f
                move -> -0.55f
                else -> 0f
            },
            lookDx = if (look) 0.6f else 0f,
            lookDy = if (look) 0.1f else 0f,
            fire = fire,
            skills = skills
        )
    }

    fun speech(context: Context): SpeechPort = SpeechPort { text ->
        val engine = tts ?: NativeChineseTtsEngine(context.applicationContext).also { tts = it }
        runCatching { engine.speak(text) }
    }

    fun memory(): MemoryPort = EvolutionMemoryPort(MemoryEvolutionRuntime.center)

    /** 真正装配唯一总指挥。 */
    fun build(context: Context): ShadowOrchestrator = ShadowOrchestrator(
        resolver = LexiconIntentResolver(),
        catalog = catalog(),
        automation = automation(context),
        memory = memory(),
        speech = speech(context),
        dispatcher = dispatcher(),
        frames = RuntimeCore.frames
    )

    private val GAME_CHANNEL = GameReflexChannel(
        engine = HumanGestureEngine(),
        arbiter = MultiPointerArbiter(),
        budgetMs = ReflexFastPath.DEFAULT_BUDGET_MS
    )

    private val GESTURE_ENGINE = HumanGestureEngine()

    private val REFLEX = ReflexFastPath()

    private val QUOTED = Regex("[\"“]([^\"”]{1,40})[\"”]")

    private val KNOWN_APPS = listOf(
        "微信", "支付宝", "淘宝", "抖音", "快手", "京东", "美团", "饿了吗", "高德地图",
        "QQ", "钉钉", "飞书", "bilibili", "哔哩哔哩", "小红书", "设置", "相机", "相册"
    )

    /** 供界面状态条展示的反射链路健康度。 */
    fun reflexStats() = REFLEX.snapshot()

    /** 供界面展示的触控仲裁快照。 */
    fun touchSnapshot() = GAME_CHANNEL.arbiterSnapshot()

    /** 当前车道负载摘要（主界面状态条与诊断包共用）。 */
    fun laneSummary(): String =
        ComputeLane.entries.joinToString("｜") { lane ->
            "${RuntimeCore.lane(lane).stats().summary()}"
        }

    /** 队列满时的兜底提交：绝不阻塞主线程。 */
    fun submitBackground(lane: ComputeLane, priority: JobPriority, block: () -> Unit): Boolean =
        RuntimeCore.submit(lane, priority, 0L, block)
}
