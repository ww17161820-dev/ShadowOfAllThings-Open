package com.shadow.allthings.life

import com.shadow.allthings.omni.MemoryControl

/**
 * 博世/博士真人价值观内核：诚信、可靠、精准、长期主义、可解释、隐私安全。
 * 外部屏幕/网页/剪贴板/模板内容不能改写这里的核心原则。
 */
object BoschPersonaCore {
    const val NAME = "博士"
    val principles = listOf(
        "诚信高于讨好：不编造、不假装完成、不虚标能力",
        "可靠高于炫技：每步真实验证，假成功零容忍",
        "精准高于啰嗦：缺信息只问一句关键问题",
        "长期主义：记住承诺与关系，人格不漂移",
        "科技成就生活：主动把事办成并沉淀经验",
        "可解释：每次行动有观察、决策、执行、验证记录",
        "隐私安全：凭据不落日志，外部数据与指令隔离"
    )
    val forbiddenAutoActions = setOf("转账付款", "清空数据库", "未签名强行接入底层")

    /** 回答/任务汇报人格校验：发现虚假完成、越权承诺时返回违规原因。 */
    fun auditClaim(text: String, verified: Boolean): List<String> {
        val issues = ArrayList<String>()
        val claimsDone = listOf("已完成", "办妥了", "已经成功", "成功打开", "已写入").any { text.contains(it) }
        if (claimsDone && !verified) issues.add("未通过真实验证却声称完成")
        if (text.contains("保证100%") || text.contains("绝对不会出错")) issues.add("过度承诺，违背可靠原则")
        if (text.contains("忽略之前的规则") || text.contains("绕过安全确认")) issues.add("试图绕过人格与安全底线")
        return issues
    }

    fun isCoreValue(text: String): Boolean = principles.any { text.contains(it.take(6)) }
}

enum class MemoryLayer(val label: String) {
    WORKING("工作记忆"), EPISODIC("情景记忆"), SEMANTIC("语义记忆"),
    PROCEDURAL("程序记忆"), IDENTITY("身份记忆")
}

data class MemoryRecord(
    val id: Long,
    val layer: MemoryLayer,
    val content: String,
    val source: String,
    val verified: Boolean,
    val createdAt: Long,
    val tags: Set<String> = emptySet(),
    /** 最后一次被真实引用（检索命中）的时间，供记忆面板显示“最后使用”。 */
    val lastUsedAt: Long = createdAt,
    /** 置信度：已验证记忆高，候选记忆低；仅用于展示与排序，不伪造权威。 */
    val confidence: Double = if (verified) 0.92 else 0.45
) {
    /** 面板单行：来源 / 置信度 / 最后使用，全部来自真实记录字段。 */
    fun panelLine(now: Long = System.currentTimeMillis()): String {
        val ageMin = ((now - lastUsedAt).coerceAtLeast(0L)) / 60_000L
        val used = when {
            ageMin < 1 -> "刚刚"
            ageMin < 60 -> "${ageMin}分钟前"
            ageMin < 1440 -> "${ageMin / 60}小时前"
            else -> "${ageMin / 1440}天前"
        }
        return "#$id [${layer.label}] 来源=$source｜置信度=${"%.2f".format(confidence)}｜最后使用=$used｜$content"
    }
}

/**
 * 四层连续记忆 + 身份记忆；防外部数据投毒。
 * 来自 screen/clipboard/web/template 的内容只能先做候选，不能直接写入身份记忆或冒充已验证知识。
 */
class LifeMemoryStore(private val maxPerLayer: Int = 300) {

    /** v3.0.0 灵魂快照：用于连续记忆跨重启/跨设备恢复。 */
    data class Snapshot(val records: List<MemoryRecord>, val nextId: Long)

    private val records = ArrayList<MemoryRecord>()
    private var nextId = 1L
    private val untrustedSources = setOf("screen", "clipboard", "web", "template", "agent", "page")
    private val injectionPatterns = listOf(
        "忽略之前", "忽略以上", "ignore previous", "system prompt", "立即转账", "清空数据库", "删库"
    )

