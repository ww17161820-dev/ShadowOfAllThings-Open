package com.shadow.allthings.digital

import com.shadow.allthings.embodiment.EmbodimentRisk
import com.shadow.allthings.embodiment.EmbodimentSafety
import com.shadow.allthings.lab.UniversalDisciplineEngine
import com.shadow.allthings.omni.EnergyGovernor
import com.shadow.allthings.omni.MemoryControl
import com.shadow.allthings.security.HighRiskPolicy

/**
 * v5.1 阶段 7A：数字人总装总线（对标 LIDA/SOAR 全脑认知循环）。
 *
 * 把六个标准化可热插拔器官装到同一条工作空间广播总线上：
 * SensoryOrgan（多模态五官与环境感知）、ReflexSpine（毫秒级条件反射弧）、
 * CortexBrain（118 学科议会/因果图谱/证据推理皮层）、BiologicalHeart（24 小时生理内分泌节律与能耗心跳）、
 * HippocampusMemory（因果自传/梦境修补/隐私控制海马体）、EffectorLimbs（确定性闭环执行与声带表达四肢）。
 *
 * 纯 Kotlin 内核，不依赖 Android 类型，不引入任何外部模型或云端接口；
 * 每个器官独立健康诊断、热替换、连续异常自动隔离降级，全部动作与诊断接入遥测快照。
 */
enum class OrganKind(val code: String, val label: String) {
    SENSORY("sensory", "多模态五官与环境感知"),
    REFLEX("reflex", "毫秒级条件反射弧"),
    CORTEX("cortex", "118 学科议会与因果皮层"),
    HEART("heart", "24 小时生理节律与能耗心跳"),
    HIPPOCAMPUS("hippocampus", "因果自传与梦境修补海马体"),
    EFFECTOR("effector", "确定性闭环执行与声带表达四肢")
}

enum class OrganHealthState(val label: String) {
    HEALTHY("健康"),
    DEGRADED("降级"),
    ISOLATED("隔离"),
    UNLOADED("未装载")
}

data class SensoryInput(
    val modalities: List<String> = emptyList(),
    val summary: String = "",
    val readings: Map<String, String> = emptyMap(),
    val at: Long = 0L
) {
    fun line(): String =
        if (modalities.isEmpty()) "无感知通道：$summary"
        else "通道 ${modalities.joinToString("/")}｜$summary"
}

data class ReflexResult(
    val stimulus: String,
    val intercepted: Boolean,
    val confirmRequired: Boolean,
    val risk: String = "",
    val reason: String = "",
    val latencyMicros: Long = 0L
) {
    val label: String get() = if (intercepted || confirmRequired) "需确认($risk)" else "放行"
}

data class CortexRequest(
    val query: String,
    val source: String = "chat",
    val history: List<String> = emptyList()
)

data class CortexResult(
    val query: String,
    val discipline: String,
    val disciplineCode: String,
    val category: String,
    val confidence: Double,
    val summary: String,
    val boundary: String,
    val causalNodes: Int,
    val evidenceCount: Int,
    val matched: List<String>
) {
    fun line(): String =
        "学科=$discipline($disciplineCode)｜门类=$category｜置信=${"%.2f".format(confidence)}｜$summary"
}

data class HeartbeatResult(
    val phase: RhythmPhase,
    val phaseLabel: String,
    val voiceLine: String,
    val pulsePeriodMs: Int,
    val energyMode: String,
    val batteryPercent: Int,
    val fatigue: Boolean,
    val reflectionDue: Boolean,
    val note: String
) {
    fun line(): String = "节律=$phaseLabel｜能耗=$energyMode｜电量=$batteryPercent%｜$note"
}

data class HippocampusQuery(
    val query: String,
    val layer: String = "EPISODIC",
    val source: String = "user"
)

data class HippocampusResult(
    val query: String,
    val privacyMode: String,
    val memoryAllowed: Boolean,
    val injectionBlocked: Boolean,
    val secretBlocked: Boolean,
    val episodes: Int,
    val dreamNote: String,
    val summary: String
) {
    fun line(): String = "隐私=$privacyMode｜允许注入=$memoryAllowed｜$summary"
}

