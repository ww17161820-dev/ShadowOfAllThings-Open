package com.shadow.allthings.data

import android.content.ContentValues

/** 离线排队任务 + 定时任务。断网时入队，联网后静默执行。 */
class TaskRepository(private val db: ShadowDb) {

    fun enqueue(kind: String, payload: String, networkRequired: Boolean, earliestAt: Long = 0L): Long =
        db.insert("tasks", ContentValues().apply {
            put("kind", kind)
            put("payload", payload)
            put("status", TaskEntry.STATUS_PENDING)
            put("network_required", if (networkRequired) 1 else 0)
            put("earliest_at", earliestAt)
            put("created_at", System.currentTimeMillis())
            put("result", "")
        })

    fun due(now: Long, online: Boolean, limit: Int = 20): List<TaskEntry> {
        val where = if (online) "" else " AND network_required=0"
        return db.rows(
            "SELECT * FROM tasks WHERE status='${TaskEntry.STATUS_PENDING}' AND earliest_at<=?$where " +
                "ORDER BY created_at ASC LIMIT $limit",
            arrayOf(now.toString())
        ).map { it.toModel() }
    }

    fun all(limit: Int = 100): List<TaskEntry> =
        db.rows("SELECT * FROM tasks ORDER BY created_at DESC LIMIT $limit").map { it.toModel() }

    /**
     * 2.0.5：单向状态流转。
     * DONE / FAILED 是终态，禁止被幂等重放、乱序回调或事件风暴再改回 RUNNING / PENDING，
     * 否则同一个任务会被重复执行、统计口径也会被来回覆盖。
     */
    fun mark(id: Long, status: String, result: String = "") {
        if (status == TaskEntry.STATUS_RUNNING || status == TaskEntry.STATUS_PENDING) {
            db.exec(
                "UPDATE tasks SET status=?, result=? WHERE id=? AND status NOT IN (?,?)",
                arrayOf(status, result.take(500), id, TaskEntry.STATUS_DONE, TaskEntry.STATUS_FAILED)
            )
            return
        }
        db.exec("UPDATE tasks SET status=?, result=? WHERE id=?", arrayOf(status, result.take(500), id))
    }

    fun pendingCount(): Int = db.count("tasks", "status=?", arrayOf(TaskEntry.STATUS_PENDING))

    fun clearFinished() {
        db.exec("DELETE FROM tasks WHERE status IN (?,?)",
            arrayOf(TaskEntry.STATUS_DONE, TaskEntry.STATUS_FAILED))
    }

    /** 悬挂任务：长时间停留在 RUNNING（默认 30 分钟）却没有任何回执，自我体检据此清理。 */
    fun hungCount(now: Long = System.currentTimeMillis(), thresholdMs: Long = 30 * 60 * 1000): Int =
        db.count(
            "tasks",
            "status=? AND created_at < ?",
            arrayOf(TaskEntry.STATUS_RUNNING, (now - thresholdMs).toString())
        )

    /** 把悬挂任务标记为失败并留痕，避免队列被死任务永久堵住。 */
    fun failHung(now: Long = System.currentTimeMillis(), thresholdMs: Long = 30 * 60 * 1000): Int {
        val n = hungCount(now, thresholdMs)
        if (n > 0) {
            db.exec(
                "UPDATE tasks SET status=?, result=? WHERE status=? AND created_at < ?",
                arrayOf(
                    TaskEntry.STATUS_FAILED, "自我体检：悬挂任务已回收",
                    TaskEntry.STATUS_RUNNING, (now - thresholdMs).toString()
                )
            )
        }
        return n
    }

    private fun Row.toModel(): TaskEntry = TaskEntry(
        id = long("id"),
        kind = str("kind"),
        payload = str("payload"),
        status = str("status", TaskEntry.STATUS_PENDING),
        networkRequired = bool("network_required"),
        earliestAt = long("earliest_at"),
        createdAt = long("created_at"),
        result = str("result")
    )
}

