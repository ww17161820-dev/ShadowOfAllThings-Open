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
    val lastSeen: Long = 0L,
    /** 从没成功过时被判"不知道"的次数（失败累积）。 */
    val unknown: Int = 0,
    /** 成功之后连续失败的次数（一次成功就清零）。 */
    val streakFail: Int = 0,
    /** 方式变了：做对过的路被连续证伪，退回"不知道"，等重新学会。 */
    val stale: Boolean = false,
    /**
     * ACT-R 式基础激活（对照 ACT-R 的 base-level activation）：每次实践 +1，随时间指数衰减；
     * 越常用越牢、久不用变淡（只影响排序/加固判断，不影响"做对过永久保留"）。
     */
    val strength: Double = 0.0,
    /** 上次结算强度的时刻。 */
    val strengthAt: Long = 0L,
    /** 巩固（对照 ACT-R 产生式编译/Soar chunking）：多次做对且未被证伪，进长期记忆，不再随时间衰减。 */
    val consolidated: Boolean = false
) {
    val key: String get() = "$pkg|$from|$sig|$action"
    val total: Int get() = success + failure

    /** 做对过一次且没被证伪 = "知道"，永久生效，不随时间遗忘。 */
    val known: Boolean get() = success > 0 && !stale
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
    val composite: String? = null,
    /** 是否来自"原型规则"（跨界面抽象出来的类级经验），而不是某个具体界面的精确记录。 */
    val generalized: Boolean = false,
    /** 原型规则的目标界面类（预测"会到哪一类界面"；精确目标指纹未知时为 null）。 */
    val toClass: String? = null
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
    private val ttlMs: Long = 30L * 24 * 3600 * 1000,
    /** 强度衰减时间常数：默认 7 天，约一周衰减到 1/e。 */
    private val strengthTauMs: Long = 7L * 24 * 3600 * 1000
) {

    private val edges = LinkedHashMap<String, OwmEdge>()

    /** 本表边是在哪个词典（知识）指纹下验证的；词典换版 → 旧结论退回"不知道"待重新验证。 */
    @Volatile
    var lexSha: String = ""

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
        // 先按时间把旧强度衰减到现在，再加这一次实践（ACT-R 式基础激活累积）
        val baseStrength = old?.let { activation(it, now) } ?: 0.0
        val nextStrength = baseStrength + 1.0
        val merged = if (old == null) {
            OwmEdge(
                pkg = pkg, from = from, sig = sig, action = action, to = to,
                success = if (ok) 1 else 0,
                failure = if (ok) 0 else 1,
                lastSeen = now,
                unknown = if (ok) 0 else 1,
                streakFail = if (ok) 0 else 1,
                strength = nextStrength,
                strengthAt = now,
                consolidated = false
            )
        } else {
            val streak = if (ok) 0 else old.streakFail + 1
            val nextSuccess = old.success + if (ok) 1 else 0
            val nextStale = if (ok) false else (old.stale || (old.success > 0 && streak >= INVALIDATE_AFTER))
            OwmEdge(
                pkg = old.pkg, from = old.from, sig = old.sig, action = old.action,
                // 成功才更新目标；失败保留最后一次做对时的目标
                to = if (ok) to else old.to,
                success = nextSuccess,
                failure = old.failure + if (ok) 0 else 1,
                lastSeen = now,
                // 从没成功过时，失败算"又确认了一次不知道"；做过对的失败不算
                unknown = if (!ok && old.success == 0) old.unknown + 1 else old.unknown,
                streakFail = streak,
                // 做对过的路连续失败到阈值 = 方式变了 → 退回"不知道"；再成功一次立刻恢复"知道"
                stale = nextStale,
                strength = nextStrength,
                strengthAt = now,
                // 做对到阈值且没被证伪 → 巩固进长期记忆
                consolidated = !nextStale && nextSuccess >= CONSOLIDATE_AFTER
            )
        }
        edges[key] = merged
        prune(now)
        return merged
    }

    /**
     * 当前强度（ACT-R 式激活）：已巩固的边保持恒定（长期记忆不衰减），其余按 strengthTauMs 指数衰减。
     * 只用于排序、提示与"还新不新"的展示；"做对过"的边永不因强度低被删除。
     */
    fun activation(edge: OwmEdge, now: Long): Double {
        if (edge.strength <= 0.0) return 0.0
        if (edge.consolidated) return edge.strength
        val age = (now - edge.strengthAt).coerceAtLeast(0L)
        return edge.strength * kotlin.math.exp(-age.toDouble() / strengthTauMs.toDouble())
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
            e.pkg == pkg && e.from == from && !e.stale &&
                (sig.isEmpty() || e.sig == sig) &&
                (action == null || e.action == action)
        }
        if (cands.isEmpty()) {
            return OwmPrediction(reason = "状态表里没有这个状态（或方式已变），需探索或问用户", abstained = true)
        }
        val ranked = cands
            .map { it to confidence.decide(it.success, it.failure) }
            .sortedWith(
                compareBy<Pair<OwmEdge, ConfidenceDecision>>(
                    { -it.second.confidence },
                    { -activation(it.first, now) },
                    { -it.first.lastSeen }
                )
            )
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

    /** 遗忘曲线：越常复习（成功/失败次数多）衰减越慢，越久没碰衰减越快（仅用于参考/统计，不再用于删除做对过的边）。 */
    fun retention(edge: OwmEdge, now: Long): Double {
        val ageDays = (now - edge.lastSeen).coerceAtLeast(0L) / 86_400_000.0
        val strength = 1.0 + 2.0 * edge.success + 0.5 * edge.failure
        return kotlin.math.exp(-ageDays / strength)
    }

    /**
     * 遗忘（L3）：按「做对过没有、还知不知道」清理，不看时间淡出成功经验。
     *  · 知道（做对过且没被证伪）：**永久保留**，不做时间衰减；
     *  · 方式变了（stale，做对过但后来连续失败）：退回"不知道"，长期没再验证才清掉；
     *  · 从没做对过：反复确认不知道（unknown ≥ 2）且长期未验证的边才清掉，留给探索。
     */
    @Synchronized
    fun forget(now: Long, @Suppress("UNUSED_PARAMETER") floor: Double = 0.05): Int {
        val before = edges.size
        edges.entries.removeAll { (_, e) ->
            val age = now - e.lastSeen
            if (age <= DAY_MS) return@removeAll false
            when {
                e.known -> false
                e.stale -> age > UNKNOWN_TTL_MS
                else -> e.unknown >= UNKNOWN_FORGET_HITS && age > UNKNOWN_TTL_MS
            }
        }
        return before - edges.size
    }

    /**
     * 知识更新（词典/知识镜像换版）：分类定义变了，之前"做对过"的结论统一退回"不知道"，
     * 等按新知识重新验证；成功率等历史数据保留不删（重新验证时接着累计）。
     */
    @Synchronized
    fun invalidateAllOnKnowledgeChange(): Int {
        var n = 0
        for (k in edges.keys.toList()) {
            val e = edges[k] ?: continue
            if (e.known) {
                edges[k] = e.copy(stale = true)
                n++
            }
        }
        return n
    }

    /** 目标规划：在当前状态表里 BFS 找一条到目标状态的已知动作序列（找不到返回 null → 去探索）。 */
    @Synchronized
    fun plan(pkg: String, from: String, target: String, maxHops: Int = 8): List<OwmEdge>? {
        if (from == target) return emptyList()
        if (maxHops <= 0) return null
        val out = HashMap<String, MutableList<OwmEdge>>()
        for (e in edges.values) if (e.pkg == pkg && !e.stale) out.getOrPut(e.from) { ArrayList() }.add(e)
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

    /** 最近学到/验证过的已知迁移（按最近实践时间倒序），供生命舱展示"它现在会什么"。 */
    @Synchronized
    fun recentKnown(limit: Int = 5): List<OwmEdge> =
        edges.values.filter { it.known }.sortedByDescending { it.lastSeen }.take(limit.coerceAtLeast(1))

    fun states(): Int = edges.values.map { it.pkg + "|" + it.from }.distinct().size

    @Synchronized
    fun stats(): Map<String, Int> = mapOf(
        "entries" to edges.size,
        "states" to states(),
        "known" to edges.values.count { it.known },
        "unknown" to edges.values.count { !it.known && !it.stale },
        "stale" to edges.values.count { it.stale },
        "consolidated" to edges.values.count { it.consolidated }
    )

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
        put("lexSha", lexSha)
        put("edges", JSONArray().also { arr ->
            edges.values.forEach { e ->
                arr.put(JSONObject().apply {
                    put("pkg", e.pkg); put("from", e.from); put("sig", e.sig); put("action", e.action)
                    put("to", e.to); put("s", e.success); put("f", e.failure); put("t", e.lastSeen)
                    put("u", e.unknown)
                    put("st", e.strength); put("sta", e.strengthAt); put("c", e.consolidated)
                })
            }
        })
    }.toString()

    /** 整体加载（覆盖内存表）；非法 JSON 不改状态。 */
    @Synchronized
    fun loadJson(json: String): Boolean = runCatching {
        val o = JSONObject(json)
        val arr = o.optJSONArray("edges") ?: return false
        lexSha = o.optString("lexSha", lexSha)
        val next = LinkedHashMap<String, OwmEdge>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val sCount = e.optInt("s", 0).coerceAtLeast(0)
            val fCount = e.optInt("f", 0).coerceAtLeast(0)
            val t = e.optLong("t", 0L)
            val stale = e.optBoolean("stale", false)
            // 旧版本文件没有强度字段：按成败次数回填（成功 1.0 / 失败 0.25），时间记在 lastSeen
            val rawStrength = e.optDouble("st", Double.NaN)
            val strength = if (rawStrength.isNaN()) sCount + 0.25 * fCount else rawStrength.coerceAtLeast(0.0)
            val strengthAt = if (e.has("sta")) e.optLong("sta", t) else t
            val consolidated = e.optBoolean("c", sCount >= CONSOLIDATE_AFTER && !stale)
            val edge = OwmEdge(
                e.optString("pkg"), e.optString("from"), e.optString("sig"), e.optString("action"),
                e.optString("to"), sCount, fCount, t, e.optInt("u", 0).coerceAtLeast(0),
                e.optInt("sf", 0).coerceAtLeast(0), stale,
                strength, strengthAt, consolidated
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
            val addS = e.optInt("s", 0).coerceAtLeast(0)
            val addF = e.optInt("f", 0).coerceAtLeast(0)
            val inTime = e.optLong("t", 0L)
            val inStrength = e.optDouble("st", Double.NaN).let {
                if (it.isNaN()) addS + 0.25 * addF else it.coerceAtLeast(0.0)
            }
            val inConsolidated = e.optBoolean("c", false) || (addS >= CONSOLIDATE_AFTER && !e.optBoolean("stale", false))
            val mergedEdge = if (old == null) {
                OwmEdge(
                    pkg = pkg, from = from, sig = sig, action = action, to = to,
                    success = addS,
                    failure = addF,
                    lastSeen = inTime,
                    unknown = e.optInt("u", 0).coerceAtLeast(0),
                    streakFail = e.optInt("sf", 0).coerceAtLeast(0),
                    stale = e.optBoolean("stale", false),
                    strength = inStrength,
                    strengthAt = if (e.has("sta")) e.optLong("sta", inTime) else inTime,
                    consolidated = inConsolidated
                )
            } else {
                val mergedSuccess = old.success + addS
                old.copy(
                    to = if (addS > 0) to else old.to,
                    success = mergedSuccess,
                    failure = old.failure + addF,
                    lastSeen = maxOf(old.lastSeen, inTime),
                    unknown = old.unknown + e.optInt("u", 0).coerceAtLeast(0),
                    stale = if (addS > 0) false else old.stale,
                    // 强度取"衰减到合并时刻的旧值"与"导入值"的较大者，不重复叠加
                    strength = maxOf(activation(old, maxOf(old.strengthAt, inTime)), inStrength),
                    strengthAt = maxOf(old.strengthAt, if (e.has("sta")) e.optLong("sta", inTime) else inTime),
                    consolidated = old.consolidated || inConsolidated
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
        /** 不知道的边要反复确认这么多次，才允许被遗忘。 */
        private const val UNKNOWN_FORGET_HITS = 2
        /** 不知道的边至少留这么久，留给探索/问用户，不当天就抹掉。 */
        private const val UNKNOWN_TTL_MS = 14 * DAY_MS
        /** 做对过的路连续失败这么多次 = 方式变了，退回"不知道"。 */
        private const val INVALIDATE_AFTER = 2
        /** 做对这么多次且未被证伪 → 巩固进长期记忆（不再随时间衰减）。 */
        private const val CONSOLIDATE_AFTER = 3
    }
}
