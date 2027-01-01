package com.shadow.allthings.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityServiceInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * 原生无障碍操控引擎：
 * 节点树 + 图标描述/ID 双通道定位 → 可点击父节点回溯 → dispatchGesture 物理坐标兜底。
 */
class ShadowAccessibilityService : AccessibilityService() {

    @Volatile
    private var lastPackage: String = ""

    @Volatile
    private var lastEventAt: Long = 0

    /** v2.0 世界模型观测节流与上一屏状态（仅记录窗口切换，避免高频事件拖慢主线程）。 */
    @Volatile private var lastWorldObserveAt: Long = 0
    @Volatile private var lastAppSwitchAt: Long = 0
    @Volatile private var lastWorldSaveAt: Long = 0
    @Volatile private var lastWorldPkg: String = ""
    @Volatile private var lastWorldFp: String = ""

    /** 最近一次判定为敏感页面的时间（密码框 + 支付/验证码文案同时出现才置位）。 */
    @Volatile private var sensitiveAt: Long = 0

    /** 4.0.0：事件驱动 AX 采集节流状态（低电/高温自动延长间隔省电）。 */
    @Volatile private var lastAxCaptureAt: Long = 0L
    @Volatile private var axBurstCount: Int = 0
    @Volatile
    var lastThrottleNote: String = "待命"
        private set

    /**
     * 事件驱动智能节流：只对界面相关事件决定是否采集；低电/高温时自动放宽到 2.5s，
     * 连续事件风暴折叠为 1.6s，平稳时 0.8s。返回 true 才允许抓取语义快照。
     */
    fun shouldCaptureAx(now: Long = System.currentTimeMillis(), eventType: String = "window_state"): Boolean {
        val body = com.shadow.allthings.core.GlobalUiStateHub.current.body
        val decision = AxEventThrottle.decide(
            now = now,
            lastCaptureAt = lastAxCaptureAt,
            batteryPercent = body.batteryPercent,
            charging = body.charging,
            thermalStatus = body.thermalStatus,
            burstCount = axBurstCount,
            eventType = eventType
        )
        lastThrottleNote = decision.reason
        if (decision.capture) {
            lastAxCaptureAt = now
            axBurstCount = 0
        } else {
            axBurstCount = (axBurstCount + 1).coerceAtMost(64)
        }
        return decision.capture
    }

    private val SENSITIVE_WORDS = listOf(
        "支付", "付款", "密码", "验证码", "确认支付", "指纹支付", "银行卡", "转账"
    )

