package com.shadow.allthings.runtime

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 具备租约（lease）、幂等（idempotency）与重试（retry）的持久任务队列模型。
 * 所有状态变更同步写 TaskRegistry 回执，UI 与诊断包可全路径追踪。
 */
object TaskQueue {

    enum class State { PENDING, LEASED, DONE, DEAD }

    data class Item(
        val id: String,
        val kind: String,
        val payload: String,
        val idempotencyKey: String,
        val state: State,
        val attempts: Int,
        val maxRetries: Int,
        val leaseUntil: Long,
        val detail: String,
        val receiptId: String,
        val createdAt: Long,
        val updatedAt: Long
    )

    private val seq = AtomicLong(0)
    private val items = LinkedHashMap<String, Item>()
    private val keyIndex = HashMap<String, String>()

    @Synchronized
    fun clearForTest() {
        items.clear()
        keyIndex.clear()
    }

    @Synchronized
    fun enqueue(
        kind: String,
        payload: String,
        idempotencyKey: String = "",
        maxRetries: Int = 2,
        now: Long = System.currentTimeMillis()
    ): String {
        if (idempotencyKey.isNotBlank()) {
            val existing = keyIndex[idempotencyKey]?.let { items[it] }
            if (existing != null) return existing.id
        }
        val id = "q-${seq.incrementAndGet()}"
        val receipt = TaskRegistry.submit("$kind：${payload.take(60)}")
        val item = Item(
            id = id,
            kind = kind,
            payload = payload,
            idempotencyKey = idempotencyKey.ifBlank { id },
            state = State.PENDING,
            attempts = 0,
            maxRetries = maxRetries.coerceAtLeast(0),
            leaseUntil = 0L,
            detail = "",
            receiptId = receipt,
            createdAt = now,
            updatedAt = now
        )
        items[id] = item
        keyIndex[item.idempotencyKey] = id
        return id
    }

    /**
     * 领取一条可执行任务：优先 PENDING；租约已过期的 LEASED 可被重新领取（防崩溃后永久卡死）。
     * 返回 null 表示当前无任务。
     */
    @Synchronized
    fun lease(now: Long = System.currentTimeMillis(), leaseMs: Long = 30_000L): Item? {
        val candidate = items.values.firstOrNull {
            it.state == State.PENDING || (it.state == State.LEASED && it.leaseUntil <= now)
        } ?: return null
        if (candidate.attempts > candidate.maxRetries) {
            val dead = candidate.copy(state = State.DEAD, detail = "重试次数用尽", updatedAt = now)
            items[candidate.id] = dead
            TaskRegistry.complete(candidate.receiptId, false, "重试次数用尽")
            return lease(now, leaseMs)
        }
        val leased = candidate.copy(
            state = State.LEASED,
            attempts = candidate.attempts + 1,
            leaseUntil = now + leaseMs,
            updatedAt = now
        )
        items[leased.id] = leased
        TaskRegistry.start(leased.receiptId)
        TaskRegistry.progress(leased.receiptId, "租约领取（第 ${leased.attempts} 次尝试）")
        return leased
    }

    /** 归还租约但不算失败（例如需要稍后重试且保留次数）。 */
    @Synchronized
    fun release(id: String, detail: String = "租约主动释放", now: Long = System.currentTimeMillis()): Item? {
        val item = items[id] ?: return null
        if (item.state != State.LEASED) return item
        val next = item.copy(state = State.PENDING, leaseUntil = 0L, detail = detail, updatedAt = now)
        items[id] = next
        TaskRegistry.progress(item.receiptId, detail)
        return next
    }

    /** 完成或失败回执：失败且未超上限则回到 PENDING 等待重试，否则 DEAD。 */
    @Synchronized
    fun complete(id: String, ok: Boolean, detail: String, now: Long = System.currentTimeMillis()): Item? {
        val item = items[id] ?: return null
        val next = when {
            ok -> item.copy(state = State.DONE, detail = detail.take(200), leaseUntil = 0L, updatedAt = now)
            item.attempts <= item.maxRetries -> item.copy(
                state = State.PENDING, detail = "失败待重试：${detail.take(160)}", leaseUntil = 0L, updatedAt = now
            )
            else -> item.copy(state = State.DEAD, detail = "重试耗尽：${detail.take(160)}", leaseUntil = 0L, updatedAt = now)
        }
        items[id] = next
        TaskRegistry.complete(item.receiptId, ok, next.detail.ifBlank { if (ok) "ok" else "failed" })
        if (!ok && next.state == State.PENDING) {
            TaskRegistry.touch(item.receiptId, "QUEUED")
        }
        return next
    }

    @Synchronized
    fun releaseExpired(now: Long = System.currentTimeMillis()): Int {
        var n = 0
        items.values.toList().forEach { item ->
            if (item.state == State.LEASED && item.leaseUntil <= now) {
                if (item.attempts > item.maxRetries) {
                    items[item.id] = item.copy(state = State.DEAD, detail = "租约过期且重试耗尽", updatedAt = now)
                    TaskRegistry.complete(item.receiptId, false, "租约过期且重试耗尽")
                } else {
                    items[item.id] = item.copy(state = State.PENDING, leaseUntil = 0L, detail = "租约过期，重新入队", updatedAt = now)
                }
                n++
            }
        }
        return n
    }

    @Synchronized
    fun get(id: String): Item? = items[id]

    @Synchronized
    fun all(): List<Item> = items.values.toList()

    @Synchronized
    fun pendingCount(): Int = items.values.count { it.state == State.PENDING || it.state == State.LEASED }

    @Synchronized
    fun findByIdempotencyKey(key: String): Item? = keyIndex[key]?.let { items[it] }
}
