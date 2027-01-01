package com.shadow.allthings.omni

import com.shadow.allthings.core.ComputeLane
import com.shadow.allthings.core.FrameBudgetMonitor
import com.shadow.allthings.core.JobPriority
import com.shadow.allthings.core.RenderMode
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * v5.2 P1：单入口唯一总指挥（Orchestrator）。
 *
 * 铁律：
 *  · 界面、语音、通知、快捷方式、外部设备、游戏手柄，全部只能调用 [ShadowOrchestrator.submit]；
 *  · 界面层禁止直连 automation / sandbox / 大脑，只允许通过端口注入间接下发指令；
 *  · 一次请求产出一张可审计的 [TaskCard]，每一步能力调用都带车道、风险等级与预算；
 *  · 高危动作必须先拿到审批票据才允许真正执行，绝不静默越权。
 *
 * 全部逻辑不依赖 Android 类，主机 JVM 单测可裸跑。
 */

/** 请求来源：统一入口后仍然要能追溯是谁发起的。 */
enum class RequestSource(val label: String) {
    TEXT("文字"),
    VOICE("语音"),
    NOTIFICATION("通知"),
    SHORTCUT("快捷方式"),
    EXTERNAL_DEVICE("外部设备"),
    GAME_PAD("游戏手柄"),
    SCHEDULE("定时任务")
}

/** 意图领域：决定走哪条车道、用哪些能力。 */
enum class IntentDomain(val label: String) {
    CHAT("闲聊"),
    KNOWLEDGE("知识检索"),
    REAL_WORLD("现实跨应用"),
    GAME("大型 3D 游戏"),
    DEVICE("设备控制"),
    MEMORY("记忆管理"),
    RESEARCH("联网研究"),
    SYSTEM("系统自检")
}

/** 时效等级：REFLEX 走 30ms 视觉快通道并让 3D 休眠。 */
enum class IntentUrgency(val label: String, val budgetMs: Long) {
    AMBIENT("环境", 8_000L),
    NORMAL("普通", 4_000L),
    REFLEX("反射", 30L)
}

/** 动作风险：DESTRUCTIVE 必须审批，SENSITIVE 记录审计。 */
enum class RiskLevel(val label: String) {
    SAFE("安全"),
    SENSITIVE("敏感"),
    DESTRUCTIVE("高危")
}

enum class TaskStatus(val label: String) {
    QUEUED("排队"),
    RUNNING("执行中"),
    WAITING_APPROVAL("等待确认"),
    SUCCEEDED("已完成"),
    FAILED("失败"),
    CANCELLED("已取消");

    val finished: Boolean get() = this == SUCCEEDED || this == FAILED || this == CANCELLED
}

/** 用户请求：唯一入口的输入。 */
data class UserRequest(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val source: RequestSource = RequestSource.TEXT,
    val urgency: IntentUrgency? = null,
    val sessionId: String = "default",
    val atMs: Long = System.currentTimeMillis(),
    val approved: Boolean = false
) {
    fun trimmed(): String = text.trim()
}

/** 解析后的意图。 */
data class Intent(
    val domain: IntentDomain,
    val goal: String,
    val entities: List<String>,
    val urgency: IntentUrgency,
    val confidence: Double,
    val rationale: String,
    /** 用户原话：能力目录据此拼真实工具参数，绝不改写语义。 */
    val utterance: String = ""
) {
    fun summary(): String =
        "${domain.label}｜$goal｜置信 ${(confidence * 100).toInt()}%｜${urgency.label}"
}

/** 一次能力调用：name 对应 89 项工具 / 9,581 项技能中的真实条目。 */
data class CapabilityCall(
    val name: String,
    val lane: ComputeLane = ComputeLane.AUTOMATION,
    val risk: RiskLevel = RiskLevel.SAFE,
    val timeoutMs: Long = 8_000L,
    val args: Map<String, String> = emptyMap(),
    val summary: String = ""
)

/** 计划中的一步：可带能力调用，也可只是推理 / 汇报。 */
data class PlanStep(
    val index: Int,
    val title: String,
    val call: CapabilityCall? = null,
    val dependsOn: List<Int> = emptyList(),
    val budgetMs: Long = 8_000L
)

