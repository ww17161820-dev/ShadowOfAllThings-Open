package com.shadow.allthings.planner

import com.shadow.allthings.automation.Reflector
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType

/**
 * 三层规划链的落地实现：
 *
 *   1) 候选层：模型 / 规则 / 模型大脑给出的 ActionStep 候选；
 *   2) 符号校验层（SymbolicPlanner 的同一套语义）：逐步校验前置条件（包名、控件是否存在、是否有输入框），
 *      不满足时**先补前置步骤**，而不是直接硬点导致「假执行」；
 *   3) 世界模型层：由调用方把 UiWorldModel 的状态转移预测喂进 [ScreenFacts]，
 *      校验层只认当前屏幕事实，不认模型的自述。
 *
 * 失败时携带原因走 [replan]：最多自动重规划 [maxReplan] 次，仍失败则移交人工，全程留痕（trace）。
 * 纯 Kotlin，JVM 单测可验证「补前置 / 换路 / 交人」三种分支。
 */
data class ScreenFacts(
    val packageName: String = "",
    val texts: List<String> = emptyList(),
    val hasEditable: Boolean = false,
    val installedApps: List<String> = emptyList(),
    val fingerprint: String = ""
) {
    fun hasText(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return texts.any { it.contains(q, true) }
    }

    fun appKnown(pkg: String): Boolean =
        installedApps.isEmpty() || installedApps.any { it == pkg || it.endsWith(".$pkg") }
}

data class StepCheck(
    val index: Int,
    val step: ActionStep,
    val ok: Boolean,
    val reason: String,
    val precondition: ActionStep? = null
)

data class LayeredPlan(
    val goal: String,
    val steps: List<ActionStep>,
    val checks: List<StepCheck>,
    val inserted: List<ActionStep>,
    val rejected: List<StepCheck>
) {
    val executable: Boolean get() = rejected.isEmpty() && steps.isNotEmpty()

    fun report(): String = buildString {
        append("三层规划：候选 ${checks.size} 步 → 可执行 ${steps.size} 步")
        if (inserted.isNotEmpty()) append("，补前置 ${inserted.size} 步")
        if (rejected.isNotEmpty()) append("，驳回 ${rejected.size} 步")
        rejected.take(3).forEach { append("\n· 驳回「${it.step.type}:${it.step.target}」：${it.reason}") }
        inserted.take(3).forEach { append("\n· 补前置 ${it.type}${if (it.target.isBlank()) "" else "「${it.target}」"}") }
    }
}

/** 重规划决策：给下一步动作，或明确移交人工。 */
data class Replan(
    val step: ActionStep?,
    val reason: String,
    val handToHuman: Boolean
)

object LayeredPlanner {

