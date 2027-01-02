package com.shadow.allthings.vision

import android.graphics.Bitmap
import android.os.SystemClock
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.core.ShadowRuntime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 看屏中枢：截图 → 本地中文 OCR → 画面文字点击。
 * 只保留最后一帧在内存里，供界面预览与自动化链路复用。
 */
object VisionHub {

    /** 批次 F3：装配层启动时注入运行时，视觉引擎不再直读静态单例。 */
    @Volatile
    private var runtime: ShadowRuntime? = null

    fun attach(runtime: ShadowRuntime) {
        this.runtime = runtime
    }

    data class TapResult(val ok: Boolean, val detail: String, val block: VisionBlock? = null)

    data class TemplateMatch(
        val hits: List<TemplateMatcher.Hit>,
        val screenWidth: Int,
        val screenHeight: Int
    )

    @Volatile
    var latestFrame: VisionFrame? = null
        private set

    @Volatile
    var latestBitmap: Bitmap? = null
        private set

    /** 最近一次截屏的时间（elapsedRealtime），供操作小窗复用 1.2 秒内的真实帧，避免重复抓屏。 */
    @Volatile
    private var latestBitmapAt: Long = 0L

    /**
     * 操作小窗取景：只截一张缩略图给顶部 30% 的小窗用，不做 OCR、不推进看屏帧。
     * 画面源是无障碍原生截屏（普通装机权限），不创建隐藏虚拟屏、不依赖投屏授权。
     * 取不到时如实返回旧帧或 null，绝不返回伪造图片。
     */
    fun captureOperationThumb(maxWidth: Int = 360): Bitmap? {
        val now = SystemClock.elapsedRealtime()
        val cached = latestBitmap
        if (cached != null && !cached.isRecycled && cached.width <= maxWidth * 2 &&
            now - latestBitmapAt in 0..1200L
        ) {
            return cached
        }
        val fresh = AccessibilityBridge.captureBitmap(maxWidth)
            ?: return cached?.takeIf { !it.isRecycled }
        latestBitmap = fresh
        latestBitmapAt = now
        return fresh
    }

    @Volatile
    var latestIconMatches: List<Pair<IconFingerprint, Float>> = emptyList()
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var busy: Boolean = false
        private set

    /** 端侧视觉语言模型对最近一帧的真实语义描述；未开启时为空，绝不编造。 */
    @Volatile
    var latestVlmDescription: String = ""
        private set

    /** 端侧目标检测模型对最近一帧的真实检测结果。 */
    @Volatile
    var latestDetections: List<OnnxModelRuntime.Detection> = emptyList()
        private set

    /** 主动调用端侧视觉语言大模型看图说话（Gemma 4 E2B，纯本机推理）。 */
    fun describeScene(
        bitmap: Bitmap,
        prompt: String = "用中文简洁描述这张手机屏幕的内容："
    ): String {
        val ctx = runtime?.appContext ?: return "ERR|应用上下文未就绪"
        val result = VlmRuntime.describe(ctx, bitmap, prompt)
        if (result.startsWith("OK|")) latestVlmDescription = result.removePrefix("OK|").trim()
        return result
    }

    /** 主动调用端侧 YOLOv8n 目标检测，返回带置信度与归一化框的真实检测结果。 */
    fun detectObjects(bitmap: Bitmap): List<OnnxModelRuntime.Detection> {
        val ctx = runtime?.appContext ?: return emptyList()
        val hits = OnnxModelRuntime.detectObjects(ctx, bitmap)
        latestDetections = hits
        return hits
    }

    private val mutex = Mutex()

    fun isCaptureReady(): Boolean = ScreenCaptureService.instance?.isActive() == true

    /**
     * 依据无障碍节点判断敏感区域并涂黑。返回「打码后的位图 + 打码块数」。
     * 无节点或无障碍未开时退化为原图（不假装打了码）。
     */
    fun maskSensitive(source: Bitmap): Pair<Bitmap, Int> {
        val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisionHub") { AccessibilityBridge.snapshot() }.getOrNull() ?: return source to 0
        val fields = snap.elements.map {
            FieldHint(
                label = it.label,
                hint = it.desc,
                editable = it.editable,
                password = it.password,
                left = it.left, top = it.top, right = it.right, bottom = it.bottom
            )
        }
        val boxes = SmartCropPolicy.maskBoxes(fields, source.width, source.height)
        if (boxes.isEmpty()) return source to 0
        return SmartCrop.mask(source, boxes) to boxes.size
    }