/** 积木工作流：触发条件 + 多步骤流水线。 */
class WorkflowRepository(private val db: ShadowDb) {

    fun all(): List<WorkflowEntry> = db.rows("SELECT * FROM workflows ORDER BY id DESC").map { r ->
        WorkflowEntry(
            id = r.long("id"),
            name = r.str("name"),
            trigger = r.str("trigger"),
            steps = r.str("steps"),
            enabled = r.bool("enabled", true),
            lastRun = r.long("last_run")
        )
    }

    fun save(name: String, trigger: String, steps: String, enabled: Boolean = true): Long =
        db.insert("workflows", ContentValues().apply {
            put("name", name)
            put("trigger", trigger)
            put("steps", steps)
            put("enabled", if (enabled) 1 else 0)
        })

    fun setEnabled(id: Long, enabled: Boolean) {
        db.exec("UPDATE workflows SET enabled=? WHERE id=?", arrayOf(if (enabled) 1 else 0, id))
    }

    fun markRun(id: Long) {
        db.exec("UPDATE workflows SET last_run=? WHERE id=?", arrayOf(System.currentTimeMillis(), id))
    }

    fun delete(id: Long) {
        db.exec("DELETE FROM workflows WHERE id=?", arrayOf(id))
    }

    fun get(id: Long): WorkflowEntry? = all().firstOrNull { it.id == id }
}

/**
 * 对话记忆：只有通过 StoragePolicy（七大知识库/技能卡/职业卡）的实用内容才加密落盘；
 * 闲聊、新闻、天气、视频、游戏过程等一次性内容进入内存临时区，会话结束自动销毁。
 */
class ChatRepository(private val db: ShadowDb) {

    fun recent(limit: Int = 40): List<ChatMessage> {
        val persisted = db.rows("SELECT * FROM messages ORDER BY ts DESC LIMIT $limit").map { r ->
            ChatMessage(
                id = r.long("id"),
                role = r.str("role"),
                content = r.str("content"),
                ts = r.long("ts")
            )
        }
        val ephemeral = com.shadow.allthings.core.EphemeralScratchpad.recent(limit).map { e ->
            ChatMessage(id = -1, role = e.role, content = e.content, ts = e.at)
        }
        return (persisted + ephemeral).sortedBy { it.ts }.takeLast(limit)
    }

    fun append(role: String, content: String): Long {
        val persist = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TaskRepositories") {
            com.shadow.allthings.core.StoragePolicy.shouldPersist(content)
        }.getOrDefault(false)
        if (!persist) {
            com.shadow.allthings.core.EphemeralScratchpad.add(role, content)
            return -1L
        }
        return db.insert("messages", ContentValues().apply {
            put("role", role)
            put("content", content)
            put("ts", System.currentTimeMillis())
        })
    }

    /** 会话结束：销毁内存临时区，保留已入库的实用内容。 */
    fun clearSession() {
        com.shadow.allthings.core.EphemeralScratchpad.destroySession()
    }

    fun clear() {
        db.exec("DELETE FROM messages")
        com.shadow.allthings.core.EphemeralScratchpad.destroySession()
    }
}

/** 局域网/公网发现的设备。 */
class DeviceRepository(private val db: ShadowDb) {

    fun upsert(name: String, address: String, kind: String, state: String) {
        db.insert("devices", ContentValues().apply {
            put("name", name)
            put("address", address)
            put("kind", kind)
            put("state", state)
            put("last_seen", System.currentTimeMillis())
        })
    }

    fun all(): List<DeviceEntry> = db.rows("SELECT * FROM devices ORDER BY last_seen DESC").map { r ->
        DeviceEntry(
            id = r.long("id"),
            name = r.str("name"),
            address = r.str("address"),
            kind = r.str("kind"),
            state = r.str("state"),
            lastSeen = r.long("last_seen")
        )
    }

    fun remove(id: Long) = db.exec("DELETE FROM devices WHERE id=?", arrayOf(id))
}
