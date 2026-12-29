package com.shadow.allthings.vision

/**
 * 毫秒级反射快通道（Fast Reflex Loop）的决策内核。
 *
 * 纯 Kotlin、无 Android 依赖，可在 JVM 单测里逐条验证节流与拒绝逻辑。
 *
 * 设计铁律：
 * 1. 只消费「新鲜」检测结果：帧龄超过 [maxFrameAgeMs] 一律丢弃，绝不拿旧画面开火；
 * 2. 置信度不够（< [minScore]）不开火；普通模式下只给建议，不自动点；
 * 3. 三重节流：单目标冷却、全局最小间隔、每秒开火上限，避免连点刷屏；
 * 4. 决策自身耗时超过 [budgetMs] 时如实记「超预算」，不把慢路径说成毫秒级；
 * 5. 绝不在无目标时编造坐标 —— 返回 fired=false 并写明原因。
 */
enum class ReflexMode(val label: String) {
    HOT("高频模式（自动开火）"),
    NORMAL("普通模式（仅建议）"),
    OFF("关闭")
}

/** 一次检测出的候选目标（屏幕原生像素坐标）。 */
data class ReflexTarget(
    val id: String,
    val label: String,
    val x: Int,
    val y: Int,
    val score: Float,
    val observedAtMs: Long
)

data class ReflexDecision(
    val fired: Boolean,
    val target: ReflexTarget?,
    val costMs: Long,
    val reason: String
)

class ReflexLoop(
    val budgetMs: Long = 30L,
    val maxFrameAgeMs: Long = 220L,
    val cooldownMs: Long = 320L,
    val minGapMs: Long = 90L,
    val minScore: Float = 0.55f,
    val maxFiresPerSecond: Int = 6,
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    private val cooldowns = HashMap<String, Long>()
    private val fireStamps = java.util.ArrayDeque<Long>()
    private var lastFireAt: Long = 0L

    @Volatile
    var fires: Int = 0
        private set

    @Volatile
    var rejects: Int = 0
        private set

    @Volatile
    var overBudget: Int = 0
        private set

    @Volatile
    var lastCostMs: Long = -1L
        private set

    @Volatile
    var lastReason: String = "尚未启动"
        private set

    @Volatile
    var lastLabel: String = ""
        private set

    fun decide(targets: List<ReflexTarget>, mode: ReflexMode): ReflexDecision {
        val started = now()
        if (mode == ReflexMode.OFF) return refuse(started, "反射通道已关闭")
        val fresh = targets.filter {
            started - it.observedAtMs <= maxFrameAgeMs && it.score >= minScore
        }
        if (fresh.isEmpty()) {
            return refuse(
                started,
                if (targets.isEmpty()) "本帧没有任何候选目标"
                else "候选 ${targets.size} 个全部过期或置信不足（阈值 $minScore）"
            )
        }
        val best = fresh.maxWithOrNull(compareBy({ it.score }, { it.observedAtMs }))!!
        if (mode == ReflexMode.NORMAL) {
            return refuse(started, "普通模式只给建议不自动开火：${best.label} @(${best.x},${best.y})", counted = false)
        }
        if (lastFireAt > 0L && started - lastFireAt < minGapMs) {
            return refuse(started, "全局节流：距上次开火 ${started - lastFireAt}ms < ${minGapMs}ms")
        }
        val until = cooldowns[best.id] ?: 0L
        if (started < until) {
            return refuse(started, "「${best.label}」冷却中（剩 ${until - started}ms）")
        }
        while (fireStamps.isNotEmpty() && started - fireStamps.peekFirst() > 1000L) {
            fireStamps.removeFirst()
        }
        if (fireStamps.size >= maxFiresPerSecond) {
            return refuse(started, "每秒开火已达上限 $maxFiresPerSecond")
        }
        fireStamps.addLast(started)
        lastFireAt = started
        cooldowns[best.id] = started + cooldownMs
        fires++
        val cost = now() - started
        lastCostMs = cost
        lastLabel = best.label
        lastReason = if (cost > budgetMs) {
            overBudget++
            "已开火但决策耗时 ${cost}ms 超预算 ${budgetMs}ms（如实记账，不美化）"
        } else {
            "开火 ${best.label} @(${best.x},${best.y}) 决策 ${cost}ms"
        }
        return ReflexDecision(true, best, cost, lastReason)
    }

    private fun refuse(started: Long, reason: String, counted: Boolean = true): ReflexDecision {
        if (counted) rejects++
        lastReason = reason
        val cost = now() - started
        lastCostMs = cost
        return ReflexDecision(false, null, cost, reason)
    }

    fun reset() {
        cooldowns.clear()
        fireStamps.clear()
        lastFireAt = 0L
        fires = 0
        rejects = 0
        overBudget = 0
        lastCostMs = -1L
        lastLabel = ""
        lastReason = "已重置"
    }

    fun summary(): String =
        "反射开火 $fires 次｜拒绝 $rejects 次｜超预算 $overBudget 次｜" +
            "最近决策 ${lastCostMs}ms｜最近：$lastReason"
}
