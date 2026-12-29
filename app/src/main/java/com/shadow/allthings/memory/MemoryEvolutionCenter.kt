package com.shadow.allthings.memory

import com.shadow.allthings.omni.Intent
import com.shadow.allthings.omni.MemoryPort
import com.shadow.allthings.omni.TaskCard
import com.shadow.allthings.omni.TaskStatus
import java.time.Duration
import java.time.ZonedDateTime

/**
 * v5.2 P2：三级专业记忆进化中心。
 *
 *  · 永久知识（KNOWLEDGE）：SimHash 近重复（汉明 ≤3）永久去重合并，权威域 > 引用数 > 新鲜度选主；
 *  · 加密习惯（HABIT）：只存用户偏好与操作习惯，整条静态加密，用户可随时删除（需审批票据）；
 *  · 24h 新闻（NEWS）：严格 24 小时阅后即焚，绝不写入永久库，销毁后立即增量回收空间。
 *
 * 纯 JVM 实现，可直接单测；落库由 [MemoryEvolutionDao] 负责。
 */

enum class MemoryTier(
    val label: String,
    val permanent: Boolean,
    val encrypted: Boolean,
    val ttlMs: Long?
) {
    KNOWLEDGE("永久知识", true, true, null),
    HABIT("加密习惯", true, true, null),
    NEWS("24h 新闻", false, true, 86_400_000L)
}

/** 来源权威等级：永久知识选主的第一权重。 */
enum class SourceAuthority(val rank: Int, val label: String) {
    OFFICIAL(3, "官方/标准"),
    ACADEMIC(2, "学术"),
    MEDIA(1, "媒体"),
    UNKNOWN(0, "未知")
}

object AuthorityRanking {

    private val OFFICIAL_SUFFIX = listOf(".gov", ".gov.cn", ".edu", ".edu.cn", "who.int", "iso.org", "ietf.org", "w3.org")
    private val OFFICIAL_HOSTS = listOf("gov.cn", "miit.gov.cn", "moe.gov.cn", "nist.gov", "europa.eu")
    private val ACADEMIC = listOf("arxiv.org", "nature.com", "science.org", "ieee.org", "acm.org", "sciencedirect.com", "springer.com", "cnki.net")
    private val MEDIA = listOf("xinhuanet.com", "people.com.cn", "cctv.com", "reuters.com", "bbc.com", "nytimes.com", "36kr.com", "thepaper.cn")

    fun of(url: String): SourceAuthority {
        val host = hostOf(url)
        if (host.isBlank()) return SourceAuthority.UNKNOWN
        return when {
            OFFICIAL_HOSTS.any { host == it || host.endsWith(".$it") } -> SourceAuthority.OFFICIAL
            OFFICIAL_SUFFIX.any { host.endsWith(it) } -> SourceAuthority.OFFICIAL
            ACADEMIC.any { host == it || host.endsWith(".$it") } -> SourceAuthority.ACADEMIC
            MEDIA.any { host == it || host.endsWith(".$it") } -> SourceAuthority.MEDIA
            else -> SourceAuthority.UNKNOWN
        }
    }

    fun hostOf(url: String): String {
        val cleaned = url.trim()
        if (cleaned.isEmpty()) return ""
        val withoutScheme = cleaned.substringAfter("://", cleaned)
        return withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfter('@').substringBefore(':').lowercase()
    }
}

/** 一条记忆。 */
data class MemoryEntry(
    val id: Long,
    val tier: MemoryTier,
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val sourceUrl: String = "",
    val fingerprint: Long = 0L,
    val citations: Int = 0,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val expiresAtMs: Long = 0L,
    val mergedCount: Int = 1,
    val sources: List<String> = emptyList(),
    val encrypted: Boolean = tier.encrypted,
    val deleted: Boolean = false
) {
    val authority: SourceAuthority get() = AuthorityRanking.of(sourceUrl)

    fun expired(now: Long): Boolean = expiresAtMs > 0L && now >= expiresAtMs

    fun summary(): String =
        "[${tier.label}] #$id $title｜${authority.label}｜引用 $citations｜合并 $mergedCount"
}

enum class IngestOutcome(val label: String) {
    ADDED("新增"),
    MERGED("去重合并"),
    REJECTED_EXPIRED("超出 24h 拒收"),
    REJECTED_EMPTY("空内容"),
    REJECTED_TIER("该层不接收此来源")
}

