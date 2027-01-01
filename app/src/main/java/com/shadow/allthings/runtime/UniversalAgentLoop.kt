package com.shadow.allthings.runtime

import com.shadow.allthings.core.AgentPhase
import com.shadow.allthings.core.AutomationArchitecture
import com.shadow.allthings.omni.SafetyNet

/**
 * 5.6.0 通用手机自动化闭环：把 UniversalExperienceLoop 的"看屏理解 → 端侧决策 → 现学现记"
 * 升级为开源对标的紧反馈环（Droidrun Manager→单动作→重评估 / MobileAgent Reflector+Notetaker /
 * AppAgent 探索-部署知识库 / OpenClaw Skills 沉淀）。
 *
 * 铁律：不硬编码任何 App 名、包名、界面名或固定坐标；一切决策来自屏幕语义帧与目标。
 * 纯 Kotlin 状态机，可 JVM 单测；真机动作由 AccessibilityService 执行。
 */

/** 屏语义帧快照：由 UniversalExperienceLoop.fromFrame 产出的理解 + 可比较指纹。 */
data class ScreenFrame(
    val u: UniversalExperienceLoop.Understanding,
    val atMs: Long = 0L
) {
    /** 用于差分：标签 + 文本 + 归一化锚点，不含任何包名/坐标白名单。 */
    fun fingerprint(): String = buildString {
        append(u.texts.joinToString("|").take(400))
        append('#').append(u.iconLabels.joinToString("|").take(120))
        append('#').append(u.chatMessages.joinToString("/").take(200))
        u.anchors.forEach { append('|').append(it.label).append('@')
            .append((it.nx * 100).toInt()).append(',').append((it.ny * 100).toInt()) }
    }
}

data class StateDiff(
    val changed: Boolean,
    val addedLabels: List<String>,
    val removedLabels: List<String>,
    val textChanged: Boolean,
    val reason: String
) {
    fun summary(): String =
        "changed=$changed textChanged=$textChanged +${addedLabels.size}/-${removedLabels.size} ${reason}"
}

object AgentStateDiff {
    fun compare(before: ScreenFrame, after: ScreenFrame): StateDiff {
        val a = before.u.anchors.map { it.label }.toSet()
        val b = after.u.anchors.map { it.label }.toSet()
        val added = (b - a).toList()
        val removed = (a - b).toList()
        val textChanged = before.u.texts != after.u.texts || before.u.chatMessages != after.u.chatMessages
        val changed = textChanged || added.isNotEmpty() || removed.isNotEmpty() ||
            before.fingerprint() != after.fingerprint()
        return StateDiff(changed, added, removed, textChanged,
            if (changed) "界面已变化" else "界面无变化，动作可能无效")
    }
}

/** 单步执行记录：可观测、可回放、可单测。 */
data class AgentStep(
    val phase: AgentPhase,
    val decision: UniversalExperienceLoop.Decision?,
    val diff: StateDiff? = null,
    val skillNote: String = "",
    val reason: String = ""
)

/**
 * 闭环编排器：每步只做一个原子动作，动作后等界面稳定、取差分、反思、必要时重规划，
 * 成功轨迹经 UniversalExperienceLoop.learn 沉淀为技能，命中敏感场景立即暂停交还用户。
 */
