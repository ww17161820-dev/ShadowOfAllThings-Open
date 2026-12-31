package com.shadow.allthings.core

/**
 * 5.6.0 丝滑运行时契约（纯 Kotlin、可单测、不持 Android 对象）。
 *
 * 对标通用 AI 助手 App 的"丝滑"本质：不是界面特效，而是
 * 1) 全链路延迟预算：每一段都有硬指标，超预算即降级而不是卡住主线程；
 * 2) 线程亲和：UI 线程只消费状态，采集/解码/检索/合成/推理一律下沉；
 * 3) 流式与首包优先：不等全文，先出首字、首句、首帧；
 * 4) 可取消与背压：新输入到达立刻取消旧任务，避免排队堆积造成的"迟钝感"；
 * 5) 分级降载：前后台、息屏、低电、高温、热节流逐级收敛并发与预取。
 *
 * 架构原则来自 Android 官方应用架构指南（UI/网域/数据 + 单向数据流 + 协程），
 * 语音指标对齐自有 VAD/打断内核，能力组件对齐 OpenSourceStack 登记的开源技术栈。
 */

/** 执行线程亲和：重活绝不落在 MAIN。 */
enum class ExecutiveThread(val label: String) {
    MAIN("主线程·仅状态与渲染"),
    IO("IO 调度·检索/网络/文件"),
    NATIVE("原生/推理线程·采集解码合成与端侧推理")
}

/** 全链路阶段：从触摸到语音首声，每一段都纳入预算。 */
enum class SmoothStage(val label: String) {
    COLD_START("冷启动首帧"),
    UI_FRAME("单帧渲染"),
    INPUT_RESPONSE("点击到状态反馈"),
    SEARCH_FIRST_HIT("知识检索首个命中"),
    BRAIN_FIRST_TOKEN("端侧推理首 token"),
    VOICE_VAD_ENDPOINT("VAD 断句确认"),
    VOICE_BARGE_IN("播报中开口打断"),
    ASR_FIRST_CHAR("识别首字"),
    TTS_FIRST_PACKET("合成首包"),
    TTS_PLAYBACK("扬声器出声"),
    WEB_FIRST_PAINT("网页首屏"),
    GESTURE_FEEDBACK("无障碍手势反馈")
}

data class LatencyBudget(
    val stage: SmoothStage,
    val budgetMs: Long,
    val thread: ExecutiveThread,
    val streaming: Boolean,
    val cancellable: Boolean,
    val landing: String
)

/** 语音流式阶段链：边听边断句、边想边出字、边合成边播、随时可打断。 */
enum class VoiceStreamStage(val label: String, val budgetMs: Long) {
    CAPTURE("20ms 帧采集 + 前端降噪/AGC", 20L),
    VAD_ENDPOINT("双门限 VAD 断句", 500L),
    ASR_PARTIAL("流式部分识别", 220L),
    BRAIN_FIRST_TOKEN("Gemma 首 token", 380L),
    SENTENCE_SPLIT("首句切分（不等全文）", 20L),
    TTS_FIRST_PACKET("首句合成首包", 200L),
    PLAYBACK("扬声器出声", 80L),
    BARGE_IN("开口打断确认", 80L)
}

/** 设备状态分级：与 MinimalMotionPolicyResolver 同一套触发条件，避免呈现层与调度层打架。 */
enum class SmoothnessTier(val label: String) {
    FULL("全速：流式 + 预取 + 并发"),
    BALANCED("均衡：流式 + 降并发"),
    SAVER("省电/退场：暂停预取与纯视觉动画")
}

data class SmoothnessPlan(
    val tier: SmoothnessTier,
    val maxConcurrentTasks: Int,
    val prefetch: Boolean,
    val streamTts: Boolean,
    val backgroundWork: Boolean,
    val reason: String
)

object SmoothRuntime {
    /** 端到端"开口到首声"目标：不含用户说话时长，只算识别首字之后的链路。 */
    const val VOICE_FIRST_AUDIO_TARGET_MS = 900L
    const val FRAME_BUDGET_MS = 16L
    const val STARTUP_FIRST_FRAME_MS = 1200L

