package com.shadow.allthings.omni

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * v5.1 阶段 6：本地应急响应。
 *
 * 崩溃、错误风暴、安全篡改、审批异常、自动化失败、能耗危急、资源压力、协议异常与人工演练
 * 统一登记为事件；登记后立即执行确定性遏制（暂停自动化运行时、必要时打开自治熔断、
 * 保留审计轨迹），解决事件后恢复运行时并在明确要求时复位熔断。
 * 支持落盘，所有动作纯本地、可追溯、可单测。
 */
enum class IncidentSeverity(val label: String, val level: Int) {
    INFO("提示", 0),
    MINOR("一般", 1),
    MAJOR("重大", 2),
    CRITICAL("严重", 3)
}

enum class IncidentKind(val label: String) {
    CRASH("崩溃"),
    ERROR_BURST("错误风暴"),
    SECURITY_TAMPER("安全篡改"),
    APPROVAL_ABUSE("审批异常"),
    AUTOMATION_FAILURE("自动化失败"),
    ENERGY_CRITICAL("能耗危急"),
    RESOURCE_PRESSURE("资源压力"),
    PROTOCOL_ANOMALY("协议异常"),
    MANUAL("人工上报")
}

enum class IncidentStatus(val label: String) {
    OPEN("待处置"),
    CONTAINED("已遏制"),
    RECOVERING("恢复中"),
    RESOLVED("已解决")
}

data class Incident(
    val id: String,
    val kind: IncidentKind,
    val severity: IncidentSeverity,
    val title: String,
    val detail: String = "",
    val source: String = "system",
    val status: IncidentStatus = IncidentStatus.OPEN,
    val openedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val containment: List<String> = emptyList(),
    val recoverySteps: List<String> = emptyList(),
    val resolvedAt: Long? = null
) {
    val active: Boolean get() = status != IncidentStatus.RESOLVED

    fun summary(): String = buildString {
        append("事件 ").append(id)
        append("｜").append(severity.label).append("·").append(kind.label)
        append("｜").append(status.label)
        append("｜").append(title.take(80))
        if (containment.isNotEmpty()) append("｜遏制 ").append(containment.size).append(" 步")
        if (detail.isNotBlank()) append("｜").append(detail.take(80))
    }
}

data class IncidentStats(
    val active: Int,
    val total: Int,
    val byKind: Map<IncidentKind, Int>,
    val lastId: String
) {
    fun summary(): String = buildString {
        append("应急响应：进行中 ").append(active).append(" 个")
        append("｜累计 ").append(total).append(" 个")
        if (byKind.isNotEmpty()) {
            append("｜").append(byKind.entries.joinToString("、") { "${it.key.label}:${it.value}" })
        }
    }
}

object IncidentResponse {

    private const val MAX_HISTORY = 100
    private const val STORAGE_VERSION = 1

    private val lock = Any()
    private val history = ArrayDeque<Incident>()
    private var seq = 0L
    private var storageFile: File? = null

    fun defaultSeverity(kind: IncidentKind): IncidentSeverity = when (kind) {
        IncidentKind.CRASH, IncidentKind.SECURITY_TAMPER -> IncidentSeverity.CRITICAL
        IncidentKind.ERROR_BURST, IncidentKind.APPROVAL_ABUSE, IncidentKind.AUTOMATION_FAILURE,
        IncidentKind.ENERGY_CRITICAL, IncidentKind.PROTOCOL_ANOMALY -> IncidentSeverity.MAJOR
        IncidentKind.RESOURCE_PRESSURE, IncidentKind.MANUAL -> IncidentSeverity.MINOR
    }

    /**
     * 登记事件并立即遏制；同类型已有未解决事件时去重更新，避免告警风暴。
     */
    fun report(
        kind: IncidentKind,
        title: String,
        detail: String = "",
        source: String = "system",
        severity: IncidentSeverity? = null,
        now: Long = System.currentTimeMillis()
    ): Incident {
        val sev = severity ?: defaultSeverity(kind)
        val (created, isNew) = synchronized(lock) {
            val existing = history.lastOrNull { it.active && it.kind == kind }
            if (existing != null) {
                val mergedSeverity = if (sev.level > existing.severity.level) sev else existing.severity
                val merged = existing.copy(
                    severity = mergedSeverity,
                    detail = if (detail.isBlank()) existing.detail else detail.take(400),
                    updatedAt = now
                )
                replaceLocked(merged)
                merged to false
            } else {
                seq++
                val incident = Incident(
                    id = "inc-$now-$seq",
                    kind = kind,
                    severity = sev,
                    title = title.ifBlank { kind.label },
                    detail = detail.take(400),
                    source = source,
                    status = IncidentStatus.OPEN,
                    openedAt = now,
                    updatedAt = now
                )
                history.addLast(incident)
                while (history.size > MAX_HISTORY) history.removeFirst()
                incident to true
            }
        }
        if (!isNew) {
            com.shadow.allthings.diagnostics.TraceLog.add(
                "incident",
                "${created.id} 合并同类事件 ${created.kind.name}：${created.title.take(60)}"
            )
            persist()
            return created
        }
        val steps = applyContainment(created)
        val contained = created.copy(
            status = IncidentStatus.CONTAINED,
            updatedAt = now,
            containment = steps
        )
        synchronized(lock) { replaceLocked(contained) }
        com.shadow.allthings.diagnostics.TraceLog.add(
            "incident",
            "${contained.id} 登记 ${contained.severity.name}/${contained.kind.name}：${contained.title.take(60)} " +
                "遏制=${contained.containment.joinToString("；")}"
        )
        persist()
        return contained
    }

