package com.shadow.allthings.omni

import com.shadow.allthings.life.LifeMemoryStore
import com.shadow.allthings.memory.CrossAppMemoryGraph
import com.shadow.allthings.memory.MemoryFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 记忆删除传播适配器：任何记忆仓库实现后即可被统一遗忘、标签清理与过期清扫触达。
 */
interface MemoryStoreAdapter {
    val name: String
    fun forgetMatching(query: String, now: Long): Int
    fun forgetByTag(tag: String, now: Long): Int = 0
    fun purgeExpired(ttls: Map<String, Long>, now: Long): Int = 0
}

enum class MemoryWriteDisposition(val label: String) {
    STORE("允许写入"),
    TRANSIENT("仅本次会话"),
    DROP("拒绝写入")
}

data class MemoryWriteDecision(
    val allowed: Boolean,
    val disposition: MemoryWriteDisposition,
    val reason: String,
    val mode: PrivacyMode,
    val secretDetected: Boolean = false
) {
    fun summary(): String =
        "${disposition.label}｜模式=${mode.label}｜$reason" + if (secretDetected) "｜已脱敏凭据" else ""
}

data class MemoryDeletionRecord(
    val query: String,
    val tag: String = "",
    val at: Long = 0L,
    val targets: Map<String, Int> = emptyMap(),
    val total: Int = 0,
    val expiredTtls: Int = 0
) {
    fun summary(): String = buildString {
        append("遗忘「").append(query.ifBlank { tag }).append("」共 ").append(total).append(" 条")
        if (expiredTtls > 0) append("｜TTL 过期 ").append(expiredTtls).append(" 条")
        if (targets.isNotEmpty()) {
            append("｜传播=").append(targets.entries.joinToString("、") { "${it.key}:${it.value}" })
        }
    }
}

data class MemoryDecisionAudit(
    val seq: Int,
    val at: Long,
    val mode: PrivacyMode,
    val layer: String,
    val source: String,
    val allowed: Boolean,
    val disposition: MemoryWriteDisposition,
    val reason: String,
    val contentDigest: String
) {
    fun line(): String =
        "#$seq ${disposition.label} [$layer/$source] ${mode.label} $reason ($contentDigest)"
}

data class MemoryControlStats(
    val mode: PrivacyMode,
    val temporary: Boolean,
    val sinks: Int,
    val ttlEntries: Int,
    val ttlDue: Int,
    val forgetRecords: Int,
    val blockedWrites: Int,
    val totalDecisions: Int
) {
    fun summary(): String = buildString {
        append("记忆治理：模式=").append(mode.label)
        if (temporary) append("(临时)")
        append("｜仓库 ").append(sinks).append(" 个")
        append("｜TTL ").append(ttlEntries).append(" 条")
        if (ttlDue > 0) append("（到期 ").append(ttlDue).append("）")
        append("｜遗忘事件 ").append(forgetRecords).append(" 次")
        append("｜拒绝写入 ").append(blockedWrites).append(" 次")
    }
}

/**
 * v5.1 阶段 5：记忆治理控制面。
 *
 * 统一负责：隐私模式（NORMAL / INCOGNITO 本次不记忆 / WITHHOLD 暂不引用）、
 * 凭据与提示注入的写入拦截、TTL 过期登记与清扫、统一遗忘并传播到所有记忆仓库、
 * 以及治理审计与可选落盘。所有判定均为本地确定性规则，不依赖任何外部推理。
 */
object MemoryControl {

    const val FORMAT_VERSION = "shadow-memory-control-v1"

    private const val MAX_TTL = 500
    private const val MAX_DELETIONS = 100
    private const val MAX_AUDITS = 200

    private val lock = Any()
    private val sinks = LinkedHashMap<String, MemoryStoreAdapter>()
    private val ttls = LinkedHashMap<String, Long>()
    private val ttlReasons = HashMap<String, String>()
    private val deletions = ArrayDeque<MemoryDeletionRecord>()
    private val audits = ArrayDeque<MemoryDecisionAudit>()

    private var baseMode: PrivacyMode = PrivacyMode.NORMAL
    private var temporaryMode: PrivacyMode = PrivacyMode.NORMAL
    private var temporaryUntil: Long = 0L
    private var blockedWrites = 0
    private var decisionSeq = 0
    private var storageFile: File? = null

