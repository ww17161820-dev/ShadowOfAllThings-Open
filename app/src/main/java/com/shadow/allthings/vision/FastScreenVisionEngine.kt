package com.shadow.allthings.vision

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 纯原生高速屏幕视觉与游戏/图标特征引擎（FastScreenVisionEngine）。
 *
 * 全部为可解释的传统图像算法：缩放帧、颜色统计、Sobel 边缘、连通域、8×8 图标指纹模板、
 * 血条比例、技能冷却圆、小地图红点与帧间运动。零神经网络、零外部权重、零网络访问。
 */
object FastScreenVisionEngine {

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
    }

    data class IconMatch(val label: String, val score: Float, val box: Box)
    data class GameSignal(
        val healthRatio: Float?,
        val skillCooldownRatio: Float?,
        val minimapRedDots: Int,
        val enemyMotionDx: Float,
        val enemyMotionDy: Float
    )

    data class Result(
        val frameId: Long,
        val width: Int,
        val height: Int,
        val analysisMs: Double,
        val dominantColor: String,
        val edgeDensity: Float,
        val colorHistogram: List<Int>,
        val icons: List<IconMatch>,
        val bars: List<Box>,
        val game: GameSignal,
        val summary: String
    )

    @Volatile
    var lastResult: Result? = null
        private set

    @Volatile
    var frameCount: Long = 0L
        private set

    @Volatile
    var lastAnalysisMs: Double = 0.0
        private set

    private var prevGray: IntArray? = null
    private var prevW = 0
    private var prevH = 0

    private const val WORK_MAX_WIDTH = 160
    private const val ICON_MAX_WIDTH = 144

    fun reset() {
        prevGray = null
        prevW = 0
        prevH = 0
        lastResult = null
        frameCount = 0L
        lastAnalysisMs = 0.0
    }

    /** Android 真机入口：Bitmap → 缩略像素 → 纯算法分析。 */
    fun analyzeBitmap(bitmap: Bitmap, nowMs: Long = System.currentTimeMillis()): Result {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyResult(nowMs)
        val scale = min(1.0, WORK_MAX_WIDTH.toDouble() / w)
        val sw = (w * scale).toInt().coerceAtLeast(16)
        val sh = (h * scale).toInt().coerceAtLeast(16)
        val scaled = if (sw == w && sh == h) bitmap else Bitmap.createScaledBitmap(bitmap, sw, sh, true)
        val pixels = IntArray(sw * sh)
        scaled.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        if (scaled !== bitmap) scaled.recycle()
        return analyze(pixels, sw, sh, nowMs)
    }

    /** 纯函数入口：ARGB 像素数组 → 特征结果；单测直接调用，不依赖 Android 渲染。 */
    fun analyze(pixels: IntArray, width: Int, height: Int, nowMs: Long = System.currentTimeMillis()): Result {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return emptyResult(nowMs)
        val t0 = System.nanoTime()
        frameCount++
        val outW = width.coerceAtMost(WORK_MAX_WIDTH)
        val outH = max(16, (height * outW.toDouble() / width).toInt())
        val work = if (outW == width && outH == height) pixels else downscale(pixels, width, height, outW, outH)

        val gray = IntArray(outW * outH)
        val red = BooleanArray(outW * outH)
        var rSum = 0L; var gSum = 0L; var bSum = 0L
        for (i in work.indices) {
            val p = work[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            rSum += r; gSum += g; bSum += b
            gray[i] = (r * 299 + g * 587 + b * 114) / 1000
            red[i] = r > 150 && r > g * 3 / 2 && r > b * 3 / 2
        }
        val n = work.size.toDouble()
        val dominant = when {
            rSum > gSum * 1.18 && rSum > bSum * 1.18 -> "red"
            gSum > rSum * 1.12 && gSum > bSum * 1.08 -> "green"
            bSum > rSum * 1.15 && bSum > gSum * 1.05 -> "blue"
            abs(rSum - gSum) < n * 14 && abs(gSum - bSum) < n * 14 -> "neutral"
            else -> "mixed"
        }

        val edges = sobelEdges(gray, outW, outH)
        var edgeCount = 0
        for (i in edges.indices) if (edges[i] > 90) edgeCount++
        val edgeDensity = edgeCount.toFloat() / work.size.coerceAtLeast(1)
        val histogram = colorHistogram(work)

        val bars = detectGreenBars(work, outW, outH)
        val health = healthRatio(work, outW, outH, bars.firstOrNull())
        val redDots = countRedDots(red, outW, outH)
        val cooldown = detectCooldown(work, gray, outW, outH)
        val motion = estimateMotion(gray, outW, outH, nowMs)
        val icons = if (outW >= 48 && outH >= 48) matchIcons(gray, outW, outH) else emptyList()
        val analysisMs = (System.nanoTime() - t0) / 1_000_000.0
        lastAnalysisMs = analysisMs
        val result = Result(
            frameId = frameCount,
            width = width,
            height = height,
            analysisMs = analysisMs,
            dominantColor = dominant,
            edgeDensity = edgeDensity,
            colorHistogram = histogram,
            icons = icons,
            bars = bars.take(3),
            game = GameSignal(health, cooldown, redDots, motion.first, motion.second),
            summary = buildSummary(dominant, edgeDensity, icons, health, cooldown, redDots, motion, analysisMs)
        )
        lastResult = result
        return result
    }

    private fun emptyResult(nowMs: Long) = Result(
        0, 0, 0, 0.0, "unknown", 0f, List(64) { 0 }, emptyList(), emptyList(),
        GameSignal(null, null, 0, 0f, 0f), "无可用屏幕帧"
    )

    /** 4×4×4 RGB 粗粒度颜色直方图（64 桶），用于周边广角快速判断场景/色调突变。 */
    private fun colorHistogram(pixels: IntArray): List<Int> {
        val hist = IntArray(64)
        for (p in pixels) {
            val r = ((p shr 16) and 0xff) shr 6
            val g = ((p shr 8) and 0xff) shr 6
            val b = (p and 0xff) shr 6
            hist[(r shl 4) or (g shl 2) or b]++
        }
        return hist.toList()
    }

    private fun downscale(src: IntArray, sw: Int, sh: Int, dw: Int, dh: Int): IntArray {
        val out = IntArray(dw * dh)
        for (y in 0 until dh) {
            val sy = min(sh - 1, y * sh / dh)
            for (x in 0 until dw) {
                val sx = min(sw - 1, x * sw / dw)
                out[y * dw + x] = src[sy * sw + sx]
            }
        }
        return out
    }

    private fun sobelEdges(gray: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val gx = gray[i - w + 1] + 2 * gray[i + 1] + gray[i + w + 1] -
                    gray[i - w - 1] - 2 * gray[i - 1] - gray[i + w - 1]
                val gy = gray[i + w - 1] + 2 * gray[i + w] + gray[i + w + 1] -
                    gray[i - w - 1] - 2 * gray[i - w] - gray[i - w + 1]
                out[i] = (abs(gx) + abs(gy)) / 2
            }
        }
        return out
    }

    private fun detectGreenBars(pixels: IntArray, w: Int, h: Int): List<Box> {
        val out = ArrayList<Box>()
        for (y in 0 until h) {
            var runStart = -1
            for (x in 0..w) {
                val green = x < w && isHealthGreen(pixels[y * w + x])
                if (green && runStart < 0) runStart = x
                if (!green && runStart >= 0) {
                    val len = x - runStart
                    if (len >= max(12, w / 10)) out.add(Box(runStart, max(0, y - 2), x, min(h, y + 3)))
                    runStart = -1
                }
            }
        }
        return out.sortedByDescending { it.width }.take(6)
    }

    private fun isHealthGreen(p: Int): Boolean {
        val r = (p shr 16) and 0xff
        val g = (p shr 8) and 0xff
        val b = p and 0xff
        return g > 130 && g > r + 28 && g > b + 20
    }

    private fun healthRatio(pixels: IntArray, w: Int, h: Int, bar: Box?): Float? {
        if (bar == null || bar.width <= 0) return null
        val y = ((bar.top + bar.bottom) / 2).coerceIn(0, h - 1)
        var green = 0
        var total = 0
        val inLeft = bar.left.coerceIn(0, w - 1)
        val inRight = bar.right.coerceIn(0, w)
        for (x in inLeft until inRight) {
            if (isHealthGreen(pixels[y * w + x])) {
                green++
                total++
            }
        }
        var x = bar.left - 1
        while (x >= 0) {
            val p = pixels[y * w + x]
            if (isHealthGreen(p)) {
                green++
                total++
                x--
            } else if (isDarkTrack(p)) {
                total++
                x--
            } else break
        }
        x = bar.right
        while (x < w) {
            val p = pixels[y * w + x]
            if (isHealthGreen(p)) {
                green++
                total++
                x++
            } else if (isDarkTrack(p)) {
                total++
                x++
            } else break
        }
        if (total <= 0) return null
        val ratio = green.toFloat() / total
        return ratio.coerceIn(0f, 1f)
    }

    /** 深灰轨道：亮度在 28..115 且低饱和，排除近黑背景与高亮 UI。 */
    private fun isDarkTrack(p: Int): Boolean {
        val r = (p shr 16) and 0xff
        val g = (p shr 8) and 0xff
        val b = p and 0xff
        val lum = (r * 299 + g * 587 + b * 114) / 1000
        return lum in 28..115
    }

    private fun countRedDots(red: BooleanArray, w: Int, h: Int): Int {
        val roiW = max(1, w / 4)
        val roiH = max(1, h / 4)
        val x0 = w - roiW
        val visited = BooleanArray(w * h)
        var count = 0
        val queue = IntArray(512)
        for (y in 0 until roiH) {
            for (x in x0 until w) {
                val start = y * w + x
                if (!red[start] || visited[start]) continue
                var head = 0; var tail = 0
                queue[tail++] = start
                visited[start] = true
                var size = 0
                while (head < tail) {
                    val cur = queue[head++]
                    size++
                    val cx = cur % w
                    val cy = cur / w
                    val neighbors = intArrayOf(
                        if (cx > x0) cur - 1 else -1,
                        if (cx + 1 < w) cur + 1 else -1,
                        if (cy > 0) cur - w else -1,
                        if (cy + 1 < roiH) cur + w else -1
                    )
                    for (nb in neighbors) {
                        if (nb >= 0 && red[nb] && !visited[nb] && tail < queue.size) {
                            visited[nb] = true
                            queue[tail++] = nb
                        }
                    }
                }
                if (size in 2..80) count++
            }
        }
        return count
    }

    /** 右下区域寻找暗色圆形冷却遮罩，返回冷却比例（0=无冷却，越大越暗）。 */
    private fun detectCooldown(pixels: IntArray, gray: IntArray, w: Int, h: Int): Float? {
        val x0 = w * 2 / 3
        val y0 = h * 2 / 3
        val rw = w - x0
        val rh = h - y0
        if (rw < 12 || rh < 12) return null
        var dark = 0
        var bright = 0
        var total = 0
        val cx = x0 + rw / 2
        val cy = y0 + rh / 2
        val radius = min(rw, rh) / 3
        if (radius < 5) return null
        for (y in max(0, cy - radius)..min(h - 1, cy + radius)) {
            for (x in max(0, cx - radius)..min(w - 1, cx + radius)) {
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy > radius * radius) continue
                val g = gray[y * w + x]
                if (g < 55) dark++ else if (g > 120) bright++
                total++
            }
        }
        if (total < 30 || bright < 4) return null
        val ratio = dark.toFloat() / total
        return if (ratio > 0.25f) ratio else null
    }

    private fun estimateMotion(gray: IntArray, w: Int, h: Int, nowMs: Long): Pair<Float, Float> {
        val prev = prevGray
        val pw = prevW
        val ph = prevH
        prevGray = gray
        prevW = w
        prevH = h
        if (prev == null || pw != w || ph != h) return 0f to 0f
        var sumX = 0.0
        var sumY = 0.0
        var weight = 0.0
        for (y in 0 until h step 2) {
            for (x in 0 until w step 2) {
                val i = y * w + x
                val d = abs(gray[i] - prev[i])
                if (d > 30) {
                    sumX += (x - w / 2.0) * d
                    sumY += (y - h / 2.0) * d
                    weight += d
                }
            }
        }
        if (weight < 1.0) return 0f to 0f
        return (sumX / weight / w * 4.0).toFloat() to (sumY / weight / h * 4.0).toFloat()
    }

    // ---------------- 图标指纹模板库（内置 ASCII 8×8，无任何外部资源） ----------------

    private val iconAscii: Map<String, List<String>> = mapOf(
        "play" to listOf(
            "........", "..#.....", "..##....", "..###...", "..####..", "..###...", "..##....", "..#....."
        ),
        "pause" to listOf(
            "........", ".##..##.", ".##..##.", ".##..##.", ".##..##.", ".##..##.", ".##..##.", "........"
        ),
        "close" to listOf(
            "........", ".##..##.", "..####..", "...##...", "...##...", "..####..", ".##..##.", "........"
        ),
        "search" to listOf(
            "........", "..####..", ".#....#.", ".#....#.", ".#....#.", "..####..", ".....##.", "......##"
        ),
        "confirm" to listOf(
            "........", "......#.", ".....##.", "#...##..", "##.##...", ".###....", "..#.....", "........"
        ),
        "back" to listOf(
            "........", "...#....", "..##....", ".###....", "..##....", "...#....", "........", "........"
        ),
        "menu" to listOf(
            "........", ".######.", "........", ".######.", "........", ".######.", "........", "........"
        ),
        "cart" to listOf(
            "........", ".##.....", ".##..#.#", ".##....#", "..##..#.", "...#....", "...###..", "........"
        ),
        "mic" to listOf(
            "........", "...##...", "...##...", "...##...", "...##...", "..#..#..", "...##...", "........"
        ),
        "send" to listOf(
            "........", "###.....", ".####...", "..####..", "...###..", "..##....", ".##.....", "#......."
        )
    )

    private val templates: Map<String, IntArray> by lazy {
        iconAscii.mapValues { (_, rows) ->
            IntArray(64) { i -> if (rows[i / 8][i % 8] == '#') 1 else 0 }
        }
    }

    fun iconLibraryLabels(): List<String> = templates.keys.sorted()

    /** 用内置模板在灰度帧中扫描图标；先粗筛窗口对比度，再做掩码 F1 匹配。 */
    fun matchIcons(gray: IntArray, w: Int, h: Int, minScore: Float = 0.78f): List<IconMatch> {
        if (w < 8 || h < 8) return emptyList()
        val hits = ArrayList<IconMatch>()
        val cell = max(2, min(w, h) / 24)
        val size = cell * 8
        val stride = max(2, cell)
        val mask = IntArray(64)
        for (y in 0..(h - size) step stride) {
            for (x in 0..(w - size) step stride) {
                var sum = 0
                var sumSq = 0
                var count = 0
                for (cy in 0 until 8) for (cx in 0 until 8) {
                    val px = x + cx * cell
                    val py = y + cy * cell
                    var avg = 0
                    for (dy in 0 until cell) for (dx in 0 until cell) {
                        val g = gray[(py + dy) * w + (px + dx)]
                        avg += g; sum += g; sumSq += g * g; count++
                    }
                    avg /= (cell * cell)
                    mask[cy * 8 + cx] = avg
                }
                val mean = sum.toDouble() / count.coerceAtLeast(1)
                val variance = sumSq.toDouble() / count.coerceAtLeast(1) - mean * mean
                if (variance < 220.0) continue
                // 局部自动二值化：暗图案或亮图案两种极性都试
                var bestLabel = ""
                var bestScore = 0f
                for ((label, tmpl) in templates) {
                    val scoreDark = maskScore(mask, tmpl, dark = true)
                    val scoreLight = maskScore(mask, tmpl, dark = false)
                    val s = max(scoreDark, scoreLight)
                    if (s > bestScore) {
                        bestScore = s
                        bestLabel = label
                    }
                }
                if (bestScore >= minScore) {
                    val b = Box(x, y, x + size, y + size)
                    hits.add(IconMatch(bestLabel, bestScore, b))
                }
            }
        }
        // 非极大值抑制：同标签重叠框只保留分数最高
        val kept = ArrayList<IconMatch>()
        for (hit in hits.sortedByDescending { it.score }) {
            if (kept.none { it.label == hit.label && overlap(it.box, hit.box) > 0.35f } && kept.size < 16) {
                kept.add(hit)
            }
        }
        return kept
    }

    private fun maskScore(mask: IntArray, tmpl: IntArray, dark: Boolean): Float {
        var minV = 255; var maxV = 0
        for (v in mask) { if (v < minV) minV = v; if (v > maxV) maxV = v }
        val range = max(1, maxV - minV)
        val th = minV + range * 0.45f
        var tp = 0; var fp = 0; var fn = 0; var union = 0
        for (i in 0 until 64) {
            val valMask = if (dark) mask[i] <= th else mask[i] >= th
            val t = tmpl[i] == 1
            if (valMask && t) tp++
            else if (valMask && !t) { fp++; union++ }
            else if (!valMask && t) { fn++; union++ }
            if (t || valMask) union += 0
        }
        if (tp == 0) return 0f
        val f1 = 2f * tp / (2f * tp + fp + fn)
        return f1
    }

    private fun overlap(a: Box, b: Box): Float {
        val l = max(a.left, b.left)
        val t = max(a.top, b.top)
        val r = min(a.right, b.right)
        val bo = min(a.bottom, b.bottom)
        if (r <= l || bo <= t) return 0f
        val inter = (r - l) * (bo - t)
        return inter.toFloat() / min(a.width * a.height, b.width * b.height).coerceAtLeast(1)
    }

    private fun buildSummary(
        dominant: String,
        edgeDensity: Float,
        icons: List<IconMatch>,
        health: Float?,
        cooldown: Float?,
        redDots: Int,
        motion: Pair<Float, Float>,
        ms: Double
    ): String {
        val sb = StringBuilder()
        sb.append("主色=$dominant 边缘密度=${"%.2f".format(edgeDensity)}")
        if (icons.isNotEmpty()) sb.append(" 图标=").append(icons.take(3).joinToString(",") { "${it.label}(${"%.2f".format(it.score)})" })
        health?.let { sb.append(" 血条=${(it * 100).toInt()}%") }
        cooldown?.let { sb.append(" 冷却遮罩=${(it * 100).toInt()}%") }
        if (redDots > 0) sb.append(" 小地图红点=$redDots")
        if (abs(motion.first) > 0.05f || abs(motion.second) > 0.05f) {
            sb.append(" 运动=(${"%.2f".format(motion.first)},${"%.2f".format(motion.second)})")
        }
        sb.append(" 用时=${"%.1f".format(ms)}ms")
        return sb.toString()
    }
}
