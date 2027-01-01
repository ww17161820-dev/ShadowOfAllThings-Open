package com.shadow.allthings.vision

import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.random.Random

/**
 * 第 29 卡：动手 · 手眼协调闭环微操与自纠错。
 *
 * 纯算法部分实现：偏差半程补偿、重试微调、节拍连发、绕障路径规划与 50ms 级闭环执行器。
 * 真实主链路在 AccessibilityBridge 视觉点击后调用，用最新画面反馈校正下一次落点。
 */
data class Point2(val x: Int, val y: Int)

data class RectI(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun contains(p: Point2): Boolean = p.x in left..right && p.y in top..bottom
}

data class HandEyeAttempt(
    val attempt: Int,
    val tapped: Point2,
    val observed: Point2?,
    val deltaX: Int,
    val deltaY: Int,
    val corrected: Boolean,
    val verified: Boolean,
    val note: String
)

data class HandEyeResult(
    val success: Boolean,
    val attempts: List<HandEyeAttempt>,
    val finalPoint: Point2?,
    val elapsedMs: Long,
    val reason: String
)

object HandEyeLoop {

    const val MIN_INTERVAL_MS = 50L

    /** 画面观测点相对落点有偏差时，向落点方向回补一半偏差防止过冲；偏差在容差内则采用观测中心。 */
    fun correctPoint(lastTapped: Point2, observed: Point2, tolerance: Int = 12): Point2 {
        val dx = observed.x - lastTapped.x
        val dy = observed.y - lastTapped.y
        if (abs(dx) <= tolerance && abs(dy) <= tolerance) return observed
        return Point2(observed.x - dx / 2, observed.y - dy / 2)
    }

    fun clamp(point: Point2, width: Int, height: Int): Point2 =
        Point2(point.x.coerceIn(0, width.coerceAtLeast(1) - 1), point.y.coerceIn(0, height.coerceAtLeast(1) - 1))

    /** 未生效时的毫秒级微调补点：按尝试次数加入 1~4px 偏置，避免正好点在同一条缝上。 */
    fun planRetry(
        attempt: Int,
        target: Point2,
        observed: Point2?,
        tolerance: Int = 12,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400,
        seed: Long = 0L
    ): Point2 {
        val base = when {
            observed == null -> target
            abs(observed.x - target.x) > tolerance || abs(observed.y - target.y) > tolerance ->
                correctPoint(observed, target, tolerance)
            else -> observed
        }
        val rnd = Random(seed + attempt * 31L)
        val jitter = (attempt.coerceAtLeast(1) * 2).coerceAtMost(10)
        val dx = rnd.nextInt(-jitter, jitter + 1)
        val dy = rnd.nextInt(-jitter, jitter + 1)
        return clamp(Point2(base.x + dx, base.y + dy), screenWidth, screenHeight)
    }

    /** 游戏技能节拍连发：返回每次动作前的等待毫秒，最小间隔钳制在 50ms。 */
    fun burstSchedule(count: Int, intervalMs: Long = 50L, jitterMs: Int = 4, seed: Long = 7L): List<Long> {
        if (count <= 0) return emptyList()
        val rnd = Random(seed)
        val base = intervalMs.coerceAtLeast(MIN_INTERVAL_MS)
        return List(count) {
            (base + if (jitterMs > 0) rnd.nextInt(-jitterMs, jitterMs + 1) else 0).coerceAtLeast(MIN_INTERVAL_MS)
        }
    }

    /** 多路径自动绕障：直线路径若穿过障碍，则从障碍上方/下方绕行。 */
    fun routeAroundObstacle(
        from: Point2,
        to: Point2,
        obstacles: List<RectI>,
        steps: Int = 8,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400
    ): List<Point2> {
        val n = steps.coerceIn(2, 64)
        fun straight(a: Point2, b: Point2): List<Point2> = List(n) { i ->
            val t = i.toDouble() / (n - 1)
            Point2((a.x + (b.x - a.x) * t).toInt(), (a.y + (b.y - a.y) * t).toInt())
        }
        val direct = straight(from, to)
        val blocker = obstacles.firstOrNull { rect ->
            direct.any { p -> p != from && p != to && rect.contains(p) }
        } ?: return direct
        val clearance = 12
        val above = blocker.top - clearance
        val below = blocker.bottom + clearance
        val leftX = (blocker.left - clearance).coerceAtLeast(0)
        val rightX = (blocker.right + clearance).coerceAtMost(screenWidth - 1)
        // 沿障碍外沿走折线：起点 → 左上/左下 → 右上/右下 → 终点
        val (p1, p2) = when {
            above >= 0 -> Point2(leftX, above) to Point2(rightX, above)
            below < screenHeight -> Point2(leftX, below) to Point2(rightX, below)
            else -> Point2(leftX, blocker.top.coerceAtLeast(0)) to Point2(leftX, blocker.bottom.coerceAtMost(screenHeight - 1))
        }
        fun segment(a: Point2, b: Point2, count: Int, includeStart: Boolean, includeEnd: Boolean): List<Point2> {
            val c = count.coerceAtLeast(2)
            return List(c) { i ->
                val t = i.toDouble() / (c - 1)
                Point2((a.x + (b.x - a.x) * t).toInt(), (a.y + (b.y - a.y) * t).toInt())
            }.filterIndexed { i, _ -> (includeStart || i > 0) && (includeEnd || i < c - 1) }
        }
        val per = maxOf(2, n / 3 + 1)
        val path = ArrayList<Point2>()
        path.addAll(segment(from, p1, per, includeStart = true, includeEnd = false))
        path.addAll(segment(p1, p2, per, includeStart = true, includeEnd = true))
        path.addAll(segment(p2, to, per, includeStart = false, includeEnd = true))
        return path
    }

