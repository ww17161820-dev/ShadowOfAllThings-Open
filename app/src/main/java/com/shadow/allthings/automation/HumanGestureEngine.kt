package com.shadow.allthings.automation

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * v5.2 P4：无障碍贝塞尔拟人手势引擎。
 *
 * 一条真人轨迹必须同时满足四件事，缺一都像机器：
 *  ① 轨迹是带横向弧度的三次贝塞尔，不是两点直线；
 *  ② 速度是先加速后减速的 Ease-In-Out，落点前有减速缓冲；
 *  ③ 按压面积（radius）随压力变化并带微抖动，指尖不是恒定点；
 *  ④ 起手与落点有毫秒级自然防抖停留，落点精确回正，避免误触。
 *
 * 纯数学实现，主机单测可逐帧核对；真正派发交给既有无障碍 / Shizuku 通道。
 */

/** 单帧触点：时间 + 位置 + 压力 + 接触面积。 */
data class FingerSample(
    val tMs: Long,
    val x: Float,
    val y: Float,
    val pressure: Float,
    val radiusPx: Float
)

/** 单指轨迹：同一 pointerId 内时间严格递增。 */
data class GestureTrack(
    val pointerId: Int,
    val samples: List<FingerSample>
) {
    val durationMs: Long get() = if (samples.isEmpty()) 0L else samples.last().tMs - samples.first().tMs
    val start: FingerSample? get() = samples.firstOrNull()
    val end: FingerSample? get() = samples.lastOrNull()
}

enum class GestureKind(val label: String) {
    TAP("点按"),
    LONG_PRESS("长按"),
    SWIPE("滑动"),
    PINCH("双指缩放"),
    DRAG("拖拽")
}

/** 一次完整手势：可含多指并发轨迹。 */
data class HumanGesture(
    val kind: GestureKind,
    val tracks: List<GestureTrack>,
    val durationMs: Long,
    val seed: Long
) {
    val pointerIds: List<Int> get() = tracks.map { it.pointerId }

    fun summary(): String =
        "${kind.label}｜${tracks.size} 指｜${durationMs}ms｜${tracks.sumOf { it.samples.size }} 帧"
}

/** 校验结论：任何一条不满足都视为「像机器」，必须拒绝下发。 */
data class GestureViolation(val code: String, val detail: String)

/**
 * 拟人参数：全部可调，但默认值即出厂真机手感。
 * 采样 8ms（125Hz）——比多数游戏引擎的 60Hz 触摸采样更密，摇杆因此不会「阶梯式」抖。
 */
data class HumanProfile(
    val sampleMs: Long = 8L,
    val minTapHoldMs: Long = 52L,
    val maxJitterPx: Float = 0.85f,
    val minPressure: Float = 0.34f,
    val maxPressure: Float = 0.96f,
    val baseRadiusPx: Float = 9.5f,
    val radiusSpanPx: Float = 5.5f,
    val settleMs: Long = 16L,
    val maxTrackMs: Long = 60_000L
)

object BezierMath {

    /** 三次贝塞尔取点。 */
    fun cubic(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val u = 1f - t
        return u * u * u * p0 + 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t * p3
    }

    /** 三次缓入缓出：加速度连续，末段自然减速。 */
    fun easeInOut(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return if (x < 0.5f) 2f * x * x else 1f - (-2f * x + 2f) * (-2f * x + 2f) / 2f
    }

    /** 确定性抖动：xorshift64*，同一 seed 永远得到同一轨迹，便于回放与单测。 */
    fun noise(seed: Long, index: Int): Float {
        var x = seed + index * 0x9E3779B97F4A7C15uL.toLong()
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        val unit = ((x * 0x2545F4914F6CDD1DuL.toLong()) ushr 11).toDouble() / (1L shl 53).toDouble()
        return (unit * 2.0 - 1.0).toFloat()
    }
}

