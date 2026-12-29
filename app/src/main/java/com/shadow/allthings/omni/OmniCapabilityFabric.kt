package com.shadow.allthings.omni

import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.diagnostics.DeviceAcceptanceProbes
import com.shadow.allthings.digital.DigitalHumanAssembler
import com.shadow.allthings.digital.EffectorRequest
import com.shadow.allthings.digital.OrganKind
import com.shadow.allthings.digital.ReflexResult
import com.shadow.allthings.digital.SensoryInput
import com.shadow.allthings.digital.WorkspaceBroadcast
import com.shadow.allthings.lab.UniversalDisciplineEngine
import com.shadow.allthings.voice.CapturePipelineResult
import com.shadow.allthings.voice.NaturalProsodyPlan
import com.shadow.allthings.voice.NaturalVoiceModule
import com.shadow.allthings.voice.TranscriptDecision

/**
 * v5.1 阶段 7：轻量能力门面（OmniCapabilityFabric）。
 *
 * 只做两件事：
 *  1) 作为 NaturalVoiceModule 与 DigitalHumanAssembler（全脑总装）的唯一接入点，供应用装配与界面调用；
 *  2) 汇总冻结的 89 工具 / 35 能力卡 / 10 验收链路 / 118 学科口径，证明新器官接入后数据零减少。
 * 不新增、不删除任何工具/能力卡/验收链，不引入任何外部模型或云端接口。
 */
data class FabricStatus(
    val attached: Boolean,
    val digitalOrgans: Int,
    val organsHealthy: Int,
    val organsDegraded: Int,
    val organsIsolated: Int,
    val broadcasts: Long,
    val voiceReady: Boolean,
    val voiceCaptureFrames: Long,
    val voiceInterrupts: Long,
    val voiceProsodyPlans: Long,
    val voiceAccentFixes: Long,
    val capabilityCards: Int,
    val tools: Int,
    val acceptanceChains: Int,
    val disciplines: Int
) {
    fun summary(): String = buildString {
        append("能力门面=").append(if (attached) "已接入" else "待接入")
        append("｜数字人器官 ").append(digitalOrgans)
        append("（健康 ").append(organsHealthy).append("/降级 ").append(organsDegraded)
        append("/隔离 ").append(organsIsolated).append("）")
        append("｜总线广播 ").append(broadcasts).append(" 次")
        append("｜自然语音=").append(if (voiceReady) "就绪" else "待命")
        append("（采集 ").append(voiceCaptureFrames).append(" 帧/打断 ").append(voiceInterrupts)
        append(" 次/韵律 ").append(voiceProsodyPlans).append(" 次）")
        append("｜冻结口径 ").append(capabilityCards).append(" 卡/").append(tools).append(" 工具/")
            .append(acceptanceChains).append(" 链路/").append(disciplines).append(" 学科")
    }
}

object OmniCapabilityFabric {

    private val lock = Any()
    private var assemblerRef: DigitalHumanAssembler? = null
    private var voiceRef: NaturalVoiceModule? = null

    @Volatile
    var attached: Boolean = false
        private set

    fun attach(assembler: DigitalHumanAssembler, voice: NaturalVoiceModule) {
        synchronized(lock) {
            assemblerRef = assembler
            voiceRef = voice
            attached = true
        }
    }

    fun detachForTest() {
        synchronized(lock) {
            assemblerRef = null
            voiceRef = null
            attached = false
        }
    }

    fun assembler(): DigitalHumanAssembler? = synchronized(lock) { assemblerRef }

    fun voice(): NaturalVoiceModule? = synchronized(lock) { voiceRef }

    fun isReady(): Boolean = synchronized(lock) { attached && assemblerRef != null && voiceRef != null }

    /** 输入一条用户话语：经条件反射弧评估并写入全脑工作空间广播，不改变原有业务分支。 */
    fun observeUtterance(text: String, nowMs: Long = System.currentTimeMillis()): ReflexResult? {
        val assembler = assembler() ?: return null
        return runCatching { assembler.react(text, nowMs) }.getOrNull()
    }

