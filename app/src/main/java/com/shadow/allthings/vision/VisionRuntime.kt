package com.shadow.allthings.vision

import android.graphics.Bitmap
import com.shadow.allthings.core.CapabilityGuard

/**
 * 屏幕视觉运行态：把光流运动追踪 + ROI 局部盯梢真正接到 ScreenCaptureService 的每一帧。
 * 只在对应能力卡开启时计算，低功耗（每帧缩到 48×48、200ms 节流）。
 */
object VisionRuntime {

    private const val GRID = 48
    private const val MIN_INTERVAL_MS = 180L

    @Volatile var lastFlow: MotionVector = MotionVector(0, 0, 0f)
        private set
    @Volatile var lastRoi: Roi? = null
        private set
    @Volatile var predictedPoint: Pair<Int, Int>? = null
        private set
    @Volatile var frameCount: Int = 0
        private set
    @Volatile var lastFrameAt: Long = 0L
        private set
    @Volatile var lastSummary: String = "等待屏幕帧"
        private set

    private var prevGray: IntArray? = null
    private var lastProcessedAt = 0L
    private val roiTracker = RoiTracker()
    private var trackRoi = Roi(GRID / 4, GRID / 4, GRID / 2, GRID / 2, "focus")

    fun onFrame(bitmap: Bitmap) {
        frameCount++
        lastFrameAt = System.currentTimeMillis()
        val now = System.currentTimeMillis()
        if (now - lastProcessedAt < MIN_INTERVAL_MS) return
        lastProcessedAt = now
        val flowOn = CapabilityGuard.isOn("optical_flow")
        val roiOn = CapabilityGuard.isOn("roi_tracker")
        if (!flowOn && !roiOn) {
            lastSummary = "光流/ROI 能力卡均已关闭"
            return
        }
        val scaled = Bitmap.createScaledBitmap(bitmap, GRID, GRID, true)
        val pixels = IntArray(GRID * GRID)
        scaled.getPixels(pixels, 0, GRID, 0, 0, GRID, GRID)
        if (scaled !== bitmap) scaled.recycle()
        val gray = OpticalFlowTracker.toGray(pixels)
        var summary = ArrayList<String>()
        if (flowOn) {
            val prev = prevGray
            if (prev != null) {
                val mv = OpticalFlowTracker.estimate(prev, gray, GRID, GRID, block = 10, search = 4)
                lastFlow = mv
                predictedPoint = lastRoi?.let { r ->
                    OpticalFlowTracker.predict(
                        ((r.centerX.toFloat() / GRID) * bitmap.width).toInt(),
                        ((r.centerY.toFloat() / GRID) * bitmap.height).toInt(),
                        mv, 2
                    )
                } ?: predictedPoint
                summary.add("光流 dx=${mv.dx} dy=${mv.dy} 置信=${"%.2f".format(mv.confidence)}")
            }
            prevGray = gray
        }
        if (roiOn) {
            var sum = 0L
            for (v in gray) sum += v
            val avg = sum / gray.size
            val threshold = (avg + 18).toInt()
            val located = roiTracker.locate(gray, GRID, GRID, trackRoi) { p -> p > threshold }
            if (located != null) {
                lastRoi = located
                if (flowOn) {
                    predictedPoint = OpticalFlowTracker.predict(located.centerX, located.centerY, lastFlow, 2)
                }
                summary.add("ROI (${located.centerX},${located.centerY})")
            } else {
                summary.add("ROI 未锁定")
            }
        }
        lastSummary = if (summary.isEmpty()) lastSummary else summary.joinToString("；")
    }

    fun reset() {
        prevGray = null
        lastFlow = MotionVector(0, 0, 0f)
        lastRoi = null
        predictedPoint = null
        trackRoi = Roi(GRID / 4, GRID / 4, GRID / 2, GRID / 2, "focus")
        lastSummary = "已重置"
    }
}
