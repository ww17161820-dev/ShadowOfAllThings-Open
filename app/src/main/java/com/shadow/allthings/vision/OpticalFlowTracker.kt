package com.shadow.allthings.vision

import kotlin.math.abs

data class MotionVector(val dx: Int, val dy: Int, val confidence: Float)

/**
 * 跨帧光流运动追踪：对相邻两帧灰度图做块匹配（SAD），预判目标运动方向。
 */
object OpticalFlowTracker {

    fun estimate(
        prev: IntArray,
        curr: IntArray,
        width: Int,
        height: Int,
        block: Int = 16,
        search: Int = 6
    ): MotionVector {
        if (width <= 0 || height <= 0 || prev.size < width * height || curr.size < width * height) {
            return MotionVector(0, 0, 0f)
        }
        val bw = block.coerceAtMost(width)
        val bh = block.coerceAtMost(height)
        val cx = (width - bw) / 2
        val cy = (height - bh) / 2
        var bestSad = Long.MAX_VALUE
        var bestDx = 0
        var bestDy = 0
        var evaluated = 0
        for (dy in -search..search) for (dx in -search..search) {
            val tx = cx + dx
            val ty = cy + dy
            if (tx < 0 || ty < 0 || tx + bw > width || ty + bh > height) continue
            var sad = 0L
            var y = 0
            while (y < bh) {
                var x = 0
                val pRow = (cy + y) * width + cx
                val cRow = (ty + y) * width + tx
                while (x < bw) {
                    sad += abs(prev[pRow + x] - curr[cRow + x])
                    x++
                }
                y++
            }
            evaluated++
            if (sad < bestSad) {
                bestSad = sad
                bestDx = dx
                bestDy = dy
            }
        }
        val maxSad = (255.0 * bw * bh).coerceAtLeast(1.0)
        val confidence = if (evaluated == 0) 0f
        else (1.0 - bestSad / maxSad).toFloat().coerceIn(0f, 1f)
        return MotionVector(bestDx, bestDy, confidence)
    }

    /** 按当前速度预判下一帧目标位置。 */
    fun predict(x: Int, y: Int, vector: MotionVector, framesAhead: Int = 1): Pair<Int, Int> =
        (x + vector.dx * framesAhead) to (y + vector.dy * framesAhead)

    /** 灰度化 ARGB 像素。 */
    fun toGray(pixels: IntArray): IntArray = IntArray(pixels.size) { i ->
        val p = pixels[i]
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        (r * 299 + g * 587 + b * 114) / 1000
    }
}
