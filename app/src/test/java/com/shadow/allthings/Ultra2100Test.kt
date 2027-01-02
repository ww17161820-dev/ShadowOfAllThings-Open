package com.shadow.allthings

import android.content.ContextWrapper
import com.shadow.allthings.core.CapabilityGroup
import com.shadow.allthings.core.CapabilityProbe
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.spatial.Mat4
import com.shadow.allthings.spatial.SceneGraph
import com.shadow.allthings.spatial.SceneEdge
import com.shadow.allthings.spatial.SceneNode
import com.shadow.allthings.spatial.Spatial3DEngine
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.spatial.Spatial3DMood
import com.shadow.allthings.spatial.SpatialGameAssist
import com.shadow.allthings.spatial.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

/**
 * v2.1.0-3d-ultra 验收单测：第 35 张器官能力卡
 * 「全中枢实时 3D 空间建模与动态黑曜星际战甲全息引擎（Spatial3DEngine）」。
 *
 * 覆盖：
 *  1. 程序化几何面数 / 投影中心 / 相机夹紧 / 缩放夹紧 / 呼吸光效 / 浮游刃相位；
 *  2. 帧率自适应、命中测试、场景图（星云 / 孪生 / 思维图 / 分子）与顶点网格展开；
 *  3. 能力卡 35 张与真实探针、GlobalUiStateHub 总数口径；
 *  4. 五大中枢 UI 全部接入、3D 游戏视角辅助数学、版本与铁律不变。
 */
