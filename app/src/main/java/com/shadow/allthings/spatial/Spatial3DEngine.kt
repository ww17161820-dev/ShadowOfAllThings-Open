package com.shadow.allthings.spatial

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 第 35 张器官能力卡：全中枢实时 3D 空间建模与动态黑曜星际战甲全息引擎。
 *
 * 本文件是纯 Kotlin 的「几何 + 投影 + 交互 + 情绪」内核（零 Android / 零 OpenGL 依赖），
 * 因此可以被单元测试直接验证；真正的 ES 3.0 渲染在 [Spatial3DRenderer] 里只负责把
 * 这里生成的顶点/索引上传给 GPU，不重复实现任何几何逻辑。
 *
 * 约束：
 *  1. 全部网格程序化生成，**不带任何图片资源**，零包体膨胀；
 *  2. 所有随机都用确定性哈希（同一模式下每次构建完全一致，便于回归测试）；
 *  3. 三角面预算可控，配合 [adaptiveSteps] / [shouldSkipBlades] 做帧率自适应省电。
 */
enum class Spatial3DMode(val label: String) {
    AVATAR("数字生命 · 黑曜机神"),
    ARMOR("黑曜星际战甲"),
    WORLD_MODEL("3D 立体思维状态图"),
    INTEL_WALL("3D 环形全息情报墙"),
    TWIN_SPACE("3D 数字孪生智能空间"),
    NEBULA("3D 知识星云图谱"),
    MOLECULE("3D 分子结构"),
    TACTICAL_WHEEL("3D 战术轮盘"),
    GAME_ASSIST("3D 游戏视角辅助")
}

/** 场景情绪：随对话播报 / 符号规划思考 / 执行完成切换核心光效与浮游刃阵列。 */
enum class Spatial3DMood { IDLE, LISTENING, THINKING, SPEAKING, DONE, ERROR }

data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    fun length(): Float = sqrt(x * x + y * y + z * z)
    /** P2-16：NaN / Infinity 全防御，任何非有限坐标都不允许进入网格。 */
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()
    fun normalized(): Vec3 {
        val l = length()
        return if (l < 1e-6f || !l.isFinite()) Vec3(0f, 0f, 0f) else Vec3(x / l, y / l, z / l)
    }
}

data class Vec2(val x: Float, val y: Float)

/** 投影结果：屏幕坐标 + 深度 + 透视缩放（供标签字号 / 命中半径自适应）。 */
data class Projected(val x: Float, val y: Float, val depth: Float, val scale: Float)

/** 顶点数组（x,y,z 连续）+ 三角形索引。 */
class Mesh(val positions: FloatArray, val indices: IntArray) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3

    fun bounds(): FloatArray {
        if (positions.isEmpty()) return floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var i = 0
        while (i + 2 < positions.size) {
            val x = positions[i]
            val y = positions[i + 1]
            val z = positions[i + 2]
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (z < minZ) minZ = z
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            if (z > maxZ) maxZ = z
            i += 3
        }
        return floatArrayOf(minX, minY, minZ, maxX, maxY, maxZ)
    }
}

/** 场景图节点：知识星云 / 数字孪生 / 思维状态图 / 分子原子共用。 */
data class SceneNode(
    val id: String,
    val label: String,
    val position: Vec3,
    val weight: Float = 1f
)

data class SceneEdge(val from: Int, val to: Int)

class SceneGraph(val nodes: List<SceneNode>, val edges: List<SceneEdge>)

/** 一次 draw call 的网格 + 颜色（GL 渲染器直接消费）。 */
data class RenderPart(
    val mesh: Mesh,
    val color: FloatArray,
    val emissive: Float = 0f,
    val alpha: Float = 1f,
    val additive: Boolean = false,
    /** 深空扫描波纹强度：只有地面能量光阵与光刃拖尾需要它。 */
    val glow: Float = 0f
)

/**
 * 4x4 列主序矩阵（与 OpenGL 一致，m[列*4+行]），纯数学、可单测。
 */
object Mat4 {

    fun identity(): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f
    )

    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (c in 0 until 4) {
            for (r in 0 until 4) {
                var s = 0f
                for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
                out[c * 4 + r] = s
            }
        }
        return out
    }

    fun rotateX(rad: Float): FloatArray {
        val c = cos(rad)
        val s = sin(rad)
        return floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, c, s, 0f,
            0f, -s, c, 0f,
            0f, 0f, 0f, 1f
        )
    }

    fun rotateY(rad: Float): FloatArray {
        val c = cos(rad)
        val s = sin(rad)
        return floatArrayOf(
            c, 0f, -s, 0f,
            0f, 1f, 0f, 0f,
            s, 0f, c, 0f,
            0f, 0f, 0f, 1f
        )
    }

    fun scale(s: Float): FloatArray = floatArrayOf(
        s, 0f, 0f, 0f,
        0f, s, 0f, 0f,
        0f, 0f, s, 0f,
        0f, 0f, 0f, 1f
    )

    fun translateZ(dz: Float): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, dz, 1f
    )

    fun perspective(fovDeg: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val f = 1f / tan(fovDeg * PI.toFloat() / 360f)
        val out = FloatArray(16)
        out[0] = f / if (aspect <= 0f) 1f else aspect
        out[5] = f
        out[10] = (far + near) / (near - far)
        out[11] = -1f
        out[14] = (2f * far * near) / (near - far)
        return out
    }
}

object Spatial3DEngine {

    /** 相机距离（世界单位）。 */
    const val CAMERA_DISTANCE = 4.6f

    /** 场景节点硬上限，防止异常数据把场景撑爆。 */
    const val MAX_NODES = 512

    /** P2-11：边表硬上限，配合无向去重，避免 35×35 全连接把网格撑爆。 */
    const val MAX_EDGES = 1024

    const val ZOOM_MIN = 0.35f
    const val ZOOM_MAX = 3.6f
    const val PITCH_LIMIT = 1.15f

    private val icoVertices = floatArrayOf(
        -1f, 1.618034f, 0f, 1f, 1.618034f, 0f, -1f, -1.618034f, 0f, 1f, -1.618034f, 0f,
        0f, -1f, 1.618034f, 0f, 1f, 1.618034f, 0f, -1f, -1.618034f, 0f, 1f, -1.618034f,
        1.618034f, 0f, -1f, 1.618034f, 0f, 1f, -1.618034f, 0f, -1f, -1.618034f, 0f, 1f
    )

    private val icoIndices = intArrayOf(
        0, 11, 5, 0, 5, 1, 0, 1, 7, 0, 7, 10, 0, 10, 11,
        1, 5, 9, 5, 11, 4, 11, 10, 2, 10, 7, 6, 7, 1, 8,
        3, 9, 4, 3, 4, 2, 3, 2, 6, 3, 6, 8, 3, 8, 9,
        4, 9, 5, 2, 4, 11, 6, 2, 10, 8, 6, 7, 9, 8, 1
    )

    // ------------------------------------------------------------ 程序化几何

    /** 正二十面体球（subdivisions=0 → 20 面，1 → 80 面），用于能量核心与原子球。 */
    fun icosphere(subdivisions: Int = 1, radius: Float = 1f): Mesh {
        var positions = icoVertices.copyOf()
        var indices = icoIndices.copyOf()
        repeat(subdivisions.coerceIn(0, 2)) {
            val pos = ArrayList<Float>(positions.size * 3)
            for (v in positions) pos.add(v)
            val idx = ArrayList<Int>(indices.size * 4)
            var t = 0
            while (t + 2 < indices.size) {
                val ia = indices[t]
                val ib = indices[t + 1]
                val ic = indices[t + 2]
                val a = Vec3(positions[ia * 3], positions[ia * 3 + 1], positions[ia * 3 + 2])
                val b = Vec3(positions[ib * 3], positions[ib * 3 + 1], positions[ib * 3 + 2])
                val c = Vec3(positions[ic * 3], positions[ic * 3 + 1], positions[ic * 3 + 2])
                val m1 = midpoint(a, b)
                val m2 = midpoint(b, c)
                val m3 = midpoint(c, a)
                val base = pos.size / 3
                for (v in floatArrayOf(m1.x, m1.y, m1.z, m2.x, m2.y, m2.z, m3.x, m3.y, m3.z)) pos.add(v)
                idx.add(ia); idx.add(base); idx.add(base + 2)
                idx.add(ib); idx.add(base + 1); idx.add(base)
                idx.add(ic); idx.add(base + 2); idx.add(base + 1)
                idx.add(base); idx.add(base + 1); idx.add(base + 2)
                t += 3
            }
            positions = pos.toFloatArray()
            indices = idx.toIntArray()
        }
        // 归一化到球面并按半径缩放
        var i = 0
        while (i + 2 < positions.size) {
            val n = Vec3(positions[i], positions[i + 1], positions[i + 2]).normalized() * radius
            positions[i] = n.x
            positions[i + 1] = n.y
            positions[i + 2] = n.z
            i += 3
        }
        return Mesh(positions, indices)
    }

    private fun midpoint(a: Vec3, b: Vec3): Vec3 =
        Vec3((a.x + b.x) / 2f, (a.y + b.y) / 2f, (a.z + b.z) / 2f).normalized()

