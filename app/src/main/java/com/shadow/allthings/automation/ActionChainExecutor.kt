package com.shadow.allthings.automation

import com.shadow.allthings.data.ActionResult
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.skill.SkillMiner
import kotlinx.coroutines.delay

/**
 * 动作链执行器：逐步执行 + 操作前后屏幕指纹比对。
 * 任一步失败或视觉未生效，则整条链判定失败并写入错题本；
 * 全链通过视觉验证才沉淀为技能卡。
 */
class ActionChainExecutor(
    private val miner: SkillMiner,
    private val appRuntime: com.shadow.allthings.core.ShadowRuntime,
    private val onEvent: ((String) -> Unit)? = null,
    /** L4：世界大脑真实闭环（步前抓屏 → 执行 → 步后回写 OWM）；关掉则只执行不学习。 */
    private val owmEnabled: Boolean = true,
    private val learningEnabled: () -> Boolean = { true }
) {

    suspend fun execute(
        goal: String,
        steps: List<ActionStep>,
        confirmed: Boolean = false,
        postcondition: com.shadow.allthings.planner.SymbolicPlanner.Postcondition? = null,
        compensations: List<ActionStep> = emptyList(),
        journalRunId: String? = null,
        resumed: Set<Int> = emptySet()
    ): ActionResult {
        if (steps.isEmpty()) {
            return ActionResult(false, "动作链为空，无法执行")
        }
        runCatching { onEvent?.invoke("自动化动作链开始：$goal（${steps.size} 步）") }
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("a11y_screen")) {
            return ActionResult(false, "无障碍看屏能力卡已关闭（CapabilityGuard: a11y_screen）")
        }
        // 统一执行网关：本机动作链仅 3 类高危需确认，其余 100% 绿灯
        val riskText = goal + " " + steps.joinToString(" ") { it.target + " " + it.value }
        // 四同步 P1：三元组 fail-closed —— 【动作类型 + 目标包名 + 是否可撤销】先于文本语义判定，
        // 未分类动作 / 不可撤销动作 / 目标未知且有副作用，一律先确认再执行（不再有模糊匹配直跑旁路）。
        val triple = tripleOf(steps, goal)
        val tripleDecision = com.shadow.allthings.security.RiskTriplePolicy.decide(triple)
        if (tripleDecision.requiresConfirm && !confirmed) {
            return ActionResult(
                false,
                "三元组高危确认（${tripleDecision.code}）：${tripleDecision.reason}｜${triple.render()}"
            )
        }
        val gate = com.shadow.allthings.runtime.ExecutionGateway.decide(
            com.shadow.allthings.runtime.ExecutionGateway.Request(
                source = com.shadow.allthings.runtime.ExecutionGateway.Source.ACTION_CHAIN,
                action = "action_chain",
                text = riskText,
                localConfirmed = confirmed
            )
        )
        if (!gate.allowed) {
            return ActionResult(false, gate.reason)
        }
        if (!AccessibilityBridge.isReady()) {
            miner.recordFailure(goal, "无障碍服务未开启", steps)
            return ActionResult(false, "无障碍服务未开启：请在系统设置中开启「影子意识」无障碍服务")
        }
        val started = System.currentTimeMillis()
        // 断点续跑：每条动作链都写持久化运行账本（含步骤正文），进程被杀重启后可从这里续跑
        val runId = journalRunId ?: com.shadow.allthings.omni.DurableRunJournal.start(
            goal = goal,
            source = "action_chain",
            payload = ActionCodec.encode(steps)
        ).runId
        val skipIdx = if (journalRunId != null) {
            resumed.ifEmpty { com.shadow.allthings.omni.DurableRunJournal.resumeIndexes(runId) }
        } else emptySet()
        // 新任务开始 → 清空上一条任务的中间结果，避免串味
        TaskNotes.clear()
        val initialSnapshot = AccessibilityBridge.snapshot()
        val firstFingerprint = initialSnapshot?.fingerprint.orEmpty()
        var verifiedVisual = 0
        var visualSteps = 0
        val trail = ArrayList<String>(steps.size)
        // L4：世界大脑真实闭环桥（运行时未就绪时自动退化为 null，不影响动作链本身）
        val owmBridge = if (owmEnabled && appRuntime.ready) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
                appRuntime.owmActionBridge
            }.getOrNull()
        } else null

        for ((index, step) in steps.withIndex()) {
            if (index in skipIdx) {
                com.shadow.allthings.omni.DurableRunJournal.recordStep(
                    runId,
                    com.shadow.allthings.omni.JournalStep(
                        index = index,
                        title = "${step.type} ${step.target}".take(60),
                        status = com.shadow.allthings.omni.JournalStepStatus.DONE,
                        observation = "断点续跑：沿用上次已完成并验收的步骤",
                        accepted = true
                    )
                )
                trail.add("${index + 1}.resume:ok")
                com.shadow.allthings.diagnostics.TraceLog.add(
                    "action", "步${index + 1} 断点续跑跳过（上次已完成）"
                )
                continue
            }
            com.shadow.allthings.omni.DurableRunJournal.recordStep(
                runId,
                com.shadow.allthings.omni.JournalStep(
                    index = index,
                    title = "${step.type} ${step.target}".take(60),
                    status = com.shadow.allthings.omni.JournalStepStatus.RUNNING,
                    startedAt = System.currentTimeMillis()
                )
            )
            // L4：步前抓 from 屏并把过去的教训先说出来（只提示，不拦动作）
            val owmFrom = if (owmBridge != null) {
                runCatching { owmBridge.beginStep(step) }.getOrNull()
            } else null
            if (owmFrom != null) {
                runCatching { owmBridge!!.advisory(owmFrom, step) }.getOrNull()?.let { tip ->
                    com.shadow.allthings.diagnostics.TraceLog.add("owm", "步${index + 1} $tip")
                    runCatching { onEvent?.invoke(tip) }
                }
            }
            var result = runStep(step)
            // 1) 节点点不中：先在页面上滚动翻页找（最多两页），再看是不是被折叠在下面
            if (!result.ok && step.isTapLike()) {
                for (page in 1..2) {
                    if (result.ok) break
                    AccessibilityBridge.scrollOnce()
                    delay(320)
                    val found = runStep(step)
                    if (found.ok) {
                        result = found.copy(detail = "${found.detail}（滚动第 $page 页后命中）")
                    }
                }
            }
            // 2) 仍找不到：降级到截图 OCR 识字坐标 + 拟人曲线点击（再不行换模板匹配）
            if (!result.ok) {
                val fallback = fallbackOf(step)
                if (fallback != null) {
                    delay(120)
                    val fallbackResult = runStep(fallback)
                    if (fallbackResult.ok) {
                        result = fallbackResult.copy(
                            detail = "${fallbackResult.detail}（${step.type} 失败后自动回退）"
                        )
                    }
                }
            }
            // 3) 单步最多再来一次，给界面抖动/加载留余量
            if (!result.ok) {
                delay(260)
                val retried = runStep(step)
                if (retried.ok) result = retried.copy(detail = "${retried.detail}（重试成功）")
            }
            // 4) 假成功复核（对齐 mobridge / phonedriver 的「点完必验」）：
            //    bridge 报成功但界面纹丝不动 → 先换视觉再点一次，仍不动就判失败并写下当前屏幕
            if (result.ok && !result.verified && step.needsEffectProof()) {
                delay(400)
                val now = AccessibilityBridge.fingerprintNow()
                val before = result.fingerprintBefore
                if (before.isNotEmpty() && now.isNotEmpty() && now == before) {
                    val fallback = fallbackOf(step)
                    if (fallback != null) {
                        val again = runStep(fallback)
                        if (again.ok && again.verified) {
                            result = again.copy(detail = "${again.detail}（界面无变化，改用视觉重试命中）")
                        }
                    }
                }
                if (!result.verified) {
                    val outline = AccessibilityBridge.screenOutline(3).replace("\n", "；")
                    result = result.copy(
                        ok = false,
                        detail = "假成功：动作执行了但界面没有任何变化（${step.type}）" +
                            if (outline.isBlank()) "" else "｜当前屏幕：$outline"
                    )
                }
            }
            trail.add("${index + 1}.${step.type}:${if (result.ok) "ok" else "fail"}")
            com.shadow.allthings.diagnostics.TraceLog.add(
                "action",
                "步${index + 1} ${step.type} ${step.target.take(40)} -> " +
                    (if (result.ok) "ok" else "fail") + "：" + result.detail.take(120)
            )
            if (!result.ok) {
                // Reflector：把「卡在哪 + 屏幕现在什么样 + 建议换哪条路」写成结构化诊断
                val diagnosis = Reflector.diagnose(
                    goal = goal,
                    stepLabel = "${step.type} ${step.target}",
                    detail = result.detail,
                    outline = AccessibilityBridge.screenOutline(3)
                )
                val reason = "第${index + 1}步失败：$diagnosis"
                com.shadow.allthings.omni.DurableRunJournal.recordStep(
                    runId,
                    com.shadow.allthings.omni.JournalStep(
                        index = index,
                        title = "${step.type} ${step.target}".take(60),
                        status = com.shadow.allthings.omni.JournalStepStatus.FAILED,
                        observation = result.detail.take(200),
                        error = reason.take(300),
                        endedAt = System.currentTimeMillis()
                    )
                )
                com.shadow.allthings.omni.DurableRunJournal.updateStatus(
                    runId,
                    com.shadow.allthings.omni.JournalRunStatus.FAILED,
                    error = reason.take(300)
                )
                if (Reflector.worthRecording(Reflector.verdictOf(result.detail))) {
                    miner.recordFailure(goal, reason, steps)
                }
                // L4：失败也是经验——底层 perform 已按每次真实尝试回写 OWM，这里只做回滚并落盘
                rollback(compensations)
                runCatching { if (owmBridge != null) appRuntime.owm.save() }
                return ActionResult(
                    false, reason, System.currentTimeMillis() - started, false,
                    firstFingerprint, result.fingerprintAfter
                )
            }
            if (step.type.requiresVisualProof()) {
                visualSteps++
                if (result.verified) verifiedVisual++
            }
            if (step.type == ActionType.OPEN_APP) {
                // 不再盲等固定毫秒：轮询前台包名，页面真就绪立刻继续
                AccessibilityBridge.awaitAppReady(step.target, 3500)
                // 开屏广告/弹窗自动清一层（只点跳过/关闭，不碰支付与下载）
                AccessibilityBridge.dismissPopup()
            } else if (step.isTapLike() || step.type == ActionType.INPUT_TEXT) {
                // 点击/输入前等界面不抖：渲染一稳就立即执行，最多等 1.2 秒
                AccessibilityBridge.awaitUiIdle(1200)
            }
            com.shadow.allthings.omni.DurableRunJournal.recordStep(
                runId,
                com.shadow.allthings.omni.JournalStep(
                    index = index,
                    title = "${step.type} ${step.target}".take(60),
                    status = com.shadow.allthings.omni.JournalStepStatus.DONE,
                    observation = result.detail.take(200),
                    verification = if (result.verified) {
                        com.shadow.allthings.omni.VerificationOutcome.VERIFIED
                    } else {
                        com.shadow.allthings.omni.VerificationOutcome.UNVERIFIED
                    },
                    accepted = result.ok,
                    endedAt = System.currentTimeMillis()
                )
            )
        }

        val elapsed = System.currentTimeMillis() - started
        val finalSnapshot = AccessibilityBridge.snapshot()
        val finalFingerprint = finalSnapshot?.fingerprint.orEmpty()
        val visualOk = visualSteps == 0 || verifiedVisual == visualSteps
        val postOk = postcondition?.verify(finalSnapshot) ?: true
        val verified = visualOk && postOk
        // 最终 ok 严格绑定 verified：视觉 + 任务级 postcondition 都通过才算成功；未通过时绝不报成功
        val detail = "全链 ${steps.size} 步完成，视觉验证 $verifiedVisual/$visualSteps" +
            (if (postcondition != null) "，任务后置条件[${if (postOk) "达成" else "未达成"}]：${postcondition.description}" else "") +
            if (verified) "（INDEPENDENTLY_VERIFIED）" else "（未全部验证，判定未完成）"
        if (!verified) {
            rollback(compensations)
        }
        // 运行账本收口：只有视觉/后置条件全部验证通过才记「已验收」，未通过如实记失败原因
        com.shadow.allthings.omni.DurableRunJournal.updateStatus(
            runId,
            com.shadow.allthings.omni.JournalRunStatus.COMPLETED,
            accepted = verified,
            acceptanceSummary = if (verified) detail else "",
            error = if (verified) "" else detail.take(300)
        )
        // v2.0：把 页面 -> 动作 -> 下一状态 写入全机世界模型（供 SymbolicPlanner A* 复用）
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
            val pkg = initialSnapshot?.packageName.orEmpty()
            if (pkg.isNotBlank() && firstFingerprint.isNotBlank() && finalFingerprint.isNotBlank() &&
                firstFingerprint != finalFingerprint && appRuntime.ready
            ) {
                appRuntime.world.recordTransition(pkg, firstFingerprint, goal.take(48), finalFingerprint, verified)
                appRuntime.world.save()
            }
            if (owmBridge != null) appRuntime.owm.save()
        }
        if (verified && learningEnabled()) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") { miner.distill(goal, steps, elapsed) }
        } else if (!verified) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
                miner.recordFailure(goal, detail, steps)
            }
        }
        runCatching {
            onEvent?.invoke("自动化动作链${if (verified) "完成" else "未通过"}：$goal · 视觉验证 $verifiedVisual/$visualSteps")
        }
        return ActionResult(verified, detail, elapsed, verified, firstFingerprint, finalFingerprint)
    }

    /** 失败逆序补偿：只执行可逆动作；失败本身不再递归补偿，避免死循环。 */
    private suspend fun rollback(compensations: List<ActionStep>) {
        if (compensations.isEmpty()) return
        for (step in compensations.asReversed()) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
                // 2.0.4 P2：补偿动作同样经过统一执行网关，高危动作不得在回滚里静默执行
                val decision = com.shadow.allthings.runtime.ExecutionGateway.decide(
                    com.shadow.allthings.runtime.ExecutionGateway.Request(
                        com.shadow.allthings.runtime.ExecutionGateway.Source.ACTION_CHAIN,
                        "rollback.${step.type}",
                        "${step.type} ${step.target} ${step.value}".trim()
                    )
                )
                if (!decision.allowed) {
                    com.shadow.allthings.diagnostics.TraceLog.add(
                        "action", "补偿动作被网关拦截：${decision.reason}"
                    )
                    return@runCatching
                }
                delay(120)
                runStep(step)
            }
        }
        com.shadow.allthings.diagnostics.TraceLog.add("action", "已执行 ${compensations.size} 步逆序补偿回滚")
    }

    /**
     * 把动作链折算成三元组：动作类型取全链最“重”的一步（UNKNOWN 优先级最高），
     * 可撤销性取全链最严（任一步不可撤销即整链不可撤销），目标包名取当前前台包。
     */
    private fun tripleOf(steps: List<ActionStep>, goal: String): com.shadow.allthings.security.ActionTriple {
        val current = runCatching { AccessibilityBridge.currentPackage() }.getOrDefault("")
        var weakest: com.shadow.allthings.security.ActionKind = com.shadow.allthings.security.ActionKind.READ_ONLY
        var reversible = true
        var pkg = current
        steps.forEach { step ->
            val kind = kindOf(step.type)
            if (rank(kind) > rank(weakest)) weakest = kind
            if (kind == com.shadow.allthings.security.ActionKind.UNKNOWN) reversible = false
            if (step.type == ActionType.OPEN_APP && step.target.contains('.')) pkg = step.target.trim()
        }
        return com.shadow.allthings.security.ActionTriple(
            kind = weakest,
            packageName = pkg,
            reversible = reversible,
            text = goal + " " + steps.joinToString(" ") { it.target + " " + it.value }
        )
    }

    /** 动作类型 → 三元组语义分类；未登记的新类型自动落到 UNKNOWN（fail-closed）。 */
    private fun kindOf(type: ActionType): com.shadow.allthings.security.ActionKind =
        when (type) {
            ActionType.TAP_TEXT, ActionType.TAP_ID, ActionType.TAP_DESC, ActionType.TAP_POINT,
            ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE ->
                com.shadow.allthings.security.ActionKind.UI_TAP
            ActionType.INPUT_TEXT -> com.shadow.allthings.security.ActionKind.TEXT_INPUT
            ActionType.SWIPE, ActionType.SCROLL_FORWARD, ActionType.BACK, ActionType.HOME,
            ActionType.OPEN_APP, ActionType.OPEN_URL ->
                com.shadow.allthings.security.ActionKind.NAVIGATION
            ActionType.WAIT, ActionType.SCREENSHOT_CHECK, ActionType.VISION_READ,
            ActionType.HTTP, ActionType.CHAT, ActionType.NOTIFY ->
                com.shadow.allthings.security.ActionKind.READ_ONLY
            ActionType.SCRIPT -> com.shadow.allthings.security.ActionKind.SANDBOX_SCRIPT
        }

    private fun rank(kind: com.shadow.allthings.security.ActionKind): Int =
        when (kind) {
            com.shadow.allthings.security.ActionKind.READ_ONLY -> 0
            com.shadow.allthings.security.ActionKind.UI_TAP -> 1
            com.shadow.allthings.security.ActionKind.SCROLL -> 1
            com.shadow.allthings.security.ActionKind.TEXT_INPUT -> 2
            com.shadow.allthings.security.ActionKind.NAVIGATION -> 2
            com.shadow.allthings.security.ActionKind.SANDBOX_SCRIPT -> 2
            com.shadow.allthings.security.ActionKind.FILE_WRITE -> 3
            com.shadow.allthings.security.ActionKind.PERMISSION_GRANT -> 4
            com.shadow.allthings.security.ActionKind.SYSTEM_SETTING -> 4
            com.shadow.allthings.security.ActionKind.FUNDS -> 5
            com.shadow.allthings.security.ActionKind.DATA_WIPE -> 5
            com.shadow.allthings.security.ActionKind.INSTALL -> 5
            com.shadow.allthings.security.ActionKind.UNINSTALL -> 5
            com.shadow.allthings.security.ActionKind.LOW_LEVEL_ACCESS -> 5
            com.shadow.allthings.security.ActionKind.UNKNOWN -> 6
        }

    /**
     * 断点续跑：从持久化运行账本里读回原始步骤，跳过已完成并验收的步骤，从断点继续。
     * 进程被系统杀掉后重启，界面点「继续未完成任务」即可走到这里。
     */
    suspend fun resume(runId: String, confirmed: Boolean = true): ActionResult {
        val record = com.shadow.allthings.omni.DurableRunJournal.get(runId)
            ?: return ActionResult(false, "未找到运行回执：$runId")
        if (record.status == com.shadow.allthings.omni.JournalRunStatus.COMPLETED) {
            return ActionResult(record.accepted, "该运行已完成（验收=${if (record.accepted) "通过" else "未通过"}），无需续跑")
        }
        if (record.payload.isBlank()) {
            return ActionResult(false, "该运行没有保存步骤正文，无法续跑（只保留回执）")
        }
        val steps = ActionCodec.decode(record.payload)
        if (steps.isEmpty()) return ActionResult(false, "运行 #${record.runId} 的步骤正文解码失败")
        val done = com.shadow.allthings.omni.DurableRunJournal.resumeIndexes(runId)
        runCatching { onEvent?.invoke("断点续跑：${record.goal}（已完成 ${done.size}/${steps.size} 步）") }
        return execute(
            goal = record.goal,
            steps = steps,
            confirmed = confirmed,
            journalRunId = runId,
            resumed = done
        )
    }

    suspend fun executeSkill(card: SkillCard, goal: String = card.goal, confirmed: Boolean = false): ActionResult {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("skill_exec")) {
            return ActionResult(false, "技能卡执行能力卡已关闭（CapabilityGuard: skill_exec）")
        }
        // v5.1 阶段 5：执行前过技能契约准入（结构、安全红线、权限审批与签名）
        val admission = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
            com.shadow.allthings.omni.SkillContracts.admitCard(card)
        }.getOrNull()
        if (admission != null && !admission.admitted) {
            return ActionResult(false, "技能契约未通过准入：${admission.reason}")
        }
        runCatching { onEvent?.invoke("技能卡执行开始：${card.name}") }
        val rendered = com.shadow.allthings.skill.SkillBinder.render(ActionCodec.decode(card.steps), goal)
        // 占位符未落实（既没变量也没从目标里抽到，且无默认值）→ 先追问，绝不拿旧值硬跑
        val missing = com.shadow.allthings.skill.SkillBinder.unresolved(rendered)
        if (missing.isNotEmpty()) {
            return ActionResult(
                false,
                "技能「${card.name}」缺少参数：${missing.joinToString("、")}；请补充后再执行（不填假数据）"
            )
        }
        val result = execute(goal, rendered, confirmed)
        runCatching { onEvent?.invoke("技能卡「${card.name}」执行${if (result.ok) "成功" else "失败"}：${result.detail.take(120)}") }
        // 真实战绩写回 SkillTournament（持久化加密库），供 SkillDex 排序与 Dreamkeeper 夜间复盘
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
            if (appRuntime.ready) {
                appRuntime.tournament.record(card.id, card.name, result.ok, result.elapsedMs)
            }
        }
        return result
    }

    private suspend fun runStep(step: ActionStep): ActionResult {
        val started = System.currentTimeMillis()
        // 职业 SOP / 工作流里的内联步骤：文本生成、沙箱脚本、系统通知、界面回读
        when (step.type) {
            ActionType.CHAT -> {
                val text = step.value.trim()
                if (text.isBlank()) return ActionResult(false, "CHAT 步骤内容为空", 0, false, "", "")
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
                    if (appRuntime.ready) {
                        appRuntime.chats.append("shadow", text.take(600))
                    }
                }
                TaskNotes.observe(text)
                return ActionResult(
                    true,
                    "已生成执行文本（${text.length} 字）：${text.take(80)}",
                    System.currentTimeMillis() - started, true, "", ""
                )
            }
            ActionType.SCRIPT -> {
                val code = step.value
                val runtime = step.target.ifBlank { "python" }
                if (code.isBlank()) return ActionResult(false, "SCRIPT 步骤代码为空", 0, false, "", "")
                val res = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
                    if (appRuntime.ready) {
                        appRuntime.sandbox.run(code, runtime, 3500)
                    } else null
                }.getOrNull()
                val ok = res?.ok == true
                return ActionResult(
                    ok,
                    if (ok) "沙箱脚本执行通过（$runtime ${res!!.elapsedMs}ms）：${res.output.trim().take(100)}"
                    else "沙箱脚本执行失败：${res?.display() ?: "沙箱未就绪"}",
                    System.currentTimeMillis() - started, ok, "", ""
                )
            }
            ActionType.NOTIFY -> {
                val title = step.target.ifBlank { "影子意识" }
                val body = step.value.ifBlank { "动作链通知" }
                val ctx = appRuntime.appContextOrNull()
                val ok = if (ctx != null) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
                        com.shadow.allthings.workflow.Notifier.alert(ctx, title, body); true
                    }.getOrDefault(false)
                } else false
                return ActionResult(
                    ok,
                    if (ok) "已发送通知：$title｜${body.take(60)}" else "通知发送失败：无 Context",
                    System.currentTimeMillis() - started, ok, "", ""
                )
            }
            ActionType.VISION_READ -> {
                // 职业卡里的「识别到目标界面/读取当前界面」是语义校验词，不是要逐字出现在屏幕上的文本：
                // 用无障碍真实回读节点作为证据；其余带具体校验词的读屏仍按原文校验。
                val descriptive = step.target == "screen" && (
                    step.expect.isBlank() ||
                        Regex("^(识别到|读取|确认|获取)").containsMatchIn(step.expect.trim())
                    )
                if (descriptive) {
                    // 真机刚拉起新界面时无障碍树可能还没建好：5 秒内小步重试，而不是一读不到就直接判失败
                    var ok = false
                    var detail = "界面回读失败：当前界面无可读节点"
                    var fingerprint = ""
                    val deadline = System.currentTimeMillis() + 8000
                    while (true) {
                        val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") {
                            AccessibilityBridge.snapshot()
                        }.getOrNull()
                        if (snap != null && snap.elements.isNotEmpty()) {
                            ok = true
                            detail = "界面回读成功：${snap.packageName} · ${snap.elements.size} 个节点"
                            fingerprint = snap.fingerprint
                            break
                        }
                        if (System.currentTimeMillis() >= deadline) break
                        kotlinx.coroutines.delay(400)
                    }
                    return ActionResult(ok, detail, System.currentTimeMillis() - started, ok, fingerprint, fingerprint)
                }
            }
            else -> {}
        }
        // 输入框里的 {验证码}/{订单号}/{金额} 由任务记事本填真实值，跨页面不用手抄
        val effective = if (step.type == ActionType.INPUT_TEXT && step.value.contains('{')) {
            step.copy(value = TaskNotes.resolve(step.value))
        } else {
            step
        }
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ActionChainExecutor") { AccessibilityBridge.perform(effective) }
            .getOrElse { ActionResult(false, "执行异常：${it.message}") }
        // 读屏类步骤把中间结果记进任务记事本，供后续步骤自动填入
        if (effective.type == ActionType.VISION_READ && result.ok) {
            TaskNotes.observe(result.detail)
        }
        return result
    }

    private fun fallbackOf(step: ActionStep): ActionStep? = when (step.type) {
        ActionType.TAP_TEXT, ActionType.TAP_DESC, ActionType.TAP_ID ->
            if (step.target.isBlank()) null
            else ActionStep(
                ActionType.TAP_VISION_TEXT,
                target = step.target,
                expect = step.expect
            )
        ActionType.TAP_VISION_TEXT ->
            if (step.target.isBlank()) null
            else ActionStep(ActionType.TAP_TEMPLATE, target = step.target, expect = step.expect)
        ActionType.TAP_TEMPLATE ->
            if (step.target.isBlank()) null
            else ActionStep(ActionType.TAP_VISION_TEXT, target = step.target, expect = step.expect)
        else -> null
    }

    private fun ActionStep.isTapLike(): Boolean = when (type) {
        ActionType.TAP_TEXT, ActionType.TAP_ID, ActionType.TAP_DESC,
        ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE -> true
        else -> false
    }

    /** 需要肉眼可证的效果：这类动作执行完界面必须有变化，否则就是「假成功」。 */
    private fun ActionStep.needsEffectProof(): Boolean = when (type) {
        ActionType.TAP_TEXT, ActionType.TAP_ID, ActionType.TAP_DESC, ActionType.TAP_POINT,
        ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE,
        ActionType.SWIPE, ActionType.SCROLL_FORWARD, ActionType.OPEN_APP -> true
        else -> false
    }

    private fun ActionType.requiresVisualProof(): Boolean = when (this) {
        ActionType.TAP_TEXT, ActionType.TAP_ID, ActionType.TAP_DESC, ActionType.TAP_POINT,
        ActionType.SWIPE, ActionType.SCROLL_FORWARD, ActionType.OPEN_APP,
        ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE, ActionType.VISION_READ -> true
        ActionType.OPEN_URL -> false
        else -> false
    }
}
