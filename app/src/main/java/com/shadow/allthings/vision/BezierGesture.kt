package com.shadow.allthings.vision

import java.util.Random
import kotlin.math.pow

data class GesturePoint(val x: Float, val y: Float, val t: Float)

/**
 * 仿真人手指手势：三次贝塞尔曲线 + 控制点抖动 + 非匀速（缓入缓出）速度曲线。
 */
object BezierGesture {

    /** 2.0.5：真随机扰动种子（SecureRandom + 单调计数混合），500 次手势不会出现同一条轨迹。 */
    private val seedSource = java.security.SecureRandom()
    private val seedCounter = java.util.concurrent.atomic.AtomicLong(0L)

    fun freshSeed(): Long =
        seedSource.nextLong() xor (seedCounter.incrementAndGet() * 0x9E3779B1L)

    fun cubic(
        x0: Float, y0: Float, x1: Float, y1: Float,
        steps: Int = 24,
        jitter: Float = 2.5f,
        seed: Long = freshSeed()
    ): List<GesturePoint> {
        val n = steps.coerceIn(4, 240)
        val rnd = Random(seed)
        val dx = x1 - x0
        val dy = y1 - y0
        val len = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
        // 垂直于滑动方向的法向抖动，模拟人手不完美直线
        val nx = -dy / len
        val ny = dx / len
        val c1x = x0 + dx * 0.30f + nx * (rnd.nextFloat() - 0.5f) * jitter * 4f
        val c1y = y0 + dy * 0.30f + ny * (rnd.nextFloat() - 0.5f) * jitter * 4f
        val c2x = x0 + dx * 0.72f + nx * (rnd.nextFloat() - 0.5f) * jitter * 4f
        val c2y = y0 + dy * 0.72f + ny * (rnd.nextFloat() - 0.5f) * jitter * 4f
        return (0..n).map { i ->
            val u = i.toFloat() / n
            val t = easeInOut(u)
            val v = 1f - t
            val bx = v * v * v * x0 + 3f * v * v * t * c1x + 3f * v * t * t * c2x + t * t * t * x1
            val by = v * v * v * y0 + 3f * v * v * t * c1y + 3f * v * t * t * c2y + t * t * t * y1
            val jx = (rnd.nextFloat() - 0.5f) * jitter
            val jy = (rnd.nextFloat() - 0.5f) * jitter
            GesturePoint(bx + jx, by + jy, u)
        }
    }

    private fun easeInOut(u: Float): Float =
        if (u < 0.5f) 2f * u * u else 1f - (-2f * u + 2f).pow(2) / 2f

    /** 生成一次完整滑动手势（起止点 + 速度曲线），供无障碍注入使用。 */
    fun swipe(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 24, seed: Long = freshSeed()): List<GesturePoint> =
        cubic(x0, y0, x1, y1, steps, 2.0f, seed)

    /** 按时间戳计算每步 durationMs，总计约 durationMs。 */
    fun durations(points: List<GesturePoint>, totalMs: Long): List<Long> {
        if (points.size <= 1) return listOf(totalMs)
        val out = ArrayList<Long>(points.size - 1)
        for (i in 1 until points.size) {
            val dt = ((points[i].t - points[i - 1].t).coerceAtLeast(0.0001f) * totalMs).toLong()
                .coerceAtLeast(2L)
            out.add(dt)
        }
        return out
    }
}
