package com.shadow.allthings.omni

/**
 * v5.1 阶段 6：统一自动化运行时。
 *
 * 把工作流 / 蜂群 DAG / 定时触发的执行统一收口到一处门禁：
 * 急停与暂停、自治熔断、应急响应、能耗治理、并发上限与审批要求全部先过一遍，
 * 再记录每次运行的成功/失败/跳过与连续失败计数。纯本地确定性控制面。
 */
enum class AutomationPriority(val weight: Int) {
    LOW(0),
    NORMAL(1),
    HIGH(2)
}

enum class AutomationRuntimeState(val label: String) {
    RUNNING("运行中"),
    PAUSED("已暂停"),
    HALTED("已急停")
}

enum class AutomationRunStatus(val label: String) {
    SUCCEEDED("成功"),
    FAILED("失败"),
    SKIPPED("已跳过")
}

data class AutomationJob(
    val id: String,
    val name: String = id,
    val source: String = "workflow",
    val priority: AutomationPriority = AutomationPriority.NORMAL,
    val trigger: String = "",
    val energyCost: Int = 1,
    val maxAttempts: Int = 1,
    val timeoutMs: Long = 30_000L,
    val risk: CapabilityRisk = CapabilityRisk.LOW,
    val requiresApproval: Boolean = false,
    val registeredAt: Long = 0L
)

data class AutomationAdmission(
    val allowed: Boolean,
    val reason: String,
    val maxConcurrency: Int = 0,
    val energyMode: EnergyMode = EnergyMode.NORMAL,
    val state: AutomationRuntimeState = AutomationRuntimeState.RUNNING
) {
    fun summary(): String = if (allowed) "放行：$reason" else "拦截：$reason"
}

data class AutomationRun(
    val runId: String,
    val jobId: String,
    val name: String,
    val source: String,
    val status: AutomationRunStatus,
    val attempts: Int,
    val startedAt: Long,
    val endedAt: Long,
    val summary: String,
    val verified: Boolean,
    val energyCost: Int,
    val admissionReason: String
) {
    fun summary(): String = buildString {
        append("自动化运行 ").append(runId)
        append("｜").append(name).append("（").append(source).append("）")
        append("｜").append(status.label).append("｜尝试 ").append(attempts)
        append("｜验证=").append(if (verified) "通过" else "未通过")
        append("｜").append(summary.take(120))
    }
}

data class AutomationTicket(
    val runId: String,
    val job: AutomationJob,
    val admission: AutomationAdmission,
    val startedAt: Long,
    val admitted: Boolean,
    val skippedRun: AutomationRun? = null
)

data class AutomationRuntimeStats(
    val state: AutomationRuntimeState,
    val pauseReason: String,
    val jobs: Int,
    val active: Int,
    val runs: Int,
    val succeeded: Int,
    val failed: Int,
    val skipped: Int,
    val consecutiveFailures: Int,
    val totalEnergyCost: Int,
    val lastRunId: String
) {
    fun summary(): String = buildString {
        append("自动化运行时：").append(state.label)
        if (pauseReason.isNotBlank()) append("（").append(pauseReason.take(60)).append("）")
        append("｜任务 ").append(jobs).append(" 个")
        append("｜活动 ").append(active)
        append("｜运行 ").append(runs).append(" 次")
        append("（成功 ").append(succeeded).append("/失败 ").append(failed).append("/跳过 ").append(skipped).append("）")
        append("｜连续失败 ").append(consecutiveFailures)
        if (totalEnergyCost > 0) append("｜累计能耗 ").append(totalEnergyCost)
    }
}

object AutomationRuntime {

    private const val MAX_JOBS = 200
    private const val MAX_RUNS = 200
    private const val MAX_ATTEMPTS = 3

    private val lock = Any()
    private val jobs = LinkedHashMap<String, AutomationJob>()
    private val runs = ArrayDeque<AutomationRun>()
    private val openTickets = HashSet<String>()
    private var state = AutomationRuntimeState.RUNNING
    private var pauseReason = ""
    private var active = 0
    private var seq = 0L
    private var succeeded = 0
    private var failed = 0
    private var skipped = 0
    private var consecutiveFailures = 0
    private var totalEnergyCost = 0
    private var lastRunId = ""
    private var lastRun: AutomationRun? = null

