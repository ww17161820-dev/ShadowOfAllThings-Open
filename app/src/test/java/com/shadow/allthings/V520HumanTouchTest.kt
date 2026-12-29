package com.shadow.allthings

import com.shadow.allthings.automation.GestureKind
import com.shadow.allthings.automation.HumanGestureEngine
import com.shadow.allthings.automation.MultiPointerArbiter
import com.shadow.allthings.automation.TouchChannel
import com.shadow.allthings.automation.TouchPoint
import com.shadow.allthings.game.GameCommand
import com.shadow.allthings.game.GameLayout
import com.shadow.allthings.game.GameReflexChannel
import com.shadow.allthings.game.ReflexFastPath
import com.shadow.allthings.game.ReflexTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * v5.2 P4：真人级拟人手势 + 多指并发 + 30ms 反射快通道主机单测。
 */
class V520HumanTouchTest {

    private val engine = HumanGestureEngine()

    @Test
    fun `滑动轨迹带明显贝塞尔弧度而不是直线`() {
        val gesture = engine.swipe(100f, 1200f, 900f, 1200f)
        val track = gesture.tracks.first()
        val deviation = engine.deviationFromChord(track)
        assertTrue("弧度必须大于 1.5px，实际 $deviation", deviation > 1.5f)
        assertTrue("弧度不应夸张到 30px 以上，实际 $deviation", deviation < 30f)
    }

    @Test
    fun `起止点严格精确落点不漂移`() {
        val gesture = engine.swipe(40f, 600f, 720f, 980f, seed = 777L)
        val track = gesture.tracks.first()
        assertEquals(40f, track.samples.first().x, 0.0001f)
        assertEquals(600f, track.samples.first().y, 0.0001f)
        assertEquals(720f, track.samples.last().x, 0.0001f)
        assertEquals(980f, track.samples.last().y, 0.0001f)
    }

    @Test
    fun `时间轴严格递增且采样密度达到一百二十五赫兹`() {
        val gesture = engine.swipe(0f, 0f, 400f, 0f, durationMs = 240L)
        val track = gesture.tracks.first()
        for (i in 1 until track.samples.size) {
            assertTrue(track.samples[i].tMs > track.samples[i - 1].tMs)
        }
        assertTrue("帧数应不少于 20，实际 ${track.samples.size}", track.samples.size >= 20)
        assertEquals(240L, track.durationMs)
    }

