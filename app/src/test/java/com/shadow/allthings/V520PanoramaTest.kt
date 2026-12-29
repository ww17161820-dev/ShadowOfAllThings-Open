package com.shadow.allthings

import com.shadow.allthings.core.FrameBudgetMonitor
import com.shadow.allthings.core.RenderMode
import com.shadow.allthings.spatial.CinematicCameraRig
import com.shadow.allthings.spatial.FrameBudgetMonitorBridge
import com.shadow.allthings.spatial.PanoramaPage
import com.shadow.allthings.spatial.PanoramaShot
import com.shadow.allthings.spatial.RenderGovernor
import com.shadow.allthings.spatial.RigPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v5.2 P3：五页全景运镜与三档渲染节流主机单测。
 */
class V520PanoramaTest {

    private val rig = CinematicCameraRig()

    @Test
    fun `五页各执一种镜头语言`() {
        assertEquals(PanoramaShot.ORBIT, PanoramaShot.of(PanoramaPage.SUBJECT, interacting = false))
        assertEquals(PanoramaShot.PUSH_IN, PanoramaShot.of(PanoramaPage.SUBJECT, interacting = true))
        assertEquals(PanoramaShot.TACTICAL, PanoramaShot.of(PanoramaPage.BROWSER, false))
        assertEquals(PanoramaShot.PANORAMA, PanoramaShot.of(PanoramaPage.LINK, false))
        assertEquals(PanoramaShot.PUSH_IN, PanoramaShot.of(PanoramaPage.KNOWLEDGE, false))
        assertEquals(PanoramaShot.LOCK, PanoramaShot.of(PanoramaPage.ARSENAL, false))
        assertEquals(5, PanoramaPage.entries.size)
    }

    @Test
    fun `未知页面名回落影子意识而不是崩溃`() {
        assertEquals(PanoramaPage.SUBJECT, PanoramaPage.of("NOPE"))
        assertEquals(PanoramaPage.SUBJECT, PanoramaPage.of(null))
        assertEquals(PanoramaPage.ARSENAL, PanoramaPage.of("arsenal"))
    }

    @Test
    fun `呼吸漂移幅度极小不会让画面乱晃`() {
        PanoramaShot.entries.forEach { shot ->
            val a = rig.target(shot, 0L)
            val b = rig.target(shot, 12_345L)
            assertTrue(kotlin.math.abs(a.rotY - b.rotY) <= 0.061f)
            assertTrue(kotlin.math.abs(a.rotX - b.rotX) <= 0.025f)
            assertTrue(kotlin.math.abs(a.zoom - b.zoom) <= 0.021f)
            assertTrue(kotlin.math.abs(a.rotY - shot.rotY) <= 0.031f)
        }
    }

    @Test
    fun `相机切换页面是阻尼滑动不是硬切`() {
        val orbit = rig.target(PanoramaShot.ORBIT, 0L)
        val lock = rig.target(PanoramaShot.LOCK, 0L)
        val firstFrame = rig.approach(orbit, lock, dtMs = 16L)
        // 一帧只走一部分，绝不瞬间到位（这里是从 ORBIT 收向 LOCK，偏航回落到更小的值）
        assertTrue(firstFrame.rotY < orbit.rotY)
        assertTrue(firstFrame.rotY > lock.rotY)
        var current = orbit
        var frames = 0
        while (!rig.settled(current, lock) && frames < 600) {
            current = rig.approach(current, lock, dtMs = 16L)
            frames++
        }
        assertTrue("应在 10 秒内到位，实际 $frames 帧", frames < 600)
        assertTrue(rig.settled(current, lock))
    }

    @Test
    fun `阻尼逼近不会过冲`() {
        val from = RigPose(0f, 0f, 1f)
        val to = RigPose(1f, 0.5f, 1.5f)
        var current = from
        repeat(200) {
            val next = rig.approach(current, to, dtMs = 16L)
            assertTrue(next.rotY <= to.rotY + 0.0001f)
            assertTrue(next.rotY >= current.rotY - 0.0001f)
            assertTrue(next.rotX <= to.rotX + 0.0001f)
            assertTrue(next.zoom <= to.zoom + 0.0001f)
            current = next
        }
        assertTrue(rig.settled(current, to))
    }

