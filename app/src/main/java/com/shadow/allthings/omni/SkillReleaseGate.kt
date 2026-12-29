package com.shadow.allthings.omni

import com.shadow.allthings.security.SkillScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** 技能评测用例：关键用例失败直接阻断发布；weight 用于加权评分。 */
data class SkillEvalCase(
    val id: String,
    val input: String,
    val expected: String = "",
    val weight: Double = 1.0,
    val critical: Boolean = false
)

data class SkillEvalCaseResult(
    val caseId: String,
    val passed: Boolean,
    val detail: String = "",
    val elapsedMs: Long = 0L,
    val critical: Boolean = false,
    val weight: Double = 1.0
) {
    fun summary(): String =
        "${if (passed) "通过" else "失败"} $caseId" + (if (critical) "（关键）" else "") +
            (if (detail.isBlank()) "" else "：${detail.take(80)}")
}

data class SkillEvalReport(
    val skillId: String,
    val runId: String,
    val results: List<SkillEvalCaseResult>,
    val at: Long,
    val durationMs: Long = 0L
) {
    val total: Int get() = results.size
    val passed: Int get() = results.count { it.passed }
    val failed: Int get() = results.count { !it.passed }
    val criticalFailed: Int get() = results.count { !it.passed && it.critical }
    val weightTotal: Double get() = results.sumOf { it.weight.coerceAtLeast(0.0) }
    val weightPassed: Double get() = results.filter { it.passed }.sumOf { it.weight.coerceAtLeast(0.0) }
    val score: Double get() = if (weightTotal <= 0.0) 0.0 else weightPassed / weightTotal
    val passRate: Double get() = if (total == 0) 0.0 else passed.toDouble() / total
    val passedCaseIds: List<String> get() = results.filter { it.passed }.map { it.caseId }
    val failedCaseIds: List<String> get() = results.filter { !it.passed }.map { it.caseId }

    /** 非回归基线：基线通过而候选失败的用例。 */
    fun regressionsAgainst(baseline: SkillEvalReport): List<String> {
        val now = passedCaseIds.toSet()
        return baseline.passedCaseIds.filter { it !in now }
    }

    fun summary(): String = buildString {
        append("技能评测 ").append(skillId)
        append("｜通过 ").append(passed).append("/").append(total)
        append("｜评分 ").append(String.format(java.util.Locale.US, "%.2f", score))
        if (criticalFailed > 0) append("｜关键失败 ").append(criticalFailed)
        if (failedCaseIds.isNotEmpty()) append("｜失败=").append(failedCaseIds.joinToString(","))
    }
}

enum class GateVerdict(val label: String) {
    RELEASE("放行"),
    HOLD("暂缓"),
    REJECT("拒绝")
}

data class GateOptions(
    val minPassRate: Double = 0.9,
    val maxScoreDrop: Double = 0.02,
    val firstReleaseCanRelease: Boolean = false,
    val recordBaselineOnRelease: Boolean = true,
    /** v5.1 永恒强制门禁：开启后必须已记录“全量单测+十万金标+0模型铁律+数据零减少”全绿证据。 */
    val requireEternalGate: Boolean = false
)

data class ReleaseDecision(
    val skillId: String,
    val verdict: GateVerdict,
    val reasons: List<String>,
    val regressions: List<String>,
    val contractStatus: String,
    val contractValid: Boolean,
    val safetyRisk: String,
    val candidateScore: Double,
    val baselineScore: Double?,
    val at: Long
) {
    fun summary(): String = buildString {
        append("发布门[").append(verdict.label).append("] ").append(skillId)
        append("｜契约=").append(contractStatus).append(if (contractValid) "(有效)" else "(无效)")
        append("｜安全=").append(safetyRisk)
        append("｜评分 ").append(String.format(java.util.Locale.US, "%.2f", candidateScore))
        baselineScore?.let { append(" vs 基线 ").append(String.format(java.util.Locale.US, "%.2f", it)) }
        if (regressions.isNotEmpty()) append("｜回退 ").append(regressions.joinToString(","))
        if (reasons.isNotEmpty()) append("｜").append(reasons.joinToString("；"))
    }
}

data class GateStats(
    val baselines: Int,
    val decisions: Int,
    val releases: Int,
    val holds: Int,
    val rejects: Int
) {
    fun summary(): String =
        "技能发布门：基线 $baselines 份｜决策 $decisions 次（放行 $releases / 暂缓 $holds / 拒绝 $rejects）"
}

/**
 * 确定性技能评测器：逐用例执行并记录权重、关键标记与耗时，不猜测、不补分。
 */
object SkillEvaluator {

    private val seq = AtomicLong(0)