    override fun onServiceConnected() {
        // v5.2.1 防崩：任何回调都不允许把异常抛回系统，否则 vivo/小米会把服务标记为「出现故障」
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            super.onServiceConnected()
        }
        // ARTEMIS 对标：Android 14+ 声明 FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES，
        // 避免 UiAutomation 会话把本服务顶掉，强杀重启后仍稳定回连。
        // 该常量在 public SDK 中隐藏，运行时反射读取，失败回退 AOSP 定义值 0x00200000。
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            if (Build.VERSION.SDK_INT >= 34) {
                serviceInfo?.let { info ->
                    val flag = runCatching {
                        AccessibilityServiceInfo::class.java
                            .getField("FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES").getInt(null)
                    }.getOrDefault(0x00200000)
                    info.flags = info.flags or flag
                    serviceInfo = info
                }
            }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            AccessibilityBridge.attach(this)
            // 强杀重启/系统重绑后服务会重新连上，必须立即回写唯一 UI 状态源，
            // 否则五页状态条会一直停在「看屏未授权」，后续真实点击也会被误判为无权限。
            com.shadow.allthings.core.GlobalUiActions.syncA11y(true, "看屏操控已授权")
            Log.i(TAG, "无障碍服务已连接")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            handleEvent(event)
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        // 演示造卡：只收别家 App 的真实点击，本应用与空节点在 SkillRecorder 里剔除
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && SkillRecorder.active) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
                val node = event.source
                val label = node?.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: node?.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                    ?: event.text.joinToString("").takeIf { it.isNotBlank() }
                SkillRecorder.record(
                    event.packageName?.toString(), label, node?.viewIdResourceName,
                    isPassword = node?.isPassword == true
                )
            }
        }
        // 演示造卡：文本输入（密码框静默丢弃，连续打字折叠为一次）
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && SkillRecorder.active) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
                val node = event.source
                val text = event.text.joinToString("").trim()
                if (text.isNotBlank() && node?.isPassword != true) {
                    val anchor = node?.hintText?.toString()?.takeIf { it.isNotBlank() }
                        ?: node?.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                        ?: node?.viewIdResourceName?.substringAfterLast('/')
                        ?: "输入框"
                    SkillRecorder.recordInput(
                        event.packageName?.toString(), anchor, node?.viewIdResourceName, text,
                        isPassword = node?.isPassword == true
                    )
                }
            }
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            event.packageName?.let { lastPackage = it.toString() }
            lastEventAt = System.currentTimeMillis()
        }
        // 4.0.0 事件驱动智能节流：内容变化只累计事件风暴计数，窗口切换才决定是否采集
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            shouldCaptureAx(System.currentTimeMillis(), "window_content")
        }
        // v2.0 世界模型观测：窗口切换时限频采集屏幕指纹并记录页面迁移边
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val now = System.currentTimeMillis()
            val pkg = event.packageName?.toString().orEmpty()
            // App 切换事件进入无人值守总线（2.0.1）：触发条件 app= 的工作流由此闭环
            if (pkg.isNotBlank() && pkg != packageName && now - lastAppSwitchAt >= 1200) {
                lastAppSwitchAt = now
                com.shadow.allthings.bus.AutomationEventBus.emitAppSwitch(pkg)
            }
            val axAllowed = pkg.isNotBlank() && pkg != "com.shadow.allthings" &&
                shouldCaptureAx(now, "window_state")
            if (axAllowed && now - lastWorldObserveAt >= 250) {
                lastWorldObserveAt = now
                Thread({
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
                        // v5.2.1：ready 只代表核心三步成功，world 可能因单步失败仍是 lateinit；
                        // 直接访问（含 ?.）都会抛 UninitializedPropertyAccessException，必须双重判定。
                        if (!com.shadow.allthings.core.AppGraph.ready ||
                            !com.shadow.allthings.core.AppGraph.worldReady
                        ) return@runCatching
                        val snapshot = AccessibilityBridge.snapshot() ?: return@runCatching
                        val world = com.shadow.allthings.core.AppGraph.world
                        world.ingest(snapshot)
                        val prevPkg = lastWorldPkg
                        val prevFp = lastWorldFp
                        if (prevPkg == snapshot.packageName && prevFp.isNotBlank() && prevFp != snapshot.fingerprint) {
                            world.recordTransition(snapshot.packageName, prevFp, "window_change", snapshot.fingerprint, true)
                        }
                        lastWorldPkg = snapshot.packageName
                        lastWorldFp = snapshot.fingerprint
                        com.shadow.allthings.runtime.EventDispatcher.publish("screen", snapshot.packageName, snapshot.fingerprint.take(32))
                        if (System.currentTimeMillis() - lastWorldSaveAt >= 30_000) {
                            lastWorldSaveAt = System.currentTimeMillis()
                            world.save()
                        }
                    }
                }, "shadow-world-observe").apply { isDaemon = true }.start()
            }
        }
        // 敏感页判定：无障碍能看到的"密码输入框 + 支付/验证码文案"就是可靠信号。
        // 说明：FLAG_SECURE 不在无障碍 API 暴露范围内，这里不做假声明，只用可观测特征。
        sensitiveAt = if (looksSensitive()) System.currentTimeMillis() else 0L
    }

    /** 当前前台是否为敏感页面（密码框 / 支付 / 验证码）。3 秒内有效。 */
    fun isSecureWindow(): Boolean {
        if (sensitiveAt == 0L) return false
        return System.currentTimeMillis() - sensitiveAt <= 3000
    }

    private fun looksSensitive(): Boolean {
        val root = rootInActiveWindow ?: return false
        var password = false
        var keyword = false
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 200) {
            val node = stack.removeLast()
            visited++
            if (node.isPassword) password = true
            val text = (node.text?.toString().orEmpty() + " " +
                node.contentDescription?.toString().orEmpty()).lowercase()
            if (SENSITIVE_WORDS.any { text.contains(it) }) keyword = true
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.add(it) }
            }
            if (password && keyword) return true
        }
        return password && keyword
    }

    override fun onInterrupt() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            Log.w(TAG, "无障碍服务被中断")
        }
    }

    override fun onDestroy() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            // 只有「当前实例」被销毁才把状态改成未授权；系统重绑时新实例可能先连上，
            // 旧实例后销毁，无条件写 false 会把已经授权的状态误标成未授权。
            if (AccessibilityBridge.detach(this)) {
                com.shadow.allthings.core.GlobalUiActions.syncA11y(false, "看屏操控未授权：去系统设置开启无障碍")
            }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            super.onDestroy()
        }
    }

    fun isPackageForeground(pkg: String): Boolean =
        rootInActiveWindow?.packageName?.toString() == pkg

    fun currentPackageName(): String {
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()?.takeIf { it.isNotBlank() }
        return pkg ?: lastPackage
    }

    fun recentEventAgeMs(): Long =
        if (lastEventAt == 0L) Long.MAX_VALUE else System.currentTimeMillis() - lastEventAt

    /** 遍历节点树生成快照（深度/节点数双重上限，避免大列表卡死）。 */
    fun captureSnapshot(maxNodes: Int = 500): ScreenSnapshot? {
        val root = rootInActiveWindow ?: return null
        val elements = ArrayList<UiElement>(64)
        val visited = HashSet<String>()
        walk(root, 0, 0, maxNodes, elements, visited)
        val pkg = root.packageName?.toString() ?: lastPackage
        return ScreenSnapshot(pkg, elements, ScreenFingerprint.of(pkg, elements))
    }

    private fun walk(
        node: AccessibilityNodeInfo,
        depth: Int,
        counter: Int,
        maxNodes: Int,
        out: MutableList<UiElement>,
        visited: MutableSet<String>
    ) {
        if (depth > 40 || counter >= maxNodes) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val signature = "${node.viewIdResourceName}|${rect.left},${rect.top}|${node.text}|${node.contentDescription}"
        if (visited.add(signature)) {
            out.add(
                UiElement(
                    text = node.text?.toString().orEmpty(),
                    desc = node.contentDescription?.toString().orEmpty(),
                    viewId = node.viewIdResourceName.orEmpty(),
                    className = node.className?.toString().orEmpty(),
                    clickable = node.isClickable || node.actionList.any {
                        it.id == AccessibilityNodeInfo.ACTION_CLICK
                    },
                    editable = node.isEditable,
                    focused = node.isFocused,
                    enabled = node.isEnabled,
                    left = rect.left,
                    top = rect.top,
                    right = rect.right,
                    bottom = rect.bottom,
                    depth = depth,
                    password = node.isPassword
                )
            )
        }
        for (i in 0 until node.childCount) {
            val child = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") { node.getChild(i) }.getOrNull() ?: continue
            walk(child, depth + 1, out.size, maxNodes, out, visited)
        }
    }

    fun findNode(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return search(root, 0, match)
    }

    private fun search(
        node: AccessibilityNodeInfo,
        depth: Int,
        match: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") { match(node) }.getOrDefault(false)) return node
        for (i in 0 until node.childCount) {
            val child = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") { node.getChild(i) }.getOrNull() ?: continue
            search(child, depth + 1, match)?.let { return it }
        }
        return null
    }

    /** 可点击父节点回溯：最多向上 6 层，找到真正可点击的容器。 */
    fun clickableAncestor(node: AccessibilityNodeInfo, maxUp: Int = 6): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var level = 0
        while (current != null && level <= maxUp) {
            if (current.isClickable && current.isEnabled) return current
            current = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") { current?.parent }.getOrNull()
            level++
        }
        return null
    }

    fun clickNode(node: AccessibilityNodeInfo): Boolean {
        val target = clickableAncestor(node) ?: node
        val clicked = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }.getOrDefault(false)
        if (clicked) return true
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            tapRaw(rect.centerX().toFloat(), rect.centerY().toFloat())
        }.getOrDefault(false)
    }

    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        var current: AccessibilityNodeInfo? = node
        var level = 0
        while (current != null && level < 4) {
            if (current.isEditable) {
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text
                    )
                }
                if (com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
                        current!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }.getOrDefault(false)
                ) return true
            }
            current = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") { current!!.parent }.getOrNull()
            level++
        }
        return false
    }

    fun globalBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun globalHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    /**
     * v5.2.1 无线全器官实测：真实截屏并压成 JPEG base64（只在本机进程内返回，不经过任何服务器）。
     * API < 30 或系统拒绝时返回 null，如实失败，绝不返回伪造图片。
     */
    fun captureScreenshotBase64(maxWidth: Int = 1080, quality: Int = 80): String? {
        val shot = captureBitmap(maxWidth) ?: return null
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            val out = ByteArrayOutputStream()
            shot.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 95), out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.also { shot.recycle() }.getOrNull()
    }

    /**
     * v5.2.1：无障碍原生截屏（不依赖用户手动投屏授权），供看屏/工具在真机上兜底。
     * 失败时如实返回 null。
     */
    fun captureBitmap(maxWidth: Int = 1080): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = CountDownLatch(1)
        var shot: Bitmap? = null
        val executor = Executor { r -> Thread(r, "shadow-shot").apply { isDaemon = true }.start() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
            takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") {
                        val buffer = result.hardwareBuffer
                        val wrapped = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        val copy = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                        wrapped?.recycle()
                        if (copy != null) {
                            val width = maxWidth.coerceAtLeast(240)
                            shot = if (copy.width > width) {
                                Bitmap.createScaledBitmap(
                                    copy, width,
                                    (copy.height * width / copy.width.toFloat()).toInt().coerceAtLeast(1),
                                    true
                                ).also { copy.recycle() }
                            } else copy
                        }
                        buffer.close()
                    }
                    latch.countDown()
                }

                override fun onFailure(errorCode: Int) {
                    Log.w(TAG, "截屏失败 code=$errorCode")
                    latch.countDown()
                }
            })
        }.onFailure { latch.countDown() }
        latch.await(6, TimeUnit.SECONDS)
        return shot
    }

    fun tapRaw(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = AtomicBoolean(false)
        val latch = java.util.concurrent.CountDownLatch(1)
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok.set(true)
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            },
            Handler(Looper.getMainLooper())
        )
        if (!dispatched) return false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowAccessibilityService") { latch.await(2, java.util.concurrent.TimeUnit.SECONDS) }
        return ok.get()
    }

    /** 拟人轨迹：二次贝塞尔 + 随机控制点，轨迹不是直线，风控更难识别。 */
    private fun bezier(fromX: Float, fromY: Float, toX: Float, toY: Float, jitter: Float = 90f): Path {
        val rnd = java.util.Random(com.shadow.allthings.vision.BezierGesture.freshSeed())
        val midX = (fromX + toX) / 2f + (rnd.nextFloat() - 0.5f) * jitter
        val midY = (fromY + toY) / 2f + (rnd.nextFloat() - 0.5f) * jitter
        return Path().apply {
            moveTo(fromX, fromY)
            quadTo(midX, midY, toX, toY)
        }
    }

    /** 拟人点按：坐标微抖 ±7px，统一走 BezierGesture 缓动轨迹；关闭能力卡时退回普通点按。 */
    suspend fun tapHuman(x: Float, y: Float): Boolean {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("bezier_gesture")) return tap(x, y)
        return suspendCancellableCoroutine { cont ->
            val rnd = java.util.Random(com.shadow.allthings.vision.BezierGesture.freshSeed())
            // v3.1.1 热更新：点击偏移每次实时读取，可远程微调立即生效
            val live = com.shadow.allthings.debug.LiveRuntimeConfig.current()
            val jx = x + live.a11yTapOffsetX + (rnd.nextFloat() - 0.5f) * 14f
            val jy = y + live.a11yTapOffsetY + (rnd.nextFloat() - 0.5f) * 14f
            val press = 55L + rnd.nextInt(60).toLong()
            val pts = com.shadow.allthings.vision.BezierGesture.swipe(jx, jy, jx + (rnd.nextFloat() - 0.5f) * 2.5f, jy + (rnd.nextFloat() - 0.5f) * 2.5f, 8)
            val path = Path().apply {
                moveTo(pts.first().x, pts.first().y)
                pts.drop(1).forEach { lineTo(it.x, it.y) }
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, press)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                Handler(Looper.getMainLooper())
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    /** 拟人滑动：统一使用 BezierGesture 的三次贝塞尔 + 缓入缓出轨迹；关闭能力卡时退回普通滑动。 */
    suspend fun swipeHuman(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long = 0
    ): Boolean {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("bezier_gesture")) {
            return swipe(fromX, fromY, toX, toY, if (durationMs > 0) durationMs else 300L)
        }
        return suspendCancellableCoroutine { cont ->
            val rnd = java.util.Random(System.nanoTime())
            // v3.1.1 热更新：滑动 Y 偏移每次实时读取
            val live = com.shadow.allthings.debug.LiveRuntimeConfig.current()
            val swipeDy = live.a11ySwipeOffsetY
            val sx = fromX + (rnd.nextFloat() - 0.5f) * 16f
            val sy = fromY + swipeDy + (rnd.nextFloat() - 0.5f) * 16f
            val ex = toX + (rnd.nextFloat() - 0.5f) * 16f
            val ey = toY + swipeDy + (rnd.nextFloat() - 0.5f) * 16f
            val duration = (if (durationMs > 0) durationMs else 240L + rnd.nextInt(160).toLong())
                .coerceIn(80, 1800)
            val pts = com.shadow.allthings.vision.BezierGesture.swipe(sx, sy, ex, ey, 24)
            val path = Path().apply {
                moveTo(pts.first().x, pts.first().y)
                pts.drop(1).forEach { lineTo(it.x, it.y) }
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, duration)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                Handler(Looper.getMainLooper())
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    suspend fun tap(x: Float, y: Float): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            Handler(Looper.getMainLooper())
        )
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    suspend fun swipe(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long = 300
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo(toX, toY)
        }
        val duration = durationMs.coerceIn(50, 2000)
        val stroke = GestureDescription.StrokeDescription(path, 0, duration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            Handler(Looper.getMainLooper())
        )
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    companion object {
        private const val TAG = "ShadowA11y"
    }
}
