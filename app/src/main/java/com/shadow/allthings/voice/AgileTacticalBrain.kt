package com.shadow.allthings.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * 电竞级毫秒动态应变大脑（AgileTacticalBrain）。
 *
 * 100% 纯本地原生算法：
 *  - 实时状态机（待命/听/想/执行/说/重估）；
 *  - 新指令代次（epoch）抢占，旧任务在步骤边界协作取消；
 *  - 有限深度博弈决策树（意图收益 × 成功率 × 上下文 − 风险 × 代价）；
 *  - 省略/指代/话题急转解析；
 *  - 日常详细讲解 ⇄ 电竞短句报点双节奏切换。
 *
 * 绝不调用任何外部云端接口；毫秒级指本地纯算法决策耗时，实际设备动作延迟仍受系统限制。
 */
class AgileTacticalBrain(
    private val historyWindow: Int = 8
) {
    enum class Phase { IDLE, LISTENING, THINKING, EXECUTING, SPEAKING, RECOVERING }
    enum class Mode { DETAIL, AGILE_ESPORTS, EMERGENCY }
    enum class ActionKind { CHAT, QUERY, EXECUTE, CALL, CANCEL, SWITCH }

    data class Input(
        val text: String,
        val source: String = "chat",
        val priority: Int = 1,
        val timestampMs: Long = System.currentTimeMillis()
    )

    data class CandidateAction(
        val name: String,
        val intentScore: Double,
        val successProb: Double,
        val safetyRisk: Double,
        val costMs: Double,
        val contextBonus: Double = 0.0,
        val enabled: Boolean = true
    ) {
        fun utility(): Double =
            intentScore * 2.2 + successProb * 1.5 + contextBonus - safetyRisk * 3.2 - (costMs / 6000.0)
    }

    data class Decision(
        val epoch: Long,
        val mode: Mode,
        val phase: Phase,
        val rawText: String,
        val effectiveText: String,
        val resolvedReference: Boolean,
        val cancelledPrevious: Boolean,
        val actionKind: ActionKind,
        val priority: Int,
        val bestAction: String,
        val briefAck: String,
        val replyBudgetChars: Int,
        val speechRate: Float,
        val maxBreathMs: Int,
        val decideNs: Long,
        val reasons: List<String>
    ) {
        fun isCurrent(currentEpoch: Long): Boolean = epoch == currentEpoch
        val decideMs: Double get() = decideNs / 1_000_000.0
    }

    private val lock = Any()
    private val epochCounter = AtomicLong(0L)
    private val lastInputAt = AtomicLong(0L)

    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    @Volatile
    var mode: Mode = Mode.DETAIL
        private set

    @Volatile
    var activeEpoch: Long = 0L
        private set

    @Volatile
    var lastDecision: Decision? = null
        private set

    private val history = ArrayDeque<String>()
    private val entities = ArrayDeque<String>()
    private var rapidInputs = 0
    private var lastTurnCancelled = false

    fun history(): List<String> = synchronized(lock) { history.toList() }
    fun recentEntities(): List<String> = synchronized(lock) { entities.toList() }
    fun isCurrent(epoch: Long): Boolean = activeEpoch == epoch

    fun reset() {
        synchronized(lock) {
            history.clear()
            entities.clear()
        }
        rapidInputs = 0
        lastInputAt.set(0L)
        activeEpoch = 0L
        epochCounter.set(0L)
        phase = Phase.IDLE
        mode = Mode.DETAIL
        lastDecision = null
    }

    /**
     * 新一句用户输入到来：毫秒级完成抢占判定、话题切换、指代解析与节奏选择。
     * 若 [busy] 为 true，则新指令抢占旧代次；调用方应立刻停播/协作取消旧任务。
     */
    fun submit(
        input: Input,
        busy: Boolean = false,
        extraHistory: List<String> = emptyList()
    ): Decision {
        val t0 = System.nanoTime()
        val raw = input.text.trim()
        val now = input.timestampMs
        val prevAt = lastInputAt.getAndSet(now)
        if (prevAt > 0L && now - prevAt in 1L..2500L) rapidInputs++ else rapidInputs = 0
        val fastBurst = rapidInputs >= 1
        val interruptCue = hasInterruptCue(raw)
        val cancelOnly = isCancelOnly(raw)

        val epoch: Long
        val resolved: String
        val resolvedRef: Boolean
        val reasons = ArrayList<String>()
        synchronized(lock) {
            for (h in extraHistory.takeLast(3)) addHistoryLocked(h, trackEntity = true)
            rememberEntityLocked(raw)
            resolved = resolveSwitchLocked(raw)
            resolvedRef = resolved != raw
            addHistoryLocked(raw, trackEntity = false)
            epoch = epochCounter.incrementAndGet()
            activeEpoch = epoch
        }
        val cancelled = busy && raw.isNotBlank()
        if (cancelled) reasons.add("新指令抢占旧代次（协作取消旧任务）")
        if (interruptCue) reasons.add("命中打断/改主意口语标记")
        if (resolvedRef) reasons.add("省略指代已解析为自包含指令")

        val nextMode = chooseMode(raw, resolved, input, fastBurst)
        if (nextMode != mode) reasons.add("节奏切换 ${mode.name}→${nextMode.name}")
        mode = nextMode

        val kind = classify(resolved, cancelOnly)
        val candidates = buildCandidates(resolved, kind, nextMode, resolvedRef)
        val best = DecisionTree.choose(candidates, depth = 2) ?: CandidateAction("chat", 0.8, 0.9, 0.0, 40.0)
        val nextPhase = when (kind) {
            ActionKind.CANCEL -> Phase.RECOVERING
            ActionKind.EXECUTE, ActionKind.SWITCH, ActionKind.CALL -> Phase.THINKING
            else -> Phase.LISTENING
        }
        phase = nextPhase
        lastTurnCancelled = cancelled

        val effective = when {
            resolved.isBlank() -> raw
            else -> resolved
        }
        val budget = when (nextMode) {
            Mode.DETAIL -> 220
            Mode.AGILE_ESPORTS -> 36
            Mode.EMERGENCY -> 24
        }
        val rate = when (nextMode) {
            Mode.DETAIL -> 0.92f
            Mode.AGILE_ESPORTS -> 1.12f
            Mode.EMERGENCY -> 1.18f
        }
        val breath = when (nextMode) {
            Mode.DETAIL -> 150
            Mode.AGILE_ESPORTS -> 45
            Mode.EMERGENCY -> 20
        }
        val ack = briefAck(raw, effective, kind, nextMode, cancelled, interrupted = interruptCue)
        val decideNs = System.nanoTime() - t0
        val decision = Decision(
            epoch = epoch,
            mode = nextMode,
            phase = nextPhase,
            rawText = raw,
            effectiveText = effective,
            resolvedReference = resolvedRef,
            cancelledPrevious = cancelled,
            actionKind = kind,
            priority = max(input.priority, if (interruptCue) 3 else if (resolvedRef) 2 else 1),
            bestAction = best.name,
            briefAck = ack,
            replyBudgetChars = budget,
            speechRate = rate,
            maxBreathMs = breath,
            decideNs = decideNs,
            reasons = reasons
        )
        lastDecision = decision
        return decision
    }

    fun markPhase(next: Phase) {
        phase = next
    }

    /** 按当前节奏压缩回复：电竞/紧急只留一针见血的首句，日常保持完整。 */
    fun styleReply(reply: String, targetMode: Mode = mode): String {
        val clean = reply.replace(Regex("[`#*_>]"), "").trim()
        if (clean.isEmpty()) return clean
        if (targetMode == Mode.DETAIL) return clean.take(220)
        val budget = if (targetMode == Mode.EMERGENCY) 24 else 36
        val firstSentence = clean.split(Regex("(?<=[。！？!?；;])")).firstOrNull()?.trim().orEmpty().ifBlank { clean }
        return firstSentence.take(budget)
    }

    /** 为一句回复生成电竞/日常自适应的韵律计划（纯本地算法）。 */
    fun planProsody(reply: String, decision: Decision? = null): RealtimeHumanDialogEngine.ProsodyPlan {
        val m = decision?.mode ?: mode
        val styled = styleReply(reply, m)
        val engine = RealtimeHumanDialogEngine()
        val plan = engine.planProsody(styled, decision?.speechRate ?: 0.92f)
        if (m == Mode.DETAIL) return plan
        return plan.copy(
            styledText = if (m == Mode.EMERGENCY) styled else plan.styledText,
            rate = if (m == Mode.EMERGENCY) 1.18f else max(plan.rate, 1.08f),
            breathBeforeMs = decision?.maxBreathMs ?: 30
        )
    }

    private fun hasInterruptCue(text: String): Boolean =
        Regex("(算了|不查了|不用了|别查了|别搜了|不弄了|不做了|先别|停下|停止|取消|别管|不要了|改主意|换个|直接帮|直接打开|先帮我|还是先|对了)").containsMatchIn(text)

    private fun isCancelOnly(text: String): Boolean {
        val stripped = text.replace(Regex("[。！？!?，,；;\\s]"), "")
        return stripped in setOf("算了", "停", "停止", "取消", "不用了", "不要了", "别弄了", "别做了", "停一下", "先停")
    }

    private fun chooseMode(raw: String, resolved: String, input: Input, fastBurst: Boolean): Mode {
        val all = "$raw $resolved"
        val emergency = Regex("(紧急|救命|快停|马上停|立刻停|来不及|危险|着火了|报警|快跑|别动|停手|急)").containsMatchIn(all)
        if (emergency) return Mode.EMERGENCY
        val esports = Regex("(开黑|游戏|团战|打野|推塔|技能|大招|冷却|血条|摇杆|连招|敌人|boss|Boss|瞄准|走位|刷怪|副本|吃鸡|王者|微信区|QQ区)").containsMatchIn(all)
        val rapidSource = input.source == "game" || input.source == "vision" || input.source == "call"
        if (esports || fastBurst || (rapidSource && mode != Mode.DETAIL)) {
            if (esports || fastBurst) return Mode.AGILE_ESPORTS
        }
        if (input.priority >= 3) return Mode.EMERGENCY
        return if (raw.length <= 12 && (raw.contains("！") || raw.contains("快"))) Mode.AGILE_ESPORTS else Mode.DETAIL
    }

    private fun classify(text: String, cancelOnly: Boolean): ActionKind {
        if (cancelOnly) return ActionKind.CANCEL
        if (Regex("(打电话|接听|挂断|代聊|语音通话)").containsMatchIn(text)) return ActionKind.CALL
        // 明确带执行动词的句子优先判 EXECUTE：即使原话含“算了/直接帮我”等改主意标记，
        // 解析后的“把微信打开”也应直接执行，而不是停留在 SWITCH。
        if (Regex("^(打开|启动|点击|帮我打开|帮我把|直接打开|直接帮我|导航|发送|发消息|设置|提醒|定个)").containsMatchIn(text) ||
            Regex("(打开|启动|点击|导航到|发消息|设置提醒)").containsMatchIn(text)) {
            return ActionKind.EXECUTE
        }
        if (hasInterruptCue(text)) return ActionKind.SWITCH
        if (text.contains("？") || text.contains("?") || Regex("(吗|呢|为什么|怎么|如何|多少|几点|哪个)").containsMatchIn(text)) {
            return ActionKind.QUERY
        }
        return ActionKind.CHAT
    }

    private fun resolveSwitchLocked(raw: String): String {
        if (raw.isBlank()) return raw
        var text = raw.trim()
        // 1) 去掉“算了/不查这个了”等否定旧任务分句
        if (hasInterruptCue(text)) {
            val clauses = text.split(Regex("(?<=[，,；;。！？!?])")).map { it.trim() }.filter { it.isNotEmpty() }
            val kept = clauses.filterNot { c ->
                Regex("(算了|不查|不搜|不用了|别查|别搜|不弄了|不做了|先别|别管这个|不要了)").containsMatchIn(c) &&
                    !Regex("(直接|改|还是|先帮|把刚才)").containsMatchIn(c)
            }
            if (kept.isNotEmpty()) text = kept.joinToString("").trim('，', ',', '；', ';', ' ')
            else return "停止当前任务"
        }
        val entity = entities.lastOrNull()?.takeIf { it.isNotBlank() }
        if (entity != null) {
            // 2) “直接帮我把刚才那个打开” → 打开实体；“把刚才那个打开” / “打开刚才那个”
            val refer = Regex("(刚才那个|刚刚那个|刚才那个东西|刚才的|它|那个)")
            if (refer.containsMatchIn(text)) {
                text = when {
                    Regex("把(刚才那个|刚刚那个|刚才的|它|那个).*(打开|发|转|存)").containsMatchIn(text) ->
                        Regex("把(刚才那个|刚刚那个|刚才的|它|那个).*?(打开|发给他|发给她|发|转|存)")
                            .replace(text) { m -> "把${entity}${m.groupValues[2]}" }
                    Regex("打开.*(刚才那个|刚刚那个|刚才的|它|那个)").containsMatchIn(text) ->
                        Regex("(刚才那个|刚刚那个|刚才的|它|那个)").replace(text, entity)
                    Regex("查.*(刚才那个|刚才的|它)").containsMatchIn(text) ->
                        Regex("(刚才那个|刚刚那个|刚才的|它|那个)").replace(text, entity)
                    else -> text
                }
            }
        }
        // 去掉残留的客套垫词，但保留动作语义
        text = text.replace(Regex("^(算了|那个|嗯|呃|哎)[，,。\\s]*"), "").trim()
        return text.trim('，', ',', ' ')
    }

    private fun rememberEntityLocked(text: String) {
        val patterns = listOf(
            Regex("(?:打开|启动|发给|打电话给|联系|查一下|查询|查)([\\u4e00-\\u9fffA-Za-z0-9]{1,12})"),
            Regex("(?:把|将)([\\u4e00-\\u9fffA-Za-z0-9]{1,12})(?:发|转|存|打开)")
        )
        for (p in patterns) {
            p.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { e ->
                e.isNotBlank() && e !in setOf("刚才", "刚才那个", "刚刚那个", "这个", "那个", "这个了", "它", "这个任务")
            }?.let { e ->
                entities.remove(e)
                entities.addLast(e)
                while (entities.size > 8) entities.removeFirst()
            }
        }
        // “刚才那个打开”需要回指上一个实体，不覆盖
    }

    private fun addHistoryLocked(text: String, trackEntity: Boolean) {
        val t = text.trim()
        if (t.isEmpty()) return
        history.addLast(t)
        while (history.size > historyWindow) history.removeFirst()
        if (trackEntity) rememberEntityLocked(t)
    }

    private fun buildCandidates(
        text: String,
        kind: ActionKind,
        mode: Mode,
        resolvedRef: Boolean
    ): List<CandidateAction> {
        val base = ArrayList<CandidateAction>()
        val context = if (resolvedRef) 0.35 else 0.05
        when (kind) {
            ActionKind.CANCEL -> base += CandidateAction("abort_current", 1.0, 0.99, 0.0, 5.0, 0.3)
            ActionKind.CALL -> {
                base += CandidateAction("call_bridge", 0.98, 0.78, 0.28, 120.0, context)
                base += CandidateAction("clipboard_hint", 0.45, 0.9, 0.0, 30.0)
            }
            ActionKind.EXECUTE -> {
                base += CandidateAction("direct_execute", 0.96, 0.86, 0.12, 80.0, context)
                base += CandidateAction("ask_confirm", 0.4, 0.95, 0.0, 40.0)
                base += CandidateAction("vague_chat", 0.2, 0.6, 0.0, 20.0)
            }
            ActionKind.SWITCH -> {
                base += CandidateAction("preempt_and_execute", 0.98, 0.88, 0.1, 60.0, 0.4)
                base += CandidateAction("continue_old_task", 0.3, 0.7, 0.2, 50.0)
            }
            ActionKind.QUERY -> {
                base += CandidateAction("local_knowledge", 0.95, 0.84, 0.0, 90.0, context)
                base += CandidateAction("browse_web", 0.72, 0.7, 0.05, 900.0, 0.1)
                base += CandidateAction("small_talk", 0.25, 0.8, 0.0, 20.0)
            }
            ActionKind.CHAT -> {
                base += CandidateAction("dialogue_reply", 0.9, 0.9, 0.0, 35.0, context)
                base += CandidateAction("tool_probe", 0.35, 0.7, 0.02, 120.0)
            }
        }
        // 电竞/紧急模式额外提高快路径权重，压低慢速长链路
        if (mode != Mode.DETAIL) {
            base += CandidateAction("fast_ack", 0.82, 0.97, 0.0, 8.0, 0.2)
        }
        return base.filter { it.enabled }
    }

    private fun briefAck(
        raw: String,
        effective: String,
        kind: ActionKind,
        mode: Mode,
        cancelled: Boolean,
        interrupted: Boolean
    ): String {
        if (kind == ActionKind.CANCEL) return "好，已停。"
        if (mode == Mode.EMERGENCY) return "收到，马上。"
        if (cancelled && interrupted) {
            return when (kind) {
                ActionKind.EXECUTE, ActionKind.SWITCH -> "好，切，直接办。"
                ActionKind.QUERY -> "好，换，马上查。"
                else -> "好，换。"
            }
        }
        if (kind == ActionKind.EXECUTE || kind == ActionKind.SWITCH) {
            return if (mode == Mode.AGILE_ESPORTS) "收到，直接办。" else "好，我来处理：${effective.take(18)}"
        }
        if (mode == Mode.AGILE_ESPORTS) return "收到，快说。"
        return ""
    }

    /**
     * 有限深度决策树：对候选动作做两层前瞻搜索；每个节点同时按“收益 − 风险 − 代价”评估，
     * 并带有对最坏情况的保守折扣，避免选到高风险/高延迟动作。
     */
    object DecisionTree {
        fun choose(actions: List<CandidateAction>, depth: Int = 2): CandidateAction? {
            val pool = actions.filter { it.enabled }.take(6)
            if (pool.isEmpty()) return null
            var best: CandidateAction? = null
            var bestScore = Double.NEGATIVE_INFINITY
            for (a in pool) {
                val worstCasePenalty = a.safetyRisk * 2.0 + if (a.costMs > 500.0) 0.8 else 0.0
                val rest = pool.filter { it.name != a.name }
                val lookahead = if (depth > 1 && rest.isNotEmpty()) {
                    rest.maxOfOrNull { it.utility() * 0.35 - it.safetyRisk * 0.8 } ?: 0.0
                } else 0.0
                val score = a.utility() - worstCasePenalty + lookahead
                if (score > bestScore) {
                    bestScore = score
                    best = a
                }
            }
            return best
        }

        fun evaluateSequence(actions: List<CandidateAction>, depth: Int = 2): Double {
            if (actions.isEmpty() || depth <= 0) return 0.0
            val head = actions.first()
            val tail = actions.drop(1)
            val next = if (tail.isEmpty()) 0.0 else evaluateSequence(tail, depth - 1) * 0.6
            return head.utility() + next
        }
    }
}