    fun register(job: AutomationJob, now: Long = System.currentTimeMillis()): AutomationJob {
        val normalized = normalize(job, now)
        synchronized(lock) {
            jobs.remove(normalized.id)
            jobs[normalized.id] = normalized
            while (jobs.size > MAX_JOBS) {
                val eldest = jobs.keys.firstOrNull() ?: break
                jobs.remove(eldest)
            }
        }
        return normalized
    }

    fun job(id: String): AutomationJob? = synchronized(lock) { jobs[id] }

    fun jobs(): List<AutomationJob> = synchronized(lock) { jobs.values.toList() }

    fun state(): AutomationRuntimeState = synchronized(lock) { state }

    fun pauseReason(): String = synchronized(lock) { pauseReason }

    fun pause(reason: String = "手动暂停"): AutomationRuntimeState {
        synchronized(lock) {
            state = AutomationRuntimeState.PAUSED
            pauseReason = reason.take(120)
        }
        com.shadow.allthings.diagnostics.TraceLog.add("automation", "运行时暂停：${reason.take(80)}")
        return AutomationRuntimeState.PAUSED
    }

    fun resume(): AutomationRuntimeState {
        synchronized(lock) {
            state = AutomationRuntimeState.RUNNING
            pauseReason = ""
        }
        com.shadow.allthings.diagnostics.TraceLog.add("automation", "运行时恢复")
        return AutomationRuntimeState.RUNNING
    }

    fun halt(reason: String = "急停"): AutomationRuntimeState {
        synchronized(lock) {
            state = AutomationRuntimeState.HALTED
            pauseReason = reason.take(120)
        }
        com.shadow.allthings.diagnostics.TraceLog.add("automation", "运行时空停：${reason.take(80)}")
        return AutomationRuntimeState.HALTED
    }

    /** 纯门禁判定：只读快照，不修改活动计数与运行账本。 */
    fun admit(
        job: AutomationJob,
        confirmed: Boolean = false,
        now: Long = System.currentTimeMillis(),
        energy: EnergyState = EnergyGovernor.current(),
        checkIncident: Boolean = true
    ): AutomationAdmission {
        val normalized = normalize(job, now)
        val snapshot = synchronized(lock) {
            Triple(state, pauseReason, active)
        }
        val currentState = snapshot.first
        val reason = snapshot.second
        val currentActive = snapshot.third
        if (currentState == AutomationRuntimeState.HALTED) {
            return AutomationAdmission(false, "运行时已急停：${reason.ifBlank { "急停中" }}", 0, energyModeOf(energy), currentState)
        }
        if (currentState == AutomationRuntimeState.PAUSED) {
            return AutomationAdmission(false, "运行时已暂停：${reason.ifBlank { "暂停中" }}", 0, energyModeOf(energy), currentState)
        }
        if (com.shadow.allthings.autonomy.AutonomyStateHolder.killSwitch) {
            return AutomationAdmission(false, "全局急停已开启（AutonomyStateHolder.killSwitch）", 0, energyModeOf(energy), currentState)
        }
        if (com.shadow.allthings.autonomy.AutonomyStateHolder.circuitOpen) {
            return AutomationAdmission(false, "自治熔断已打开，禁止新的自动化运行", 0, energyModeOf(energy), currentState)
        }
        if (checkIncident && IncidentResponse.isActive()) {
            val latest = IncidentResponse.latest()
            return AutomationAdmission(
                false,
                "应急响应进行中：${latest?.title ?: "未解决事件"}",
                0,
                energyModeOf(energy),
                currentState
            )
        }
        val energyDecision = EnergyGovernor.evaluate(energy)
        if (!energyDecision.allowAutomation) {
            return AutomationAdmission(
                false,
                "能耗治理拦截（${energyDecision.mode.label}）：${energyDecision.reason}",
                energyDecision.maxConcurrency,
                energyDecision.mode,
                currentState
            )
        }
        if (currentActive >= energyDecision.maxConcurrency) {
            return AutomationAdmission(
                false,
                "并发已满（$currentActive/${energyDecision.maxConcurrency}）",
                energyDecision.maxConcurrency,
                energyDecision.mode,
                currentState
            )
        }
        if (normalized.requiresApproval && !confirmed) {
            return AutomationAdmission(
                false,
                "任务需要本机确认：${normalized.name}",
                energyDecision.maxConcurrency,
                energyDecision.mode,
                currentState
            )
        }
        if (normalized.risk == CapabilityRisk.CRITICAL && !confirmed) {
            return AutomationAdmission(
                false,
                "极高风险任务需要预览后明确确认：${normalized.name}",
                energyDecision.maxConcurrency,
                energyDecision.mode,
                currentState
            )
        }
        return AutomationAdmission(
            true,
            "放行（能耗模式=${energyDecision.mode.label}，并发 $currentActive/${energyDecision.maxConcurrency}）",
            energyDecision.maxConcurrency,
            energyDecision.mode,
            currentState
        )
    }

