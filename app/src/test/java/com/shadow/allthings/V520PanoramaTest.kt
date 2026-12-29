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
import com.shadow.allthings.automation.MultiTouchGestureController
import com.shadow.allthings.spatial.RenderPart
import com.shadow.allthings.spatial.Spatial3DEngine
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.spatial.Spatial3DMood
import org.junit.Test
import kotlin.math.abs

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
    fun `脚下全息光阵是真实网格且全落同一平面`() {
        val mesh = Spatial3DEngine.scanDeck(rings = 6, segments = 72, y = -1.53f)
        assertTrue(mesh.indices.isNotEmpty())
        assertTrue(mesh.positions.size >= 3 * 72 * 4)
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var i = 1
        while (i < mesh.positions.size) {
            val y = mesh.positions[i]
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            i += 3
        }
        assertTrue("光阵必须贴合地面平面，实际落差 ${maxY - minY}", maxY - minY <= 0.03f)
        assertEquals(0, mesh.indices.size % 3)
    }

    @Test
    fun `光刃拖尾随时间真实流动而不是静止贴图`() {
        val a = Spatial3DEngine.bladeTrails(0L)
        val b = Spatial3DEngine.bladeTrails(2_000L)
        assertTrue(a.indices.isNotEmpty())
        assertEquals(a.positions.size, b.positions.size)
        var moved = false
        for (i in a.positions.indices) {
            if (abs(a.positions[i] - b.positions[i]) > 0.001f) {
                moved = true
                break
            }
        }
        assertTrue("拖尾必须随时钟移动", moved)
    }

    @Test
    fun `机甲场景包含能量光阵与流光拖尾且自发光分层`() {
        val parts: List<RenderPart> = Spatial3DEngine.buildScene(
            Spatial3DMode.AVATAR,
            emptyList(),
            Spatial3DMood.IDLE,
            clockMs = 1_000L
        )
        assertTrue(parts.size >= 12)
        assertTrue("必须存在扫描波纹层", parts.any { it.glow > 0.9f && it.additive })
        assertTrue("必须存在流光拖尾层", parts.any { it.glow in 0.5f..0.9f && it.additive })
        assertTrue("核心必须自发光", parts.any { it.emissive >= 1f })
        // 所有颜色必须是合法三元组，避免上传 GPU 时越界
        parts.forEach { part ->
            assertEquals(3, part.color.size)
            part.color.forEach { channel -> assertTrue(channel.isFinite() && channel in 0f..1.5f) }
        }
    }

    @Test
    fun `过场运镜带惯性景深且稳定后自动锐利`() {
        val orbit = rig.target(PanoramaShot.ORBIT, 0L)
        val lock = rig.target(PanoramaShot.LOCK, 0L)
        val moving = rig.cinematic(orbit, lock, dtMs = 16L)
        assertTrue("切页瞬间必须有速度", moving.velocity > 0f)
        assertTrue("切页瞬间应有轻微虚化", moving.softFocus > 0f)
        assertTrue(moving.softFocus <= 0.8f)
        var current = lock
        repeat(240) { current = rig.approach(current, lock, dtMs = 16L) }
        val settled = rig.cinematic(current, lock, dtMs = 16L)
        assertTrue("稳定后速度归零", settled.velocity < 0.01f)
        assertEquals(0f, settled.softFocus, 0.0001f)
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