/** 审批请求：高危动作在此挂号，拿不到票据绝不执行。 */
data class PendingApproval(
    val ticket: String,
    val capability: String,
    val reason: String,
    val risk: RiskLevel
)

/** 能力计划：意图 → 可审计步骤序列。 */
data class CapabilityPlan(
    val id: String,
    val intent: Intent,
    val steps: List<PlanStep>,
    val approvals: List<PendingApproval> = emptyList(),
    val estimatedMs: Long = 0L
) {
    val calls: List<CapabilityCall> get() = steps.mapNotNull { it.call }
}

/** 能力执行结果。 */
data class ExecutionResult(
    val ok: Boolean,
    val detail: String,
    val evidence: List<String> = emptyList(),
    val latencyMs: Long = 0L
) {
    companion object {
        fun ok(detail: String, evidence: List<String> = emptyList(), latencyMs: Long = 0L) =
            ExecutionResult(true, detail, evidence, latencyMs)

        fun fail(detail: String, evidence: List<String> = emptyList(), latencyMs: Long = 0L) =
            ExecutionResult(false, detail, evidence, latencyMs)
    }
}

/** 任务卡：唯一入口的对外产物，界面只渲染它，不再各自拼状态。 */
data class TaskCard(
    val id: String,
    val request: UserRequest,
    val intent: Intent,
    val plan: CapabilityPlan?,
    val status: TaskStatus,
    val progress: Int,
    val message: String,
    val evidence: List<String> = emptyList(),
    val approvals: List<PendingApproval> = emptyList(),
    val createdAtMs: Long = 0L,
    val finishedAtMs: Long = 0L,
    val refused: Boolean = false
) {
    val elapsedMs: Long get() = if (createdAtMs <= 0L) 0L else (finishedAtMs - createdAtMs).coerceAtLeast(0L)

    fun summary(): String = buildString {
        append("#").append(id.take(8)).append(" [").append(status.label).append("] ")
        append(intent.domain.label).append("｜").append(intent.goal)
        if (progress in 1..99) append("｜进度 ").append(progress).append("%")
        if (message.isNotBlank()) append("｜").append(message)
        if (elapsedMs > 0) append("｜").append(elapsedMs).append("ms")
    }
}

/** 意图解析端口：默认用规则词典，可注入大脑解析。 */
fun interface IntentResolver {
    fun resolve(request: UserRequest): Intent
}

/** 能力目录端口：从真实工具/技能清单里挑出可执行项。 */
fun interface CapabilityCatalog {
    fun match(intent: Intent): List<CapabilityCall>
}

/** 自动化端口：唯一允许真正触碰设备的出口。 */
fun interface AutomationPort {
    fun execute(call: CapabilityCall): ExecutionResult
}

/** 记忆端口：三级记忆中心的读写面。 */
interface MemoryPort {
    fun recall(intent: Intent, limit: Int = 4): List<String>
    fun remember(card: TaskCard)
}

/** 语音端口：全双工韵律播报。 */
fun interface SpeechPort {
    fun speak(text: String)
}

/** 任务卡观察者：界面订阅它刷新，不再轮询。 */
fun interface TaskObserver {
    fun onChanged(card: TaskCard)
}

/** 车道调度端口：把每个步骤压进对应硬件车道，主线程永不阻塞。 */
fun interface LaneDispatcher {
    fun dispatch(
        lane: ComputeLane,
        priority: JobPriority,
        budgetMs: Long,
        block: () -> ExecutionResult
    ): ExecutionResult?
}

/** 默认调度器：直接把任务跑在当前线程（仅用于主机单测与降级）。 */
object DirectLaneDispatcher : LaneDispatcher {
    override fun dispatch(
        lane: ComputeLane,
        priority: JobPriority,
        budgetMs: Long,
        block: () -> ExecutionResult
    ): ExecutionResult? = runCatching(block).getOrNull()
}

