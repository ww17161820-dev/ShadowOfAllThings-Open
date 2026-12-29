package com.shadow.allthings.vision

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.shadow.allthings.care.CareMemory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 摄像头感知：CameraX 前置分析流 + 纯手写像素传统算法。
 *
 * 零第三方识别组件、零人脸识别网络、零表情分类模型：
 *  - 把 YUV_420_888 抽样成约 48×N 网格，按 YCbCr 肤色范围（Y>60，77≤Cb≤127，133≤Cr≤173）统计；
 *  - 对肤色网格做 8 邻域连通域聚类，判断「是否可能有 1 人 / 多人」；
 *  - 结合帧间亮度差判断画面运动；
 *  - 只做「疑似有人 / 画面变化」的保守判断，绝不声称识别身份、情绪或精准人数，不外传、不存图。
 */
object FaceWatcher {

    @Volatile
    var running: Boolean = false
        private set

    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var lastEmitAt = 0L
    private var prevLuma: FloatArray? = null

    fun start(
        context: Context,
        owner: LifecycleOwner,
        onEvent: (String) -> Unit
    ): Boolean {
        if (running) return true
        val appContext = context.applicationContext
        val executor = ContextCompat.getMainExecutor(appContext)
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FaceWatcher") {
                val cameraProvider = future.get()
                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                imageAnalysis.setAnalyzer(executor) { proxy ->
                    analyze(appContext, proxy, onEvent)
                }
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    owner, CameraSelector.DEFAULT_FRONT_CAMERA, imageAnalysis
                )
                provider = cameraProvider
                analysis = imageAnalysis
                running = true
            }.onFailure {
                onEvent("摄像头启动失败：${it.message ?: it.javaClass.simpleName}")
            }
        }, executor)
        return true
    }

    private fun analyze(context: Context, proxy: ImageProxy, onEvent: (String) -> Unit) {
        val now = System.currentTimeMillis()
        if (now - lastEmitAt < 3000) {
            proxy.close()
            return
        }
        val observation = runCatching { inspect(proxy) }.getOrNull()
        proxy.close()
        if (observation == null) return
        lastEmitAt = now
        val message = when {
            observation.clusters >= 2 -> "检测到多处肤色区域（约 ${observation.clusters} 处，可能有多人）"
            observation.clusters == 1 -> "检测到肤色区域，镜头前可能有人"
            observation.motion > 18f -> "画面有明显运动，但未检测到明显肤色区域"
            else -> "画面里暂未检测到肤色区域"
        }
        onEvent(message)
        if (observation.clusters >= 1) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FaceWatcher") {
                CareMemory.remember(context, "视觉", message)
            }
        }
    }

    private data class Observation(val skinRatio: Float, val clusters: Int, val motion: Float)

    /** 纯像素 YCbCr 网格分析：不依赖任何识别模型。 */
    private fun inspect(proxy: ImageProxy): Observation {
        val w = proxy.width
        val h = proxy.height
        if (w <= 0 || h <= 0) return Observation(0f, 0, 0f)
        val step = max(1, min(w, h) / 48)
        val gw = max(1, w / step)
        val gh = max(1, h / step)
        val planes = proxy.planes
        val grid = BooleanArray(gw * gh)
        val luma = FloatArray(gw * gh)
        var skinCount = 0
        if (planes.size >= 3) {
            val yBuf = planes[0].buffer
            val uBuf = planes[1].buffer
            val vBuf = planes[2].buffer
            val yRow = planes[0].rowStride
            val yPixel = planes[0].pixelStride
            val uRow = planes[1].rowStride
            val uPixel = planes[1].pixelStride
            val vRow = planes[2].rowStride
            val vPixel = planes[2].pixelStride
            for (gy in 0 until gh) {
                val y = min(h - 1, gy * step + step / 2)
                val uvY = min(h / 2 - 1, y / 2).coerceAtLeast(0)
                for (gx in 0 until gw) {
                    val x = min(w - 1, gx * step + step / 2)
                    val uvX = min(w / 2 - 1, x / 2).coerceAtLeast(0)
                    val yi = (y * yRow + x * yPixel).coerceIn(0, yBuf.capacity() - 1)
                    val ui = (uvY * uRow + uvX * uPixel).coerceIn(0, uBuf.capacity() - 1)
                    val vi = (uvY * vRow + uvX * vPixel).coerceIn(0, vBuf.capacity() - 1)
                    val yy = yBuf.get(yi).toInt() and 0xFF
                    val uu = uBuf.get(ui).toInt() and 0xFF
                    val vv = vBuf.get(vi).toInt() and 0xFF
                    val idx = gy * gw + gx
                    luma[idx] = yy.toFloat()
                    val skin = yy > 60 && uu in 77..127 && vv in 133..173
                    grid[idx] = skin
                    if (skin) skinCount++
                }
            }
        } else {
            return Observation(0f, 0, 0f)
        }
        val prev = prevLuma
        var motion = 0f
        if (prev != null && prev.size == luma.size) {
            var diff = 0f
            for (i in luma.indices) diff += abs(luma[i] - prev[i])
            motion = diff / luma.size
        }
        prevLuma = luma
        val clusters = countClusters(grid, gw, gh)
        return Observation(skinCount.toFloat() / grid.size.coerceAtLeast(1), clusters, motion)
    }

    private fun countClusters(grid: BooleanArray, gw: Int, gh: Int): Int {
        val visited = BooleanArray(grid.size)
        val queue = IntArray(grid.size)
        var clusters = 0
        for (start in grid.indices) {
            if (!grid[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var cells = 0
            while (head < tail) {
                val cur = queue[head++]
                cells++
                val cx = cur % gw
                val cy = cur / gw
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = cx + dx
                        val ny = cy + dy
                        if (nx !in 0 until gw || ny !in 0 until gh) continue
                        val ni = ny * gw + nx
                        if (grid[ni] && !visited[ni]) {
                            visited[ni] = true
                            queue[tail++] = ni
                        }
                    }
                }
            }
            if (cells >= max(3, gw * gh / 600)) clusters++
        }
        return clusters
    }

    fun stop() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FaceWatcher") { analysis?.clearAnalyzer() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FaceWatcher") { provider?.unbindAll() }
        analysis = null
        provider = null
        prevLuma = null
        running = false
    }
}
