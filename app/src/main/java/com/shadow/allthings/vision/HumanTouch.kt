package com.shadow.allthings.vision

import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** 类人触控：在目标点附近随机偏移，避免每次点在同一像素形成机械轨迹。 */
object HumanTouch {

    /**
     * 2.0.5：真随机扰动种子。
     * 旧实现依赖 System.nanoTime() 作为种子，高频循环里可能拿到同一时间片 → 500 次轨迹完全一致。
     * 现在用 SecureRandom + 单调计数混合，保证每次扰动的种子都不同。
     */
    private val seedSource = SecureRandom()
    private val seedCounter = AtomicLong(0L)

    fun freshSeed(): Long =
        seedSource.nextLong() xor (seedCounter.incrementAndGet() * 0x9E3779B1L)

    fun jitter(x: Int, y: Int, radius: Int = 6): Pair<Int, Int> {
        val rnd = Random(freshSeed())
        val dx = rnd.nextInt(-radius, radius + 1)
        val dy = rnd.nextInt(-radius, radius + 1)
        return (x + dx) to (y + dy)
    }

    fun jitterAxis(value: Float, radius: Float = 8f): Float =
        value + Random(freshSeed()).nextFloat() * radius * 2f - radius

    /** 滑动路径两端都加小偏移，避免固定直线。 */
    fun swipePath(fromX: Float, fromY: Float, toX: Float, toY: Float): FloatArray =
        floatArrayOf(
            jitterAxis(fromX), jitterAxis(fromY),
            jitterAxis(toX), jitterAxis(toY)
        )

    fun gestureDurationMs(base: Long = 60): Long =
        (base + Random(freshSeed()).nextLong(-12, 13)).coerceAtLeast(30)
}