    /** 六枚战术浮游刃：环绕双肩悬浮，随机相位由确定性哈希给出。 */
    /**
     * 六枚浮游刃（P2-17）。
     *
     * [clockMs] 传入实时时钟后，每枚刃按自己的相位独立悬浮 + 公转，
     * 不再是静止的一圈摆设；[mood] 影响公转快慢，做到情绪光效联动。
     */
    fun blades(count: Int = 6, orbit: Float = 1.62f, clockMs: Long = 0L, mood: Spatial3DMood = Spatial3DMood.IDLE): Mesh {
        val pos = ArrayList<Float>()
        val idx = ArrayList<Int>()
        val n = count.coerceIn(1, 24)
        val t = clockMs / 1000f
        // 思考时转得更快，休眠时几乎静止
        val speed = when (mood) {
            Spatial3DMood.THINKING -> 0.95f
            Spatial3DMood.SPEAKING -> 0.70f
            Spatial3DMood.ERROR -> 1.25f
            Spatial3DMood.LISTENING -> 0.55f
            Spatial3DMood.DONE -> 0.45f
            Spatial3DMood.IDLE -> 0.35f
        }
        for (i in 0 until n) {
            val phase = i * 2f * PI.toFloat() / n + t * speed * (0.8f + 0.1f * i)
            val cx = cos(phase) * orbit
            val cz = sin(phase) * orbit
            // 各自独立上下浮动，频率与相位都不同
            val cy = 0.34f + 0.16f * sin(t * (1.1f + 0.17f * i) + i * 0.9f)
            appendBox(pos, idx, cx, cy, cz, 0.10f, 0.36f, 0.035f, phase)
        }
        return Mesh(pos.toFloatArray(), idx.toIntArray())
    }

    private fun appendBox(
        pos: MutableList<Float>,
        idx: MutableList<Int>,
        cx: Float,
        cy: Float,
        cz: Float,
        hx: Float,
        hy: Float,
        hz: Float,
        rotY: Float
    ) {
        val base = pos.size / 3
        val ca = cos(rotY)
        val sa = sin(rotY)
        val corners = floatArrayOf(
            -hx, -hy, -hz, hx, -hy, -hz, hx, hy, -hz, -hx, hy, -hz,
            -hx, -hy, hz, hx, -hy, hz, hx, hy, hz, -hx, hy, hz
        )
        var i = 0
        while (i + 2 < corners.size) {
            val x = corners[i]
            val y = corners[i + 1]
            val z = corners[i + 2]
            pos.add(cx + x * ca + z * sa)
            pos.add(cy + y)
            pos.add(cz - x * sa + z * ca)
            i += 3
        }
        val faces = intArrayOf(
            0, 1, 2, 0, 2, 3, 4, 6, 5, 4, 7, 6,
            0, 4, 5, 0, 5, 1, 1, 5, 6, 1, 6, 2,
            2, 6, 7, 2, 7, 3, 3, 7, 4, 3, 4, 0
        )
        for (f in faces) idx.add(base + f)
    }

    /**
     * 程序化机甲建模积木：全部由三角面片拼装，不读取任何图片/模型文件。
     * 所有形状最终交给 [PartBuilder.build] 合并为可上传 GPU 的 [Mesh]。
     */
    private class PartBuilder {
        val pos = ArrayList<Float>()
        val idx = ArrayList<Int>()

        fun addVertex(v: Vec3): Int {
            val i = pos.size / 3
            pos.add(v.x); pos.add(v.y); pos.add(v.z)
            return i
        }

        fun tri(a: Int, b: Int, c: Int) {
            idx.add(a); idx.add(b); idx.add(c)
        }

        fun quad(a: Int, b: Int, c: Int, d: Int) {
            idx.add(a); idx.add(b); idx.add(c)
            idx.add(a); idx.add(c); idx.add(d)
        }

        private fun cross(a: Vec3, b: Vec3) =
            Vec3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x)

        private fun rot(v: Vec3, rx: Float, ry: Float, rz: Float): Vec3 {
            var x = v.x
            var y = v.y
            var z = v.z
            if (rx != 0f) {
                val c = cos(rx); val s = sin(rx)
                val ny = y * c - z * s
                val nz = y * s + z * c
                y = ny; z = nz
            }
            if (ry != 0f) {
                val c = cos(ry); val s = sin(ry)
                val nx = x * c + z * s
                val nz = -x * s + z * c
                x = nx; z = nz
            }
            if (rz != 0f) {
                val c = cos(rz); val s = sin(rz)
                val nx = x * c - y * s
                val ny = x * s + y * c
                x = nx; y = ny
            }
            return Vec3(x, y, z)
        }

        fun box(
            cx: Float, cy: Float, cz: Float,
            hx: Float, hy: Float, hz: Float,
            rx: Float = 0f, ry: Float = 0f, rz: Float = 0f
        ) {
            val base = pos.size / 3
            val corners = arrayOf(
                Vec3(-hx, -hy, -hz), Vec3(hx, -hy, -hz), Vec3(hx, hy, -hz), Vec3(-hx, hy, -hz),
                Vec3(-hx, -hy, hz), Vec3(hx, -hy, hz), Vec3(hx, hy, hz), Vec3(-hx, hy, hz)
            )
            val center = Vec3(cx, cy, cz)
            corners.forEach { addVertex(rot(it, rx, ry, rz) + center) }
            val faces = intArrayOf(
                0, 1, 2, 0, 2, 3, 4, 6, 5, 4, 7, 6,
                0, 4, 5, 0, 5, 1, 1, 5, 6, 1, 6, 2,
                2, 6, 7, 2, 7, 3, 3, 7, 4, 3, 4, 0
            )
            for (f in faces) idx.add(base + f)
        }

        /** 四棱台/锥台：底部 hx0×hz0，顶部 hx1×hz1，用于胸甲、头盔、肩甲等棱角块面。 */
        fun frustum(
            cx: Float, cy: Float, cz: Float,
            hx0: Float, hz0: Float, hx1: Float, hz1: Float, height: Float,
            rx: Float = 0f, ry: Float = 0f, rz: Float = 0f
        ) {
            val base = pos.size / 3
            val h = height / 2f
            val center = Vec3(cx, cy, cz)
            val local = arrayOf(
                Vec3(-hx0, -h, -hz0), Vec3(hx0, -h, -hz0), Vec3(hx0, -h, hz0), Vec3(-hx0, -h, hz0),
                Vec3(-hx1, h, -hz1), Vec3(hx1, h, -hz1), Vec3(hx1, h, hz1), Vec3(-hx1, h, hz1)
            )
            local.forEach { addVertex(rot(it, rx, ry, rz) + center) }
            quad(base, base + 1, base + 5, base + 4)
            quad(base + 1, base + 2, base + 6, base + 5)
            quad(base + 2, base + 3, base + 7, base + 6)
            quad(base + 3, base, base + 4, base + 7)
            quad(base + 4, base + 5, base + 6, base + 7)
            quad(base, base + 3, base + 2, base + 1)
        }

        /** 四棱尖锥：肩刺、头角、膝刺、浮游刃骨架。 */
        fun spike(baseCenter: Vec3, tip: Vec3, halfW: Float, halfD: Float, roll: Float = 0f) {
            val dir = (tip - baseCenter).normalized()
            if (dir.length() < 1e-5f) return
            val ref = if (abs(dir.y) > 0.9f) Vec3(1f, 0f, 0f) else Vec3(0f, 1f, 0f)
            var right = cross(dir, ref).normalized()
            var up = cross(right, dir).normalized()
            if (roll != 0f) {
                val c = cos(roll); val s = sin(roll)
                val r2 = right * c + up * s
                val u2 = up * c - right * s
                right = r2; up = u2
            }
            val base = pos.size / 3
            addVertex(baseCenter - right * halfW - up * halfD)
            addVertex(baseCenter + right * halfW - up * halfD)
            addVertex(baseCenter + right * halfW + up * halfD)
            addVertex(baseCenter - right * halfW + up * halfD)
            addVertex(tip)
            quad(base, base + 3, base + 2, base + 1)
            tri(base, base + 1, base + 4)
            tri(base + 1, base + 2, base + 4)
            tri(base + 2, base + 3, base + 4)
            tri(base + 3, base, base + 4)
        }

        /** 多棱柱肢体：从 a 到 b 渐缩，用于四肢、颈部、手指与机械连杆。 */
        fun limb(a: Vec3, b: Vec3, ra: Float, rb: Float, sides: Int = 4, roll: Float = 0f) {
            val dir = (b - a).normalized()
            if (dir.length() < 1e-5f) return
            val ref = if (abs(dir.y) > 0.9f) Vec3(1f, 0f, 0f) else Vec3(0f, 1f, 0f)
            val right = cross(dir, ref).normalized()
            val up = cross(right, dir).normalized()
            val n = sides.coerceIn(3, 12)
            val base = pos.size / 3
            for (ring in 0 until 2) {
                val center = if (ring == 0) a else b
                val radius = if (ring == 0) ra else rb
                for (i in 0 until n) {
                    val ang = 2f * PI.toFloat() * i / n + roll
                    addVertex(center + right * (cos(ang) * radius) + up * (sin(ang) * radius))
                }
            }
            for (i in 0 until n) {
                val j = (i + 1) % n
                quad(base + i, base + j, base + n + j, base + n + i)
            }
            val ca = addVertex(a)
            val cb = addVertex(b)
            for (i in 0 until n) {
                val j = (i + 1) % n
                tri(ca, base + j, base + i)
                tri(cb, base + n + i, base + n + j)
            }
        }

