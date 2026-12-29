package com.shadow.allthings.core

import java.util.concurrent.CompletableFuture
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

/**
 * v5.2 游戏级运行时内核：十条专用硬件车道，合计 16 个工作线程。
 *
 * 设计铁律：
 *  · 主线程只画 16.6ms 一帧的界面，任何检索 / 推理 / 沙箱 / 跨应用操作都不许占主线程；
 *  · 每条车道有独立线程数与有界队列，队列满即背压丢弃低优先级任务，绝不无限堆积吃光运存；
 *  · 车道内按优先级 + 到达顺序出队，反射 / 语音这类硬实时任务永远先跑。
 */
enum class ComputeLane(
    val threads: Int,
    val queueCapacity: Int,
    val threadPriority: Int,
    val label: String
) {
    /** ① 原生大脑流式解码：独占单线程，避免多路解码互相抢 KV cache。 */
    BRAIN(1, 8, Thread.NORM_PRIORITY + 1, "大脑解码"),
    /** ② 1.22GB 镜像 SQLite FTS5/BM25 检索与磁盘 IO。 */
    IO_SEARCH(2, 64, Thread.NORM_PRIORITY, "检索与 IO"),
    /** ③ 118 学科科学计算（CAS / QuickJS）。 */
    COMPUTE(2, 32, Thread.NORM_PRIORITY, "科学与脚本"),
    /** ④⑤⑥ 行业卡 / 职业卡 / 9,581 技能沙箱实跑。 */
    SANDBOX(2, 32, Thread.NORM_PRIORITY, "技能沙箱"),
    /** ⑦⑫ 89 项手机操控、通知监听、定时工作流。 */
    AUTOMATION(1, 64, Thread.NORM_PRIORITY, "自动化执行"),
    /** ⑧ 30ms 视觉反射快通道。 */
    REFLEX(1, 8, Thread.MAX_PRIORITY, "视觉反射"),
    /** ⑨ 截屏版面分析 OCR。 */
    OCR(1, 8, Thread.NORM_PRIORITY, "版面 OCR"),
    /** ⑩ 全双工语音识别与韵律播报。 */
    AUDIO(1, 16, Thread.MAX_PRIORITY, "语音声学"),
    /** ⑪ 全网搜索路由与浏览器会话。 */
    NET(4, 128, Thread.NORM_PRIORITY, "网络会话"),
    /** 三级记忆清理、版本维护这类可以慢慢来的活。 */
    SYSTEM(1, 64, Thread.MIN_PRIORITY, "后台维护");

    companion object {
        /** 十六线程总量：1+2+2+2+1+1+1+1+4+1。 */
        val totalThreads: Int get() = entries.sumOf { it.threads }
    }
}

/** 任务优先级：只影响同一条车道内的出队次序，不跨车道抢占。 */
enum class JobPriority(val weight: Int, val label: String) {
    LOW(0, "低"),
    NORMAL(1, "普通"),
    HIGH(2, "高")
}

/** 渲染档位：常开但按场景分档，反射态直接让出 GPU。 */
enum class RenderMode(val targetFps: Int, val label: String) {
    IDLE(30, "待机 30fps"),
    ACTIVE(60, "交互 60fps"),
    REFLEX(0, "反射态（3D 休眠）");

    val rendersFrame: Boolean get() = targetFps > 0
}

data class LaneSnapshot(
    val lane: ComputeLane,
    val threads: Int,
    val queued: Int,
    val capacity: Int,
    val completed: Long,
    val failures: Long,
    val dropped: Long
) {
    fun summary(): String =
        "${lane.label}：排队 $queued/$capacity｜完成 $completed｜失败 $failures｜背压丢弃 $dropped"
}

data class FrameSnapshot(
    val mode: RenderMode,
    val samples: Int,
    val p50Ms: Double,
    val p95Ms: Double,
    val jankRate: Double,
    val jankFrames: Long,
    val totalFrames: Long
) {
    val budgetMs: Double get() = if (mode.targetFps <= 0) 0.0 else 1000.0 / mode.targetFps

    fun summary(): String = buildString {
        append("帧预算 ").append(mode.label)
        if (mode.rendersFrame) append("（预算 ").append(String.format("%.1f", budgetMs)).append("ms）")
        append("｜p50 ").append(String.format("%.1f", p50Ms)).append("ms")
        append("｜p95 ").append(String.format("%.1f", p95Ms)).append("ms")
        append("｜掉帧 ").append(String.format("%.2f", jankRate * 100)).append("%")
        append("｜采样 ").append(samples)
    }
}

