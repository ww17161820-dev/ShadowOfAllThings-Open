package com.shadow.allthings.world.owm

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 一条原型规则（对照 Soar 的 chunking / ACT-R 的产生式编译）：
 * 在不同具体界面但同一类界面（原语构成相同）上反复做对同一个动作后，
 * 把它从「这次这个指纹」提炼成「这类界面该怎么办」，换界面也能先按它出手。
 */
data class OwmPrototypeRule(
    val pkg: String,
    val cls: String,
    val action: String,
    val toCls: String = "",
    val ok: Int = 0,
    val fail: Int = 0,
    /** 验证过这条规则的具体界面指纹（去重，限量）。 */
    val states: List<String> = emptyList(),
    val lastSeen: Long = 0L,
    val stale: Boolean = false,
    /** 连续失败次数：同类界面连续两次做错 → 先不当铁律，回到"待重验"。 */
    val streakFail: Int = 0
) {
    val key: String get() = "$pkg|$cls|$action"
    val total: Int get() = ok + fail
    val distinctStates: Int get() = states.size

    /** 至少做对 2 次、且在 2 个不同界面上验证过，才允许推广成"这类界面"的规则。 */
    val ready: Boolean get() = ok >= MIN_OK && distinctStates >= MIN_STATES && !stale

    companion object {
        const val MIN_OK = 2
        const val MIN_STATES = 2
        const val MAX_STATES = 8
        const val INVALIDATE_AFTER = 2
    }
}

/**
 * 原型记忆（语义化/程序性经验层）：
 *  · [observe]：每次真实动作按「界面类 + 动作」累计，记下验证过的不同界面指纹；
 *  · [predict]：精确状态表没有答案时，用已固化的类级规则给出"这类界面该做哪个动作"；
 *  · [invalidateAll]：词典/知识换版 → 类定义变了，旧原型全部退回待重验；
 *  · 可落盘（.bak 回滚）、可导出/加载，上限淘汰。
 */
