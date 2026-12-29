package com.shadow.allthings.spatial

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * 第 35 卡的可视化载体：Android 原生 OpenGL ES 3.0 轻量渲染视图。
 *
 * · 网格全部来自 [Spatial3DEngine] 的程序化构建（零图片资源）；
 * · 单指拖动 360° 自由旋转，双指捏合缩放；
 * · 实测 FPS 指数平滑，低于 24 帧自动跳过浮游刃图层省电；
 * · 渲染失败（驱动异常 / 上下文丢失）时静默降级，绝不让 UI 崩溃。
 */
class Spatial3DView(context: Context) : GLSurfaceView(context) {

    private val renderer = Spatial3DRenderer()

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                renderer.onZoom(detector.scaleFactor)
                return true
            }
        }
    )

    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var dragging = false

    /** 2.1.1 P0-1：轻触 3D 节点的回调（参数为命中节点下标）。 */
    var onNodeTap: ((Int) -> Unit)? = null

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        isFocusable = true
    }

    fun setMode(mode: Spatial3DMode, labels: List<String> = emptyList(), links: List<Pair<Int, Int>> = emptyList()) {
        renderer.setMode(mode, labels, links)
    }

    fun setMood(mood: Spatial3DMood) {
        renderer.setMood(mood)
    }

    /** 外层 Compose 手势转发：手指/鼠标拖动 360° 旋转。 */
    fun rotateBy(dx: Float, dy: Float) = renderer.onRotate(dx, dy)

    /** 外层 Compose 手势转发：滚轮/捏合缩放。 */
    fun zoomBy(factor: Float) = renderer.onZoom(factor)

    fun currentFps(): Float = renderer.fps

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                downX = event.x
                downY = event.y
                moved = false
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragging && !scaleDetector.isInProgress) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    lastX = event.x
                    lastY = event.y
                    if (kotlin.math.hypot(event.x - downX, event.y - downY) > 12f) moved = true
                    renderer.onRotate(dx, dy)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasTap = dragging && !moved && !scaleDetector.isInProgress
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                // 2.1.1 P0-1：轻触（位移 < 12px）即做命中测试并回调真实业务动作
                if (wasTap && event.actionMasked == MotionEvent.ACTION_UP) {
                    val index = renderer.hitTestAt(event.x, event.y)
                    if (index >= 0) onNodeTap?.invoke(index)
                }
            }
        }
        return true
    }
}

/** ES 3.0 渲染器：只做缓冲上传与绘制，几何/投影全部复用引擎内核。 */
class Spatial3DRenderer : GLSurfaceView.Renderer {

    @Volatile
    private var mode: Spatial3DMode = Spatial3DMode.ARMOR

    @Volatile
    private var labels: List<String> = emptyList()

    @Volatile
    private var links: List<Pair<Int, Int>> = emptyList()

    @Volatile
    private var graph: SceneGraph = SceneGraph(emptyList(), emptyList())

    @Volatile
    private var mood: Spatial3DMood = Spatial3DMood.IDLE

    @Volatile
    private var camera = Spatial3DEngine.Camera(zoom = 1.10f)

    @Volatile
    var fps: Float = 60f
        private set

    @Volatile
    private var pendingRebuild = true

    private var program = 0
    private var uMvp = 0
    private var uColor = 0
    private var uEmissive = 0
    private var uAlpha = 0
    private var uTime = 0
    private var uRim = 0
    private var uGlow = 0
    private var uFocus = 0
    private var widthPx = 1
    private var heightPx = 1
    private var lastFrameNs = 0L
    private var clockStartNs = 0L
    /** v5.2 P3：三档渲染节流——上一次真正出帧的时间。 */
    private var lastRenderAtMs = 0L
    /** v5.2 P3：运镜阻尼用的上一次姿态时间。 */
    private var lastPoseMs = 0L
    /** 用户手动转视角 / 缩放后 2.5 秒内不抢镜头。 */
    private var lastTouchMs = 0L
    /** v5.2 P3.1：运镜速度驱动的轻微景深虚化强度。 */
    private var focusBlur = 0f
    private var prevRotY = 0f
    private var prevZoom = 1f
    private var parts: List<GpuPart> = emptyList()