    val budgets: List<LatencyBudget> = listOf(
        LatencyBudget(SmoothStage.COLD_START, STARTUP_FIRST_FRAME_MS, ExecutiveThread.MAIN, true, false,
            "Application 只做注册与自检，镜像/权重按需预热，首帧不等大文件"),
        LatencyBudget(SmoothStage.UI_FRAME, FRAME_BUDGET_MS, ExecutiveThread.MAIN, false, false,
            "Compose 只消费 StateFlow 状态，禁止在主线程做解码、检索、压缩与文件 IO"),
        LatencyBudget(SmoothStage.INPUT_RESPONSE, 80L, ExecutiveThread.MAIN, false, true,
            "事件向上、状态向下；点击即刻给视觉反馈，耗时任务交 IO 并返回可取消句柄"),
        LatencyBudget(SmoothStage.SEARCH_FIRST_HIT, 220L, ExecutiveThread.IO, true, true,
            "FTS5 + bigram 首个命中即回，后续结果继续流式追加"),
        LatencyBudget(SmoothStage.BRAIN_FIRST_TOKEN, 380L, ExecutiveThread.NATIVE, true, true,
            "fd mmap 零拷贝加载，token 流式回调，不等整段生成完毕"),
        LatencyBudget(SmoothStage.VOICE_VAD_ENDPOINT, 500L, ExecutiveThread.NATIVE, true, true,
            "20ms 帧 + 能量/过零率双门限，静音判定断句后立即交给大脑"),
        LatencyBudget(SmoothStage.VOICE_BARGE_IN, 80L, ExecutiveThread.NATIVE, false, true,
            "4 帧确认人声即切断 TTS 并清空播放队列，与 VoiceDuplex 目标一致"),
        LatencyBudget(SmoothStage.ASR_FIRST_CHAR, 220L, ExecutiveThread.NATIVE, true, true,
            "部分结果先上屏，端侧解码与系统识别双通道择优"),
        LatencyBudget(SmoothStage.TTS_FIRST_PACKET, 200L, ExecutiveThread.NATIVE, true, true,
            "首句优先合成，后续句子排队；系统 TTS 不可用时内置波形合成兜底"),
        LatencyBudget(SmoothStage.TTS_PLAYBACK, 80L, ExecutiveThread.NATIVE, true, true,
            "音频焦点与播放状态全局共享，回声抑制与打断共用同一状态"),
        LatencyBudget(SmoothStage.WEB_FIRST_PAINT, 900L, ExecutiveThread.IO, true, true,
            "网页检索结果先出文本骨架，图片与富媒体延后"),
        LatencyBudget(SmoothStage.GESTURE_FEEDBACK, 120L, ExecutiveThread.MAIN, false, true,
            "看屏理解结果流式回传，手势执行与反馈解耦")
    )

    fun budget(stage: SmoothStage): LatencyBudget = budgets.first { it.stage == stage }

    /** 语音链路首声预算：只累加识别之后到出声的必经段，不含用户说话时长。 */
    fun voiceFirstAudioBudgetMs(): Long =
        VoiceStreamStage.entries.filter {
            it == VoiceStreamStage.ASR_PARTIAL || it == VoiceStreamStage.BRAIN_FIRST_TOKEN ||
                it == VoiceStreamStage.SENTENCE_SPLIT || it == VoiceStreamStage.TTS_FIRST_PACKET ||
                it == VoiceStreamStage.PLAYBACK
        }.sumOf { it.budgetMs }

