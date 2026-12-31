package com.shadow.allthings.omni

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

enum class JournalRunStatus(val label: String) {
    RUNNING("运行中"),
    WAITING_INPUT("等待输入"),
    COMPLETED("已完成"),
    FAILED("失败"),
    CANCELLED("已取消"),
    ROLLED_BACK("已回滚")
}

enum class JournalStepStatus(val label: String) {
    PENDING("待执行"),
    RUNNING("执行中"),
    WAITING_INPUT("等待输入"),
    DONE("完成"),
    FAILED("失败"),
    UNVERIFIED("未验证"),
    SKIPPED("跳过"),
    ROLLED_BACK("已回滚")
}

data class JournalStep(
    val index: Int,
    val nodeId: String = "",
    val title: String = "",
    val status: JournalStepStatus,
    val attempt: Int = 1,
    val observation: String = "",
    val verification: VerificationOutcome = VerificationOutcome.UNVERIFIED,
    val accepted: Boolean = false,
    val error: String = "",
    val startedAt: Long = 0L,
    val endedAt: Long = 0L,
    val rollback: RollbackResult? = null
)

data class RunJournalRecord(
    val runId: String,
    val goal: String,
    val source: String = "local",
    val contract: GoalContract? = null,
    val status: JournalRunStatus = JournalRunStatus.RUNNING,
    val steps: List<JournalStep> = emptyList(),
    val createdAt: Long,
    val updatedAt: Long,
    val accepted: Boolean = false,
    val acceptanceSummary: String = "",
    val error: String = "",
    val inputRequest: String? = null,
    /** 动作链步骤正文（JSON）：进程被杀重启后据此从断点步骤继续执行。 */
    val payload: String = ""
) {
    /** 只有“已完成且通过验收”的运行才允许进入可复用缓存。 */
    val cacheEligible: Boolean
        get() = accepted && status == JournalRunStatus.COMPLETED

    fun render(): String = buildString {
        append(runId).append(" [").append(status.label).append("] ").append(goal.take(60))
        if (accepted) append("｜已验收：").append(acceptanceSummary.take(80))
        if (steps.isNotEmpty()) append("｜步骤 ").append(steps.size)
        if (error.isNotBlank()) append("｜错误：").append(error.take(100))
    }
}

/**
 * v5.1 阶段 2：持久化运行日志（事件历史 + 步骤回执 + 验收态缓存）。
 *
 * 所有长任务、DAG、工作流与对话回合共享同一份运行账本：
 * · 步骤可回放、失败可补偿、崩溃后可读回检查点；
 * · 只有 accepted && COMPLETED 的记录才允许进入可复用缓存；
 * · 可绑定磁盘文件，重启后恢复最近记录。
 */
object DurableRunJournal {

    const val MAX_RECORDS = 200
    private const val STORAGE_HEADER = "shadow-run-journal-v1"
    /**
     * 步骤回执节流：对标 OpenClaw「Never block ingestion on enrichment」。
     * 逐步轨迹回执是旁路观测，不该每步都在锁内全量重写 JSON 阻塞执行线程；
     * 状态变更（开始/完成/暂停/取消）仍强制立即落盘，保证关键检查点不丢。
     */
    const val PERSIST_EVERY = 4
    private val lock = Any()
    private val records = LinkedHashMap<String, RunJournalRecord>()
    private val seq = AtomicLong(0)
    private var storageFile: File? = null
    private var dirty = 0

    fun attachStorage(file: File) {
        synchronized(lock) {
            storageFile = file
            dirty = 0
            runCatching {
                if (!file.isFile) return@runCatching
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                val loaded = LinkedHashMap<String, RunJournalRecord>()
                for (i in 0 until arr.length()) {
                    val rec = recordFromJson(arr.optJSONObject(i) ?: continue)
                    if (rec != null) loaded[rec.runId] = rec
                }
                if (loaded.isNotEmpty()) {
                    records.clear()
                    records.putAll(loaded)
                }
            }
        }
    }

    fun detachStorageForTest() {
        synchronized(lock) { storageFile = null }
    }

    fun resetForTest() {
        synchronized(lock) {
            records.clear()
            seq.set(0)
            storageFile = null
            dirty = 0
        }
    }

    fun nextRunId(now: Long = System.currentTimeMillis()): String =
        "run-$now-${seq.incrementAndGet()}"

