package com.shadow.allthings.core

import java.util.concurrent.CopyOnWriteArrayList

/**
 * v5.2 大型游戏同款启动加载网关：0% → 100% 严格单线程排队。
 *
 * 每一阶段都有独立预算与超时上限；某阶段超时或抛错只降级不中断，
 * 绝不因为一次索引预热失败就把用户挡在启动页。安全模式下跳过重型预热。
 */
enum class LoadingStage(
    val label: String,
    val startPercent: Int,
    val endPercent: Int,
    val timeoutMs: Long,
    val skippableInSafeMode: Boolean = false
) {
    MIGRATE("版本迁移与旧缓存清理（保留加密记忆）", 0, 4, 8_000),
    VERIFY("校验只读镜像与专属大脑权重哈希", 4, 10, 20_000),
    MOUNT("挂载 1.22GB 只读知识镜像", 10, 35, 30_000),
    PREWARM("预热 FTS5 / BM25 检索索引", 35, 60, 45_000, skippableInSafeMode = true),
    NATIVE("原生推理内核 1 token 探测", 60, 78, 40_000, skippableInSafeMode = true),
    POOLS("线程池与对象池预热", 78, 90, 8_000, skippableInSafeMode = true),
    SHADERS("OpenGL ES 3.2 着色器编译", 90, 97, 15_000),
    FIRST_FRAME("首帧渲染并进入影子意识主页", 97, 100, 10_000)
}

data class LoadingSnapshot(
    val percent: Int,
    val stage: LoadingStage,
    val detail: String,
    val elapsedMs: Long,
    val stageElapsedMs: Long,
    val degraded: List<String>,
    val ready: Boolean,
    val timedOut: Boolean,
    val safeMode: Boolean
) {
    fun summary(): String = buildString {
        append("启动网关 ").append(percent).append("%｜").append(stage.label)
        if (detail.isNotBlank()) append("（").append(detail).append("）")
        if (safeMode) append("｜安全模式")
        if (timedOut) append("｜存在超时降级")
        if (degraded.isNotEmpty()) append("｜降级 ").append(degraded.size).append(" 项")
        append("｜耗时 ").append(elapsedMs).append("ms")
    }
}

fun interface LoadingListener {
    fun onChanged(snapshot: LoadingSnapshot)
}

object LoadingGate {

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<LoadingListener>()

    private var startedAt = 0L
    private var stageStartedAt = 0L
    private var begun = false
    private var percent = 0
    private var stage = LoadingStage.MIGRATE
    private var detail = ""
    private var ready = false
    private var safeMode = false
    private var timedOut = false
    private val degraded = ArrayList<String>()

    fun addListener(listener: LoadingListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: LoadingListener) {
        listeners.remove(listener)
    }

    /** 安全模式由 [CrashShield] 判定：60 秒内二次崩溃即跳过重型预热，先让用户进得来。 */
    fun begin(now: Long = System.currentTimeMillis(), safeMode: Boolean = false) {
        synchronized(lock) {
            startedAt = now
            stageStartedAt = now
            begun = true
            percent = 0
            stage = LoadingStage.MIGRATE
            detail = ""
            ready = false
            this.safeMode = safeMode
            timedOut = false
            degraded.clear()
        }
        emit()
    }

    fun enter(next: LoadingStage, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            stage = next
            stageStartedAt = now
            percent = percent.coerceAtLeast(next.startPercent)
        }
        emit()
    }

    fun complete(next: LoadingStage, note: String = "") {
        synchronized(lock) {
            stage = next
            detail = note
            percent = next.endPercent
            if (next == LoadingStage.FIRST_FRAME) ready = true
        }
        emit()
    }

    /** 阶段失败 / 超时：记录原因后照常推进，不阻塞启动。 */
    fun degrade(
        next: LoadingStage,
        reason: String,
        isTimeout: Boolean = false
    ) {
        synchronized(lock) {
            stage = next
            detail = reason
            percent = next.endPercent
            degraded.add("${next.label}：$reason")
            if (isTimeout) timedOut = true
            if (next == LoadingStage.FIRST_FRAME) ready = true
        }
        emit()
    }

    /** 本阶段是否因安全模式而跳过重型步骤。 */
    fun shouldSkip(next: LoadingStage): Boolean = synchronized(lock) {
        safeMode && next.skippableInSafeMode
    }

    /** 当前阶段是否已超时（调用方据此决定降级而不是死等）。 */
    fun expired(now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        begun && now - stageStartedAt > stage.timeoutMs
    }

    fun snapshot(now: Long = System.currentTimeMillis()): LoadingSnapshot = synchronized(lock) {
        LoadingSnapshot(
            percent = percent,
            stage = stage,
            detail = detail,
            elapsedMs = if (!begun) 0L else (now - startedAt).coerceAtLeast(0L),
            stageElapsedMs = if (!begun) 0L else (now - stageStartedAt).coerceAtLeast(0L),
            degraded = degraded.toList(),
            ready = ready,
            timedOut = timedOut,
            safeMode = safeMode
        )
    }

    fun isReady(): Boolean = synchronized(lock) { ready }

    fun resetForTest() {
        synchronized(lock) {
            startedAt = 0L
            stageStartedAt = 0L
            begun = false
            percent = 0
            stage = LoadingStage.MIGRATE
            detail = ""
            ready = false
            safeMode = false
            timedOut = false
            degraded.clear()
        }
        listeners.clear()
    }

    private fun emit() {
        if (listeners.isEmpty()) return
        val snap = snapshot()
        listeners.forEach { listener ->
            runCatching { listener.onChanged(snap) }
        }
    }
}