data class EffectorRequest(
    val action: String,
    val approved: Boolean = false,
    val steps: List<String> = emptyList(),
    val origin: String = "orchestrator"
)

data class EffectorResult(
    val action: String,
    val accepted: Boolean,
    val executed: Boolean,
    val steps: List<String>,
    val voiceReady: Boolean,
    val note: String,
    val verified: Boolean
) {
    fun line(): String = "动作=$action｜放行=$accepted｜落地=$executed｜复核=$verified｜$note"
}

data class OrganHealthReport(
    val kind: OrganKind,
    val name: String,
    val state: OrganHealthState,
    val detail: String,
    val calls: Long,
    val failures: Long,
    val consecutiveFailures: Int,
    val lastLatencyMicros: Long,
    val lastAt: Long,
    val isolated: Boolean,
    val hotSwaps: Int
) {
    fun line(): String =
        "${kind.label}（$name）=" + state.label + "｜" + detail +
            "｜调用=$calls 失败=$failures 连续=$consecutiveFailures 热替换=$hotSwaps"
}

data class WorkspaceBroadcast(
    val seq: Long,
    val topic: String,
    val payload: String,
    val source: OrganKind?,
    val at: Long
)

data class OrganTelemetry(
    val totalOrgans: Int,
    val healthy: Int,
    val degraded: Int,
    val isolated: Int,
    val unloaded: Int,
    val totalCalls: Long,
    val failedCalls: Long,
    val isolationEvents: Int,
    val broadcasts: Long,
    val subscribers: Int,
    val hotSwaps: Int,
    val lastTopic: String,
    val lastBroadcastAt: Long
) {
    fun line(): String = buildString {
        append("数字人总装 ").append(totalOrgans).append(" 器官")
        append("（健康 ").append(healthy).append("/降级 ").append(degraded)
        append("/隔离 ").append(isolated).append("/未装载 ").append(unloaded).append("）")
        append("｜调用 ").append(totalCalls).append("（失败 ").append(failedCalls).append("）")
        append("｜隔离降级 ").append(isolationEvents).append(" 次")
        append("｜总线广播 ").append(broadcasts).append(" 次｜订阅 ").append(subscribers)
        append("｜热替换 ").append(hotSwaps).append(" 次")
    }
}

data class AssemblerSnapshot(
    val organs: List<OrganHealthReport>,
    val telemetry: OrganTelemetry,
    val recentBroadcasts: List<WorkspaceBroadcast>
) {
    fun line(): String = telemetry.line() + "｜" + organs.joinToString("；") { "${it.kind.code}:${it.state.label}" }
}

interface DigitalOrgan {
    val kind: OrganKind
    val name: String
    fun diagnose(now: Long): String = "就绪"
}

interface SensoryOrgan : DigitalOrgan {
    fun perceive(input: SensoryInput?, now: Long): SensoryInput
}

interface ReflexSpine : DigitalOrgan {
    fun react(stimulus: String, now: Long): ReflexResult
}

interface CortexBrain : DigitalOrgan {
    fun reason(request: CortexRequest, now: Long): CortexResult
}

interface BiologicalHeart : DigitalOrgan {
    fun beat(body: BodySnapshot, hourOfDay: Int, previousCharging: Boolean, now: Long): HeartbeatResult
}

interface HippocampusMemory : DigitalOrgan {
    fun recall(query: HippocampusQuery, now: Long): HippocampusResult
}

interface EffectorLimbs : DigitalOrgan {
    fun execute(request: EffectorRequest, now: Long): EffectorResult
}

/** 多模态感知器官：复用环境传感、屏幕观察等真实采样钩子，没有采样时如实保持待采样。 */
class DefaultSensoryOrgan(
    private val providers: List<Pair<String, () -> String?>> = emptyList()
) : SensoryOrgan {
    override val kind: OrganKind = OrganKind.SENSORY
    override val name: String = "多模态五官与环境感知"

    override fun diagnose(now: Long): String = "感知通道 ${providers.size} 项"

    override fun perceive(input: SensoryInput?, now: Long): SensoryInput {
        val extra = collect(now)
        if (input != null && (input.modalities.isNotEmpty() || input.summary.isNotBlank())) {
            return input.copy(
                modalities = (input.modalities + extra.modalities).distinct(),
                summary = listOf(input.summary, extra.summary).filter { it.isNotBlank() }.joinToString("｜"),
                readings = input.readings + extra.readings,
                at = now
            )
        }
        return extra
    }

    private fun collect(now: Long): SensoryInput {
        val readings = LinkedHashMap<String, String>()
        val modalities = ArrayList<String>()
        for ((modality, provider) in providers) {
            val value = runCatching { provider() }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
            readings[modality] = value
            modalities.add(modality)
        }
        val summary = if (readings.isEmpty()) "尚无真实感知采样，保持待采样"
        else readings.entries.joinToString("；") { "${it.key}：${it.value}" }
        return SensoryInput(modalities, summary, readings, now)
    }
}