    fun newRunId(skillId: String, now: Long): String =
        "eval-$skillId-$now-${seq.incrementAndGet()}"

    fun evaluateWithResults(
        skillId: String,
        cases: List<SkillEvalCase>,
        now: Long = System.currentTimeMillis(),
        runId: String = newRunId(skillId, now),
        runner: (SkillEvalCase) -> SkillEvalCaseResult
    ): SkillEvalReport {
        val started = System.nanoTime()
        val results = ArrayList<SkillEvalCaseResult>(cases.size)
        cases.forEach { c ->
            val startedCase = System.nanoTime()
            val r = runCatching { runner(c) }.getOrElse { e ->
                SkillEvalCaseResult(c.id, false, "评测异常：${e.message.orEmpty()}")
            }
            results.add(
                r.copy(
                    caseId = c.id,
                    critical = c.critical,
                    weight = if (c.weight > 0.0) c.weight else 1.0,
                    elapsedMs = if (r.elapsedMs > 0L) r.elapsedMs else (System.nanoTime() - startedCase) / 1_000_000
                )
            )
        }
        val duration = (System.nanoTime() - started) / 1_000_000
        return SkillEvalReport(
            skillId = skillId,
            runId = runId,
            results = results,
            at = now,
            durationMs = duration
        )
    }

    fun evaluate(
        skillId: String,
        cases: List<SkillEvalCase>,
        now: Long = System.currentTimeMillis(),
        runId: String = newRunId(skillId, now),
        runner: (SkillEvalCase) -> Boolean
    ): SkillEvalReport = evaluateWithResults(skillId, cases, now, runId) { c ->
        val ok = runner(c)
        SkillEvalCaseResult(c.id, ok, if (ok) "符合预期" else "与预期不符")
    }
}

/**
 * v5.1 阶段 5：技能非回归发布门。
 *
 * 发布前必须同时满足：契约有效且已准入/生效、安全扫描不阻断、评测通过率达阈值、
 * 关键用例全通过、相对基线无任何用例回退且评分回退不超过容忍值。
 * 首次发布无基线时默认暂缓，除非显式允许首发放行。
 */
object SkillReleaseGate {

    private const val MAX_HISTORY = 200

    private val lock = Any()
    private val baselines = LinkedHashMap<String, SkillEvalReport>()
    private val history = ArrayDeque<ReleaseDecision>()
    private var storageFile: File? = null

    fun resetForTest() {
        synchronized(lock) {
            baselines.clear()
            history.clear()
            storageFile = null
        }
    }

    fun detachStorageForTest() {
        synchronized(lock) { storageFile = null }
    }

