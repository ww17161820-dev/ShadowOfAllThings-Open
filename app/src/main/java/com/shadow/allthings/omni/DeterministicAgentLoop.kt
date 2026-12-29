package com.shadow.allthings.omni

import com.shadow.allthings.diagnostics.TraceLog
import kotlinx.coroutines.CancellationException

enum class AgentLoopStatus(val label: String) {
    COMPLETED("完成"),
    FAILED("失败"),
    WAITING_INPUT("等待输入"),
    CANCELLED("已取消"),
    ROLLED_BACK("已回滚")
}

data class AgentStepContext(
    val runId: String,
    val goal: String,
    val stepId: String,
    val title: String,
    val attempt: Int,
    val contract: GoalContract,
    val previous: List<JournalStep>
)

data class AgentStepResult(
    val ok: Boolean,
    val observation: String,
    val error: String = "",
    val evidence: List<CapabilityEvidence> = emptyList(),
    val needsInput: String? = null
)

data class AgentStepSpec(
    val id: String,
    val title: String,
    val capabilityId: String? = null,
    val argumentHint: String = "",
    val expected: String = "",
    val verifyMode: VerificationMode = VerificationMode.READBACK,
    val hostConfirmed: Boolean = false,
    val maxAttempts: Int = 1,
    val execute: suspend (AgentStepContext) -> AgentStepResult,
    val verify: ((VerifyRequest) -> VerificationResult)? = null,
    val compensate: (suspend (AgentStepContext, AgentStepResult) -> RollbackResult)? = null
)

data class AgentLoopResult(
    val runId: String,
    val status: AgentLoopStatus,
    val accepted: Boolean,
    val message: String,
    val steps: List<JournalStep>
) {
    fun render(): String = buildString {
        append(runId).append(" [").append(status.label).append("] ")
        append(if (accepted) "已验收" else "未验收").append("：").append(message)
        steps.forEach { s ->
            append("\n· #").append(s.index).append(' ').append(s.title.ifBlank { s.nodeId })
                .append(" [").append(s.status.label).append("/").append(s.verification.label).append("] ")
                .append(s.observation.take(80))
        }
    }.trim()
}

/**
 * v5.1 阶段 2：确定性执行闭环。
 *
 * 固定顺序：目标契约 → 观察（由步骤提供）→ 执行 → 主机验证 → 重试/等待输入 → 提交或回滚。
 * 所有步骤写入 DurableRunJournal；没有通过验证的步骤不能算完成，运行也不能进入可复用缓存。
 */