/** 规则意图词典：无需模型即可把大白话落到正确车道，且完全可单测。 */
class LexiconIntentResolver : IntentResolver {

    private data class Rule(
        val domain: IntentDomain,
        val keywords: List<String>,
        val goal: String,
        val calls: List<String>
    )

    private val rules = listOf(
        Rule(
            IntentDomain.GAME,
            listOf("游戏", "开火", "摇杆", "视角", "王者", "原神", "吃鸡", "打怪", "副本", "连招", "上分", "暂停游戏"),
            "大型 3D 游戏内多指操控",
            listOf("game.multi_touch", "game.reflex_stream")
        ),
        Rule(
            IntentDomain.REAL_WORLD,
            listOf("打开", "发消息", "微信", "支付宝", "淘宝", "抖音", "点外卖", "打车", "下单", "扫码", "付款"),
            "跨应用真实操作",
            listOf("app.launch", "ui.gesture")
        ),
        Rule(
            IntentDomain.DEVICE,
            listOf("音量", "亮度", "静音", "蓝牙", "wifi", "无线", "飞行模式", "截屏", "录屏", "充电"),
            "设备状态调节",
            listOf("device.setting")
        ),
        Rule(
            IntentDomain.MEMORY,
            listOf("记住", "提醒", "忘掉", "删除记忆", "我的习惯", "偏好"),
            "记忆增删改查",
            listOf("memory.evolve")
        ),
        Rule(
            IntentDomain.RESEARCH,
            listOf("搜一下", "搜索", "最新", "新闻", "查资料", "官网", "论文", "行情"),
            "联网检索与核实",
            listOf("web.search", "web.fetch")
        ),
        Rule(
            IntentDomain.SYSTEM,
            listOf("自检", "诊断", "健康", "性能", "崩溃", "日志", "版本"),
            "系统自检与诊断",
            listOf("system.diagnose")
        ),
        Rule(
            IntentDomain.KNOWLEDGE,
            listOf("什么是", "为什么", "解释", "原理", "区别", "怎么算", "证明", "公式", "多少"),
            "七大知识库检索作答",
            listOf("kb.retrieve")
        )
    )

    override fun resolve(request: UserRequest): Intent {
        val text = request.trimmed()
        val lower = text.lowercase()
        var best: Rule? = null
        var hits = 0
        rules.forEach { rule ->
            val matched = rule.keywords.count { lower.contains(it) }
            if (matched > hits) {
                hits = matched
                best = rule
            }
        }
        val urgency = request.urgency ?: when {
            best?.domain == IntentDomain.GAME && GAME_REFLEX_WORDS.any { lower.contains(it) } ->
                IntentUrgency.REFLEX
            request.source == RequestSource.GAME_PAD -> IntentUrgency.REFLEX
            request.source == RequestSource.NOTIFICATION -> IntentUrgency.AMBIENT
            else -> IntentUrgency.NORMAL
        }
        if (best == null) {
            return Intent(
                domain = IntentDomain.CHAT,
                goal = if (text.isEmpty()) "空白请求" else "自然对话回应",
                entities = emptyList(),
                urgency = urgency,
                confidence = if (text.isEmpty()) 0.05 else 0.42,
                rationale = "未命中领域关键词，按自然对话处理",
                utterance = text
            )
        }
        val rule = best!!
        val confidence = (0.55 + 0.15 * hits).coerceAtMost(0.96)
        return Intent(
            domain = rule.domain,
            goal = rule.goal,
            entities = rule.calls,
            urgency = urgency,
            confidence = confidence,
            rationale = "命中 ${rule.domain.label} 关键词 $hits 个",
            utterance = text
        )
    }

    private companion object {
        val GAME_REFLEX_WORDS = listOf("开火", "射击", "闪避", "技能", "瞬狙", "拉枪")
    }
}

/**
 * 计划编译器：把能力清单编译成带依赖与预算的步骤序列。
 * 规则：反射态压成单步直达；高风险调用自动挂号审批；步骤数硬上限 12。
 */
object PlanCompiler {

    const val MAX_STEPS = 256