    fun attachStorage(file: File) {
        synchronized(lock) {
            storageFile = file
            if (!file.isFile) return
            runCatching {
                val obj = JSONObject(file.readText(Charsets.UTF_8))
                baselines.clear()
                obj.optJSONArray("baselines")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val b = decodeReport(arr.optJSONObject(i) ?: continue) ?: continue
                        baselines[b.skillId] = b
                    }
                }
                history.clear()
                obj.optJSONArray("decisions")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val d = decodeDecision(arr.optJSONObject(i) ?: continue) ?: continue
                        history.addLast(d)
                    }
                }
            }
        }
    }

    fun recordBaseline(skillId: String, report: SkillEvalReport) {
        if (skillId.isBlank()) return
        synchronized(lock) {
            baselines[skillId] = report.copy(skillId = skillId)
            persistLocked()
        }
    }

    fun baselineOf(skillId: String): SkillEvalReport? = synchronized(lock) { baselines[skillId] }

    fun allBaselines(): List<SkillEvalReport> = synchronized(lock) { baselines.values.toList() }

    fun history(): List<ReleaseDecision> = synchronized(lock) { history.toList() }

    fun lastDecision(skillId: String): ReleaseDecision? = synchronized(lock) {
        history.lastOrNull { it.skillId == skillId }
    }

    fun decide(
        candidate: SkillEvalReport,
        contract: SkillContract? = SkillContracts.get(candidate.skillId),
        baseline: SkillEvalReport? = baselineOf(candidate.skillId),
        options: GateOptions = GateOptions(),
        safetyText: String = contract?.canonicalText().orEmpty(),
        now: Long = System.currentTimeMillis()
    ): ReleaseDecision {
        val rejects = ArrayList<String>()
        val holds = ArrayList<String>()
        val warnings = ArrayList<String>()
        val scan = SkillScanner.scan(safetyText)
        val safetyRisk = when (scan.risk) {
            SkillScanner.Risk.BLOCK -> "BLOCK"
            SkillScanner.Risk.WARN -> "WARN"
            else -> "SAFE"
        }
        var contractValid = false
        val contractStatus = contract?.status?.label ?: "缺失"
        if (contract == null) {
            rejects.add("缺少技能契约，禁止发布")
        } else {
            val v = SkillContracts.validate(contract, checkSignature = true)
            contractValid = v.valid
            if (!v.valid) rejects.add("契约校验失败：${v.errors.take(2).joinToString("；")}")
            if (contract.status == SkillContractStatus.BLOCKED) rejects.add("契约已被阻断")
            if (contract.status == SkillContractStatus.DEGRADED) {
                rejects.add("契约已降级：${contract.degradeReason.take(80)}")
            }
            if (contract.status == SkillContractStatus.DRAFT) holds.add("契约尚未准入")
        }
        if (scan.risk == SkillScanner.Risk.BLOCK) {
            rejects.add("安全扫描阻断：${scan.hits.joinToString("、")}")
        } else if (scan.risk == SkillScanner.Risk.WARN) {
            warnings.add("安全扫描提示：${scan.hits.joinToString("、")}")
            if (baseline == null && (contract == null || contract.risk.weight >= CapabilityRisk.HIGH.weight)) {
                holds.add("安全扫描有提示且缺少基线")
            }
        }
        if (candidate.total == 0) rejects.add("评测用例为空，无法判定")
        if (candidate.total > 0 && candidate.passRate + 1e-9 < options.minPassRate) {
            rejects.add(
                "通过率 ${String.format(java.util.Locale.US, "%.2f", candidate.passRate)} 低于阈值 " +
                    String.format(java.util.Locale.US, "%.2f", options.minPassRate)
            )
        }
        if (candidate.criticalFailed > 0) {
            rejects.add("关键用例失败：${candidate.results.filter { !it.passed && it.critical }.joinToString(",") { it.caseId }}")
        }
        val regressions = if (baseline != null) candidate.regressionsAgainst(baseline) else emptyList()
        if (baseline != null) {
            if (regressions.isNotEmpty()) rejects.add("非回归失败：${regressions.joinToString(",")}")
            if (candidate.score + 1e-9 < baseline.score - options.maxScoreDrop) {
                rejects.add(
                    "评分回退超过容忍值：" +
                        String.format(java.util.Locale.US, "%.2f", baseline.score) + " → " +
                        String.format(java.util.Locale.US, "%.2f", candidate.score)
                )
            } else if (candidate.score + 1e-9 < baseline.score) {
                warnings.add("评分小幅下降但在容忍范围内")
            }
        } else if (candidate.total > 0) {
            if (!options.firstReleaseCanRelease) holds.add("首次发布缺少基线，需人工确认")
        }
        if (options.requireEternalGate) {
            val evidence = EternalRegressionGate.latest()
            if (evidence == null) {
                rejects.add("永恒回归门禁未通过：缺少全量单测/十万金标/0模型铁律/数据零减少/四同步铁律证据")
            } else if (!evidence.allPassed) {
                rejects.add("永恒回归门禁未通过：${evidence.summary()}")
            }
        }
        val verdict = when {
            rejects.isNotEmpty() -> GateVerdict.REJECT
            holds.isNotEmpty() -> GateVerdict.HOLD
            else -> GateVerdict.RELEASE
        }
        val decision = ReleaseDecision(
            skillId = candidate.skillId,
            verdict = verdict,
            reasons = (rejects + holds + warnings).distinct(),
            regressions = regressions,
            contractStatus = contractStatus,
            contractValid = contractValid,
            safetyRisk = safetyRisk,
            candidateScore = candidate.score,
            baselineScore = baseline?.score,
            at = now
        )
        synchronized(lock) {
            history.addLast(decision)
            while (history.size > MAX_HISTORY) history.removeFirst()
            if (verdict == GateVerdict.RELEASE && options.recordBaselineOnRelease) {
                baselines[candidate.skillId] = candidate
            }
            persistLocked()
        }
        return decision
    }

    /**
     * v5.1 技能上线强制入口：先过永恒回归门禁，再走原有契约/安全/非回归发布门。
     * 任何一次出包或新技能上线都必须走此入口。
     */
    fun decideWithEternalGate(
        candidate: SkillEvalReport,
        contract: SkillContract? = SkillContracts.get(candidate.skillId),
        baseline: SkillEvalReport? = baselineOf(candidate.skillId),
        options: GateOptions = GateOptions(),
        safetyText: String = contract?.canonicalText().orEmpty(),
        now: Long = System.currentTimeMillis()
    ): ReleaseDecision = decide(
        candidate = candidate,
        contract = contract,
        baseline = baseline,
        options = options.copy(requireEternalGate = true),
        safetyText = safetyText,
        now = now
    )

    /** 一步完成：放行前必须先过评测，再进非回归发布门。 */
    fun runAndDecide(
        skillId: String,
        cases: List<SkillEvalCase>,
        contract: SkillContract? = SkillContracts.get(skillId),
        options: GateOptions = GateOptions(),
        safetyText: String = contract?.canonicalText().orEmpty(),
        now: Long = System.currentTimeMillis(),
        runner: (SkillEvalCase) -> Boolean
    ): ReleaseDecision {
        val report = SkillEvaluator.evaluate(skillId, cases, now, runner = runner)
        return decide(report, contract, baselineOf(skillId), options, safetyText, now)
    }

    fun stats(): GateStats = synchronized(lock) {
        GateStats(
            baselines = baselines.size,
            decisions = history.size,
            releases = history.count { it.verdict == GateVerdict.RELEASE },
            holds = history.count { it.verdict == GateVerdict.HOLD },
            rejects = history.count { it.verdict == GateVerdict.REJECT }
        )
    }

    fun summary(): String = stats().summary()

    // ------------------------------------------------------------------ 持久化

    private fun persistLocked() {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val obj = JSONObject()
            obj.put("format", "shadow-skill-release-gate-v1")
            obj.put("baselines", JSONArray().apply { baselines.values.forEach { put(encodeReport(it)) } })
            obj.put("decisions", JSONArray().apply { history.toList().takeLast(100).forEach { put(encodeDecision(it)) } })
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(obj.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(obj.toString())
                tmp.delete()
            }
        }
    }

    private fun encodeReport(r: SkillEvalReport): JSONObject = JSONObject().apply {
        put("skillId", r.skillId)
        put("runId", r.runId)
        put("at", r.at)
        put("durationMs", r.durationMs)
        put("results", JSONArray().apply {
            r.results.forEach { c ->
                put(JSONObject().apply {
                    put("caseId", c.caseId)
                    put("passed", c.passed)
                    put("detail", c.detail)
                    put("elapsedMs", c.elapsedMs)
                    put("critical", c.critical)
                    put("weight", c.weight)
                })
            }
        })
    }

    private fun decodeReport(o: JSONObject): SkillEvalReport? {
        val skillId = o.optString("skillId").trim()
        if (skillId.isBlank()) return null
        val results = ArrayList<SkillEvalCaseResult>()
        o.optJSONArray("results")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                results.add(
                    SkillEvalCaseResult(
                        caseId = c.optString("caseId"),
                        passed = c.optBoolean("passed"),
                        detail = c.optString("detail"),
                        elapsedMs = c.optLong("elapsedMs"),
                        critical = c.optBoolean("critical"),
                        weight = c.optDouble("weight", 1.0).takeIf { it > 0.0 } ?: 1.0
                    )
                )
            }
        }
        return SkillEvalReport(
            skillId = skillId,
            runId = o.optString("runId"),
            results = results,
            at = o.optLong("at"),
            durationMs = o.optLong("durationMs")
        )
    }

    private fun encodeDecision(d: ReleaseDecision): JSONObject = JSONObject().apply {
        put("skillId", d.skillId)
        put("verdict", d.verdict.name)
        put("reasons", JSONArray().apply { d.reasons.forEach { put(it) } })
        put("regressions", JSONArray().apply { d.regressions.forEach { put(it) } })
        put("contractStatus", d.contractStatus)
        put("contractValid", d.contractValid)
        put("safetyRisk", d.safetyRisk)
        put("candidateScore", d.candidateScore)
        if (d.baselineScore != null) put("baselineScore", d.baselineScore) else put("baselineScore", JSONObject.NULL)
        put("at", d.at)
    }

    private fun decodeDecision(o: JSONObject): ReleaseDecision? {
        val skillId = o.optString("skillId").trim()
        if (skillId.isBlank()) return null
        fun list(key: String): List<String> {
            val arr = o.optJSONArray(key) ?: return emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) out.add(arr.optString(i))
            return out
        }
        return ReleaseDecision(
            skillId = skillId,
            verdict = runCatching { GateVerdict.valueOf(o.optString("verdict")) }.getOrDefault(GateVerdict.HOLD),
            reasons = list("reasons"),
            regressions = list("regressions"),
            contractStatus = o.optString("contractStatus"),
            contractValid = o.optBoolean("contractValid"),
            safetyRisk = o.optString("safetyRisk", "SAFE"),
            candidateScore = o.optDouble("candidateScore", 0.0),
            baselineScore = if (o.isNull("baselineScore")) null else o.optDouble("baselineScore"),
            at = o.optLong("at")
        )
    }
}
