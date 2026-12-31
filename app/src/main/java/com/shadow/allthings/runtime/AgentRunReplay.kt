package com.shadow.allthings.runtime

import com.shadow.allthings.core.AgentPhase
import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.omni.JournalRunStatus
import com.shadow.allthings.omni.JournalStep
import com.shadow.allthings.omni.JournalStepStatus
import com.shadow.allthings.omni.VerificationOutcome

/**
 * 逐步可回放运行账本：对标 Mika `RunAgentStage` 的每步可回放 / AppAgent 的失败点复现。
 *
 * 把 UniversalAgentLoop 的 [AgentStep] 轨迹实时写进端侧 [DurableRunJournal]：
 * · 每步的语义差分、决策、原因都会成为可持久化回执，进程被杀重启后仍可读回；
 * · 失败点（暂停 / 安全网 / 连续无效动作 / 达到最大步数）精确定位到步骤下标；
 * · 只有"已验证"的步骤才被标记 accepted，避免把无效动作当成功轨迹沉淀。
 *
 * 纯 Kotlin，无 Android 依赖；磁盘持久化由 DurableRunJournal.attachStorage 统一负责。
 */
class AgentRunReplay(
    goal: String,
    now: Long = System.currentTimeMillis(),
    val runId: String = DurableRunJournal.nextRunId(now)
) {
    private var cursor = 0
    private val phaseCoverage = HashSet<String>()
    private var sealed = false

    init {
        DurableRunJournal.start(
            goal = goal,
            source = SOURCE,
            now = now,
            runId = runId
        )
    }

    /** 主闭环每一步都调用：写一条可回放步骤回执。 */
    fun append(step: AgentStep): JournalStep {
        val index = cursor++
        phaseCoverage += step.phase.name
        val js = toJournal(step, index)
        DurableRunJournal.recordStep(runId, js)
        return js
    }

    /** 闭环收束：完成 / 暂停分别落到运行账本终态，不重复封口。 */
    fun sealOut(phase: AgentPhase) {
        if (sealed) return
        when (phase) {
            AgentPhase.DONE -> {
                sealed = true
                DurableRunJournal.updateStatus(
                    runId, JournalRunStatus.COMPLETED,
                    accepted = failurePoint() == null,
                    acceptanceSummary = "闭环完成，${DurableRunJournal.get(runId)?.steps?.size ?: 0} 步可回放"
                )
            }
            AgentPhase.PAUSED -> {
                DurableRunJournal.waitForInput(runId, "命中敏感场景或门禁，交还用户")
            }
            else -> Unit
        }
    }

    /** 逐步回放文本：第几步、什么阶段、动作、界面差分、原因。 */
    fun replay(): List<String> =
        DurableRunJournal.get(runId)?.steps.orEmpty().sortedBy { it.index }.map { s ->
            "#${s.index} [${s.status.label}/${s.verification.label}] ${s.title}｜${s.observation}"
        }

    /** 首个失败/待人工输入点；null 表示全程无失败。 */
    fun failurePoint(): Pair<Int, String>? {
        val s = DurableRunJournal.get(runId)?.steps.orEmpty().firstOrNull {
            it.status == JournalStepStatus.FAILED || it.status == JournalStepStatus.WAITING_INPUT
        } ?: return null
        return s.index to (s.error.ifBlank { s.observation })
    }

    /** 可直接展示的运行回执（与 MCP Tasks / 工作流共用同一份格式）。 */
    fun receipt(): String = DurableRunJournal.formatReceipt(runId)

    fun phaseCoverage(): Set<String> = phaseCoverage.toSet()
    fun stepCount(): Int = cursor

    private fun toJournal(step: AgentStep, index: Int): JournalStep {
        val blocked = step.reason.contains("安全网") ||
            step.reason.contains("安全终止") ||
            step.reason.contains("达到最大步数") ||
            step.reason.contains("禁止动作") ||
            step.reason.contains("会话已作废")
        val status = when {
            step.phase == AgentPhase.PAUSED -> JournalStepStatus.WAITING_INPUT
            blocked -> JournalStepStatus.FAILED
            else -> JournalStepStatus.DONE
        }
        val verification = when {
            step.diff == null -> VerificationOutcome.UNVERIFIED
            step.diff.changed -> VerificationOutcome.VERIFIED
            else -> VerificationOutcome.FAILED
        }
        val action = when (val d = step.decision) {
            is UniversalExperienceLoop.Decision.Tap -> "tap:${d.label}"
            is UniversalExperienceLoop.Decision.Reply -> "reply:${d.text.take(60)}"
            is UniversalExperienceLoop.Decision.Type -> "type:${d.text.take(60)}"
            is UniversalExperienceLoop.Decision.Wait -> "wait"
            is UniversalExperienceLoop.Decision.Pause -> "pause:${d.reason.take(60)}"
            is UniversalExperienceLoop.Decision.Done -> "done:${d.summary.take(60)}"
            null -> ""
        }
        return JournalStep(
            index = index,
            nodeId = step.phase.name,
            title = step.phase.label.take(40) + if (action.isNotBlank()) "→$action" else "",
            status = status,
            observation = listOfNotNull(
                step.diff?.summary(), step.skillNote.takeIf { it.isNotBlank() }, step.reason
            ).joinToString("；").take(240),
            verification = verification,
            accepted = status == JournalStepStatus.DONE && verification != VerificationOutcome.FAILED,
            error = if (status == JournalStepStatus.FAILED) step.reason else "",
            startedAt = System.currentTimeMillis(),
            endedAt = System.currentTimeMillis()
        )
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (runId.isBlank()) issues += "回放进程序号为空"
        if (DurableRunJournal.get(runId) == null) issues += "回放未接入持久化运行账本"
        if (replay().isEmpty() && cursor > 0) issues += "轨迹已产生但回执为空"
        if (!receipt().contains(runId)) issues += "运行回执缺少编号"
        return issues
    }

    companion object {
        const val SOURCE = "universal-agent-loop"

        /** 从既有历史一次性补录（例如崩溃恢复后读回旧轨迹）。 */
        fun fromHistory(
            goal: String,
            history: List<AgentStep>,
            now: Long = System.currentTimeMillis()
        ): AgentRunReplay {
            val r = AgentRunReplay(goal, now)
            history.forEach { r.append(it) }
            history.lastOrNull()?.let { r.sealOut(it.phase) }
            return r
        }
    }
}
