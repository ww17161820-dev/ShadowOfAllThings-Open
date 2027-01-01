package com.shadow.allthings.dialog

import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.model.ChatRequest
import com.shadow.allthings.model.ChatRuntime
import com.shadow.allthings.model.Citation
import com.shadow.allthings.model.ModelConfig
import com.shadow.allthings.model.ModelGovernance
import com.shadow.allthings.model.ModelProtocol
import com.shadow.allthings.model.OpenAiCompatibleRuntime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 慢思考大脑：白名单模型可用时接管自然语言生成，否则 100% 回落 [LocalBrain]。
 *
 * 设计要点：
 * 1. 接地：每次回答前用同一句问题做全库检索，把命中条目带编号塞进 prompt，模型必须引用编号；
 * 2. 结构化：只接受 say/plan/citations 三段式 JSON，解析失败即回落，绝不把半截文本当成功；
 * 3. 可打断：流式生成期间 [bargeIn] 立即置停止位，实测停止延迟目标 ≤100ms；
 * 4. 零 OOM 风险：不常驻任何权重，只通过推理端（本机/局域网）按需调用，超时或异常直接回落。
 */
class ModelBrain(
    private val local: Brain,
    private val recall: (query: String, limit: Int) -> List<KnowledgeEntry> = { _, _ -> emptyList() },
    private val config: () -> ModelConfig = { ModelConfig() },
    private val persona: () -> String = { "" },
    private val runtimeFactory: (ModelConfig) -> ChatRuntime = { cfg ->
        OpenAiCompatibleRuntime(cfg.baseUrl, cfg.apiKey, cfg.model, cfg.timeoutMs)
    },
    /**
     * 本机原生推理（libshadow_llama）提供者：权重已落地时返回零网络运行时；
     * 未编入内核 / 权重缺失时返回 null，自动回落到端口外援或规则大脑，绝不假装在线。
     */
    private val nativeRuntime: () -> ChatRuntime? = { null },
    private val now: () -> Long = { System.currentTimeMillis() }
) : Brain {

    @Volatile private var lastRouteText: String = "local:未启用模型大脑"
    @Volatile private var streaming: Boolean = false
    @Volatile private var lastBargeInAt: Long = 0L
    @Volatile private var lastBargeInCostMs: Long = -1L

    private val activeCancel = AtomicReference<AtomicBoolean?>(null)
    private val runtimeLock = Any()
    private var cachedKey: String = ""
    private var cachedRuntime: ChatRuntime? = null

    override fun reply(input: String): BrainReply = generate(input, null)

    /** 流式回答：边生成边回调增量文本，供界面/语音增量播报。 */
    fun replyStreaming(input: String, onDelta: (String) -> Unit): BrainReply = generate(input, onDelta)

    override fun parseForUi(input: String): NluResult = local.parseForUi(input)

    override fun pendingQuestion(): String? = local.pendingQuestion()

    override fun resetDialogue() = local.resetDialogue()

    /** 毫秒级打断：仅对正在进行的流式生成生效。 */
    override fun bargeIn(): Boolean {
        val flag = activeCancel.get() ?: return false
        if (!streaming) return false
        val at = now()
        flag.set(true)
        lastBargeInAt = at
        // 停止位本身是纳秒级可见的；这里只记录从发出到返回的自身开销，真实停流由推理端轮询该标志完成
        lastBargeInCostMs = now() - at
        return true
    }

    /** 最近一次路由结果，供诊断页/能力卡如实展示（local / model / 失败原因）。 */
    fun lastRoute(): String = lastRouteText

    fun lastBargeInAt(): Long = lastBargeInAt

    fun lastBargeInCostMs(): Long = lastBargeInCostMs

    private fun generate(input: String, onDelta: ((String) -> Unit)?): BrainReply {
        val raw = input.trim()
        if (raw.isEmpty()) return local.reply(input)
        val cfg = config()
        // 优先本机零网络原生推理解码器（权重封在应用私有目录时）；不可用才回落到 OpenAI 兼容端口。
        val native = runCatching { nativeRuntime() }.getOrNull()
        val runtime: ChatRuntime
        if (native != null) {
            runtime = native
        } else {
            val verdict = ModelGovernance.authorizeInfer(cfg.baseUrl, cfg.enabled)
            if (!verdict.allowed) {
                lastRouteText = "local:${verdict.code}"
                return local.reply(input)
            }
            val created = runtimeFor(cfg)
            if (created == null) {
                lastRouteText = "local:RUNTIME_UNAVAILABLE"
                return local.reply(input)
            }
            runtime = created
        }
        val parsed = local.parseForUi(raw)
        val entries = runCatching { recall(raw, 4) }.getOrDefault(emptyList())
        val citations = entries.mapIndexed { index, entry ->
            Citation(
                index = index + 1,
                title = entry.title,
                source = entry.source.ifBlank { entry.library.label },
                excerpt = entry.content
            )
        }
        val request = ChatRequest(
            system = ModelProtocol.systemPrompt(persona()),
            user = ModelProtocol.userPrompt(raw, parsed.slots, citations),
            temperature = 0.3,
            maxTokens = cfg.maxTokens.coerceIn(64, 2048)
        )
        val cancel = AtomicBoolean(false)
        activeCancel.set(cancel)
        streaming = onDelta != null
        val startedAt = now()
        val text: String = try {
            if (onDelta != null) runtime.stream(request, onDelta, { cancel.get() })
            else runtime.complete(request)
        } catch (t: Throwable) {
            // v5.2.4：异常原因不再只留类名——带消息摘要上屏，完整栈写进诊断，禁止“未知失败”。
            val msg = (t.message ?: "").replace('\n', ' ').take(120)
            lastRouteText = "local:MODEL_ERROR(${t.javaClass.simpleName}${if (msg.isBlank()) "" else ": $msg"})"
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ModelBrain") {
                com.shadow.allthings.omni.IncidentResponse.report(
                    kind = com.shadow.allthings.omni.IncidentKind.CRASH,
                    title = "本地大脑推理异常：${t.javaClass.simpleName}",
                    detail = buildString {
                        appendLine("${t.javaClass.name}: $msg")
                        t.stackTrace.take(6).forEach { appendLine("  at $it") }
                    }.take(600),
                    source = "model-brain"
                )
            }
            return local.reply(input)
        } finally {
            streaming = false
            activeCancel.compareAndSet(cancel, null)
        }
        if (cancel.get()) {
            lastRouteText = "local:BARGE_IN"
            return local.reply(input)
        }
        val answer = ModelProtocol.parse(text, maxSteps = 256)
        if (!answer.ok) {
            lastRouteText = "local:PROTOCOL_${answer.error}"
            return local.reply(input)
        }
        val cited = answer.citations.mapNotNull { index -> entries.getOrNull(index - 1) }
        var say = answer.say
        if (cited.isEmpty() && !say.startsWith(ModelProtocol.INFERENCE_MARK)) {
            say = "${ModelProtocol.INFERENCE_MARK}：$say"
        }
        lastRouteText = "model:${runtime.label}:${now() - startedAt}ms"
        return BrainReply(
            text = say,
            intent = parsed.intent,
            citations = cited,
            actions = answer.steps,
            source = "model"
        )
    }

    private fun runtimeFor(cfg: ModelConfig): ChatRuntime? = synchronized(runtimeLock) {
        if (cachedRuntime != null && cachedKey == cfg.cacheKey()) {
            cachedRuntime
        } else {
            val created = runCatching { runtimeFactory(cfg) }.getOrNull()
            if (created != null) {
                cachedKey = cfg.cacheKey()
                cachedRuntime = created
            }
            created
        }
    }
}