    fun start(
        goal: String,
        contract: GoalContract? = null,
        source: String = "local",
        now: Long = System.currentTimeMillis(),
        runId: String = nextRunId(now),
        payload: String = ""
    ): RunJournalRecord {
        val record = RunJournalRecord(
            runId = runId,
            goal = goal.trim().ifBlank { "未命名运行" },
            source = source,
            contract = contract,
            createdAt = now,
            updatedAt = now,
            payload = payload
        )
        synchronized(lock) {
            records[runId] = record
            trimLocked()
            persistLocked(force = true)
        }
        com.shadow.allthings.diagnostics.TraceLog.add(
            "journal",
            "$runId 开始 source=$source goal=${record.goal.take(80)}"
        )
        return record
    }

    fun recordStep(runId: String, step: JournalStep, now: Long = System.currentTimeMillis()): RunJournalRecord? {
        synchronized(lock) {
            val old = records[runId] ?: return null
            val merged = old.steps.filterNot { it.index == step.index } + step
            val updated = old.copy(
                steps = merged.sortedBy { it.index },
                updatedAt = now
            )
            records[runId] = updated
            trimLocked()
            persistLocked()
            return updated
        }
    }

    fun updateStatus(
        runId: String,
        status: JournalRunStatus,
        accepted: Boolean = false,
        acceptanceSummary: String = "",
        error: String = "",
        inputRequest: String? = null,
        now: Long = System.currentTimeMillis()
    ): RunJournalRecord? {
        synchronized(lock) {
            val old = records[runId] ?: return null
            val safeAccepted = accepted && status == JournalRunStatus.COMPLETED
            val updated = old.copy(
                status = status,
                accepted = safeAccepted,
                acceptanceSummary = if (safeAccepted) acceptanceSummary else "",
                error = error,
                inputRequest = inputRequest,
                updatedAt = now
            )
            records[runId] = updated
            persistLocked(force = true)
            return updated
        }
    }

    /** 运行完成但尚未验收时，补做验收；未完成或失败的运行不能补验收。 */
    fun markAccepted(
        runId: String,
        summary: String,
        now: Long = System.currentTimeMillis()
    ): RunJournalRecord? {
        synchronized(lock) {
            val old = records[runId] ?: return null
            if (old.status != JournalRunStatus.COMPLETED) return null
            val updated = old.copy(
                accepted = true,
                acceptanceSummary = summary,
                updatedAt = now
            )
            records[runId] = updated
            persistLocked(force = true)
            return updated
        }
    }

    fun waitForInput(
        runId: String,
        question: String,
        now: Long = System.currentTimeMillis()
    ): RunJournalRecord? = updateStatus(
        runId = runId,
        status = JournalRunStatus.WAITING_INPUT,
        inputRequest = question,
        now = now
    )

    fun resumeWithInput(
        runId: String,
        answer: String,
        now: Long = System.currentTimeMillis()
    ): RunJournalRecord? {
        synchronized(lock) {
            val old = records[runId] ?: return null
            if (old.status != JournalRunStatus.WAITING_INPUT) return null
            val updated = old.copy(
                status = JournalRunStatus.RUNNING,
                inputRequest = null,
                updatedAt = now
            )
            records[runId] = updated
            persistLocked(force = true)
            com.shadow.allthings.diagnostics.TraceLog.add(
                "journal",
                "$runId 收到人工输入：${answer.take(80)}"
            )
            return updated
        }
    }

    fun cancel(
        runId: String,
        reason: String = "用户取消",
        now: Long = System.currentTimeMillis()
    ): RunJournalRecord? {
        synchronized(lock) {
            val old = records[runId] ?: return null
            if (old.status == JournalRunStatus.COMPLETED) return old
            val updated = old.copy(
                status = JournalRunStatus.CANCELLED,
                accepted = false,
                acceptanceSummary = "",
                error = reason,
                inputRequest = null,
                updatedAt = now
            )
            records[runId] = updated
            persistLocked(force = true)
            return updated
        }
    }

    fun get(runId: String): RunJournalRecord? = synchronized(lock) { records[runId] }

    fun snapshot(): List<RunJournalRecord> = synchronized(lock) { records.values.toList() }

    fun active(): List<RunJournalRecord> = synchronized(lock) {
        records.values.filter {
            it.status == JournalRunStatus.RUNNING || it.status == JournalRunStatus.WAITING_INPUT
        }
    }

