package com.shadow.allthings.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** 纯数据触控模型：不依赖 Android 类，便于单测规划与校验。 */
data class TouchPoint(val x: Float, val y: Float)

data class PointerPath(
    val pointerId: Int,
    val points: List<TouchPoint>,
    val startMs: Long = 0L,
    val durationMs: Long,
    val willContinue: Boolean = false,
    val continueFromPrevious: Boolean = false
)

data class MultiTouchStep(val pointers: List<PointerPath>, val label: String = "")

/**
 * 真实人体运动学曲线（纯函数、可单测）：
 * 起手加速 → 中段巡航 → 落点微缓冲，叠加极小的确定性横向自然偏移。
 * 只用于降低机械感，不声称可规避任何安全窗口或防作弊检测。
 */
object HumanMotion {

    /** 三次缓入缓出：前段加速、中段巡航、末段减速落点。 */
    fun ease(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return if (x < 0.5f) 4f * x * x * x
        else 1f - (-2f * x + 2f).pow(3f) / 2f
    }

    fun profile(samples: Int): List<Float> {
        val n = samples.coerceAtLeast(2)
        return (0 until n).map { ease(it.toFloat() / (n - 1)) }
    }

    /** 起点/终点严格精确，中间点按运动学曲线采样并加亚像素级自然偏移。 */
    fun naturalPath(
        from: TouchPoint,
        to: TouchPoint,
        samples: Int = 7,
        jitterPx: Float = 0.8f,
        seed: Int = 0
    ): List<TouchPoint> {
        val n = samples.coerceAtLeast(2)
        val dx = to.x - from.x
        val dy = to.y - from.y
        val len = sqrt(dx * dx + dy * dy)
        val nx = if (len > 0.001f) -dy / len else 0f
        val ny = if (len > 0.001f) dx / len else 0f
        val out = ArrayList<TouchPoint>(n)
        val jitter = jitterPx * min(1f, len / 160f)
        for (i in 0 until n) {
            val t = ease(i.toFloat() / (n - 1))
            val wobble = if (i == 0 || i == n - 1) 0f else sin(i * 1.7f + seed * 0.73f) * jitter
            out.add(TouchPoint(from.x + dx * t + nx * wobble, from.y + dy * t + ny * wobble))
        }
        return out
    }

    /** 单指拟人滑动（带起手加速与落点缓冲）。 */
    fun humanSwipe(
        from: TouchPoint,
        to: TouchPoint,
        durationMs: Long = 320L,
        samples: Int = 9
    ): MultiTouchStep = MultiTouchStep(
        listOf(
            PointerPath(
                pointerId = 0,
                points = naturalPath(from, to, samples = samples, jitterPx = 0.9f, seed = 5),
                durationMs = durationMs.coerceIn(40L, MultiTouchPlanner.MAX_DURATION_MS)
            )
        ),
        "拟人滑动（加速-巡航-缓冲）"
    )
}

/**
 * 多指并发挥触控与游戏连招手势调度器（MultiTouchGestureController）。
 *
 * 使用 GestureDescription 多 Stroke 并发 + continueStroke 跨手势续接：
 *  - 左手可长按拖动摇杆/双指缩放；
 *  - 右手同步高频连点技能按钮或滑动；
 *  - 最多 10 指并发（Android 系统上限），超过直接拒绝，不静默截断。
 */
object MultiTouchPlanner {

    const val MAX_POINTERS = 10
    const val MAX_DURATION_MS = 60_000L