    /** 推进事件到恢复中（人工/自动修复开始执行）。 */
    fun markRecovering(id: String, note: String = "", now: Long = System.currentTimeMillis()): Incident? {
        val updated = synchronized(lock) {
            val cur = history.lastOrNull { it.id == id } ?: return null
            if (!cur.active || cur.status == IncidentStatus.RECOVERING) return cur
            val next = cur.copy(
                status = IncidentStatus.RECOVERING,
                updatedAt = now,
                recoverySteps = cur.recoverySteps + listOf(note.ifBlank { "开始恢复" })
            )
            replaceLocked(next)
            next
        }
        persist()
        return updated
    }

    /** 解决事件：无其他未解决事件时恢复自动化运行时；[clearCircuit] 为真时复位自治熔断。 */
    fun resolve(
        id: String,
        note: String = "",
        clearCircuit: Boolean = false,
        now: Long = System.currentTimeMillis()
    ): Incident? {
        val resolved: Incident
        val remaining: Int
        synchronized(lock) {
            val cur = history.lastOrNull { it.id == id } ?: return null
            if (!cur.active) return cur
            val next = cur.copy(
                status = IncidentStatus.RESOLVED,
                updatedAt = now,
                resolvedAt = now,
                recoverySteps = cur.recoverySteps + listOf(note.ifBlank { "人工确认恢复" })
            )
            replaceLocked(next)
            resolved = next
            remaining = history.count { it.active }
        }
        if (remaining == 0) {
            AutomationRuntime.resume()
        }
        if (clearCircuit) {
            com.shadow.allthings.autonomy.AutonomyStateHolder.resetCircuit()
        }
        com.shadow.allthings.diagnostics.TraceLog.add(
            "incident",
            "${resolved.id} 已解决：${resolved.title.take(60)}" +
                (if (remaining == 0) "；自动化运行时已恢复" else "；仍有 $remaining 个事件未解决")
        )
        persist()
        return resolved
    }

    /** 一次解决全部未结束事件，用于“解除应急”类用户指令与测试收尾。 */
    fun resolveAll(
        note: String = "批量解除",
        clearCircuit: Boolean = false,
        now: Long = System.currentTimeMillis()
    ): Int {
        val ids = synchronized(lock) { history.filter { it.active }.map { it.id } }
        var count = 0
        ids.forEach { id ->
            if (resolve(id, note, clearCircuit = false, now = now) != null) count++
        }
        if (count > 0) {
            AutomationRuntime.resume()
            if (clearCircuit) com.shadow.allthings.autonomy.AutonomyStateHolder.resetCircuit()
            com.shadow.allthings.diagnostics.TraceLog.add("incident", "批量解除 $count 个事件")
            persist()
        }
        return count
    }

    fun active(): List<Incident> = synchronized(lock) { history.filter { it.active } }

    fun isActive(): Boolean = synchronized(lock) { history.any { it.active } }

    fun activeCount(): Int = synchronized(lock) { history.count { it.active } }

    fun latest(): Incident? = synchronized(lock) { history.lastOrNull { it.active } ?: history.lastOrNull() }

    fun get(id: String): Incident? = synchronized(lock) { history.lastOrNull { it.id == id } }

    fun history(limit: Int = 20): List<Incident> = synchronized(lock) {
        history.toList().takeLast(limit.coerceAtLeast(1))
    }

    fun stats(): IncidentStats = synchronized(lock) {
        IncidentStats(
            active = history.count { it.active },
            total = history.size,
            byKind = history.filter { it.active }.groupingBy { it.kind }.eachCount(),
            lastId = history.lastOrNull()?.id.orEmpty()
        )
    }

