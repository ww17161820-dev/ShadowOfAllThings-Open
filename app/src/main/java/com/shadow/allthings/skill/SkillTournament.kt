package com.shadow.allthings.skill

import android.content.ContentValues
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.data.AutomationMemoryRepository
import com.shadow.allthings.data.ShadowDb
import kotlin.math.sqrt

data class SkillStat(
    val id: Long,
    val name: String,
    val success: Int = 0,
    val fail: Int = 0,
    val totalMs: Long = 0L
) {
    val uses: Int get() = success + fail
    val winRate: Double get() = if (uses == 0) 0.0 else success.toDouble() / uses
    val avgMs: Long get() = if (uses == 0) 0L else totalMs / uses
}

/**
 * 真实战绩优胜劣汰：按 Wilson 胜率下界与平均耗时排序，低胜率技能自动淘汰/降权。
 * attachDb 后写入加密库 skill_tournament，重启可恢复，并与 ActionChainExecutor / Dreamkeeper 联动。
 */
class SkillTournament(private val db: ShadowDb? = null) {

    private val stats = LinkedHashMap<Long, SkillStat>()
    private var store: ShadowDb? = db

    init { if (db != null) load() }

    fun attachDb(database: ShadowDb, memory: AutomationMemoryRepository?) {
        store = database
        load()
        if (stats.isEmpty() && memory != null) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillTournament") {
                memory.skills().forEach { card ->
                    if (card.successCount + card.failCount > 0) {
                        stats[card.id] = SkillStat(
                            card.id, card.name, card.successCount, card.failCount,
                            card.avgMs.toLong() * (card.successCount + card.failCount)
                        )
                    }
                }
            }
        }
    }

    private fun load() {
        val d = store ?: return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillTournament") {
            stats.clear()
            d.rows("SELECT id, name, success, fail, total_ms FROM skill_tournament").forEach { r ->
                val id = r.long("id")
                stats[id] = SkillStat(id, r.str("name"), r.int("success"), r.int("fail"), r.long("total_ms"))
            }
        }
    }

    private fun persist(stat: SkillStat) {
        store?.let { d ->
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SkillTournament") {
                d.insert("skill_tournament", ContentValues().apply {
                    put("id", stat.id); put("name", stat.name)
                    put("success", stat.success); put("fail", stat.fail); put("total_ms", stat.totalMs)
                })
            }
        }
    }

    fun record(id: Long, name: String, ok: Boolean, costMs: Long) {
        if (!CapabilityGuard.isOn("skill_tournament")) return
        val old = stats[id] ?: SkillStat(id, name)
        val updated = old.copy(
            name = name.ifBlank { old.name },
            success = old.success + if (ok) 1 else 0,
            fail = old.fail + if (ok) 0 else 1,
            totalMs = old.totalMs + costMs.coerceAtLeast(0)
        )
        stats[id] = updated
        persist(updated)
    }

    /** 按技能名查询稳定 id（静态 9,581 技能库没有自增 id 关联时使用）。 */
    fun nameId(name: String): Long = (name.hashCode().toLong() and 0x7FFFFFFF)

    fun get(id: Long): SkillStat? = stats[id]

    fun getByName(name: String): SkillStat? = stats.values.firstOrNull { it.name == name }

    fun all(): List<SkillStat> = stats.values.toList()

    /** Wilson 95% 置信区间下界，避免 1 次成功就排第一。 */
    fun wilsonLowerBound(success: Int, fail: Int): Double {
        val n = success + fail
        if (n == 0) return 0.0
        val p = success.toDouble() / n
        val z = 1.96
        val denom = 1.0 + z * z / n
        val center = p + z * z / (2.0 * n)
        val margin = z * sqrt((p * (1 - p) + z * z / (4.0 * n)) / n)
        return ((center - margin) / denom).coerceAtLeast(0.0)
    }

    fun score(stat: SkillStat): Double {
        val lower = wilsonLowerBound(stat.success, stat.fail)
        val speedBonus = if (stat.avgMs == 0L) 0.0 else 60_000.0 / (stat.avgMs + 60_000.0) * 0.1
        return lower + speedBonus
    }

    fun rank(): List<SkillStat> = stats.values.sortedByDescending { score(it) }

    fun weak(threshold: Double = 0.25, minUses: Int = 3): List<SkillStat> =
        stats.values.filter { it.uses >= minUses && wilsonLowerBound(it.success, it.fail) < threshold }

    fun pruneIds(threshold: Double = 0.25, minUses: Int = 3): List<Long> =
        weak(threshold, minUses).map { it.id }

    /** Dreamkeeper 夜间复盘用：返回低胜率技能名与建议权重。 */
    fun reviewSummary(): String {
        val weak = weak()
        if (stats.isEmpty()) return "战绩库暂无样本"
        val top = rank().firstOrNull()
        return "战绩 ${stats.size} 项；榜首 ${top?.name ?: "-"}；建议降权/淘汰 ${weak.size} 项" +
            if (weak.isEmpty()) "" else "（${weak.joinToString("、") { it.name }}）"
    }
}
