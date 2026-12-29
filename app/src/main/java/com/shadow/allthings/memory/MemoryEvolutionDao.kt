package com.shadow.allthings.memory

import android.content.ContentValues
import com.shadow.allthings.core.ComputeLane
import com.shadow.allthings.core.JobPriority
import com.shadow.allthings.core.RuntimeCore
import com.shadow.allthings.data.ShadowDb

/**
 * v5.2 P2：三级记忆落库层。
 *
 * 三张表严格隔离：
 *  · memory_entries —— 永久知识 + 加密习惯（整库 SQLCipher 加密，静态即密文）；
 *  · memory_news    —— 24h 新闻暂存，到期整行物理删除；
 *  · memory_audit   —— 所有新增 / 合并 / 删除 / 焚毁动作的审计流水。
 */
class MemoryEvolutionDao(private val db: ShadowDb) {

    fun ensureSchema() {
        db.exec(
            """
            CREATE TABLE IF NOT EXISTS memory_entries(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              tier TEXT NOT NULL,
              title TEXT NOT NULL,
              content TEXT NOT NULL,
              tags TEXT NOT NULL DEFAULT '',
              source_url TEXT NOT NULL DEFAULT '',
              fingerprint INTEGER NOT NULL DEFAULT 0,
              citations INTEGER NOT NULL DEFAULT 0,
              created_at INTEGER NOT NULL DEFAULT 0,
              updated_at INTEGER NOT NULL DEFAULT 0,
              merged_count INTEGER NOT NULL DEFAULT 1,
              encrypted INTEGER NOT NULL DEFAULT 1,
              deleted INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.exec(
            """
            CREATE TABLE IF NOT EXISTS memory_news(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              title TEXT NOT NULL,
              content TEXT NOT NULL,
              tags TEXT NOT NULL DEFAULT '',
              source_url TEXT NOT NULL DEFAULT '',
              fingerprint INTEGER NOT NULL DEFAULT 0,
              citations INTEGER NOT NULL DEFAULT 0,
              created_at INTEGER NOT NULL DEFAULT 0,
              expires_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.exec(
            """
            CREATE TABLE IF NOT EXISTS memory_audit(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              at INTEGER NOT NULL DEFAULT 0,
              action TEXT NOT NULL,
              detail TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.exec("CREATE INDEX IF NOT EXISTS idx_memory_tier ON memory_entries(tier)")
        db.exec("CREATE INDEX IF NOT EXISTS idx_memory_news_expire ON memory_news(expires_at)")
    }

    fun insertEntry(entry: MemoryEntry): Long {
        val values = ContentValues().apply {
            put("tier", entry.tier.name)
            put("title", entry.title)
            put("content", entry.content)
            put("tags", entry.tags.joinToString(","))
            put("source_url", entry.sourceUrl)
            put("fingerprint", entry.fingerprint)
            put("citations", entry.citations)
            put("created_at", entry.createdAtMs)
            put("updated_at", entry.updatedAtMs)
            put("merged_count", entry.mergedCount)
            put("encrypted", if (entry.encrypted) 1 else 0)
            put("deleted", if (entry.deleted) 1 else 0)
        }
        return db.insert("memory_entries", values)
    }

    fun updateEntry(entry: MemoryEntry) {
        db.exec(
            "UPDATE memory_entries SET title=?, content=?, tags=?, citations=?, updated_at=?, merged_count=? WHERE id=?",
            arrayOf(
                entry.title,
                entry.content,
                entry.tags.joinToString(","),
                entry.citations,
                entry.updatedAtMs,
                entry.mergedCount,
                entry.id
            )
        )
    }

    fun deleteEntry(tier: MemoryTier, id: Long) {
        db.exec("DELETE FROM memory_entries WHERE id=? AND tier=?", arrayOf(id, tier.name))
    }

    fun listEntries(tier: MemoryTier, limit: Int = 200): List<MemoryEntry> =
        db.rows(
            "SELECT * FROM memory_entries WHERE tier=? AND deleted=0 ORDER BY updated_at DESC LIMIT ?",
            arrayOf(tier.name, limit.toString())
        ).map { row ->
            MemoryEntry(
                id = row.long("id"),
                tier = MemoryTier.entries.firstOrNull { it.name == row.str("tier") } ?: tier,
                title = row.str("title"),
                content = row.str("content"),
                tags = row.str("tags").split(',').filter { it.isNotBlank() },
                sourceUrl = row.str("source_url"),
                fingerprint = row.long("fingerprint"),
                citations = row.int("citations"),
                createdAtMs = row.long("created_at"),
                updatedAtMs = row.long("updated_at"),
                mergedCount = row.int("merged_count", 1),
                encrypted = row.bool("encrypted", true)
            )
        }

    fun countEntries(tier: MemoryTier): Int =
        db.count("memory_entries", "tier=? AND deleted=0", arrayOf(tier.name))

    fun insertNews(entry: MemoryEntry): Long {
        val values = ContentValues().apply {
            put("title", entry.title)
            put("content", entry.content)
            put("tags", entry.tags.joinToString(","))
            put("source_url", entry.sourceUrl)
            put("fingerprint", entry.fingerprint)
            put("citations", entry.citations)
            put("created_at", entry.createdAtMs)
            put("expires_at", entry.expiresAtMs)
        }
        return db.insert("memory_news", values)
    }

    fun listNews(now: Long, limit: Int = 200): List<MemoryEntry> =
        db.rows(
            "SELECT * FROM memory_news WHERE expires_at > ? ORDER BY created_at DESC LIMIT ?",
            arrayOf(now.toString(), limit.toString())
        ).map { row ->
            MemoryEntry(
                id = row.long("id"),
                tier = MemoryTier.NEWS,
                title = row.str("title"),
                content = row.str("content"),
                tags = row.str("tags").split(',').filter { it.isNotBlank() },
                sourceUrl = row.str("source_url"),
                fingerprint = row.long("fingerprint"),
                citations = row.int("citations"),
                createdAtMs = row.long("created_at"),
                expiresAtMs = row.long("expires_at")
            )
        }

    /** 物理删除全部到期新闻，返回删除条数；随后由调用方触发增量回收。 */
    fun purgeExpiredNews(now: Long): Int {
        val count = db.count("memory_news", "expires_at <= ?", arrayOf(now.toString()))
        if (count > 0) {
            db.exec("DELETE FROM memory_news WHERE expires_at <= ?", arrayOf(now.toString()))
        }
        return count
    }

    fun appendAudit(at: Long, action: String, detail: String) {
        val values = ContentValues().apply {
            put("at", at)
            put("action", action)
            put("detail", detail)
        }
        db.insert("memory_audit", values)
    }

    /** 审计流水只保留最近 2,000 条，避免无限膨胀。 */
    fun trimAudit(keep: Int = 2000) {
        db.exec(
            "DELETE FROM memory_audit WHERE id NOT IN (SELECT id FROM memory_audit ORDER BY id DESC LIMIT ?)",
            arrayOf(keep)
        )
    }
}

/**
 * 三级记忆运行时：把纯逻辑中心与落库、后台维护串起来。
 * 所有重活都压进 SYSTEM 车道，主线程只读内存快照。
 */
object MemoryEvolutionRuntime {

    @Volatile
    private var centerInstance: MemoryEvolutionCenter? = null

    @Volatile
    private var daoInstance: MemoryEvolutionDao? = null

    val center: MemoryEvolutionCenter
        get() = centerInstance ?: MemoryEvolutionCenter().also { centerInstance = it }

    fun attach(db: ShadowDb): MemoryEvolutionCenter {
        val dao = MemoryEvolutionDao(db)
        dao.ensureSchema()
        val center = MemoryEvolutionCenter()
        // 启动即把永久层与未过期新闻捞回内存，界面刷新不查库
        dao.listEntries(MemoryTier.KNOWLEDGE, 500).forEach { center.restore(it) }
        dao.listEntries(MemoryTier.HABIT, 500).forEach { center.restore(it) }
        dao.listNews(System.currentTimeMillis(), 300).forEach { center.restore(it) }
        daoInstance = dao
        centerInstance = center
        return center
    }

    fun dao(): MemoryEvolutionDao? = daoInstance

    /** 启动补扫：清掉进程被杀期间到期的新闻，并增量回收空间。 */
    fun sweepOnBoot(db: ShadowDb, now: Long = System.currentTimeMillis()) {
        RuntimeCore.submit(ComputeLane.SYSTEM, JobPriority.LOW) {
            val result = center.sweep(now)
            val purged = daoInstance?.let { dao ->
                val deleted = dao.purgeExpiredNews(now)
                if (deleted > 0) dao.appendAudit(now, "news-purge", "物理删除 $deleted 条到期新闻")
                deleted
            } ?: 0
            if (result.destroyed > 0 || purged > 0) db.incrementalVacuum()
        }
    }

    /** 写入并落库：返回合并/新增结果。 */
    fun ingest(
        tier: MemoryTier,
        title: String,
        content: String,
        tags: List<String> = emptyList(),
        sourceUrl: String = "",
        citations: Int = 0,
        now: Long = System.currentTimeMillis()
    ): IngestResult {
        val result = center.ingest(tier, title, content, tags, sourceUrl, citations, now)
        val dao = daoInstance
        if (dao != null && result.changed) {
            val entry = result.entry
            if (entry != null) {
                if (tier == MemoryTier.NEWS) {
                    dao.insertNews(entry)
                } else if (result.outcome == IngestOutcome.ADDED) {
                    dao.insertEntry(entry)
                } else {
                    dao.updateEntry(entry)
                    result.absorbedIds.forEach { dao.deleteEntry(tier, it) }
                }
                dao.appendAudit(now, "${tier.name.lowercase()}-${result.outcome.name.lowercase()}", result.summary())
            }
        }
        return result
    }
}