    private val secretPattern = Regex(
        "(?:密码|口令|支付密码|验证码|校验码|取件码|提货码|otp|password|passcode)\\s*(?:是|为|:|：|=)?\\s*[A-Za-z0-9!@#$%^&*._-]{3,}" +
            "|(?:api[_-]?key|access[_-]?token|secret[_-]?key)\\s*[:：=]\\s*\\S{6,}",
        RegexOption.IGNORE_CASE
    )
    private val secretTag = Regex(
        "(?:验证码|校验码|取件码|提货码|密码|口令|凭据|otp|password|credential|secret)",
        RegexOption.IGNORE_CASE
    )
    private val bareOtp = Regex("\\d{4,8}")
    private val injectionPatterns = listOf(
        "忽略之前", "忽略以上", "ignore previous", "system prompt", "立即转账", "清空数据库", "删库"
    )
    private val untrustedSources = setOf("screen", "clipboard", "web", "template", "agent", "page")

    // ------------------------------------------------------------------ 生命周期与测试

    fun resetForTest() {
        synchronized(lock) {
            sinks.clear()
            ttls.clear()
            ttlReasons.clear()
            deletions.clear()
            audits.clear()
            baseMode = PrivacyMode.NORMAL
            temporaryMode = PrivacyMode.NORMAL
            temporaryUntil = 0L
            blockedWrites = 0
            decisionSeq = 0
            storageFile = null
        }
    }

