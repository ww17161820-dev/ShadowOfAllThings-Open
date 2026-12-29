package com.shadow.allthings.automation

import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import kotlinx.coroutines.delay

/**
 * 自主探索（Explore-and-Learn）：
 * 没命中技能卡时，像真人一样「看界面 → 猜下一步 → 点一下 → 确认有没有变化 → 走进死胡同就返回换条路」。
 *
 * 边界（必须清楚）：
 *  - 只做界面上「已存在的按钮」的尝试，不越权安装、不绕过系统弹窗；
 *  - 遇到应用商店的安装确认，系统弹窗不可被无障碍代点，会把控制权交还机主（返回提示，不假装成功）；
 *  - 最多 [maxPaths] 条路径、[maxSteps] 步，超出即失败，防死循环。
 */
object AutonomousExplorer {

    /** 看起来像「往前走」的词，按优先级排序。 */
    private val FORWARD_WORDS = listOf(
        "下一步", "继续", "开始", "进入", "同意并继续", "同意", "允许", "始终允许",
        "跳过", "我知道了", "知道了", "确定", "确认", "完成", "搜索", "查找",
        "下载", "安装", "打开", "使用", "领取", "立即体验", "关闭广告", "skip", "next", "ok"
    )

    data class Result(
        val success: Boolean,
        val steps: List<ActionStep>,
        val note: String,
        val pathsTried: Int
    )

    /** 纯函数：按「前进词命中 + 经验偏好 + 编号靠前」排序候选，便于单测。 */
    fun rankCandidates(
        items: List<ElementIndex.Item>,
        tried: Set<String> = emptySet(),
        preferred: Set<String> = emptySet()
    ): List<ElementIndex.Item> {
        return items
            .filter { it.element.label !in tried }
            .sortedWith(
                compareByDescending<ElementIndex.Item> { score(it.element.label) }
                    .thenByDescending { if (it.element.label in preferred) 1 else 0 }
                    .thenBy { it.index }
            )
    }

    /** 纯函数：标签命中前进词得高分；无命中按 0 分。 */
    fun score(label: String): Int {
        val lower = label.lowercase()
        var best = 0
        FORWARD_WORDS.forEachIndexed { i, w ->
            if (lower.contains(w)) best = maxOf(best, FORWARD_WORDS.size - i)
        }
        return best
    }

    /**
     * 纯函数：目标是否已达成——目标里的关键词在屏幕上出现即视为到达。
     * 只取长度 ≥2 的中文/英文词，避免「的」「了」这类噪声。
     */
    fun isGoalReached(goal: String, outline: String): Boolean {
        if (outline.isBlank()) return false
        return goalKeywords(goal).any { outline.contains(it, true) }
    }

    fun goalKeywords(goal: String): List<String> {
        val cleaned = goal
            .replace(Regex("请|帮我|我要|我想|然后|接着|一下|这个|那个|软件|应用|打开|点击|搜索|下载|安装"), " ")
        val tokens = cleaned.split(Regex("[\\s，。,.、；;：:]+"))
            .map { it.trim() }
            .filter { it.length >= 2 }
        val out = LinkedHashSet<String>()
        for (t in tokens) {
            out.add(t)
            // 「登录微信」这类复合词补一个尾词，界面上通常只出现「微信」
            if (t.length >= 4) out.add(t.takeLast(2))
        }
        return out.take(8)
    }

    /**
     * 真机探索：每一步先读编号清单，挑最像「前进」的按钮点，点完强校验界面是否变化；
     * 连续 2 次点不动或候选耗尽 → 按返回换路径。
     */
    suspend fun explore(goal: String, maxSteps: Int = 12, maxPaths: Int = 3): Result {
        if (!AccessibilityBridge.isReady()) {
            return Result(false, emptyList(), "无障碍没开，无法自主探索", 0)
        }
        // 1.16.6：先走陌生界面自主探索导航器（控件语义 + 200 图标指纹 + 相对布局 + 失败返回换路 + ui_structures 沉淀）
        val detailed = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousExplorer") {
            AccessibilityBridge.exploreUnknownDetailed(goal, maxSteps, maxPaths)
        }.getOrNull()
        if (detailed != null) {
            val applied = detailed.steps
                .filter { it.changed }
                .map { ActionStep(ActionType.TAP_TEXT, target = it.label) }
            if (detailed.success) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousExplorer") {
                    com.shadow.allthings.memory.MemoryBridge.recordExperience(goal, applied.map { it.target })
                }
            }
            val suffix = if (detailed.learned) "；路径已永久沉淀 ui_structures" else ""
            return Result(detailed.success, applied, detailed.note + suffix, detailed.pathsTried)
        }
        val applied = ArrayList<ActionStep>()
        val preferred = com.shadow.allthings.memory.MemoryBridge.preferred(goal)
        var paths = 0
        for (path in 1..maxPaths) {
            paths = path
            val tried = HashSet<String>()
            var dead = 0
            for (i in 1..maxSteps) {
                val outline = AccessibilityBridge.screenOutline(30)
                if (isGoalReached(goal, outline)) {
                    com.shadow.allthings.memory.MemoryBridge.recordExperience(
                        goal, applied.map { it.target }
                    )
                    return Result(
                        true, applied,
                        "第 $path 条路径跑通，用了 ${applied.size} 步", paths
                    )
                }
                val snap = AccessibilityBridge.snapshot()
                    ?: return Result(false, applied, "读不到屏幕节点", paths)
                val candidates = rankCandidates(ElementIndex.build(snap, 40), tried, preferred)
                val next = candidates.firstOrNull()
                if (next == null || dead >= 2) break

                tried.add(next.element.label)
                val before = AccessibilityBridge.fingerprintNow()
                val (ok, _) = AccessibilityBridge.tapIndex(next.index)
                AccessibilityBridge.awaitUiIdle(900)
                val after = AccessibilityBridge.fingerprintNow()
                val changed = ok && before.isNotEmpty() && after.isNotEmpty() && before != after
                if (changed) {
                    applied.add(ActionStep(ActionType.TAP_TEXT, target = next.element.label))
                    dead = 0
                } else {
                    dead++
                }
                delay(160)
            }
            // 死胡同：退回上一层，换一条路径
            repeat(2) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutonomousExplorer") { AccessibilityBridge.perform(ActionStep(ActionType.BACK)) }
                delay(220)
            }
        }
        return Result(false, applied, "试了 $paths 条路径仍未到达目标，已停手交还", paths)
    }

    /**
     * 多子目标探索：先用 TaskPlannerLite 拆句，再逐个跑。
     * 任一子目标失败立即停手并如实报告卡在第几步，不做「整体成功」的假汇报。
     */
    suspend fun exploreAll(goal: String, maxSteps: Int = 10, maxPaths: Int = 2): Result {
        val subs = TaskPlannerLite.plan(goal)
        if (subs.size <= 1) return explore(goal, maxSteps, maxPaths)
        val applied = ArrayList<ActionStep>()
        for (sub in subs) {
            val r = explore(sub.text, maxSteps, maxPaths)
            applied.addAll(r.steps)
            if (!r.success) {
                return Result(
                    false, applied,
                    "子目标 ${sub.index}/${subs.size}「${sub.text.take(20)}」未完成：${r.note}",
                    r.pathsTried
                )
            }
        }
        return Result(true, applied, "${subs.size} 个子目标全部跑通，共 ${applied.size} 步", subs.size)
    }
}