/**
 * 帧预算监视器：滚动记录最近 [capacity] 帧，算 p50/p95 与掉帧率。
 * 纯计算，不摸 Choreographer，方便主机单测。
 */
class FrameBudgetMonitor(private val capacity: Int = 120) {

    private val samples = LongArray(capacity.coerceAtLeast(8))
    private val lock = Any()
    private var count = 0
    private var cursor = 0
    private val jankFrames = AtomicLong(0)
    private val totalFrames = AtomicLong(0)

    @Volatile
    var mode: RenderMode = RenderMode.IDLE
        private set

    fun setMode(next: RenderMode) {
        mode = next
    }

    fun record(frameTimeMs: Long) {
        val spent = frameTimeMs.coerceAtLeast(0L)
        synchronized(lock) {
            samples[cursor] = spent
            cursor = (cursor + 1) % samples.size
            if (count < samples.size) count++
        }
        totalFrames.incrementAndGet()
        if (mode.rendersFrame && spent > 1000.0 / mode.targetFps) jankFrames.incrementAndGet()
    }

    fun snapshot(): FrameSnapshot {
        val copy: LongArray
        synchronized(lock) {
            copy = samples.copyOf(count)
        }
        copy.sort()
        val p50 = percentile(copy, 0.5)
        val p95 = percentile(copy, 0.95)
        val jank = jankFrames.get()
        val total = totalFrames.get()
        return FrameSnapshot(
            mode = mode,
            samples = copy.size,
            p50Ms = p50,
            p95Ms = p95,
            jankRate = if (total == 0L) 0.0 else jank.toDouble() / total,
            jankFrames = jank,
            totalFrames = total
        )
    }

    fun reset() {
        synchronized(lock) {
            samples.fill(0L)
            count = 0
            cursor = 0
        }
        jankFrames.set(0)
        totalFrames.set(0)
        mode = RenderMode.IDLE
    }

    private fun percentile(sorted: LongArray, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx].toDouble()
    }
}

/** Chaquopy 单实例互斥结果：超时时 timedOut=true，value 为 null。 */
data class PythonLease<T>(
    val timedOut: Boolean,
    val value: T?,
    val waitedMs: Long
)

/** 单条车道的执行器：有界队列 + 优先级出队 + 背压丢弃统计。 */
class Lane internal constructor(private val spec: ComputeLane) {

    private val permits = Semaphore(spec.queueCapacity, true)
    private val sequence = AtomicLong(0)
    private val threadIndex = AtomicInteger(0)

    @Volatile
    private var lastError: String? = null

    private val completed = AtomicLong(0)
    private val failures = AtomicLong(0)
    private val dropped = AtomicLong(0)

    private val factory = ThreadFactory { runnable ->
        Thread(runnable, "shadow-${spec.name.lowercase()}-${threadIndex.incrementAndGet()}").apply {
            isDaemon = true
            priority = spec.threadPriority
        }
    }

    private val order = Comparator<Runnable> { a, b ->
        val left = a as? Envelope
        val right = b as? Envelope
        when {
            left == null || right == null -> 0
            left.priority.weight != right.priority.weight -> right.priority.weight - left.priority.weight
            else -> left.seq.compareTo(right.seq)
        }
    }

    private val pool = ThreadPoolExecutor(
        spec.threads,
        spec.threads,
        30L,
        TimeUnit.SECONDS,
        PriorityBlockingQueue(16, order),
        factory,
        ThreadPoolExecutor.AbortPolicy()
    ).apply {
        allowCoreThreadTimeOut(true)
    }

    private inner class Envelope(
        val priority: JobPriority,
        val seq: Long,
        val body: () -> Unit
    ) : Runnable {
        override fun run() {
            try {
                body()
                completed.incrementAndGet()
            } catch (t: Throwable) {
                failures.incrementAndGet()
                lastError = "${t.javaClass.simpleName}: ${t.message}"
            } finally {
                permits.release()
            }
        }
    }

