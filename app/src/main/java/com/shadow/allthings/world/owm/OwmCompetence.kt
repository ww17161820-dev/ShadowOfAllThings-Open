package com.shadow.allthings.world.owm

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 一次真实实践对「这类界面会不会」的记账。 */
enum class CompetenceOutcome { SUCCESS, FAIL, ABSTAIN }

/** 某个界面类上的能力账：试了几次、成了几次、几次承认不知道。 */
data class CompetenceRecord(
    val pkg: String,
    val cls: String,
    val attempts: Int = 0,
    val successes: Int = 0,
    val abstains: Int = 0,
    val lastSeen: Long = 0L
) {
    val key: String get() = "$pkg|$cls"
    val rate: Double get() = if (attempts <= 0) 0.0 else successes.toDouble() / attempts.toDouble()

    /** 会 / 在学 / 不会 / 未知 —— 只用真实账本算，不靠感觉。 */
    val level: String
        get() = when {
            successes >= GOOD_AT_MIN_OK && rate >= 0.6 -> LEVEL_GOOD
            attempts >= 2 && successes == 0 -> LEVEL_WEAK
            abstains >= 3 && successes == 0 -> LEVEL_WEAK
            attempts > 0 || abstains > 0 -> LEVEL_LEARNING
            else -> LEVEL_UNKNOWN
        }

    companion object {
        const val LEVEL_GOOD = "会"
        const val LEVEL_LEARNING = "在学"
        const val LEVEL_WEAK = "不会"
        const val LEVEL_UNKNOWN = "未知"
        const val GOOD_AT_MIN_OK = 2
    }
}

/**
 * 能力地图（元认知 / 对照 Soar 的僵局报告）：把「哪类界面我会、哪类我不会」如实记下来。
 *
 *  · 世界大脑知道自己边界的前提：不会的记「不会」，不装作会；
 *  · [observe] 由真实动作的成败与「承认不知道」驱动；
 *  · 知识/词典换版 → 界面类定义变了，账本清零重记（[reset]）；
 *  · 可落盘（.bak 回滚）、上限淘汰。
 */
class OwmCompetenceMap(
    private val store: File? = null,
    private val maxEntries: Int = 2000
) {

    private val records = LinkedHashMap<String, CompetenceRecord>()

    init {
        store?.takeIf { it.isFile }?.let { f ->
            runCatching { f.readText() }.getOrNull()?.let { loadJson(it) }
        }
    }

    @Synchronized
    fun observe(
        pkg: String,
        cls: String,
        outcome: CompetenceOutcome,
        now: Long = System.currentTimeMillis()
    ): CompetenceRecord? {
        if (pkg.isBlank() || cls.isBlank()) return null
        val key = "$pkg|$cls"
        val old = records[key] ?: CompetenceRecord(pkg = pkg, cls = cls)
        val next = when (outcome) {
            CompetenceOutcome.SUCCESS -> old.copy(attempts = old.attempts + 1, successes = old.successes + 1, lastSeen = now)
            CompetenceOutcome.FAIL -> old.copy(attempts = old.attempts + 1, lastSeen = now)
            CompetenceOutcome.ABSTAIN -> old.copy(abstains = old.abstains + 1, lastSeen = now)
        }
        records.remove(key)
        records[key] = next
        if (records.size > maxEntries) {
            val victim = records.entries.minByOrNull { it.value.lastSeen }?.key
            if (victim != null) records.remove(victim)
        }
        return next
    }

    @Synchronized
    fun record(pkg: String, cls: String): CompetenceRecord? = records["$pkg|$cls"]

    @Synchronized
    fun level(pkg: String, cls: String): String = record(pkg, cls)?.level ?: CompetenceRecord.LEVEL_UNKNOWN

    /** 老实说哪类界面我不会（按最近遇到排序），一条一句。 */
    @Synchronized
    fun weakSpots(limit: Int = 4): List<String> =
        records.values.filter { it.level == CompetenceRecord.LEVEL_WEAK }
            .sortedByDescending { it.lastSeen }
            .take(limit.coerceAtLeast(1))
            .map { r ->
                "${r.pkg} · 这类界面（${r.cls.take(24)}）不会：试 ${r.attempts} 次 0 成，弃权 ${r.abstains} 次"
            }

    @Synchronized
    fun goodAt(limit: Int = 4): List<String> =
        records.values.filter { it.level == CompetenceRecord.LEVEL_GOOD }
            .sortedByDescending { it.lastSeen }
            .take(limit.coerceAtLeast(1))
            .map { r ->
                "${r.pkg} · 这类界面上手：成功 ${r.successes}/${r.attempts}"
            }

    @Synchronized
    fun stats(): Map<String, Int> = mapOf(
        "classes" to records.size,
        "good" to records.values.count { it.level == CompetenceRecord.LEVEL_GOOD },
        "learning" to records.values.count { it.level == CompetenceRecord.LEVEL_LEARNING },
        "weak" to records.values.count { it.level == CompetenceRecord.LEVEL_WEAK }
    )

    /** 知识换版：类定义变了，旧账本不再成立，清零重记。 */
    @Synchronized
    fun reset(): Int {
        val n = records.size
        records.clear()
        return n
    }

    @Synchronized
    fun clear() = records.clear()

    @Synchronized
    fun size(): Int = records.size

    @Synchronized
    fun export(): String = JSONObject().apply {
        put("version", 1)
        put("records", JSONArray().also { arr ->
            records.values.forEach { r ->
                arr.put(JSONObject().apply {
                    put("pkg", r.pkg); put("cls", r.cls)
                    put("a", r.attempts); put("s", r.successes); put("ab", r.abstains)
                    put("t", r.lastSeen)
                })
            }
        })
    }.toString()

    @Synchronized
    fun loadJson(json: String): Boolean = runCatching {
        val arr = JSONObject(json).optJSONArray("records") ?: return false
        val next = LinkedHashMap<String, CompetenceRecord>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val r = CompetenceRecord(
                pkg = o.optString("pkg"), cls = o.optString("cls"),
                attempts = o.optInt("a", 0).coerceAtLeast(0),
                successes = o.optInt("s", 0).coerceAtLeast(0),
                abstains = o.optInt("ab", 0).coerceAtLeast(0),
                lastSeen = o.optLong("t", 0L)
            )
            if (r.pkg.isBlank() || r.cls.isBlank()) continue
            next[r.key] = r
        }
        records.clear()
        records.putAll(next)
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