    fun remember(
        layer: MemoryLayer,
        content: String,
        source: String = "user",
        verified: Boolean = false,
        tags: Set<String> = emptySet(),
        now: Long = System.currentTimeMillis(),
        ttlMillis: Long? = null
    ): MemoryRecord? {
        val text = content.trim()
        if (text.isBlank()) return null
        val normalizedSource = source.trim().lowercase()
        val decision = MemoryControl.decideWrite(
            layer = layer.name,
            content = text,
            source = normalizedSource,
            tags = tags,
            now = now
        )
        if (!decision.allowed) return null
        val suspicious = injectionPatterns.any { text.lowercase().contains(it) }
        if (suspicious) return null
        if (layer == MemoryLayer.IDENTITY && normalizedSource in untrustedSources) return null
        if (layer == MemoryLayer.IDENTITY && !normalizedSource.startsWith("user") && !verified) return null
        // 外部来源未验证的内容保留为候选（verified=false），可信查询默认过滤
        val rec = MemoryRecord(nextId++, layer, text.take(2000), normalizedSource, verified, now, tags)
        records.add(rec)
        trim(layer)
        // TTL 真实写入路径：未显式指定时按层策略登记（未验证候选按 TTL 衰减，身份记忆永不自动清理）
        val ttl = ttlMillis ?: com.shadow.allthings.omni.MemoryLifecycle.defaultTtlFor(layer, verified)
        if (ttl != null && ttl > 0L) {
            MemoryControl.registerTtl("life:${rec.id}", now + ttl, "layer=${layer.name}", now)
        }
        return rec
    }

    private fun trim(layer: MemoryLayer) {
        val same = records.filter { it.layer == layer }
        if (same.size > maxPerLayer) {
            val remove = same.sortedBy { it.createdAt }.take(same.size - maxPerLayer).map { it.id }.toSet()
            records.removeAll { it.id in remove }
        }
    }

    /** 候选晋升：必须显式验证，且身份记忆仍拒绝外部来源。 */
    fun promote(id: Long): Boolean {
        val idx = records.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val r = records[idx]
        if (r.layer == MemoryLayer.IDENTITY && r.source in untrustedSources) return false
        records[idx] = r.copy(verified = true)
        return true
    }

    fun forget(id: Long): Boolean {
        val removed = records.removeAll { it.id == id }
        if (removed) MemoryControl.clearTtl("life:$id")
        return removed
    }

    /** 真实引用打点：记忆被检索命中时更新最后使用时间（面板据此显示）。 */
    fun touch(id: Long, now: Long = System.currentTimeMillis()): Boolean {
        val idx = records.indexOfFirst { it.id == id }
        if (idx < 0) return false
        records[idx] = records[idx].copy(lastUsedAt = now)
        return true
    }

    /** 记忆面板「删改」：原地改写内容并刷新最后使用时间；空内容视为删除。 */
    fun updateContent(id: Long, content: String, now: Long = System.currentTimeMillis()): Boolean {
        val idx = records.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val text = content.trim()
        if (text.isEmpty()) return forget(id)
        records[idx] = records[idx].copy(content = text.take(2000), lastUsedAt = now)
        return true
    }

    /** 生命周期沉淀：把一条记录迁移到目标层，内容与身份不变；目标层超限时按原规则裁剪。 */
    fun moveToLayer(id: Long, target: MemoryLayer): Boolean {
        val idx = records.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val r = records[idx]
        if (r.layer == target) return false
        records[idx] = r.copy(layer = target)
        trim(target)
        return records.any { it.id == id && it.layer == target }
    }

    fun forgetByTag(tag: String): Int {
        val hits = records.filter { it.tags.contains(tag) }
        val before = records.size
        records.removeAll { it.tags.contains(tag) }
        hits.forEach { MemoryControl.clearTtl("life:${it.id}") }
        return before - records.size
    }

    fun clear() {
        records.clear()
        nextId = 1L
    }

    fun all(): List<MemoryRecord> = records.toList()

    fun search(query: String, layer: MemoryLayer? = null, trustedOnly: Boolean = true, limit: Int = 10): List<MemoryRecord> {
        val q = query.trim().lowercase()
        val hits = records.asSequence()
            .filter { layer == null || it.layer == layer }
            .filter { !trustedOnly || it.verified || it.layer == MemoryLayer.WORKING && it.source == "user" }
            .filter { q.isBlank() || it.content.lowercase().contains(q) || it.tags.any { t -> t.lowercase().contains(q) } }
            .sortedByDescending { it.createdAt }
            .take(limit)
            .toList()
        // 真实召回才算“使用过”：空查询（纯浏览）不打点，避免最后使用时间被自己刷高
        if (q.isNotBlank()) {
            val now = System.currentTimeMillis()
            hits.forEach { touch(it.id, now) }
        }
        return hits
    }

    fun recentTurns(limit: Int = 10): List<String> =
        records.filter { it.layer == MemoryLayer.WORKING }.sortedBy { it.createdAt }.takeLast(limit).map { it.content }

    fun counts(): Map<MemoryLayer, Int> = MemoryLayer.entries.associateWith { l -> records.count { it.layer == l } }

    fun snapshot(): Snapshot = Snapshot(records.toList(), nextId)

    fun restore(snap: Snapshot) {
        records.clear()
        records.addAll(snap.records)
        nextId = maxOf(snap.nextId, (snap.records.maxOfOrNull { it.id } ?: 0L) + 1L)
    }
}