    /**
     * 前置条件校验：只依据当前屏幕事实。
     * 无法从事实判断的类型（视觉点击、模板匹配、脚本等）按「可尝试」放行，但绝不宣称已验证。
     */
    fun check(index: Int, step: ActionStep, facts: ScreenFacts, maxSteps: Int): StepCheck {
        if (index > maxSteps) {
            return StepCheck(index, step, false, "超出单次最大步数 $maxSteps，拒绝继续堆步")
        }
        return when (step.type) {
            ActionType.TAP_TEXT, ActionType.TAP_DESC -> {
                if (step.target.isBlank()) {
                    StepCheck(index, step, false, "点击目标为空")
                } else if (facts.hasText(step.target)) {
                    StepCheck(index, step, true, "当前屏已存在「${step.target}」")
                } else {
                    StepCheck(
                        index, step, true, "当前屏未见「${step.target}」，先补一步滚动翻页",
                        precondition = ActionStep(ActionType.SCROLL_FORWARD, expect = step.target)
                    )
                }
            }
            ActionType.TAP_ID -> StepCheck(index, step, true, "控件 id 由无障碍树实时定位（事实层不预判）")
            ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE ->
                StepCheck(index, step, true, "视觉点击在帧内自找目标（前置条件=屏幕流可用）")
            ActionType.TAP_POINT -> {
                if (step.x <= 0 || step.y <= 0) StepCheck(index, step, false, "坐标非法(${step.x},${step.y})")
                else StepCheck(index, step, true, "定点 (${step.x},${step.y})")
            }
            ActionType.INPUT_TEXT -> {
                if (step.value.isBlank()) {
                    StepCheck(index, step, false, "输入内容为空，拒绝空输入冒充成功")
                } else if (!facts.hasEditable && step.target.isNotBlank() && !facts.hasText(step.target)) {
                    StepCheck(
                        index, step, true, "未见可输入控件，先补一步点中输入框",
                        precondition = ActionStep(ActionType.TAP_TEXT, target = step.target)
                    )
                } else {
                    StepCheck(index, step, true, "存在可输入控件")
                }
            }
            ActionType.OPEN_APP -> {
                val pkg = step.target.trim()
                when {
                    pkg.isEmpty() -> StepCheck(index, step, false, "目标应用为空")
                    facts.packageName == pkg -> StepCheck(index, step, true, "已在前台，无需重复打开")
                    !facts.appKnown(pkg) -> StepCheck(index, step, false, "未安装或包名不可用：$pkg")
                    else -> StepCheck(index, step, true, "应用可用：$pkg")
                }
            }
            ActionType.OPEN_URL -> {
                val url = step.target.trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    StepCheck(index, step, false, "网址必须是 http(s)：${url.take(40)}")
                } else {
                    StepCheck(index, step, true, "网址合法")
                }
            }
            ActionType.BACK, ActionType.HOME, ActionType.SWIPE, ActionType.SCROLL_FORWARD,
            ActionType.WAIT, ActionType.SCREENSHOT_CHECK, ActionType.VISION_READ,
            ActionType.CHAT, ActionType.SCRIPT, ActionType.HTTP, ActionType.NOTIFY ->
                StepCheck(index, step, true, "无需前置条件")
        }
    }

    /** 生成带前置补步的可执行计划；被驳回的步骤不再进入执行列表。 */
    fun plan(goal: String, candidates: List<ActionStep>, facts: ScreenFacts, maxSteps: Int = 24): LayeredPlan {
        val checks = ArrayList<StepCheck>(candidates.size)
        val steps = ArrayList<ActionStep>(candidates.size)
        val inserted = ArrayList<ActionStep>()
        val rejected = ArrayList<StepCheck>()
        candidates.forEachIndexed { i, step ->
            val c = check(i + 1, step, facts, maxSteps)
            checks.add(c)
            if (!c.ok) {
                rejected.add(c)
                return@forEachIndexed
            }
            val pre = c.precondition
            // 只补一层前置，且同一前置不重复插入
            if (pre != null && steps.none { it.type == pre.type && it.target == pre.target }) {
                steps.add(pre)
                inserted.add(pre)
            }
            steps.add(step)
        }
        return LayeredPlan(goal, steps, checks, inserted, rejected)
    }

    /**
     * 失败重规划：按标准化失败枚举换一条路。
     * 返回 handToHuman=true 时调用方必须停下并交给用户，不得继续硬试。
     */
    fun replan(failed: ActionStep, cause: Reflector.FailureCause, attempt: Int, maxReplan: Int = 2): Replan {
        if (attempt > maxReplan) {
            return Replan(null, "已自动重规划 $maxReplan 次仍失败（$cause），移交人工", true)
        }
        return when (cause) {
            Reflector.FailureCause.PERMISSION_DENIED ->
                Replan(null, "权限不足（${cause.label}），不重试，直接移交人工补齐权限", true)
            Reflector.FailureCause.ELEMENT_NOT_FOUND -> {
                val next = when (failed.type) {
                    ActionType.TAP_TEXT, ActionType.TAP_DESC, ActionType.TAP_ID ->
                        ActionStep(ActionType.TAP_VISION_TEXT, target = failed.target, expect = failed.expect)
                    ActionType.TAP_VISION_TEXT ->
                        ActionStep(ActionType.TAP_TEMPLATE, target = failed.target, expect = failed.expect)
                    else -> ActionStep(ActionType.SCROLL_FORWARD, expect = failed.expect)
                }
                Replan(next, "找不到目标（${failed.type}:${failed.target}），换 ${next.type} 重试第 $attempt 次", false)
            }
            Reflector.FailureCause.NO_EFFECT -> {
                val next = if (failed.type == ActionType.TAP_VISION_TEXT) {
                    ActionStep(ActionType.TAP_TEMPLATE, target = failed.target, expect = failed.expect)
                } else {
                    ActionStep(ActionType.TAP_VISION_TEXT, target = failed.target, expect = failed.expect)
                }
                Replan(next, "执行了但界面无变化，改用 ${next.type} 重试第 $attempt 次", false)
            }
            Reflector.FailureCause.TIMEOUT ->
                Replan(ActionStep(ActionType.WAIT, durationMs = 800L), "等待超时，先停 800ms 再重试第 $attempt 次", false)
            Reflector.FailureCause.BLOCKED_BY_POPUP ->
                Replan(ActionStep(ActionType.BACK), "疑似弹窗遮挡，先返回一层再重试第 $attempt 次", false)
            Reflector.FailureCause.UNKNOWN ->
                if (attempt >= maxReplan) Replan(null, "未知失败且已重试 $attempt 次，移交人工", true)
                else Replan(ActionStep(ActionType.BACK), "未知失败，先退回上一页再试第 $attempt 次", false)
        }
    }
}

