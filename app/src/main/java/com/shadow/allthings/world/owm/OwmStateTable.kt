package com.shadow.allthings.world.owm

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 状态表的一条迁移边：状态(哈希+原语签名) + 动作 → 下一状态。 */
data class OwmEdge(
    val pkg: String,
    val from: String,
    val sig: String,
    val action: String,
    val to: String,
    val success: Int = 0,
    val failure: Int = 0,
    val lastSeen: Long = 0L
) {
    val key: String get() = "$pkg|$from|$sig|$action"
    val total: Int get() = success + failure
}

/** 一次预测的结果（abstained=true 表示"不确定，别硬猜"）。 */
data class OwmPrediction(
    val action: String? = null,
    val target: String? = null,
    val confidence: Double = 0.0,
    val abstained: Boolean = true,
    val reason: String = "",
    val samples: Int = 0,
    val alternatives: List<String> = emptyList(),
    val composite: String? = null
)

/**
 * 情景记忆表：`(包名, 状态哈希, 原语签名, 动作) → 下一状态哈希`。
 *
 *  · 可写、可淘汰：30 天 TTL + 上限 LRU，防止无限增长把检索拖死；
 *  · 可落盘、可回滚：旧文件自动留 .bak；
 *  · 可合并导入：外部给一份 JSON 就能增量更新（[mergeJson]）。
 */
