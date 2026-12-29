package com.shadow.allthings.workflow

import android.content.Context
import com.shadow.allthings.automation.ActionChainExecutor
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.TaskEntry
import com.shadow.allthings.data.TaskRepository
import com.shadow.allthings.data.WorkflowEntry
import com.shadow.allthings.data.WorkflowRepository
import com.shadow.allthings.dialog.Brain
import com.shadow.allthings.script.ScriptSandbox
import com.shadow.allthings.swarm.ResourceLevel
import com.shadow.allthings.swarm.ResourcePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 积木工作流引擎：动作链 / 脚本 / 对话 / HTTP / 通知 / 知识检索 混合编排。
 * 断网需要的任务自动入队，联网后由 drainQueue 静默重放。
 */
class WorkflowEngine(
    private val context: Context,
    private val sandbox: ScriptSandbox,
    private val chain: ActionChainExecutor,
    private val brain: Brain,
    private val tasks: TaskRepository,
    private val workflows: WorkflowRepository,
    private val policyProvider: () -> ResourcePolicy,
    private val onlineProvider: () -> Boolean,
    private val onEvent: ((String) -> Unit)? = null
) {

    /** 工作流结果状态：条件未满足是 SKIPPED，不是失败，不应触发重试。 */
    enum class Status { OK, FAILED, SKIPPED }

    data class Outcome(
        val ok: Boolean,
        val log: List<String>,
        val elapsedMs: Long,
        val status: Status = if (ok) Status.OK else Status.FAILED
    )

    private val actionTypes = setOf(
        ActionType.TAP_TEXT, ActionType.TAP_ID, ActionType.TAP_DESC, ActionType.TAP_POINT,
        ActionType.SWIPE, ActionType.SCROLL_FORWARD, ActionType.BACK, ActionType.HOME,
        ActionType.OPEN_APP, ActionType.INPUT_TEXT, ActionType.WAIT,
        ActionType.SCREENSHOT_CHECK, ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE,
        ActionType.VISION_READ
    )

    suspend fun runWorkflow(id: Long): Outcome {
        // 2.0.5：幂等锁——同一工作流 1 秒内被事件风暴重复触发时只真实跑一次
        val idemKey = com.shadow.allthings.runtime.IdempotencyGuard.key("workflow", id.toString())
        if (!com.shadow.allthings.runtime.IdempotencyGuard.tryAcquire(idemKey)) {
            return Outcome(true, listOf("幂等锁：1 秒内重复触发已合并，本次未重复执行"), 0, Status.SKIPPED)
        }
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("workflow_auto")) {
            return Outcome(false, listOf("工作流自动化能力卡已关闭（CapabilityGuard: workflow_auto）"), 0)
        }
        val workflow = workflows.get(id)
            ?: return Outcome(false, listOf("工作流不存在：$id"), 0)
        workflows.markRun(id)
        runCatching { onEvent?.invoke("工作流开始：${workflow.name}") }
        // 条件触发：网络 / 电量 / 充电 / 画面文字，任一不满足就跳过本次
        val spec = TriggerSpec.parse(workflow.trigger)
        if (spec.conditions.isNotEmpty()) {
            val verdict = TriggerEvaluator.evaluate(context, spec.conditions, onlineProvider())
            if (!verdict.satisfied) {
                val skipLog = listOf("⏭ 条件未满足，跳过本次：${verdict.reason}")
                Notifier.alert(context, "工作流跳过：${workflow.name}", verdict.reason)
                rescheduleIfRecurring(workflow, spec)
                return Outcome(false, skipLog, 0, Status.SKIPPED)
            }
        }
        val steps = com.shadow.allthings.automation.ActionCodec.decode(workflow.steps)
        val outcome = runSteps(workflow.name, steps)
        rescheduleIfRecurring(workflow, spec)
        Notifier.alert(
            context,
            if (outcome.ok) "工作流完成：${workflow.name}" else "工作流失败：${workflow.name}",
            outcome.log.takeLast(4).joinToString("\n")
        )
        return outcome
    }

    private fun rescheduleIfRecurring(workflow: com.shadow.allthings.data.WorkflowEntry, spec: TriggerSpec) {
        if (spec.schedule.startsWith("daily") || spec.schedule.startsWith("interval")) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorkflowEngine") { AlarmScheduler(context).schedule(workflow) }
        }
    }

    suspend fun runSteps(name: String, steps: List<ActionStep>): Outcome {
        val started = System.currentTimeMillis()
        // 阶段 6：统一自动化运行时门禁（急停/熔断/应急/能耗/并发/审批）
        val automationTicket = com.shadow.allthings.omni.AutomationRuntime.claim(
            com.shadow.allthings.omni.AutomationJob(
                id = "workflow:$name",
                name = name,
                source = "workflow",
                trigger = "runSteps"
            ),
            now = started
        )
        if (!automationTicket.admitted) {
            return Outcome(
                ok = false,
                log = listOf("⏸ 自动化运行时未放行：${automationTicket.admission.reason}"),
                elapsedMs = System.currentTimeMillis() - started,
                status = Status.SKIPPED
            )
        }
        var runnerOk = false
        var runnerDetail = ""
        try {
            val run = com.shadow.allthings.omni.DurableRunJournal.start(
                goal = "工作流：$name",
                source = "workflow",
                now = started
            )
            val outcome = try {
                runStepsCore(name, steps)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Outcome(
                    ok = false,
                    log = listOf("❌ 工作流异常：${t.message ?: t.javaClass.simpleName}"),
                    elapsedMs = System.currentTimeMillis() - started
                )
            }
            val verified = outcome.ok && outcome.status == Status.OK
            runnerOk = verified
            runnerDetail = outcome.log.takeLast(2).joinToString(" | ").take(260)
            com.shadow.allthings.omni.DurableRunJournal.recordStep(
                run.runId,
                com.shadow.allthings.omni.JournalStep(
                    index = 0,
                    nodeId = "workflow:$name",
                    title = name,
                    status = when {
                        verified -> com.shadow.allthings.omni.JournalStepStatus.DONE
                        outcome.status == Status.SKIPPED -> com.shadow.allthings.omni.JournalStepStatus.SKIPPED
                        else -> com.shadow.allthings.omni.JournalStepStatus.FAILED
                    },
                    observation = outcome.log.takeLast(4).joinToString("\n"),
                    verification = if (verified) com.shadow.allthings.omni.VerificationOutcome.PARTIAL
                    else com.shadow.allthings.omni.VerificationOutcome.FAILED,
                    accepted = false,
                    error = if (verified) "" else outcome.log.lastOrNull().orEmpty(),
                    startedAt = started,
                    endedAt = System.currentTimeMillis()
                )
            )
            com.shadow.allthings.omni.DurableRunJournal.updateStatus(
                runId = run.runId,
                status = when {
                    verified -> com.shadow.allthings.omni.JournalRunStatus.COMPLETED
                    outcome.status == Status.SKIPPED -> com.shadow.allthings.omni.JournalRunStatus.CANCELLED
                    else -> com.shadow.allthings.omni.JournalRunStatus.FAILED
                },
                accepted = false,
                acceptanceSummary = "",
                error = if (verified) "" else outcome.log.lastOrNull().orEmpty(),
                now = System.currentTimeMillis()
            )
            return outcome
        } finally {
            com.shadow.allthings.omni.AutomationRuntime.finish(
                ticket = automationTicket,
                ok = runnerOk,
                detail = runnerDetail.ifBlank { if (runnerOk) "工作流完成" else "工作流中断" },
                now = System.currentTimeMillis()
            )
        }
    }

    private suspend fun runStepsCore(name: String, steps: List<ActionStep>): Outcome {
        // 2.0.5：步骤级幂等锁（同任务键 + 1 秒窗口），杜绝重复执行
        val stepKey = com.shadow.allthings.runtime.IdempotencyGuard.key(
            "steps", name, steps.hashCode().toString()
        )
        if (!com.shadow.allthings.runtime.IdempotencyGuard.tryAcquire(stepKey)) {
            return Outcome(true, listOf("幂等锁：1 秒内重复任务已合并，本次未重复执行"), 0, Status.SKIPPED)
        }
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("workflow_auto")) {
            return Outcome(false, listOf("工作流自动化能力卡已关闭（CapabilityGuard: workflow_auto）"), 0)
        }
        if (steps.isEmpty()) return Outcome(false, listOf("步骤为空"), 0)
        val policy = policyProvider()
        if (!policy.allowAutomation) {
            return Outcome(false, listOf("资源守卫暂停执行：${policy.note}"), 0)
        }
        val started = System.currentTimeMillis()
        val log = ArrayList<String>()
        var index = 0
        while (index < steps.size) {
            val step = steps[index]
            if (step.type in actionTypes) {
                val group = ArrayList<ActionStep>()
                while (index < steps.size && steps[index].type in actionTypes) {
                    group.add(steps[index])
                    index++
                }
                var result = chain.execute("$name · 动作段${log.size + 1}", group)
                // 失败重试 + 600ms 等待 + 页面校验（由 ActionChainExecutor 的视觉指纹验证兜底）
                if (!result.ok && !result.detail.startsWith("需要确认") && !result.detail.startsWith("本机未确认")) {
                    delay(WorkflowStepRunner.STEP_TIMEOUT_MS)
                    val retried = chain.execute("$name · 动作段${log.size + 1}(重试)", group)
                    if (retried.ok) result = retried.copy(detail = "${retried.detail}（失败后等待 600ms 重试成功）")
                }
                log.add(if (result.ok) "✅ ${result.detail}" else "❌ ${result.detail}")
                if (!result.ok) return finish(false, name, log, started)
            } else {
                index++
                when (step.type) {
                    ActionType.SCRIPT -> {
                        val runtime = step.target.ifBlank { "python" }
                        // 统一执行网关：脚本/HTTP 与 MCP/A2A 共用同一套三类高危判定
                        val g = gate(com.shadow.allthings.runtime.ExecutionGateway.Source.WORKFLOW, "script", step.value)
                        if (!g.allowed) {
                            log.add("⛔ 脚本被网关拦截：${g.reason}")
                            return finish(false, name, log, started)
                        }
                        if (!onlineProvider() && step.expect.contains("online")) {
                            enqueueScript(step.value, runtime)
                            log.add("⏳ 离线，脚本已入队")
                        } else {
                            val res = sandbox.run(step.value, runtime)
                            log.add((if (res.ok) "✅ 脚本：\n" else "❌ 脚本：\n") + res.display())
                            if (!res.ok && !res.blocked) return finish(false, name, log, started)
                        }
                    }
                    ActionType.CHAT -> {
                        // 统一执行网关：对话生成的脚本/动作同样不许绕开三类高危判定
                        val chatGate = gate(
                            com.shadow.allthings.runtime.ExecutionGateway.Source.WORKFLOW,
                            "chat",
                            step.target
                        )
                        if (!chatGate.allowed) {
                            log.add("⛔ 对话被网关拦截：${chatGate.reason}")
                            return finish(false, name, log, started)
                        }
                        val reply = brain.reply(step.target)
                        log.add("💬 ${reply.text.take(200)}")
                        if (reply.skill != null) {
                            val r = chain.executeSkill(reply.skill, step.target)
                            log.add(if (r.ok) "✅ 技能复用：${r.detail}" else "❌ ${r.detail}")
                            if (!r.ok) return finish(false, name, log, started)
                        } else if (reply.actions.isNotEmpty()) {
                            val r = chain.execute(step.target, reply.actions)
                            log.add(if (r.ok) "✅ ${r.detail}" else "❌ ${r.detail}")
                            if (!r.ok) return finish(false, name, log, started)
                        } else if (reply.script != null) {
                            val scriptGate = gate(
                                com.shadow.allthings.runtime.ExecutionGateway.Source.WORKFLOW,
                                "script",
                                reply.script
                            )
                            if (!scriptGate.allowed) {
                                log.add("⛔ 对话脚本被网关拦截：${scriptGate.reason}")
                                return finish(false, name, log, started)
                            }
                            val res = sandbox.run(reply.script, reply.runtime ?: "python")
                            log.add(res.display())
                            if (!res.ok) return finish(false, name, log, started)
                        }
                    }
                    ActionType.HTTP -> {
                        val verdict = gate(
                            com.shadow.allthings.runtime.ExecutionGateway.Source.WORKFLOW,
                            "http",
                            "${step.target} ${step.value}".take(2000)
                        )
                        if (!verdict.allowed) {
                            log.add("⛔ HTTP 被网关拦截：${verdict.reason}")
                            return finish(false, name, log, started)
                        }
                        val res = http(step)
                        log.add(res)
                        if (res.startsWith("❌")) return finish(false, name, log, started)
                    }
                    // WAIT 已由上方 actionTypes 动作段统一交给 ActionChainExecutor，这里不再保留死分支
                    ActionType.NOTIFY -> {
                        Notifier.alert(context, name, step.target)
                        log.add("🔔 已通知：${step.target}")
                    }
                    else -> log.add("⏭ 跳过未知步骤：${step.type}")
                }
            }
        }
        return finish(true, name, log, started)
    }

    private fun gate(
        source: com.shadow.allthings.runtime.ExecutionGateway.Source,
        action: String,
        text: String
    ): com.shadow.allthings.runtime.ExecutionGateway.Decision =
        com.shadow.allthings.runtime.ExecutionGateway.decide(
            com.shadow.allthings.runtime.ExecutionGateway.Request(source, action, text)
        )

    private fun finish(ok: Boolean, name: String, log: List<String>, started: Long): Outcome {
        val elapsed = System.currentTimeMillis() - started
        val lines = log.toMutableList().apply { add("— 用时 ${elapsed}ms") }
        runCatching {
            onEvent?.invoke(
                "工作流「$name」${if (ok) "完成" else "失败"}（${elapsed}ms）：" +
                    lines.takeLast(4).joinToString(" | ").take(500)
            )
        }
        return Outcome(ok, lines, elapsed)
    }

    /** 执行一条自然语言目标：技能 → 动作链 → 脚本，全链验证。 */
    suspend fun executeGoal(goal: String): Outcome {
        val started = System.currentTimeMillis()
        runCatching { onEvent?.invoke("自动化目标开始：$goal") }
        // 统一执行网关：目标口令与随后生成的脚本一律过三类高危判定
        val goalGate = gate(com.shadow.allthings.runtime.ExecutionGateway.Source.WORKFLOW, "goal", goal)
        if (!goalGate.allowed) {
            runCatching { onEvent?.invoke("自动化目标被网关拦截：$goal → ${goalGate.reason}") }
            return Outcome(false, listOf("🎯 $goal", "⛔ 目标被网关拦截：${goalGate.reason}"), System.currentTimeMillis() - started)
        }
        val reply = brain.reply(goal)
        val log = ArrayList<String>()
        log.add("🎯 $goal")
        log.add("🧠 ${reply.text.take(220)}")
        if (reply.script != null) {
            val scriptGate = gate(com.shadow.allthings.runtime.ExecutionGateway.Source.WORKFLOW, "script", reply.script)
            if (!scriptGate.allowed) {
                log.add("⛔ 脚本被网关拦截：${scriptGate.reason}")
                return Outcome(false, log, System.currentTimeMillis() - started)
            }
        }
        val ok = when {
            reply.skill != null -> {
                val r = chain.executeSkill(reply.skill, goal)
                log.add(if (r.ok) "✅ 技能复用：${r.detail}" else "❌ 技能复用失败：${r.detail}")
                r.ok
            }
            reply.actions.isNotEmpty() -> {
                val r = chain.execute(goal, reply.actions)
                log.add(if (r.ok) "✅ ${r.detail}" else "❌ ${r.detail}")
                r.ok
            }
            reply.script != null -> {
                val r = sandbox.run(reply.script, reply.runtime ?: "python")
                log.add(r.display())
                r.ok
            }
            else -> {
                log.add("ℹ️ 已直接回复，无需屏幕动作")
                reply.intent != com.shadow.allthings.dialog.ShadowIntent.UNKNOWN
            }
        }
        runCatching {
            onEvent?.invoke(
                "自动化目标${if (ok) "完成" else "失败"}：$goal · ${log.takeLast(3).joinToString(" | ").take(400)}"
            )
        }
        return Outcome(ok, log, System.currentTimeMillis() - started)
    }

    /** 重放离线队列。返回成功执行的任务数。 */
    suspend fun drainQueue(): Int {
        val policy = policyProvider()
        if (!policy.allowAutomation) return 0
        val online = onlineProvider()
        val due = tasks.due(System.currentTimeMillis(), online)
        var executed = 0
        for (task in due) {
            tasks.mark(task.id, TaskEntry.STATUS_RUNNING)
            val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorkflowEngine") {
                when (task.kind) {
                    "script" -> {
                        val obj = JSONObject(task.payload)
                        val g = gate(
                            com.shadow.allthings.runtime.ExecutionGateway.Source.WORKFLOW,
                            "script",
                            obj.optString("code")
                        )
                        if (!g.allowed) {
                            tasks.mark(task.id, TaskEntry.STATUS_FAILED, g.reason)
                            false
                        } else {
                            val res = sandbox.run(obj.optString("code"), obj.optString("runtime", "python"))
                            tasks.mark(
                                task.id,
                                if (res.ok) TaskEntry.STATUS_DONE else TaskEntry.STATUS_FAILED,
                                res.display().take(300)
                            )
                            res.ok
                        }
                    }
                    "workflow" -> {
                        val outcome = runWorkflow(task.payload.toLongOrNull() ?: -1)
                        tasks.mark(
                            task.id,
                            if (outcome.ok) TaskEntry.STATUS_DONE else TaskEntry.STATUS_FAILED,
                            outcome.log.lastOrNull().orEmpty()
                        )
                        outcome.ok
                    }
                    "http" -> {
                        val obj = JSONObject(task.payload)
                        val g = gate(
                            com.shadow.allthings.runtime.ExecutionGateway.Source.WORKFLOW,
                            "http",
                            "${obj.optString("url")} ${obj.optString("body")}".take(2000)
                        )
                        if (!g.allowed) {
                            tasks.mark(task.id, TaskEntry.STATUS_FAILED, g.reason)
                            false
                        } else {
                            val result = http(
                                ActionStep(
                                    ActionType.HTTP,
                                    target = obj.optString("url"),
                                    value = obj.optString("body"),
                                    expect = obj.optString("method", "GET")
                                )
                            )
                            val success = !result.startsWith("❌")
                            tasks.mark(
                                task.id,
                                if (success) TaskEntry.STATUS_DONE else TaskEntry.STATUS_FAILED,
                                result.take(300)
                            )
                            success
                        }
                    }
                    else -> {
                        val outcome = executeGoal(task.payload)
                        tasks.mark(
                            task.id,
                            if (outcome.ok) TaskEntry.STATUS_DONE else TaskEntry.STATUS_FAILED,
                            outcome.log.lastOrNull().orEmpty()
                        )
                        outcome.ok
                    }
                }
            }.getOrElse {
                tasks.mark(task.id, TaskEntry.STATUS_FAILED, it.message ?: "执行异常")
                false
            }
            if (ok) executed++
        }
        return executed
    }

    fun enqueueGoal(goal: String, networkRequired: Boolean = false) {
        tasks.enqueue("goal", goal, networkRequired)
    }

    fun enqueueScript(code: String, runtime: String) {
        tasks.enqueue(
            "script",
            JSONObject().put("code", code).put("runtime", runtime).toString(),
            networkRequired = false
        )
    }

    fun enqueueHttp(url: String, method: String, body: String) {
        tasks.enqueue(
            "http",
            JSONObject().put("url", url).put("method", method).put("body", body).toString(),
            networkRequired = true
        )
    }

    private suspend fun http(step: ActionStep): String = withContext(Dispatchers.IO) {
        if (!onlineProvider()) {
            enqueueHttp(step.target, step.expect.ifBlank { "GET" }, step.value)
            return@withContext "⏳ 离线，请求已入队：${step.target}"
        }
        // 2.0.5：统一接入 LanOnlyPolicy.openValidated —— 逐跳校验 + 落点 DNS 二次核验 +
        // 锁定私有 IP + 保留原始 Host 头，彻底消除 DNS 重绑定窗口。
        val method = step.expect.ifBlank { if (step.value.isBlank()) "GET" else "POST" }.uppercase()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorkflowEngine") {
            val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(step.target, method, timeoutMs = 8000).apply {
                connectTimeout = 5000
                readTimeout = 8000
                setRequestProperty("Accept", "application/json")
                if (requestMethod != "GET") {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    outputStream.use { it.write(step.value.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }?.take(2000).orEmpty()
            conn.disconnect()
            if (code in 200..299) "✅ HTTP $code：$body" else "❌ HTTP $code：$body"
        }.getOrElse {
            if (it is IllegalArgumentException) "⛔ ${it.message ?: "重定向落点被拒绝"}"
            else {
                enqueueHttp(step.target, step.expect.ifBlank { "GET" }, step.value)
                "❌ 请求失败：${it.message}（已入队重试）"
            }
        }
    }
}