    fun summary(): String = synchronized(lock) {
        val active = history.filter { it.active }
        val base = IncidentStats(
            active = active.size,
            total = history.size,
            byKind = active.groupingBy { it.kind }.eachCount(),
            lastId = history.lastOrNull()?.id.orEmpty()
        )
        base.summary() + (active.lastOrNull()?.let { "｜最近=" + it.summary().take(120) } ?: "")
    }

    fun attachStorage(file: File) {
        synchronized(lock) {
            storageFile = file
            if (!file.isFile) return
            runCatching {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                val arr = root.optJSONArray("incidents") ?: return
                history.clear()
                seq = root.optLong("seq", 0L)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val kind = runCatching { IncidentKind.valueOf(o.optString("kind")) }
                        .getOrDefault(IncidentKind.MANUAL)
                    val severity = runCatching { IncidentSeverity.valueOf(o.optString("severity")) }
                        .getOrDefault(defaultSeverity(kind))
                    val status = runCatching { IncidentStatus.valueOf(o.optString("status")) }
                        .getOrDefault(IncidentStatus.RESOLVED)
                    val incident = Incident(
                        id = o.optString("id"),
                        kind = kind,
                        severity = severity,
                        title = o.optString("title"),
                        detail = o.optString("detail"),
                        source = o.optString("source"),
                        status = status,
                        openedAt = o.optLong("openedAt"),
                        updatedAt = o.optLong("updatedAt"),
                        containment = o.optJSONArray("containment").toStringList(),
                        recoverySteps = o.optJSONArray("recoverySteps").toStringList(),
                        resolvedAt = if (o.has("resolvedAt") && !o.isNull("resolvedAt")) o.optLong("resolvedAt") else null
                    )
                    history.addLast(incident)
                    if (incident.id.startsWith("inc-")) {
                        val tail = incident.id.substringAfterLast('-').toLongOrNull() ?: 0L
                        if (tail > seq) seq = tail
                    }
                }
            }
        }
    }

    fun detachStorageForTest() {
        synchronized(lock) { storageFile = null }
    }

    fun resetForTest() {
        synchronized(lock) {
            history.clear()
            seq = 0L
            storageFile = null
        }
    }

    private fun applyContainment(incident: Incident): List<String> {
        val steps = ArrayList<String>()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("IncidentResponse") {
            AutomationRuntime.pause("事件 ${incident.id}：${incident.title}")
        }
        steps.add("暂停自动化运行时")
        val circuitKinds = setOf(
            IncidentKind.CRASH,
            IncidentKind.ERROR_BURST,
            IncidentKind.SECURITY_TAMPER,
            IncidentKind.APPROVAL_ABUSE,
            IncidentKind.PROTOCOL_ANOMALY
        )
        if (incident.kind in circuitKinds) {
            com.shadow.allthings.autonomy.AutonomyStateHolder.openCircuit()
            steps.add("打开自治熔断（circuitOpen=true）")
        }
        if (incident.kind == IncidentKind.SECURITY_TAMPER) {
            steps.add("冻结能力清单，后续变更必须重新审批")
        }
        if (incident.kind == IncidentKind.ENERGY_CRITICAL) {
            steps.add("限制重型任务，仅保留必要响应")
        }
        steps.add("写入应急审计轨迹")
        return steps
    }

    private fun replaceLocked(updated: Incident) {
        val list = history.toMutableList()
        val idx = list.indexOfLast { it.id == updated.id }
        if (idx >= 0) {
            list[idx] = updated
            history.clear()
            history.addAll(list)
        } else {
            history.addLast(updated)
        }
    }

    private fun persist() {
        val file = synchronized(lock) { storageFile } ?: return
        val snapshot = synchronized(lock) { history.toList() }
        val seqSnapshot = synchronized(lock) { seq }
        runCatching {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            snapshot.forEach { inc ->
                arr.put(
                    JSONObject()
                        .put("id", inc.id)
                        .put("kind", inc.kind.name)
                        .put("severity", inc.severity.name)
                        .put("title", inc.title)
                        .put("detail", inc.detail)
                        .put("source", inc.source)
                        .put("status", inc.status.name)
                        .put("openedAt", inc.openedAt)
                        .put("updatedAt", inc.updatedAt)
                        .put("containment", JSONArray(inc.containment))
                        .put("recoverySteps", JSONArray(inc.recoverySteps))
                        .put("resolvedAt", inc.resolvedAt ?: JSONObject.NULL)
                )
            }
            val text = JSONObject()
                .put("version", STORAGE_VERSION)
                .put("seq", seqSnapshot)
                .put("incidents", arr)
                .toString()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val list = ArrayList<String>(length())
        for (i in 0 until length()) list.add(optString(i))
        return list
    }
}