    /**
     * 领取一次运行资格：通过门禁时占用并发名额并返回票据；
     * 未通过时立即登记一条 SKIPPED 运行记录，便于审计为什么没有执行。
     */
    fun claim(
        job: AutomationJob,
        confirmed: Boolean = false,
        now: Long = System.currentTimeMillis(),
        energy: EnergyState = EnergyGovernor.current(),
        checkIncident: Boolean = true
    ): AutomationTicket {
        val normalized = register(job, now)
        val admission = admit(normalized, confirmed, now, energy, checkIncident)
        val runId = synchronized(lock) {
            seq++
            "auto-$now-$seq"
        }
        if (!admission.allowed) {
            val run = AutomationRun(
                runId = runId,
                jobId = normalized.id,
                name = normalized.name,
                source = normalized.source,
                status = AutomationRunStatus.SKIPPED,
                attempts = 0,
                startedAt = now,
                endedAt = now,
                summary = admission.reason.take(300),
                verified = false,
                energyCost = 0,
                admissionReason = admission.reason
            )
            synchronized(lock) {
                skipped++
                recordLocked(run)
            }
            com.shadow.allthings.diagnostics.TraceLog.add(
                "automation",
                "$runId 跳过 ${normalized.name}：${admission.reason.take(100)}"
            )
            return AutomationTicket(runId, normalized, admission, now, admitted = false, skippedRun = run)
        }
        synchronized(lock) {
            active++
            openTickets.add(runId)
        }
        return AutomationTicket(runId, normalized, admission, now, admitted = true)
    }

    /** 结束一次已领取的运行，写入账本并返回完整运行记录；重复结束是幂等的。 */
    fun finish(
        ticket: AutomationTicket,
        ok: Boolean,
        detail: String,
        now: Long = System.currentTimeMillis(),
        attempts: Int = 1
    ): AutomationRun {
        if (!ticket.admitted) {
            return ticket.skippedRun ?: AutomationRun(
                runId = ticket.runId,
                jobId = ticket.job.id,
                name = ticket.job.name,
                source = ticket.job.source,
                status = AutomationRunStatus.SKIPPED,
                attempts = 0,
                startedAt = ticket.startedAt,
                endedAt = now,
                summary = ticket.admission.reason,
                verified = false,
                energyCost = 0,
                admissionReason = ticket.admission.reason
            )
        }
        val run: AutomationRun
        synchronized(lock) {
            if (!openTickets.remove(ticket.runId)) {
                return runs.lastOrNull { it.runId == ticket.runId } ?: AutomationRun(
                    runId = ticket.runId,
                    jobId = ticket.job.id,
                    name = ticket.job.name,
                    source = ticket.job.source,
                    status = if (ok) AutomationRunStatus.SUCCEEDED else AutomationRunStatus.FAILED,
                    attempts = attempts.coerceAtLeast(1),
                    startedAt = ticket.startedAt,
                    endedAt = now,
                    summary = detail.take(300),
                    verified = ok,
                    energyCost = ticket.job.energyCost,
                    admissionReason = ticket.admission.reason
                )
            }
            active = (active - 1).coerceAtLeast(0)
            if (ok) {
                succeeded++
                consecutiveFailures = 0
            } else {
                failed++
                consecutiveFailures++
            }
            totalEnergyCost += ticket.job.energyCost.coerceAtLeast(0)
            run = AutomationRun(
                runId = ticket.runId,
                jobId = ticket.job.id,
                name = ticket.job.name,
                source = ticket.job.source,
                status = if (ok) AutomationRunStatus.SUCCEEDED else AutomationRunStatus.FAILED,
                attempts = attempts.coerceIn(1, MAX_ATTEMPTS),
                startedAt = ticket.startedAt,
                endedAt = now,
                summary = detail.take(300),
                verified = ok,
                energyCost = ticket.job.energyCost,
                admissionReason = ticket.admission.reason
            )
            recordLocked(run)
        }
        com.shadow.allthings.diagnostics.TraceLog.add(
            "automation",
            "${run.runId} ${run.name} ${run.status.name} attempts=${run.attempts}"
        )
        return run
    }

