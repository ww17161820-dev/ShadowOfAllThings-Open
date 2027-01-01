package com.shadow.allthings.runtime

import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.core.AgentPhase
import com.shadow.allthings.core.HeavyWork
import com.shadow.allthings.diagnostics.ErrorCenter
import com.shadow.allthings.voice.VoiceTurnGate
import com.shadow.allthings.voice.VoiceTurnSource
import com.shadow.allthings.vision.ScreenCaptureService
import com.shadow.allthings.vision.VisualAnchorFallback
import com.shadow.allthings.vision.VisionHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 生产侧装配器：把「看屏理解 → 端侧决策 → 单原子动作 → 差分反思 → 现学现记」
 * 真正串成一条会被应用调用的闭环，而不是只在契约自检里挂名。
 *
 * 对标开源里已在手机上跑通的运行时：
 * · Droidrun `ScreenProvider.observe()` / `Operator.do()` / `ActionRecording`：每步 observe-act-verify；
 * · Mika `RunAgentStage.stepGate` + 每步可回放：推理有界超时、轨迹逐步落账本；
 * · ARTEMIS Flash Profile：反应式单动作紧反馈，不做一次性长规划；
 * · ApkClaw 4 轮 `(screenHash, toolCall)` 死循环检测：注入换路提示而不是原地打转；
 * · PalmClaw `SessionTurnCoordinator`：语音/定时任务/MCP/自动化共用会话互斥，不互相踩屏。
 *
 * 硬规格不变：只走端侧 `NativeBrainKernel`，零云端大模型 API；动作按语义锚点找节点，
 * 绝不写死包名/坐标白名单；所有重活下沉有界线程池并带超时 + 原生 abort。
 */
object UniversalAgentRunner {

    /** 单次闭环的硬上限：即使模型迟迟不给结果，也不会无限占住无障碍与大脑。 */
    const val RUN_TIMEOUT_MS = 90_000L

    data class RunReport(
        val ok: Boolean,
        val reason: String,
        val steps: Int,
        val replayId: String,
        val skills: List<String>,
        val metrics: String,
        val routeChanges: Int,
        val verdict: String = "",
        val evidence: String = ""
    ) {
        fun summary(): String = buildString {
            append(if (ok) "闭环完成" else "闭环中止")
            append("｜").append(reason)
            append("｜步数=").append(steps).append(" 换路=").append(routeChanges)
            if (verdict.isNotBlank()) append("｜验收=").append(verdict)
            append("｜").append(metrics)
        }
    }

    /**
     * 跑一轮通用手机自动化。由 `ShadowViewModel.runExplore` 真实调用；
     * 返回结构化回执，失败时上层可无缝回落既有 `AutonomousExplorer`。
     */
    suspend fun run(
        goal: String,
        memoryHints: List<String> = emptyList(),
        maxSteps: Int = 600,
        turnGate: VoiceTurnGate? = null
    ): RunReport = withTimeoutOrNull(RUN_TIMEOUT_MS) {
        runInternal(goal, memoryHints, maxSteps, turnGate)
    } ?: RunReport(false, "闭环整体超时，已释放大脑与无障碍", 0, "", emptyList(), "timeout", 0)

