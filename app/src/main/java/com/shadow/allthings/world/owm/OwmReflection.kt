package com.shadow.allthings.world.owm

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 一条反思：这个状态下这么做失败过 N 次，下次先避开。 */
data class ReflectionEntry(
    val pkg: String,
    val sig: String,
    val action: String,
    val hits: Int = 0,
    val avoid: Boolean = false,
    val note: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

/**
 * 自我反思（L3 的"吃一堑长一智"，Reflexion 思路）。
 *
 *  · 同一状态、同一动作失败达到 [avoidAfter] 次 → 标记避开，并记录失败原因；
 *  · 一旦该动作后来成功 → 撤销禁用（不搞永久拉黑）；
 *  · 反思条目有 TTL（默认 7 天），会过期，避免旧结论永久污染。
 */
class OwmReflectionStore(
    private val store: File? = null,
    private val avoidAfter: Int = 2,
    private val ttlMs: Long = 7L * 24 * 3600 * 1000
) {

    private val entries = LinkedHashMap<String, ReflectionEntry>()

    init {
        store?.takeIf { it.isFile }?.let { f ->
            runCatching { f.readText() }.getOrNull()?.let { loadJson(it) }
        }
    }

    private fun key(pkg: String, sig: String, action: String) = "$pkg|$sig|$action"

    /** 记录一次失败：同键累计，达到阈值即标记避开。 */
    @Synchronized
    fun reflect(pkg: String, sig: String, action: String, note: String = "", now: Long = System.currentTimeMillis()): ReflectionEntry {
        val k = key(pkg, sig, action)
        val old = entries[k]
        val hits = (old?.hits ?: 0) + 1
        val entry = ReflectionEntry(
            pkg = pkg, sig = sig, action = action,
            hits = hits, avoid = hits >= avoidAfter,
            note = note.ifBlank { old?.note.orEmpty() },
            createdAt = old?.createdAt ?: now, updatedAt = now
        )
        entries[k] = entry
        prune(now)
        return entry
    }

    /** 一次成功就撤销对该动作的禁用（允许纠错）。 */
    @Synchronized
    fun forgive(pkg: String, sig: String, action: String) {
        entries.remove(key(pkg, sig, action))
    }

    /** 该动作是否被反思否决。 */
    @Synchronized
    fun advise(pkg: String, sig: String, action: String): ReflectionEntry? =
        entries[key(pkg, sig, action)]?.takeIf { it.avoid }

    /** 该状态下全部被否决的动作（动作 → 失败原因）。 */
    @Synchronized
    fun avoided(pkg: String, sig: String): Map<String, String> =
        entries.values.filter { it.pkg == pkg && it.sig == sig && it.avoid }
            .associate { it.action to it.note }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun prune(now: Long) {
        if (ttlMs <= 0) return
        entries.entries.removeAll { now - it.value.updatedAt > ttlMs }
    }

    @Synchronized
    fun clear() = entries.clear()

    /** 导出/导入（JSON），坏数据拒绝。 */
    @Synchronized
    fun export(): String = JSONObject().apply {
        put("entries", JSONArray().also { arr ->
            entries.values.forEach { e ->
                arr.put(JSONObject().apply {
                    put("pkg", e.pkg); put("sig", e.sig); put("action", e.action)
                    put("hits", e.hits); put("avoid", e.avoid); put("note", e.note)
                    put("createdAt", e.createdAt); put("updatedAt", e.updatedAt)
                })
            }
        })
    }.toString()

    @Synchronized
    fun loadJson(json: String): Boolean = runCatching {
        val arr = JSONObject(json).optJSONArray("entries") ?: return false
        val next = LinkedHashMap<String, ReflectionEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val e = ReflectionEntry(
                o.optString("pkg"), o.optString("sig"), o.optString("action"),
                o.optInt("hits", 0), o.optBoolean("avoid", false), o.optString("note"),
                o.optLong("createdAt", 0L), o.optLong("updatedAt", 0L)
            )
            if (e.pkg.isBlank() || e.action.isBlank()) continue
            next[key(e.pkg, e.sig, e.action)] = e
        }
        entries.clear()
        entries.putAll(next)
        true
    }.getOrDefault(false)

    @Synchronized
    fun save(): Boolean {
        val f = store ?: return false
        return runCatching {
            f.absoluteFile.parentFile?.mkdirs()
            f.writeText(export())
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun load(): Boolean {
        val f = store ?: return false
        if (!f.isFile) return false
        val text = runCatching { f.readText() }.getOrNull() ?: return false
        return loadJson(text)
    }
}