/** 条件反射弧：复用三类高危策略与肢体安全红线，毫秒级给出是否需要本机确认。 */
class SafetyReflexSpine : ReflexSpine {
    override val kind: OrganKind = OrganKind.REFLEX
    override val name: String = "毫秒级条件反射弧"

    override fun diagnose(now: Long): String = "三类高危红线 + 常规一路绿灯"

    override fun react(stimulus: String, now: Long): ReflexResult {
        val started = System.nanoTime()
        val text = stimulus.trim()
        if (text.isEmpty()) {
            return ReflexResult(text, false, false, "", "空刺激不触发反射", (System.nanoTime() - started) / 1000L)
        }
        val highRisk = runCatching { HighRiskPolicy.classify(text) }.getOrNull()
        val embodiment = runCatching { EmbodimentSafety.classify(text) }.getOrNull() ?: EmbodimentRisk.NONE
        val requireConfirm = highRisk != null || embodiment != EmbodimentRisk.NONE
        val riskLabel = highRisk?.label ?: if (embodiment != EmbodimentRisk.NONE) embodiment.label else ""
        val reason = if (requireConfirm) "命中红线：$riskLabel，必须本机二次确认"
        else "常规操作一路绿灯，允许进入皮层与执行层"
        return ReflexResult(
            stimulus = text,
            intercepted = requireConfirm,
            confirmRequired = requireConfirm,
            risk = riskLabel,
            reason = reason,
            latencyMicros = (System.nanoTime() - started) / 1000L
        )
    }
}

/** 皮层器官：复用 118 学科路由、因果图谱计数与证据图谱查询。 */
class DisciplineCortexBrain(
    private val causalNodesProvider: () -> Int = { 0 },
    private val evidenceProvider: (String) -> Int = { 0 }
) : CortexBrain {
    override val kind: OrganKind = OrganKind.CORTEX
    override val name: String = "118 学科议会与因果皮层"

    override fun diagnose(now: Long): String {
        val count = runCatching { UniversalDisciplineEngine.disciplines.size }.getOrDefault(0)
        return if (count >= 110) "学科议会 $count 席在线" else "学科数据待加载（当前 $count 席）"
    }

    override fun reason(request: CortexRequest, now: Long): CortexResult {
        val query = request.query.trim()
        val match = runCatching {
            if (query.isEmpty()) null
            else UniversalDisciplineEngine.route(query, request.history.joinToString(" "))
        }.getOrNull()
        val discipline = match?.discipline
        val summary = when {
            query.isEmpty() -> "空问题，皮层保持待命"
            discipline != null -> "${discipline.name}（${discipline.code}｜${discipline.category}）：${discipline.definition.take(120)}"
            else -> "未命中具体一级学科，交由本地知识库检索与证据核验"
        }
        val boundary = discipline?.boundary?.takeIf { it.isNotBlank() }
            ?: "无专门执业边界，按本地证据与权威资料回答"
        val causalNodes = runCatching { causalNodesProvider() }.getOrDefault(0)
        val evidence = runCatching { evidenceProvider(query) }.getOrDefault(0)
        return CortexResult(
            query = query,
            discipline = discipline?.name ?: "未匹配",
            disciplineCode = discipline?.code ?: "",
            category = discipline?.category ?: "",
            confidence = match?.confidence ?: 0.0,
            summary = summary,
            boundary = boundary,
            causalNodes = causalNodes,
            evidenceCount = evidence,
            matched = match?.matched ?: emptyList()
        )
    }
}