class UniversalAgentLoop(
    private val goal: String,
    private val memoryHints: List<String> = emptyList(),
    private val maxSteps: Int = 256,
    private val decide: (String) -> UniversalExperienceLoop.Decision =
        { raw -> UniversalExperienceLoop.parseDecision(raw) },
    private val sentinel: AgentLoopSentinel = AgentLoopSentinel(maxSteps = maxSteps),
    /** 逐步可回放账本：传入后每一步实时落 DurableRunJournal，默认关闭以兼容既有调用。 */
    private val replay: AgentRunReplay? = null
) {
    var phase: AgentPhase = AgentPhase.OBSERVE
        private set
    private var frame: ScreenFrame? = null
    private var before: ScreenFrame? = null
    private var steps = 0
    private var noChangeRuns = 0
    private var replans = 0
    private var forcedHint = ""
    private val skills = ArrayList<String>()
    private val trace = ArrayList<AgentStep>()
    /** 本轮轨迹的对话式副本：供 [ContextCompactor.compactRounds] 按轮分级压缩。 */
    private val turns = ArrayList<ContextTurn>()

    fun history(): List<AgentStep> = trace.toList()
    fun learnedSkills(): List<String> = skills.toList()
    fun stepCount(): Int = steps
    fun replanCount(): Int = replans
    fun routeChanges(): Int = sentinel.routeChanges()
    fun forcedRouteHint(): String = forcedHint
    fun sentinel(): AgentLoopSentinel = sentinel

    private fun emit(step: AgentStep): AgentStep {
        trace += step
        replay?.append(step)
        replay?.sealOut(step.phase)
        return step
    }

    fun replay(): AgentRunReplay? = replay

    /** 1) 观察：吃进一帧屏幕语义，敏感场景立即暂停。 */
    fun observe(u: UniversalExperienceLoop.Understanding, atMs: Long = 0L): AgentStep {
        val f = ScreenFrame(u, atMs)
        frame = f
        val sensitive = UniversalExperienceLoop.shouldPause(u)
        if (sensitive != null) {
            phase = AgentPhase.PAUSED
            return emit(AgentStep(phase, UniversalExperienceLoop.Decision.Pause(sensitive.name),
                reason = "命中敏感场景，交还用户"))
        }
        phase = AgentPhase.OBSERVE
        turns += ContextTurn("tool", "观察:" + u.texts.take(6).joinToString("/"), observation = true)
        return emit(AgentStep(phase, null, reason = "语义帧已就位"))
    }

    /** 2) 管理：按目标 + 压缩后的记忆/技能生成端侧提示，交由 Gemma 出单动作。 */
    fun prompt(): String {
        val u = frame?.u ?: return ""
        // 上下文不无限增长：最近 3 轮原样保护，更早轮次折叠为占位符/一行摘要，
        // 再按 1B 预算从新到旧裁剪（ApkClaw compressHistoryForSend 同款分级策略）。
        val compacted = ContextCompactor.compactRounds(turns, 3)
        val traceNote = if (turns.size > 6) {
            compacted.takeLast(4).joinToString("；") { it.content.take(36) }
        } else ""
        val skillsAndTrace = skills.takeLast(3) + (if (traceNote.isNotBlank()) listOf("轨迹:$traceNote") else emptyList())
        val hints = ContextCompactor.fitBudget(memoryHints + skillsAndTrace, 240)
        val base = UniversalExperienceLoop.buildPrompt(u, goal, hints)
        return if (forcedHint.isBlank()) base else "$base\n【强制换路】$forcedHint"
    }

    /** 3) 执行：动作前过安全网 + 执行哨兵，只取一个原子动作。 */
    fun execute(rawModelOutput: String): AgentStep {
        if (phase == AgentPhase.PAUSED || phase == AgentPhase.DONE) {
            return emit(AgentStep(phase, null, reason = "已暂停或完成"))
        }
        if (steps >= maxSteps) {
            phase = AgentPhase.DONE
            return emit(AgentStep(phase, null, reason = "达到最大步数"))
        }
        val d = decide(rawModelOutput)
        val u = frame?.u
        val call = when (d) {
            is UniversalExperienceLoop.Decision.Tap -> "tap:${d.label}"
            is UniversalExperienceLoop.Decision.Reply -> "reply:${d.text.take(40)}"
            is UniversalExperienceLoop.Decision.Type -> "type:${d.text.take(40)}"
            is UniversalExperienceLoop.Decision.Wait -> "wait"
            is UniversalExperienceLoop.Decision.Pause -> "pause"
            is UniversalExperienceLoop.Decision.Done -> "done:${d.summary.take(40)}"
        }
        // 3a) 统一门禁（锁屏 / 用户接管 / 等待用户 / 会话作废 / 死循环）
        val gate = sentinel.gate(frame?.fingerprint().orEmpty(), call)
        when (gate.reason) {
            GateReason.INVALIDATED, GateReason.SCREEN_LOCKED, GateReason.USER_TAKEOVER,
            GateReason.WAITING_USER -> {
                phase = AgentPhase.PAUSED
                return emit(AgentStep(phase, null, reason = gate.hint))
            }
            GateReason.MAX_STEPS -> {
                phase = AgentPhase.DONE
                return emit(AgentStep(phase, null, reason = gate.hint))
            }
            GateReason.LOOP_STUCK -> forcedHint = gate.hint // 不阻断执行，把换路指令注入下一轮提示
            GateReason.OK -> forcedHint = ""
        }
        // 3b) ARTEMIS Checker：出动作的一方不能自己判自己安全
        if (u != null) {
            val check = SafetyNet.inspect(u, call, goal)
            if (check.verdict != SafetyNet.Verdict.SAFE) {
                phase = AgentPhase.PAUSED
                return emit(AgentStep(phase, UniversalExperienceLoop.Decision.Pause(check.reason),
                    reason = "安全网${check.verdict.label}：${check.reason}；${check.hint}"))
            }
        }
        before = frame
        steps++
        sentinel.commit(frame?.fingerprint().orEmpty(), call)
        turns += ContextTurn("assistant", call)
        phase = AgentPhase.EXECUTE
        return emit(AgentStep(phase, d, reason = "单原子动作 #$steps"))
    }

    /** 4) 反思：动作后等稳定再取新帧，与动作前差分比较，决定是否重规划。 */
    fun reflect(after: UniversalExperienceLoop.Understanding, atMs: Long = 0L): AgentStep {
        val b = before
        val a = ScreenFrame(after, atMs)
        frame = a
        if (b == null) {
            phase = AgentPhase.MANAGE
            return emit(AgentStep(phase, null, reason = "无动作前快照，直接进入管理"))
        }
        val diff = AgentStateDiff.compare(b, a)
        phase = AgentPhase.REFLECT
        turns += ContextTurn("tool", "差分:${diff.summary()}", observation = false)
        if (!diff.changed) {
            noChangeRuns++
            if (noChangeRuns > AutomationArchitecture.MAX_REPLAN_PER_TASK) {
                phase = AgentPhase.DONE
                return emit(AgentStep(phase, null, diff, reason = "连续无效动作，安全终止"))
            }
            replans++
            return emit(AgentStep(phase, null, diff, reason = "无变化 → 动态重规划 #$replans"))
        }
        noChangeRuns = 0
        forcedHint = "" // 界面已变化，解除强制换路
        return emit(AgentStep(phase, null, diff, reason = diff.reason))
    }

    /** 5) 记录：把成功轨迹与要点写回记忆/技能，供部署期直接复用。 */
    fun record(outcome: String): AgentStep {
        val d = trace.lastOrNull { it.decision != null }?.decision
        val u = frame?.u
        if (d != null && u != null) {
            val note = UniversalExperienceLoop.learn(u, goal, d, outcome)
            if (note.isNotBlank() && note !in skills) skills += note
        }
        phase = AgentPhase.RECORD
        return emit(AgentStep(phase, null, skillNote = skills.lastOrNull().orEmpty(), reason = "轨迹沉淀"))
    }

    /** 目标达成：收束闭环。 */
    fun finish(): AgentStep {
        phase = AgentPhase.DONE
        return emit(AgentStep(phase, null, reason = "目标完成"))
    }

    fun metrics(): String =
        "phase=$phase steps=$steps replans=$replans noChange=$noChangeRuns skills=${skills.size}"

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (!AutomationArchitecture.SINGLE_ACTION_PER_STEP) issues += "未启用单动作紧反馈"
        if (AutomationArchitecture.MAX_REPLAN_PER_TASK <= 0) issues += "重规划上限异常"
        if (maxSteps <= 0) issues += "最大步数异常"
        issues += sentinel.verify()
        issues += ContextCompactor.verify()
        issues += SafetyNet.verify()
        issues += SessionTurnCoordinator().verify()
        issues += replay?.verify() ?: emptyList()
        return issues
    }
}