    private suspend fun runInternal(
        goal: String,
        memoryHints: List<String>,
        maxSteps: Int,
        turnGate: VoiceTurnGate?
    ): RunReport {
        if (goal.isBlank()) return RunReport(false, "目标为空", 0, "", emptyList(), "idle", 0)
        if (!AccessibilityBridge.isReady()) {
            return RunReport(false, "看屏操控未开启", 0, "", emptyList(), "no-a11y", 0)
        }
        // 会话互斥：语音回合正在跑时自动化不抢屏；自动化自己占用一个回合直到闭环收束。
        val verdict = turnGate?.acquire(VoiceTurnSource.AUTOMATION)
        if (verdict != null && !verdict.allowed) {
            return RunReport(false, verdict.recovery(), 0, "", emptyList(), "turn-busy", 0)
        }
        // 关键：注入 AgentRunReplay，激活逐步可回放账本（此前默认为 null，属悬空死代码）。
        val replay = AgentRunReplay(goal)
        val loop = UniversalAgentLoop(
            goal = goal,
            memoryHints = memoryHints,
            maxSteps = maxSteps,
            decide = { raw -> UniversalExperienceLoop.parseDecision(raw) },
            replay = replay
        )
        var reason = "闭环收束"
        var declaredDone = false
        var declaredSummary = ""
        var lastUnderstanding: UniversalExperienceLoop.Understanding? = null
        val outcomes = ArrayList<String>()
        try {
            while (loop.phase != AgentPhase.DONE && loop.phase != AgentPhase.PAUSED) {
                // 1) observe：端侧 OCR/无障碍帧 → 通用理解
                val frame = withContext(Dispatchers.IO) { VisionHub.readScreen() }
                if (frame == null) {
                    reason = "拿不到屏幕帧，安全退出"
                    break
                }
                val u = UniversalExperienceLoop.fromFrame(frame)
                lastUnderstanding = u
                val observed = loop.observe(u, System.currentTimeMillis())
                if (observed.phase == AgentPhase.PAUSED) { reason = observed.reason; break }

                // 2) manage：提示经过 1B token 预算裁剪 + 强制换路注入
                val prompt = loop.prompt()
                com.shadow.allthings.runtime.ModelMemoryGovernor.requestBrain()
                val raw = withContext(HeavyWork.dispatcher) {
                    withTimeoutOrNull(UniversalExperienceLoop.INFER_TIMEOUT_MS) {
                        com.shadow.allthings.dialog.NativeBrainKernel.generate(
                            prompt, ModelMemoryGovernor.currentBudget()
                        )
                    } ?: run {
                        com.shadow.allthings.dialog.NativeBrainKernel.abort()
                        reason = "端侧推理超时已 abort"
                        ""
                    }
                }

                // 3) execute：哨兵门禁 + ARTEMIS 式动作前安全网，只出一个原子动作
                val step = loop.execute(raw)
                if (step.phase == AgentPhase.PAUSED || step.phase == AgentPhase.DONE) {
                    reason = step.reason
                    break
                }
                val decision = step.decision
                if (decision == null) { reason = "无可执行动作"; break }
                if (decision is UniversalExperienceLoop.Decision.Done) {
                    // 模型只能声明完成，不能自己发通过证书；交给下方 GoalChecker 按证据验收。
                    declaredDone = true
                    declaredSummary = decision.summary
                    reason = "模型声明完成，等待独立验收"
                    break
                }
                val outcome = act(decision)
                outcomes += outcome

                // 4) reflect：等界面稳定再取差分，连续无变化由哨兵安全终止
                val after = withContext(Dispatchers.IO) { VisionHub.readScreen() }
                if (after != null) {
                    val afterU = UniversalExperienceLoop.fromFrame(after)
                    lastUnderstanding = afterU
                    val reflected = loop.reflect(afterU, System.currentTimeMillis())
                    if (reflected.phase == AgentPhase.DONE) {
                        reason = reflected.reason
                        loop.record(outcome)
                        break
                    }
                }
                // 5) record：成功轨迹沉淀为可复用技能（AppAgentX 式 shortcut 的前身）
                loop.record(outcome)
            }
            // 独立验收（ARTEMIS Checker 语义）：出动作的一方不能判自己成功。
            // 达到步数 / 连续无变化 / 拿不到屏 等「安全终止」不再误报 ok。
            val report = lastUnderstanding?.let {
                GoalChecker.check(
                    goal = goal,
                    screenTexts = it.texts + it.iconLabels,
                    outcomes = outcomes,
                    declaredDone = declaredDone,
                    declaredEvidence = declaredSummary
                )
            } ?: GoalChecker.Report(emptyList())
            val ok = report.verified()
            if (ok) loop.finish()
            val verdictText = when {
                ok -> "通过"
                report.allowsRelease() -> "未获证据"
                else -> "未通过"
            }
            return RunReport(
                ok = ok,
                reason = if (ok) "通用闭环完成并验收：$goal" else "$reason；目标未获证据确认",
                steps = loop.stepCount(),
                replayId = replay.runId,
                skills = loop.learnedSkills(),
                metrics = loop.metrics(),
                routeChanges = loop.routeChanges(),
                verdict = verdictText,
                evidence = report.evidence()
            )
        } finally {
            turnGate?.release()
            replay.sealOut(loop.phase)
        }
    }