    /**
     * 提交任务。[queueTimeoutMs] 为等待队列空位的上限，超时即丢弃并返回 false（背压）。
     */
    fun submit(priority: JobPriority, queueTimeoutMs: Long, task: () -> Unit): Boolean {
        val acquired = if (queueTimeoutMs <= 0L) {
            permits.tryAcquire()
        } else {
            try {
                permits.tryAcquire(queueTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
        if (!acquired) {
            dropped.incrementAndGet()
            return false
        }
        return try {
            pool.execute(Envelope(priority, sequence.incrementAndGet(), task))
            true
        } catch (e: RejectedExecutionException) {
            permits.release()
            dropped.incrementAndGet()
            false
        }
    }

    fun stats(): LaneSnapshot = LaneSnapshot(
        lane = spec,
        threads = spec.threads,
        queued = spec.queueCapacity - permits.availablePermits(),
        capacity = spec.queueCapacity,
        completed = completed.get(),
        failures = failures.get(),
        dropped = dropped.get()
    )

    fun lastError(): String? = lastError

    fun shutdown() {
        pool.shutdownNow()
    }
}

/**
 * 全局运行时内核入口：车道池 + 帧预算 + Chaquopy 互斥锁。
 * 只依赖 java.util.concurrent，主机单测可裸跑。
 */
object RuntimeCore {

    private val lanes: Map<ComputeLane, Lane> by lazy {
        ComputeLane.entries.associateWith { Lane(it) }
    }

    /** 帧预算监视器：IDLE 30fps / ACTIVE 60fps / REFLEX 休眠。 */
    val frames = FrameBudgetMonitor()

    private val chaquopyLock = ReentrantLock(true)
    private val chaquopyWaits = AtomicLong(0)
    private val chaquopyTimeouts = AtomicLong(0)
    private val chaquopyRuns = AtomicLong(0)

    fun lane(spec: ComputeLane): Lane = lanes.getValue(spec)

    fun submit(
        lane: ComputeLane,
        priority: JobPriority = JobPriority.NORMAL,
        queueTimeoutMs: Long = 0L,
        task: () -> Unit
    ): Boolean = lane(lane).submit(priority, queueTimeoutMs, task)

    /** 提交并等结果；队列满或超时返回 null（绝不阻塞调用线程超过 [waitMs]）。 */
    fun <T> runAwait(
        lane: ComputeLane,
        priority: JobPriority = JobPriority.NORMAL,
        queueTimeoutMs: Long = 0L,
        waitMs: Long = 15_000L,
        task: () -> T
    ): T? {
        val future = CompletableFuture<T>()
        val accepted = submit(lane, priority, queueTimeoutMs) {
            try {
                future.complete(task())
            } catch (t: Throwable) {
                future.completeExceptionally(t)
            }
        }
        if (!accepted) return null
        return try {
            future.get(waitMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Chaquopy 解释器是进程内单实例且持有 GIL：多路并发只会互相拖死。
     * 这里用公平锁显式串行化，超时即放弃，绝不让 Python 长任务堵住 QuickJS / CAS 车道。
     */
    fun <T> withChaquopy(timeoutMs: Long = 20_000L, block: () -> T): PythonLease<T> {
        val startedAt = System.currentTimeMillis()
        val acquired = try {
            chaquopyLock.tryLock(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!acquired) {
            chaquopyTimeouts.incrementAndGet()
            return PythonLease(true, null, System.currentTimeMillis() - startedAt)
        }
        chaquopyWaits.incrementAndGet()
        return try {
            chaquopyRuns.incrementAndGet()
            PythonLease(false, block(), System.currentTimeMillis() - startedAt)
        } finally {
            chaquopyLock.unlock()
        }
    }

    fun setRenderMode(mode: RenderMode) {
        frames.setMode(mode)
    }

    fun renderMode(): RenderMode = frames.mode

    fun laneSnapshots(): List<LaneSnapshot> = ComputeLane.entries.map { lane(it).stats() }

    fun summary(): String = buildString {
        append("运行时内核：").append(ComputeLane.entries.size).append(" 条车道 / ")
        append(ComputeLane.totalThreads).append(" 线程")
        append("｜Chaquopy 串行 ").append(chaquopyRuns.get()).append(" 次")
        append("（排队超时 ").append(chaquopyTimeouts.get()).append("）")
        append("｜").append(frames.snapshot().summary())
    }

    fun resetForTest() {
        frames.reset()
        chaquopyWaits.set(0)
        chaquopyTimeouts.set(0)
        chaquopyRuns.set(0)
    }
}