        /** 八面体/菱形结晶：浮游刃、关节球、拳头、核心装饰。 */
        fun octahedron(
            center: Vec3, rx: Float, ry: Float, rz: Float,
            rotX: Float = 0f, rotY: Float = 0f, rotZ: Float = 0f
        ) {
            val base = pos.size / 3
            val v = arrayOf(
                Vec3(rx, 0f, 0f), Vec3(-rx, 0f, 0f),
                Vec3(0f, ry, 0f), Vec3(0f, -ry, 0f),
                Vec3(0f, 0f, rz), Vec3(0f, 0f, -rz)
            )
            v.forEach { addVertex(rot(it, rotX, rotY, rotZ) + center) }
            val faces = arrayOf(
                intArrayOf(0, 2, 4), intArrayOf(4, 2, 1), intArrayOf(1, 2, 5), intArrayOf(5, 2, 0),
                intArrayOf(4, 3, 0), intArrayOf(1, 3, 4), intArrayOf(5, 3, 1), intArrayOf(0, 3, 5)
            )
            faces.forEach { f -> tri(base + f[0], base + f[1], base + f[2]) }
        }

        /** 圆环：胸口能量环、核心外环、光晕环。默认置于 XY 平面（面向 +Z）。 */
        fun torus(
            center: Vec3, majorR: Float, minorR: Float,
            segments: Int = 32, sides: Int = 6,
            rotX: Float = 0f, rotY: Float = 0f
        ) {
            val segs = segments.coerceIn(6, 96)
            val sd = sides.coerceIn(3, 16)
            val base = pos.size / 3
            for (i in 0 until segs) {
                val u = 2f * PI.toFloat() * i / segs
                val cu = cos(u); val su = sin(u)
                for (j in 0 until sd) {
                    val v = 2f * PI.toFloat() * j / sd
                    val rr = majorR + minorR * cos(v)
                    val p = Vec3(rr * cu, rr * su, minorR * sin(v))
                    addVertex(rot(p, rotX, rotY, 0f) + center)
                }
            }
            for (i in 0 until segs) {
                val i2 = (i + 1) % segs
                for (j in 0 until sd) {
                    val j2 = (j + 1) % sd
                    quad(base + i * sd + j, base + i2 * sd + j, base + i2 * sd + j2, base + i * sd + j2)
                }
            }
        }

        fun sphere(center: Vec3, radius: Float, subdivisions: Int = 0) {
            val mesh = Spatial3DEngine.icosphere(subdivisions.coerceIn(0, 2), radius)
            val base = pos.size / 3
            var i = 0
            while (i + 2 < mesh.positions.size) {
                addVertex(Vec3(mesh.positions[i], mesh.positions[i + 1], mesh.positions[i + 2]) + center)
                i += 3
            }
            for (v in mesh.indices) idx.add(base + v)
        }