    /** 同步便捷执行：过门禁 → 按重试上限执行 → 记入运行账本。 */
    fun run(
        job: AutomationJob,
        confirmed: Boolean = false,
        now: Long = System.currentTimeMillis(),
        energy: EnergyState = EnergyGovernor.current(),
        executor: () -> String
    ): AutomationRun {
        val normalized = register(job, now)
        val ticket = claim(normalized, confirmed, now, energy)
        if (!ticket.admitted) return ticket.skippedRun!!
        var attempts = 0
        var ok = false
        var last = ""
        val maxAttempts = normalized.maxAttempts.coerceIn(1, MAX_ATTEMPTS)
        while (attempts < maxAttempts && !ok) {
            attempts++
            val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationRuntime") { executor() }
            last = result.getOrElse { "执行异常：${it.message ?: it.javaClass.simpleName}" }
            ok = result.isSuccess && isSuccessOutput(last)
        }
        return finish(ticket, ok, last, now, attempts)
    }

    fun runs(limit: Int = 20): List<AutomationRun> = synchronized(lock) {
        runs.toList().takeLast(limit.coerceAtLeast(1))
    }

    fun lastRun(): AutomationRun? = synchronized(lock) { lastRun }

    fun stats(): AutomationRuntimeStats = synchronized(lock) {
        AutomationRuntimeStats(
            state = state,
            pauseReason = pauseReason,
            jobs = jobs.size,
            active = active,
            runs = runs.size,
            succeeded = succeeded,
            failed = failed,
            skipped = skipped,
            consecutiveFailures = consecutiveFailures,
            totalEnergyCost = totalEnergyCost,
            lastRunId = lastRunId
        )
    }

    fun summary(): String = stats().summary()

    fun resetForTest() {
        synchronized(lock) {
            jobs.clear()
            runs.clear()
            openTickets.clear()
            state = AutomationRuntimeState.RUNNING
            pauseReason = ""
            active = 0
            seq = 0L
            succeeded = 0
            failed = 0
            skipped = 0
            consecutiveFailures = 0
            totalEnergyCost = 0
            lastRunId = ""
            lastRun = null
        }
    }

    private fun normalize(job: AutomationJob, now: Long): AutomationJob = job.copy(
        id = job.id.trim().ifEmpty { "job:${job.source}:${job.name.take(24)}" },
        name = job.name.ifBlank { job.id },
        maxAttempts = job.maxAttempts.coerceIn(1, MAX_ATTEMPTS),
        energyCost = job.energyCost.coerceAtLeast(0),
        timeoutMs = job.timeoutMs.coerceAtLeast(1_000L),
        registeredAt = if (job.registeredAt > 0L) job.registeredAt else now
    )

    private fun energyModeOf(energy: EnergyState): EnergyMode = EnergyGovernor.evaluate(energy).mode

    private fun isSuccessOutput(output: String): Boolean {
        val t = output.trim()
        if (t.isEmpty()) return false
        if (t.startsWith("❌")) return false
        if (t.startsWith("ok=false", ignoreCase = true)) return false
        if (t.startsWith("执行异常")) return false
        return true
    }

    private fun recordLocked(run: AutomationRun) {
        runs.addLast(run)
        while (runs.size > MAX_RUNS) runs.removeFirst()
        lastRun = run
        lastRunId = run.runId
    }
}
