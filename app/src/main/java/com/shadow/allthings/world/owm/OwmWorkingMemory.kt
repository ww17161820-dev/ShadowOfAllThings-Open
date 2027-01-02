package com.shadow.allthings.world.owm

import kotlin.math.exp

/** 工作记忆里的一条：种类、键、给人看的内容、强度、最近一次被激活的时刻。 */
data class WorkingItem(
    val kind: String,
    val key: String,
    val text: String,
    val strength: Double,
    val at: Long
)

/**
 * 工作记忆（对照 Soar 的 working memory / ACT-R 的激活缓冲）：
 * 只装「此刻正在干什么」——当前目标、当前界面类、最近几步动作与成败，容量固定 7 项（Miller 上限）。
 *
 *  · 每次触碰强度 +1，按 [tauMs]（默认 10 分钟）指数衰减，久不用的自然掉出；
 *  · 容量满了淘汰当前激活最低的一项，不淘汰目标；
 *  · 给「回忆」用：刚在这类界面做成功过的动作，可以马上再用（单次成功也作数，但只标 recall，不冒充校准预测）。
 */
class OwmWorkingMemory(
    private val capacity: Int = CAPACITY,
    private val tauMs: Long = 10L * 60 * 1000
) {

    private val items = LinkedHashMap<String, WorkingItem>()

    private fun idOf(kind: String, key: String) = "$kind|$key"

    /** 当前激活：强度 × 时间衰减。 */
    fun activation(item: WorkingItem, now: Long): Double {
        val age = (now - item.at).coerceAtLeast(0L)
        return item.strength * exp(-age.toDouble() / tauMs.toDouble())
    }

    @Synchronized
    fun push(kind: String, key: String, text: String, now: Long = System.currentTimeMillis()): WorkingItem? {
        if (kind.isBlank() || key.isBlank()) return null
        val id = idOf(kind, key)
        val old = items[id]
        val next = if (old == null) {
            WorkingItem(kind, key, text, 1.0, now)
        } else {
            WorkingItem(kind, key, text, (old.strength + 1.0).coerceAtMost(MAX_STRENGTH), now)
        }
        items.remove(id)
        items[id] = next
        if (items.size > capacity) evict(now)
        return next
    }

    private fun evict(now: Long) {
        val victim = items.values
            .filter { it.kind != KIND_GOAL }
            .minWithOrNull(
                compareBy<WorkingItem> { activation(it, now) }.thenBy { it.at }
            ) ?: items.values.minByOrNull { activation(it, now) } ?: return
        items.remove(idOf(victim.kind, victim.key))
    }

    @Synchronized
    fun get(kind: String, key: String): WorkingItem? = items[idOf(kind, key)]

    /** 某一类条目按当前激活从高到低。 */
    @Synchronized
    fun items(kind: String, now: Long = System.currentTimeMillis()): List<WorkingItem> =
        items.values.filter { it.kind == kind }.sortedByDescending { activation(it, now) }

    /** 设定当前目标（同一时间只认一个目标；换目标时旧的被顶掉）。 */
    @Synchronized
    fun setGoal(goal: String, now: Long = System.currentTimeMillis()): WorkingItem? {
        val text = goal.trim().take(80)
        if (text.isBlank()) return null
        // 旧目标全部让位
        items.keys.filter { it.startsWith("$KIND_GOAL|") }.forEach { items.remove(it) }
        return push(KIND_GOAL, "current", text, now)
    }

    @Synchronized
    fun goal(): String? = items.values.firstOrNull { it.kind == KIND_GOAL }?.text

    /**
     * 回忆：刚在这类界面上做成功过的动作（激活最高的一个）。
     * 只返回 [minActivation] 以上的，太淡了就不算记得。
     */
    @Synchronized
    fun recentSuccess(cls: String, now: Long = System.currentTimeMillis(), minActivation: Double = 0.5): String? {
        if (cls.isBlank()) return null
        return items.values
            .filter { it.kind == KIND_ACTION && it.key.endsWith("|$cls") && it.text.startsWith(OK_MARK) }
            .filter { activation(it, now) >= minActivation }
            .maxByOrNull { activation(it, now) }
            ?.key?.substringBefore('|')
            ?.takeIf { it.isNotBlank() }
    }

    /** 最近一步动作是在这类界面上失败了？（用于别在同一个坑里连踩） */
    @Synchronized
    fun lastFailed(cls: String, action: String, now: Long = System.currentTimeMillis(), minActivation: Double = 0.4): Boolean {
        if (cls.isBlank() || action.isBlank()) return false
        val it = items[idOf(KIND_ACTION, "$action|$cls")] ?: return false
        return activation(it, now) >= minActivation && it.text.startsWith(FAIL_MARK)
    }

    /** 清掉激活太低的条目（等价于「忘了」）。 */
    @Synchronized
    fun prune(now: Long = System.currentTimeMillis(), floor: Double = 0.05): Int {
        val dead = items.values.filter { activation(it, now) < floor }.map { idOf(it.kind, it.key) }
        dead.forEach { items.remove(it) }
        return dead.size
    }

    @Synchronized
    fun clear() = items.clear()

    @Synchronized
    fun size(): Int = items.size

    /**
     * 一句话上下文（给对话/规划当「它此刻记得什么」）：
     * 「目标：… | 当前：<界面类> | 最近：tap_搜索 ✓、tap_设置 ✗」
     */
    @Synchronized
    fun contextText(now: Long = System.currentTimeMillis(), recentLimit: Int = 3): String {
        val parts = ArrayList<String>(3)
        goal()?.let { parts.add("目标：$it") }
        items(KIND_SCREEN, now).firstOrNull()?.let { parts.add("当前：${it.text}") }
        val recent = items(KIND_ACTION, now).take(recentLimit.coerceAtLeast(1)).joinToString("、") {
            val action = it.key.substringBefore('|')
            val flag = if (it.text.startsWith(OK_MARK)) "✓" else "✗"
            "$action $flag"
        }
        if (recent.isNotBlank()) parts.add("最近：$recent")
        return parts.joinToString(" | ")
    }

    companion object {
        const val CAPACITY = 7
        const val MAX_STRENGTH = 4.0
        const val KIND_GOAL = "goal"
        const val KIND_SCREEN = "screen"
        const val KIND_ACTION = "action"
        const val OK_MARK = "✓ "
        const val FAIL_MARK = "✗ "
    }
}
