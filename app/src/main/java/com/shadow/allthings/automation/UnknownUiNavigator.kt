package com.shadow.allthings.automation

import com.shadow.allthings.core.SemanticRouter
import com.shadow.allthings.vision.IconGeometryFingerprint

/**
 * 1.16.6 陌生界面自主探索导航器。
 *
 * 面对从未记录过的第三方 App / 游戏界面，不依赖云端大模型，靠三路信号多步试探：
 *  1. 控件树语义（text / desc / viewId / className + 同义词扩展）；
 *  2. 200 种无字图标几何指纹（由调用方传入 iconHints，或在代码层按 viewId 语义回退）；
 *  3. 相对布局（顶部栏 / 底部导航 / 屏幕中心）。
 *
 * 点错自动返回换路，成功把路径交给上层沉淀进 ui_structures 永久学会。
 */
object UnknownUiNavigator {

    data class Candidate(
        val element: UiElement,
        val score: Double,
        val label: String,
        val iconHint: String?,
        val reason: String
    ) {
        val key: String get() = keyOf(element)
    }

    data class StepRecord(
        val label: String,
        val beforeFingerprint: String,
        val afterFingerprint: String,
        val changed: Boolean,
        val note: String
    )

    data class RunResult(
        val success: Boolean,
        val steps: List<StepRecord>,
        val learned: Boolean,
        val note: String,
        val pathsTried: Int
    )

    private val DANGER_WORDS = listOf(
        "支付", "付款", "转账", "删除", "清空", "卸载", "安装", "授权", "同意",
        "购买", "充值", "提现", "退出登录", "注销", "恢复出厂", "格式化", "发送验证码"
    )

    private val FORWARD_HINTS = listOf(
        "下一步", "继续", "确定", "确认", "完成", "开始", "进入", "打开", "搜索",
        "查找", "查看", "详情", "更多", "设置", "登录", "跳过", "允许", "好的"
    )

    private val ICON_EN_TO_CN = mapOf(
        "back" to "返回", "arrow" to "返回", "menu" to "菜单", "search" to "搜索",
        "setting" to "设置", "settings" to "设置", "home" to "主页", "mine" to "我的",
        "profile" to "我的", "user" to "我的", "message" to "消息", "chat" to "消息",
        "favorite" to "收藏", "star" to "收藏", "share" to "分享", "download" to "下载",
        "upload" to "上传", "play" to "播放", "pause" to "暂停", "camera" to "相机",
        "album" to "相册", "gallery" to "相册", "phone" to "电话", "call" to "电话",
        "mail" to "邮件", "email" to "邮件", "calendar" to "日历", "clock" to "时钟",
        "time" to "时钟", "map" to "地图", "location" to "定位", "bluetooth" to "蓝牙",
        "wifi" to "WiFi", "battery" to "电池", "lock" to "锁", "scan" to "扫一扫",
        "cart" to "购物车", "wallet" to "钱包", "order" to "订单", "edit" to "编辑",
        "refresh" to "刷新", "more" to "更多", "close" to "关闭"
    )

    fun keyOf(e: UiElement): String =
        "${e.viewId}|${e.left},${e.top},${e.right},${e.bottom}|${e.text.take(16)}"

    fun isDangerous(label: String): Boolean {
        val l = label.lowercase()
        return DANGER_WORDS.any { l.contains(it) }
    }

    /** 按 viewId / desc / className 语义猜无字图标；不替代真实 200 指纹，只作兜底。 */
    fun semanticIconHint(e: UiElement): String? {
        val hay = (e.viewId + " " + e.desc + " " + e.text + " " + e.className).lowercase()
        ICON_EN_TO_CN.forEach { (en, cn) ->
            if (hay.contains(en)) return cn
        }
        val names = IconGeometryFingerprint.iconNames()
        return names.firstOrNull { it.length >= 2 && (e.desc.contains(it) || e.text.contains(it)) }
    }

    private fun iconHint(e: UiElement, iconHints: Map<String, String>): String? =
        iconHints[keyOf(e)] ?: semanticIconHint(e)