    fun cacheEligible(runId: String): Boolean =
        synchronized(lock) { records[runId]?.cacheEligible == true }

    /** 已完成且验收通过的步骤下标：断点续跑时直接跳过这些步骤。 */
    fun resumeIndexes(runId: String): Set<Int> = synchronized(lock) {
        records[runId]?.steps?.filter { it.status == JournalStepStatus.DONE && it.accepted }
            ?.map { it.index }?.toSet() ?: emptySet()
    }

    /** 返回可用于续跑的已完成步骤（只认通过验收的完成步骤）。 */
    fun completedSteps(runId: String): List<JournalStep> =
        synchronized(lock) {
            records[runId]?.steps?.filter {
                it.status == JournalStepStatus.DONE && it.accepted
            } ?: emptyList()
        }

    fun summary(): String = synchronized(lock) {
        val all = records.values.toList()
        val done = all.count { it.status == JournalRunStatus.COMPLETED }
        val active = all.count {
            it.status == JournalRunStatus.RUNNING || it.status == JournalRunStatus.WAITING_INPUT
        }
        val accepted = all.count { it.accepted }
        "运行日志 ${all.size} 条｜进行中 $active｜完成 $done｜已验收 $accepted｜最近回执 ${all.lastOrNull()?.runId ?: "无"}"
    }

    fun formatReceipt(runId: String): String {
        val rec = get(runId) ?: return "未找到运行回执：$runId"
        return buildString {
            append("运行回执 ").append(rec.runId).append("｜").append(rec.status.label)
            append("｜已验收=").append(if (rec.accepted) "是" else "否")
            append("｜目标=").append(rec.goal.take(80))
            rec.steps.forEach { s ->
                append("\n· #").append(s.index).append(' ').append(s.title.ifBlank { s.nodeId })
                    .append(" [").append(s.status.label).append("/").append(s.verification.label)
                    .append("] ").append(s.observation.take(80))
            }
        }
    }

    /** MCP Tasks 扩展的状态映射：working / input_required / completed / failed / cancelled。 */
    fun mcpTaskStatus(runId: String): String? {
        val rec = get(runId) ?: return null
        return when (rec.status) {
            JournalRunStatus.RUNNING -> "working"
            JournalRunStatus.WAITING_INPUT -> "input_required"
            JournalRunStatus.COMPLETED -> "completed"
            JournalRunStatus.FAILED, JournalRunStatus.ROLLED_BACK -> "failed"
            JournalRunStatus.CANCELLED -> "cancelled"
        }
    }

    fun mcpTaskJson(runId: String): JSONObject? {
        val rec = get(runId) ?: return null
        val steps = JSONArray()
        rec.steps.sortedBy { it.index }.forEach { s ->
            steps.put(JSONObject()
                .put("index", s.index)
                .put("title", s.title.ifBlank { s.nodeId })
                .put("status", s.status.name.lowercase())
                .put("verification", s.verification.name.lowercase())
                .put("accepted", s.accepted)
            )
        }
        return JSONObject()
            .put("taskId", rec.runId)
            .put("status", mcpTaskStatus(rec.runId) ?: "failed")
            .put("goal", rec.goal)
            .put("accepted", rec.accepted)
            .put("acceptanceSummary", rec.acceptanceSummary)
            .put("error", rec.error)
            .put("inputRequest", rec.inputRequest ?: JSONObject.NULL)
            .put("steps", steps)
    }

    @Synchronized
    private fun trimLocked() {
        while (records.size > MAX_RECORDS) {
            val first = records.keys.firstOrNull() ?: break
            records.remove(first)
        }
    }