    /**
     * 1.16.6 无字图标识别：从最后一帧截屏里裁出控件区域，用 200 种几何指纹库匹配。
     * 供陌生界面自主探索导航器给无文字图标补语义；能力卡关闭或没有截图时返回 null。
     */
    fun identifyIconRegion(left: Int, top: Int, right: Int, bottom: Int): String? {
        if (!CapabilityGuard.isOn("icon_fingerprint")) return null
        val source = latestBitmap ?: return null
        val l = left.coerceIn(0, source.width - 1)
        val t = top.coerceIn(0, source.height - 1)
        val r = right.coerceIn(l + 1, source.width)
        val b = bottom.coerceIn(t + 1, source.height)
        if (r - l < 8 || b - t < 8) return null
        val crop = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisionHub") { Bitmap.createBitmap(source, l, t, r - l, b - t) }.getOrNull() ?: return null
        return try {
            val hit = IconGeometryFingerprint.matchBitmap(crop, 1).firstOrNull()
            if (hit != null && hit.second <= 0.9f) hit.first.name else null
        } finally {
            if (crop !== source) crop.recycle()
        }
    }

    /**
     * 局部裁剪识图：以关键词所在文字块为中心裁一块并放大 2 倍重新 OCR，
     * 用于小字/密集列表这类整屏识别容易漏的目标。坐标会还原回全屏坐标系。
     */
    suspend fun readRegion(keyword: String): VisionFrame? {
        // 注意：这里不能持锁调用 readScreen（它自己会加锁），先取基准帧再裁剪
        val base = latestFrame ?: readScreen()
        val source = latestBitmap ?: return null
        val block = base?.blocks?.firstOrNull { it.text.contains(keyword, true) } ?: return null
        val box = SmartCropPolicy.cropAround(
            CropBox(block.left, block.top, block.right, block.bottom),
            source.width, source.height
        )
        if (box.isEmpty) return null
        val (crop, origin) = SmartCrop.cropAndScale(source, box)
        val refined = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisionHub") { OcrEngine.recognize(crop) }.getOrNull() ?: return null
        // 裁图坐标 → 全屏坐标（OCR 结果按放大倍数还原）
        val ratio = if (origin.width > 0) crop.width.toFloat() / origin.width else 1f
        val shifted = refined.blocks.map {
            VisionBlock(
                text = it.text,
                left = origin.left + (it.left / ratio).toInt(),
                top = origin.top + (it.top / ratio).toInt(),
                right = origin.left + (it.right / ratio).toInt(),
                bottom = origin.top + (it.bottom / ratio).toInt(),
                confidence = it.confidence
            )
        }
        return VisionFrame(source.width, source.height, shifted, packageName = refined.packageName)
    }