    /**
     * 左手持续拖动摇杆，右手在高频节奏下依次点击技能点。
     * 每个步骤都通过 continueStroke 续接左手手势，形成真正多指并发。
     */
    fun joystickAndCast(
        joystickStart: TouchPoint,
        joystickEnd: TouchPoint,
        castPoints: List<TouchPoint>,
        durationMs: Long = 1200L,
        tapMs: Long = 45L
    ): List<MultiTouchStep> {
        val casts = castPoints.take(6)
        if (casts.isEmpty()) {
            return listOf(
                MultiTouchStep(
                    listOf(
                        PointerPath(
                            0, listOf(joystickStart, joystickEnd),
                            durationMs = durationMs.coerceIn(40L, MAX_DURATION_MS)
                        )
                    ),
                    "左手拖动"
                )
            )
        }
        val steps = ArrayList<MultiTouchStep>()
        val segCount = casts.size
        val segMs = max(40L, durationMs / segCount)
        var prev = joystickStart
        for (i in 0 until segCount) {
            val t = (i + 1).toFloat() / segCount
            val cur = TouchPoint(
                joystickStart.x + (joystickEnd.x - joystickStart.x) * t,
                joystickStart.y + (joystickEnd.y - joystickStart.y) * t
            )
            val hold = PointerPath(
                pointerId = 0,
                points = HumanMotion.naturalPath(prev, cur, samples = 5, jitterPx = 0.7f, seed = i * 17 + 1),
                durationMs = segMs,
                willContinue = i < segCount - 1,
                continueFromPrevious = i > 0
            )
            val tap = PointerPath(
                pointerId = 1,
                points = listOf(casts[i]),
                durationMs = tapMs.coerceIn(20L, 120L)
            )
            steps.add(MultiTouchStep(listOf(hold, tap), "摇杆走位 + 技能点 ${i + 1}"))
            prev = cur
        }
        return steps
    }

    /** 双指缩放地图/图片：两指从 startDistance 反向移动到 endDistance。 */
    fun pinch(
        center: TouchPoint,
        startDistance: Float,
        endDistance: Float,
        durationMs: Long = 480L,
        horizontal: Boolean = true
    ): List<MultiTouchStep> {
        val halfStart = startDistance / 2f
        val halfEnd = endDistance / 2f
        val p0Start = if (horizontal) TouchPoint(center.x - halfStart, center.y) else TouchPoint(center.x, center.y - halfStart)
        val p0End = if (horizontal) TouchPoint(center.x - halfEnd, center.y) else TouchPoint(center.x, center.y - halfEnd)
        val p1Start = if (horizontal) TouchPoint(center.x + halfStart, center.y) else TouchPoint(center.x, center.y + halfStart)
        val p1End = if (horizontal) TouchPoint(center.x + halfEnd, center.y) else TouchPoint(center.x, center.y + halfEnd)
        val dur = durationMs.coerceIn(60L, MAX_DURATION_MS)
        return listOf(
            MultiTouchStep(
                listOf(
                    PointerPath(0, HumanMotion.naturalPath(p0Start, p0End, samples = 7, jitterPx = 0.5f, seed = 3), durationMs = dur),
                    PointerPath(1, HumanMotion.naturalPath(p1Start, p1End, samples = 7, jitterPx = 0.5f, seed = 7), durationMs = dur)
                ),
                if (endDistance > startDistance) "双指放大" else "双指缩小"
            )
        )
    }

    /** 多指交替高频连点（默认两指交替，每步一次按下）。 */
    fun alternatingTaps(
        touchPoints: List<TouchPoint>,
        repeat: Int = 6,
        tapMs: Long = 40L,
        intervalMs: Long = 70L
    ): List<MultiTouchStep> {
        if (touchPoints.isEmpty()) return emptyList()
        val steps = ArrayList<MultiTouchStep>()
        for (i in 0 until repeat.coerceIn(1, 30)) {
            val p = touchPoints[i % touchPoints.size]
            steps.add(MultiTouchStep(listOf(PointerPath(0, listOf(p), durationMs = tapMs.coerceIn(20L, 120L))), "高频连点 ${i + 1}"))
        }
        return steps
    }

    /** 多指并发按住/轨迹同步（最多 10 指），用于修图、剪辑与远程桌面。 */
    fun concurrentPaths(paths: List<PointerPath>, label: String = "多指并发"): List<MultiTouchStep> =
        listOf(MultiTouchStep(paths, label))

    fun validate(steps: List<MultiTouchStep>): List<String> {
        val errors = ArrayList<String>()
        if (steps.isEmpty()) errors.add("空手势计划")
        steps.forEachIndexed { idx, step ->
            if (step.pointers.isEmpty()) errors.add("第 ${idx + 1} 步没有触点")
            if (step.pointers.size > MAX_POINTERS) errors.add("第 ${idx + 1} 步超过 $MAX_POINTERS 指")
            val ids = step.pointers.map { it.pointerId }
            if (ids.size != ids.distinct().size) errors.add("第 ${idx + 1} 步 pointerId 重复")
            for (p in step.pointers) {
                if (p.points.isEmpty()) errors.add("第 ${idx + 1} 步 pointer ${p.pointerId} 轨迹为空")
                if (p.durationMs <= 0 || p.durationMs > MAX_DURATION_MS) {
                    errors.add("第 ${idx + 1} 步 pointer ${p.pointerId} 时长非法")
                }
                if (p.continueFromPrevious && idx == 0) errors.add("第一步不能续接")
            }
        }
        return errors
    }
}