    fun resolve(
        appVisible: Boolean,
        screenOn: Boolean,
        batteryPercent: Int,
        charging: Boolean,
        thermalStatus: Int
    ): SmoothnessPlan {
        val motion = MinimalMotionPolicyResolver.resolve(appVisible, screenOn, batteryPercent, charging, thermalStatus)
        if (!screenOn || !appVisible) {
            return SmoothnessPlan(SmoothnessTier.SAVER, 1, false, false, false, motion.reason)
        }
        if (thermalStatus >= 4 || (!charging && batteryPercent <= 15)) {
            return SmoothnessPlan(SmoothnessTier.SAVER, 2, false, true, true, motion.reason)
        }
        if (!charging && batteryPercent <= 35 || motion.flowAlpha < 1f) {
            return SmoothnessPlan(SmoothnessTier.BALANCED, 4, true, true, true, motion.reason)
        }
        return SmoothnessPlan(SmoothnessTier.FULL, 8, true, true, true, motion.reason)
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        val stages = SmoothStage.entries
        if (budgets.size != stages.size) issues += "延迟预算未覆盖全部阶段"
        if (budgets.map { it.stage }.toSet() != stages.toSet()) issues += "延迟预算阶段重复或缺项"
        budgets.forEach { b ->
            if (b.budgetMs <= 0) issues += "${b.stage} 预算非正数"
            // 重活不得落在主线程：仅允许冷启动/单帧/输入反馈/手势反馈四段 MAIN
            val mainAllowed = setOf(
                SmoothStage.COLD_START, SmoothStage.UI_FRAME,
                SmoothStage.INPUT_RESPONSE, SmoothStage.GESTURE_FEEDBACK
            )
            if (b.thread == ExecutiveThread.MAIN && b.stage !in mainAllowed) {
                issues += "${b.stage} 重活错误地落在主线程"
            }
            if (b.thread != ExecutiveThread.MAIN && !b.cancellable) {
                issues += "${b.stage} 后台任务不可取消，会产生背压"
            }
            if (b.landing.isBlank()) issues += "${b.stage} 缺少落地路径"
        }
        if (budget(SmoothStage.UI_FRAME).budgetMs > FRAME_BUDGET_MS) issues += "单帧预算超过 16ms"
        if (budget(SmoothStage.VOICE_BARGE_IN).budgetMs >
            com.shadow.allthings.voice.VoiceDuplex.TARGET_BARGE_IN_MS
        ) issues += "打断预算劣于 VoiceDuplex 目标"
        if (voiceFirstAudioBudgetMs() > VOICE_FIRST_AUDIO_TARGET_MS) issues += "语音首声预算超标"
        if (!budget(SmoothStage.BRAIN_FIRST_TOKEN).streaming) issues += "端侧推理未流式"
        if (!budget(SmoothStage.TTS_FIRST_PACKET).streaming) issues += "TTS 未首包优先"
        if (!budget(SmoothStage.SEARCH_FIRST_HIT).streaming) issues += "检索未首命中即回"
        val chain = VoiceStreamStage.entries
        if (chain.first() != VoiceStreamStage.CAPTURE || chain.last() != VoiceStreamStage.BARGE_IN) {
            issues += "语音流式阶段链顺序异常"
        }
        if (chain.any { it.budgetMs <= 0 }) issues += "语音阶段存在零预算"
        // 语音阶段链与全局预算表必须同源，避免两套指标各自漂移
        listOf(
            VoiceStreamStage.VAD_ENDPOINT to SmoothStage.VOICE_VAD_ENDPOINT,
            VoiceStreamStage.ASR_PARTIAL to SmoothStage.ASR_FIRST_CHAR,
            VoiceStreamStage.BRAIN_FIRST_TOKEN to SmoothStage.BRAIN_FIRST_TOKEN,
            VoiceStreamStage.TTS_FIRST_PACKET to SmoothStage.TTS_FIRST_PACKET,
            VoiceStreamStage.PLAYBACK to SmoothStage.TTS_PLAYBACK,
            VoiceStreamStage.BARGE_IN to SmoothStage.VOICE_BARGE_IN
        ).forEach { (streamStage, globalStage) ->
            if (streamStage.budgetMs != budget(globalStage).budgetMs) {
                issues += "${globalStage.label} 与语音阶段链预算不一致"
            }
        }
        // 与架构契约、开源技术栈交叉核对
        issues += AppArchitecture.verify()
        issues += OpenSourceStack.verify()
        return issues
    }

    fun summary(): String = buildString {
        appendLine("丝滑运行时 v5.6.0 / 分级 ${SmoothnessTier.entries.size} 档 / 预算 ${budgets.size} 段")
        appendLine("语音流式 ${VoiceStreamStage.entries.size} 段，首声预算 ${voiceFirstAudioBudgetMs()}ms（目标 ${VOICE_FIRST_AUDIO_TARGET_MS}ms）")
        budgets.forEach { appendLine("  ${it.stage.label}: ${it.budgetMs}ms · ${it.thread.label} · ${if (it.streaming) "流式" else "一次性"}") }
    }
}