    private fun layoutScore(goal: String, e: UiElement, width: Int, height: Int): Double {
        if (width <= 0 || height <= 0) return 0.0
        val cx = e.centerX.toDouble() / width
        val cy = e.centerY.toDouble() / height
        val top = cy < 0.18
        val bottom = cy > 0.80
        val left = cx < 0.24
        val right = cx > 0.76
        val g = goal.lowercase()
        return when {
            g.contains("返回") || g.contains("后退") || g.contains("back") ->
                if (top && left) 1.0 else if (top) 0.45 else 0.05
            g.contains("菜单") || g.contains("更多") ->
                if (top && (left || right)) 0.85 else if (top) 0.4 else 0.05
            g.contains("搜索") || g.contains("查找") ->
                if (top) 0.9 else if (cy < 0.35) 0.55 else 0.05
            g.contains("设置") || g.contains("我的") || g.contains("个人") || g.contains("首页") || g.contains("主页") ->
                if (bottom) 0.95 else if (top) 0.25 else 0.1
            g.contains("确定") || g.contains("下一步") || g.contains("继续") || g.contains("开始") || g.contains("提交") ->
                if (bottom) 0.8 else if (cy > 0.55) 0.55 else 0.1
            else -> if (cy > 0.25 && cy < 0.85) 0.25 else 0.1
        }
    }

    /** 多路打分排序：语义 + 无字图标指纹 + 相对布局 + 路径偏好。 */
    fun rank(
        snapshot: ScreenSnapshot,
        goal: String,
        triedKeys: Set<String> = emptySet(),
        preferredLabel: String? = null,
        width: Int = 1080,
        height: Int = 2400,
        iconHints: Map<String, String> = emptyMap()
    ): List<Candidate> {
        if (goal.isBlank()) return emptyList()
        val out = ArrayList<Candidate>()
        snapshot.elements.forEach { e ->
            if (!e.enabled || !e.clickable) return@forEach
            if (e.right <= e.left || e.bottom <= e.top || e.password) return@forEach
            val hint = iconHint(e, iconHints)
            val candidateLabel = e.text.ifBlank { e.desc }.ifBlank {
                hint ?: e.viewId.substringAfterLast('/').ifBlank { "图标" }
            }
            val key = keyOf(e)
            if (key in triedKeys) return@forEach
            if (isDangerous("${e.text} ${e.desc} $candidateLabel")) return@forEach
            val semantic = maxOf(
                SemanticRouter.relevance(goal, "${e.text} ${e.desc} ${e.viewId}"),
                if (hint != null) SemanticRouter.relevance(goal, hint) else 0.0
            )
            val iconScore = if (hint != null) {
                maxOf(SemanticRouter.relevance(goal, hint), 0.25)
            } else 0.0
            val layout = layoutScore(goal, e, width, height)
            val forward = if (FORWARD_HINTS.any { e.label.contains(it) }) 0.08 else 0.0
            val preferred = if (preferredLabel != null && e.label == preferredLabel) 0.12 else 0.0
            val score = 0.55 * semantic + 0.25 * iconScore + 0.20 * layout + forward + preferred
            val reason = buildString {
                append("语义${"%.2f".format(semantic)}")
                append("·图标${hint ?: "无"}")
                append("·布局${"%.2f".format(layout)}")
                if (forward > 0) append("·前进词")
            }
            out.add(Candidate(e, score.coerceIn(0.0, 1.5), candidateLabel, hint, reason))
        }
        return out.sortedWith(
            compareByDescending<Candidate> { it.score }
                .thenBy { it.element.top }
                .thenBy { it.element.left }
        )
    }

    /** 目标是否已经出现：全目标包含、去掉动作前缀后的核心词出现、或自定义判定。 */
    fun isGoalReached(snapshot: ScreenSnapshot, goal: String): Boolean {
        val g = goal.trim()
        if (g.isEmpty()) return false
        if (snapshot.contains(g)) return true
        val core = g.removePrefix("打开").removePrefix("进入").removePrefix("找到")
            .removePrefix("点击").removePrefix("搜索").removePrefix("查看").removePrefix("去").trim()
        if (core.length >= 2 && snapshot.contains(core)) return true
        val segments = g.split(Regex("[\\s，。！？、;；:：]+")).filter { it.length >= 2 && it != core }
        return segments.any { seg ->
            val k = seg.removePrefix("打开").removePrefix("进入").removePrefix("找到").trim()
            k.length >= 2 && snapshot.contains(k)
        }
    }