    /** P2-17：浮游刃动画重建间隔（约 20fps，兼顾流畅与 GPU 开销）。 */
    private val ANIMATION_INTERVAL_MS = 50L
    private var lastAnimatedMs = Long.MIN_VALUE / 2

    private class GpuPart(
        val vao: Int,
        val vbo: Int,
        val ibo: Int,
        val count: Int,
        val color: FloatArray,
        val emissive: Float,
        val alpha: Float,
        val additive: Boolean,
        val glow: Float
    )

    fun setMode(mode: Spatial3DMode, labels: List<String> = emptyList(), links: List<Pair<Int, Int>> = emptyList()) {
        this.mode = mode
        this.labels = labels
        this.links = links
        // 2.1.1 P0-1：命中测试与渲染共用同一份场景图
        this.graph = Spatial3DEngine.sceneGraphFor(mode, labels, links)
        pendingRebuild = true
    }

    /** 屏幕像素坐标 → 命中的 3D 节点下标（-1 表示未命中）。 */
    fun hitTestAt(x: Float, y: Float): Int {
        val g = graph
        if (g.nodes.isEmpty()) return -1
        val projected = Spatial3DEngine.projectGraph(g, camera, widthPx, heightPx)
        val hit = Spatial3DEngine.hitTest(projected, x, y, 56f)
        return if (hit in g.nodes.indices) hit else -1
    }

    fun setMood(mood: Spatial3DMood) {
        this.mood = mood
    }

    fun onRotate(dx: Float, dy: Float) {
        lastTouchMs = System.currentTimeMillis()
        camera = camera.rotated(dx * 0.0065f, dy * 0.0055f)
    }

    fun onZoom(factor: Float) {
        lastTouchMs = System.currentTimeMillis()
        camera = camera.zoomed(factor)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.02f, 0.03f, 0.05f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        program = linkProgram()
        if (program != 0) {
            uMvp = GLES30.glGetUniformLocation(program, "uMvp")
            uColor = GLES30.glGetUniformLocation(program, "uColor")
            uEmissive = GLES30.glGetUniformLocation(program, "uEmissive")
            uAlpha = GLES30.glGetUniformLocation(program, "uAlpha")
            uTime = GLES30.glGetUniformLocation(program, "uTime")
            uRim = GLES30.glGetUniformLocation(program, "uRimColor")
            uGlow = GLES30.glGetUniformLocation(program, "uGlow")
            uFocus = GLES30.glGetUniformLocation(program, "uFocus")
        }
        pendingRebuild = true
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        widthPx = if (width <= 0) 1 else width
        heightPx = if (height <= 0) 1 else height
        GLES30.glViewport(0, 0, widthPx, heightPx)
    }

