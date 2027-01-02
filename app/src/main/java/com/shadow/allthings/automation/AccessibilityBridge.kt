package com.shadow.allthings.automation

import android.content.Intent
import android.util.Log
import com.shadow.allthings.data.ActionResult
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicReference

/**
 * 无障碍桥：隔离 UI/上层逻辑与系统服务实例，服务未开启时给出可读失败原因。
 */
object AccessibilityBridge {

    private val serviceRef = AtomicReference<ShadowAccessibilityService?>(null)
    private val appLabelCache = HashMap<String, String>()

    /**
     * 批次 F3：界面结构记忆查找器由装配层注入（就绪判定 + 取实例都在装配层完成），
     * 无障碍桥不再直读静态单例，也不必关心装配是否 ready。
     */
    @Volatile
    var uiMemoryProvider: (() -> com.shadow.allthings.memory.UiStructureMemory?)? = null

    private fun uiMemory(): com.shadow.allthings.memory.UiStructureMemory? =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { uiMemoryProvider?.invoke() }.getOrNull()

    /**
     * 世界大脑（OWM）动作桥：由装配层（ShadowRuntime）注入。
     * 注入后，所有真实界面动作（动作链 / 脚本 API / 工具 / 自主探索）都在 [perform] 这里被观察并写回应用自己的状态表；
     * 未注入（或测试环境）时动作照常执行，只是不学习。
     */
    @Volatile
    var owmBridgeProvider: (() -> com.shadow.allthings.world.owm.OwmActionBridge?)? = null

    private fun owmBridge(): com.shadow.allthings.world.owm.OwmActionBridge? =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { owmBridgeProvider?.invoke() }.getOrNull()

    fun attach(service: ShadowAccessibilityService) {
        serviceRef.set(service)
    }

    fun detach(service: ShadowAccessibilityService): Boolean =
        serviceRef.compareAndSet(service, null)

    fun service(): ShadowAccessibilityService? = serviceRef.get()

    fun isReady(): Boolean = serviceRef.get() != null

    /** 最近一次真实抓屏的节点数（0 = 尚未抓取），供【开发者诊断】展示，不做假数据。 */
    @Volatile
    var lastNodeCount: Int = 0
        private set