class OwmStateTable(
    private val store: File? = null,
    private val maxEntries: Int = 20_000,
    private val ttlMs: Long = 30L * 24 * 3600 * 1000
) {

    private val edges = LinkedHashMap<String, OwmEdge>()

    init {
        store?.takeIf { it.isFile }?.let { f ->
            runCatching { f.readText() }.getOrNull()?.let { loadJson(it) }
        }
    }

    @Synchronized
    fun record(
        pkg: String,
        from: String,
        sig: String,
        action: String,
        to: String,
        ok: Boolean,
        now: Long = System.currentTimeMillis()
    ): OwmEdge? {
        if (pkg.isBlank() || from.isBlank() || to.isBlank() || action.isBlank()) return null
        val key = "$pkg|$from|$sig|$action"
        val old = edges[key]
        val merged = if (old == null) {
            OwmEdge(
                pkg, from, sig, action, to,
                success = if (ok) 1 else 0,
                failure = if (ok) 0 else 1,
                lastSeen = now
            )
        } else {
            old.copy(
                to = if (ok) to else old.to,
                success = old.success + if (ok) 1 else 0,
                failure = old.failure + if (ok) 0 else 1,
                lastSeen = now
            )
        }
        edges[key] = merged
        prune(now)
        return merged
    }

    @Synchronized
    fun edge(pkg: String, from: String, sig: String, action: String): OwmEdge? =
        edges["$pkg|$from|$sig|$action"]

    /** 预测下一步：按校准后的置信度排序，最高分仍低于门限就弃权。 */
    @Synchronized
    fun predict(
        pkg: String,
        from: String,
        sig: String,
        action: String?,
        confidence: OwmConfidence,
        now: Long = System.currentTimeMillis()
    ): OwmPrediction {
        val cands = edges.values.filter { e ->
            e.pkg == pkg && e.from == from &&
                (sig.isEmpty() || e.sig == sig) &&
                (action == null || e.action == action)
        }
        if (cands.isEmpty()) {
            return OwmPrediction(reason = "状态表里没有这个状态，需探索或问用户", abstained = true)
        }
        val ranked = cands
            .map { it to confidence.decide(it.success, it.failure) }
            .sortedByDescending { it.second.confidence }
        val (best, dec) = ranked.first()
        val alts = ranked.drop(1)
            .filter { !it.second.abstained }
            .map { it.first.to }
            .distinct()
            .take(3)
        return OwmPrediction(
            action = best.action,
            target = if (dec.abstained) null else best.to,
            confidence = dec.confidence,
            abstained = dec.abstained,
            reason = dec.reason,
            samples = best.total,
            alternatives = alts
        )
    }

    fun size(): Int = edges.size

    /** 遗忘曲线：越常复习（成功/失败次数多）衰减越慢，越久没碰衰减越快。 */
    fun retention(edge: OwmEdge, now: Long): Double {
        val ageDays = (now - edge.lastSeen).coerceAtLeast(0L) / 86_400_000.0
        val strength = 1.0 + 2.0 * edge.success + 0.5 * edge.failure
        return kotlin.math.exp(-ageDays / strength)
    }

    /**
     * 主动遗忘（L3）：按"留存量 × 重要度"淘汰，而不是只按时间一刀切。
     * 一次性偶然成功的边很快淡出，常用习惯能活很久；一天内的新边不动。
     */
    @Synchronized
    fun forget(now: Long, floor: Double = 0.05): Int {
        val before = edges.size
        edges.entries.removeAll { (_, e) ->
            val age = now - e.lastSeen
            if (age <= DAY_MS) return@removeAll false
            val importance = retention(e, now) * (0.5 + e.success.toDouble() / maxOf(1, e.total))
            importance < floor
        }
        return before - edges.size
    }

    /** 目标规划：在当前状态表里 BFS 找一条到目标状态的已知动作序列（找不到返回 null → 去探索）。 */
    @Synchronized
    fun plan(pkg: String, from: String, target: String, maxHops: Int = 8): List<OwmEdge>? {
        if (from == target) return emptyList()
        if (maxHops <= 0) return null
        val out = HashMap<String, MutableList<OwmEdge>>()
        for (e in edges.values) if (e.pkg == pkg) out.getOrPut(e.from) { ArrayList() }.add(e)
        val queue = ArrayDeque<Pair<String, List<OwmEdge>>>()
        val seen = HashSet<String>()
        queue.add(from to emptyList())
        seen.add(from)
        while (queue.isNotEmpty()) {
            val (fp, path) = queue.removeFirst()
            if (path.size >= maxHops) continue
            for (e in out[fp].orEmpty()) {
                if (!seen.add(e.to)) continue
                val next = path + e
                if (e.to == target) return next
                queue.add(e.to to next)
            }
        }
        return null
    }

    fun states(): Int = edges.values.map { it.pkg + "|" + it.from }.distinct().size

    @Synchronized
    fun stats(): Map<String, Int> = mapOf("entries" to edges.size, "states" to states())

    /** TTL 过期清理 + 超上限按最近使用淘汰。 */
    private fun prune(now: Long) {
        if (ttlMs > 0) edges.entries.removeAll { now - it.value.lastSeen > ttlMs }
        if (edges.size <= maxEntries) return
        val sorted = edges.entries.sortedByDescending { it.value.lastSeen }
        edges.clear()
        sorted.take(maxEntries).forEach { edges[it.key] = it.value }
    }

    @Synchronized
    fun clear() = edges.clear()

    /** 导出全部迁移边（供备份/同步）。 */
    @Synchronized
    fun export(): String = JSONObject().apply {
        put("version", 1)
        put("edges", JSONArray().also { arr ->
            edges.values.forEach { e ->
                arr.put(JSONObject().apply {
                    put("pkg", e.pkg); put("from", e.from); put("sig", e.sig); put("action", e.action)
                    put("to", e.to); put("s", e.success); put("f", e.failure); put("t", e.lastSeen)
                })
            }
        })
    }.toString()

    /** 整体加载（覆盖内存表）；非法 JSON 不改状态。 */
    @Synchronized
    fun loadJson(json: String): Boolean = runCatching {
        val o = JSONObject(json)
        val arr = o.optJSONArray("edges") ?: return false
        val next = LinkedHashMap<String, OwmEdge>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val edge = OwmEdge(
                e.optString("pkg"), e.optString("from"), e.optString("sig"), e.optString("action"),
                e.optString("to"), e.optInt("s", 0).coerceAtLeast(0), e.optInt("f", 0).coerceAtLeast(0),
                e.optLong("t", 0L)
            )
            if (edge.pkg.isBlank() || edge.from.isBlank() || edge.action.isBlank() || edge.to.isBlank()) continue
            next[edge.key] = edge
        }
        edges.clear()
        edges.putAll(next)
        true
    }.getOrDefault(false)

    /** 增量合并导入：同键累加统计并取更新的目标；返回合并条数，非法返回 -1。 */
    @Synchronized
    fun mergeJson(json: String): Int = runCatching {
        val arr = JSONObject(json).optJSONArray("edges") ?: return -1
        var merged = 0
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val pkg = e.optString("pkg"); val from = e.optString("from")
            val sig = e.optString("sig"); val action = e.optString("action"); val to = e.optString("to")
            if (pkg.isBlank() || from.isBlank() || action.isBlank() || to.isBlank()) continue
            val key = "$pkg|$from|$sig|$action"
            val old = edges[key]
            val mergedEdge = if (old == null) {
                OwmEdge(pkg, from, sig, action, to, e.optInt("s", 0).coerceAtLeast(0), e.optInt("f", 0).coerceAtLeast(0), e.optLong("t", 0L))
            } else {
                old.copy(
                    to = if (e.optInt("s", 0) > 0) to else old.to,
                    success = old.success + e.optInt("s", 0).coerceAtLeast(0),
                    failure = old.failure + e.optInt("f", 0).coerceAtLeast(0),
                    lastSeen = maxOf(old.lastSeen, e.optLong("t", 0L))
                )
            }
            edges[key] = mergedEdge
            merged++
        }
        merged
    }.getOrElse { -1 }

    @Synchronized
    fun save(): Boolean {
        val f = store ?: return false
        return runCatching {
            val dir = f.absoluteFile.parentFile
            dir?.mkdirs()
            if (f.isFile) f.copyTo(File(dir, f.name + ".bak"), overwrite = true)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(export())
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                f.writeText(export())
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun load(): Boolean {
        val f = store ?: return false
        if (!f.isFile) return false
        return runCatching { f.readText() }.getOrNull()?.let { loadJson(it) } ?: false
    }

    companion object {
        private const val DAY_MS = 86_400_000L
    }
}