/**
 * 带重规划的串行执行器：把 [LayeredPlanner] 的校验与重规划接到真实动作执行上。
 * 执行函数返回 null 表示成功，返回失败描述则触发归因与重规划；每次失败都写 trace。
 */
class LayeredRunner(
    private val facts: suspend () -> ScreenFacts,
    private val execute: suspend (ActionStep) -> String?,
    private val maxReplan: Int = 2,
    private val onTrace: ((String) -> Unit)? = null
) {
    data class Outcome(
        val ok: Boolean,
        val detail: String,
        val attempts: Int,
        val trace: List<String>
    )

    suspend fun run(goal: String, candidates: List<ActionStep>, maxSteps: Int = 24): Outcome {
        val trace = ArrayList<String>()
        fun note(line: String) {
            trace.add(line)
            runCatching { onTrace?.invoke(line) }
        }
        val plan = LayeredPlanner.plan(goal, candidates, runCatching { facts() }.getOrDefault(ScreenFacts()), maxSteps)
        note(plan.report())
        if (!plan.executable) {
            return Outcome(false, "计划不可执行：${plan.rejected.firstOrNull()?.reason ?: "没有可执行步骤"}", 0, trace)
        }
        var attempts = 0
        for (planned in plan.steps) {
            var attempt = 0
            var current: ActionStep? = planned
            while (true) {
                val stepNow = current ?: break
                attempts++
                val failure = runCatching { execute(stepNow) }.getOrElse {
                    "执行异常：${it.javaClass.simpleName} ${it.message.orEmpty()}".trim()
                }
                if (failure == null) {
                    note("✔ ${stepNow.type}:${stepNow.target.take(20)}")
                    break
                }
                attempt++
                val cause = Reflector.causeOf(failure)
                note("✘ ${stepNow.type}:${stepNow.target.take(20)} → ${cause.label}｜${failure.take(80)}")
                val decision = LayeredPlanner.replan(stepNow, cause, attempt, maxReplan)
                note("↻ ${decision.reason}")
                if (decision.handToHuman || decision.step == null) {
                    return Outcome(false, "第${attempts}次动作后移交人工：${decision.reason}", attempts, trace)
                }
                current = decision.step
            }
            if (current == null) {
                return Outcome(false, "动作链中止（无可继续步骤）", attempts, trace)
            }
        }
        return Outcome(true, "三层规划执行完成：${plan.steps.size} 步，重试共 $attempts 次", attempts, trace)
    }
}
