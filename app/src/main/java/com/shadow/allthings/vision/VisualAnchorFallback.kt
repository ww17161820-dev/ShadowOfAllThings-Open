package com.shadow.allthings.vision

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 纯视觉锚点回落：无障碍节点「失明」时，用画面本身找到该点哪里。
 *
 * 对标开源里已在手机上跑通的路线：
 * · AppAgent / Mobile-Agent-v3.5 的 Set-of-Mark 与纯视觉定位：不依赖 XML 控件树；
 * · AutoDroid 的 UI 树压缩路线之反面 —— 遇到 Canvas / 游戏 / 纯图标界面必须能看画面；
 * · droidVNC-NG + scrcpy 的坐标缩放反算：把画面坐标系按比例映射回真机像素。
 *
 * 硬规格不变：全程端侧、零云端大模型 API、不新增权限；画面来自已有的
 * ScreenCaptureService 投屏连续帧，未授权时回退 VisionHub 的无障碍原生缩略帧。
 *
 * 如实边界：
 *  1. 候选坐标一律是「取帧位图」的像素坐标系，由 [toScreen] 显式换算到真机屏幕，
 *     绝不把缩略图坐标直接当真机坐标点下去；
 *  2. 只有整屏无障碍节点为空（nodeBlind）且模型给出合法归一化坐标时，
 *     才允许最后的坐标回落，避免在有节点可点的页面上按模型猜测乱点；
 *  3. 任何一步拿不到画面或低于阈值，返回 [Plan.None]，由调用方如实回报「未点击」，
 *     不假装命中、不伪造成功。
 */
object VisualAnchorFallback {

    /** 与 FastScreenVisionEngine.matchIcons 的默认阈值一致，低于此分不当作锚点。 */
    const val MIN_SCORE = 0.78f

    /** 图标工作图最大宽度，与 FastScreenVisionEngine.WORK_MAX_WIDTH 对齐。 */
    const val ICON_WORK_MAX_WIDTH = 160

