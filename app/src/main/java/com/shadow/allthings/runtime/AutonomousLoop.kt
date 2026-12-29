package com.shadow.allthings.runtime

import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionResult

/**
 * 无人值守自主闭环（2.0.1）：Observe → Plan → Act → Verify → Replan。
 *
 * · Observe：抓当前界面快照（由调用方注入，纯 Kotlin 便于单测）；
 * · Plan：按目标生成步骤（首轮可复用符号规划器）；
 * · Act：逐步执行，失败立即停下；
 * · Verify：任务级后置条件验真，不以「界面变了」冒充成功；
 * · Replan：最多 N 轮，用最新快照重新规划；仍失败则按已执行步骤**逆序补偿回滚**。
 */
object AutonomousLoop {

    data class Observation(val fingerprint: String, val foregroundPackage: String, val summary: String = "")

    data class Plan(val steps: List<ActionStep>, val done: Boolean = false, val answer: String = "", val note: String = "")

    data class Outcome(
        val ok: Boolean,
        val attempts: Int,
        val log: List<String>,
        val compensation: List<String>,
        val answer: String = ""
    )

    interface Hooks {
        suspend fun observe(): Observation?
        suspend fun plan(goal: String, observation: Observation?, attempt: Int): Plan
        suspend fun act(step: ActionStep): ActionResult
        suspend fun verify(goal: String, observation: Observation?): Boolean
        /** 可逆动作的逆操作；返回 null 表示该步不可补偿。 */
        fun compensate(step: ActionStep): ActionStep?
    }

    /**
     * 执行闭环。所有副作用经 [Hooks] 注入，本函数自身零 Android 依赖。
     * @param maxAttempts 规划-执行-验真的最大轮数（1 表示不重规划）
     */
    suspend fun run(goal: String, hooks: Hooks, maxAttempts: Int = 3): Outcome {
        val log = ArrayList<String>()
        val compensationLog = ArrayList<String>()
        var attempts = 0
        var answer = ""
        while (attempts < maxAttempts.coerceAtLeast(1)) {
            attempts++
            val observation = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousLoop") { hooks.observe() }
                .getOrNull()
            log.add("观察#$attempts：${observation?.foregroundPackage ?: "未知界面"}")
            val plan = planWithRetry(hooks, goal, observation, attempts, log)
            if (plan.answer.isNotBlank()) answer = plan.answer
            if (plan.done) {
                log.add("规划#$attempts：目标已达成，无需动作")
                return Outcome(true, attempts, log, compensationLog, answer)
            }
            if (plan.steps.isEmpty()) {
                log.add("规划#$attempts：无可用步骤（${plan.note.ifBlank { "缺少参数或规则未覆盖" }}）")
                return Outcome(false, attempts, log, compensationLog, answer)
            }
            val executed = ArrayList<ActionStep>()
            var failed: String? = null
            var failedStep: ActionStep? = null
            for (step in plan.steps) {
                val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousLoop") { hooks.act(step) }
                    .getOrElse { ActionResult(false, "执行异常：${it.message}") }
                if (!result.ok) {
                    failed = "${step.type} ${step.target.take(24)}：${result.detail.take(120)}"
                    failedStep = step
                    break
                }
                executed.add(step)
            }
            if (failed == null) {
                val after = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousLoop") { hooks.observe() }
                    .getOrNull()
                val verified = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousLoop") {
                    hooks.verify(goal, after)
                }.getOrDefault(false)
                if (verified) {
                    log.add("验真#$attempts：后置条件达成")
                    return Outcome(true, attempts, log, compensationLog, answer)
                }
                log.add("验真#$attempts：动作完成但后置条件未达成，进入重规划")
                rollback(executed, hooks, compensationLog)
            } else {
                log.add("执行#$attempts 失败：$failed")
                // 失败步本身也要补偿：先撤销失败步的残留影响，再逆序回滚此前成功的步骤
                val withFailed = ArrayList(executed)
                failedStep?.let { withFailed.add(it) }
                rollback(withFailed, hooks, compensationLog)
            }
        }
        return Outcome(false, attempts, log, compensationLog, answer)
    }

    /**
     * 规划阶段容错：首次失败后再降级重试最多 2 次（共 3 次），
     * 每次重试都带上更新后的 attempt 序号与最新观测，绝不拿旧计划硬跑。
     */
    private suspend fun planWithRetry(
        hooks: Hooks,
        goal: String,
        observation: Observation?,
        attempt: Int,
        log: MutableList<String>
    ): Plan {
        var lastError = "规划失败"
        for (i in 0..2) {
            val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousLoop") {
                hooks.plan(goal, observation, attempt + i)
            }
            if (result.isSuccess) return result.getOrThrow()
            lastError = result.exceptionOrNull()?.message ?: "规划异常"
            log.add("规划异常（第 ${i + 1} 次）：$lastError" + if (i < 2) "，降级重试" else "")
        }
        return Plan(emptyList(), note = "规划连续异常已降级：$lastError")
    }

    /** 逆序补偿：只回滚可逆动作，补偿本身失败只记日志，绝不递归。 */
    private suspend fun rollback(
        executed: List<ActionStep>,
        hooks: Hooks,
        log: MutableList<String>
    ) {
        for (step in executed.asReversed()) {
            val inverse = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousLoop") {
                hooks.compensate(step)
            }.getOrNull() ?: continue
            val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousLoop") { hooks.act(inverse) }
                .getOrElse { ActionResult(false, it.message.orEmpty()) }
            log.add("补偿 ${step.type}→${inverse.type}：${if (result.ok) "ok" else "fail:${result.detail.take(60)}"}")
        }
    }
}