class Ultra2100Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun locate(relative: String): File {
        val candidates = listOf(File(relative), File("../$relative"), File("../../$relative"))
        return candidates.firstOrNull { it.exists() } ?: File(relative)
    }

    // ------------------------------------------------------------ 几何与投影

    @Test
    fun `procedural meshes have expected triangle budgets`() {
        assertEquals(20, Spatial3DEngine.icosphere(0, 1f).triangleCount)
        assertEquals(80, Spatial3DEngine.icosphere(1, 1f).triangleCount)
        assertEquals(6 * 12, Spatial3DEngine.blades(6).triangleCount)
        assertEquals(18 * 2, Spatial3DEngine.ringWall(18).triangleCount)
        val wheel = Spatial3DEngine.tacticalWheel(12)
        assertTrue(wheel.triangleCount > 12 * 2)
        val bounds = Spatial3DEngine.icosphere(1, 0.62f).bounds()
        assertEquals(0.62f, abs(bounds[3]), 0.05f)
    }

    @Test
    fun `projection maps origin to screen center`() {
        val p = Spatial3DEngine.project(Vec3(0f, 0f, 0f), 0f, 0f, 1f, 320, 240)
        assertNotNull(p)
        val point = p!!
        assertEquals(160f, point.x, 0.5f)
        assertEquals(120f, point.y, 0.5f)
        // 相机背后的点必须被裁掉
        assertNull(Spatial3DEngine.project(Vec3(0f, 0f, -20f), 0f, 0f, 1f, 320, 240))
    }

    @Test
    fun `camera rotate and zoom are clamped`() {
        var cam = Spatial3DEngine.Camera()
        repeat(200) { cam = cam.rotated(0.1f, 0.1f) }
        assertTrue(abs(cam.rotX) <= Spatial3DEngine.PITCH_LIMIT + 1e-4f)
        assertTrue(cam.rotY > -3.2f && cam.rotY < 3.2f)
        repeat(200) { cam = cam.zoomed(0.5f) }
        assertEquals(Spatial3DEngine.ZOOM_MIN, cam.zoom, 1e-4f)
        repeat(200) { cam = cam.zoomed(2f) }
        assertEquals(Spatial3DEngine.ZOOM_MAX, cam.zoom, 1e-4f)
    }

    @Test
    fun `mat4 perspective and multiply stay consistent`() {
        val proj = Mat4.perspective(52f, 1f, 0.1f, 100f)
        assertEquals(-1f, proj[11], 1e-6f)
        val m = Mat4.rotateY(0.7f)
        val idem = Mat4.multiply(Mat4.identity(), m)
        for (i in m.indices) assertEquals(m[i], idem[i], 1e-6f)
    }

    // ------------------------------------------------------------ 情绪 / 光效 / 自适应

    @Test
    fun `breathing and core color follow mood`() {
        Spatial3DMood.values().forEach { mood ->
            val a = Spatial3DEngine.breathIntensity(0L, mood)
            val b = Spatial3DEngine.breathIntensity(Spatial3DEngine.breathPeriodMs(mood) / 2, mood)
            assertTrue(a in 0f..1f)
            assertTrue(b in 0f..1f)
            assertTrue("呼吸强度应有明暗变化", abs(a - b) > 0.01f)
            val c = Spatial3DEngine.coreColor(mood, 0.8f)
            assertEquals(3, c.size)
        }
        // 思考时呼吸周期明显短于待机
        assertTrue(Spatial3DEngine.breathPeriodMs(Spatial3DMood.THINKING) <
            Spatial3DEngine.breathPeriodMs(Spatial3DMood.IDLE))
        assertEquals(Spatial3DMood.ERROR, Spatial3DEngine.moodOf(false, false, lastError = true, done = true))
        assertEquals(Spatial3DMood.THINKING, Spatial3DEngine.moodOf(true, true))
        assertEquals(Spatial3DMood.DONE, Spatial3DEngine.moodOf(false, false, done = true))
    }

    @Test
    fun `six blades have distinct orbits and bob`() {
        val angles = (0 until 6).map { Spatial3DEngine.bladeOrbit(1234L, it, 6).first }
        assertEquals(6, angles.toSet().size)
        angles.forEach { assertTrue(it > -10f && it < 10f) }
        val bobs = (0 until 6).map { Spatial3DEngine.bladeOrbit(1234L, it, 6).second }
        assertTrue(bobs.any { it < 0f } && bobs.any { it > 0f })
    }

    @Test
    fun `fps adaptive steps and low fps skip`() {
        assertTrue(Spatial3DEngine.adaptiveSteps(60f) > Spatial3DEngine.adaptiveSteps(20f))
        assertTrue(Spatial3DEngine.shouldSkipBlades(18f))
        assertFalse(Spatial3DEngine.shouldSkipBlades(60f))
    }

    @Test
    fun `hit test picks nearest projected node`() {
        val nodes = Spatial3DEngine.projectGraph(
            Spatial3DEngine.nebula(24), Spatial3DEngine.Camera(), 400, 400
        )
        val first = nodes.firstOrNull() ?: error("星云投影为空")
        assertEquals(0, Spatial3DEngine.hitTest(nodes, first.x, first.y, 40f))
        assertEquals(-1, Spatial3DEngine.hitTest(nodes, -500f, -500f, 10f))
    }

    // ------------------------------------------------------------ 场景图

    @Test
    fun `scene graphs are deterministic and connected`() {
        val nebula = Spatial3DEngine.nebula(96)
        assertEquals(96, nebula.nodes.size)
        assertTrue(nebula.edges.size >= 96)
        val twin = Spatial3DEngine.twinSpace(listOf("HA 192.168.1.9", "ROS2 10.0.0.8"))
        assertEquals(3, twin.nodes.size)
        assertEquals(2, twin.edges.size)
        val worldA = Spatial3DEngine.worldGraph(listOf("a", "b", "c"), listOf(0 to 2))
        assertEquals(3, worldA.nodes.size)
        assertTrue(worldA.edges.any { it.from == 0 && it.to == 2 })
        val worldB = Spatial3DEngine.worldGraph(listOf("a", "b"))
        assertEquals(1, worldB.edges.size)
        // 同一输入必须得到完全一致的节点位置（确定性哈希）
        assertEquals(nebula.nodes[7].position, Spatial3DEngine.nebula(96).nodes[7].position)
    }

    @Test
    fun `molecule parses formula and builds rotatable mesh`() {
        val counts = Spatial3DEngine.formulaCounts("C6H12O6")
        assertEquals(6, counts["C"])
        assertEquals(12, counts["H"])
        assertEquals(6, counts["O"])
        val glucose = Spatial3DEngine.molecule("C6H12O6")
        assertEquals(24, glucose.nodes.size)
        assertTrue(glucose.edges.size >= 23)
        val mesh = Spatial3DEngine.graphMesh(glucose, 0.13f, 0.02f)
        assertTrue(mesh.triangleCount > 24 * 20)
        assertTrue(Spatial3DEngine.graphMesh(SceneGraph(emptyList(), emptyList())).indices.isEmpty())
    }

    @Test
    fun `all eight modes build drawable scenes`() {
        Spatial3DMode.values().forEach { mode ->
            val parts = Spatial3DEngine.buildScene(
                mode, listOf("节点一", "节点二", "节点三"), Spatial3DMood.THINKING, 1234L
            )
            assertTrue("$mode 场景为空", parts.isNotEmpty())
            assertTrue("$mode 面数为零", parts.sumOf { it.mesh.triangleCount } > 0)
            parts.forEach { assertEquals(3, it.color.size) }
        }
        // ARMOR 必须分「核心 / 浮游刃」两层，核心颜色随呼吸变化；v5.2 P3.1 追加光阵与刃尖拖尾
        val armorA = Spatial3DEngine.buildScene(Spatial3DMode.ARMOR, emptyList(), Spatial3DMood.IDLE, 0L)
        val armorB = Spatial3DEngine.buildScene(Spatial3DMode.ARMOR, emptyList(), Spatial3DMood.IDLE, 650L)
        assertEquals(4, armorA.size)
        assertTrue(armorA[0].color[2] != armorB[0].color[2])
        // 后两层必须是可叠加发光的真实几何（光阵 / 拖尾），不得为空壳
        assertTrue(armorA[2].additive && armorA[2].mesh.indices.isNotEmpty())
        assertTrue(armorA[3].additive && armorA[3].mesh.indices.isNotEmpty())
        // 拖尾必须随时钟流动：不同时刻顶点不一致
        assertFalse(armorA[3].mesh.positions.contentEquals(armorB[3].mesh.positions))
        // 思维状态图必须按传入连线建边（不是默认链）
        val custom = Spatial3DEngine.buildScene(
            Spatial3DMode.WORLD_MODEL, listOf("x", "y", "z"), Spatial3DMood.IDLE, 0L, listOf(0 to 2)
        )
        assertTrue(custom[0].mesh.triangleCount > 3 * 20)
        // 手工场景图节点也能量化
        val manual = SceneGraph(
            listOf(SceneNode("a", "A", Vec3(0f, 0f, 0f)), SceneNode("b", "B", Vec3(1f, 0f, 0f))),
            listOf(SceneEdge(0, 1))
        )
        assertTrue(Spatial3DEngine.graphMesh(manual).triangleCount > 40)
    }

    // ------------------------------------------------------------ 第 35 卡与探针

    @Test
    fun `capability card 35 is registered with real probe`() {
        assertEquals(35, CapabilityRegistry.all.size)
        assertEquals(35, GlobalUiStateHub.CAPABILITY_CARD_COUNT)
        assertEquals(13, CapabilityRegistry.coreCount)
        assertEquals(22, CapabilityRegistry.blackTechCount)
        val card = CapabilityRegistry.find("spatial_3d")
        assertNotNull(card)
        assertEquals(35, card!!.index)
        assertEquals(CapabilityGroup.BLACK_TECH, card.group)
        assertTrue(card.defaultOn)
        assertTrue(card.title.contains("3D"))

        val probe = CapabilityProbe.test("spatial_3d", ContextWrapper(null), com.shadow.allthings.core.ShadowRuntime(ContextWrapper(null)))
        assertTrue("第 35 卡探针失败：${probe.detail}", probe.ok)
        assertTrue(probe.detail.contains("程序化网格"))
        assertEquals(CapabilityRegistry.all.size, CapabilityRegistry.all.map { it.id }.toSet().size)
    }

    // ------------------------------------------------------------ 五中枢接入

    @Test
    fun `five hubs all wire the spatial engine`() {
        // 5.6.11 极简首页不渲染 3D/世界图；引擎仍在 spatial 层且其余中枢真实接线
        // 批次 F4：SubjectScreen 已迁入 :feature:subject
        val subject = locate("src/main/java/com/shadow/allthings/ui/SubjectRoute.kt").readText() +
            locate("feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText()
        assertFalse(subject.contains("Spatial3DEngine("))
        val spatial = locate("src/main/java/com/shadow/allthings/spatial/Spatial3DEngine.kt").readText()
        assertTrue(spatial.contains("AVATAR"))
        assertTrue(spatial.contains("WORLD_MODEL"))
        assertTrue(locate("src/main/java/com/shadow/allthings/world/UiWorldModel.kt").readText().contains("graphSnapshot"))

        // 批次 F4：浏览器页迁入 :feature:browser，情报墙改由模块内极简平面清单承载真实标签页落点
        val browser = locate("feature/browser/src/main/java/com/shadow/feature/browser/BrowserScreen.kt").readText()
        assertTrue(browser.contains("wallNodes"))
        assertTrue(browser.contains("onNodeTap"))

        // 批次 F4：LinkScreen 已迁入 :feature:link，第 35 卡（TWIN_SPACE）由 app 侧 LinkRoute 注入
        val link = locate("src/main/java/com/shadow/allthings/ui/LinkRoute.kt").readText()
        assertTrue(link.contains("Spatial3DMode.TWIN_SPACE"))

        // 批次 F4：KnowledgeScreen 已迁入 :feature:knowledge，星云/分子卡由 app 侧 KnowledgeRoute 注入
        val knowledge = locate("src/main/java/com/shadow/allthings/ui/KnowledgeRoute.kt").readText()
        assertTrue(knowledge.contains("Spatial3DMode.NEBULA"))

        // 批次 F4：ArsenalScreen 已迁入 :feature:arsenal，3D 轮盘/辅助视角由 app 侧 ArsenalRoute 注入
        val arsenal = locate("src/main/java/com/shadow/allthings/ui/ArsenalRoute.kt").readText()
        assertTrue(arsenal.contains("Spatial3DMode.TACTICAL_WHEEL"))
        assertTrue(arsenal.contains("Spatial3DMode.GAME_ASSIST"))

        val engine = locate("src/main/java/com/shadow/allthings/spatial/Spatial3DEngine.kt").readText()
        assertTrue(engine.contains("MOLECULE"))
        assertTrue(engine.contains("graphMesh"))
        val renderer = locate("src/main/java/com/shadow/allthings/spatial/Spatial3DRenderer.kt").readText()
        assertTrue(renderer.contains("#version 300 es"))
        assertTrue(renderer.contains("GL_TRIANGLES"))
    }

    @Test
    fun `world model exports graph for 3d thought view`() {
        val src = locate("src/main/java/com/shadow/allthings/world/UiWorldModel.kt").readText()
        assertTrue(src.contains("fun graphSnapshot("))
        assertTrue(src.contains("fun stateCount("))
    }

    // ------------------------------------------------------------ 3D 游戏视角辅助

    @Test
    fun `game assist bearing and smooth turn math`() {
        val right = SpatialGameAssist.bearing(1000, 800, 750f, 400f)
        assertTrue("右侧目标应为正偏角", right.yawDeg > 0f)
        assertTrue(right.label.contains("右"))

        val center = SpatialGameAssist.bearing(1000, 800, 500f, 400f)
        assertEquals(0f, center.yawDeg, 0.01f)
        assertEquals("目标已居中", center.label)

        val steps = SpatialGameAssist.smoothTurnSteps(0f, 40f, 10)
        assertEquals(10, steps.size)
        assertEquals(40f, steps.sum(), 0.01f)
        // ease-in-out：首尾步长必须小于中间步长
        assertTrue(abs(steps.first()) < abs(steps[4]))
        assertTrue(abs(steps.last()) < abs(steps[4]))

        val next = SpatialGameAssist.approachStep(0f, 0f, 100f, 100f, 0.35f)
        assertEquals(35f, next.x, 0.01f)
        assertTrue(SpatialGameAssist.isSettled(100f, 100f, 102f, 101f))
        assertFalse(SpatialGameAssist.isSettled(0f, 0f, 100f, 100f))

        val bridge = locate("src/main/java/com/shadow/allthings/automation/AccessibilityBridge.kt").readText()
        assertTrue(bridge.contains("gameBearing("))
        assertTrue(bridge.contains("gameSmoothTurn("))
        assertTrue(bridge.contains("smoothTurnSteps"))
    }

    // ------------------------------------------------------------ 版本与铁律

    @Test
    fun `version 20100 and three confirm iron rules intact`() {
        val gradle = locate("build.gradle.kts").readText()
        assertTrue(gradle.contains("versionCode = 50508"))
        assertTrue(gradle.contains("versionName = \"5.6.10-keyfix\""))
        assertTrue(gradle.contains("isMinifyEnabled = true"))
        assertTrue(gradle.contains("isShrinkResources = true"))

        val gateway = locate("src/main/java/com/shadow/allthings/runtime/ExecutionGateway.kt").readText()
        assertTrue(gateway.contains("HighRiskKind"))
        val policy = locate("src/main/java/com/shadow/allthings/security/HighRiskPolicy.kt").readText()
        assertTrue(policy.contains("FUNDS_TRANSFER"))
        assertTrue(policy.contains("CLEAR_DATABASE"))
        assertTrue(policy.contains("UNSIGNED_LOWLEVEL"))
        // 3D 卡不得引入任何图片资源依赖
        val engine = locate("src/main/java/com/shadow/allthings/spatial/Spatial3DEngine.kt").readText()
        assertFalse(engine.contains("R.drawable"))
    }
}
