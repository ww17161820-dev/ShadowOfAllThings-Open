package com.shadow.allthings.vision

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

/**
 * 端侧图标模板匹配（OpenCV）：在实时截屏里找游戏按钮、图标、地图标记。
 * 归一化互相关 + 非极大值抑制，返回屏幕像素坐标。
 */
object TemplateMatcher {

    data class Hit(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val score: Double,
        val scale: Double = 1.0
    ) {
        val centerX: Int get() = left + width / 2
        val centerY: Int get() = top + height / 2
    }

    @Volatile
    private var loaded = false

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        loaded = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") {
            System.loadLibrary("opencv_java4")
            true
        }.getOrElse { false }
        return loaded
    }

    fun match(
        screen: Bitmap,
        template: Bitmap,
        threshold: Double = 0.72,
        maxHits: Int = 6
    ): List<Hit> {
        if (!ensureLoaded()) return emptyList()
        if (screen.width < template.width || screen.height < template.height) return emptyList()
        val screenMat = Mat()
        val templateMat = Mat()
        val grayScreen = Mat()
        val grayTemplate = Mat()
        val result = Mat()
        val suppressed = Mat()
        try {
            Utils.bitmapToMat(screen, screenMat)
            Utils.bitmapToMat(template, templateMat)
            Imgproc.cvtColor(screenMat, grayScreen, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.cvtColor(templateMat, grayTemplate, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.matchTemplate(grayScreen, grayTemplate, result, Imgproc.TM_CCOEFF_NORMED)
            result.copyTo(suppressed)

            val hits = ArrayList<Hit>(maxHits)
            for (i in 0 until maxHits) {
                val minMax = Core.minMaxLoc(suppressed)
                if (minMax.maxVal < threshold) break
                hits.add(
                    Hit(
                        left = minMax.maxLoc.x.toInt(),
                        top = minMax.maxLoc.y.toInt(),
                        width = template.width,
                        height = template.height,
                        score = minMax.maxVal
                    )
                )
                // 非极大值抑制：涂抹命中区域，避免同一个按钮重复计数
                val left = (minMax.maxLoc.x - template.width / 2.0).toInt().coerceAtLeast(0)
                val top = (minMax.maxLoc.y - template.height / 2.0).toInt().coerceAtLeast(0)
                val width = (template.width * 2).coerceAtMost(suppressed.cols() - left)
                val height = (template.height * 2).coerceAtMost(suppressed.rows() - top)
                if (width <= 0 || height <= 0) break
                Imgproc.rectangle(
                    suppressed,
                    Point(left.toDouble(), top.toDouble()),
                    Point((left + width).toDouble(), (top + height).toDouble()),
                    Scalar(0.0),
                    -1
                )
            }
            return hits.sortedByDescending { it.score }
        } catch (t: Throwable) {
            return emptyList()
        } finally {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") { screenMat.release() }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") { templateMat.release() }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") { grayScreen.release() }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") { grayTemplate.release() }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") { result.release() }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") { suppressed.release() }
        }
    }

    /**
     * 多尺度匹配：不同屏幕比例/分辨率下图标会缩放，用 0.7~1.3 多档模板逐个匹配，
     * 再按匹配度合并去重，取最优的几个位置。
     */
    fun matchMultiScale(
        screen: Bitmap,
        template: Bitmap,
        threshold: Double = 0.72,
        maxHits: Int = 4,
        scales: List<Double> = listOf(0.7, 0.85, 1.0, 1.15, 1.3)
    ): List<Hit> {
        val candidates = ArrayList<Hit>()
        for (scale in scales) {
            val scaled = if (kotlin.math.abs(scale - 1.0) < 0.01) template else com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") {
                Bitmap.createScaledBitmap(
                    template,
                    (template.width * scale).toInt().coerceAtLeast(8),
                    (template.height * scale).toInt().coerceAtLeast(8),
                    true
                )
            }.getOrNull() ?: continue
            if (scaled.width > screen.width || scaled.height > screen.height) continue
            match(screen, scaled, threshold, maxHits).forEach { hit ->
                candidates.add(hit.copy(scale = scale))
            }
            if (scaled !== template) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateMatcher") { scaled.recycle() }
        }
        if (candidates.isEmpty()) return emptyList()
        val sorted = candidates.sortedByDescending { it.score }
        val merged = ArrayList<Hit>(maxHits)
        for (hit in sorted) {
            val duplicated = merged.any { kept ->
                val dx = kept.centerX - hit.centerX
                val dy = kept.centerY - hit.centerY
                val radius = minOf(kept.width, kept.height, hit.width, hit.height) / 2
                dx * dx + dy * dy < radius * radius
            }
            if (!duplicated) merged.add(hit)
            if (merged.size >= maxHits) break
        }
        return merged
    }
}