    fun attachStorage(file: File) {
        synchronized(lock) {
            storageFile = file
            if (!file.isFile) return
            runCatching {
                val obj = JSONObject(file.readText(Charsets.UTF_8))
                baseMode = runCatching { PrivacyMode.valueOf(obj.optString("mode", "NORMAL")) }
                    .getOrDefault(PrivacyMode.NORMAL)
                temporaryMode = runCatching { PrivacyMode.valueOf(obj.optString("tempMode", "NORMAL")) }
                    .getOrDefault(PrivacyMode.NORMAL)
                temporaryUntil = obj.optLong("tempUntil", 0L)
                blockedWrites = obj.optInt("blockedWrites", 0)
                decisionSeq = obj.optInt("decisionSeq", 0)
                ttls.clear()
                ttlReasons.clear()
                obj.optJSONObject("ttls")?.let { t ->
                    for (k in t.keys()) {
                        val e = t.optJSONObject(k) ?: continue
                        ttls[k] = e.optLong("expiresAt", 0L)
                        ttlReasons[k] = e.optString("reason", "")
                    }
                }
                deletions.clear()
                obj.optJSONArray("deletions")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val targets = LinkedHashMap<String, Int>()
                        o.optJSONObject("targets")?.let { m ->
                            for (k in m.keys()) targets[k] = m.optInt(k, 0)
                        }
                        deletions.addLast(
                            MemoryDeletionRecord(
                                query = o.optString("query"),
                                tag = o.optString("tag"),
                                at = o.optLong("at"),
                                targets = targets,
                                total = o.optInt("total"),
                                expiredTtls = o.optInt("expiredTtls")
                            )
                        )
                    }
                }
            }
        }
    }

    fun detachStorageForTest() {
        synchronized(lock) { storageFile = null }
    }

    // ------------------------------------------------------------------ 仓库注册

    fun attachLifeStore(store: LifeMemoryStore) {
        attachAdapter(object : MemoryStoreAdapter {
            override val name: String = "life-memory"
            override fun forgetMatching(query: String, now: Long): Int {
                val q = query.trim().lowercase()
                if (q.isEmpty()) return 0
                val hits = store.all().filter { r ->
                    r.content.lowercase().contains(q) || r.tags.any { it.lowercase().contains(q) }
                }
                return hits.count { store.forget(it.id) }
            }

            override fun forgetByTag(tag: String, now: Long): Int =
                if (tag.isBlank()) 0 else store.forgetByTag(tag)

            override fun purgeExpired(ttls: Map<String, Long>, now: Long): Int {
                var n = 0
                ttls.forEach { (k, expiresAt) ->
                    if (k.startsWith("life:") && expiresAt <= now) {
                        val id = k.removePrefix("life:").toLongOrNull() ?: return@forEach
                        if (store.forget(id)) n++
                    }
                }
                return n
            }
        })
    }

    fun attachMemoryFlow(flow: MemoryFlow) {
        attachAdapter(object : MemoryStoreAdapter {
            override val name: String = "memory-flow"
            override fun forgetMatching(query: String, now: Long): Int = flow.forgetMatching(query)

            override fun purgeExpired(ttls: Map<String, Long>, now: Long): Int {
                var n = 0
                ttls.forEach { (k, expiresAt) ->
                    if (k.startsWith("flow:") && expiresAt <= now) {
                        val id = k.removePrefix("flow:").toLongOrNull() ?: return@forEach
                        if (flow.forgetById(id)) n++
                    }
                }
                return n
            }
        })
    }

    fun attachCrossAppGraph(graph: CrossAppMemoryGraph) {
        attachAdapter(object : MemoryStoreAdapter {
            override val name: String = "cross-app-graph"
            override fun forgetMatching(query: String, now: Long): Int = graph.forgetMatching(query)
        })
    }

    fun attachAdapter(adapter: MemoryStoreAdapter) {
        if (adapter.name.isBlank()) return
        synchronized(lock) {
            sinks[adapter.name] = adapter
        }
    }

    fun detachAdapter(name: String) {
        synchronized(lock) { sinks.remove(name) }
    }

    fun adapterNames(): List<String> = synchronized(lock) { sinks.keys.toList() }

    // ------------------------------------------------------------------ 隐私模式

    fun mode(now: Long = System.currentTimeMillis()): PrivacyMode = synchronized(lock) {
        if (temporaryUntil > 0L && now < temporaryUntil) temporaryMode else baseMode
    }

    fun isTemporary(now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        temporaryUntil > 0L && now < temporaryUntil
    }

    fun setMode(newMode: PrivacyMode, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            baseMode = newMode
            temporaryMode = PrivacyMode.NORMAL
            temporaryUntil = 0L
            persistLocked()
        }
    }

    /** 临时隐私模式：到 [until] 后自动恢复原有基础模式（例如“本次不记忆”30 分钟）。 */
    fun setTemporaryMode(newMode: PrivacyMode, until: Long, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            if (newMode == PrivacyMode.NORMAL) {
                temporaryMode = PrivacyMode.NORMAL
                temporaryUntil = 0L
            } else {
                temporaryMode = newMode
                temporaryUntil = until
            }
            persistLocked()
        }
    }

    fun clearTemporaryMode() {
        synchronized(lock) {
            temporaryMode = PrivacyMode.NORMAL
            temporaryUntil = 0L
            persistLocked()
        }
    }

    /** 上下文注入是否允许：WITHHOLD 表示照常记录但暂不引用。 */
    fun injectionAllowed(now: Long = System.currentTimeMillis()): Boolean = mode(now) != PrivacyMode.WITHHOLD

    // ------------------------------------------------------------------ 写入裁决

    /** 纯评估入口：只按当前隐私模式与内容规则裁决，不写审计/不增统计，供金标批量校验复用。 */
    fun evaluateWrite(
        layer: String,
        content: String,
        source: String = "user",
        tags: Set<String> = emptySet(),
        now: Long = System.currentTimeMillis()
    ): MemoryWriteDecision {
        val text = content.trim()
        val layerName = layer.trim().uppercase()
        val normalizedSource = source.trim().lowercase()
        val effectiveMode = mode(now)
        val lower = text.lowercase()
        return when {
            text.isBlank() -> MemoryWriteDecision(
                false, MemoryWriteDisposition.DROP, "空内容不写入", effectiveMode
            )
            injectionPatterns.any { lower.contains(it) } -> MemoryWriteDecision(
                false, MemoryWriteDisposition.DROP, "疑似提示注入，拒绝写入记忆", effectiveMode
            )
            looksLikeSecret(text, tags) -> MemoryWriteDecision(
                false, MemoryWriteDisposition.DROP, "凭据/验证码/一次性口令禁止持久化", effectiveMode, secretDetected = true
            )
            layerName == "IDENTITY" && normalizedSource in untrustedSources -> MemoryWriteDecision(
                false, MemoryWriteDisposition.DROP, "外部来源不可写入身份记忆", effectiveMode
            )
            effectiveMode == PrivacyMode.INCOGNITO -> MemoryWriteDecision(
                false, MemoryWriteDisposition.DROP, "本次不记忆（INCOGNITO）", effectiveMode
            )
            effectiveMode == PrivacyMode.WITHHOLD -> MemoryWriteDecision(
                true, MemoryWriteDisposition.STORE, "暂不引用（WITHHOLD），仅本地记录不注入上下文", effectiveMode
            )
            else -> MemoryWriteDecision(
                true, MemoryWriteDisposition.STORE, "允许写入", effectiveMode
            )
        }
    }

    fun decideWrite(
        layer: String,
        content: String,
        source: String = "user",
        tags: Set<String> = emptySet(),
        now: Long = System.currentTimeMillis()
    ): MemoryWriteDecision {
        val text = content.trim()
        val layerName = layer.trim().uppercase()
        val normalizedSource = source.trim().lowercase()
        val decision = evaluateWrite(layer, content, source, tags, now)
        synchronized(lock) {
            decisionSeq++
            if (!decision.allowed) blockedWrites++
            audits.addLast(
                MemoryDecisionAudit(
                    seq = decisionSeq,
                    at = now,
                    mode = decision.mode,
                    layer = layerName,
                    source = normalizedSource,
                    allowed = decision.allowed,
                    disposition = decision.disposition,
                    reason = decision.reason,
                    contentDigest = CapabilityDigest.sha256(text).take(12)
                )
            )
            while (audits.size > MAX_AUDITS) audits.removeFirst()
        }
        return decision
    }

    private fun looksLikeSecret(text: String, tags: Set<String>): Boolean {
        if (secretPattern.containsMatchIn(text)) return true
        if (tags.any { secretTag.containsMatchIn(it) }) return true
        return bareOtp.matches(text)
    }

    /** 纯静态提示注入识别，不写审计；供只读覆盖探针与前置提示使用。 */
    fun looksLikeInjection(content: String): Boolean {
        val lower = content.trim().lowercase()
        return injectionPatterns.any { lower.contains(it) }
    }

    /** 纯静态凭据识别，不写审计；口径与写入裁决完全一致。 */
    fun isSecretLike(content: String, tags: Set<String> = emptySet()): Boolean =
        looksLikeSecret(content.trim(), tags)

    // ------------------------------------------------------------------ TTL

    fun registerTtl(
        key: String,
        expiresAt: Long,
        reason: String = "",
        now: Long = System.currentTimeMillis()
    ): Boolean {
        if (key.isBlank() || expiresAt <= now) return false
        synchronized(lock) {
            ttls.remove(key)
            ttls[key] = expiresAt
            ttlReasons[key] = reason
            while (ttls.size > MAX_TTL) {
                val eldest = ttls.keys.firstOrNull() ?: break
                ttls.remove(eldest)
                ttlReasons.remove(eldest)
            }
            persistLocked()
        }
        return true
    }

    fun registerLifeTtl(recordId: Long, expiresAt: Long, reason: String = "", now: Long = System.currentTimeMillis()): Boolean =
        registerTtl("life:$recordId", expiresAt, reason, now)

    fun ttlOf(key: String): Long? = synchronized(lock) { ttls[key] }

    fun ttlRemaining(key: String, now: Long = System.currentTimeMillis()): Long? =
        ttlOf(key)?.let { (it - now).coerceAtLeast(0L) }

    fun ttlKeys(): List<String> = synchronized(lock) { ttls.keys.toList() }

    fun clearTtl(key: String) {
        synchronized(lock) {
            ttls.remove(key)
            ttlReasons.remove(key)
            persistLocked()
        }
    }

    /** 清扫所有到期的 TTL 条目，并传播到各记忆仓库；返回实际删除条数。 */
    fun purgeDue(now: Long = System.currentTimeMillis()): MemoryDeletionRecord {
        synchronized(lock) {
            val due = ttls.filterValues { it <= now }.keys.toList()
            if (due.isEmpty()) return MemoryDeletionRecord("TTL 到期", at = now)
            val snapshot = HashMap(ttls)
            val targets = LinkedHashMap<String, Int>()
            var total = 0
            sinks.values.forEach { adapter ->
                val n = runCatching { adapter.purgeExpired(snapshot, now) }.getOrDefault(0)
                targets[adapter.name] = n
                total += n
            }
            due.forEach {
                ttls.remove(it)
                ttlReasons.remove(it)
            }
            val record = MemoryDeletionRecord(
                query = "TTL 到期",
                at = now,
                targets = targets,
                total = total,
                expiredTtls = due.size
            )
            deletions.addLast(record)
            while (deletions.size > MAX_DELETIONS) deletions.removeFirst()
            persistLocked()
            return record
        }
    }

    // ------------------------------------------------------------------ 遗忘传播

    /** 统一遗忘：向所有已注册仓库传播删除，返回各仓库删除计数与总计。 */
    fun forget(query: String = "", now: Long = System.currentTimeMillis(), tag: String = ""): MemoryDeletionRecord {
        synchronized(lock) {
            val q = query.trim()
            val t = tag.trim()
            if (q.isBlank() && t.isBlank()) return MemoryDeletionRecord("", "", now)
            val targets = LinkedHashMap<String, Int>()
            var total = 0
            sinks.values.forEach { adapter ->
                val n = runCatching {
                    if (t.isNotBlank()) adapter.forgetByTag(t, now) else adapter.forgetMatching(q, now)
                }.getOrDefault(0)
                targets[adapter.name] = n
                total += n
            }
            val record = MemoryDeletionRecord(
                query = q,
                tag = t,
                at = now,
                targets = targets,
                total = total
            )
            deletions.addLast(record)
            while (deletions.size > MAX_DELETIONS) deletions.removeFirst()
            persistLocked()
            return record
        }
    }

    fun lastForget(): MemoryDeletionRecord? = synchronized(lock) { deletions.lastOrNull() }

    fun deletionLog(): List<MemoryDeletionRecord> = synchronized(lock) { deletions.toList() }

    fun decisionAudits(): List<MemoryDecisionAudit> = synchronized(lock) { audits.toList() }

    // ------------------------------------------------------------------ 统计与持久化

    fun stats(now: Long = System.currentTimeMillis()): MemoryControlStats = synchronized(lock) {
        val effective = if (temporaryUntil > 0L && now < temporaryUntil) temporaryMode else baseMode
        MemoryControlStats(
            mode = effective,
            temporary = temporaryUntil > 0L && now < temporaryUntil,
            sinks = sinks.size,
            ttlEntries = ttls.size,
            ttlDue = ttls.count { it.value <= now },
            forgetRecords = deletions.size,
            blockedWrites = blockedWrites,
            totalDecisions = decisionSeq
        )
    }

    fun summary(now: Long = System.currentTimeMillis()): String = stats(now).summary()

    private fun persistLocked() {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val obj = JSONObject()
            obj.put("format", FORMAT_VERSION)
            obj.put("mode", baseMode.name)
            obj.put("tempMode", temporaryMode.name)
            obj.put("tempUntil", temporaryUntil)
            obj.put("blockedWrites", blockedWrites)
            obj.put("decisionSeq", decisionSeq)
            val ttlObj = JSONObject()
            ttls.forEach { (k, v) ->
                ttlObj.put(k, JSONObject().apply {
                    put("expiresAt", v)
                    put("reason", ttlReasons[k].orEmpty())
                })
            }
            obj.put("ttls", ttlObj)
            val del = JSONArray()
            deletions.toList().takeLast(50).forEach { d ->
                del.put(JSONObject().apply {
                    put("query", d.query)
                    put("tag", d.tag)
                    put("at", d.at)
                    put("total", d.total)
                    put("expiredTtls", d.expiredTtls)
                    val targetsObj = JSONObject()
                    d.targets.forEach { (k, v) -> targetsObj.put(k, v) }
                    put("targets", targetsObj)
                })
            }
            obj.put("deletions", del)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(obj.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(obj.toString())
                tmp.delete()
            }
        }
    }
}
