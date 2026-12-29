package com.shadow.allthings.vision

import android.graphics.Bitmap
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.DMatch
import org.opencv.core.KeyPoint
import org.opencv.core.Mat
import org.opencv.core.MatOfKeyPoint
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import java.io.File

/**
 * ORB 特征点匹配：抗缩放、抗轻微形变的图标定位。
 * 与模板匹配互补——模板匹配管"原分辨率"，这里管"换了分辨率/缩放/裁切"。
 *
 * 训练：框选一次图标 → 提特征写入本地 .orb 文件（只存描述子，几十 KB）。
 * 匹配：对当前屏幕提特征 → 汉明距离 KNN + Lowe ratio test → 内点数达标才算命中。
 */
object OrbMatcher {

    private const val TAG = "OrbMatcher"
    private const val FEATURES = 700
    private const val RATIO = 0.75

    data class Hit(val x: Int, val y: Int, val inliers: Int, val score: Double)

    @Volatile
    private var loaded = false

    private fun dir(context: android.content.Context): File =
        File(context.filesDir, "orb").apply { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OrbMatcher") { mkdirs() } }

    /** OpenCV native 库第一次真正用到时才加载，加载失败只返回 false，不抛 Error 上抛。 */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        loaded = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OrbMatcher") { OpenCVLoader.initLocal() }
            .onFailure { Log.e(TAG, "OpenCV 加载失败", it) }
            .getOrDefault(false)
        return loaded
    }

    private fun factory(): ORB? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OrbMatcher") { ORB.create(FEATURES) }.getOrNull()

    /** 学习一张图标；返回提取到的特征点数量，0 表示图太平/太小，不适合做特征。 */
    fun learn(context: android.content.Context, name: String, bitmap: Bitmap): Int {
        if (!ensureLoaded()) return 0
        val detector = factory() ?: return 0
        val gray = Mat()
        val keypoints = MatOfKeyPoint()
        val descriptors = Mat()
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OrbMatcher") {
            Utils.bitmapToMat(bitmap, gray)
            org.opencv.imgproc.Imgproc.cvtColor(gray, gray, org.opencv.imgproc.Imgproc.COLOR_RGBA2GRAY)
            detector.detectAndCompute(gray, Mat(), keypoints, descriptors)
            val count = keypoints.toArray().size
            if (count < 12 || descriptors.empty()) 0 else {
                save(descriptors, File(dir(context), safe(name) + ".orb"))
                count
            }
        }.onFailure { Log.w(TAG, "学习失败：$name", it) }
            .getOrDefault(0)
            .also {
                gray.release(); descriptors.release()
            }
    }

    fun list(context: android.content.Context): List<String> =
        dir(context).listFiles { f -> f.extension == "orb" }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            .orEmpty()

    fun forget(context: android.content.Context, name: String): Boolean =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OrbMatcher") { File(dir(context), safe(name) + ".orb").delete() }.getOrDefault(false)

    /** 在屏幕里找已学过的图标；找到返回屏幕坐标（供点击用）。 */
    fun find(context: android.content.Context, name: String, screen: Bitmap, minInliers: Int = 14): Hit? {
        if (!ensureLoaded()) return null
        val file = File(dir(context), safe(name) + ".orb")
        if (!file.isFile) return null
        val detector = factory() ?: return null
        val train = load(file) ?: return null
        val gray = Mat()
        val keypoints = MatOfKeyPoint()
        val scene = Mat()
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OrbMatcher") {
            if (train.empty()) return null

            Utils.bitmapToMat(screen, gray)
            org.opencv.imgproc.Imgproc.cvtColor(gray, gray, org.opencv.imgproc.Imgproc.COLOR_RGBA2GRAY)
            detector.detectAndCompute(gray, Mat(), keypoints, scene)
            val points = keypoints.toArray()
            if (points.isEmpty() || scene.empty()) return null

            val matcher = BFMatcher.create(Core.NORM_HAMMING, false)
            val knn = ArrayList<org.opencv.core.MatOfDMatch>()
            matcher.knnMatch(train, scene, knn, 2)
            val good = knn.mapNotNull { pair ->
                val arr = pair.toArray()
                if (arr.size >= 2 && arr[0].distance < arr[1].distance * RATIO) arr[0] else null
            }
            if (good.size < minInliers) return null

            // 取匹配点的中位数，避免个别误匹配把落点拉偏
            val xs = good.mapNotNull { points.getOrNull(it.trainIdx)?.pt?.x }.sorted()
            val ys = good.mapNotNull { points.getOrNull(it.trainIdx)?.pt?.y }.sorted()
            if (xs.isEmpty() || ys.isEmpty()) return null
            val score = good.size.toDouble() / maxOf(points.size, 1)
            Hit(xs[xs.size / 2].toInt(), ys[ys.size / 2].toInt(), good.size, score)
        }.onFailure { Log.w(TAG, "匹配失败：$name", it) }
            .getOrNull()
            .also {
                train.release(); gray.release(); scene.release()
            }
    }

    private fun safe(name: String): String =
        name.replace(Regex("[^A-Za-z0-9_\\-\\u4e00-\\u9fa5]"), "_").take(48)

    // OpenCV Java 绑定没有 Mat.write/read，用 dump() 文本 + 尺寸头自存自读
    private fun save(mat: Mat, file: File) {
        val bytes = ByteArray(mat.rows() * mat.cols() * mat.channels())
        mat.get(0, 0, bytes)
        val sb = StringBuilder(bytes.size * 4 + 32)
        sb.append(mat.rows()).append(' ').append(mat.cols()).append(' ')
            .append(mat.channels()).append(' ').append(mat.type()).append('\n')
        bytes.forEach { sb.append(it.toInt()).append(',') }
        file.writeText(sb.toString())
    }

    private fun load(file: File): Mat? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OrbMatcher") {
        val text = file.readText()
        if (text.isBlank()) return null
        val nl = text.indexOf('\n')
        val head = text.substring(0, nl).trim().split(' ')
        val rows = head[0].toInt()
        val cols = head[1].toInt()
        val channels = head[2].toInt()
        val type = head[3].toInt()
        val body = text.substring(nl + 1).split(',')
        val bytes = ByteArray(rows * cols * channels)
        var i = 0
        for (token in body) {
            if (token.isBlank() || i >= bytes.size) continue
            bytes[i++] = token.trim().toInt().toByte()
        }
        Mat(rows, cols, type).apply { put(0, 0, bytes) }
    }.getOrNull()
}