    @Test
    fun `速度曲线是缓入缓出中段最快`() {
        val track = engine.swipe(0f, 500f, 800f, 500f, durationMs = 320L).tracks.first()
        val samples = track.samples
        fun speed(i: Int): Float {
            val a = samples[i - 1]
            val b = samples[i + 1]
            val dt = (b.tMs - a.tMs).toFloat()
            return hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()).toFloat() / dt
        }
        val head = speed(1)
        val middle = speed(samples.size / 2)
        val tail = speed(samples.size - 2)
        assertTrue("中段应显著快于起手：head=$head middle=$middle", middle > head * 1.3f)
        assertTrue("中段应显著快于落点：tail=$tail middle=$middle", middle > tail * 1.3f)
    }

    @Test
    fun `按压面积持续微变且压力落在真人区间`() {
        val track = engine.swipe(0f, 0f, 300f, 260f).tracks.first()
        assertTrue("接触面积必须有变化，实际 ${engine.radiusSpan(track)}", engine.radiusSpan(track) > 0.2f)
        track.samples.forEach {
            assertTrue(it.pressure in 0.33f..0.97f)
            assertTrue(it.radiusPx > 0f)
        }
        val tap = engine.tap(200f, 300f).tracks.first()
        assertTrue(engine.radiusSpan(tap) > 0.05f)
    }

    @Test
    fun `点按有自然按压停留不会被系统判成误触`() {
        val tap = engine.tap(500f, 800f, holdMs = 10L)
        val track = tap.tracks.first()
        assertTrue("按压时长应被抬到真人下限，实际 ${track.durationMs}", track.durationMs >= 52L)
        assertTrue(engine.validate(tap).isEmpty())
    }

    @Test
    fun `手势体检对机械轨迹亮红灯`() {
        // 人为造一条只有两帧、时长为 0 的假轨迹，必须被判定为不合格
        val bad = com.shadow.allthings.automation.HumanGesture(
            kind = GestureKind.TAP,
            tracks = listOf(
                com.shadow.allthings.automation.GestureTrack(
                    0,
                    listOf(
                        com.shadow.allthings.automation.FingerSample(0L, 1f, 1f, 0.9f, 10f),
                        com.shadow.allthings.automation.FingerSample(0L, 1f, 1f, 0.9f, 10f)
                    )
                )
            ),
            durationMs = 0L,
            seed = 0L
        )
        val issues = engine.validate(bad)
        assertTrue(issues.any { it.code == "TIME" })
        assertTrue(issues.any { it.code == "SPARSE" })
        assertTrue(issues.any { it.code == "TOO_FAST" })
    }

    @Test
    fun `双指缩放两指对称反向`() {
        val pinch = engine.pinch(540f, 1200f, 200f, 600f)
        assertEquals(2, pinch.tracks.size)
        val left = pinch.tracks.first { it.pointerId == 0 }
        val right = pinch.tracks.first { it.pointerId == 1 }
        assertEquals(540f - 100f, left.samples.first().x, 0.5f)
        assertEquals(540f + 100f, right.samples.first().x, 0.5f)
        assertEquals(540f - 300f, left.samples.last().x, 0.5f)
        assertEquals(540f + 300f, right.samples.last().x, 0.5f)
        assertTrue(engine.validate(pinch).isEmpty())
    }

    @Test
    fun `多段拖拽按段续接成一条连续轨迹`() {
        val drag = engine.drag(
            listOf(TouchPoint(100f, 100f), TouchPoint(300f, 240f), TouchPoint(320f, 620f)),
            durationMs = 400L
        )
        assertEquals(2, drag.tracks.size)
        assertEquals(100f, drag.tracks.first().samples.first().x, 0.001f)
        assertEquals(320f, drag.tracks.last().samples.last().x, 0.001f)
        assertEquals(620f, drag.tracks.last().samples.last().y, 0.001f)
        assertTrue(engine.toMultiTouchSteps(drag).size == 2)
        assertFalse(engine.toMultiTouchSteps(drag).first().pointers.first().continueFromPrevious)
        assertTrue(engine.toMultiTouchSteps(drag).last().pointers.first().continueFromPrevious)
    }

    @Test
    fun `同一种子完全可复现便于回放取证`() {
        val a = engine.swipe(10f, 10f, 500f, 400f, seed = 42L)
        val b = engine.swipe(10f, 10f, 500f, 400f, seed = 42L)
        assertEquals(a.tracks.first().samples.size, b.tracks.first().samples.size)
        a.tracks.first().samples.forEachIndexed { index, sample ->
            assertEquals(sample.x, b.tracks.first().samples[index].x, 0.0001f)
            assertEquals(sample.y, b.tracks.first().samples[index].y, 0.0001f)
        }
        val c = engine.swipe(10f, 10f, 500f, 400f, seed = 43L)
        assertNotEquals(a.tracks.first().samples[8].y, c.tracks.first().samples[8].y, 0.0001f)
    }

    @Test
    fun `多指仲裁给每个通道固定指位且可幂等重复申请`() {
        val arbiter = MultiPointerArbiter()
        val stick = arbiter.acquire(TouchChannel.LEFT_STICK, 0L)
        val look = arbiter.acquire(TouchChannel.RIGHT_LOOK, 0L)
        val fire = arbiter.acquire(TouchChannel.FIRE, 0L)
        assertNotNull(stick)
        assertNotNull(look)
        assertNotNull(fire)
        assertEquals(listOf(0, 1, 2), listOf(stick!!.pointerId, look!!.pointerId, fire!!.pointerId))
        assertEquals(stick.pointerId, arbiter.acquire(TouchChannel.LEFT_STICK, 5L)!!.pointerId)
        assertEquals(3, arbiter.active().size)
        arbiter.release(TouchChannel.FIRE)
        assertEquals(2, arbiter.active().size)
        assertEquals(8, arbiter.snapshot(10L).freePointers)
    }

    @Test
    fun `指位容量满时如实拒绝而不是假装按下`() {
        val arbiter = MultiPointerArbiter(capacity = 2)
        assertNotNull(arbiter.acquire(TouchChannel.LEFT_STICK, 0L))
        assertNotNull(arbiter.acquire(TouchChannel.RIGHT_LOOK, 0L))
        assertNull(arbiter.acquire(TouchChannel.FIRE, 0L))
        assertEquals(1L, arbiter.snapshot(0L).rejected)
        assertFalse(arbiter.active().contains(TouchChannel.FIRE))
    }

    @Test
    fun `按优先级授予并发通道`() {
        val arbiter = MultiPointerArbiter(capacity = 3)
        val granted = arbiter.grant(
            listOf(TouchChannel.SKILL_A, TouchChannel.FIRE, TouchChannel.LEFT_STICK, TouchChannel.SKILL_B),
            now = 0L
        )
        assertEquals(listOf(TouchChannel.FIRE, TouchChannel.LEFT_STICK, TouchChannel.SKILL_A), granted)
        assertEquals(1L, arbiter.snapshot(0L).rejected)
    }

    @Test
    fun `左手摇杆右手视角开火三者同帧并发且零冲突`() {
        val channel = GameReflexChannel()
        val layout = GameLayout(
            stickCenter = TouchPoint(240f, 1500f),
            stickRadius = 220f,
            lookAnchor = TouchPoint(1600f, 900f),
            fireButton = TouchPoint(1780f, 1500f),
            skillSlots = listOf(TouchPoint(1500f, 1350f), TouchPoint(1620f, 1420f))
        )
        val bundle = channel.compose(
            GameCommand(stickDx = 0.8f, stickDy = -0.4f, lookDx = 0.6f, lookDy = 0.1f, fire = true, skills = listOf(0)),
            layout,
            nowMs = 1_000L
        )
        assertEquals(
            listOf(TouchChannel.LEFT_STICK, TouchChannel.RIGHT_LOOK, TouchChannel.FIRE, TouchChannel.SKILL_A),
            bundle.channels
        )
        assertEquals(4, bundle.gesture.tracks.size)
        assertEquals(4, bundle.pointerIds.distinct().size)
        assertTrue(engine.validate(bundle.gesture).isEmpty())
        assertEquals(1_030L, bundle.deadlineMs)
        assertTrue("组装耗时必须远小于 30ms，实际 ${bundle.composedMs}ms", bundle.composedMs < 30L)
    }

    @Test
    fun `松开摇杆后指位被回收不再占用`() {
        val channel = GameReflexChannel()
        val layout = GameLayout(
            stickCenter = TouchPoint(240f, 1500f),
            stickRadius = 200f,
            lookAnchor = TouchPoint(1600f, 900f),
            fireButton = TouchPoint(1780f, 1500f)
        )
        channel.compose(GameCommand(stickDx = 1f, stickDy = 0f), layout, nowMs = 0L)
        assertTrue(channel.arbiterSnapshot(0L).active.contains(TouchChannel.LEFT_STICK))
        channel.compose(GameCommand(stickDx = 0f, stickDy = 0f), layout, nowMs = 100L)
        assertFalse(channel.arbiterSnapshot(100L).active.contains(TouchChannel.LEFT_STICK))
    }

    @Test
    fun `纯反射开火链路只按一发`() {
        val channel = GameReflexChannel()
        val layout = GameLayout(
            stickCenter = TouchPoint(240f, 1500f),
            stickRadius = 200f,
            lookAnchor = TouchPoint(1600f, 900f),
            fireButton = TouchPoint(1780f, 1500f)
        )
        val bundle = channel.fireOnly(layout, nowMs = 50L)
        assertEquals(listOf(TouchChannel.FIRE), bundle.channels)
        assertEquals(1, bundle.gesture.tracks.size)
        assertEquals(2, bundle.pointerIds.first())
        assertTrue(engine.validate(bundle.gesture).isEmpty())
    }

    @Test
    fun `摇杆超出量程时按满量程生效`() {
        val channel = GameReflexChannel()
        val layout = GameLayout(
            stickCenter = TouchPoint(240f, 1500f),
            stickRadius = 200f,
            lookAnchor = TouchPoint(1600f, 900f),
            fireButton = TouchPoint(1780f, 1500f)
        )
        val reach = channel.stickReach(GameCommand(stickDx = 0.8f, stickDy = 0.6f), layout)
        assertTrue(reach > 0.99f)
    }

    @Test
    fun `反射链路三十毫秒内判绿超时判红`() {
        val path = ReflexFastPath()
        assertTrue(path.record(ReflexTiming(6, 9, 4, 5)))
        assertFalse(path.record(ReflexTiming(12, 14, 6, 5)))
        val stats = path.snapshot()
        assertEquals(2, stats.samples)
        assertEquals(1L, stats.overBudget)
        assertEquals(37, stats.worstMs)
        assertEquals(0.5, stats.overBudgetRate, 0.0001)
        assertFalse(stats.degraded)
    }

    @Test
    fun `连续超预算三次自动降级保帧并可恢复`() {
        val path = ReflexFastPath()
        repeat(3) { path.record(ReflexTiming(20, 15, 5, 5)) }
        assertTrue(path.snapshot().degraded)
        path.record(ReflexTiming(4, 4, 2, 3))
        assertTrue("仅一次达标不应立即解除降级", path.snapshot().degraded)
        path.record(ReflexTiming(4, 4, 2, 3))
        assertTrue("两帧仍不够，必须连续三帧", path.snapshot().degraded)
        path.record(ReflexTiming(4, 4, 2, 3))
        assertFalse(path.snapshot().degraded)
        path.reset()
        assertEquals(0, path.snapshot().samples)
        assertEquals(0L, path.snapshot().overBudget)
    }

    @Test
    fun `反射统计的p95反映真实尾部延迟`() {
        val path = ReflexFastPath(capacity = 16)
        repeat(18) { index ->
            val detect = if (index >= 16) 25 else 8
            path.record(ReflexTiming(5, detect, 3, 4))
        }
        val stats = path.snapshot()
        assertEquals(16, stats.samples)
        assertTrue("p95 应体现尾部，实际 ${stats.p95Ms}", stats.p95Ms >= 25)
        assertTrue(stats.summary().contains("反射快通道"))
    }

    @Test
    fun `压感与面积抖动幅度符合人体指尖形变`() {
        val track = engine.longPress(600f, 1000f, holdMs = 900L).tracks.first()
        val span = engine.radiusSpan(track)
        assertTrue("长按指尖面积应在 0.1~6px 内微变，实际 $span", span > 0.1f && span < 6f)
        val maxDrift = track.samples.maxOf { abs(it.x - 600f) }
        assertTrue("长按漂移必须小于 2px，实际 $maxDrift", maxDrift < 2f)
    }
}