class MultiTouchGestureController(
    private val handler: Handler = Handler(Looper.getMainLooper())
) {
    private val ongoing = HashMap<Int, GestureDescription.StrokeDescription>()
    private var generation = 0

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var running: Boolean = false
        private set

    /**
     * 按步骤串行派发；同一步内的多指并发执行，跨步骤通过 continueStroke 保持长按。
     * 返回 false 表示未派发（服务不可用/计划非法/系统安全窗口拒绝等），绝不假装成功。
     */
    fun dispatch(
        service: AccessibilityService?,
        steps: List<MultiTouchStep>,
        onFinished: ((ok: Boolean, message: String) -> Unit)? = null
    ): Boolean {
        if (service == null) {
            lastError = "无障碍服务未连接"
            onFinished?.invoke(false, lastError!!)
            return false
        }
        val errors = MultiTouchPlanner.validate(steps)
        if (errors.isNotEmpty()) {
            lastError = errors.joinToString("；")
            onFinished?.invoke(false, lastError!!)
            return false
        }
        cancel()
        generation++
        val gen = generation
        ongoing.clear()
        running = true
        lastError = null
        dispatchStep(service, steps, 0, gen, onFinished)
        return true
    }

    private fun dispatchStep(
        service: AccessibilityService,
        steps: List<MultiTouchStep>,
        index: Int,
        gen: Int,
        onFinished: ((Boolean, String) -> Unit)?
    ) {
        if (gen != generation) return
        if (index >= steps.size) {
            running = false
            ongoing.clear()
            onFinished?.invoke(true, "完成 ${steps.size} 步多指手势")
            return
        }
        val step = steps[index]
        val builder = GestureDescription.Builder()
        val nextOngoing = HashMap<Int, GestureDescription.StrokeDescription>()
        val previous = HashMap(ongoing)
        try {
            for (p in step.pointers) {
                val path = buildPath(p.points)
                val prev = previous[p.pointerId]
                val stroke = if (p.continueFromPrevious && prev != null) {
                    prev.continueStroke(path, max(0L, p.startMs), p.durationMs, p.willContinue)
                } else {
                    GestureDescription.StrokeDescription(path, max(0L, p.startMs), p.durationMs, p.willContinue)
                }
                builder.addStroke(stroke)
                if (p.willContinue) nextOngoing[p.pointerId] = stroke
            }
        } catch (t: Throwable) {
            lastError = "构建手势失败：${t.message}"
            running = false
            onFinished?.invoke(false, lastError!!)
            return
        }
        val ok = runCatching {
            service.dispatchGesture(
                builder.build(),
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (gen != generation) return
                        ongoing.clear()
                        ongoing.putAll(nextOngoing)
                        handler.post { dispatchStep(service, steps, index + 1, gen, onFinished) }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (gen != generation) return
                        running = false
                        ongoing.clear()
                        lastError = "系统取消手势（可能处于安全窗口或被游戏防作弊拦截）"
                        onFinished?.invoke(false, lastError!!)
                    }
                },
                handler
            )
        }.getOrDefault(false)
        if (!ok) {
            running = false
            lastError = "dispatchGesture 派发失败（无障碍服务或安全窗口限制）"
            onFinished?.invoke(false, lastError!!)
        }
    }

    private fun buildPath(points: List<TouchPoint>): Path {
        val path = Path()
        val first = points.first()
        path.moveTo(first.x, first.y)
        if (points.size == 1) {
            // 单点点击：Android 要求 Path 至少有一段移动
            path.lineTo(first.x + 0.5f, first.y + 0.5f)
        } else {
            for (i in 1 until points.size) {
                val p = points[i]
                path.lineTo(p.x, p.y)
            }
        }
        return path
    }

    fun cancel() {
        generation++
        running = false
        ongoing.clear()
    }

    companion object {
        fun pointerCount(step: MultiTouchStep): Int = step.pointers.size
        fun isWithinPointerLimit(step: MultiTouchStep): Boolean = step.pointers.size <= MultiTouchPlanner.MAX_POINTERS
        fun distance(a: TouchPoint, b: TouchPoint): Float = abs(a.x - b.x) + abs(a.y - b.y)
    }
}
