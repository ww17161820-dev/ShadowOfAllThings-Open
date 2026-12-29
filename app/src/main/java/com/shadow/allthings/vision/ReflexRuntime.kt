package com.shadow.allthings.vision

import android.graphics.Bitmap
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.automation.MultiTouchGestureController
import com.shadow.allthings.automation.MultiTouchStep
import com.shadow.allthings.automation.PointerPath
import com.shadow.allthings.automation.TouchPoint
import com.shadow.allthings.core.CapabilityGuard

/**
 * 毫秒级反射快通道（小脑）真实接线：
 *
 * 屏幕帧（MediaProjection 虚拟屏，ScreenCaptureService 每帧推入）→ 帧内模板匹配定位 →
 * [ReflexLoop] 决策（帧龄/置信度/冷却/节流）→ 无障碍多指手势立即注入。
 *
 * 诚实边界：
 * · 只有用户在「感官控制台」里武装模板、且 reflex_fast 能力卡开启时才会开火，默认关闭；
 * · 只认帧内真实匹配到的图标，匹配不到就什么都不点（绝不按记忆坐标硬点）；
 * · 单帧全流程耗时如实上报（含缩放与匹配），超 30ms 预算会计入 overBudget；
 * · 多指并发由无障碍 GestureDescription 承担（真多指），Shizuku 通道只用于单点 `input` 快路径。
 */
object ReflexRuntime {

    /** 帧处理节流：约 30fps，避免把屏幕流读写拖垮。 */
    private const val MIN_INTERVAL_MS = 33L
    /** 匹配用的最长边：放大匹配精度换延迟，坐标再按比例还原。 */
    private const val MATCH_WIDTH = 480

    private val loop = ReflexLoop()
    private val controller = MultiTouchGestureController()

    @Volatile
    var armed: Boolean = false
        private set

    @Volatile
    private var templates: List<Pair<String, Bitmap>> = emptyList()

    @Volatile
    private var lastFrameAt: Long = 0L

    @Volatile
    private var frames: Int = 0

    @Volatile
    private var pipelineCostMs: Long = -1L

    @Volatile
    private var lastError: String = ""

    fun armedTemplates(): List<String> = templates.map { it.first }

    /** 武装：从模板库挑若干图标作为反射目标；没有模板就如实拒绝武装。 */
    fun arm(store: TemplateStore, names: List<String> = emptyList()): String {
        val picked = store.list().filter { names.isEmpty() || it.name in names }.take(4)
        val loaded = picked.mapNotNull { t -> store.bitmap(t.name)?.let { t.name to it } }
        if (loaded.isEmpty()) {
            armed = false
            templates = emptyList()
            return "武装失败：模板库里没有可用图标截图（先导入按钮/图标图片）"
        }
        templates = loaded
        armed = true
        lastError = ""
        CapabilityGuard.set("reflex_fast", true)
        return "已武装 ${loaded.size} 个模板：${loaded.joinToString("、") { it.first }}（节流 ${MIN_INTERVAL_MS}ms/帧）"
    }

    fun disarm(reason: String = "用户手动关闭") {
        armed = false
        templates = emptyList()
        controller.cancel()
        lastError = reason
    }

    /** 由 ScreenCaptureService 的帧监听同步调用（帧对象由服务缓存持有，回调返回后仍可用）。 */
    fun onFrame(bitmap: Bitmap) {
        if (!armed) return
        if (!CapabilityGuard.isOn("reflex_fast", false)) return
        val started = System.currentTimeMillis()
        if (started - lastFrameAt < MIN_INTERVAL_MS) return
        lastFrameAt = started
        frames++
        val service = AccessibilityBridge.service()
        if (service == null) {
            lastError = "无障碍服务未连接，反射无法注入"
            return
        }
        val cached = templates
        if (cached.isEmpty()) {
            lastError = "没有武装的模板"
            return
        }
        val scale = if (bitmap.width > MATCH_WIDTH) MATCH_WIDTH.toFloat() / bitmap.width else 1f
        val screen = if (scale < 1f) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ReflexRuntime") {
                Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
            }.getOrNull()
        } else bitmap
        if (screen == null) {
            lastError = "帧缩放失败"
            return
        }
        val targets = ArrayList<ReflexTarget>(cached.size)
        try {
            for ((name, tpl) in cached) {
                if (tpl.width >= screen.width || tpl.height >= screen.height) continue
                val hit = TemplateMatcher.match(screen, tpl, threshold = 0.78, maxHits = 1).firstOrNull() ?: continue
                targets.add(
                    ReflexTarget(
                        id = name,
                        label = name,
                        x = (hit.centerX / scale).toInt(),
                        y = (hit.centerY / scale).toInt(),
                        score = hit.score.toFloat(),
                        observedAtMs = started
                    )
                )
            }
        } finally {
            if (screen !== bitmap) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ReflexRuntime") { screen.recycle() }
            }
        }
        pipelineCostMs = System.currentTimeMillis() - started
        val decision = loop.decide(targets, ReflexMode.HOT)
        val target = decision.target ?: return
        val step = MultiTouchStep(
            listOf(
                PointerPath(
                    pointerId = 0,
                    points = listOf(TouchPoint(target.x.toFloat(), target.y.toFloat())),
                    durationMs = 40L
                )
            ),
            "反射点击 ${target.label}"
        )
        val dispatched = controller.dispatch(service, listOf(step)) { ok, message ->
            if (!ok) lastError = message
        }
        if (!dispatched) {
            lastError = controller.lastError ?: "手势未派发"
        } else {
            lastError = ""
        }
    }

    fun status(): String = buildString {
        append(if (armed) "已武装（${templates.size} 个模板）" else "未武装")
        append("｜帧 ${frames} 帧｜最近整帧流水线 ${pipelineCostMs}ms")
        append("｜").append(loop.summary())
        if (lastError.isNotBlank()) append("｜最近问题：").append(lastError)
    }

    fun reset() {
        disarm("已重置")
        loop.reset()
        frames = 0
        pipelineCostMs = -1L
        lastFrameAt = 0L
    }
}