        fun build(): Mesh = Mesh(pos.toFloatArray(), idx.toIntArray())
    }

    /** 环形全息情报墙：竖直环幕面板，板间留缝，形成「环形情报墙」。 */
    /**
     * 脚下深空全息能量光阵：多层同心扫描环 + 放射辐条 + 外圈刻度。
     * 全部落在同一平面，加色混合后配合着色器扫描波，形成「扫描波纹」动效。
     */
    fun scanDeck(
        rings: Int = 6,
        segments: Int = 72,
        baseRadius: Float = 1.85f,
        y: Float = -1.54f
    ): Mesh {
        val b = PartBuilder()
        val seg = segments.coerceIn(24, 128)
        val ringCount = rings.coerceIn(2, 10)
        for (r in 0 until ringCount) {
            val inner = baseRadius * (0.26f + r * 0.125f)
            val width = 0.028f + 0.010f * r
            val outer = inner + width
            val yRing = y + r * 0.0025f
            for (i in 0 until seg) {
                val a0 = 2f * PI.toFloat() * i / seg
                val a1 = 2f * PI.toFloat() * (i + 1) / seg
                val i0 = b.addVertex(Vec3(cos(a0) * inner, yRing, sin(a0) * inner))
                val i1 = b.addVertex(Vec3(cos(a1) * inner, yRing, sin(a1) * inner))
                val o1 = b.addVertex(Vec3(cos(a1) * outer, yRing, sin(a1) * outer))
                val o0 = b.addVertex(Vec3(cos(a0) * outer, yRing, sin(a0) * outer))
                b.quad(i0, i1, o1, o0)
            }
        }
        // 12 条放射辐条：从内圈指向外圈，末段收窄成锥形刻度
        val spokes = 12
        for (s in 0 until spokes) {
            val a = 2f * PI.toFloat() * s / spokes
            val ca = cos(a)
            val sa = sin(a)
            val nx = -sa * 0.0075f
            val nz = ca * 0.0075f
            val r0 = baseRadius * 0.30f
            val r1 = baseRadius * 0.95f
            val p0 = b.addVertex(Vec3(ca * r0 + nx, y + 0.001f, sa * r0 + nz))
            val p1 = b.addVertex(Vec3(ca * r0 - nx, y + 0.001f, sa * r0 - nz))
            val p2 = b.addVertex(Vec3(ca * r1 - nx * 1.6f, y + 0.001f, sa * r1 - nz * 1.6f))
            val p3 = b.addVertex(Vec3(ca * r1 + nx * 1.6f, y + 0.001f, sa * r1 + nz * 1.6f))
            b.quad(p0, p1, p2, p3)
        }
        return b.build()
    }

    /**
     * 六翼光刃的动态流光拖尾：每枚刃后方拖出三节逐渐变小的能量残影。
     * 与刃本体同相位运动，所以看上去像高速划空留下的光轨。
     */
    fun bladeTrails(clockMs: Long, perBlade: Int = 3, sides: Int = 2): Mesh {
        val b = PartBuilder()
        val t = clockMs / 1000f
        val shards = perBlade.coerceIn(1, 5)
        for (s in intArrayOf(-1, 1)) {
            val sf = s.toFloat()
            for (k in 0 until 3) {
                val bob = sin(t * 1.4f + k * 1.3f + (if (s > 0) 0.6f else 0f)) * 0.055f
                val sway = sin(t * 0.7f + k * 1.1f + (if (s > 0) 0.4f else 0f)) * 0.035f
                val cx = sf * (0.95f + k * 0.16f) + sway
                val cy = 1.42f - k * 0.36f + bob
                for (d in 1..shards) {
                    val scale = 1f - d * 0.24f
                    if (scale <= 0.1f) continue
                    val center = Vec3(
                        cx + sf * 0.035f * d,
                        cy - 0.030f * d,
                        -0.08f - k * 0.04f + 0.055f * d
                    )
                    b.octahedron(
                        center,
                        0.030f * scale,
                        0.20f * scale,
                        0.020f * scale,
                        rotZ = -sf * (0.18f + k * 0.05f),
                        rotY = sf * 0.25f
                    )
                }
            }
        }
        return if (sides > 0) b.build() else Mesh(FloatArray(0), IntArray(0))
    }

    fun ringWall(panels: Int = 18, radius: Float = 2.05f, height: Float = 1.15f): Mesh {
        val pos = ArrayList<Float>()
        val idx = ArrayList<Int>()
        val n = panels.coerceIn(3, 96)
        for (i in 0 until n) {
            val a0 = i * 2f * PI.toFloat() / n
            val a1 = (i + 0.82f) * 2f * PI.toFloat() / n
            val base = pos.size / 3
            val y0 = -height / 2
            val y1 = height / 2
            pos.add(cos(a0) * radius); pos.add(y0); pos.add(sin(a0) * radius)
            pos.add(cos(a1) * radius); pos.add(y0); pos.add(sin(a1) * radius)
            pos.add(cos(a1) * radius); pos.add(y1); pos.add(sin(a1) * radius)
            pos.add(cos(a0) * radius); pos.add(y1); pos.add(sin(a0) * radius)
            idx.add(base); idx.add(base + 1); idx.add(base + 2)
            idx.add(base); idx.add(base + 2); idx.add(base + 3)
        }
        return Mesh(pos.toFloatArray(), idx.toIntArray())
    }

    /** 战术轮盘：内环 + 外环 + slots 条径向刻度，全部程序化。 */
    fun tacticalWheel(slots: Int = 12, radius: Float = 1.55f): Mesh {
        val pos = ArrayList<Float>()
        val idx = ArrayList<Int>()
        val n = slots.coerceIn(4, 32)
        // 外环（水平面）
        for (i in 0 until n) {
            val a0 = i * 2f * PI.toFloat() / n
            val a1 = (i + 0.9f) * 2f * PI.toFloat() / n
            val base = pos.size / 3
            val r0 = radius
            val r1 = radius * 0.82f
            pos.add(cos(a0) * r0); pos.add(0f); pos.add(sin(a0) * r0)
            pos.add(cos(a1) * r0); pos.add(0f); pos.add(sin(a1) * r0)
            pos.add(cos(a1) * r1); pos.add(0f); pos.add(sin(a1) * r1)
            pos.add(cos(a0) * r1); pos.add(0f); pos.add(sin(a0) * r1)
            idx.add(base); idx.add(base + 1); idx.add(base + 2)
            idx.add(base); idx.add(base + 2); idx.add(base + 3)
        }
        // 径向刻度（短柱）
        for (i in 0 until n) {
            val a = i * 2f * PI.toFloat() / n
            appendBox(
                pos, idx,
                cos(a) * radius * 0.9f, 0.02f, sin(a) * radius * 0.9f,
                0.09f, 0.02f, 0.012f, a
            )
        }
        // 中央枢纽
        val core = icosphere(0, 0.22f)
        val base = pos.size / 3
        for (v in core.positions) pos.add(v)
        for (i in core.indices) idx.add(base + i)
        return Mesh(pos.toFloatArray(), idx.toIntArray())
    }

    // ------------------------------------------------------------ 场景图

    /** 知识星云：斐波那契球均匀撒点 + 环形/跨环连线。 */
    fun nebula(count: Int = 96, radius: Float = 2.25f): SceneGraph {
        val n = count.coerceIn(8, MAX_NODES)
        val nodes = ArrayList<SceneNode>(n)
        val golden = PI.toFloat() * (3f - sqrt(5f))
        for (i in 0 until n) {
            val y = 1f - (i / (n - 1f)) * 2f
            val r = sqrt(max(0f, 1f - y * y))
            val theta = golden * i
            nodes.add(
                SceneNode(
                    "n$i",
                    "知识节点 $i",
                    Vec3(cos(theta) * r * radius, y * radius * 0.86f, sin(theta) * r * radius)
                )
            )
        }
        val edges = ArrayList<SceneEdge>(n * 2)
        for (i in 0 until n) {
            edges.add(SceneEdge(i, (i + 1) % n))
            if (i % 3 == 0) edges.add(SceneEdge(i, (i + 7) % n))
        }
        return SceneGraph(nodes, edges)
    }

    /** 数字孪生空间：中心为影子中枢，四周为已连接设备节点。 */
    fun twinSpace(labels: List<String>): SceneGraph {
        val list = labels.map { it.trim() }.filter { it.isNotEmpty() }
            .take(MAX_NODES - 1)
            .ifEmpty { listOf("Home Assistant", "MQTT 网关", "ROS2 节点", "桌面端 HID") }
        val nodes = ArrayList<SceneNode>(list.size + 1)
        nodes.add(SceneNode("hub", "影子中枢", Vec3(0f, 0f, 0f), 1.4f))
        list.forEachIndexed { i, label ->
            val a = i * 2f * PI.toFloat() / list.size
            val rad = 1.75f + (i % 3) * 0.32f
            nodes.add(
                SceneNode(
                    "dev$i", label,
                    Vec3(cos(a) * rad, 0.3f * sin(a * 2f), sin(a) * rad), 1f
                )
            )
        }
        val edges = list.indices.map { SceneEdge(0, it + 1) }
        return SceneGraph(nodes, edges)
    }

    /** 3D 立体思维状态图：UiWorldModel 节点按球面排布，按真实连线建边。 */
    fun worldGraph(labels: List<String>, links: List<Pair<Int, Int>> = emptyList()): SceneGraph {
        val list = labels.map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_NODES)
        if (list.isEmpty()) return SceneGraph(emptyList(), emptyList())
        val nodes = ArrayList<SceneNode>(list.size)
        val golden = PI.toFloat() * (3f - sqrt(5f))
        for (i in list.indices) {
            val t = if (list.size == 1) 0.5f else i / (list.size - 1f)
            val y = 1f - t * 2f
            val r = sqrt(max(0f, 1f - y * y))
            val theta = golden * i
            nodes.add(
                SceneNode(
                    "w$i", list[i],
                    Vec3(cos(theta) * r * 1.9f, y * 1.5f, sin(theta) * r * 1.9f)
                )
            )
        }
        val edges = ArrayList<SceneEdge>()
        links.forEach { (a, b) ->
            if (a in list.indices && b in list.indices && a != b) edges.add(SceneEdge(a, b))
        }
        if (edges.isEmpty()) {
            for (i in 0 until list.size - 1) edges.add(SceneEdge(i, i + 1))
        }
        return SceneGraph(nodes, edges)
    }

    /** 化学式计数（H2O / C6H12O6 / Na2CO3 等）。 */
    /**
     * 化学式原子计数（2.1.1 P1-3）。
     *
     * 支持递归括号展开：Ca(OH)2 → Ca=1, O=2, H=2；Al2(SO4)3 → Al=2, S=3, O=12。
     * 过滤空括号与 0 下标，单个元素原子数钳制在 1..200，避免 [(O)999999] 之类爆节点。
     */
    fun formulaCounts(formula: String): Map<String, Int> {
        val clean = formula.replace(Regex("\\s+"), "")
        if (clean.isEmpty()) return emptyMap()
        val (counts, end) = parseFormulaGroup(clean, 0)
        if (end <= 0) return emptyMap()
        val out = LinkedHashMap<String, Int>()
        counts.forEach { (el, n) ->
            if (n > 0) out[el] = n.coerceIn(1, 200)
        }
        return out
    }

    /** 递归下降解析：返回（元素计数, 结束下标）；遇到 ')' 或 ']' 即返回，交给上层乘系数。 */
    private fun parseFormulaGroup(text: String, from: Int): Pair<Map<String, Int>, Int> {
        val counts = LinkedHashMap<String, Int>()
        var i = from
        while (i < text.length) {
            val c = text[i]
            when {
                c == '(' || c == '[' -> {
                    val (sub, next) = parseFormulaGroup(text, i + 1)
                    // 括号后的倍数：Ca(OH)2
                    var k = next
                    while (k < text.length && text[k].isDigit()) k++
                    val mult = if (k > next) text.substring(next, k).toIntOrNull() ?: 1 else 1
                    sub.forEach { (el, n) -> counts[el] = (counts[el] ?: 0) + n * mult }
                    i = k
                }
                c == ')' || c == ']' -> {
                    // 括号后的倍数在「闭合处」消费：Ca(OH)2 的 2 必须乘到括号内所有元素上
                    var k = i + 1
                    while (k < text.length && text[k].isDigit()) k++
                    val mult = if (k > i + 1) text.substring(i + 1, k).toIntOrNull() ?: 1 else 1
                    if (mult <= 1) return counts to i
                    val scaled = LinkedHashMap<String, Int>()
                    counts.forEach { (el, n) -> scaled[el] = n * mult }
                    return scaled to k
                }
                c.isUpperCase() -> {
                    var j = i + 1
                    while (j < text.length && text[j].isLowerCase()) j++
                    val el = text.substring(i, j)
                    var k = j
                    while (k < text.length && text[k].isDigit()) k++
                    val n = if (k > j) text.substring(j, k).toIntOrNull() ?: 1 else 1
                    counts[el] = (counts[el] ?: 0) + n
                    i = k
                }
                else -> i++
            }
        }
        return counts to i
    }

    /** 分子结构：每个原子是球，化学键连到第一个原子（可旋转拆解的立体模型）。 */
    fun molecule(formula: String): SceneGraph {
        val counts = formulaCounts(formula)
        if (counts.isEmpty()) return SceneGraph(emptyList(), emptyList())
        val nodes = ArrayList<SceneNode>()
        var elementIndex = 0
        val total = counts.values.sum().coerceAtLeast(1)
        for ((el, count) in counts) {
            val phase = elementIndex * 2f * PI.toFloat() / counts.size
            val radiusByElement = 0.55f + elementIndex * 0.34f
            for (k in 0 until count) {
                val a = phase + k * 2f * PI.toFloat() / count
                val y = if (k % 2 == 0) 1f else -1f
                val r = radiusByElement * (0.85f + 0.15f * ((k % 3) / 3f))
                nodes.add(
                    SceneNode(
                        "$el$k", el,
                        Vec3(cos(a) * r, y * 0.22f * (1f + elementIndex * 0.2f), sin(a) * r),
                        if (el == "C") 1.2f else 1f
                    )
                )
            }
            elementIndex++
        }
        val trimmed = nodes.take(min(nodes.size, MAX_NODES))
        val edges = (1 until trimmed.size).map { SceneEdge(0, it) }
        // total 仅用于保持确定性口径，避免空分子的退化分支
        if (trimmed.isEmpty() || total <= 0) return SceneGraph(emptyList(), emptyList())
        return SceneGraph(trimmed, edges)
    }

    /** 把场景图展开成可绘制的球 + 连线网格（P2-11：悬空边过滤 + 无向去重 + 边表上限 1024）。 */
    fun graphMesh(
        graph: SceneGraph,
        nodeRadius: Float = 0.10f,
        edgeThickness: Float = 0.018f
    ): Mesh {
        val pos = ArrayList<Float>()
        val idx = ArrayList<Int>()
        if (graph.nodes.isEmpty()) return Mesh(FloatArray(0), IntArray(0))
        val sphere = icosphere(0, 1f)
        for (node in graph.nodes.take(MAX_NODES)) {
            if (!node.position.isFinite()) continue
            val r = nodeRadius * max(0.6f, node.weight)
            val base = pos.size / 3
            var i = 0
            while (i + 2 < sphere.positions.size) {
                pos.add(node.position.x + sphere.positions[i] * r)
                pos.add(node.position.y + sphere.positions[i + 1] * r)
                pos.add(node.position.z + sphere.positions[i + 2] * r)
                i += 3
            }
            for (v in sphere.indices) idx.add(base + v)
        }
        val seen = HashSet<Long>(graph.edges.size * 2)
        var drawn = 0
        for (edge in graph.edges) {
            if (drawn >= MAX_EDGES) break
            if (edge.from == edge.to) continue
            val a = graph.nodes.getOrNull(edge.from)?.position ?: continue
            val b = graph.nodes.getOrNull(edge.to)?.position ?: continue
            if (!a.isFinite() || !b.isFinite()) continue
            val lo = minOf(edge.from, edge.to)
            val hi = maxOf(edge.from, edge.to)
            val key = (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)
            if (!seen.add(key)) continue
            appendSegment(pos, idx, a, b, edgeThickness)
            drawn++
        }
        return Mesh(pos.toFloatArray(), idx.toIntArray())
    }

    private fun appendSegment(
        pos: MutableList<Float>,
        idx: MutableList<Int>,
        a: Vec3,
        b: Vec3,
        thickness: Float
    ) {
        val dir = (b - a).normalized()
        if (dir.length() < 1e-5f) return
        val up = if (abs(dir.y) > 0.9f) Vec3(1f, 0f, 0f) else Vec3(0f, 1f, 0f)
        val side = cross(dir, up).normalized() * thickness
        val up2 = cross(side, dir).normalized() * thickness
        val base = pos.size / 3
        val corners = arrayOf(
            a + side + up2, a - side + up2, a - side - up2, a + side - up2,
            b + side + up2, b - side + up2, b - side - up2, b + side - up2
        )
        for (c in corners) {
            pos.add(c.x)
            pos.add(c.y)
            pos.add(c.z)
        }
        val faces = intArrayOf(
            0, 1, 2, 0, 2, 3, 4, 6, 5, 4, 7, 6,
            0, 4, 5, 0, 5, 1, 1, 5, 6, 1, 6, 2,
            2, 6, 7, 2, 7, 3, 3, 7, 4, 3, 4, 0
        )
        for (f in faces) idx.add(base + f)
    }

    private fun cross(a: Vec3, b: Vec3): Vec3 =
        Vec3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x)

    // ------------------------------------------------------------ 投影 / 相机

    /**
     * 透视投影：绕 Y / X 旋转后按焦距投影到屏幕。
     * 返回 null 表示该点位于相机背后（调用方应丢弃或做裁剪）。
     */
    fun project(
        p: Vec3,
        rotY: Float,
        rotX: Float,
        zoom: Float,
        width: Int,
        height: Int,
        fovDeg: Float = 52f
    ): Projected? {
        // P2-16：NaN / Infinity 全防御（相机抖动或坏数据不再产生屏幕外的幽灵节点）
        if (!p.isFinite() || !rotY.isFinite() || !rotX.isFinite() || !zoom.isFinite()) return null
        val cy = cos(rotY)
        val sy = sin(rotY)
        val x1 = p.x * cy + p.z * sy
        val z1 = -p.x * sy + p.z * cy
        val cx = cos(rotX)
        val sx = sin(rotX)
        val y2 = p.y * cx - z1 * sx
        val z2 = p.y * sx + z1 * cx + CAMERA_DISTANCE
        if (z2 <= 0.08f || !z2.isFinite() || !x1.isFinite() || !y2.isFinite()) return null
        val f = 1f / tan(fovDeg * PI.toFloat() / 360f)
        val ndcX = (x1 * f / z2) * zoom
        val ndcY = (y2 * f / z2) * zoom
        if (!ndcX.isFinite() || !ndcY.isFinite()) return null
        return Projected(
            (ndcX * 0.5f + 0.5f) * width,
            (0.5f - ndcY * 0.5f) * height,
            z2,
            f / z2
        )
    }

    /** 相机姿态：360° 自由旋转（偏航不限、俯仰夹紧）+ 双指缩放。 */
    data class Camera(
        val rotY: Float = 0.6f,
        val rotX: Float = 0.18f,
        val zoom: Float = 1f
    ) {
        fun rotated(dRotY: Float, dRotX: Float): Camera =
            copy(
                rotY = normalizeAngle(rotY + dRotY),
                rotX = (rotX + dRotX).coerceIn(-PITCH_LIMIT, PITCH_LIMIT)
            )

        fun zoomed(factor: Float): Camera =
            copy(zoom = (zoom * factor).coerceIn(ZOOM_MIN, ZOOM_MAX))

        fun mvp(aspect: Float): FloatArray {
            val proj = Mat4.perspective(52f, aspect, 0.1f, 120f)
            val view = Mat4.translateZ(-CAMERA_DISTANCE)
            val model = Mat4.multiply(Mat4.rotateX(rotX), Mat4.rotateY(rotY))
            return Mat4.multiply(proj, Mat4.multiply(view, Mat4.multiply(Mat4.scale(zoom), model)))
        }
    }

    private fun normalizeAngle(a: Float): Float {
        var v = a % (2f * PI.toFloat())
        if (v > PI.toFloat()) v -= 2f * PI.toFloat()
        if (v < -PI.toFloat()) v += 2f * PI.toFloat()
        return v
    }

    // ------------------------------------------------------------ 情绪 / 呼吸 / 浮游刃

    /** 不同情绪下能量核心的呼吸周期（毫秒）：思考快、待机慢。 */
    fun breathPeriodMs(mood: Spatial3DMood): Long = when (mood) {
        Spatial3DMood.THINKING -> 900L
        Spatial3DMood.SPEAKING -> 620L
        Spatial3DMood.LISTENING -> 1200L
        Spatial3DMood.DONE -> 1500L
        Spatial3DMood.ERROR -> 480L
        Spatial3DMood.IDLE -> 2600L
    }

    /** 呼吸强度 0..1：胸口幽蓝能量核心随语音与思考节奏闪烁。 */
    fun breathIntensity(tMillis: Long, mood: Spatial3DMood): Float {
        val period = breathPeriodMs(mood).toFloat()
        val phase = (tMillis % period.toLong()).toFloat() / period
        val raw = (sin(phase * 2f * PI.toFloat() - PI.toFloat() / 2f) + 1f) / 2f
        // 思考/错误时叠加一个更快的二次谐波，形成"心跳加速"的观感
        return if (mood == Spatial3DMood.THINKING || mood == Spatial3DMood.ERROR) {
            (raw * 0.72f + ((sin(phase * 6f * PI.toFloat()) + 1f) / 2f) * 0.28f).coerceIn(0f, 1f)
        } else {
            raw.coerceIn(0f, 1f)
        }
    }

    /** 核心光效颜色（RGB）：待机幽蓝 → 思考紫青 → 完成翠绿 → 错误赤红。 */
    fun coreColor(mood: Spatial3DMood, intensity: Float): FloatArray {
        val base = when (mood) {
            Spatial3DMood.IDLE -> floatArrayOf(0.16f, 0.62f, 1.0f)
            Spatial3DMood.LISTENING -> floatArrayOf(0.24f, 0.80f, 1.0f)
            Spatial3DMood.THINKING -> floatArrayOf(0.62f, 0.42f, 1.0f)
            Spatial3DMood.SPEAKING -> floatArrayOf(0.30f, 0.92f, 0.98f)
            Spatial3DMood.DONE -> floatArrayOf(0.36f, 1.0f, 0.62f)
            Spatial3DMood.ERROR -> floatArrayOf(1.0f, 0.32f, 0.30f)
        }
        val k = 0.55f + 0.45f * intensity.coerceIn(0f, 1f)
        return floatArrayOf(base[0] * k, base[1] * k, base[2] * k)
    }

    /** 浮游刃轨道：返回角度与垂直律动（六枚各自相位错开）。 */
    fun bladeOrbit(tMillis: Long, index: Int, count: Int): Pair<Float, Float> {
        val n = count.coerceAtLeast(1)
        val base = index * 2f * PI.toFloat() / n
        val speed = 0.00042f
        val angle = base + tMillis * speed
        val bob = sin(tMillis * 0.0016f + index * 0.9f) * 0.12f
        return angle to bob
    }

    /** 情绪判定：对话/思考/完成 → 场景光效状态。 */
    fun moodOf(thinking: Boolean, speaking: Boolean, lastError: Boolean = false, done: Boolean = false): Spatial3DMood =
        when {
            lastError -> Spatial3DMood.ERROR
            thinking -> Spatial3DMood.THINKING
            speaking -> Spatial3DMood.SPEAKING
            done -> Spatial3DMood.DONE
            else -> Spatial3DMood.IDLE
        }

    // ------------------------------------------------------------ 帧率自适应省电

    /** 按实测 FPS 给出每帧可用的细分步数（越低越省）。 */
    fun adaptiveSteps(fps: Float): Int = when {
        fps >= 52f -> 96
        fps >= 40f -> 72
        fps >= 28f -> 48
        fps >= 18f -> 32
        else -> 20
    }

    /** 低帧率时跳过浮游刃等高开销图层。 */
    fun shouldSkipBlades(fps: Float): Boolean = fps in 0.1f..23.9f

    // ------------------------------------------------------------ 命中测试

    /** 屏幕点击 → 最近的 3D 节点（半径像素判定，返回 -1 表示未命中）。 */
    fun hitTest(
        projected: List<Projected?>,
        x: Float,
        y: Float,
        radiusPx: Float = 42f
    ): Int {
        var best = -1
        var bestDist = radiusPx * radiusPx
        for (i in projected.indices) {
            val p = projected[i] ?: continue
            val dx = p.x - x
            val dy = p.y - y
            val d = dx * dx + dy * dy
            if (d <= bestDist) {
                bestDist = d
                best = i
            }
        }
        return best
    }

    /** 战术轮盘节点：把真实能力卡/技能名均匀摆在轮盘外圈，供点击命中。 */
    fun wheelNodes(labels: List<String>, radius: Float = 1.45f): SceneGraph {
        val list = labels.map { it.trim() }.filter { it.isNotEmpty() }.take(64)
        if (list.isEmpty()) return SceneGraph(emptyList(), emptyList())
        val nodes = list.mapIndexed { i, label ->
            val a = i * 2f * PI.toFloat() / list.size
            SceneNode("w$i", label, Vec3(cos(a) * radius, 0.04f, sin(a) * radius))
        }
        return SceneGraph(nodes, emptyList())
    }

    /**
     * 2.1.1 P0-1：命中测试与渲染共用同一份场景图。
     * ARMOR / GAME_ASSIST 没有可点击节点，返回空图。
     */
    fun sceneGraphFor(
        mode: Spatial3DMode,
        labels: List<String> = emptyList(),
        links: List<Pair<Int, Int>> = emptyList()
    ): SceneGraph = when (mode) {
        Spatial3DMode.WORLD_MODEL -> worldGraph(labels, links)
        Spatial3DMode.TWIN_SPACE -> twinSpace(labels)
        Spatial3DMode.INTEL_WALL -> twinSpace(labels)
        Spatial3DMode.NEBULA -> if (labels.size >= 8) worldGraph(labels, links) else nebula(96)
        Spatial3DMode.MOLECULE -> molecule(labels.firstOrNull() ?: "C6H12O6")
        Spatial3DMode.TACTICAL_WHEEL -> wheelNodes(labels)
        Spatial3DMode.AVATAR, Spatial3DMode.ARMOR, Spatial3DMode.GAME_ASSIST -> SceneGraph(emptyList(), emptyList())
    }

    /** 批量投影（供 UI 画标签、命中测试复用同一份结果）。 */
    fun projectGraph(
        graph: SceneGraph,
        camera: Camera,
        width: Int,
        height: Int
    ): List<Projected?> = graph.nodes.map { project(it.position, camera.rotY, camera.rotX, camera.zoom, width, height) }

    // ------------------------------------------------------------ 场景装配

    /**
     * 数字生命 · 黑曜机神：全程序化人形机甲（零图片 / 零模型文件）。
     * 黑曜棱面战甲 + 青蓝胸核 + 紫色能量纹路 + 六枚浮游刃 + 星空/行星/陨石台。
     * 所有顶点由 [PartBuilder] 实时拼装，随 [clockMs] 驱动呼吸、浮游刃与核心脉冲。
     */
    private fun buildMechaScene(clockMs: Long, mood: Spatial3DMood): List<RenderPart> {
        val obsidian = floatArrayOf(0.075f, 0.092f, 0.145f)
        val edgeBlue = floatArrayOf(0.20f, 0.31f, 0.50f)
        val violet = floatArrayOf(0.43f, 0.22f, 0.80f)
        val cyan = floatArrayOf(0.16f, 0.80f, 1.0f)
        val bladeBlue = floatArrayOf(0.22f, 0.50f, 0.95f)
        val rockColor = floatArrayOf(0.10f, 0.11f, 0.14f)
        val planetColor = floatArrayOf(0.20f, 0.25f, 0.38f)
        val starColor = floatArrayOf(0.78f, 0.88f, 1.0f)

        val core = PartBuilder()
        val armor = PartBuilder()
        val steel = PartBuilder()
        val energyViolet = PartBuilder()
        val energyCyan = PartBuilder()
        val blade = PartBuilder()
        val bladeCore = PartBuilder()
        val ground = PartBuilder()
        val planet = PartBuilder()
        val stars = PartBuilder()
        val glow = PartBuilder()
        val nebula = PartBuilder()
        val trail = PartBuilder()

        // ---------------- 躯干 / 胸甲 / 腹部 / 骨盆
        armor.frustum(0f, 0.79f, 0f, 0.25f, 0.15f, 0.43f, 0.21f, 0.42f)
        armor.frustum(0f, 0.51f, 0f, 0.19f, 0.12f, 0.25f, 0.14f, 0.12f)
        armor.frustum(0f, 0.40f, 0f, 0.17f, 0.115f, 0.19f, 0.12f, 0.10f)
        armor.frustum(0f, 0.30f, 0f, 0.19f, 0.13f, 0.21f, 0.14f, 0.10f)
        armor.frustum(0f, 0.15f, 0f, 0.21f, 0.14f, 0.26f, 0.16f, 0.20f)
        steel.box(0f, 0.31f, 0f, 0.22f, 0.025f, 0.15f)
        energyViolet.box(0f, 0.59f, 0.135f, 0.022f, 0.11f, 0.015f)
        energyCyan.octahedron(Vec3(0f, 0.31f, 0.178f), 0.035f, 0.052f, 0.018f)
        armor.frustum(0f, 0.66f, 0.15f, 0.065f, 0.045f, 0.04f, 0.035f, 0.24f, rx = -0.05f)

        // 胸口能量核心 + 双层能量环 + 柔光晕
        core.sphere(Vec3(0f, 0.86f, 0.255f), 0.105f, 1)
        energyCyan.torus(Vec3(0f, 0.86f, 0.245f), 0.145f, 0.018f, 32, 6)
        energyViolet.torus(Vec3(0f, 0.86f, 0.235f), 0.205f, 0.010f, 32, 6)
        glow.sphere(Vec3(0f, 0.86f, 0.245f), 0.185f, 0)

        for (s in intArrayOf(-1, 1)) {
            val sf = s.toFloat()

            // 胸甲左右叶与冰蓝镶边
            armor.frustum(
                sf * 0.20f, 0.84f, 0.145f,
                0.17f, 0.065f, 0.09f, 0.10f, 0.24f,
                rz = -sf * 0.18f, ry = sf * 0.20f
            )
            steel.frustum(
                sf * 0.24f, 0.90f, 0.185f,
                0.11f, 0.035f, 0.045f, 0.045f, 0.14f,
                rz = -sf * 0.24f, ry = sf * 0.22f
            )
            energyViolet.box(
                sf * 0.12f, 0.66f, 0.17f, 0.016f, 0.13f, 0.012f,
                rz = -sf * 0.22f
            )
            energyCyan.box(
                sf * 0.17f, 0.74f, 0.19f, 0.012f, 0.07f, 0.010f,
                rz = -sf * 0.42f
            )

            // 高领护颈
            armor.box(sf * 0.17f, 1.07f, -0.01f, 0.075f, 0.10f, 0.085f, rz = sf * 0.28f, rx = -0.10f)
            steel.box(sf * 0.20f, 1.10f, 0.03f, 0.022f, 0.075f, 0.06f, rz = sf * 0.28f)

            // 巨型棱面肩甲 + 外挑肩刺
            armor.octahedron(Vec3(sf * 0.50f, 0.88f, 0f), 0.10f, 0.10f, 0.11f)
            armor.frustum(
                sf * 0.60f, 1.00f, 0f,
                0.22f, 0.21f, 0.11f, 0.11f, 0.24f,
                rz = -sf * 0.35f, ry = sf * 0.10f
            )
            armor.frustum(
                sf * 0.68f, 0.90f, 0.03f,
                0.15f, 0.18f, 0.08f, 0.10f, 0.16f,
                rz = -sf * 0.55f
            )
            steel.box(sf * 0.70f, 1.07f, 0.04f, 0.035f, 0.16f, 0.05f, rz = -sf * 0.50f)
            armor.spike(Vec3(sf * 0.66f, 1.03f, 0f), Vec3(sf * 0.96f, 1.28f, -0.02f), 0.10f, 0.08f)
            steel.spike(Vec3(sf * 0.72f, 1.06f, 0.01f), Vec3(sf * 0.99f, 1.24f, 0f), 0.035f, 0.03f)
            armor.spike(Vec3(sf * 0.76f, 0.90f, 0f), Vec3(sf * 0.93f, 0.72f, 0f), 0.06f, 0.05f)

            // 上臂 / 肘 / 前臂护甲 / 拳头
            armor.limb(Vec3(sf * 0.55f, 0.86f, 0f), Vec3(sf * 0.65f, 0.50f, 0.02f), 0.12f, 0.095f, 6)
            steel.box(sf * 0.59f, 0.70f, 0.09f, 0.055f, 0.12f, 0.028f, rz = -sf * 0.12f)
            energyViolet.box(sf * 0.615f, 0.69f, 0.115f, 0.012f, 0.09f, 0.012f, rz = -sf * 0.12f)
            armor.octahedron(Vec3(sf * 0.66f, 0.46f, 0.03f), 0.10f, 0.10f, 0.11f)
            armor.limb(Vec3(sf * 0.67f, 0.44f, 0.04f), Vec3(sf * 0.72f, 0.05f, 0.12f), 0.13f, 0.10f, 6)
            armor.frustum(
                sf * 0.71f, 0.25f, 0.11f,
                0.16f, 0.17f, 0.10f, 0.11f, 0.30f,
                rz = -sf * 0.08f
            )
            steel.box(sf * 0.835f, 0.27f, 0.09f, 0.026f, 0.15f, 0.065f)
            energyCyan.box(sf * 0.71f, 0.29f, 0.225f, 0.014f, 0.11f, 0.012f)
            armor.spike(Vec3(sf * 0.81f, 0.20f, 0.03f), Vec3(sf * 0.98f, -0.06f, -0.02f), 0.058f, 0.038f)
            armor.octahedron(Vec3(sf * 0.72f, -0.04f, 0.16f), 0.12f, 0.11f, 0.13f)
            steel.box(sf * 0.72f, 0.01f, 0.25f, 0.09f, 0.026f, 0.026f)

            // 髋关节 / 侧裙甲 / 腿甲 / 膝刺 / 战靴
            armor.octahedron(Vec3(sf * 0.19f, 0.10f, 0f), 0.10f, 0.10f, 0.11f)
            armor.frustum(
                sf * 0.31f, 0.06f, 0.02f,
                0.09f, 0.14f, 0.05f, 0.10f, 0.30f,
                rz = -sf * 0.20f
            )
            steel.box(sf * 0.36f, 0.02f, 0.07f, 0.02f, 0.13f, 0.06f, rz = -sf * 0.20f)
            energyViolet.box(sf * 0.35f, 0.03f, 0.135f, 0.012f, 0.09f, 0.01f, rz = -sf * 0.20f)
            armor.limb(Vec3(sf * 0.20f, 0.06f, 0f), Vec3(sf * 0.25f, -0.55f, 0.02f), 0.16f, 0.125f, 6)
            armor.frustum(
                sf * 0.25f, -0.24f, 0.10f,
                0.13f, 0.10f, 0.09f, 0.08f, 0.50f,
                rx = 0.03f
            )
            steel.box(sf * 0.34f, -0.25f, 0.06f, 0.022f, 0.20f, 0.055f)
            energyViolet.box(sf * 0.25f, -0.26f, 0.178f, 0.018f, 0.16f, 0.012f)
            armor.octahedron(Vec3(sf * 0.25f, -0.64f, 0.10f), 0.11f, 0.10f, 0.13f)
            armor.spike(Vec3(sf * 0.25f, -0.60f, 0.16f), Vec3(sf * 0.25f, -0.48f, 0.27f), 0.07f, 0.05f)
            steel.box(sf * 0.25f, -0.67f, 0.20f, 0.07f, 0.022f, 0.025f)
            armor.limb(Vec3(sf * 0.26f, -0.70f, 0.02f), Vec3(sf * 0.27f, -1.27f, 0.04f), 0.16f, 0.11f, 6)
            armor.frustum(
                sf * 0.27f, -0.98f, 0.11f,
                0.13f, 0.11f, 0.09f, 0.08f, 0.52f,
                rx = -0.04f
            )
            steel.box(sf * 0.27f, -0.98f, 0.19f, 0.022f, 0.22f, 0.02f)
            energyViolet.box(sf * 0.27f, -0.96f, 0.18f, 0.015f, 0.18f, 0.012f)
            energyCyan.octahedron(Vec3(sf * 0.27f, -0.80f, 0.195f), 0.028f, 0.04f, 0.016f)
            armor.octahedron(Vec3(sf * 0.27f, -1.30f, 0.05f), 0.10f, 0.08f, 0.11f)
            armor.frustum(
                sf * 0.27f, -1.43f, 0.10f,
                0.13f, 0.20f, 0.10f, 0.14f, 0.24f
            )
            armor.frustum(
                sf * 0.27f, -1.47f, 0.28f,
                0.11f, 0.12f, 0.08f, 0.05f, 0.12f
            )
            steel.box(sf * 0.27f, -1.56f, 0.14f, 0.14f, 0.018f, 0.24f)
            energyCyan.box(sf * 0.27f, -1.40f, 0.37f, 0.06f, 0.012f, 0.012f)

            // 背部翼鳍
            armor.spike(Vec3(sf * 0.28f, 0.96f, -0.20f), Vec3(sf * 0.55f, 1.38f, -0.42f), 0.085f, 0.055f)
            steel.spike(Vec3(sf * 0.30f, 0.98f, -0.21f), Vec3(sf * 0.49f, 1.28f, -0.37f), 0.028f, 0.022f)
        }

        // 前腰垂甲
        armor.frustum(0f, -0.02f, 0.15f, 0.08f, 0.04f, 0.06f, 0.03f, 0.32f, rx = 0.08f)
        energyViolet.box(0f, -0.04f, 0.195f, 0.015f, 0.12f, 0.02f, rx = 0.08f)

        // ---------------- 头部 / 面甲 / V 形青光眼 / 头角
        armor.limb(Vec3(0f, 1.08f, 0f), Vec3(0f, 1.18f, 0f), 0.075f, 0.07f, 8)
        armor.frustum(0f, 1.31f, 0.02f, 0.13f, 0.14f, 0.16f, 0.15f, 0.24f)
        armor.frustum(0f, 1.45f, 0.0f, 0.07f, 0.10f, 0.03f, 0.06f, 0.10f)
        armor.frustum(0f, 1.24f, 0.10f, 0.08f, 0.08f, 0.12f, 0.10f, 0.13f)
        for (s in intArrayOf(-1, 1)) {
            val sf = s.toFloat()
            armor.box(sf * 0.13f, 1.28f, 0.06f, 0.035f, 0.08f, 0.09f, rz = sf * 0.15f)
            steel.box(sf * 0.145f, 1.28f, 0.10f, 0.018f, 0.062f, 0.02f, rz = sf * 0.15f)
            energyCyan.box(sf * 0.065f, 1.315f, 0.158f, 0.060f, 0.013f, 0.012f, rz = sf * 0.32f)
            armor.spike(Vec3(sf * 0.13f, 1.40f, -0.01f), Vec3(sf * 0.40f, 1.66f, -0.12f), 0.06f, 0.045f)
            armor.spike(Vec3(sf * 0.05f, 1.46f, 0f), Vec3(sf * 0.14f, 1.72f, -0.06f), 0.035f, 0.03f)
            steel.spike(Vec3(sf * 0.15f, 1.42f, 0.02f), Vec3(sf * 0.33f, 1.58f, -0.06f), 0.022f, 0.018f)
        }
        energyCyan.octahedron(Vec3(0f, 1.40f, 0.145f), 0.028f, 0.045f, 0.018f)

        // ---------------- 背部结构与脊线
        armor.frustum(0f, 0.80f, -0.16f, 0.30f, 0.10f, 0.42f, 0.12f, 0.34f)
        energyViolet.box(0f, 0.75f, -0.23f, 0.02f, 0.25f, 0.02f)

        // ---------------- 六枚浮游刃（左右各三，独立悬浮）
        val t = clockMs / 1000f
        for (s in intArrayOf(-1, 1)) {
            val sf = s.toFloat()
            for (k in 0 until 3) {
                val bob = sin(t * 1.4f + k * 1.3f + (if (s > 0) 0.6f else 0f)) * 0.055f
                val sway = sin(t * 0.7f + k * 1.1f + (if (s > 0) 0.4f else 0f)) * 0.035f
                val center = Vec3(
                    sf * (0.95f + k * 0.16f) + sway,
                    1.42f - k * 0.36f + bob,
                    -0.08f - k * 0.04f
                )
                val tilt = -sf * (0.18f + k * 0.05f)
                blade.octahedron(center, 0.075f, 0.34f, 0.035f, rotZ = tilt, rotY = sf * 0.25f)
                bladeCore.octahedron(center, 0.022f, 0.26f, 0.022f, rotZ = tilt, rotY = sf * 0.25f)
                // 动态流光拖尾：三节残影沿运动反方向拉开
                for (d in 1..3) {
                    val scale = 1f - d * 0.24f
                    trail.octahedron(
                        Vec3(center.x + sf * 0.035f * d, center.y - 0.030f * d, center.z + 0.055f * d),
                        0.030f * scale,
                        0.20f * scale,
                        0.020f * scale,
                        rotZ = tilt,
                        rotY = sf * 0.25f
                    )
                }
            }
        }

        // ---------------- 陨石平台 + 碎石
        val segs = 28
        val centerGround = ground.addVertex(Vec3(0f, -1.57f, 0f))
        val inner = IntArray(segs)
        val outer = IntArray(segs)
        val outerLow = IntArray(segs)
        for (i in 0 until segs) {
            val a = 2f * PI.toFloat() * i / segs
            val ca = cos(a); val sa = sin(a)
            val rIn = 0.78f + 0.08f * sin(i * 1.9f)
            val yIn = -1.55f + 0.025f * sin(i * 2.3f)
            inner[i] = ground.addVertex(Vec3(ca * rIn, yIn, sa * rIn))
            val rOut = 1.42f + 0.13f * sin(i * 2.7f + 0.4f)
            val yOut = -1.66f + 0.09f * sin(i * 1.7f)
            outer[i] = ground.addVertex(Vec3(ca * rOut, yOut, sa * rOut))
            outerLow[i] = ground.addVertex(Vec3(ca * (rOut + 0.02f), yOut - 0.16f, sa * (rOut + 0.02f)))
        }
        for (i in 0 until segs) {
            val j = (i + 1) % segs
            ground.tri(centerGround, inner[i], inner[j])
            ground.quad(inner[i], inner[j], outer[j], outer[i])
            ground.quad(outer[i], outer[j], outerLow[j], outerLow[i])
        }
        val rocks = arrayOf(
            floatArrayOf(-1.55f, -1.18f, 0.35f, 0.20f),
            floatArrayOf(1.42f, -1.32f, 0.55f, 0.14f),
            floatArrayOf(-1.18f, -1.42f, -0.42f, 0.16f),
            floatArrayOf(1.68f, -1.05f, -0.35f, 0.11f),
            floatArrayOf(-0.55f, -1.74f, 0.85f, 0.12f),
            floatArrayOf(0.72f, -1.70f, -0.75f, 0.10f)
        )
        rocks.forEach { r ->
            ground.octahedron(Vec3(r[0], r[1], r[2]), r[3], r[3] * 0.72f, r[3] * 0.95f, rotY = r[0])
        }

        // ---------------- 星空 / 行星 / 星云
        var seed = 20261226L
        fun rnd(): Float {
            seed = (seed * 1664525L + 1013904223L) and 0x7fffffffL
            return (seed % 100000L) / 100000f
        }
        repeat(110) {
            val x = (rnd() * 2f - 1f) * 4.4f
            val y = (rnd() * 2f - 1f) * 3.2f
            val z = -0.4f - rnd() * 4.2f
            val r = 0.008f + rnd() * 0.014f
            stars.octahedron(Vec3(x, y, z), r, r, r)
        }
        planet.sphere(Vec3(1.78f, 1.02f, -2.6f), 0.44f, 2)
        nebula.sphere(Vec3(-1.9f, 1.05f, -3.9f), 1.05f, 2)
        nebula.sphere(Vec3(1.75f, -0.25f, -4.1f), 1.22f, 2)

        return listOf(
            RenderPart(core.build(), coreColor(mood, breathIntensity(clockMs, mood)), emissive = 1f),
            RenderPart(armor.build(), obsidian),
            RenderPart(steel.build(), edgeBlue),
            RenderPart(energyViolet.build(), violet, emissive = 0.55f),
            RenderPart(energyCyan.build(), cyan, emissive = 0.95f),
            RenderPart(blade.build(), bladeBlue, emissive = 0.50f),
            RenderPart(bladeCore.build(), cyan, emissive = 1f),
            RenderPart(ground.build(), rockColor),
            RenderPart(planet.build(), planetColor),
            RenderPart(stars.build(), starColor, emissive = 1f),
            RenderPart(glow.build(), cyan, emissive = 1f, alpha = 0.22f, additive = true),
            RenderPart(scanDeck(y = -1.53f), cyan, emissive = 0.90f, alpha = 0.55f, additive = true, glow = 1f),
            RenderPart(trail.build(), floatArrayOf(0.30f, 0.86f, 1.0f), emissive = 0.95f, alpha = 0.30f, additive = true, glow = 0.75f),
            RenderPart(nebula.build(), floatArrayOf(0.20f, 0.16f, 0.46f), emissive = 1f, alpha = 0.07f, additive = true)
        )
    }

    /** 按模式装配 draw call 列表：ARMOR 分核心 / 刃两层，其余按场景图展开。 */
    fun buildScene(
        mode: Spatial3DMode,
        labels: List<String> = emptyList(),
        mood: Spatial3DMood = Spatial3DMood.IDLE,
        clockMs: Long = 0L,
        links: List<Pair<Int, Int>> = emptyList()
    ): List<RenderPart> = when (mode) {
        Spatial3DMode.AVATAR -> buildMechaScene(clockMs, mood)

        Spatial3DMode.ARMOR -> listOf(
            RenderPart(icosphere(1, 0.62f), coreColor(mood, breathIntensity(clockMs, mood))),
            RenderPart(blades(6, clockMs = clockMs, mood = mood), floatArrayOf(0.72f, 0.76f, 0.92f)),
            // v5.2 P3.1：脚下深空全息能量光阵（扫描波纹）+ 六翼光刃流光拖尾
            RenderPart(scanDeck(y = -1.02f), floatArrayOf(0.20f, 0.84f, 1.0f), emissive = 0.90f, alpha = 0.52f, additive = true, glow = 1f),
            RenderPart(bladeTrails(clockMs), floatArrayOf(0.30f, 0.86f, 1.0f), emissive = 0.95f, alpha = 0.30f, additive = true, glow = 0.75f)
        )

        Spatial3DMode.WORLD_MODEL ->
            listOf(RenderPart(graphMesh(worldGraph(labels, links), 0.10f, 0.016f), floatArrayOf(0.32f, 0.86f, 1.0f)))

        Spatial3DMode.INTEL_WALL -> listOf(
            RenderPart(ringWall(18), floatArrayOf(0.20f, 0.42f, 0.72f)),
            RenderPart(graphMesh(nebula(24, 1.7f), 0.07f, 0.012f), floatArrayOf(0.38f, 0.92f, 1.0f))
        )

        Spatial3DMode.TWIN_SPACE -> {
            val graph = twinSpace(labels)
            if (graph.nodes.isEmpty()) {
                // 没有真实设备节点时只显示空态雷达环，绝不渲染写死的假设备
                listOf(RenderPart(ringWall(8, 1.5f, 0.9f), floatArrayOf(0.44f, 0.94f, 0.72f)))
            } else {
                listOf(RenderPart(graphMesh(graph, 0.13f, 0.018f), floatArrayOf(0.44f, 0.94f, 0.72f)))
            }
        }

        Spatial3DMode.NEBULA -> {
            // 与命中测试共用同一份场景图：只要有真实检索词条就渲染真实词条节点
            val graph = if (labels.size >= 8) worldGraph(labels, links) else nebula(96)
            listOf(RenderPart(graphMesh(graph, 0.085f, 0.012f), floatArrayOf(0.56f, 0.66f, 1.0f)))
        }

        Spatial3DMode.MOLECULE ->
            listOf(RenderPart(graphMesh(molecule("C6H12O6"), 0.13f, 0.02f), floatArrayOf(0.92f, 0.78f, 0.36f)))

        Spatial3DMode.TACTICAL_WHEEL -> {
            val wheel = wheelNodes(labels)
            val slots = wheel.nodes.size.coerceIn(4, 32)
            buildList {
                add(RenderPart(tacticalWheel(slots), floatArrayOf(0.86f, 0.34f, 0.94f)))
                if (wheel.nodes.isNotEmpty()) {
                    // 每张能力卡都必须渲染成可点击槽位，而不是只画固定圆环
                    add(RenderPart(graphMesh(wheel, 0.11f, 0.012f), floatArrayOf(0.96f, 0.62f, 1.0f)))
                }
            }
        }

        Spatial3DMode.GAME_ASSIST -> listOf(
            RenderPart(ringWall(8, 1.8f, 0.85f), floatArrayOf(0.28f, 0.52f, 0.86f)),
            RenderPart(blades(3, 1.2f, clockMs, mood), floatArrayOf(0.94f, 0.62f, 0.26f))
        )
    }
}