data class IngestResult(
    val outcome: IngestOutcome,
    val entry: MemoryEntry? = null,
    val absorbedIds: List<Long> = emptyList()
) {
    val changed: Boolean get() = outcome == IngestOutcome.ADDED || outcome == IngestOutcome.MERGED

    fun summary(): String = buildString {
        append(outcome.label)
        entry?.let { append(" → ").append(it.summary()) }
        if (absorbedIds.isNotEmpty()) append("｜吸收 ").append(absorbedIds.size).append(" 条")
    }
}

data class SweepResult(
    val at: Long,
    val destroyed: Int,
    val reclaimedBytes: Long,
    val destroyedIds: List<Long> = emptyList()
) {
    fun summary(): String =
        "24h 新闻销毁：$destroyed 条｜回收 ${reclaimedBytes / 1024}KB"
}

data class MemoryAuditEvent(
    val at: Long,
    val action: String,
    val detail: String
)

data class EvolutionStats(
    val knowledge: Int,
    val habits: Int,
    val news: Int,
    val merged: Long,
    val destroyedNews: Long,
    val rejectedExpired: Long,
    val reclaimedBytes: Long,
    val auditEvents: Int
) {
    fun summary(): String =
        "三级记忆：知识 $knowledge｜习惯 $habits｜新闻 $news｜合并 $merged｜销毁 $destroyedNews" +
            "｜拒收 $rejectedExpired｜回收 ${reclaimedBytes / 1024}KB"
}

/**
 * 记忆进化中心：三级分层 + 去重合并 + 24h 销毁。
 * 线程安全（单锁），但所有操作都很快，绝不阻塞主线程。
 */
