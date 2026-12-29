package com.shadow.allthings.memory

import android.content.ContentValues
import com.shadow.allthings.automation.ScreenFingerprint
import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.data.ShadowDb
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 第 31 卡：界面结构记忆与零延迟盲操。
 *
 * 首次进入第三方 App/游戏时把控件拓扑沉入加密库；同界面再次出现直接命中结构缓存，
 * 无需等待慢速全屏 OCR，毫秒级定位目标。所有写入受 ui_memory 能力卡控制。
 */
class UiStructureMemory(private val db: ShadowDb? = null, private val cacheCap: Int = 48) {

    data class Entry(
        val key: String,
        val packageName: String,
        val fingerprint: String,
        val elements: List<UiElement>,
        val hits: Int,
        val updatedAt: Long
    )

    data class Stats(val entries: Int, val hits: Int, val lastLocateMs: Double)

    private val cache = object : LinkedHashMap<String, Entry>(cacheCap.coerceAtLeast(8), 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > cacheCap.coerceAtLeast(8)
    }
    private val persistedAt = HashMap<String, Long>()
    private var totalHits = 0

    @Volatile
    var lastLocateUs: Long = 0L
        private set

    val lastLocateMs: Double get() = lastLocateUs / 1000.0

    @Synchronized
    fun remember(snapshot: ScreenSnapshot): Boolean {
        if (!CapabilityGuard.isOn("ui_memory")) return false
        if (snapshot.packageName.isBlank()) return false
        val key = keyOf(snapshot.packageName, snapshot.fingerprint)
        val prev = cache[key]
        val now = System.currentTimeMillis()
        val entry = Entry(
            key = key,
            packageName = snapshot.packageName,
            fingerprint = snapshot.fingerprint,
            elements = snapshot.elements.take(240),
            hits = (prev?.hits ?: 0) + 1,
            updatedAt = now
        )
        cache[key] = entry
        val shouldPersist = db != null && (prev == null || now - (persistedAt[key] ?: 0L) > 800L)
        if (shouldPersist) {
            persistedAt[key] = now
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") {
                val cv = ContentValues().apply {
                    put("screen_key", key)
                    put("package", snapshot.packageName)
                    put("fingerprint", snapshot.fingerprint)
                    put("nodes", encodeElements(entry.elements))
                    put("hits", entry.hits)
                    put("updated_at", now)
                }
                db!!.insert("ui_structures", cv)
            }
        }
        return true
    }

    /**
     * 1.16.6 陌生界面探索成功后，把「目标 → 动作序列」永久沉淀进 ui_structures。
     * 下次遇到同一 App 的同类目标，直接召回路径，不必重新试探。
     */
    @Synchronized
    fun rememberNavPath(packageName: String, goal: String, actions: List<String>): Boolean {
        if (!CapabilityGuard.isOn("ui_memory")) return false
        if (packageName.isBlank() || goal.isBlank() || actions.isEmpty()) return false
        val key = navKeyOf(packageName, goal)
        val now = System.currentTimeMillis()
        val elements = actions.mapIndexed { i, label ->
            UiElement(label, "探索沉淀路径", "nav_$i", "NavAction", true, false, false, true, 1, 1, 2, 2, 0)
        }
        val entry = Entry(key, packageName, "nav", elements, 1, now)
        cache[key] = entry
        val db = db ?: return true
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") {
            val cv = ContentValues().apply {
                put("screen_key", key)
                put("package", packageName)
                put("fingerprint", "nav")
                put("nodes", encodeElements(elements))
                put("hits", 1)
                put("updated_at", now)
            }
            db.insert("ui_structures", cv)
        }
        return true
    }

    @Synchronized
    fun recallNavPath(packageName: String, goal: String): List<String>? {
        if (!CapabilityGuard.isOn("ui_memory")) return null
        if (packageName.isBlank() || goal.isBlank()) return null
        val key = navKeyOf(packageName, goal)
        cache[key]?.let { return it.elements.map { e -> e.text } }
        val localDb = db ?: return null
        val row = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") {
            localDb.rows("SELECT * FROM ui_structures WHERE screen_key=? LIMIT 1", arrayOf(key)).firstOrNull()
        }.getOrNull() ?: return null
        val elements = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") { decodeElements(row.str("nodes")) }.getOrNull() ?: return null
        val entry = Entry(key, packageName, "nav", elements, row.int("hits"), row.long("updated_at"))
        cache[key] = entry
        return elements.map { it.text }
    }

    /**
     * 该包名最近一次被记住的结构（不看指纹）：用于无障碍服务短暂掉线时的感知兜底，
     * 数据一定来自真实观测过的界面，绝不凭空生成控件。
     */
    @Synchronized
    fun latest(packageName: String): Entry? {
        if (!CapabilityGuard.isOn("ui_memory")) return null
        if (packageName.isBlank()) return null
        val hits = cache.values.filter { it.packageName == packageName && it.fingerprint != "nav" }
        return hits.maxByOrNull { it.updatedAt }
    }

    @Synchronized
    fun recall(packageName: String, fingerprint: String): List<UiElement>? {
        if (!CapabilityGuard.isOn("ui_memory")) return null
        val key = keyOf(packageName, fingerprint)
        cache[key]?.let { return it.elements }
        val db = db ?: return null
        val row = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") {
            db.rows("SELECT * FROM ui_structures WHERE screen_key=? LIMIT 1", arrayOf(key)).firstOrNull()
        }.getOrNull() ?: return null
        val elements = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") { decodeElements(row.str("nodes")) }.getOrNull() ?: return null
        val entry = Entry(key, packageName, fingerprint, elements, row.int("hits"), row.long("updated_at"))
        cache[key] = entry
        return elements
    }

    /** 0.02 秒级结构定位：先查内存最热结构，再查加密库最近结构，不触发 OCR。 */
    fun quickLocate(packageName: String, label: String, fingerprint: String? = null): UiElement? {
        if (!CapabilityGuard.isOn("ui_memory")) return null
        val target = label.trim()
        if (target.isEmpty()) return null
        val started = System.nanoTime()
        try {
            val candidates = ArrayList<Entry>(4)
            if (fingerprint != null) {
                recall(packageName, fingerprint)?.let { elems ->
                    matchElement(elems, target)?.let {
                        lastLocateUs = (System.nanoTime() - started) / 1000
                        return it
                    }
                }
            }
            synchronized(this) {
                cache.values.filter { it.packageName == packageName }
                    .sortedByDescending { it.updatedAt }
                    .forEach { candidates.add(it) }
            }
            for (entry in candidates) {
                val hit = matchElement(entry.elements, target)
                if (hit != null) {
                    totalHits++
                    lastLocateUs = (System.nanoTime() - started) / 1000
                    return hit
                }
            }
            val localDb = db
            if (candidates.isEmpty() && localDb != null) {
                val rows = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") {
                    localDb.rows(
                        "SELECT * FROM ui_structures WHERE package=? ORDER BY updated_at DESC LIMIT 12",
                        arrayOf(packageName)
                    )
                }.getOrDefault(emptyList())
                for (row in rows) {
                    val elements = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") { decodeElements(row.str("nodes")) }.getOrNull() ?: continue
                    val entry = Entry(
                        row.str("screen_key"), packageName, row.str("fingerprint"),
                        elements, row.int("hits"), row.long("updated_at")
                    )
                    cache[entry.key] = entry
                    val hit = matchElement(elements, target)
                    if (hit != null) {
                        totalHits++
                        lastLocateUs = (System.nanoTime() - started) / 1000
                        return hit
                    }
                }
            }
        } finally {
            if (lastLocateUs == 0L) lastLocateUs = (System.nanoTime() - started) / 1000
        }
        return null
    }

    private fun matchElement(elements: List<UiElement>, target: String): UiElement? =
        elements.firstOrNull { it.text.equals(target, true) || it.desc.equals(target, true) }
            ?: elements.firstOrNull { it.label.equals(target, true) }
            ?: elements.firstOrNull {
                it.text.contains(target, true) || it.desc.contains(target, true) || it.label.contains(target, true)
            }

    @Synchronized
    fun stats(): Stats {
        val dbEntries = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") { db?.count("ui_structures") ?: 0 }.getOrDefault(0)
        val hits = cache.values.sumOf { it.hits } + totalHits
        return Stats(maxOf(cache.size, dbEntries), hits, lastLocateMs)
    }

    @Synchronized
    fun clear() {
        cache.clear()
        persistedAt.clear()
        lastLocateUs = 0L
    }

    companion object {
        fun keyOf(packageName: String, fingerprint: String): String = "$packageName:$fingerprint"

        fun navKeyOf(packageName: String, goal: String): String {
            val normalized = goal.trim().lowercase().replace(Regex("\\s+"), "_").take(40)
            return "nav:$packageName:$normalized"
        }

        fun fromSnapshot(snapshot: ScreenSnapshot): ScreenSnapshot = snapshot.copy(
            fingerprint = if (snapshot.fingerprint.isBlank())
                ScreenFingerprint.of(snapshot.packageName, snapshot.elements) else snapshot.fingerprint
        )

        fun encodeElements(elements: List<UiElement>): String = elements.joinToString("\n") { e ->
            val safeText = if (e.password) "***" else e.text
            val safeDesc = if (e.password) "***" else e.desc
            listOf(
                safeText, safeDesc, e.viewId, e.className,
                if (e.clickable) "1" else "0",
                if (e.editable) "1" else "0",
                if (e.focused) "1" else "0",
                if (e.enabled) "1" else "0",
                if (e.password) "1" else "0",
                e.left.toString(), e.top.toString(), e.right.toString(), e.bottom.toString(), e.depth.toString()
            ).joinToString("\t") { enc(it) }
        }

        fun decodeElements(encoded: String): List<UiElement> {
            if (encoded.isBlank()) return emptyList()
            return encoded.split("\n").mapNotNull { line ->
                val f = line.split("\t")
                if (f.size < 14) return@mapNotNull null
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UiStructureMemory") {
                    UiElement(
                        text = dec(f[0]), desc = dec(f[1]), viewId = dec(f[2]), className = dec(f[3]),
                        clickable = f[4] == "1", editable = f[5] == "1", focused = f[6] == "1",
                        enabled = f[7] == "1", password = f[8] == "1",
                        left = f[9].toInt(), top = f[10].toInt(), right = f[11].toInt(),
                        bottom = f[12].toInt(), depth = f[13].toInt()
                    )
                }.getOrNull()
            }
        }

        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String): String = URLDecoder.decode(s, "UTF-8")
    }
}