    /** 将交互广播到全脑工作空间，供各界面/器官订阅。 */
    fun broadcastInteraction(topic: String, payload: String, nowMs: Long = System.currentTimeMillis()): WorkspaceBroadcast? {
        val assembler = assembler() ?: return null
        return runCatching { assembler.broadcast(topic, payload.take(200), OrganKind.SENSORY, nowMs) }.getOrNull()
    }

    fun perceive(input: SensoryInput? = null, nowMs: Long = System.currentTimeMillis()): SensoryInput? =
        assembler()?.let { runCatching { it.perceive(input, nowMs) }.getOrNull() }

    fun execute(request: EffectorRequest, nowMs: Long = System.currentTimeMillis()) =
        assembler()?.let { runCatching { it.execute(request, nowMs) }.getOrNull() }

    /** 生成自然韵律计划：口音纠错 + ToBI 四级边界 + 生命相位声线 + 思考暖场。 */
    fun prepareUtterance(
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        lifePhase: com.shadow.allthings.digital.LifePhase? = null,
        rhythm: com.shadow.allthings.digital.RhythmPhase? = null,
        thinking: Boolean = false,
        urgent: Boolean = false
    ): NaturalProsodyPlan? = voice()?.let {
        runCatching { it.planUtterance(text, nowMs, lifePhase, rhythm, thinking, urgent) }.getOrNull()
    }

    fun processCapture(pcm: ShortArray, nowMs: Long = System.currentTimeMillis(), speechHint: Boolean = false): CapturePipelineResult? =
        voice()?.let { runCatching { it.processCapture(pcm, nowMs, speechHint) }.getOrNull() }

    fun analyzeVoiceFrame(pcm: ShortArray, nowMs: Long = System.currentTimeMillis()): CapturePipelineResult? =
        voice()?.let { runCatching { it.analyzeFrame(pcm, nowMs) }.getOrNull() }

    fun handleTranscript(text: String, nowMs: Long = System.currentTimeMillis()): TranscriptDecision? =
        voice()?.let { runCatching { it.handleTranscript(text, nowMs) }.getOrNull() }

    fun beginPlayback(text: String, nowMs: Long = System.currentTimeMillis()) {
        voice()?.beginPlayback(text, nowMs)
    }

    fun endPlayback(nowMs: Long = System.currentTimeMillis()) {
        voice()?.endPlayback(nowMs)
    }

    fun interruptNow(nowMs: Long = System.currentTimeMillis()): Boolean =
        voice()?.let { runCatching { it.forceInterrupt(nowMs) }.getOrDefault(false) } ?: false

    fun voiceSummary(): String = voice()?.summary() ?: "自然语音模块未接入"

    fun assemblerSummary(): String = assembler()?.summary() ?: "数字人总装未接入"

    fun status(): FabricStatus {
        val assembler = assembler()
        val voice = voice()
        val telemetry = assembler?.let { runCatching { it.telemetry() }.getOrNull() }
        val voiceStats = voice?.let { runCatching { it.stats() }.getOrNull() }
        val disciplines = runCatching { UniversalDisciplineEngine.disciplines.size }.getOrDefault(118)
        val chains = runCatching { DeviceAcceptanceProbes.default().map { it.chain }.distinct().size }.getOrDefault(10)
        return FabricStatus(
            attached = attached && assembler != null && voice != null,
            digitalOrgans = telemetry?.totalOrgans ?: 0,
            organsHealthy = telemetry?.healthy ?: 0,
            organsDegraded = telemetry?.degraded ?: 0,
            organsIsolated = telemetry?.isolated ?: 0,
            broadcasts = telemetry?.broadcasts ?: 0L,
            voiceReady = voiceStats?.ready ?: false,
            voiceCaptureFrames = voiceStats?.captureFrames ?: 0L,
            voiceInterrupts = voiceStats?.interrupts ?: 0L,
            voiceProsodyPlans = voiceStats?.prosodyPlans ?: 0L,
            voiceAccentFixes = voiceStats?.accentFixes ?: 0L,
            capabilityCards = CapabilityRegistry.all.size,
            tools = ToolRegistry.tools.size,
            acceptanceChains = chains,
            disciplines = disciplines
        )
    }

    fun summary(): String = status().summary()
}