    override fun onDrawFrame(gl: GL10?) {
        // v5.2 P3：待机 30fps / 交互 60fps / 反射态直接休眠，反射时一帧都不画
        val nowWallMs = System.currentTimeMillis()
        RenderGovernor.tick(nowWallMs)
        if (!RenderGovernor.shouldRender(nowWallMs - lastRenderAtMs)) return
        lastRenderAtMs = nowWallMs
        val now = System.nanoTime()
        if (lastFrameNs != 0L) {
            val dt = (now - lastFrameNs) / 1_000_000_000f
            if (dt > 0.0001f) {
                val instant = 1f / dt
                fps = fps * 0.9f + instant.coerceIn(1f, 144f) * 0.1f
            }
        }
        lastFrameNs = now
        if (clockStartNs == 0L) clockStartNs = now
        val clockMs = (now - clockStartNs) / 1_000_000L

        if (pendingRebuild) {
            rebuild(clockMs)
            pendingRebuild = false
            lastAnimatedMs = clockMs
        } else if (clockMs - lastAnimatedMs >= ANIMATION_INTERVAL_MS) {
            // P2-17：用实时时钟重建几何，驱动六枚浮游刃独立悬浮公转
            lastAnimatedMs = clockMs
            rebuild(clockMs)
        }

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (program == 0) return

        // v5.2 P3：五页全景运镜 —— 目标镜头 + 指数阻尼逼近，切页是滑过去而不是硬切
        if (nowWallMs - lastTouchMs > 2_500L) {
            val dt = (nowWallMs - lastPoseMs).coerceIn(1L, 64L)
            val pose = RenderGovernor.poseAt(
                RigPose(camera.rotY, camera.rotX, camera.zoom),
                dt,
                nowWallMs
            )
            camera = camera.copy(rotY = pose.rotY, rotX = pose.rotX, zoom = pose.zoom)
        }
        lastPoseMs = nowWallMs
        val aspect = widthPx.toFloat() / heightPx.toFloat()
        val mvp = camera.mvp(aspect)

        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniform1f(uTime, clockMs / 1000f)
        // 边缘轮廓高光统一冷青：让钛合金边缘在深空背景里跳出来
        GLES30.glUniform3f(uRim, 0.24f, 0.86f, 1.0f)
        // 运镜越快，远处越虚一点：3A 过场动画的轻微景深惯性
        val speed = (Math.abs(camera.rotY - prevRotY) * 9f + Math.abs(camera.zoom - prevZoom) * 2.2f)
            .coerceIn(0f, 1f)
        focusBlur = focusBlur * 0.82f + speed * 0.18f
        prevRotY = camera.rotY
        prevZoom = camera.zoom
        GLES30.glUniform1f(uFocus, focusBlur.coerceIn(0f, 0.85f))

        val skipBlades = mode == Spatial3DMode.ARMOR && Spatial3DEngine.shouldSkipBlades(fps)
        val steps = Spatial3DEngine.adaptiveSteps(fps)

        // 不透明层：深度写入 + 片元法线光照
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        parts.forEachIndexed { index, part ->
            if (part.additive) return@forEachIndexed
            if (skipBlades && index > 0) return@forEachIndexed
            val color = if (mode == Spatial3DMode.ARMOR && index == 0) {
                Spatial3DEngine.coreColor(mood, Spatial3DEngine.breathIntensity(clockMs, mood))
            } else {
                part.color
            }
            drawPart(part, color, steps, part.glow)
        }

        // 加色光晕层：不写深度，叠加出核心辉光与星云
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        GLES30.glDepthMask(false)
        parts.forEach { part ->
            if (!part.additive) return@forEach
            drawPart(part, part.color, steps, part.glow)
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawPart(part: GpuPart, color: FloatArray, steps: Int, glow: Float = 0f) {
        GLES30.glUniform3f(uColor, color[0], color[1], color[2])
        GLES30.glUniform1f(uGlow, glow.coerceIn(0f, 1f))
        GLES30.glUniform1f(uEmissive, part.emissive)
        GLES30.glUniform1f(uAlpha, part.alpha)
        GLES30.glBindVertexArray(part.vao)
        // 帧率自适应：低帧率时按步长抽稀索引，减少顶点着色器压力
        val stride = if (steps >= 72) 3 else if (steps >= 48) 6 else 9
        val count = (part.count / stride) * 3
        if (count > 0) {
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glBindVertexArray(0)
    }

    private fun rebuild(clockMs: Long = 0L) {
        parts.forEach {
            GLES30.glDeleteVertexArrays(1, intArrayOf(it.vao), 0)
            GLES30.glDeleteBuffers(2, intArrayOf(it.vbo, it.ibo), 0)
        }
        parts = emptyList()
        val scene = Spatial3DEngine.buildScene(mode, labels, mood, clockMs, links)
        parts = scene.mapNotNull { runCatching { upload(it) }.getOrNull() }
    }

    private fun upload(part: RenderPart): GpuPart {
        val mesh = part.mesh
        val vaoArr = intArrayOf(0)
        val vboArr = intArrayOf(0)
        val iboArr = intArrayOf(0)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        GLES30.glGenBuffers(1, vboArr, 0)
        GLES30.glGenBuffers(1, iboArr, 0)
        GLES30.glBindVertexArray(vaoArr[0])

        val vBuf = ByteBuffer.allocateDirect(mesh.positions.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        vBuf.put(mesh.positions).position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboArr[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.positions.size * 4, vBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)

        val iBuf = ByteBuffer.allocateDirect(mesh.indices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer()
        iBuf.put(mesh.indices).position(0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, iboArr[0])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, iBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)

        return GpuPart(
            vaoArr[0], vboArr[0], iboArr[0], mesh.indices.size,
            part.color, part.emissive, part.alpha, part.additive, part.glow
        )
    }

    private fun linkProgram(): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (vs == 0 || fs == 0) return 0
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs)
        GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        val status = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            GLES30.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        private const val VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPos;
uniform mat4 uMvp;
out vec3 vPos;
void main() {
    vPos = aPos;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
"""

        private const val FRAGMENT_SHADER = """#version 300 es
precision highp float;
uniform vec3 uColor;
uniform float uEmissive;
uniform float uAlpha;
uniform float uTime;
uniform vec3 uRimColor;
uniform float uGlow;
uniform float uFocus;
in vec3 vPos;
out vec4 fragColor;

// 拉丝钛合金：沿 Y 轴的高频各向异性条纹
float brushed(vec3 p) {
    return 0.62 + 0.38 * sin(p.y * 420.0) * sin(p.z * 92.0);
}

// 碳纤维编织：两组正交网格交错
float carbonWeave(vec3 p) {
    float a = sin((p.x + p.z) * 260.0);
    float b = sin((p.x - p.z) * 260.0);
    return 0.5 + 0.5 * a * b;
}

void main() {
    vec3 raw = cross(dFdx(vPos), dFdy(vPos));
    float len = length(raw);
    vec3 n = len > 1e-6 ? raw / len : vec3(0.0, 0.0, 1.0);
    vec3 V = normalize(vec3(0.0, 0.30, 2.60) - vPos);
    vec3 L1 = normalize(vec3(0.35, 0.80, 0.55));
    vec3 L2 = normalize(vec3(-0.55, 0.20, -0.75));
    float d1 = abs(dot(n, L1));
    float d2 = abs(dot(n, L2));
    float anisotropy = brushed(vPos);
    float spec = pow(max(dot(normalize(L1 + V), n), 0.0), 46.0) * (0.55 + 0.45 * anisotropy);
    float weave = carbonWeave(vPos);
    float rim = pow(1.0 - clamp(abs(dot(n, V)), 0.0, 1.0), 2.3);
    vec3 lit = uColor * (0.15 + 0.86 * d1 + 0.30 * d2)
        + uColor * weave * 0.055
        + vec3(spec) * 0.34
        + uRimColor * rim * 0.92;
    // 深空扫描波纹：以脚下为圆心向外扩散的能量环
    float wave = sin(length(vPos.xz) * 26.0 - uTime * 2.6) * 0.5 + 0.5;
    float ring = smoothstep(0.82, 1.0, wave);
    lit += uRimColor * ring * uGlow * 0.60;
    // 体积泛光：自发光二次方叠加，胸口能源炉与光刃呈「溢出来」的光
    float bloom = clamp(uEmissive, 0.0, 1.0);
    vec3 emissive = min(uColor * 1.80 + uRimColor * 0.20, vec3(1.0)) * bloom;
    vec3 col = mix(lit, emissive, bloom * 0.86);
    col += uRimColor * bloom * bloom * 0.24;
    // 轻微景深：运镜越快远处越虚，落地稳定后自动清晰
    float dof = smoothstep(1.10, 4.20, abs(vPos.z + 0.20)) * uFocus * 0.55;
    col = mix(col, vec3(dot(col, vec3(0.333))), clamp(dof, 0.0, 0.45));
    fragColor = vec4(col, clamp(uAlpha, 0.0, 1.0));
}
"""
    }
}