    private fun persistLocked(force: Boolean = false) {
        val file = storageFile ?: return
        if (!force && ++dirty < PERSIST_EVERY) return
        dirty = 0
        runCatching {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            records.values.forEach { arr.put(recordToJson(it)) }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun recordToJson(r: RunJournalRecord): JSONObject {
        val o = JSONObject()
        o.put("runId", r.runId)
        o.put("goal", r.goal)
        o.put("source", r.source)
        o.put("status", r.status.name)
        o.put("createdAt", r.createdAt)
        o.put("updatedAt", r.updatedAt)
        o.put("accepted", r.accepted)
        o.put("acceptanceSummary", r.acceptanceSummary)
        o.put("error", r.error)
        if (r.payload.isNotEmpty()) o.put("payload", r.payload)
        if (r.inputRequest != null) o.put("inputRequest", r.inputRequest)
        r.contract?.let { c ->
            o.put("contract", JSONObject()
                .put("id", c.id)
                .put("goal", c.goal)
                .put("constraints", JSONArray(c.constraints))
                .put("assumptions", JSONArray(c.assumptions))
                .put("successCriteria", JSONArray(c.successCriteria))
                .put("forbiddenActions", JSONArray(c.forbiddenActions))
                .put("privacyMode", c.privacyMode.name)
                .put("maxSteps", c.maxSteps)
                .put("maxMillis", c.maxMillis)
                .put("maxEnergyCost", c.maxEnergyCost)
            )
        }
        val steps = JSONArray()
        r.steps.forEach { s ->
            val so = JSONObject()
                .put("index", s.index)
                .put("nodeId", s.nodeId)
                .put("title", s.title)
                .put("status", s.status.name)
                .put("attempt", s.attempt)
                .put("observation", s.observation)
                .put("verification", s.verification.name)
                .put("accepted", s.accepted)
                .put("error", s.error)
                .put("startedAt", s.startedAt)
                .put("endedAt", s.endedAt)
            s.rollback?.let { rb ->
                so.put("rollback", JSONObject()
                    .put("attempted", rb.attempted)
                    .put("success", rb.success)
                    .put("detail", rb.detail)
                )
            }
            steps.put(so)
        }
        o.put("steps", steps)
        return o
    }

    private fun recordFromJson(o: JSONObject): RunJournalRecord? {
        val runId = o.optString("runId").trim()
        if (runId.isEmpty()) return null
        val status = runCatching { JournalRunStatus.valueOf(o.optString("status")) }
            .getOrDefault(JournalRunStatus.RUNNING)
        val contract = o.optJSONObject("contract")?.let { c ->
            GoalContract(
                id = c.optString("id"),
                goal = c.optString("goal"),
                constraints = c.optJSONArray("constraints").toStringList(),
                assumptions = c.optJSONArray("assumptions").toStringList(),
                successCriteria = c.optJSONArray("successCriteria").toStringList(),
                forbiddenActions = c.optJSONArray("forbiddenActions").toStringList(),
                privacyMode = runCatching { PrivacyMode.valueOf(c.optString("privacyMode")) }
                    .getOrDefault(PrivacyMode.NORMAL),
                maxSteps = c.optInt("maxSteps", 12),
                maxMillis = c.optLong("maxMillis", 60_000L),
                maxEnergyCost = c.optInt("maxEnergyCost", 100)
            )
        }
        val steps = ArrayList<JournalStep>()
        val arr = o.optJSONArray("steps")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val so = arr.optJSONObject(i) ?: continue
                val rbObj = so.optJSONObject("rollback")
                steps.add(
                    JournalStep(
                        index = so.optInt("index", i),
                        nodeId = so.optString("nodeId"),
                        title = so.optString("title"),
                        status = runCatching { JournalStepStatus.valueOf(so.optString("status")) }
                            .getOrDefault(JournalStepStatus.PENDING),
                        attempt = so.optInt("attempt", 1),
                        observation = so.optString("observation"),
                        verification = runCatching { VerificationOutcome.valueOf(so.optString("verification")) }
                            .getOrDefault(VerificationOutcome.UNVERIFIED),
                        accepted = so.optBoolean("accepted", false),
                        error = so.optString("error"),
                        startedAt = so.optLong("startedAt", 0L),
                        endedAt = so.optLong("endedAt", 0L),
                        rollback = rbObj?.let {
                            RollbackResult(
                                attempted = it.optBoolean("attempted", false),
                                success = it.optBoolean("success", false),
                                detail = it.optString("detail")
                            )
                        }
                    )
                )
            }
        }
        return RunJournalRecord(
            runId = runId,
            goal = o.optString("goal"),
            source = o.optString("source", "local"),
            contract = contract,
            status = status,
            steps = steps.sortedBy { it.index },
            createdAt = o.optLong("createdAt", 0L),
            updatedAt = o.optLong("updatedAt", 0L),
            accepted = o.optBoolean("accepted", false),
            acceptanceSummary = o.optString("acceptanceSummary"),
            error = o.optString("error"),
            inputRequest = if (o.has("inputRequest")) o.optString("inputRequest") else null,
            payload = o.optString("payload")
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val list = ArrayList<String>()
        for (i in 0 until length()) list.add(optString(i))
        return list
    }
}