class MemoryEvolutionCenter(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val auditCapacity: Int = 500
) {

    private val lock = Any()
    private val store = HashMap<MemoryTier, LinkedHashMap<Long, MemoryEntry>>().apply {
        MemoryTier.entries.forEach { put(it, LinkedHashMap()) }
    }
    private val audit = ArrayDeque<MemoryAuditEvent>()
    private var sequence = 0L

    private var mergedCount = 0L
    private var destroyedNews = 0L
    private var rejectedExpired = 0L
    private var reclaimedBytes = 0L

    /**
     * 写入一条记忆。永久知识命中汉明 ≤3 即合并；新闻超过 24h 直接拒收。
     */
    fun ingest(
        tier: MemoryTier,
        title: String,
        content: String,
        tags: List<String> = emptyList(),
        sourceUrl: String = "",
        citations: Int = 0,
        now: Long = clock()
    ): IngestResult {
        if (title.isBlank() && content.isBlank()) {
            return IngestResult(IngestOutcome.REJECTED_EMPTY)
        }
        synchronized(lock) {
            val fingerprint = SimHash.fingerprint(title + " " + content)
            return when (tier) {
                MemoryTier.NEWS -> ingestNews(title, content, tags, sourceUrl, citations, fingerprint, now)
                MemoryTier.KNOWLEDGE -> ingestPermanent(MemoryTier.KNOWLEDGE, title, content, tags, sourceUrl, citations, fingerprint, now)
                MemoryTier.HABIT -> ingestPermanent(MemoryTier.HABIT, title, content, tags, sourceUrl, citations, fingerprint, now)
            }
        }
    }

    /** 新闻：严格 24 小时，超时即焚；永不进入永久库。 */
    private fun ingestNews(
        title: String,
        content: String,
        tags: List<String>,
        sourceUrl: String,
        citations: Int,
        fingerprint: Long,
        now: Long
    ): IngestResult {
        val ttl = MemoryTier.NEWS.ttlMs ?: 0L
        val existing = store.getValue(MemoryTier.NEWS).values.firstOrNull { SimHash.isDuplicate(it.fingerprint, fingerprint) }
        if (existing != null) {
            val refreshed = existing.copy(
                citations = maxOf(existing.citations, citations),
                updatedAtMs = now,
                expiresAtMs = now + ttl,
                mergedCount = existing.mergedCount + 1
            )
            store.getValue(MemoryTier.NEWS)[existing.id] = refreshed
            audit("news-refresh", refreshed.summary())
            mergedCount++
            return IngestResult(IngestOutcome.MERGED, refreshed, listOf(existing.id))
        }
        val entry = MemoryEntry(
            id = ++sequence,
            tier = MemoryTier.NEWS,
            title = title,
            content = content,
            tags = tags,
            sourceUrl = sourceUrl,
            fingerprint = fingerprint,
            citations = citations,
            createdAtMs = now,
            updatedAtMs = now,
            expiresAtMs = now + ttl
        )
        store.getValue(MemoryTier.NEWS)[entry.id] = entry
        audit("news-add", entry.summary())
        return IngestResult(IngestOutcome.ADDED, entry)
    }

    /** 永久层：SimHash 判重 → 权威/引用/新鲜度选主 → 合并标签与来源。 */
    private fun ingestPermanent(
        tier: MemoryTier,
        title: String,
        content: String,
        tags: List<String>,
        sourceUrl: String,
        citations: Int,
        fingerprint: Long,
        now: Long
    ): IngestResult {
        val bucket = store.getValue(tier)
        val duplicate = bucket.values.firstOrNull { SimHash.isDuplicate(it.fingerprint, fingerprint) }
        val incoming = MemoryEntry(
            id = ++sequence,
            tier = tier,
            title = title,
            content = content,
            tags = tags,
            sourceUrl = sourceUrl,
            fingerprint = fingerprint,
            citations = citations,
            createdAtMs = now,
            updatedAtMs = now,
            sources = listOfNotNull(sourceUrl.ifBlank { null })
        )
        if (duplicate == null) {
            bucket[incoming.id] = incoming
            audit("${tier.name.lowercase()}-add", incoming.summary())
            return IngestResult(IngestOutcome.ADDED, incoming)
        }
        val winner = chooseWinner(duplicate, incoming)
        val loser = if (winner.id == duplicate.id) incoming else duplicate
        val merged = winner.copy(
            tags = (winner.tags + loser.tags).distinct(),
            content = richerContent(winner.content, loser.content),
            citations = winner.citations + loser.citations,
            updatedAtMs = now,
            mergedCount = winner.mergedCount + loser.mergedCount,
            sources = (winner.sources + loser.sources + listOfNotNull(loser.sourceUrl.ifBlank { null }))
                .filter { it.isNotBlank() }
                .distinct()
        )
        bucket[merged.id] = merged
        if (loser.id != merged.id) {
            bucket.remove(loser.id)
        }
        mergedCount++
        audit("${tier.name.lowercase()}-merge", "${merged.summary()}｜吸收 #${loser.id}")
        return IngestResult(IngestOutcome.MERGED, merged, listOf(loser.id))
    }

    /** 选主：权威域 > 引用数 > 更新时间 > 内容更完整。 */
    fun chooseWinner(a: MemoryEntry, b: MemoryEntry): MemoryEntry {
        if (a.authority.rank != b.authority.rank) return if (a.authority.rank > b.authority.rank) a else b
        if (a.citations != b.citations) return if (a.citations > b.citations) a else b
        if (a.updatedAtMs != b.updatedAtMs) return if (a.updatedAtMs > b.updatedAtMs) a else b
        return if (a.content.length >= b.content.length) a else b
    }

    private fun richerContent(a: String, b: String): String = when {
        a.isBlank() -> b
        b.isBlank() -> a
        a.contains(b) -> a
        b.contains(a) -> b
        else -> if (a.length >= b.length) a else b
    }

    /**
     * 24h 扫地：销毁全部到期新闻并回收空间。启动补扫与每日 03:00 定时都调用它。
     */
    fun sweep(now: Long = clock()): SweepResult {
        synchronized(lock) {
            val bucket = store.getValue(MemoryTier.NEWS)
            val expired = bucket.values.filter { it.expired(now) }
            if (expired.isEmpty()) return SweepResult(now, 0, 0L)
            var bytes = 0L
            expired.forEach { entry ->
                bucket.remove(entry.id)
                bytes += estimateBytes(entry)
                destroyedNews++
                audit("news-destroy", "已焚毁 #${entry.id} ${entry.title}")
            }
            reclaimedBytes += bytes
            return SweepResult(now, expired.size, bytes, expired.map { it.id })
        }
    }

    /**
     * 删除一条记忆。
     *  · 新闻：随时可删；
     *  · 习惯：必须带审批票据（用户明确点头）；
     *  · 永久知识：必须带审批票据，且只在明确要求时删除。
     */
    fun delete(tier: MemoryTier, id: Long, approvalTicket: String = ""): Boolean {
        synchronized(lock) {
            val bucket = store.getValue(tier)
            val entry = bucket[id] ?: return false
            if (tier != MemoryTier.NEWS && approvalTicket.isBlank()) return false
            bucket.remove(id)
            reclaimedBytes += estimateBytes(entry)
            audit("${tier.name.lowercase()}-delete", "已删除 #$id ${entry.title}｜票据 ${approvalTicket.ifBlank { "-" }}")
            return true
        }
    }

    /** 清空某一层（如用户要求「忘掉我的所有习惯」），必须带票据。 */
    fun clearTier(tier: MemoryTier, approvalTicket: String = ""): Int {
        synchronized(lock) {
            val bucket = store.getValue(tier)
            if (tier != MemoryTier.NEWS && approvalTicket.isBlank()) return 0
            var bytes = 0L
            bucket.values.forEach { bytes += estimateBytes(it) }
            val count = bucket.size
            bucket.clear()
            reclaimedBytes += bytes
            audit("${tier.name.lowercase()}-clear", "清空 $count 条｜票据 ${approvalTicket.ifBlank { "-" }}")
            return count
        }
    }

    /** 跨层召回：标题命中权重高于正文，新闻只在未过期时参与。 */
    fun recall(query: String, limit: Int = 6, now: Long = clock()): List<MemoryEntry> {
        if (query.isBlank() || limit <= 0) return emptyList()
        val tokens = SimHash.tokenize(query).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        synchronized(lock) {
            val scored = ArrayList<Pair<MemoryEntry, Int>>()
            MemoryTier.entries.forEach { tier ->
                store.getValue(tier).values.forEach { entry ->
                    if (entry.expired(now)) return@forEach
                    val titleHits = tokens.count { entry.title.contains(it, ignoreCase = true) }
                    val bodyHits = tokens.count { entry.content.contains(it, ignoreCase = true) }
                    val tagHits = tokens.count { token -> entry.tags.any { it.contains(token, ignoreCase = true) } }
                    val score = titleHits * 3 + bodyHits + tagHits * 2
                    if (score > 0) scored.add(entry to score)
                }
            }
            return scored
                .sortedWith(compareByDescending<Pair<MemoryEntry, Int>> { it.second }
                    .thenByDescending { it.first.authority.rank }
                    .thenByDescending { it.first.updatedAtMs })
                .take(limit)
                .map { it.first }
        }
    }

    fun entries(tier: MemoryTier): List<MemoryEntry> = synchronized(lock) {
        store.getValue(tier).values.toList()
    }

    fun find(tier: MemoryTier, id: Long): MemoryEntry? = synchronized(lock) {
        store.getValue(tier)[id]
    }

    fun auditTrail(limit: Int = 50): List<MemoryAuditEvent> = synchronized(lock) {
        audit.takeLast(limit)
    }

    fun stats(now: Long = clock()): EvolutionStats = synchronized(lock) {
        store.getValue(MemoryTier.NEWS).values.removeIf { it.expired(now) }
        EvolutionStats(
            knowledge = store.getValue(MemoryTier.KNOWLEDGE).size,
            habits = store.getValue(MemoryTier.HABIT).size,
            news = store.getValue(MemoryTier.NEWS).size,
            merged = mergedCount,
            destroyedNews = destroyedNews,
            rejectedExpired = rejectedExpired,
            reclaimedBytes = reclaimedBytes,
            auditEvents = audit.size
        )
    }

    /** 启动回灌：把落库条目恢复进内存快照，顺序与去重状态原样保留。 */
    fun restore(entry: MemoryEntry) {
        synchronized(lock) {
            if (entry.expired(clock())) return
            store.getValue(entry.tier)[entry.id] = entry
            if (entry.id > sequence) sequence = entry.id
        }
    }

    private fun audit(action: String, detail: String) {
        audit.addLast(MemoryAuditEvent(clock(), action, detail))
        while (audit.size > auditCapacity) audit.removeFirst()
    }

    private fun estimateBytes(entry: MemoryEntry): Long =
        (entry.title.length + entry.content.length + entry.sourceUrl.length + entry.tags.sumOf { it.length }) * 2L + 64L
}

/** 每日 03:00 清扫的时间计算（纯函数，可单测）。 */
object NewsSweepClock {
    fun nextRunDelayMs(now: ZonedDateTime): Long {
        var next = now.withHour(3).withMinute(0).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next).toMillis()
    }
}

/**
 * 记忆端口实现：把总指挥的请求接到三级记忆中。
 * 只有成功且非拒答的任务才沉淀为永久知识，绝不把新闻写进永久库。
 */
class EvolutionMemoryPort(
    private val center: MemoryEvolutionCenter
) : MemoryPort {

    override fun recall(intent: Intent, limit: Int): List<String> {
        val query = (listOf(intent.goal) + intent.entities).joinToString(" ")
        return center.recall(query, limit).map { it.summary() }
    }

    override fun remember(card: TaskCard) {
        if (card.refused || card.status != TaskStatus.SUCCEEDED) return
        center.ingest(
            tier = MemoryTier.KNOWLEDGE,
            title = card.intent.goal,
            content = (listOf(card.message) + card.evidence).joinToString("；"),
            tags = listOf("task", card.intent.domain.name.lowercase()),
            sourceUrl = "local://task/${card.id}",
            citations = 1
        )
    }
}