    /** 1.16.6 陌生界面探索落点：候选中心 + 首次失败后的手眼微调偏置，防止点在控件缝隙。 */
    fun unknownTarget(
        candidate: com.shadow.allthings.automation.UnknownUiNavigator.Candidate,
        attempt: Int = 1,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400
    ): Point2 {
        val base = Point2(candidate.element.centerX, candidate.element.centerY)
        return if (attempt <= 1) base
        else planRetry(attempt, base, null, 12, screenWidth, screenHeight)
    }

    /**
     * 1.16.6 陌生界面自主探索闭环：把多步试探导航器与手眼落点算法接在一起，
     * 点错返回换路、成功沉淀 ui_structures，坐标统一经手眼补偿后再注入。
     */
    suspend fun runUnknownNavigation(
        goal: String,
        maxSteps: Int = 600,
        maxPaths: Int = 2,
        maxDeadTaps: Int = 2,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400,
        snapshot: suspend () -> com.shadow.allthings.automation.ScreenSnapshot?,
        tapAt: suspend (Point2, com.shadow.allthings.automation.UnknownUiNavigator.Candidate) -> Boolean,
        back: suspend () -> Boolean,
        idle: suspend () -> Unit = {},
        onScreen: (com.shadow.allthings.automation.ScreenSnapshot) -> Unit = {},
        onLearned: (String, List<String>) -> Unit = { _, _ -> },
        iconHints: (com.shadow.allthings.automation.ScreenSnapshot) -> Map<String, String> = { emptyMap() }
    ): com.shadow.allthings.automation.UnknownUiNavigator.RunResult =
        com.shadow.allthings.automation.UnknownUiNavigator.run(
            goal = goal,
            maxSteps = maxSteps,
            maxPaths = maxPaths,
            maxDeadTaps = maxDeadTaps,
            width = screenWidth,
            height = screenHeight,
            snapshot = snapshot,
            tap = { cand ->
                tapAt(unknownTarget(cand, 1, screenWidth, screenHeight), cand)
            },
            back = back,
            idle = idle,
            onScreen = onScreen,
            onLearned = onLearned,
            iconHints = iconHints
        )

    /**
     * 真实闭环执行：每次定位→点击→等待至少 intervalMs→重新定位并验证；
     * 未生效时按画面位移自动微调补点，最多 maxAttempts 次，全程记录每轮偏差。
     */
    suspend fun run(
        target: Point2? = null,
        locate: suspend () -> Point2?,
        tap: suspend (Point2) -> Boolean,
        verify: suspend (HandEyeAttempt) -> Boolean,
        maxAttempts: Int = 3,
        intervalMs: Long = MIN_INTERVAL_MS,
        tolerance: Int = 12,
        onAttempt: (HandEyeAttempt) -> Unit = {}
    ): HandEyeResult {
        val started = System.nanoTime()
        val attempts = ArrayList<HandEyeAttempt>()
        var lastTap: Point2? = null
        val gap = intervalMs.coerceAtLeast(MIN_INTERVAL_MS)
        for (i in 1..maxAttempts.coerceAtLeast(1)) {
            val observed = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandEyeLoop") { locate() }.getOrNull()
            val point = when {
                lastTap != null && observed != null -> correctPoint(lastTap, observed, tolerance)
                observed != null -> observed
                target != null -> if (lastTap == null) target else planRetry(i, target, lastTap, tolerance)
                else -> null
            } ?: continue
            val tapped = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandEyeLoop") { tap(point) }.getOrDefault(false)
            if (gap > 0) delay(gap)
            val fresh = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandEyeLoop") { locate() }.getOrNull()
            val deltaX = (fresh?.x ?: point.x) - point.x
            val deltaY = (fresh?.y ?: point.y) - point.y
            val attempt = HandEyeAttempt(
                attempt = i,
                tapped = point,
                observed = fresh,
                deltaX = deltaX,
                deltaY = deltaY,
                corrected = lastTap != null,
                verified = false,
                note = if (tapped) "已点击 (${point.x},${point.y}) 并复核画面" else "点击注入失败"
            )
            val ok = tapped && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandEyeLoop") { verify(attempt) }.getOrDefault(false)
            val finalAttempt = attempt.copy(verified = ok)
            attempts.add(finalAttempt)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HandEyeLoop") { onAttempt(finalAttempt) }
            lastTap = point
            if (ok) {
                return HandEyeResult(
                    true, attempts, point, (System.nanoTime() - started) / 1_000_000,
                    "闭环成功：第 $i 次命中，偏差 (${deltaX},${deltaY})"
                )
            }
        }
        return HandEyeResult(
            false, attempts, lastTap, (System.nanoTime() - started) / 1_000_000,
            "闭环未确认：已执行 ${attempts.size} 次尝试并记录偏差"
        )
    }
}