class DeterministicAgentLoop(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val isCancelled: () -> Boolean = { false }
) {

    suspend fun run(
        contract: GoalContract,
        steps: List<AgentStepSpec>,
        source: String = "agent-loop",
        runId: String = DurableRunJournal.nextRunId(clock())
    ): AgentLoopResult {
        val startedAt = clock()
        DurableRunJournal.start(
            goal = contract.goal,
            contract = contract,
            source = source,
            now = startedAt,
            runId = runId
        )
        if (contract.goal.isBlank()) {
            return failEarly(runId, "目标为空", startedAt)
        }
        if (steps.isEmpty()) {
            return failEarly(runId, "步骤为空", startedAt)
        }
        if (steps.size > contract.maxSteps) {
            return failEarly(
                runId,
                "步骤数 ${steps.size} 超过契约预算 ${contract.maxSteps}",
                startedAt
            )
        }

        val completed = ArrayList<Pair<AgentStepSpec, AgentStepResult>>()
        val allSteps = ArrayList<JournalStep>()
        var currentSpec: AgentStepSpec? = null
        var currentResult: AgentStepResult? = null

        for ((index, spec) in steps.withIndex()) {
            currentSpec = spec
            currentResult = null
            if (isCancelled()) {
                rollbackCompleted(runId, completed, allSteps, index)
                val cancelled = DurableRunJournal.cancel(runId, "运行被取消", clock())
                return AgentLoopResult(
                    runId = runId,
                    status = AgentLoopStatus.CANCELLED,
                    accepted = false,
                    message = "运行被取消",
                    steps = cancelled?.steps ?: allSteps
                )
            }
            if (clock() - startedAt > contract.maxMillis) {
                val rolledBack = rollbackCompleted(runId, completed, allSteps, index)
                val reason = "超过契约时间预算 ${contract.maxMillis}ms"
                val failed = DurableRunJournal.updateStatus(
                    runId = runId,
                    status = if (rolledBack) JournalRunStatus.ROLLED_BACK else JournalRunStatus.FAILED,
                    accepted = false,
                    error = reason,
                    now = clock()
                )
                return AgentLoopResult(
                    runId = runId,
                    status = if (rolledBack) AgentLoopStatus.ROLLED_BACK else AgentLoopStatus.FAILED,
                    accepted = false,
                    message = reason,
                    steps = failed?.steps ?: allSteps
                )
            }

            val descriptor = descriptorFor(spec)
            val maxAttempts = spec.maxAttempts.coerceIn(1, 5)
            var attempt = 1
            var stepRecord: JournalStep? = null
            var success = false
            var waitingQuestion: String? = null

            while (attempt <= maxAttempts && !success) {
                val stepStarted = clock()
                DurableRunJournal.recordStep(
                    runId,
                    JournalStep(
                        index = index,
                        nodeId = spec.id,
                        title = spec.title,
                        status = JournalStepStatus.RUNNING,
                        attempt = attempt,
                        startedAt = stepStarted
                    ),
                    stepStarted
                )
                val context = AgentStepContext(
                    runId = runId,
                    goal = contract.goal,
                    stepId = spec.id,
                    title = spec.title,
                    attempt = attempt,
                    contract = contract,
                    previous = allSteps.filter { it.accepted }
                )
                val result = try {
                    spec.execute(context)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    AgentStepResult(false, "", "步骤异常：${t.message ?: t.javaClass.simpleName}")
                }
                currentResult = result

                if (result.needsInput != null) {
                    waitingQuestion = result.needsInput
                    val waitingStep = JournalStep(
                        index = index,
                        nodeId = spec.id,
                        title = spec.title,
                        status = JournalStepStatus.WAITING_INPUT,
                        attempt = attempt,
                        observation = result.needsInput,
                        verification = VerificationOutcome.UNVERIFIED,
                        accepted = false,
                        error = result.error,
                        startedAt = stepStarted,
                        endedAt = clock()
                    )
                    DurableRunJournal.recordStep(runId, waitingStep, clock())
                    allSteps.removeAll { it.index == index }
                    allSteps.add(waitingStep)
                    val waiting = DurableRunJournal.waitForInput(runId, result.needsInput, clock())
                    return AgentLoopResult(
                        runId = runId,
                        status = AgentLoopStatus.WAITING_INPUT,
                        accepted = false,
                        message = "需要用户输入：${result.needsInput}",
                        steps = waiting?.steps ?: allSteps
                    )
                }

                val request = VerifyRequest(
                    descriptor = descriptor,
                    stepId = spec.id,
                    observation = result.observation,
                    expected = spec.expected,
                    hostConfirmed = spec.hostConfirmed || result.evidence.any { it.transformation == "host-verified" },
                    evidence = result.evidence,
                    now = clock()
                )
                val verification = if (!result.ok) {
                    VerificationResult(
                        outcome = VerificationOutcome.FAILED,
                        detail = result.error.ifBlank { "执行器返回失败" },
                        at = clock()
                    )
                } else if (spec.verify != null) {
                    runCatching { spec.verify.invoke(request) }.getOrElse {
                        VerificationResult(
                            outcome = VerificationOutcome.FAILED,
                            detail = "步骤验证器异常：${it.message ?: it.javaClass.simpleName}",
                            at = clock()
                        )
                    }
                } else {
                    VerifyLoop.verify(
                        descriptor = descriptor.copy(verifier = spec.verifyMode),
                        stepId = spec.id,
                        observation = result.observation,
                        expected = spec.expected,
                        hostConfirmed = request.hostConfirmed,
                        evidence = result.evidence,
                        now = clock()
                    )
                }

                val verified = result.ok && verification.outcome == VerificationOutcome.VERIFIED
                val status = when {
                    verified -> JournalStepStatus.DONE
                    result.ok && verification.outcome == VerificationOutcome.UNVERIFIED ->
                        JournalStepStatus.UNVERIFIED
                    result.ok && verification.outcome == VerificationOutcome.PARTIAL ->
                        JournalStepStatus.UNVERIFIED
                    else -> JournalStepStatus.FAILED
                }
                val finalStep = JournalStep(
                    index = index,
                    nodeId = spec.id,
                    title = spec.title,
                    status = status,
                    attempt = attempt,
                    observation = result.observation,
                    verification = verification.outcome,
                    accepted = verified,
                    error = if (verified) "" else result.error.ifBlank { verification.detail },
                    startedAt = stepStarted,
                    endedAt = clock()
                )
                stepRecord = finalStep
                DurableRunJournal.recordStep(runId, finalStep, clock())
                allSteps.removeAll { it.index == index }
                allSteps.add(finalStep)

                if (verified) {
                    success = true
                    completed.add(spec to result)
                } else {
                    TraceLog.add(
                        "agent-loop",
                        "$runId 步骤 ${spec.id} 第 $attempt 次未通过：${finalStep.error.take(120)}"
                    )
                    attempt++
                }
            }

            if (!success) {
                val rolledBack = rollbackCompleted(runId, completed, allSteps, index + 1)
                val reason = stepRecord?.error ?: "步骤 ${spec.id} 未通过验证"
                val failed = DurableRunJournal.updateStatus(
                    runId = runId,
                    status = if (rolledBack) JournalRunStatus.ROLLED_BACK else JournalRunStatus.FAILED,
                    accepted = false,
                    error = reason,
                    now = clock()
                )
                return AgentLoopResult(
                    runId = runId,
                    status = if (rolledBack) AgentLoopStatus.ROLLED_BACK else AgentLoopStatus.FAILED,
                    accepted = false,
                    message = "步骤 ${spec.id} 未通过验证：$reason",
                    steps = failed?.steps ?: allSteps
                )
            }
        }

        val finished = DurableRunJournal.updateStatus(
            runId = runId,
            status = JournalRunStatus.COMPLETED,
            accepted = true,
            acceptanceSummary = "全部 ${steps.size} 步通过主机验证",
            now = clock()
        )
        TraceLog.add(
            "agent-loop",
            "$runId 完成 accepted=true steps=${steps.size}"
        )
        return AgentLoopResult(
            runId = runId,
            status = AgentLoopStatus.COMPLETED,
            accepted = true,
            message = "全部 ${steps.size} 步通过主机验证",
            steps = finished?.steps ?: allSteps
        )
    }

    private fun failEarly(runId: String, reason: String, now: Long): AgentLoopResult {
        val failed = DurableRunJournal.updateStatus(
            runId = runId,
            status = JournalRunStatus.FAILED,
            accepted = false,
            error = reason,
            now = now
        )
        return AgentLoopResult(
            runId = runId,
            status = AgentLoopStatus.FAILED,
            accepted = false,
            message = reason,
            steps = failed?.steps ?: emptyList()
        )
    }

    private suspend fun rollbackCompleted(
        runId: String,
        completed: List<Pair<AgentStepSpec, AgentStepResult>>,
        allSteps: MutableList<JournalStep>,
        nextIndex: Int
    ): Boolean {
        var rollbackIndex = nextIndex
        var allRolledBack = true
        var attemptedAny = false
        for ((spec, result) in completed.reversed()) {
            val compensate = spec.compensate ?: continue
            attemptedAny = true
            val rb = try {
                compensate(
                    AgentStepContext(
                        runId = runId,
                        goal = spec.title,
                        stepId = spec.id,
                        title = spec.title,
                        attempt = 1,
                        contract = GoalContract(id = "rollback", goal = spec.title),
                        previous = emptyList()
                    ),
                    result
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                RollbackResult(false, false, "回滚异常：${t.message ?: t.javaClass.simpleName}")
            }
            if (!rb.success) {
                if (rb.attempted) allRolledBack = false
                if (!rb.attempted) allRolledBack = false
            }
            val rbStep = JournalStep(
                index = rollbackIndex,
                nodeId = "rollback:${spec.id}",
                title = "回滚 ${spec.title}",
                status = if (rb.attempted && rb.success) JournalStepStatus.ROLLED_BACK else JournalStepStatus.FAILED,
                verification = if (rb.attempted && rb.success) VerificationOutcome.VERIFIED else VerificationOutcome.FAILED,
                accepted = false,
                observation = rb.detail,
                error = if (rb.success) "" else rb.detail,
                startedAt = clock(),
                endedAt = clock(),
                rollback = rb
            )
            DurableRunJournal.recordStep(runId, rbStep, clock())
            allSteps.add(rbStep)
            rollbackIndex++
        }
        return attemptedAny && allRolledBack
    }

    private fun descriptorFor(spec: AgentStepSpec): CapabilityDescriptor {
        val id = spec.capabilityId
        if (!id.isNullOrBlank()) {
            ToolProtocolCatalog.findByCapabilityId(id)?.let { return it }
        }
        return CapabilityDescriptor(
            id = id ?: "step:${spec.id}",
            layer = CapabilityLayer.EXECUTION,
            name = spec.title.ifBlank { spec.id },
            domain = "agent-loop",
            verifier = spec.verifyMode,
            maxAttempts = spec.maxAttempts.coerceAtLeast(1),
            description = "AgentLoop 步骤 ${spec.id}"
        )
    }
}
