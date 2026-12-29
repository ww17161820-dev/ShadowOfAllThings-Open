package com.shadow.allthings.workflow

import kotlinx.coroutines.withTimeoutOrNull

/**
 * 工作流步骤串联执行器（纯逻辑）：支持可视化步骤串联、600ms 超时等待、
 * 失败重试（按步骤配置 retry 次数）与页面校验（执行后校验页面是否达到期望）。
 */
object WorkflowStepRunner {

    const val STEP_TIMEOUT_MS = 600L

    data class Step(
        val label: String,
        val retry: Int = 1,
        val requirePageVerify: Boolean = false,
        val waitBeforeMs: Long = 0L
    )

    data class StepResult(
        val ok: Boolean,
        val detail: String = "",
        val attempts: Int = 1
    )

    data class Result(
        val ok: Boolean,
        val log: List<String>,
        val steps: List<StepResult>
    )

    suspend fun run(
        steps: List<Step>,
        execute: suspend (Step, Int) -> StepResult,
        verifyPage: suspend () -> Boolean = { true },
        /** 单步执行硬超时：默认 600ms，可放宽到 6s。 */
        stepTimeoutMs: Long = STEP_TIMEOUT_MS
    ): Result {
        val log = ArrayList<String>()
        val results = ArrayList<StepResult>()
        if (steps.isEmpty()) return Result(false, listOf("步骤为空"), results)
        for ((index, step) in steps.withIndex()) {
            // P2-29：retry 钳制在 0..5，防 Int.MAX_VALUE 让 1+retry 溢出成负数（死循环/零次执行）
            val maxAttempts = 1 + step.retry.coerceIn(0, 5)
            var attempt = 0
            var ok = false
            var detail = ""
            while (attempt < maxAttempts && !ok) {
                attempt++
                if (step.waitBeforeMs > 0) {
                    // 串联等待上限 600ms，避免步骤间无限挂起
                    withTimeoutOrNull(STEP_TIMEOUT_MS) { kotlinx.coroutines.delay(step.waitBeforeMs) }
                        ?: Unit
                }
                // P2-29：每次 execute 都用 withTimeoutOrNull 包裹，单步超时不会挂死整条工作流
                val r = withTimeoutOrNull(stepTimeoutMs) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorkflowStepRunner") {
                        execute(step, attempt)
                    }.getOrElse { StepResult(false, "执行异常：${it.message}", attempt) }
                } ?: StepResult(false, "步骤执行超时（>${stepTimeoutMs}ms）", attempt)
                ok = r.ok
                detail = r.detail
                if (ok && step.requirePageVerify) {
                    val verified = withTimeoutOrNull(STEP_TIMEOUT_MS) { verifyPage() } ?: false
                    if (!verified) {
                        ok = false
                        detail = "${detail.ifBlank { "完成" }}；页面校验未通过/超时（≤${STEP_TIMEOUT_MS}ms）"
                    }
                }
                log.add(
                    "${index + 1}.${step.label} 第 $attempt 次 → " +
                        (if (ok) "✅" else "❌") + if (detail.isBlank()) "" else " $detail"
                )
            }
            results.add(StepResult(ok, detail, attempt))
            if (!ok) return Result(false, log, results)
        }
        return Result(true, log, results)
    }
}