    /**
     * 多步试探主循环：点错累计后自动返回换路；成功回调 onLearned 交给 ui_structures 永久沉淀。
     * 所有 IO 通过回调注入，方便纯 JVM 单测覆盖。
     */
    suspend fun run(
        goal: String,
        maxSteps: Int = 256,
        maxPaths: Int = 2,
        maxDeadTaps: Int = 2,
        width: Int = 1080,
        height: Int = 2400,
        snapshot: suspend () -> ScreenSnapshot?,
        tap: suspend (Candidate) -> Boolean,
        back: suspend () -> Boolean,
        idle: suspend () -> Unit = {},
        onScreen: (ScreenSnapshot) -> Unit = {},
        onLearned: (String, List<String>) -> Unit = { _, _ -> },
        iconHints: (ScreenSnapshot) -> Map<String, String> = { emptyMap() },
        goalCheck: (ScreenSnapshot, String) -> Boolean = { snap, g -> isGoalReached(snap, g) }
    ): RunResult {
        if (goal.isBlank()) return RunResult(false, emptyList(), false, "探索目标为空", 0)
        var paths = 0
        while (paths < maxPaths.coerceAtLeast(1)) {
            paths++
            val tried = LinkedHashSet<String>()
            val steps = ArrayList<StepRecord>()
            var dead = 0
            var aborted = false
            while (steps.size < maxSteps) {
                val snap = snapshot() ?: return RunResult(false, steps, false, "读不到当前界面（无障碍未开或页面无控件）", paths)
                if (goalCheck(snap, goal)) {
                    val actions = steps.map { it.label }
                    if (actions.isNotEmpty()) onLearned(snap.packageName, actions)
                    return RunResult(
                        true, steps, actions.isNotEmpty(),
                        if (actions.isEmpty()) "目标已在当前界面：${goal}" else "已到达目标并沉淀路径：${actions.joinToString(" → ")}",
                        paths
                    )
                }
                val candidates = rank(
                    snap, goal, tried, steps.lastOrNull()?.label, width, height, iconHints(snap)
                )
                val cand = candidates.firstOrNull()
                if (cand == null) {
                    aborted = true
                    break
                }
                tried.add(cand.key)
                val before = snap.fingerprint
                val tapped = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UnknownUiNavigator") { tap(cand) }.getOrDefault(false)
                idle()
                val after = snapshot()
                val changed = tapped && after != null &&
                    (after.fingerprint != before || after.packageName != snap.packageName)
                steps.add(
                    StepRecord(
                        cand.label,
                        before,
                        after?.fingerprint ?: before,
                        changed,
                        if (changed) "界面变化，继续推进" else if (tapped) "点击无变化，换路" else "点击失败，换路"
                    )
                )
                if (changed && after != null) {
                    dead = 0
                    onScreen(after)
                    if (goalCheck(after, goal)) {
                        val actions = steps.filter { it.changed }.map { it.label }
                        if (actions.isNotEmpty()) onLearned(after.packageName, actions)
                        return RunResult(
                            true, steps, actions.isNotEmpty(),
                            "已到达目标并沉淀路径：${actions.joinToString(" → ")}",
                            paths
                        )
                    }
                } else {
                    dead++
                    if (dead >= maxDeadTaps.coerceAtLeast(1)) {
                        aborted = true
                        break
                    }
                }
            }
            if (aborted || steps.size >= maxSteps) {
                // 点错或走死：自动返回换路（最多退回两层）
                var backs = 0
                while (backs < 2) {
                    val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UnknownUiNavigator") { back() }.getOrDefault(false)
                    if (!ok) break
                    idle()
                    backs++
                }
            }
        }
        return RunResult(
            false, emptyList(), false,
            "探索 $paths 条路径仍未到达「$goal」，已保留已沉淀界面结构，未执行任何高危点击",
            paths
        )
    }
}