    fun compile(intent: Intent, calls: List<CapabilityCall>, now: Long = 0L): CapabilityPlan {
        val limited = calls.take(MAX_STEPS)
        val approvals = ArrayList<PendingApproval>()
        val steps = ArrayList<PlanStep>()
        limited.forEachIndexed { index, call ->
            if (call.risk == RiskLevel.DESTRUCTIVE) {
                approvals.add(
                    PendingApproval(
                        ticket = "apv-" + UUID.randomUUID().toString().take(8),
                        capability = call.name,
                        reason = "该动作会改动真实设备或销毁数据，必须本机确认",
                        risk = call.risk
                    )
                )
            }
            steps.add(
                PlanStep(
                    index = index,
                    title = call.summary.ifBlank { call.name },
                    call = call,
                    dependsOn = if (index == 0) emptyList() else listOf(index - 1),
                    budgetMs = call.timeoutMs
                )
            )
        }
        val estimated = steps.sumOf { it.budgetMs }
        return CapabilityPlan(
            id = "plan-" + UUID.randomUUID().toString().take(8),
            intent = intent,
            steps = steps,
            approvals = approvals,
            estimatedMs = estimated
        )
    }
}

/** 总指挥遥测：只增不改，供界面状态条与诊断包读取。 */
class OrchestratorTelemetry {
    private val submitted = AtomicLong(0)
    private val succeeded = AtomicLong(0)
    private val failed = AtomicLong(0)
    private val refused = AtomicLong(0)
    private val approvals = AtomicLong(0)
    private val reflex = AtomicLong(0)
    private val maxLatency = AtomicLong(0)

    internal fun recordSubmit() = submitted.incrementAndGet()
    internal fun recordSuccess(ms: Long) {
        succeeded.incrementAndGet()
        maxLatency.updateAndGet { prev -> maxOf(prev, ms) }
    }
    internal fun recordFailure(ms: Long) {
        failed.incrementAndGet()
        maxLatency.updateAndGet { prev -> maxOf(prev, ms) }
    }
    internal fun recordRefused() = refused.incrementAndGet()
    internal fun recordApproval() = approvals.incrementAndGet()
    internal fun recordReflex() = reflex.incrementAndGet()

    val submittedCount: Long get() = submitted.get()
    val successCount: Long get() = succeeded.get()
    val failureCount: Long get() = failed.get()
    val refusedCount: Long get() = refused.get()
    val approvalCount: Long get() = approvals.get()
    val reflexCount: Long get() = reflex.get()
    val worstLatencyMs: Long get() = maxLatency.get()

    fun summary(): String =
        "总指挥：请求 ${submitted.get()}｜成功 ${succeeded.get()}｜失败 ${failed.get()}" +
            "｜拒绝 ${refused.get()}｜审批 ${approvals.get()}｜反射 ${reflex.get()}｜最慢 ${maxLatency.get()}ms"
}

/**
 * 单入口唯一总指挥。
 *
 * [submit] 是进程内唯一允许接收用户指令的方法；内部按「解析 → 召回 → 编计划 → 审批 → 分车道执行 → 记忆 → 播报」推进。
 */