    fun snapshot(): ScreenSnapshot? {
        val snap = serviceRef.get()?.captureSnapshot() ?: return null
        lastNodeCount = snap.elements.size
        if (com.shadow.allthings.core.CapabilityGuard.isOn("ui_memory")) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { uiMemory()?.remember(snap) }
        }
        return snap
    }

    fun currentPackage(): String = serviceRef.get()?.currentPackageName().orEmpty()

    /**
     * 等待目标应用真正就绪：循环检测前台包名，连续两次一致即视为可操作，
     * 最多等 [timeoutMs]，替代原来写死的固定延迟。匹配不上包名时按超时返回 false。
     */
    suspend fun awaitAppReady(target: String, timeoutMs: Long = 3500): Boolean {
        val service = serviceRef.get() ?: return false
        val trimmed = target.trim()
        if (trimmed.isEmpty()) return true
        // 传进来的通常是「微信」这种桌面名，不是包名：先解析成真实包名再比前台，
        // 否则永远匹配不上，只能白等满 3.5 秒（这就是典型的呆板）。
        val pkg = if (trimmed.contains('.')) trimmed
        else resolvePackageByLabel(service, trimmed) ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        var stable = 0
        while (System.currentTimeMillis() < deadline) {
            val fg = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.currentPackageName() }.getOrDefault("")
            if (fg == pkg) {
                stable++
                if (stable >= 2) return true
            } else {
                stable = 0
            }
            delay(100)
        }
        return false
    }

    /**
     * 等界面「不再抖」：抓根窗口签名，签名连续 [stableFor] 毫秒不变即视为渲染稳定。
     * 用于点击/输入前替代固定 sleep，页面一稳就立刻往下走。
     */
    suspend fun awaitUiIdle(maxMs: Long = 1200, stableFor: Long = 180): Boolean {
        val service = serviceRef.get() ?: return false
        val deadline = System.currentTimeMillis() + maxMs
        var last = ""
        var since = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            val sig = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
                val root = service.rootInActiveWindow ?: return@runCatching ""
                "${root.packageName}:${root.windowId}:${root.childCount}:${root.isScrollable}"
            }.getOrDefault("")
            val now = System.currentTimeMillis()
            if (sig != last) {
                last = sig
                since = now
            } else if (now - since >= stableFor) {
                return true
            }
            delay(70)
        }
        return false
    }

    /** 对外暴露一次滚动，供「找不到控件就翻页找」使用。 */
    suspend fun scrollOnce(): Boolean {
        val service = serviceRef.get() ?: return false
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { scrollForward(service) }.getOrDefault(false)
    }

    /**
     * 清掉开屏广告/弹窗：只点「跳过 / 关闭 / 知道了」这类语义明确的按钮，
     * 不点任何带支付、下载、授权字样的控件，避免误触。
     */
    suspend fun dismissPopup(): Boolean {
        val service = serviceRef.get() ?: return false
        val words = listOf("跳过", "跳过广告", "关闭", "关闭广告", "知道了", "暂不", "以后再说")
        val danger = listOf("支付", "付款", "下载", "开通", "领取", "购买", "授权", "同意")
        val node = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
            service.findNode { n ->
                val label = (n.text?.toString().orEmpty() + n.contentDescription?.toString().orEmpty()).trim()
                label.isNotEmpty() &&
                    words.any { label.contains(it) } &&
                    danger.none { label.contains(it) }
            }
        }.getOrNull() ?: return false
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.clickNode(node) }.getOrDefault(false)
        if (ok) delay(220)
        return ok
    }

    /** 当前屏幕的编号语义清单（对齐 Phone-MCP：先给编号，再按编号点）。 */
    fun screenOutline(max: Int = 60): String {
        val snap = snapshot() ?: return ""
        return ElementIndex.render(ElementIndex.build(snap, max))
    }

    fun fingerprintNow(): String =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { snapshot()?.fingerprint }.getOrNull().orEmpty()

    /** v5.2.1 无线实测：按需真实截屏（JPEG base64），仅返回给已授权的调试通道。 */
    fun captureScreenshotBase64(maxWidth: Int = 1080, quality: Int = 80): String? =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
            serviceRef.get()?.captureScreenshotBase64(maxWidth, quality)
        }.getOrNull()

    /** v5.2.1：无障碍原生截屏兜底（无需用户投屏授权），供看屏与工具使用。 */
    fun captureBitmap(maxWidth: Int = 1080): android.graphics.Bitmap? =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
            serviceRef.get()?.captureBitmap(maxWidth)
        }.getOrNull()

    /**
     * 按编号点击：重新抓一次屏幕 → 编号映射回元素 → 优先在节点树里按同标签+同位置回找
     * （走 clickNode，自带上溯可点击父节点）→ 实在找不到才按中心坐标拟人点击。
     */
    suspend fun tapIndex(index: Int): Pair<Boolean, String> {
        val service = serviceRef.get() ?: return false to "无障碍未开启，读不到屏幕节点"
        val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot() }.getOrNull()
            ?: return false to "抓不到当前屏幕节点"
        val items = ElementIndex.build(snap)
        val item = items.firstOrNull { it.index == index }
            ?: return false to "编号 $index 不存在：当前共 ${items.size} 个可点元素"
        val el = item.element
        val node = service.findNode { n ->
            val text = n.text?.toString().orEmpty()
            val desc = n.contentDescription?.toString().orEmpty()
            val rect = android.graphics.Rect()
            n.getBoundsInScreen(rect)
            val sameLabel = (el.text.isNotBlank() && text == el.text) ||
                (el.desc.isNotBlank() && desc == el.desc)
            sameLabel &&
                kotlin.math.abs(rect.centerX() - el.centerX) < 40 &&
                kotlin.math.abs(rect.centerY() - el.centerY) < 40
        }
        if (node != null && service.clickNode(node)) {
            return true to "已点击 [$index] ${el.label}"
        }
        val ok = if (humanMotion) {
            service.tapHuman(el.centerX.toFloat(), el.centerY.toFloat())
        } else {
            service.tap(el.centerX.toFloat(), el.centerY.toFloat())
        }
        if (ok) return true to "已按坐标点击 [$index] ${el.label}"
        // v5.2.4 第 2 节：无障碍注入失败 → 回落 Shizuku 系统级注入（自绘游戏/系统确认框）
        val viaShizuku = ShizukuBridge.tap(el.centerX, el.centerY)
        return if (viaShizuku.first) {
            true to "Shizuku 注入点击 [$index] ${el.label}"
        } else {
            false to "点击 [$index] ${el.label} 失败：无障碍与 Shizuku 均未生效（${viaShizuku.second.take(80)}）"
        }
    }

    /**
     * 1.16.6 陌生界面自主探索导航：控件树语义 + 200 无字图标指纹 + 相对布局多步试探，
     * 点错自动返回换路，成功自动沉淀 ui_structures 永久学会。
     */
    suspend fun exploreUnknown(goal: String, maxSteps: Int = 8, maxPaths: Int = 2): Pair<Boolean, String> {
        val r = exploreUnknownDetailed(goal, maxSteps, maxPaths)
        val detail = buildString {
            append(r.note)
            if (r.steps.isNotEmpty()) {
                append("；尝试轨迹：")
                append(r.steps.joinToString(" → ") { "${it.label}${if (it.changed) "✓" else "✗"}" })
            }
        }
        return r.success to detail
    }

    suspend fun exploreUnknownDetailed(
        goal: String,
        maxSteps: Int = 8,
        maxPaths: Int = 2
    ): UnknownUiNavigator.RunResult {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("a11y_screen")) {
            return UnknownUiNavigator.RunResult(
                false, emptyList(), false,
                "无障碍看屏能力卡已关闭（CapabilityGuard: a11y_screen）", 0
            )
        }
        val service = serviceRef.get() ?: return UnknownUiNavigator.RunResult(
            false, emptyList(), false, "无障碍服务未开启，无法探索陌生界面", 0
        )
        if (isSecureWindow()) {
            return UnknownUiNavigator.RunResult(
                false, emptyList(), false,
                "检测到防截屏/支付/密码页面，已暂停自主探索并交还用户", 0
            )
        }
        val metrics = service.resources.displayMetrics
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val pkg = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.currentPackageName() }.getOrDefault("")
        // v5.2.1：无障碍服务可能先于装配被拉起；就绪判定已收口在注入的 provider 内部
        val uiMemory = uiMemory()

        // 先查永久沉淀的导航路径；能直接复现就不必重新试探
        val cached = if (com.shadow.allthings.core.CapabilityGuard.isOn("ui_memory")) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { uiMemory?.recallNavPath(pkg, goal) }.getOrNull()
        } else null
        if (!cached.isNullOrEmpty()) {
            var replayTaps = 0
            var replayOk = true
            for (label in cached) {
                val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot() }.getOrNull()
                val el = snap?.elements?.firstOrNull {
                    it.clickable && it.enabled && (it.label == label || it.text == label || it.desc == label)
                }
                if (el == null || !clickElement(service, el)) {
                    replayOk = false
                    break
                }
                replayTaps++
                delay(280)
            }
            if (replayOk) {
                val after = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot() }.getOrNull()
                if (after != null && UnknownUiNavigator.isGoalReached(after, goal)) {
                    return UnknownUiNavigator.RunResult(
                        true,
                        cached.map { UnknownUiNavigator.StepRecord(it, "nav", "nav", true, "路径记忆命中") },
                        true,
                        "界面结构记忆命中：按已学会路径「${cached.joinToString(" → ")}」到达「$goal」",
                        1
                    )
                }
            }
            if (replayTaps > 0 && !replayOk) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.globalBack() }
                delay(220)
            }
        }

        val result = com.shadow.allthings.vision.HandEyeLoop.runUnknownNavigation(
            goal = goal,
            maxSteps = maxSteps,
            maxPaths = maxPaths,
            screenWidth = width,
            screenHeight = height,
            snapshot = { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot() }.getOrNull() },
            tapAt = { point, cand ->
                val el = cand.element
                val node = service.findNode { n ->
                    val text = n.text?.toString().orEmpty()
                    val desc = n.contentDescription?.toString().orEmpty()
                    val rect = android.graphics.Rect()
                    n.getBoundsInScreen(rect)
                    val sameLabel = (el.text.isNotBlank() && text == el.text) ||
                        (el.desc.isNotBlank() && desc == el.desc)
                    sameLabel && kotlin.math.abs(rect.centerX() - el.centerX) < 48 &&
                        kotlin.math.abs(rect.centerY() - el.centerY) < 48
                }
                if (node != null && service.clickNode(node)) {
                    true
                } else if (humanMotion) {
                    service.tapHuman(point.x.toFloat(), point.y.toFloat())
                } else {
                    service.tap(point.x.toFloat(), point.y.toFloat())
                }
            },
            back = { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.globalBack() }.getOrDefault(false) },
            idle = { delay(280) },
            onScreen = { snap -> com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { uiMemory?.remember(snap) } },
            onLearned = { p, actions -> com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { uiMemory?.rememberNavPath(p, goal, actions) } },
            iconHints = { snap ->
                snap.elements.mapNotNull { e ->
                    if (e.text.isBlank() && e.desc.isBlank()) {
                        val name = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
                            com.shadow.allthings.vision.VisionHub.identifyIconRegion(
                                e.left, e.top, e.right, e.bottom
                            )
                        }.getOrNull()
                        if (name != null) UnknownUiNavigator.keyOf(e) to name else null
                    } else null
                }.toMap()
            }
        )
        return result
    }

    private suspend fun clickElement(service: ShadowAccessibilityService, el: UiElement): Boolean {
        val node = service.findNode { n ->
            val text = n.text?.toString().orEmpty()
            val desc = n.contentDescription?.toString().orEmpty()
            val rect = android.graphics.Rect()
            n.getBoundsInScreen(rect)
            val sameLabel = (el.text.isNotBlank() && text == el.text) ||
                (el.desc.isNotBlank() && desc == el.desc)
            sameLabel && kotlin.math.abs(rect.centerX() - el.centerX) < 48 &&
                kotlin.math.abs(rect.centerY() - el.centerY) < 48
        }
        if (node != null && service.clickNode(node)) return true
        return if (humanMotion) service.tapHuman(el.centerX.toFloat(), el.centerY.toFloat())
        else service.tap(el.centerX.toFloat(), el.centerY.toFloat())
    }

    /** 拟人轨迹开关：由设置注入，开启后点按/滑动走贝塞尔随机路径。 */
    @Volatile var humanMotion: Boolean = false

    /** 会改变界面状态的动作：敏感页面上必须停手。 */
    private val MUTATING_ACTIONS = setOf(
        ActionType.TAP_TEXT, ActionType.TAP_ID, ActionType.TAP_DESC, ActionType.TAP_POINT,
        ActionType.SWIPE, ActionType.SCROLL_FORWARD, ActionType.INPUT_TEXT,
        ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE
    )

    /** 当前前台是否处于防截屏/支付/密码类敏感窗口。 */
    fun isSecureWindow(): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { serviceRef.get()?.isSecureWindow() == true }
        .getOrDefault(false)

    /**
     * 2.0.5 金融第二道防线（眼睛亲眼看屏幕硬刹车）：
     * 真实往外付钱的收银台、支付密码 / 指纹付款框一旦出现在前台，立即停止自动操作交还人工。
     * 收款码展示、领红包、查到账等非支付画面不含这些词，因此一律 100% 绿灯、绝不误刹。
     */
    private val paymentScreenWords = listOf(
        "确认付款", "立即付款", "确认支付", "立即支付", "支付密码", "请输入支付密码",
        "输入支付密码", "指纹支付", "面容支付", "免密支付", "收银台", "付款金额",
        "确认转账", "转账金额", "输入支付密码", "余额支付", "向对方付款", "付款方式"
    )

    fun paymentScreenBrake(snapshot: ScreenSnapshot?): String? {
        val snap = snapshot ?: return null
        val text = snap.elements.joinToString(" ") { "${it.text} ${it.desc} ${it.label}" }
        if (text.isBlank()) return null
        val hit = paymentScreenWords.firstOrNull { text.contains(it) } ?: return null
        return "视觉刹车：前台出现真实付款界面（$hit），已停止自动操作并交还人工确认"
    }

    /**
     * 2.1.0 第 35 卡（战术分支）：3D 游戏视角与立体空间走位辅助。
     * 依据当前屏幕尺寸把目标点换算成水平/俯仰方位角（供光流视觉引擎做目标方位估算）。
     */
    fun gameBearing(targetX: Float, targetY: Float): com.shadow.allthings.spatial.SpatialGameAssist.Bearing? {
        val service = serviceRef.get() ?: return null
        val metrics = service.resources.displayMetrics
        return com.shadow.allthings.spatial.SpatialGameAssist.bearing(
            metrics.widthPixels, metrics.heightPixels, targetX, targetY
        )
    }

    /**
     * 2.1.0：按 3D 方位拟人化平滑拉视角。
     * 把一次性大角度转向拆成 8 段 ease-in-out 小步滑动，避免瞬移式甩镜头触发风控；
     * 收款码 / 非支付画面不受影响，仍是 100% 绿灯。
     */
    suspend fun gameSmoothTurn(targetYawDeg: Float): Pair<Boolean, String> {
        val service = serviceRef.get() ?: return false to "无障碍服务未连接，无法执行 3D 拉视角"
        val metrics = service.resources.displayMetrics
        val y = metrics.heightPixels * 0.62f
        var x = metrics.widthPixels * 0.5f
        val steps = com.shadow.allthings.spatial.SpatialGameAssist.smoothTurnSteps(0f, targetYawDeg, 8)
        steps.forEachIndexed { index, delta ->
            val next = (x + delta * 6f).coerceIn(40f, (metrics.widthPixels - 40).toFloat())
            if (!service.swipe(x, y, next, y, 90L)) {
                return false to "3D 拉视角在第 ${index + 1} 段失败"
            }
            x = next
            delay(40)
        }
        return true to "3D 平滑拉视角完成：${targetYawDeg.toInt()}°"
    }

    /**
     * 所有真实界面动作的统一入口。
     * 若世界大脑已装配：动作前后各看一屏，把「(界面状态, 动作) → (新界面状态, 是否成功)」写进应用自己的状态表
     * （成功永久记住、失败累计反思）；抓屏/学习任何异常都不影响动作本身的返回。
     */
    suspend fun perform(step: ActionStep): ActionResult {
        val bridge = owmBridge() ?: return performInner(step)
        val from = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
            serviceRef.get()?.captureSnapshot()
        }.getOrNull()
        val result = performInner(step)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
            if (from != null) {
                if (result.fingerprintAfter.isNotBlank()) {
                    bridge.finishStep(
                        from, step, result.ok,
                        currentPackage().ifBlank { from.packageName },
                        result.fingerprintAfter
                    )
                } else {
                    bridge.finishStep(from, step, result.ok)
                }
            }
        }
        return result
    }

    private suspend fun performInner(step: ActionStep): ActionResult {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("a11y_screen")) {
            return ActionResult(false, "无障碍看屏能力卡已关闭（CapabilityGuard: a11y_screen）")
        }
        val service = serviceRef.get()
            ?: return ActionResult(false, "无障碍服务未开启")
        // 敏感页面安全接管：支付/密码/防截屏窗口一律停手，交还用户
        if (isSecureWindow() && step.type in MUTATING_ACTIONS) {
            return ActionResult(
                false,
                "检测到防截屏/支付/密码页面（FLAG_SECURE），已按安全双通道暂停，请手动接管"
            )
        }
        val started = System.currentTimeMillis()
        val before = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot() }.getOrNull()
        val beforeFp = before?.fingerprint.orEmpty()

        // 2.0.5：动作链每一步执行前都做一次前台视觉刹车——
        // 只要屏幕上是真实付款收银台 / 支付密码框 / 指纹付款框，立即停手交还人工确认。
        if (step.type in MUTATING_ACTIONS) {
            paymentScreenBrake(before)?.let { return ActionResult(false, it) }
        }

        // 看屏点击：截图 + OCR 定位 + 手势点按，并比对前后画面文字指纹
        if (step.type == ActionType.TAP_VISION_TEXT) {
            // 第 31 卡：界面结构记忆命中时直接毫秒级盲操，不等待慢速全屏 OCR
            if (com.shadow.allthings.core.CapabilityGuard.isOn("ui_memory") && step.target.isNotBlank()) {
                val pkg = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.currentPackageName() }.getOrDefault("")
                val quick = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
                    uiMemory()?.quickLocate(pkg, step.target)
                }.getOrNull()
                if (quick != null) {
                    val okQuick = if (humanMotion) {
                        service.tapHuman(quick.centerX.toFloat(), quick.centerY.toFloat())
                    } else {
                        service.tap(quick.centerX.toFloat(), quick.centerY.toFloat())
                    }
                    if (okQuick) {
                        delay(120)
                        val after = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot() }.getOrNull()
                        val afterFpQuick = after?.fingerprint.orEmpty()
                        val quickVerified = after != null && (
                            (step.expect.isNotBlank() && after.contains(step.expect)) ||
                                (beforeFp.isNotEmpty() && afterFpQuick != beforeFp)
                            )
                        val cost = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
                            uiMemory()?.lastLocateMs ?: 0.0
                        }.getOrDefault(0.0)
                        return ActionResult(
                            true,
                            "结构记忆盲操：命中「${quick.label}」中心(${quick.centerX},${quick.centerY})，定位 ${"%.3f".format(cost)}ms" +
                                if (quickVerified) "，界面已变化" else "，已执行（界面文本未变化）",
                            System.currentTimeMillis() - started,
                            quickVerified,
                            beforeFp,
                            afterFpQuick
                        )
                    }
                }
            }
            val beforeFrame = com.shadow.allthings.vision.VisionHub.readScreen()
            val tap = com.shadow.allthings.vision.VisionHub.tapText(step.target)
            if (!tap.ok) {
                return ActionResult(
                    false, tap.detail, System.currentTimeMillis() - started, false,
                    beforeFrame?.signature().orEmpty(), ""
                )
            }
            delay(180)
            val afterFrame = com.shadow.allthings.vision.VisionHub.readScreen()
            var verified = afterFrame != null && (
                (step.expect.isNotBlank() && afterFrame.contains(step.expect)) ||
                    (beforeFrame != null && afterFrame.signature() != beforeFrame.signature())
                )
            var detail = tap.detail
            // 第 29 卡：手眼协调闭环——未生效时按画面位移 50ms 级微调补点，最多 3 次
            if (!verified && com.shadow.allthings.core.CapabilityGuard.isOn("hand_eye_loop") &&
                com.shadow.allthings.vision.VisionHub.isCaptureReady()
            ) {
                val block = tap.block
                if (block != null) {
                    val loop = com.shadow.allthings.vision.HandEyeLoop.run(
                        target = com.shadow.allthings.vision.Point2(block.centerX, block.centerY),
                        locate = {
                            val f = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { com.shadow.allthings.vision.VisionHub.readScreen() }.getOrNull()
                            f?.find(step.target)?.let { b ->
                                com.shadow.allthings.vision.Point2(b.centerX, b.centerY)
                            }
                        },
                        tap = { p ->
                            if (humanMotion) service.tapHuman(p.x.toFloat(), p.y.toFloat())
                            else service.tap(p.x.toFloat(), p.y.toFloat())
                        },
                        verify = {
                            val f = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { com.shadow.allthings.vision.VisionHub.readScreen() }.getOrNull()
                            f != null && (
                                (step.expect.isNotBlank() && f.contains(step.expect)) ||
                                    (beforeFrame != null && f.signature() != beforeFrame.signature())
                                )
                        },
                        maxAttempts = 3,
                        intervalMs = 50L
                    )
                    if (loop.success) {
                        verified = true
                        detail = "${tap.detail} → 手眼闭环自纠错：${loop.reason}"
                    } else {
                        detail = "${tap.detail}；手眼闭环：${loop.reason}"
                    }
                }
            }
            return ActionResult(
                true,
                detail + if (verified) "，画面文字已变化" else "，画面文字未见变化",
                System.currentTimeMillis() - started,
                verified,
                beforeFrame?.signature().orEmpty(),
                afterFrame?.signature().orEmpty()
            )
        }

        // 找图点击：OpenCV 模板匹配 + 类人偏移点按
        if (step.type == ActionType.TAP_TEMPLATE) {
            val beforeFrame = com.shadow.allthings.vision.VisionHub.readScreen()
            val tap = com.shadow.allthings.vision.VisionHub.tapTemplate(step.target)
            if (!tap.ok) {
                return ActionResult(
                    false, tap.detail, System.currentTimeMillis() - started, false,
                    beforeFrame?.signature().orEmpty(), ""
                )
            }
            delay(320)
            val afterFrame = com.shadow.allthings.vision.VisionHub.readScreen()
            val verified = afterFrame != null && (
                (step.expect.isNotBlank() && afterFrame.contains(step.expect)) ||
                    (beforeFrame != null && afterFrame.signature() != beforeFrame.signature())
                )
            return ActionResult(
                true,
                tap.detail + if (verified) "，画面已变化" else "，画面文字未见变化",
                System.currentTimeMillis() - started,
                verified,
                beforeFrame?.signature().orEmpty(),
                afterFrame?.signature().orEmpty()
            )
        }

        // 读屏：把画面文字读回来；带校验词时要求出现
        if (step.type == ActionType.VISION_READ) {
            val frame = com.shadow.allthings.vision.VisionHub.readScreen()
                ?: return ActionResult(
                    false,
                    com.shadow.allthings.vision.VisionHub.lastError ?: "读屏失败",
                    System.currentTimeMillis() - started, false, beforeFp, ""
                )
            val hit = step.expect.isBlank() || frame.contains(step.expect)
            return ActionResult(
                hit,
                if (hit) {
                    "画面识别到 ${frame.blocks.size} 段文字：" + frame.plainText().replace("\n", " ").take(160)
                } else {
                    "画面里没有出现「${step.expect}」"
                },
                System.currentTimeMillis() - started,
                hit,
                frame.signature(),
                frame.signature()
            )
        }

        // 屏幕校验：真实截图 + OCR，而不是"无障碍快照存在"
        if (step.type == ActionType.SCREENSHOT_CHECK) {
            val frame = com.shadow.allthings.vision.VisionHub.readScreen()
                ?: return ActionResult(
                    false,
                    com.shadow.allthings.vision.VisionHub.lastError ?: "截屏未授权",
                    System.currentTimeMillis() - started, false, beforeFp, ""
                )
            val hit = step.expect.isBlank() || frame.contains(step.expect)
            return ActionResult(
                hit,
                if (hit) "屏幕校验通过（OCR ${frame.blocks.size} 段）" else "屏幕校验失败：未见「${step.expect}」",
                System.currentTimeMillis() - started,
                hit,
                frame.signature(),
                frame.signature()
            )
        }

        val ok: Boolean = when (step.type) {
            ActionType.TAP_TEXT -> {
                // 精确文字优先，避免网页正文/长句先命中导致误点跳走（如浏览器页正文含「适配器」）；
                // 精确未命中再退回包含匹配，兼容自然语言按钮文案。
                val aliases = targetAliases(step.target)
                val exact = tapNode(service, step, { n ->
                    val text = n.text?.toString()?.trim().orEmpty()
                    val desc = n.contentDescription?.toString()?.trim().orEmpty()
                    aliases.any { a -> text.equals(a.trim(), true) || desc.equals(a.trim(), true) }
                })
                exact || tapNode(service, step, { n ->
                    val text = n.text?.toString().orEmpty()
                    val desc = n.contentDescription?.toString().orEmpty()
                    aliases.any { text.contains(it, true) || desc.contains(it, true) }
                })
            }
            ActionType.TAP_DESC -> tapNode(service, step, { n ->
                n.contentDescription?.toString()?.contains(step.target, true) == true
            })
            ActionType.TAP_ID -> tapNode(service, step, { n ->
                n.viewIdResourceName?.contains(step.target, true) == true
            })
            ActionType.TAP_POINT -> if (humanMotion) {
                service.tapHuman(step.x.toFloat(), step.y.toFloat())
            } else {
                service.tap(step.x.toFloat(), step.y.toFloat())
            }
            ActionType.SWIPE -> {
                val metrics = service.resources.displayMetrics
                val seg = if (com.shadow.allthings.automation.RelativeSwipe.isRelative(step)) {
                    com.shadow.allthings.automation.RelativeSwipe.fromStep(
                        step, metrics.widthPixels, metrics.heightPixels
                    )
                } else {
                    val parts = step.value.split(",").mapNotNull { it.trim().toIntOrNull() }
                    val dx = parts.getOrNull(0) ?: 0
                    val dy = parts.getOrNull(1) ?: -600
                    com.shadow.allthings.automation.RelativeSwipe.Segment(
                        step.x.toFloat(), step.y.toFloat(),
                        (step.x + dx).toFloat(), (step.y + dy).toFloat()
                    )
                }
                val path = com.shadow.allthings.vision.HumanTouch.swipePath(
                    seg.x1, seg.y1, seg.x2, seg.y2
                )
                val duration = if (step.durationMs > 0) step.durationMs else 320
                if (humanMotion) {
                    service.swipeHuman(path[0], path[1], path[2], path[3], duration)
                } else {
                    service.swipe(path[0], path[1], path[2], path[3], duration)
                }
            }
            ActionType.SCROLL_FORWARD -> scrollForward(service)
            ActionType.BACK -> service.globalBack()
            ActionType.HOME -> service.globalHome()
            ActionType.OPEN_APP -> launchApp(step.target)
            ActionType.OPEN_URL -> launchUrl(service, step.target)
            ActionType.INPUT_TEXT -> {
                val node = service.findNode { n ->
                    n.isEditable || n.className?.toString()?.contains("EditText") == true
                }
                val okA11y = if (node == null) false else service.setText(node, step.value)
                if (okA11y) true
                else if (com.shadow.allthings.core.CapabilityGuard.isOn("ime_inject")) {
                    // 无障碍无法输入（WebView/游戏/自绘输入框）→ 自动切换 IME InputConnection 直灌
                    com.shadow.allthings.ime.ShadowImeService.injectActive(step.value)
                } else false
            }
            ActionType.WAIT -> {
                delay(step.durationMs.coerceIn(0, 30_000))
                true
            }
            else -> false
        }

        if (!ok) {
            return ActionResult(
                false,
                "动作失败：${step.type}${if (step.target.isNotBlank()) "(${step.target})" else ""}",
                System.currentTimeMillis() - started,
                false,
                beforeFp,
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot()?.fingerprint }.getOrNull().orEmpty()
            )
        }

        // 交互类动作需要等待界面稳定，再比对指纹（操作前后屏幕指纹比对）
        if (step.type.needsVisualVerification()) {
            delay(220)
            val after = awaitChange(service, beforeFp, if (step.expect.isBlank()) 1200 else 2000)
                ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot() }.getOrNull()
            val afterFp = after?.fingerprint.orEmpty()
            var verified = beforeFp.isNotEmpty() && afterFp.isNotEmpty() && beforeFp != afterFp
            if (step.expect.isNotBlank() && after?.contains(step.expect) == true) verified = true
            return ActionResult(
                true,
                if (verified) "已执行并验证：${step.type}" else "已执行但界面未变化：${step.type}",
                System.currentTimeMillis() - started,
                verified,
                beforeFp,
                afterFp
            )
        }

        return ActionResult(
            true,
            "已执行：${step.type}",
            System.currentTimeMillis() - started,
            true,
            beforeFp,
            beforeFp
        )
    }

    private suspend fun tapNode(
        service: ShadowAccessibilityService,
        step: ActionStep,
        matcher: (android.view.accessibility.AccessibilityNodeInfo) -> Boolean
    ): Boolean {
        val node = service.findNode(matcher) ?: return false
        return service.clickNode(node)
    }

    private suspend fun scrollForward(service: ShadowAccessibilityService): Boolean {
        val node = service.findNode { n ->
            n.isScrollable || n.className?.toString()?.let {
                it.contains("RecyclerView") || it.contains("ScrollView") || it.contains("ListView")
            } == true
        }
        if (node != null && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
                node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }.getOrDefault(false)
        ) return true
        val metrics = service.resources.displayMetrics
        return service.swipe(
            metrics.widthPixels * 0.5f, metrics.heightPixels * 0.72f,
            metrics.widthPixels * 0.5f, metrics.heightPixels * 0.32f, 320
        )
    }

    private suspend fun awaitChange(
        service: ShadowAccessibilityService,
        beforeFp: String,
        timeoutMs: Long
    ): ScreenSnapshot? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var latest: ScreenSnapshot? = null
        while (System.currentTimeMillis() < deadline) {
            latest = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.captureSnapshot() }.getOrNull()
            if (latest != null && latest.fingerprint != beforeFp) return latest
            delay(140)
        }
        return latest
    }

    /** 打开网页：交给系统浏览器或对应 App 的 View intent，失败即如实返回失败。 */
    fun launchUrl(service: android.accessibilityservice.AccessibilityService, url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(trimmed))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
            service.startActivity(intent)
            true
        }.getOrElse {
            Log.w("A11yBridge", "打开链接失败 $trimmed", it)
            false
        }
    }

    /** 按应用名或包名启动。先精确匹配包名，再按桌面标签模糊匹配。 */
    suspend fun launchApp(target: String): Boolean {
        val service = serviceRef.get() ?: return false
        val pm = service.packageManager
        val pkg: String = if (target.contains('.') && pm.getLaunchIntentForPackage(target) != null) {
            target
        } else {
            resolvePackageByLabel(service, target) ?: return false
        }
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val started = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
            service.startActivity(intent)
            true
        }.getOrElse {
            Log.w("A11yBridge", "启动失败 $target", it)
            false
        }
        if (started) {
            delay(700)
            repeat(10) {
                if (service.isPackageForeground(pkg)) return true
                delay(300)
            }
        }
        // 后台启动 Activity 被系统拦截时的兜底：回桌面后按图标文字/描述点击
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") { service.globalHome() }
        delay(700)
        val labels = (APP_LABEL_ALIASES[target.trim().lowercase()] ?: listOf(target.trim()))
        val icon = service.findNode { n ->
            val text = n.text?.toString().orEmpty()
            val desc = n.contentDescription?.toString().orEmpty()
            labels.any { l ->
                (text.isNotBlank() && (text.equals(l, true) || text.contains(l, true))) ||
                    (desc.isNotBlank() && (desc.equals(l, true) || desc.contains(l, true)))
            }
        }
        if (icon != null && service.clickNode(icon)) {
            delay(1100)
            if (service.isPackageForeground(pkg)) return true
        }
        Log.w("A11yBridge", "未能确认 $pkg 进入前台")
        return false
    }

    /** 该动作是否依赖无障碍服务；脚本/网络/通知类不需要。 */
    fun requiresAccessibility(type: ActionType): Boolean = when (type) {
        ActionType.WAIT, ActionType.SCRIPT, ActionType.CHAT,
        ActionType.HTTP, ActionType.NOTIFY, ActionType.OPEN_URL -> false
        else -> true
    }

    /** 中文应用名 → 英文系统标签/已知包名（系统语言为英文时也能正确打开）。 */
    private val APP_LABEL_ALIASES: Map<String, List<String>> = mapOf(
        "设置" to listOf("settings", "设置", "系统设置"),
        "系统设置" to listOf("settings", "设置", "系统设置"),
        "settings" to listOf("settings", "设置"),
        "浏览器" to listOf("chrome", "browser", "浏览器", "firefox"),
        "chrome" to listOf("chrome", "浏览器"),
        "相机" to listOf("camera", "相机"),
        "电话" to listOf("phone", "电话"),
        "信息" to listOf("messages", "messaging", "信息"),
        "时钟" to listOf("clock", "时钟"),
        "计算器" to listOf("calculator", "计算器"),
        "日历" to listOf("calendar", "日历"),
        "联系人" to listOf("contacts", "联系人"),
        "文件" to listOf("files", "文件"),
        "图库" to listOf("photos", "gallery", "图库"),
        "音乐" to listOf("music", "音乐"),
        "地图" to listOf("maps", "地图"),
        "邮件" to listOf("gmail", "email", "邮件"),
        "商店" to listOf("play store", "store", "商店")
    )

    private val APP_PACKAGE_ALIASES: Map<String, List<String>> = mapOf(
        "设置" to listOf("com.android.settings"),
        "系统设置" to listOf("com.android.settings"),
        "settings" to listOf("com.android.settings"),
        "浏览器" to listOf("com.android.chrome", "com.android.browser", "org.chromium.chrome", "org.mozilla.firefox"),
        "chrome" to listOf("com.android.chrome"),
        "相机" to listOf("com.android.camera2", "com.android.camera"),
        "计算器" to listOf("com.android.calculator2"),
        "时钟" to listOf("com.android.deskclock", "com.google.android.deskclock"),
        "日历" to listOf("com.android.calendar", "com.google.android.calendar"),
        "联系人" to listOf("com.android.contacts"),
        "信息" to listOf("com.android.messaging", "com.google.android.apps.messaging"),
        "电话" to listOf("com.android.dialer", "com.google.android.dialer")
    )

    /** 中文界面词 → 英文系统标签别名（英文 Android 设置页也能点中）。 */
    private val TEXT_ALIASES: Map<String, List<String>> = mapOf(
        "网络和互联网" to listOf("network & internet", "network &amp; internet", "wireless & networks", "network and internet"),
        "无线和网络" to listOf("wireless & networks", "network & internet"),
        "wlan" to listOf("wi-fi", "wifi", "wlan", "无线局域网"),
        "wi-fi" to listOf("wlan", "wifi", "无线局域网"),
        "移动网络" to listOf("mobile network", "cellular network"),
        "飞行模式" to listOf("airplane mode"),
        "蓝牙" to listOf("bluetooth"),
        "应用" to listOf("apps"),
        "应用和通知" to listOf("apps & notifications", "apps"),
        "电池" to listOf("battery"),
        "显示" to listOf("display"),
        "声音" to listOf("sound"),
        "存储" to listOf("storage"),
        "安全" to listOf("security"),
        "位置信息" to listOf("location"),
        "无障碍" to listOf("accessibility"),
        "系统" to listOf("system"),
        "关于手机" to listOf("about phone", "about device"),
        "语言" to listOf("languages", "language"),
        "日期和时间" to listOf("date & time"),
        "热点和网络共享" to listOf("hotspot & tethering"),
        "vpn" to listOf("vpn")
    )

    private fun targetAliases(target: String): List<String> {
        val t = target.trim()
        val out = LinkedHashSet<String>()
        out.add(t)
        TEXT_ALIASES[t.lowercase()]?.let { out.addAll(it) }
        // 反向：英文页面词对应的中文也可以互补匹配
        for ((cn, en) in TEXT_ALIASES) {
            if (en.any { it.equals(t, true) }) out.add(cn)
        }
        return out.filter { it.isNotBlank() }
    }

    @Synchronized
    private fun resolvePackageByLabel(service: ShadowAccessibilityService, label: String): String? {
        val key = label.trim().lowercase()
        appLabelCache[key]?.let { return it }
        val pm = service.packageManager
        val candidates = APP_LABEL_ALIASES[key] ?: listOf(key)
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        var fuzzy: String? = null
        for (info in resolved) {
            val appLabel = info.loadLabel(pm).toString()
            val pkg = info.activityInfo.packageName
            val appLabelLower = appLabel.lowercase()
            appLabelCache[appLabelLower] = pkg
            if (candidates.any { appLabelLower == it || appLabel.equals(it, true) }) return pkg
            if (fuzzy == null && candidates.any { appLabelLower.contains(it) || it.contains(appLabelLower) && appLabelLower.length >= 3 }) {
                fuzzy = pkg
            }
        }
        APP_PACKAGE_ALIASES[key]?.firstOrNull { pm.getLaunchIntentForPackage(it) != null }?.let { return it }
        return fuzzy
    }

    /** 4.0.0 紧凑语义快照（AX Snapshot + ref）；FLAG_SECURE/支付密码页直接返回安全窗口标记并跳过采集。 */
    fun axSnapshot(max: Int = 40): AxSnapshot? {
        val service = serviceRef.get() ?: return null
        val secure = runCatching { service.isSecureWindow() }.getOrDefault(false)
        val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
            service.captureSnapshot()
        }.getOrNull()
        if (secure) {
            return AxSnapshot(
                packageName = snap?.packageName ?: currentPackage(),
                refs = emptyList(),
                fingerprint = snap?.fingerprint.orEmpty(),
                secure = true,
                note = "检测到防截屏/支付/密码页（FLAG_SECURE），已跳过语义快照与自动操作"
            )
        }
        if (snap == null) return null
        return AxSnapshotBuilder.build(snap, max = max, secure = false)
    }

    fun axOutline(max: Int = 40): String =
        axSnapshot(max)?.render(max) ?: "无障碍未开启或当前窗口无法读取"

    /**
     * 按 ref 编号点击 → 动作后置状态回执校验（AX 回读为主，失败时视觉 OCR 兜底）。
     * 防截屏/支付/密码页一律拒绝并交还人工。
     */
    suspend fun tapRef(ref: Int, expect: String = "", visualFallback: Boolean = true): ActionReceipt {
        val service = serviceRef.get() ?: return ActionReceipt(
            action = "tap_ref", ref = ref, ok = false, note = "无障碍服务未开启"
        )
        if (runCatching { service.isSecureWindow() }.getOrDefault(false)) {
            return ActionReceipt(
                action = "tap_ref", ref = ref, ok = false,
                note = "检测到防截屏/支付/密码页面（FLAG_SECURE），已跳过自动点击并交还人工"
            )
        }
        val before = axSnapshot()
            ?: return ActionReceipt(action = "tap_ref", ref = ref, ok = false, note = "读取动作前语义快照失败")
        val item = before.resolve(ref)
            ?: return ActionReceipt(action = "tap_ref", ref = ref, ok = false, note = "编号 #$ref 不存在：当前共 ${before.size} 个引用")
        val beforeOcr = if (visualFallback) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
                com.shadow.allthings.vision.VisionHub.readScreen()?.plainText()
            }.getOrNull()
        } else null
        val node = service.findNode { n ->
            val text = n.text?.toString().orEmpty()
            val desc = n.contentDescription?.toString().orEmpty()
            val rect = android.graphics.Rect()
            n.getBoundsInScreen(rect)
            val sameLabel = (item.label.isNotBlank() && (text == item.label || desc == item.label)) ||
                (!item.password && item.value.isNotBlank() && text == item.value)
            sameLabel &&
                kotlin.math.abs(rect.centerX() - item.centerX) < 48 &&
                kotlin.math.abs(rect.centerY() - item.centerY) < 48
        }
        val clicked = if (node != null && service.clickNode(node)) {
            true
        } else if (humanMotion) {
            service.tapHuman(item.centerX.toFloat(), item.centerY.toFloat())
        } else {
            service.tap(item.centerX.toFloat(), item.centerY.toFloat())
        }
        if (!clicked) {
            return ActionReceipt(
                action = "tap_ref", ref = ref, label = item.safeLabel, ok = false,
                beforeFingerprint = before.fingerprint,
                note = "点击 #$ref ${item.safeLabel} 失败"
            )
        }
        delay(260)
        val after = axSnapshot()
        val afterOcr = if (visualFallback) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AccessibilityBridge") {
                com.shadow.allthings.vision.VisionHub.readScreen()?.plainText()
            }.getOrNull()
        } else null
        return ActionReceiptVerifier.verify(
            action = "tap_ref",
            ref = ref,
            label = item.safeLabel,
            before = before,
            after = after,
            expect = expect,
            beforeOcr = beforeOcr,
            afterOcr = afterOcr,
            visualFallback = visualFallback
        )
    }

    private fun ActionType.needsVisualVerification(): Boolean = when (this) {
        ActionType.TAP_TEXT, ActionType.TAP_ID, ActionType.TAP_DESC, ActionType.TAP_POINT,
        ActionType.SWIPE, ActionType.SCROLL_FORWARD, ActionType.OPEN_APP -> true
        else -> false
    }
}