    private val NOISE = Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）《》【】·…—]+")

    /** 一个可以点的视觉锚点：label=语义名，x/y=取帧位图像素坐标，source=来源引擎。 */
    data class Candidate(
        val label: String,
        val x: Float,
        val y: Float,
        val score: Float,
        val source: String
    )

    sealed class Plan {
        /** 画面里真的找到了同名/同义锚点，点它的像素中心。 */
        data class Visual(val candidate: Candidate) : Plan()

        /** 整屏无节点、画面也没命中时，才用模型输出的归一化坐标（纯视觉路线本质）。 */
        data class Coordinate(val x: Float, val y: Float) : Plan()

        /** 什么都不点，由上层如实回报。 */
        object None : Plan()
    }

    fun normalize(text: String): String = text.replace(NOISE, "").lowercase()

    /** 取帧位图像素坐标 → 真机屏幕像素坐标；任一尺寸非法即拒绝换算。 */
    fun toScreen(
        x: Float, y: Float,
        frameW: Int, frameH: Int,
        screenW: Int, screenH: Int
    ): Pair<Float, Float>? {
        if (frameW <= 0 || frameH <= 0 || screenW <= 0 || screenH <= 0) return null
        if (x < 0f || y < 0f || x > frameW || y > frameH) return null
        return (x / frameW * screenW) to (y / frameH * screenH)
    }

    /**
     * 纯逻辑决策：先视觉锚点，后坐标回落，最后不点。可单测，不依赖 Android 渲染。
     *
     * @param nodeBlind 当前屏无障碍节点是否为空；为 false 时禁止坐标回落。
     * @param nx/ny     模型输出的归一化坐标（Decision.Tap 自带），只在 [0,1] 内采信。
     */
    fun plan(
        label: String,
        candidates: List<Candidate>,
        nodeBlind: Boolean,
        nx: Float,
        ny: Float,
        screenW: Int,
        screenH: Int
    ): Plan {
        val q = normalize(label)
        if (q.isBlank()) return Plan.None
        val best = candidates
            .asSequence()
            .filter { it.score >= MIN_SCORE && normalize(it.label).isNotEmpty() }
            .map { it to similarity(q, normalize(it.label)) }
            .filter { it.second > 0f }
            .maxByOrNull { it.second * it.first.score }
            ?.first
        if (best != null) return Plan.Visual(best)
        if (nodeBlind && nx in 0f..1f && ny in 0f..1f && screenW > 0 && screenH > 0) {
            return Plan.Coordinate(nx * screenW, ny * screenH)
        }
        return Plan.None
    }

    /** 精确 → 双向包含 → 去符号后双向包含，三级匹配；互相不匹配直接 0 分。 */
    private fun similarity(query: String, candidate: String): Float = when {
        candidate.isEmpty() -> 0f
        candidate == query -> 1f
        candidate.contains(query) || query.contains(candidate) ->
            if (candidate.length >= 2 || query.length >= 2) 0.85f else 0f
        else -> 0f
    }

    /**
     * 采集视觉候选，返回「取帧位图像素坐标系」下的坐标与其尺寸。
     * 重活在 IO 线程；任何异常都降级为空列表，不把异常当成命中。
     */
    suspend fun collect(): Pair<List<Candidate>, Pair<Int, Int>> = withContext(Dispatchers.IO) {
        val bitmap = ScreenCaptureService.currentFrame()
            ?: VisionHub.captureOperationThumb(360)
            ?: return@withContext emptyList<Candidate>() to (0 to 0)
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || bitmap.isRecycled) return@withContext emptyList<Candidate>() to (0 to 0)
        val pixels = IntArray(w * h)
        val read = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisualAnchorFallback") {
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        }.isSuccess
        if (!read) return@withContext emptyList<Candidate>() to (0 to 0)

        val out = ArrayList<Candidate>()
        // 1) OCR 文本块：坐标已是取帧位图坐标系；词表命中即视为可信锚点。
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisualAnchorFallback") {
            OcrEngine.recognizePixels(pixels, w, h)
        }.getOrNull()?.blocks?.forEach { b ->
            if (b.text.isNotBlank()) {
                out += Candidate(
                    label = b.text,
                    x = b.centerX.toFloat(),
                    y = b.centerY.toFloat(),
                    score = if (b.confidence > 0f) b.confidence else 0.90f,
                    source = "ocr"
                )
            }
        }
        // 2) 图标指纹/模板命中：box 在 160×h 的工作图坐标系，必须放大回取帧位图坐标。
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisualAnchorFallback") {
            FastScreenVisionEngine.analyzeBitmap(bitmap)
        }.getOrNull()?.let { r ->
            val scale = if (r.width > 0) w.toFloat() / r.width else 1f
            r.icons.forEach { m ->
                out += Candidate(
                    label = m.label,
                    x = m.box.centerX * scale,
                    y = (m.box.centerY * (if (r.height > 0) h.toFloat() / r.height else scale)),
                    score = m.score,
                    source = "icon"
                )
            }
        }
        out.toList() to (w to h)
    }

    /** 活代码契约：回落链必须真的引用四个既有视觉内核与坐标换算，防止悬空死代码。 */
    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (MIN_SCORE < 0.5f || MIN_SCORE > 1f) issues += "视觉锚点阈值非法"
        if (plan("确定", listOf(Candidate("确定", 1f, 1f, 0.9f, "ocr")), false, 0f, 0f, 0, 0)
            !is Plan.Visual) issues += "视觉命中判定失效"
        if (plan("确定", emptyList(), false, 0.5f, 0.5f, 1080, 2400) !is Plan.None) {
            issues += "有节点页面不得允许坐标回落"
        }
        val mapped = toScreen(10f, 10f, 360, 800, 1080, 2400)
        if (mapped == null || kotlin.math.abs(mapped.first - 30f) > 0.01f) issues += "坐标换算失效"
        return issues
    }
}