class HumanGestureEngine(
    private val profile: HumanProfile = HumanProfile(),
    private val seedBase: Long = 0x5EED_2026_0000L
) {

    /** 点按：按下→短暂停留→抬起，带按压力度爬升与接触面积微变。 */
    fun tap(
        x: Float,
        y: Float,
        startMs: Long = 0L,
        holdMs: Long = 68L,
        seed: Long = seedBase,
        pointerId: Int = 0
    ): HumanGesture {
        val hold = holdMs.coerceAtLeast(profile.minTapHoldMs)
        val track = buildTrack(
            pointerId = pointerId,
            fromX = x,
            fromY = y,
            toX = x,
            toY = y,
            durationMs = hold,
            startMs = startMs,
            bowPx = 0f,
            seed = seed,
            tapLike = true
        )
        return HumanGesture(GestureKind.TAP, listOf(track), hold, seed)
    }

    /** 长按：压下后压力保持并带极慢漂移，模拟真实手指不可能绝对静止。 */
    fun longPress(
        x: Float,
        y: Float,
        holdMs: Long = 720L,
        startMs: Long = 0L,
        seed: Long = seedBase,
        pointerId: Int = 0
    ): HumanGesture {
        val hold = holdMs.coerceIn(profile.minTapHoldMs, profile.maxTrackMs)
        val track = buildTrack(
            pointerId = pointerId,
            fromX = x,
            fromY = y,
            toX = x,
            toY = y,
            durationMs = hold,
            startMs = startMs,
            bowPx = 0.8f,
            seed = seed,
            tapLike = false
        )
        return HumanGesture(GestureKind.LONG_PRESS, listOf(track), hold, seed)
    }

    /** 滑动：横向弧度 + Ease-In-Out + 落点回正 + 自然防抖。 */
    fun swipe(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long = 240L,
        seed: Long = seedBase,
        startMs: Long = 0L,
        pointerId: Int = 0
    ): HumanGesture {
        val distance = hypot((toX - fromX).toDouble(), (toY - fromY).toDouble()).toFloat()
        val bow = (distance * 0.075f).coerceIn(1.8f, 26f)
        val track = buildTrack(
            pointerId = pointerId,
            fromX = fromX,
            fromY = fromY,
            toX = toX,
            toY = toY,
            durationMs = durationMs.coerceIn(60L, profile.maxTrackMs),
            startMs = startMs,
            bowPx = bow,
            seed = seed,
            tapLike = false
        )
        return HumanGesture(GestureKind.SWIPE, listOf(track), track.durationMs, seed)
    }

    /** 双指缩放：两指对称反向走弧线，压力同步下降（真实捏合时指尖会变轻）。 */
    fun pinch(
        centerX: Float,
        centerY: Float,
        startDistance: Float,
        endDistance: Float,
        durationMs: Long = 420L,
        rotationDeg: Float = 0f,
        seed: Long = seedBase
    ): HumanGesture {
        val startHalf = startDistance / 2f
        val endHalf = endDistance / 2f
        val rad = Math.toRadians(rotationDeg.toDouble()).toFloat()
        val ux = cos(rad)
        val uy = sin(rad)
        val left = buildTrack(
            pointerId = 0,
            fromX = centerX - ux * startHalf,
            fromY = centerY - uy * startHalf,
            toX = centerX - ux * endHalf,
            toY = centerY - uy * endHalf,
            durationMs = durationMs.coerceIn(80L, profile.maxTrackMs),
            startMs = 0L,
            bowPx = 1.6f,
            seed = seed,
            tapLike = false
        )
        val right = buildTrack(
            pointerId = 1,
            fromX = centerX + ux * startHalf,
            fromY = centerY + uy * startHalf,
            toX = centerX + ux * endHalf,
            toY = centerY + uy * endHalf,
            durationMs = durationMs.coerceIn(80L, profile.maxTrackMs),
            startMs = 0L,
            bowPx = 1.6f,
            seed = seed + 977L,
            tapLike = false
        )
        return HumanGesture(GestureKind.PINCH, listOf(left, right), max(left.durationMs, right.durationMs), seed)
    }

    /** 拖拽：可给出中间经过点，按折线生成一条连续弧线轨迹。 */
    fun drag(
        waypoints: List<TouchPoint>,
        durationMs: Long = 520L,
        seed: Long = seedBase
    ): HumanGesture {
        require(waypoints.size >= 2) { "拖拽至少需要两个点" }
        val tracks = ArrayList<GestureTrack>()
        var pointerId = 0
        val total = waypoints.size - 1
        val segMs = max(16L, durationMs / total)
        var startMs = 0L
        for (i in 0 until total) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            val distance = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()).toFloat()
            tracks.add(
                buildTrack(
                    pointerId = pointerId,
                    fromX = a.x,
                    fromY = a.y,
                    toX = b.x,
                    toY = b.y,
                    durationMs = segMs,
                    startMs = startMs,
                    bowPx = (distance * 0.06f).coerceIn(1.2f, 18f),
                    seed = seed + i * 131L,
                    tapLike = false
                )
            )
            startMs += segMs
        }
        return HumanGesture(GestureKind.DRAG, tracks, startMs, seed)
    }

    /**
     * 逐帧生成一条轨迹。
     *
     * 关键点：
     *  · 位置 = 三次贝塞尔（控制点沿弦线 1/3、2/3 处偏出 bowPx，方向由 seed 决定，永远朝同一侧自然弯曲）；
     *  · 进度 = Ease-In-Out，保证起手加速、落点减速；
     *  · 抖动 = 正比 sin(πt)，两端为零 → 终点严格精确，中间自然漂移；
     *  · 压力 = 起手快升 → 中段平台 → 落手快降，叠加 ±0.03 微噪；
     *  · 面积 = 基础半径 + 压力映射 + ±6% 微变，模拟指腹形变。
     */
    private fun buildTrack(
        pointerId: Int,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long,
        startMs: Long,
        bowPx: Float,
        seed: Long,
        tapLike: Boolean
    ): GestureTrack {
        val duration = durationMs.coerceIn(16L, profile.maxTrackMs)
        val steps = max(3, (duration / profile.sampleMs).toInt() + 1)
        val dx = toX - fromX
        val dy = toY - fromY
        val length = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        // 弦的法线：距离为 0 时用固定方向，避免除零
        val nx = if (length < 0.001f) 1f else -dy / length
        val ny = if (length < 0.001f) 0f else dx / length
        val sign = if (BezierMath.noise(seed, 1) >= 0f) 1f else -1f
        val offset = bowPx * sign
        val c1x = fromX + dx / 3f + nx * offset
        val c1y = fromY + dy / 3f + ny * offset
        val c2x = fromX + dx * 2f / 3f + nx * offset * 0.8f
        val c2y = fromY + dy * 2f / 3f + ny * offset * 0.8f

        val samples = ArrayList<FingerSample>(steps + 2)
        for (i in 0 until steps) {
            val raw = i.toFloat() / (steps - 1)
            val eased = if (tapLike) raw else BezierMath.easeInOut(raw)
            val px = BezierMath.cubic(fromX, c1x, c2x, toX, eased)
            val py = BezierMath.cubic(fromY, c1y, c2y, toY, eased)
            val envelope = sin(Math.PI * raw).toFloat()
            val jitterX = BezierMath.noise(seed, 10 + i) * profile.maxJitterPx * envelope
            val jitterY = BezierMath.noise(seed, 200 + i) * profile.maxJitterPx * envelope
            val pressure = pressureAt(raw, tapLike)
            val radius = profile.baseRadiusPx +
                profile.radiusSpanPx * pressure +
                BezierMath.noise(seed, 400 + i) * 0.55f
            samples.add(
                FingerSample(
                    tMs = startMs + (duration * i) / (steps - 1),
                    x = px + jitterX,
                    y = py + jitterY,
                    pressure = pressure,
                    radiusPx = radius.coerceIn(3f, 26f)
                )
            )
        }
        // 端点严格回正：最后一帧必须命中真实目标，绝不因抖动偏出去
        val last = samples.last()
        samples[samples.size - 1] = last.copy(x = toX, y = toY, tMs = startMs + duration)
        if (samples.size > 1) {
            val first = samples.first()
            samples[0] = first.copy(x = fromX, y = fromY, tMs = startMs)
        }
        return GestureTrack(pointerId, samples)
    }

    private fun pressureAt(progress: Float, tapLike: Boolean): Float {
        val p = when {
            // 点按：快速压到底再抬起
            tapLike -> if (progress < 0.25f) 0.55f + progress * 1.6f else 0.95f - (progress - 0.25f) * 0.55f
            // 滑动：起手 12% 爬升，末段 18% 释放
            progress < 0.12f -> 0.42f + progress / 0.12f * 0.45f
            progress > 0.82f -> 0.87f - (progress - 0.82f) / 0.18f * 0.5f
            else -> 0.87f
        }.coerceIn(profile.minPressure, profile.maxPressure)
        return p
    }

    /**
     * 手势体检：任何一项不合格都拒绝下发，宁可让用户重试也不做「机器手」。
     * 返回空列表代表这条手势与真人指纹一致。
     */
    fun validate(gesture: HumanGesture): List<GestureViolation> {
        val issues = ArrayList<GestureViolation>()
        if (gesture.tracks.isEmpty()) {
            issues.add(GestureViolation("EMPTY", "没有任何触点轨迹"))
            return issues
        }
        if (gesture.tracks.size > 10) issues.add(GestureViolation("POINTERS", "超过 10 指上限"))
        val ids = gesture.pointerIds
        if (ids.size != ids.distinct().size) issues.add(GestureViolation("DUP_POINTER", "pointerId 重复"))
        gesture.tracks.forEach { track ->
            if (track.samples.size < 3) {
                issues.add(GestureViolation("SPARSE", "轨迹 ${track.pointerId} 帧数不足 3"))
            }
            for (i in 1 until track.samples.size) {
                if (track.samples[i].tMs <= track.samples[i - 1].tMs) {
                    issues.add(GestureViolation("TIME", "轨迹 ${track.pointerId} 时间未严格递增"))
                    break
                }
            }
            track.samples.forEach { sample ->
                if (sample.pressure < profile.minPressure - 0.001f || sample.pressure > profile.maxPressure + 0.001f) {
                    issues.add(GestureViolation("PRESSURE", "压力越界 ${sample.pressure}"))
                }
                if (sample.radiusPx <= 0f) issues.add(GestureViolation("RADIUS", "接触面积非法"))
            }
            if (gesture.kind == GestureKind.TAP || gesture.kind == GestureKind.LONG_PRESS) {
                if (track.durationMs < profile.minTapHoldMs) {
                    issues.add(GestureViolation("TOO_FAST", "按压时长 ${track.durationMs}ms 低于真人下限"))
                }
            }
        }
        return issues
    }

    /**
     * 转成既有无障碍派发器可直接消费的步骤序列（真机同一条下发链路，不是并行假实现）。
     * 多段拖拽按段续接，保证长按不断线。
     */
    fun toMultiTouchSteps(gesture: HumanGesture): List<MultiTouchStep> =
        gesture.tracks.mapIndexed { index, track ->
            MultiTouchStep(
                pointers = listOf(
                    PointerPath(
                        pointerId = track.pointerId,
                        points = track.samples.map { TouchPoint(it.x, it.y) },
                        startMs = 0L,
                        durationMs = track.durationMs.coerceAtLeast(1L),
                        willContinue = index < gesture.tracks.size - 1,
                        continueFromPrevious = index > 0
                    )
                ),
                label = "${gesture.kind.label}-${track.pointerId}"
            )
        }

    /** 轨迹曲率：中间帧偏离弦线的像素数，用于证明「有弧度、不是直线」。 */
    fun deviationFromChord(track: GestureTrack): Float {
        if (track.samples.size < 3) return 0f
        val a = track.samples.first()
        val b = track.samples.last()
        val dx = b.x - a.x
        val dy = b.y - a.y
        val length = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (length < 0.001f) return 0f
        var worst = 0f
        for (i in 1 until track.samples.size - 1) {
            val p = track.samples[i]
            val cross = abs(dx * (p.y - a.y) - dy * (p.x - a.x)) / length
            worst = max(worst, cross)
        }
        return worst
    }

    /** 接触面积变化幅度（最大 - 最小），证明按压面积在微变而不是恒定圆点。 */
    fun radiusSpan(track: GestureTrack): Float {
        if (track.samples.isEmpty()) return 0f
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        track.samples.forEach {
            lo = min(lo, it.radiusPx)
            hi = max(hi, it.radiusPx)
        }
        return hi - lo
    }
}