/**
 * 3D 游戏视角与立体空间走位辅助（第 35 卡的战术分支）。
 *
 * 纯数学：把屏幕上看到的目标点换算成水平/俯仰偏角，再给出拟人化的平滑拉视角步进，
 * 供 AccessibilityBridge 在游戏/3D 场景里按方位转向，而不是盲目滑动。
 */
object SpatialGameAssist {

    data class Bearing(
        val yawDeg: Float,
        val pitchDeg: Float,
        val normalizedDistance: Float,
        val label: String
    )

    /** 目标相对屏幕中心的方位角（右正左负），俯仰同理（下正上负）。 */
    fun bearing(screenW: Int, screenH: Int, targetX: Float, targetY: Float): Bearing {
        val w = max(1, screenW).toFloat()
        val h = max(1, screenH).toFloat()
        val nx = ((targetX / w) * 2f - 1f).coerceIn(-1f, 1f)
        val ny = ((targetY / h) * 2f - 1f).coerceIn(-1f, 1f)
        // 以 52° 水平 FOV 估算：屏幕边缘约 ±26°
        val yaw = nx * 26f
        val pitch = ny * 18f
        val dist = sqrt(nx * nx + ny * ny)
        val label = when {
            yaw > 8f -> "目标在右前方 ${yaw.toInt()}°"
            yaw < -8f -> "目标在左前方 ${abs(yaw).toInt()}°"
            pitch > 8f -> "目标在下方 ${pitch.toInt()}°"
            pitch < -8f -> "目标在上方 ${abs(pitch).toInt()}°"
            else -> "目标已居中"
        }
        return Bearing(yaw, pitch, dist, label)
    }