    suspend fun readScreen(): VisionFrame? = mutex.withLock {
        // 授权后服务可能还没完成 VirtualDisplay 建立，最多等 1.6 秒
        var service = ScreenCaptureService.instance
        var attempts = 0
        while ((service == null || !service.isActive()) && attempts < 20) {
            kotlinx.coroutines.delay(80)
            service = ScreenCaptureService.instance
            attempts++
        }
        if (service == null || !service.isActive()) {
            // v5.2.1 真机兜底：用户没手动开投屏时，直接走无障碍原生截屏，看屏/工具不再整条链路失效。
            val fallback = com.shadow.allthings.automation.AccessibilityBridge.captureBitmap(1600)
            if (fallback == null) {
                lastError = "截屏未授权或已停止，请在「视觉」里重新授权"
                return null
            }
            busy = true
            return try {
                val pkg = com.shadow.allthings.automation.AccessibilityBridge.service()?.currentPackageName().orEmpty()
                val masked = maskSensitive(fallback)
                val frame = OcrEngine.recognize(masked.first, pkg)
                replaceBitmap(fallback)
                latestFrame = frame
                lastError = null
                com.shadow.allthings.diagnostics.TraceLog.add(
                    "vision", "无障碍截屏 ${frame.width}x${frame.height}，${frame.blocks.size} 个文字块" +
                        if (masked.second > 0) "，已打码 ${masked.second} 处敏感区" else ""
                )
                frame
            } catch (t: Throwable) {
                lastError = "识别失败：${t.message ?: t.javaClass.simpleName}"
                null
            } finally {
                busy = false
            }
        }
        busy = true
        try {
            val bitmap = service.grab()
            if (bitmap == null) {
                lastError = "抓帧失败：请重新授权截屏"
                return null
            }
            val pkg = AccessibilityBridge.service()?.currentPackageName().orEmpty()
            // Smart-Crop：先把密码框/验证码等敏感区域涂黑，再交给 OCR。
            // 打码只作用于 OCR 用的副本，原图不出内存、不落盘、不上传。
            val masked = maskSensitive(bitmap)
            val frame = OcrEngine.recognize(masked.first, pkg)
            // 无字图标几何指纹：与文字 OCR 并行接入看屏链路；未识别的新图标自动进化入库
            if (com.shadow.allthings.core.CapabilityGuard.isOn("icon_fingerprint")) {
                val matches = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisionHub") { IconGeometryFingerprint.matchBitmap(masked.first, 3) }
                    .getOrDefault(emptyList())
                latestIconMatches = matches
                val bestDistance = matches.firstOrNull()?.second
                if (bestDistance != null && bestDistance >= 0.12f) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisionHub") {
                        com.shadow.allthings.core.OmniNetAutoSync.observeUnknownIcon(masked.first, bestDistance, runtime)
                    }
                }
            }
            // 端侧模型矩阵按能力卡启用：VLM 看图说话 + YOLOv8n 目标检测，纯本机推理，不阻塞默认快速 OCR 链路
            var enriched = frame
            val ctx = runtime?.appContext
            if (ctx != null && (CapabilityGuard.isOn("vlm_scene") || CapabilityGuard.isOn("yolo_detect"))) {
                val desc = if (CapabilityGuard.isOn("vlm_scene")) {
                    val raw = VlmRuntime.describe(ctx, masked.first)
                    if (raw.startsWith("OK|")) raw.removePrefix("OK|").trim() else ""
                } else ""
                val objs = if (CapabilityGuard.isOn("yolo_detect")) {
                    OnnxModelRuntime.detectObjects(ctx, masked.first).map { it.label }
                } else emptyList()
                if (desc.isNotBlank() || objs.isNotEmpty()) {
                    enriched = frame.copy(sceneDescription = desc, detectedObjects = objs)
                }
            }
            replaceBitmap(bitmap)
            latestFrame = enriched
            lastError = null
            com.shadow.allthings.diagnostics.TraceLog.add(
                "vision", "识屏 ${frame.width}x${frame.height}，${frame.blocks.size} 个文字块" +
                    if (masked.second > 0) "，已打码 ${masked.second} 处敏感区" else ""
            )
            enriched
        } catch (t: Throwable) {
            lastError = "识别失败：${t.message ?: t.javaClass.simpleName}"
            null
        } finally {
            busy = false
        }
    }

    /** 无字图标识别：真实 Bitmap → 几何指纹匹配，受 icon_fingerprint 总开关控制。 */
    fun identifyIcon(bitmap: Bitmap): List<Pair<IconFingerprint, Float>> {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("icon_fingerprint")) return emptyList()
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisionHub") { IconGeometryFingerprint.matchBitmap(bitmap, 3) }.getOrDefault(emptyList())
    }

    /** 按画面文字点击：OCR 定位中心点 → 无障碍手势真实点按（带类人偏移）。 */
    suspend fun tapText(query: String): TapResult {
        val service = AccessibilityBridge.service()
            ?: return TapResult(false, "无障碍服务未开启，无法执行点击")
        val frame = latestFrame ?: readScreen()
            ?: return TapResult(false, lastError ?: "没有得到屏幕内容")
        // 整屏 OCR 没命中时，按关键词局部裁剪放大再识别一次（小字/密集列表专用）
        val block = frame.find(query) ?: readRegion(query)?.find(query)
            ?: return TapResult(false, "画面里没有找到「$query」")
        val point = HumanTouch.jitter(block.centerX, block.centerY)
        val ok = service.tap(point.first.toFloat(), point.second.toFloat())
        return TapResult(
            ok,
            if (ok) "已按画面文字点击「${block.text}」(${point.first},${point.second})"
            else "点击手势被系统拒绝",
            block
        )
    }

    /** OpenCV 图标模板匹配：先抓当前屏，再在模板库取图做多尺度匹配（适配不同屏幕比例）。 */
    suspend fun matchTemplate(
        name: String,
        threshold: Double = 0.72,
        multiScale: Boolean = true
    ): TemplateMatch? {
        val store = runtime?.templates ?: run {
            lastError = "装配尚未完成"
            return null
        }
        val template = store.bitmap(name) ?: run {
            lastError = "模板「$name」不存在"
            return null
        }
        val bitmap = latestBitmap ?: run {
            readScreen()
            latestBitmap
        } ?: return null
        val hits = if (multiScale) {
            TemplateMatcher.matchMultiScale(bitmap, template, threshold)
        } else {
            TemplateMatcher.match(bitmap, template, threshold)
        }
        lastError = null
        return TemplateMatch(hits, bitmap.width, bitmap.height)
    }

    /** 点击模板匹配到的第一个位置（带类人随机偏移）。 */
    suspend fun tapTemplate(name: String, threshold: Double = 0.72): TapResult {
        val service = AccessibilityBridge.service()
            ?: return TapResult(false, "无障碍服务未开启，无法执行点击")
        val match = matchTemplate(name, threshold)
            ?: return TapResult(false, lastError ?: "模板匹配失败")
        val hit = match.hits.firstOrNull()
            ?: return TapResult(false, "画面里没有匹配到图标「$name」")
        val point = HumanTouch.jitter(hit.centerX, hit.centerY)
        val ok = service.tap(point.first.toFloat(), point.second.toFloat())
        return TapResult(
            ok,
            if (ok) "已点击图标「$name」(${point.first},${point.second})，匹配度 ${"%.2f".format(hit.score)}"
            else "点击手势被系统拒绝"
        )
    }

    /**
     * ORB 特征点定位并点击：抗缩放、抗轻微形变。
     * 模板匹配失效（换了分辨率 / 图标被压缩）时走这条第二通道。
     * 名字需要先用 OrbMatcher.learn 学过。
     */
    suspend fun tapOrbTemplate(name: String, minInliers: Int = 14): TapResult {
        val service = AccessibilityBridge.service()
            ?: return TapResult(false, "无障碍服务未开启，无法执行点击")
        val bitmap = latestBitmap ?: readScreen()?.let { latestBitmap }
            ?: return TapResult(false, lastError ?: "截图服务未开启")
        val ctx = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VisionHub") { runtime?.appContext }.getOrNull()
            ?: return TapResult(false, "装配尚未完成")
        val hit = OrbMatcher.find(ctx, name, bitmap, minInliers)
            ?: return TapResult(false, "ORB 未匹配到「$name」（内点不足，或这张图标还没学过）")
        val point = HumanTouch.jitter(hit.x, hit.y)
        val ok = service.tap(point.first.toFloat(), point.second.toFloat())
        return TapResult(
            ok,
            if (ok) "已点击「$name」(${point.first},${point.second})，ORB 内点 ${hit.inliers}"
            else "点击手势被系统拒绝"
        )
    }

    /** 供工作流条件判断使用：画面里是否出现某段文字。 */
    suspend fun screenContains(text: String): Boolean {
        val frame = latestFrame ?: readScreen() ?: return false
        return frame.contains(text)
    }

    fun reset() {
        latestFrame = null
        latestBitmap = null
        latestBitmapAt = 0L
        lastError = null
    }

    private fun replaceBitmap(bitmap: Bitmap) {
        // 不主动 recycle 旧图：Compose 可能仍在绘制上一帧，交给 GC 更安全
        latestBitmap = bitmap
        latestBitmapAt = SystemClock.elapsedRealtime()
    }
}