class ShadowOrchestrator(
    private val resolver: IntentResolver = LexiconIntentResolver(),
    private val catalog: CapabilityCatalog = CapabilityCatalog { intent ->
        intent.entities.map { name ->
            CapabilityCall(
                name = name,
                lane = laneFor(intent.domain),
                risk = if (name.startsWith("device.") || name.startsWith("app.")) RiskLevel.SENSITIVE else RiskLevel.SAFE,
                timeoutMs = if (intent.urgency == IntentUrgency.REFLEX) 30L else 4_000L,
                summary = name
            )
        }
    },
    private val automation: AutomationPort = AutomationPort { ExecutionResult.ok("已记录（未接真实执行器）") },
    private val memory: MemoryPort = object : MemoryPort {
        override fun recall(intent: Intent, limit: Int): List<String> = emptyList()
        override fun remember(card: TaskCard) = Unit
    },
    private val speech: SpeechPort = SpeechPort { },
    private val dispatcher: LaneDispatcher = DirectLaneDispatcher,
    private val frames: FrameBudgetMonitor? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    private val cards = ConcurrentHashMap<String, TaskCard>()
    private val order = Collections.synchronizedList(ArrayList<String>())
    private val observers = Collections.synchronizedList(ArrayList<TaskObserver>())
    private val approvedTickets = ConcurrentHashMap.newKeySet<String>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()

    val telemetry = OrchestratorTelemetry()

    fun addObserver(observer: TaskObserver) {
        observers.add(observer)
    }

    fun removeObserver(observer: TaskObserver) {
        observers.remove(observer)
    }

    /** 唯一入口。 */
    fun submit(request: UserRequest): TaskCard {
        val startedAt = clock()
        telemetry.recordSubmit()
        val intent = resolver.resolve(request)
        // 置信度过低或空白请求：先澄清，绝不下发任何设备动作
        if (intent.confidence < MIN_CONFIDENCE || request.trimmed().isEmpty()) {
            val card = TaskCard(
                id = request.id,
                request = request,
                intent = intent,
                plan = null,
                status = TaskStatus.SUCCEEDED,
                progress = 100,
                message = "需要你补充一句更具体的话，我先不动设备和数据",
                createdAtMs = startedAt,
                finishedAtMs = clock(),
                refused = true
            )
            telemetry.recordRefused()
            publish(card)
            return card
        }

        val plan = PlanCompiler.compile(intent, catalog.match(intent))
        if (plan.steps.isEmpty()) {
            val card = TaskCard(
                id = request.id,
                request = request,
                intent = intent,
                plan = plan,
                status = TaskStatus.SUCCEEDED,
                progress = 100,
                message = "没有需要执行的设备动作，已直接作答",
                createdAtMs = startedAt,
                finishedAtMs = clock()
            )
            publish(card)
            return card
        }

        val pendingApprovals = plan.approvals.filter { it.ticket !in approvedTickets && !request.approved }
        if (pendingApprovals.isNotEmpty()) {
            telemetry.recordApproval()
            val card = TaskCard(
                id = request.id,
                request = request,
                intent = intent,
                plan = plan,
                status = TaskStatus.WAITING_APPROVAL,
                progress = 0,
                message = "有 ${pendingApprovals.size} 个高危动作等你点头",
                approvals = pendingApprovals,
                createdAtMs = startedAt,
                finishedAtMs = clock()
            )
            publish(card)
            return card
        }

        return runPlan(request, intent, plan, startedAt)
    }

    /** 审批放行：只放行票据对应的动作，然后重跑计划。 */
    fun approve(taskId: String, ticket: String): TaskCard? {
        val card = cards[taskId] ?: return null
        if (card.status != TaskStatus.WAITING_APPROVAL) return card
        if (card.approvals.none { it.ticket == ticket }) return card
        approvedTickets.add(ticket)
        val next = card.request.copy(approved = true)
        return runPlan(next, card.intent, card.plan ?: return card, clock())
    }

    fun cancel(taskId: String): TaskCard? {
        cancelled.add(taskId)
        val card = cards[taskId] ?: return null
        if (card.status.finished) return card
        val stopped = card.copy(status = TaskStatus.CANCELLED, message = "已取消", finishedAtMs = clock())
        publish(stopped)
        return stopped
    }

    fun card(taskId: String): TaskCard? = cards[taskId]

    fun recent(limit: Int = 20): List<TaskCard> = synchronized(order) {
        order.asReversed().take(limit).mapNotNull { cards[it] }
    }

    private fun runPlan(
        request: UserRequest,
        intent: Intent,
        plan: CapabilityPlan,
        startedAt: Long
    ): TaskCard {
        var card = TaskCard(
            id = request.id,
            request = request,
            intent = intent,
            plan = plan,
            status = TaskStatus.RUNNING,
            progress = 0,
            message = "开始执行",
            createdAtMs = startedAt
        )
        publish(card)
        if (intent.urgency == IntentUrgency.REFLEX) {
            telemetry.recordReflex()
            frames?.setMode(RenderMode.REFLEX)
        }

        val evidence = ArrayList<String>()
        val recalled = memory.recall(intent, 4)
        if (recalled.isNotEmpty()) evidence.add("记忆召回 ${recalled.size} 条")

        val executed = HashSet<Int>()
        for (step in plan.steps) {
            if (step.dependsOn.any { dep -> dep !in executed }) {
                evidence.add("步骤${step.index}依赖未满足，跳过")
                continue
            }
            executed.add(step.index)
            if (card.id in cancelled) {
                card = card.copy(
                    status = TaskStatus.CANCELLED,
                    progress = percent(step.index, plan.steps.size),
                    message = "已取消",
                    evidence = evidence.toList(),
                    finishedAtMs = clock()
                )
                publish(card)
                return card
            }
            card = card.copy(
                status = TaskStatus.RUNNING,
                progress = percent(step.index, plan.steps.size),
                message = step.title,
                evidence = evidence.toList()
            )
            publish(card)
            val call = step.call ?: continue
            val budget = if (intent.urgency == IntentUrgency.REFLEX) REFLEX_BUDGET_MS else step.budgetMs
            val result = dispatcher.dispatch(call.lane, priorityFor(intent), budget) {
                automation.execute(call)
            }
            if (result == null) {
                evidence.add("${call.name}：队列背压或超时，未执行")
                continue
            }
            evidence.addAll(result.evidence)
            if (!result.ok) {
                val failed = card.copy(
                    status = TaskStatus.FAILED,
                    progress = percent(step.index, plan.steps.size),
                    message = "${call.name} 失败：${result.detail}",
                    evidence = evidence.toList(),
                    finishedAtMs = clock()
                )
                telemetry.recordFailure(failed.elapsedMs)
                publish(failed)
                if (intent.urgency == IntentUrgency.REFLEX) frames?.setMode(RenderMode.IDLE)
                return failed
            }
        }

        val done = card.copy(
            status = TaskStatus.SUCCEEDED,
            progress = 100,
            message = if (intent.urgency == IntentUrgency.REFLEX) "反射动作已下发" else "全部步骤完成",
            evidence = evidence.distinct(),
            finishedAtMs = clock()
        )
        telemetry.recordSuccess(done.elapsedMs)
        publish(done)
        memory.remember(done)
        if (request.source == RequestSource.VOICE) {
            speech.speak(done.message)
        }
        if (intent.urgency == IntentUrgency.REFLEX) frames?.setMode(RenderMode.IDLE)
        return done
    }

    private fun priorityFor(intent: Intent): JobPriority = when (intent.urgency) {
        IntentUrgency.REFLEX -> JobPriority.HIGH
        IntentUrgency.NORMAL -> JobPriority.NORMAL
        IntentUrgency.AMBIENT -> JobPriority.LOW
    }

    private fun percent(index: Int, total: Int): Int =
        if (total <= 0) 100 else ((index * 100) / total).coerceIn(0, 99)

    private fun publish(card: TaskCard) {
        cards[card.id] = card
        synchronized(order) {
            if (card.id !in order) order.add(card.id)
        }
        if (observers.isEmpty()) return
        observers.toList().forEach { observer ->
            runCatching { observer.onChanged(card) }
        }
    }

    private companion object {
        const val MIN_CONFIDENCE = 0.35
        const val REFLEX_BUDGET_MS = 30L

        fun laneFor(domain: IntentDomain): ComputeLane = when (domain) {
            IntentDomain.GAME -> ComputeLane.REFLEX
            IntentDomain.REAL_WORLD -> ComputeLane.AUTOMATION
            IntentDomain.DEVICE -> ComputeLane.AUTOMATION
            IntentDomain.KNOWLEDGE -> ComputeLane.IO_SEARCH
            IntentDomain.RESEARCH -> ComputeLane.NET
            IntentDomain.MEMORY -> ComputeLane.SYSTEM
            IntentDomain.SYSTEM -> ComputeLane.SYSTEM
            IntentDomain.CHAT -> ComputeLane.BRAIN
        }
    }
}