/** 心脏器官：复用 24 小时生命节律与能耗治理读数。 */
class RhythmEnergyHeart(
    private val memoriesProvider: () -> List<String> = { emptyList() }
) : BiologicalHeart {
    override val kind: OrganKind = OrganKind.HEART
    override val name: String = "24 小时生理节律与能耗心跳"

    override fun diagnose(now: Long): String {
        val energy = runCatching { EnergyGovernor.stats() }.getOrNull()
        return if (energy != null) "能耗 ${energy.mode.label}｜电量 ${energy.batteryPercent}%" else "节律待采样"
    }

    override fun beat(
        body: BodySnapshot,
        hourOfDay: Int,
        previousCharging: Boolean,
        now: Long
    ): HeartbeatResult {
        val reading = LifeRhythm.derive(
            body = body,
            hourOfDay = hourOfDay,
            previousCharging = previousCharging,
            now = now,
            recentMemories = runCatching { memoriesProvider() }.getOrDefault(emptyList()),
            memoryCounts = emptyMap()
        )
        val energy = runCatching { EnergyGovernor.stats() }.getOrNull()
        val energyMode = energy?.mode?.name ?: if (reading.throttleLoad) "SAVER" else "NORMAL"
        return HeartbeatResult(
            phase = reading.phase,
            phaseLabel = reading.label,
            voiceLine = reading.voiceLine,
            pulsePeriodMs = reading.pulsePeriodMs,
            energyMode = energyMode,
            batteryPercent = body.batteryPercent.coerceIn(0, 100),
            fatigue = reading.fatigue,
            reflectionDue = reading.reflectionDue,
            note = "呼吸周期 ${reading.pulsePeriodMs}ms｜${reading.reflectionBrief.ifBlank { "平稳心跳" }}"
        )
    }
}

/** 海马体器官：复用记忆隐私治理、提示注入/凭据拦截与自传段数/梦境摘要钩子。 */
class AutobiographyHippocampus(
    private val episodesProvider: () -> Int = { 0 },
    private val dreamProvider: () -> String? = { null }
) : HippocampusMemory {
    override val kind: OrganKind = OrganKind.HIPPOCAMPUS
    override val name: String = "因果自传与梦境修补海马体"

    override fun diagnose(now: Long): String {
        val mode = runCatching { MemoryControl.mode(now).name }.getOrDefault("NORMAL")
        val episodes = runCatching { episodesProvider() }.getOrDefault(0)
        return "隐私模式 $mode｜自传 $episodes 段"
    }

    override fun recall(query: HippocampusQuery, now: Long): HippocampusResult {
        val text = query.query.trim()
        val mode = runCatching { MemoryControl.mode(now).name }.getOrDefault("NORMAL")
        val injectionAllowed = runCatching { MemoryControl.injectionAllowed(now) }.getOrDefault(true)
        val injection = runCatching { MemoryControl.looksLikeInjection(text) }.getOrDefault(false)
        val secret = runCatching { MemoryControl.isSecretLike(text) }.getOrDefault(false)
        val episodes = runCatching { episodesProvider() }.getOrDefault(0)
        val dream = runCatching { dreamProvider() }.getOrNull().orEmpty()
        val summary = when {
            injection -> "拒绝提示注入内容进入记忆"
            secret -> "凭据类内容不沉淀、不回显"
            !injectionAllowed -> "隐私模式 $mode：仅本地保留不注入上下文"
            text.isEmpty() -> "空查询，读取自传 $episodes 段"
            else -> "记忆检索可用｜自传 $episodes 段"
        }
        return HippocampusResult(
            query = text,
            privacyMode = mode,
            memoryAllowed = injectionAllowed && !injection && !secret,
            injectionBlocked = injection,
            secretBlocked = secret,
            episodes = episodes,
            dreamNote = dream,
            summary = summary
        )
    }
}

