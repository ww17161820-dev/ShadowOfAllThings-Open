package com.shadow.allthings.game

import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.vision.HumanTouch
import com.shadow.allthings.vision.TemplateMatcher
import com.shadow.allthings.vision.VisionFrame
import com.shadow.allthings.vision.VisionHub
import kotlinx.coroutines.delay

/**
 * 游戏挂机执行器：画面状态机 + 多轮循环 + 卡死恢复。
 * 只做“看清楚当前场景 → 执行该场景动作”，不做游戏策略学习。
 */
class GameRunner(
    private val plan: GamePlan,
    private val onEvent: (String) -> Unit,
    private val runtime: ShadowRuntime? = null
) {

    @Volatile
    var running: Boolean = true
        private set

    private var lastScene = ""
    private var stuck = 0

    var currentRound: Int = 0
        private set

    fun stop() {
        running = false
    }

    suspend fun run() {
        if (plan.scenes.isEmpty()) {
            onEvent("计划里没有可用场景，请先按格式填写")
            return
        }
        var round = 0
        while (running && round < plan.maxRounds) {
            round++
            currentRound = round
            val frame = VisionHub.readScreen()
            if (frame == null) {
                onEvent("第 $round 轮：截图失败（${VisionHub.lastError ?: "未知原因"}）")
                delay(1500)
                continue
            }
            val detected = detect(frame)
            val scene = detected?.first
            onEvent(
                "第 $round 轮 · 场景：" + (scene?.name ?: "未识别") +
                    if (detected != null) "（匹配度 ${"%.2f".format(detected.second)}）" else ""
            )

            if (plan.goalScene.isNotBlank() && scene?.name == plan.goalScene) {
                onEvent("已到达目标场景「${plan.goalScene}」，停止挂机")
                return
            }

            if (scene == null) {
                onEvent("场景未识别，尝试关闭弹窗/返回恢复")
                recover()
                delay(1200)
                continue
            }

            if (scene.name == lastScene) {
                stuck++
            } else {
                stuck = 0
                lastScene = scene.name
            }

            if (stuck >= plan.stuckRounds) {
                onEvent("连续 $stuck 轮停在「${scene.name}」，判定卡死，执行恢复")
                recover()
                stuck = 0
                delay(1000)
                continue
            }

            for (action in scene.actions) {
                if (!running) break
                if (!perform(action)) onEvent("动作未成功：$action")
                delay(280)
            }
            delay(plan.intervalMs)
        }
        onEvent(if (!running) "已手动停止挂机" else "达到最大轮数 ${plan.maxRounds}，结束")
    }

    /** 关键词优先，其次多尺度图标匹配；返回场景与匹配度。 */
    private fun detect(frame: VisionFrame): Pair<GameScene, Double>? {
        for (scene in plan.scenes) {
            if (scene.keywords.any { frame.contains(it) }) return scene to 1.0
        }
        var best: GameScene? = null
        var bestScore = 0.0
        val bitmap = VisionHub.latestBitmap ?: return null
        for (scene in plan.scenes) {
            for (name in scene.templates) {
                val template = runtime?.templates?.bitmap(name) ?: continue
                val hit = TemplateMatcher.matchMultiScale(
                    bitmap, template, threshold = 0.70, maxHits = 1
                ).firstOrNull() ?: continue
                if (hit.score > bestScore) {
                    bestScore = hit.score
                    best = scene
                }
            }
        }
        return best?.let { it to bestScore }
    }

    private suspend fun perform(raw: String): Boolean {
        val action = raw.trim()
        val lower = action.lowercase()
        return when {
            lower.startsWith("tap:") -> VisionHub.tapText(action.substringAfter(':').trim()).ok
            lower.startsWith("img:") -> VisionHub.tapTemplate(action.substringAfter(':').trim()).ok
            lower.startsWith("wait:") -> {
                delay((action.substringAfter(':').trim().toLongOrNull() ?: 800L).coerceIn(0, 30_000))
                true
            }
            lower == "back" -> AccessibilityBridge.service()?.globalBack() ?: false
            lower == "home" -> AccessibilityBridge.service()?.globalHome() ?: false
            lower == "dismiss" -> dismissPopup()
            lower.startsWith("swipe:") -> swipe(action.substringAfter(':').trim())
            else -> {
                onEvent("无法识别的动作：$action")
                false
            }
        }
    }

    private suspend fun swipe(spec: String): Boolean {
        val parts = spec.split(',').mapNotNull { it.trim().toIntOrNull() }
        val dx = parts.getOrNull(0) ?: 0
        val dy = parts.getOrNull(1) ?: -500
        val frame = VisionHub.latestFrame
        val width = frame?.width ?: VisionHub.latestBitmap?.width ?: 1080
        val height = frame?.height ?: VisionHub.latestBitmap?.height ?: 1920
        val service = AccessibilityBridge.service() ?: return false
        val path = HumanTouch.swipePath(
            width * 0.5f, height * 0.62f,
            width * 0.5f + dx, height * 0.62f + dy
        )
        return service.swipe(path[0], path[1], path[2], path[3], 320)
    }

    /** 关闭常见弹窗；只点“关闭/取消/跳过”这类安全词，绝不点“确定/购买”。 */
    private suspend fun dismissPopup(frame: VisionFrame? = null): Boolean {
        val target = frame ?: VisionHub.readScreen() ?: return false
        for (keyword in CLOSE_WORDS) {
            if (!target.contains(keyword)) continue
            val result = VisionHub.tapText(keyword)
            if (result.ok) {
                onEvent("已关闭弹窗「$keyword」")
                return true
            }
        }
        return false
    }

    private suspend fun recover(): Boolean {
        val frame = VisionHub.readScreen()
        if (frame != null && dismissPopup(frame)) {
            delay(600)
            return true
        }
        val service = AccessibilityBridge.service() ?: return false
        service.globalBack()
        delay(800)
        val afterBack = VisionHub.readScreen()
        if (afterBack != null && dismissPopup(afterBack)) return true
        return false
    }

    companion object {
        private val CLOSE_WORDS = listOf("关闭", "取消", "跳过", "知道了", "我知道了", "×", "✕", "不再提示")
    }
}
