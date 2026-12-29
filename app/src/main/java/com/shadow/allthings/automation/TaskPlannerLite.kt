package com.shadow.allthings.automation

/**
 * 端侧确定性轻量规划器（对齐 Mobile-Agent-v3.5 的 Manager 角色，但只做规则推演）：
 * 把一句口语拆成 3~8 个子目标，失败后按预算重规划，绝不无限重试。
 *
 * 纯 Kotlin、无 Android 依赖，可直接 JVM 单测。
 */
object TaskPlannerLite {

    data class SubGoal(val index: Int, val text: String)

    /** 连接词优先级：先断「然后/接着/之后」，再断「并且」，逗号最后。 */
    private val SPLIT = Regex("(然后|接着|之后再|再|之后|并且|，|,|；|;)")

    private val CONNECTORS = setOf("然后", "接着", "再", "之后", "之后再", "并且", "，", ",", "；", ";")

    /** 常见开场词，拆完后统一去掉，避免子目标带噪音。 */
    private val LEADING = Regex("^(请|帮我|麻烦|我想要|我要|我想|你)+")

    /**
     * 拆分目标。单句也返回 1 条，调用方不必判空。
     * @param max 最多保留多少个子目标（默认 8），超出的合并到最后一条，避免丢意图。
     */
    fun plan(goal: String, max: Int = 8): List<SubGoal> {
        val text = goal.trim().trimEnd('。', '！', '!', '？', '?')
        if (text.isBlank()) return emptyList()
        val parts = text.split(SPLIT)
            .map { it.trim().replace(LEADING, "").trim() }
            .filter { it.isNotBlank() && it !in CONNECTORS }
        if (parts.isEmpty()) return emptyList()
        val capped = if (parts.size <= max) {
            parts
        } else {
            parts.take(max - 1) + parts.drop(max - 1).joinToString("，")
        }
        return capped.mapIndexed { i, s -> SubGoal(i + 1, s) }
    }

    /** 单步重试预算：最多 2 次（首次 + 2 次重试），超过就换策略/放弃。 */
    fun shouldRetry(attempt: Int): Boolean = attempt < 2

    /** 整条目标的诊断预算：同一子目标最多换 2 条路径，防止死循环。 */
    fun shouldReplan(path: Int): Boolean = path < 2

    /** 给失败诊断用的一句话计划摘要。 */
    fun summarize(goal: String): String {
        val subs = plan(goal)
        if (subs.isEmpty()) return "无有效子目标"
        return subs.joinToString(" → ") { "${it.index}.${it.text.take(24)}" }
    }
}