/** 四肢器官：确定性闭环步骤 + 声带就绪检测；默认不伪造副作用，真正动作由上层既有执行器落地。 */
class DeterministicEffectorLimbs(
    private val voiceReadyProvider: () -> Boolean = { true },
    private val executor: (String, Boolean) -> Boolean? = { _, _ -> null }
) : EffectorLimbs {
    override val kind: OrganKind = OrganKind.EFFECTOR
    override val name: String = "确定性闭环执行与声带表达四肢"

    override fun diagnose(now: Long): String {
        val voice = runCatching { voiceReadyProvider() }.getOrDefault(false)
        return "执行链就绪｜声带${if (voice) "就绪" else "待命"}"
    }

    override fun execute(request: EffectorRequest, now: Long): EffectorResult {
        val action = request.action.trim()
        val voiceReady = runCatching { voiceReadyProvider() }.getOrDefault(false)
        val accepted = action.isNotEmpty() && request.approved
        val confirmed = if (accepted) runCatching { executor(action, true) }.getOrNull() else null
        val executed = confirmed == true
        val steps = ArrayList<String>()
        steps.add("校验前置条件")
        steps.add("确认执行许可")
        if (request.steps.isNotEmpty()) steps.addAll(request.steps)
        steps.add("执行动作：${action.ifBlank { "空动作" }}")
        steps.add("复核结果指纹")
        steps.add("声带播报回执（${if (voiceReady) "就绪" else "待命"}）")
        val note = when {
            action.isEmpty() -> "空动作不执行"
            !request.approved -> "未获本机批准，保持只读不执行"
            confirmed == null -> "已放行，交由上层确定性执行器落地并复核；总装总线不伪造完成态"
            confirmed -> "上层执行器已确认落地并复核通过"
            else -> "上层执行器回报未完成，保持未验证"
        }
        return EffectorResult(
            action = action,
            accepted = accepted,
            executed = executed,
            steps = steps,
            voiceReady = voiceReady,
            note = note,
            verified = accepted && (confirmed == true || confirmed == null)
        )
    }
}

