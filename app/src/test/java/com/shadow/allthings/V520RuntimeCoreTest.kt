package com.shadow.allthings

import com.shadow.allthings.core.ComputeLane
import com.shadow.allthings.core.CrashShield
import com.shadow.allthings.core.JobPriority
import com.shadow.allthings.core.LoadingGate
import com.shadow.allthings.core.LoadingListener
import com.shadow.allthings.core.LoadingStage
import com.shadow.allthings.core.ObjectPools
import com.shadow.allthings.core.RenderMode
import com.shadow.allthings.core.RuntimeCore
import com.shadow.allthings.core.TemplateCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * v5.2 运行时内核（16 线程车道 / 对象池 / 启动网关 / 崩溃护盾）主机单测。
 * 全部纯 JVM，不依赖 Android 运行时。
 */
class V520RuntimeCoreTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "shadow-v520-${System.nanoTime()}").apply { mkdirs() }
        RuntimeCore.resetForTest()
        LoadingGate.resetForTest()
        CrashShield.clear()
    }

    @After
    fun tearDown() {
        LoadingGate.resetForTest()
        CrashShield.clear()
        tempDir.deleteRecursively()
    }

    @Test
    fun `十条车道合计十六线程`() {
        assertEquals(10, ComputeLane.entries.size)
        assertEquals(16, ComputeLane.totalThreads)
        assertEquals(1, ComputeLane.BRAIN.threads)
        assertEquals(4, ComputeLane.NET.threads)
        assertTrue(RuntimeCore.summary().contains("16 线程"))
    }

    @Test
    fun `车道按优先级出队`() {
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        val order = Collections.synchronizedList(ArrayList<String>())
        val done = CountDownLatch(3)

        assertTrue(RuntimeCore.submit(ComputeLane.BRAIN, JobPriority.NORMAL) {
            started.countDown()
            gate.await(5, TimeUnit.SECONDS)
        })
        assertTrue(started.await(5, TimeUnit.SECONDS))

        assertTrue(RuntimeCore.submit(ComputeLane.BRAIN, JobPriority.NORMAL) { order.add("NORMAL"); done.countDown() })
        assertTrue(RuntimeCore.submit(ComputeLane.BRAIN, JobPriority.HIGH) { order.add("HIGH"); done.countDown() })
        assertTrue(RuntimeCore.submit(ComputeLane.BRAIN, JobPriority.LOW) { order.add("LOW"); done.countDown() })

        gate.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals(listOf("HIGH", "NORMAL", "LOW"), order)
    }

    @Test
    fun `队列满触发背压而不是无限堆积`() {
        val gate = CountDownLatch(1)
        val running = CountDownLatch(1)
        assertTrue(RuntimeCore.submit(ComputeLane.BRAIN, JobPriority.HIGH) {
            running.countDown()
            gate.await(5, TimeUnit.SECONDS)
        })
        assertTrue(running.await(5, TimeUnit.SECONDS))

        repeat(ComputeLane.BRAIN.queueCapacity - 1) {
            assertTrue(RuntimeCore.submit(ComputeLane.BRAIN, JobPriority.LOW) { gate.await(5, TimeUnit.SECONDS) })
        }
        assertFalse(RuntimeCore.submit(ComputeLane.BRAIN, JobPriority.LOW) { gate.await(5, TimeUnit.SECONDS) })
        assertEquals(
            "背压丢弃必须计数",
            1L,
            RuntimeCore.lane(ComputeLane.BRAIN).stats().dropped
        )
        gate.countDown()
    }

    @Test
    fun `runAwait 同步取回结果`() {
        val value = RuntimeCore.runAwait(ComputeLane.SYSTEM) { 42 }
        assertEquals(42, value)
    }

    @Test
    fun `Chaquopy 单实例显式互斥串行`() {
        val concurrent = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val done = CountDownLatch(2)
        repeat(2) {
            Thread {
                val lease = RuntimeCore.withChaquopy(timeoutMs = 5_000L) {
                    val now = concurrent.incrementAndGet()
                    peak.set(maxOf(peak.get(), now))
                    Thread.sleep(80L)
                    concurrent.decrementAndGet()
                    "ok"
                }
                assertFalse(lease.timedOut)
                assertEquals("ok", lease.value)
                done.countDown()
            }.apply { isDaemon = true }.start()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals("两个 Python 任务绝不允许并行进入解释器", 1, peak.get())
    }

    @Test
    fun `Chaquopy 排队超时放弃`() {
        val gate = CountDownLatch(1)
        val holder = Thread {
            RuntimeCore.withChaquopy(timeoutMs = 5_000L) { gate.await(5, TimeUnit.SECONDS) }
        }.apply { isDaemon = true }
        holder.start()
        Thread.sleep(100L)
        val started = System.currentTimeMillis()
        val lease = RuntimeCore.withChaquopy(timeoutMs = 150L) { "不应执行" }
        assertTrue("拿不到锁必须如实报告超时", lease.timedOut)
        assertNull(lease.value)
        assertTrue(System.currentTimeMillis() - started >= 140L)
        gate.countDown()
    }

    @Test
    fun `帧预算按渲染档位统计掉帧`() {
        RuntimeCore.setRenderMode(RenderMode.IDLE)
        repeat(5) { RuntimeCore.frames.record(33L) }
        assertEquals(0.0, RuntimeCore.frames.snapshot().jankRate, 0.0001)
        assertEquals(30, RuntimeCore.frames.snapshot().mode.targetFps)

        RuntimeCore.setRenderMode(RenderMode.ACTIVE)
        RuntimeCore.frames.reset()
        RuntimeCore.setRenderMode(RenderMode.ACTIVE)
        repeat(5) { RuntimeCore.frames.record(33L) }
        assertEquals(1.0, RuntimeCore.frames.snapshot().jankRate, 0.0001)
        assertEquals(60, RuntimeCore.frames.snapshot().mode.targetFps)

        RuntimeCore.setRenderMode(RenderMode.REFLEX)
        assertFalse("反射态 3D 必须休眠", RuntimeCore.frames.snapshot().mode.rendersFrame)
    }

    @Test
    fun `指令链缓冲复用同一实例`() {
        val first = ObjectPools.commands.acquire()
        first.add("打开设置")
        ObjectPools.commands.release(first)
        val second = ObjectPools.commands.acquire()
        assertSame(first, second)
        assertTrue("归还时必须清空", second.isEmpty())
        ObjectPools.commands.release(second)
    }

    @Test
    fun `浮点帧缓冲按二的幂分桶`() {
        val buffer = ObjectPools.floats.acquire(1000)
        assertEquals(1024, buffer.size)
        ObjectPools.floats.release(buffer)
        val reused = ObjectPools.floats.acquire(1000)
        assertEquals(1024, reused.size)
        ObjectPools.floats.release(reused)
        assertTrue(ObjectPools.floats.stats().hits >= 1L)
    }

    @Test
    fun `模板热缓存按 LRU 淘汰且命中计数`() {
        val cache = TemplateCache(maxEntries = 2)
        cache.put("a", "1")
        cache.put("b", "2")
        assertEquals("1", cache.get("a"))
        cache.put("c", "3")
        assertNull("最少使用的 b 应被淘汰", cache.get("b"))
        assertNotNull(cache.get("a"))
        assertEquals(2, cache.size())
        assertTrue(cache.stats().hits >= 2L)
    }

    @Test
    fun `启动网关严格单线程推进到一百`() {
        val seen = ArrayList<Int>()
        val listener = LoadingListener { seen.add(it.percent) }
        LoadingGate.addListener(listener)
        LoadingGate.begin(now = 1_000L)
        LoadingStage.entries.forEach { stage ->
            LoadingGate.enter(stage, now = 1_000L)
            LoadingGate.complete(stage, note = "ok")
        }
        val snapshot = LoadingGate.snapshot(now = 3_000L)
        assertEquals(100, snapshot.percent)
        assertTrue(snapshot.ready)
        assertTrue(LoadingGate.isReady())
        assertFalse(snapshot.timedOut)
        assertTrue("监听器必须收到进度回调", seen.size >= LoadingStage.entries.size)
        LoadingGate.removeListener(listener)
    }

    @Test
    fun `启动网关超时降级仍能进主页`() {
        LoadingGate.begin(now = 0L)
        LoadingGate.enter(LoadingStage.MOUNT, now = 0L)
        assertTrue(LoadingGate.expired(now = 30_001L))
        LoadingGate.degrade(LoadingStage.MOUNT, reason = "镜像挂载超时，先放行", isTimeout = true)
        assertEquals(35, LoadingGate.snapshot(now = 30_001L).percent)
        assertTrue(LoadingGate.snapshot(now = 30_001L).timedOut)
        LoadingGate.degrade(LoadingStage.FIRST_FRAME, reason = "首帧降级")
        assertTrue(LoadingGate.isReady())
    }

    @Test
    fun `安全模式跳过重型预热但保留首页`() {
        LoadingGate.begin(now = 0L, safeMode = true)
        assertTrue(LoadingGate.shouldSkip(LoadingStage.PREWARM))
        assertTrue(LoadingGate.shouldSkip(LoadingStage.NATIVE))
        assertFalse(LoadingGate.shouldSkip(LoadingStage.MOUNT))
        assertFalse(LoadingGate.shouldSkip(LoadingStage.FIRST_FRAME))
    }

    @Test
    fun `六十秒内二次崩溃进入安全模式`() {
        CrashShield.configure(tempDir)
        val first = CrashShield.record("main", "java.lang.IllegalStateException", "第一崩", now = 1_000_000L)
        assertFalse(first.safeMode)
        val second = CrashShield.record("main", "java.lang.NullPointerException", "第二崩", now = 1_020_000L)
        assertTrue(second.safeMode)
        assertEquals(2, second.windowCount)
        assertTrue(CrashShield.isSafeMode(now = 1_030_000L))
        assertTrue(CrashShield.summary(now = 1_030_000L).summary().contains("安全模式"))

        CrashShield.configure(tempDir)
        assertTrue("安全模式判定必须落盘可跨进程重启", CrashShield.isSafeMode(now = 1_030_000L))

        CrashShield.clear()
        assertFalse(CrashShield.isSafeMode(now = 1_030_000L))
    }

    @Test
    fun `超过时间窗不算连环崩溃`() {
        CrashShield.configure(tempDir)
        CrashShield.record("main", "java.lang.Error", "很久以前", now = 1_000_000L)
        val second = CrashShield.record("main", "java.lang.Error", "隔了两分钟", now = 1_130_000L)
        assertEquals(1, second.windowCount)
        assertFalse(second.safeMode)
    }

    @Test
    fun `崩溃记录只保留最近八条`() {
        CrashShield.configure(tempDir)
        repeat(12) { index ->
            CrashShield.record("worker", "java.lang.Error", "第 ${index} 次", now = 2_000_000L + index * 10_000L)
        }
        assertEquals(8, CrashShield.summary(now = 2_200_000L).total)
    }
}
