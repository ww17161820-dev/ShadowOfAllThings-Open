package com.shadow.allthings.vision

data class Roi(val x: Int, val y: Int, val w: Int, val h: Int, val label: String = "") {
    val right: Int get() = x + w
    val bottom: Int get() = y + h
    val centerX: Int get() = x + w / 2
    val centerY: Int get() = y + h / 2

    fun clip(frameW: Int, frameH: Int): Roi? {
        if (frameW <= 0 || frameH <= 0) return null
        if (x >= frameW || y >= frameH || right <= 0 || bottom <= 0) return null
        val nx = x.coerceIn(0, frameW - 1)
        val ny = y.coerceIn(0, frameH - 1)
        val nw = right.coerceIn(nx + 1, frameW) - nx
        val nh = bottom.coerceIn(ny + 1, frameH) - ny
        return if (nw <= 0 || nh <= 0) null else Roi(nx, ny, nw, nh, label)
    }
}

/**
 * 屏幕局部 ROI 视觉追踪盯梢器：只在 ROI 内寻找目标色/特征质心，低功耗持续跟随。
 */
class RoiTracker {

    fun locate(frame: IntArray, frameW: Int, frameH: Int, roi: Roi, isTarget: (Int) -> Boolean): Roi? {
        val clipped = roi.clip(frameW, frameH) ?: return null
        var sumX = 0L
        var sumY = 0L
        var count = 0
        var minX = frameW
        var maxX = -1
        var minY = frameH
        var maxY = -1
        for (y in clipped.y until clipped.bottom) {
            for (x in clipped.x until clipped.right) {
                val pixel = frame[y * frameW + x]
                if (isTarget(pixel)) {
                    sumX += x
                    sumY += y
                    count++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (count == 0) return null
        val cx = (sumX / count).toInt()
        val cy = (sumY / count).toInt()
        val halfW = ((maxX - minX) / 2 + 2).coerceAtLeast(4)
        val halfH = ((maxY - minY) / 2 + 2).coerceAtLeast(4)
        return Roi(cx - halfW, cy - halfH, halfW * 2, halfH * 2, roi.label)
    }

    fun track(frame: IntArray, frameW: Int, frameH: Int, roi: Roi, isTarget: (Int) -> Boolean): Roi {
        return locate(frame, frameW, frameH, roi, isTarget) ?: roi
    }

    fun distanceToCenter(frameW: Int, frameH: Int, roi: Roi): Double {
        val dx = roi.centerX - frameW / 2.0
        val dy = roi.centerY - frameH / 2.0
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}