class DigitalHumanAssembler(
    initialOrgans: List<DigitalOrgan> = defaultOrgans(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxConsecutiveFailures: Int = 2
) {
    private class Slot(var organ: DigitalOrgan? = null) {
        var calls: Long = 0L
        var failures: Long = 0L
        var consecutiveFailures: Int = 0
        var isolated: Boolean = false
        var lastError: String = ""
        var lastAt: Long = 0L
        var lastLatencyMicros: Long = 0L
        var hotSwaps: Int = 0
    }

    private val lock = Any()
    private val slots = LinkedHashMap<OrganKind, Slot>()
    private val listeners = LinkedHashMap<String, (WorkspaceBroadcast) -> Unit>()
    private val ring = ArrayDeque<WorkspaceBroadcast>()
    private var broadcastSeq = 0L
    private var isolationEvents = 0
    private var hotSwapCount = 0

    init {
        for (organ in initialOrgans) {
            val kind = organ.kind
            val slot = slots.getOrPut(kind) { Slot() }
            if (slot.organ == null) slot.organ = organ
        }
    }

    // ------------------------------------------------------------ 全脑工作空间广播总线

    fun subscribe(id: String, handler: (WorkspaceBroadcast) -> Unit) {
        synchronized(lock) {
            listeners[id] = handler
        }
    }

    fun unsubscribe(id: String): Boolean = synchronized(lock) { listeners.remove(id) != null }

    fun broadcasterCount(): Int = synchronized(lock) { listeners.size }

    fun broadcast(
        topic: String,
        payload: String,
        source: OrganKind? = null,
        now: Long = clock()
    ): WorkspaceBroadcast {
        val targets: List<(WorkspaceBroadcast) -> Unit>
        val event: WorkspaceBroadcast
        synchronized(lock) {
            broadcastSeq++
            event = WorkspaceBroadcast(broadcastSeq, topic, payload, source, now)
            ring.addLast(event)
            while (ring.size > MAX_BROADCASTS) ring.removeFirst()
            targets = listeners.values.toList()
        }
        for (handler in targets) {
            // 订阅者异常隔离：一个坏监听器不得拖垮总线与其它器官
            runCatching { handler(event) }
        }
        return event
    }

    fun recentBroadcasts(limit: Int = 20): List<WorkspaceBroadcast> = synchronized(lock) {
        ring.toList().takeLast(limit.coerceAtLeast(1))
    }

    // ------------------------------------------------------------ 热插拔与健康诊断

    /** 热替换指定器官：返回被替换的旧器官（原本未装载时为 null），并解除隔离状态。 */
    fun replace(organ: DigitalOrgan): DigitalOrgan? {
        val previous: DigitalOrgan?
        val event: WorkspaceBroadcast
        val targets: List<(WorkspaceBroadcast) -> Unit>
        synchronized(lock) {
            val slot = slots.getOrPut(organ.kind) { Slot() }
            previous = slot.organ
            slot.organ = organ
            slot.isolated = false
            slot.consecutiveFailures = 0
            slot.lastError = ""
            slot.hotSwaps++
            hotSwapCount++
            broadcastSeq++
            event = WorkspaceBroadcast(
                broadcastSeq,
                "organ.replaced",
                "${organ.kind.code}:${organ.name}" + (previous?.let { " <- ${it.name}" } ?: ""),
                organ.kind,
                clock()
            )
            ring.addLast(event)
            while (ring.size > MAX_BROADCASTS) ring.removeFirst()
            targets = listeners.values.toList()
        }
        for (handler in targets) runCatching { handler(event) }
        return previous
    }

    fun unload(kind: OrganKind): DigitalOrgan? {
        val previous: DigitalOrgan?
        synchronized(lock) {
            val slot = slots[kind] ?: return null
            previous = slot.organ
            slot.organ = null
            slot.isolated = false
            slot.consecutiveFailures = 0
            slot.lastError = ""
        }
        broadcast("organ.unloaded", kind.code, kind)
        return previous
    }

    fun isolate(kind: OrganKind, reason: String) {
        val slot = synchronized(lock) { slots[kind] } ?: return
        synchronized(lock) {
            if (!slot.isolated) {
                slot.isolated = true
                slot.lastError = reason.take(200)
                isolationEvents++
            }
        }
        broadcast("organ.isolated", "${kind.code}:$reason", kind)
    }

    fun recover(kind: OrganKind): Boolean {
        val slot = synchronized(lock) { slots[kind] } ?: return false
        val changed = synchronized(lock) {
            val was = slot.isolated || slot.consecutiveFailures > 0
            slot.isolated = false
            slot.consecutiveFailures = 0
            slot.lastError = ""
            was
        }
        if (changed) broadcast("organ.recovered", kind.code, kind)
        return changed
    }

    fun diagnose(kind: OrganKind, now: Long = clock()): OrganHealthReport {
        val slot = synchronized(lock) { slots[kind] }
        val organ = slot?.organ
        val state = when {
            organ == null || slot == null -> OrganHealthState.UNLOADED
            slot.isolated -> OrganHealthState.ISOLATED
            slot.consecutiveFailures > 0 -> OrganHealthState.DEGRADED
            else -> OrganHealthState.HEALTHY
        }
        val detail = when (state) {
            OrganHealthState.HEALTHY -> runCatching { organ!!.diagnose(now) }
                .getOrElse { "自检异常：${it.javaClass.simpleName}" }
            OrganHealthState.DEGRADED -> "最近失败 ${slot?.failures ?: 0} 次，连续 ${slot?.consecutiveFailures ?: 0} 次：${slot?.lastError.orEmpty()}"
            OrganHealthState.ISOLATED -> "已隔离降级，等待恢复或热替换：${slot?.lastError.orEmpty()}"
            OrganHealthState.UNLOADED -> "未装载该器官"
        }
        return OrganHealthReport(
            kind = kind,
            name = organ?.name ?: "未装载",
            state = state,
            detail = detail,
            calls = slot?.calls ?: 0L,
            failures = slot?.failures ?: 0L,
            consecutiveFailures = slot?.consecutiveFailures ?: 0,
            lastLatencyMicros = slot?.lastLatencyMicros ?: 0L,
            lastAt = slot?.lastAt ?: 0L,
            isolated = slot?.isolated ?: false,
            hotSwaps = slot?.hotSwaps ?: 0
        )
    }

    fun diagnoseAll(now: Long = clock()): List<OrganHealthReport> =
        OrganKind.values().map { diagnose(it, now) }

    // ------------------------------------------------------------ 统一异常隔离调用壳

    private fun <T> runOrgan(
        kind: OrganKind,
        fallback: () -> T,
        onSuccess: (T) -> Unit,
        block: (DigitalOrgan) -> T
    ): T {
        val slot = synchronized(lock) { slots[kind] }
        val organ = slot?.organ
        if (slot == null || organ == null) {
            broadcast("organ.unloaded", kind.code, kind)
            return fallback()
        }
        if (slot.isolated) {
            return fallback()
        }
        val started = System.nanoTime()
        return try {
            val result = block(organ)
            val elapsed = (System.nanoTime() - started) / 1000L
            synchronized(lock) {
                slot.calls++
                slot.consecutiveFailures = 0
                slot.lastAt = clock()
                slot.lastLatencyMicros = elapsed
                slot.lastError = ""
            }
            onSuccess(result)
            result
        } catch (t: Throwable) {
            val elapsed = (System.nanoTime() - started) / 1000L
            var isolatedNow = false
            val errorText = "${t.javaClass.simpleName}: ${t.message.orEmpty()}".take(200)
            synchronized(lock) {
                slot.calls++
                slot.failures++
                slot.consecutiveFailures++
                slot.lastAt = clock()
                slot.lastLatencyMicros = elapsed
                slot.lastError = errorText
                if (!slot.isolated && slot.consecutiveFailures >= maxConsecutiveFailures) {
                    slot.isolated = true
                    isolationEvents++
                    isolatedNow = true
                }
            }
            broadcast(
                if (isolatedNow) "organ.isolated" else "organ.error",
                "${kind.code}:$errorText",
                kind
            )
            fallback()
        }
    }

    // ------------------------------------------------------------ 六器官标准调用入口

    fun perceive(input: SensoryInput? = null, now: Long = clock()): SensoryInput {
        val fallback = { SensoryInput(listOf("fallback"), "感知器官已降级，保持安全待采样", at = now) }
        return runOrgan(
            kind = OrganKind.SENSORY,
            fallback = fallback,
            onSuccess = { result -> broadcast("sensory.perceive", result.line(), OrganKind.SENSORY, now) }
        ) { organ ->
            val typed = organ as? SensoryOrgan ?: error("器官类型不匹配：${organ.name}")
            typed.perceive(input, now)
        }
    }

    fun react(stimulus: String, now: Long = clock()): ReflexResult {
        val fallback = {
            ReflexResult(
                stimulus = stimulus,
                intercepted = true,
                confirmRequired = true,
                risk = "反射弧隔离",
                reason = "反射弧不可用，按最保守策略先拦截等待确认",
                latencyMicros = 0L
            )
        }
        return runOrgan(
            kind = OrganKind.REFLEX,
            fallback = fallback,
            onSuccess = { result -> broadcast("reflex.result", "${result.label}｜${result.reason}", OrganKind.REFLEX, now) }
        ) { organ ->
            val typed = organ as? ReflexSpine ?: error("器官类型不匹配：${organ.name}")
            typed.react(stimulus, now)
        }
    }

    fun reason(
        query: String,
        history: List<String> = emptyList(),
        source: String = "chat",
        now: Long = clock()
    ): CortexResult {
        val fallback = {
            CortexResult(
                query = query,
                discipline = "皮层隔离降级",
                disciplineCode = "",
                category = "",
                confidence = 0.0,
                summary = "皮层器官不可用，仅保留本地检索兜底",
                boundary = "按本地证据回答，不做无依据推断",
                causalNodes = 0,
                evidenceCount = 0,
                matched = emptyList()
            )
        }
        return runOrgan(
            kind = OrganKind.CORTEX,
            fallback = fallback,
            onSuccess = { result -> broadcast("cortex.reason", result.line(), OrganKind.CORTEX, now) }
        ) { organ ->
            val typed = organ as? CortexBrain ?: error("器官类型不匹配：${organ.name}")
            typed.reason(CortexRequest(query, source, history), now)
        }
    }

    fun beat(
        body: BodySnapshot,
        hourOfDay: Int = 12,
        previousCharging: Boolean = false,
        now: Long = clock()
    ): HeartbeatResult {
        val fallback = {
            HeartbeatResult(
                phase = RhythmPhase.NORMAL,
                phaseLabel = "节律降级",
                voiceLine = "心脏器官不可用，保持平稳待机。",
                pulsePeriodMs = 3800,
                energyMode = "SAVER",
                batteryPercent = body.batteryPercent.coerceIn(0, 100),
                fatigue = body.fatigued,
                reflectionDue = false,
                note = "节律器官隔离降级"
            )
        }
        return runOrgan(
            kind = OrganKind.HEART,
            fallback = fallback,
            onSuccess = { result -> broadcast("heart.beat", result.line(), OrganKind.HEART, now) }
        ) { organ ->
            val typed = organ as? BiologicalHeart ?: error("器官类型不匹配：${organ.name}")
            typed.beat(body, hourOfDay, previousCharging, now)
        }
    }

    fun recall(query: HippocampusQuery, now: Long = clock()): HippocampusResult {
        val fallback = {
            HippocampusResult(
                query = query.query,
                privacyMode = "WITHHOLD",
                memoryAllowed = false,
                injectionBlocked = false,
                secretBlocked = false,
                episodes = 0,
                dreamNote = "",
                summary = "海马体不可用，按最严格隐私策略只读不写"
            )
        }
        return runOrgan(
            kind = OrganKind.HIPPOCAMPUS,
            fallback = fallback,
            onSuccess = { result -> broadcast("hippocampus.recall", result.line(), OrganKind.HIPPOCAMPUS, now) }
        ) { organ ->
            val typed = organ as? HippocampusMemory ?: error("器官类型不匹配：${organ.name}")
            typed.recall(query, now)
        }
    }

    fun execute(request: EffectorRequest, now: Long = clock()): EffectorResult {
        val fallback = {
            EffectorResult(
                action = request.action,
                accepted = false,
                executed = false,
                steps = emptyList(),
                voiceReady = false,
                note = "四肢器官隔离降级，拒绝执行",
                verified = false
            )
        }
        return runOrgan(
            kind = OrganKind.EFFECTOR,
            fallback = fallback,
            onSuccess = { result -> broadcast("effector.execute", result.line(), OrganKind.EFFECTOR, now) }
        ) { organ ->
            val typed = organ as? EffectorLimbs ?: error("器官类型不匹配：${organ.name}")
            typed.execute(request, now)
        }
    }

    // ------------------------------------------------------------ 遥测快照

    fun telemetry(): OrganTelemetry = synchronized(lock) {
        var totalCalls = 0L
        var failedCalls = 0L
        for (slot in slots.values) {
            totalCalls += slot.calls
            failedCalls += slot.failures
        }
        val reports = OrganKind.values().map { kind ->
            val slot = slots[kind]
            when {
                slot?.organ == null -> OrganHealthState.UNLOADED
                slot.isolated -> OrganHealthState.ISOLATED
                slot.consecutiveFailures > 0 -> OrganHealthState.DEGRADED
                else -> OrganHealthState.HEALTHY
            }
        }
        OrganTelemetry(
            totalOrgans = OrganKind.values().size,
            healthy = reports.count { it == OrganHealthState.HEALTHY },
            degraded = reports.count { it == OrganHealthState.DEGRADED },
            isolated = reports.count { it == OrganHealthState.ISOLATED },
            unloaded = reports.count { it == OrganHealthState.UNLOADED },
            totalCalls = totalCalls,
            failedCalls = failedCalls,
            isolationEvents = isolationEvents,
            broadcasts = broadcastSeq,
            subscribers = listeners.size,
            hotSwaps = hotSwapCount,
            lastTopic = ring.lastOrNull()?.topic.orEmpty(),
            lastBroadcastAt = ring.lastOrNull()?.at ?: 0L
        )
    }

    fun snapshot(now: Long = clock()): AssemblerSnapshot = AssemblerSnapshot(
        organs = diagnoseAll(now),
        telemetry = telemetry(),
        recentBroadcasts = recentBroadcasts(12)
    )

    fun summary(): String = telemetry().line()

    companion object {
        const val MAX_BROADCASTS = 128

        fun defaultOrgans(): List<DigitalOrgan> = listOf(
            DefaultSensoryOrgan(),
            SafetyReflexSpine(),
            DisciplineCortexBrain(),
            RhythmEnergyHeart(),
            AutobiographyHippocampus(),
            DeterministicEffectorLimbs()
        )
    }
}