    /**
     * 按语义锚点执行单个动作：不写死包名、不写死坐标白名单、不做 fixed 脚本。
     * 对标 ARTEMIS 三路定位 + AppAgent/Mobile-Agent 的 Set-of-Mark 纯视觉路线：
     * 先无障碍树按文本/描述找节点；节点失明时由 [VisualAnchorFallback] 从真实画面
     * 找 OCR/图标锚点，坐标显式换算回真机像素后才允许注入；整屏无节点且画面无命中时
     * 才采信模型自带的归一化坐标。任何一路都拿不到可靠锚点就不点，如实回报。
     */
    private suspend fun act(d: UniversalExperienceLoop.Decision): String =
        withContext(Dispatchers.Main.immediate) {
            ErrorCenter.runCatching("UniversalAgentRunner") {
                val service = AccessibilityBridge.service()
                if (service == null) return@runCatching "无障碍服务未连接"
                when (d) {
                    is UniversalExperienceLoop.Decision.Tap -> {
                        val label = d.label.trim()
                        if (label.isBlank()) return@runCatching "空锚点，未点击"
                        val node = service.findNode { n ->
                            val t = n.text?.toString().orEmpty()
                            val desc = n.contentDescription?.toString().orEmpty()
                            t.equals(label, true) || desc.equals(label, true) ||
                                t.contains(label, true) || desc.contains(label, true)
                        }
                        if (node != null) {
                            if (service.clickNode(node)) "已点击锚点「$label」" else "锚点「$label」点击未生效"
                        } else {
                            // 无障碍树失明（Canvas / 游戏 / 纯图标 / 自绘界面）→ 纯视觉回落。
                            // 画面来自已有投屏连续帧或无障碍原生缩略帧，坐标一律显式换算回真机像素。
                            val (candidates, frameSize) = VisualAnchorFallback.collect()
                            val metrics = service.resources.displayMetrics
                            val blind = AccessibilityBridge.snapshot()?.elements.isNullOrEmpty()
                            when (val p = VisualAnchorFallback.plan(
                                label, candidates, blind, d.nx, d.ny,
                                metrics.widthPixels, metrics.heightPixels
                            )) {
                                is VisualAnchorFallback.Plan.Visual -> {
                                    val pt = VisualAnchorFallback.toScreen(
                                        p.candidate.x, p.candidate.y,
                                        frameSize.first, frameSize.second,
                                        metrics.widthPixels, metrics.heightPixels
                                    )
                                    if (pt == null) "视觉锚点坐标换算失败，未点击"
                                    else if (service.tap(pt.first, pt.second)) {
                                        "视觉回落命中「${p.candidate.label}」@${pt.first.toInt()},${pt.second.toInt()}（${p.candidate.source}）"
                                    } else "视觉回落点击未生效"
                                }
                                is VisualAnchorFallback.Plan.Coordinate ->
                                    if (service.tap(p.x, p.y)) "无节点纯视觉坐标回落" else "坐标回落点击未生效"
                                VisualAnchorFallback.Plan.None ->
                                    "未找到语义锚点「$label」，视觉回落亦无可靠命中，未点击"
                            }
                        }
                    }
                    is UniversalExperienceLoop.Decision.Type -> {
                        val node = service.findNode { n -> n.isEditable && n.isEnabled }
                        if (node != null && service.setText(node, d.text)) "已输入「${d.text.take(30)}」"
                        else "未找到可输入框"
                    }
                    is UniversalExperienceLoop.Decision.Reply -> {
                        val node = service.findNode { n -> n.isEditable && n.isEnabled }
                        if (node != null && service.setText(node, d.text)) "已回复「${d.text.take(30)}」"
                        else "未找到可回复输入框"
                    }
                    is UniversalExperienceLoop.Decision.Wait -> "等待观察"
                    is UniversalExperienceLoop.Decision.Pause -> "暂停交还用户：${d.reason}"
                    is UniversalExperienceLoop.Decision.Done -> "目标声明完成：${d.summary.take(40)}"
                }
            }.getOrDefault("动作执行异常，已安全跳过")
        }

    /** 活代码契约：确认装配器真的引用了会被生产调用的几个内核。 */
    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (RUN_TIMEOUT_MS < UniversalExperienceLoop.INFER_TIMEOUT_MS) issues += "闭环超时小于单次推理超时"
        issues += UniversalAgentLoop(goal = "verify").verify()
        issues += VoiceTurnGate().verify()
        issues += GoalChecker.verify()
        issues += VisualAnchorFallback.verify()
        return issues
    }
}