    /**
     * 拟人化平滑拉视角：返回 steps 段增量，总位移 = toYaw - fromYaw，
     * 采用 ease-in-out，避免瞬间甩镜头触发风控。
     */
    fun smoothTurnSteps(fromYaw: Float, toYaw: Float, steps: Int = 10): FloatArray {
        val n = steps.coerceIn(2, 60)
        val delta = toYaw - fromYaw
        val out = FloatArray(n)
        var previous = 0f
        for (i in 1..n) {
            val u = i.toFloat() / n
            val eased = if (u < 0.5f) 2f * u * u else 1f - (-2f * u + 2f) * (-2f * u + 2f) / 2f
            out[i - 1] = eased * delta - previous
            previous = eased * delta
        }
        return out
    }

    /** 立体走位：把「往目标移动」拆成一步平滑位移（用于角色走位/视角微调）。 */
    fun approachStep(fromX: Float, fromY: Float, toX: Float, toY: Float, ratio: Float = 0.35f): Vec2 {
        val r = ratio.coerceIn(0.01f, 1f)
        return Vec2(fromX + (toX - fromX) * r, fromY + (toY - fromY) * r)
    }

    /** 空间走位累计位移是否已收敛（避免无限微调）。 */
    fun isSettled(fromX: Float, fromY: Float, toX: Float, toY: Float, tolerance: Float = 6f): Boolean {
        val dx = toX - fromX
        val dy = toY - fromY
        return dx * dx + dy * dy <= tolerance * tolerance
    }
}