    @Test
    fun `零时长不推进相机`() {
        val current = RigPose(0.2f, 0.1f, 1f)
        assertEquals(current, rig.approach(current, RigPose(1f, 1f, 2f), dtMs = 0L))
    }

    @Test
    fun `三档帧预算严格符合三十与六十与休眠`() {
        assertEquals(33L, rig.frameIntervalMs(RenderMode.IDLE))
        assertEquals(16L, rig.frameIntervalMs(RenderMode.ACTIVE))
        assertEquals(0L, rig.frameIntervalMs(RenderMode.REFLEX))
    }

    @Test
    fun `空闲态默认三十帧交互升六十帧`() {
        RenderGovernor.resetForTest(now = 10_000L)
        val monitor = FrameBudgetMonitor()
        FrameBudgetMonitorBridge.attach(monitor)
        assertEquals(RenderMode.IDLE, RenderGovernor.tick(10_000L))
        RenderGovernor.onInteraction(now = 10_100L)
        assertEquals(RenderMode.ACTIVE, RenderGovernor.tick(10_100L))
        assertEquals(RenderMode.ACTIVE, monitor.mode)
        // 交互窗口结束后自动落回 30fps，避免静止界面白烧电
        assertEquals(RenderMode.IDLE, RenderGovernor.tick(10_100L + 2_501L))
    }

    @Test
    fun `反射态优先级最高且休眠三维`() {
        RenderGovernor.resetForTest(now = 0L)
        RenderGovernor.onBusy(true, now = 1_000L)
        assertEquals(RenderMode.ACTIVE, RenderGovernor.tick(1_000L))
        RenderGovernor.onReflex(true, now = 1_100L)
        assertEquals(RenderMode.REFLEX, RenderGovernor.tick(1_100L))
        assertFalse(RenderGovernor.shouldRender(1_000L))
        assertEquals(0L, RenderGovernor.frameIntervalMs())
        RenderGovernor.onReflex(false, now = 1_200L)
        assertEquals(RenderMode.ACTIVE, RenderGovernor.tick(1_200L))
        assertTrue(RenderGovernor.shouldRender(16L))
    }

    @Test
    fun `帧节流只在到点才画`() {
        RenderGovernor.resetForTest(now = 0L)
        RenderGovernor.tick(5_000L)
        assertEquals(RenderMode.IDLE, RenderGovernor.mode)
        assertFalse(RenderGovernor.shouldRender(10L))
        assertTrue(RenderGovernor.shouldRender(33L))
        RenderGovernor.onInteraction(now = 5_100L)
        RenderGovernor.tick(5_100L)
        assertFalse(RenderGovernor.shouldRender(10L))
        assertTrue(RenderGovernor.shouldRender(16L))
    }

    @Test
    fun `切页立即改变镜头目标且姿态连续`() {
        RenderGovernor.resetForTest(now = 0L)
        RenderGovernor.onPage(PanoramaPage.ARSENAL)
        val lockTarget = RenderGovernor.targetPose(0L)
        assertEquals(PanoramaShot.LOCK, RenderGovernor.shot(interacting = false))
        RenderGovernor.onPage(PanoramaPage.LINK)
        assertEquals(PanoramaShot.PANORAMA, RenderGovernor.shot(false))
        val panoramaTarget = RenderGovernor.targetPose(0L)
        // 目标变了，但当前姿态通过一帧只能移动一小步 → 观感是滑过去
        val moved = RenderGovernor.poseAt(lockTarget, dtMs = 16L, now = 0L)
        assertTrue(kotlin.math.abs(moved.zoom - panoramaTarget.zoom) > 0.001f)
        assertTrue(kotlin.math.abs(moved.zoom - lockTarget.zoom) < kotlin.math.abs(panoramaTarget.zoom - lockTarget.zoom))
    }

    @Test
    fun `三十帧待机连续三百帧不掉帧`() {
        val monitor = FrameBudgetMonitor()
        monitor.setMode(RenderMode.IDLE)
        repeat(300) { monitor.record(31L) }
        val snapshot = monitor.snapshot()
        assertEquals(0, snapshot.jankFrames)
        assertEquals(0.0, snapshot.jankRate, 0.0001)
        assertEquals(30, snapshot.mode.targetFps)
    }
}