class OwmPrototypeStore(
    private val store: File? = null,
    private val maxEntries: Int = 2000,
    private val ttlMs: Long = 60L * 24 * 3600 * 1000
) {

    private val rules = LinkedHashMap<String, OwmPrototypeRule>()

    init {
        store?.takeIf { it.isFile }?.let { f ->
            runCatching { f.readText() }.getOrNull()?.let { loadJson(it) }
        }
    }

    @Synchronized
    fun observe(
        pkg: String,
        cls: String,
        action: String,
        toCls: String,
        fromFingerprint: String,
        ok: Boolean,
        now: Long = System.currentTimeMillis()
    ): OwmPrototypeRule? {
        // 空类（没认出任何原语）不参与抽象，避免"所有空白页都是同一类"
        if (pkg.isBlank() || cls.isBlank() || action.isBlank()) return null
        val key = "$pkg|$cls|$action"
        val old = rules[key]
        val next = if (old == null) {
            OwmPrototypeRule(
                pkg = pkg, cls = cls, action = action,
                toCls = if (ok) toCls else "",
                ok = if (ok) 1 else 0,
                fail = if (ok) 0 else 1,
                states = if (fromFingerprint.isBlank()) emptyList() else listOf(fromFingerprint),
                lastSeen = now,
                stale = false,
                streakFail = if (ok) 0 else 1
            )
        } else {
            val states = when {
                fromFingerprint.isBlank() || fromFingerprint in old.states -> old.states
                else -> (old.states + fromFingerprint).take(OwmPrototypeRule.MAX_STATES)
            }
            val streak = if (ok) 0 else old.streakFail + 1
            old.copy(
                toCls = if (ok) toCls else old.toCls,
                ok = old.ok + if (ok) 1 else 0,
                fail = old.fail + if (ok) 0 else 1,
                states = states,
                lastSeen = now,
                stale = if (ok) false else (old.stale || streak >= OwmPrototypeRule.INVALIDATE_AFTER),
                streakFail = streak
            )
        }
        rules[key] = next
        prune(now)
        return next
    }

    /** 类级预测：只认已固化（ready）且未失效的规则；置信不足或没有规则返回 null（不硬猜）。 */
    @Synchronized
    fun predict(
        pkg: String,
        cls: String,
        action: String?,
        confidence: OwmConfidence,
        now: Long = System.currentTimeMillis()
    ): OwmPrediction? {
        if (pkg.isBlank() || cls.isBlank()) return null
        val cands = rules.values.filter {
            it.pkg == pkg && it.cls == cls && it.ready && (action == null || it.action == action)
        }
        if (cands.isEmpty()) return null
        val ranked = cands
            .map { it to confidence.decide(it.ok, it.fail) }
            .sortedByDescending { it.second.confidence }
        val (best, dec) = ranked.first()
        if (dec.abstained) return null
        return OwmPrediction(
            action = best.action,
            target = null,
            confidence = dec.confidence,
            abstained = false,
            reason = "原型规则：这类界面（${best.cls.take(28)}）做 ${best.action} 成功 ${best.ok} 次 / 失败 ${best.fail} 次，跨 ${best.distinctStates} 个界面",
            samples = best.total,
            alternatives = ranked.drop(1).filter { !it.second.abstained }.map { it.first.action }.distinct().take(3),
            generalized = true,
            toClass = best.toCls.ifBlank { null }
        )
    }

    /** 知识/词典换版：类定义变了，所有原型退回待重验（再成功一次即恢复）。 */
    @Synchronized
    fun invalidateAll(): Int {
        var n = 0
        for (k in rules.keys.toList()) {
            val r = rules[k] ?: continue
            if (!r.stale) {
                rules[k] = r.copy(stale = true, streakFail = OwmPrototypeRule.INVALIDATE_AFTER)
                n++
            }
        }
        return n
    }

    @Synchronized
    fun gc(now: Long = System.currentTimeMillis()) {
        prune(now)
        // 待重验的旧规则长期没再验证就清掉；已固化且常用的保留
        rules.entries.removeAll { (_, r) ->
            r.stale && now - r.lastSeen > ttlMs
        }
    }

    fun size(): Int = rules.size

    @Synchronized
    fun stats(): Map<String, Int> = mapOf(
        "rules" to rules.size,
        "ready" to rules.values.count { it.ready },
        "stale" to rules.values.count { it.stale }
    )

    @Synchronized
    fun recent(limit: Int = 4): List<String> =
        rules.values.filter { it.ready }.sortedByDescending { it.lastSeen }.take(limit.coerceAtLeast(1))
            .map { r -> "${r.pkg.substringAfterLast('.').ifBlank { r.pkg }} · 这类界面做 ${r.action}（成功 ${r.ok} / 失败 ${r.fail}）" }

    @Synchronized
    fun clear() = rules.clear()

    private fun prune(now: Long) {
        if (rules.size <= maxEntries) return
        val sorted = rules.entries.sortedByDescending { it.value.lastSeen }
        rules.clear()
        sorted.take(maxEntries).forEach { rules[it.key] = it.value }
    }

    @Synchronized
    fun export(): String = JSONObject().apply {
        put("version", 1)
        put("rules", JSONArray().also { arr ->
            rules.values.forEach { r ->
                arr.put(JSONObject().apply {
                    put("pkg", r.pkg); put("cls", r.cls); put("a", r.action); put("to", r.toCls)
                    put("ok", r.ok); put("f", r.fail)
                    put("st", JSONArray(r.states))
                    put("t", r.lastSeen); put("stale", r.stale); put("sf", r.streakFail)
                })
            }
        })
    }.toString()

    @Synchronized
    fun loadJson(json: String): Boolean = runCatching {
        val arr = JSONObject(json).optJSONArray("rules") ?: return false
        val next = LinkedHashMap<String, OwmPrototypeRule>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val statesArr = o.optJSONArray("st")
            val states = ArrayList<String>().also { list ->
                if (statesArr != null) for (j in 0 until statesArr.length()) {
                    val s = statesArr.optString(j)
                    if (s.isNotBlank()) list.add(s)
                }
            }
            val r = OwmPrototypeRule(
                pkg = o.optString("pkg"), cls = o.optString("cls"), action = o.optString("a"),
                toCls = o.optString("to"),
                ok = o.optInt("ok", 0).coerceAtLeast(0),
                fail = o.optInt("f", 0).coerceAtLeast(0),
                states = states.take(OwmPrototypeRule.MAX_STATES),
                lastSeen = o.optLong("t", 0L),
                stale = o.optBoolean("stale", false),
                streakFail = o.optInt("sf", 0).coerceAtLeast(0)
            )
            if (r.pkg.isBlank() || r.cls.isBlank() || r.action.isBlank()) continue
            next[r.key] = r
        }
        rules.clear()
        rules.putAll(next)
        true
    }.getOrDefault(false)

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
}
