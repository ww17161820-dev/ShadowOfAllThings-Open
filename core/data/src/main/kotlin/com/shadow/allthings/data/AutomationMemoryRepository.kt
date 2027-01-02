package com.shadow.allthings.data

import android.content.ContentValues

/**
 * 技能卡 / 错题本 / 自造工具 / 审计日志。
 * 技能卡只接纳"全链路真实成功"的轨迹；失败轨迹一律进错题本，绝不污染技能库。
 */
class AutomationMemoryRepository(private val db: ShadowDb) {

    // ---------- 技能卡 ----------

    fun skills(): List<SkillCard> = db.rows(
        "SELECT * FROM skills ORDER BY success_count DESC, last_used DESC"
    ).map { r ->
        SkillCard(
            id = r.long("id"),
            name = r.str("name"),
            goal = r.str("goal"),
            keywords = r.str("keywords").split(',').filter { it.isNotBlank() },
            steps = r.str("steps"),
            successCount = r.int("success_count"),
            failCount = r.int("fail_count"),
            avgMs = r.long("avg_ms"),
            createdAt = r.long("created_at"),
            lastUsed = r.long("last_used")
        )
    }

    fun matchSkill(goal: String): SkillCard? {
        if (goal.isBlank()) return null
        val candidates = skills()
        if (candidates.isEmpty()) return null
        var best: SkillCard? = null
        var bestScore = 0.0
        for (card in candidates) {
            val score = maxOf(
                TextTokens.similarity(goal, card.goal),
                TextTokens.similarity(goal, card.name) * 0.9,
                TextTokens.similarity(goal, card.keywords.joinToString(" ")) * 0.8
            )
            if (score > bestScore) {
                bestScore = score
                best = card
            }
        }
        return if (bestScore >= 0.45) best else null
    }

    fun saveSkill(
        name: String,
        goal: String,
        keywords: List<String>,
        steps: String,
        successCount: Int,
        failCount: Int,
        avgMs: Long
    ): Long {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("name", name)
            put("goal", goal)
            put("keywords", keywords.joinToString(","))
            put("steps", steps)
            put("success_count", successCount)
            put("fail_count", failCount)
            put("avg_ms", avgMs)
            put("created_at", now)
            put("last_used", now)
        }
        return db.insert("skills", values)
    }

    fun touchSkill(id: Long) {
        db.exec("UPDATE skills SET last_used=?, success_count=success_count+1 WHERE id=?",
            arrayOf(System.currentTimeMillis(), id))
    }

    fun deleteSkill(id: Long) {
        db.exec("DELETE FROM skills WHERE id=?", arrayOf(id))
    }

    // ---------- 错题本 ----------

    fun mistakes(): List<MistakeEntry> = db.rows(
        "SELECT * FROM mistakes ORDER BY hits DESC, created_at DESC"
    ).map { r ->
        MistakeEntry(
            id = r.long("id"),
            goal = r.str("goal"),
            reason = r.str("reason"),
            steps = r.str("steps"),
            hits = r.int("hits", 1),
            createdAt = r.long("created_at")
        )
    }

    fun recordMistake(goal: String, reason: String, steps: String) {
        val existing = db.rows(
            "SELECT id, hits FROM mistakes WHERE goal=? AND reason=? LIMIT 1",
            arrayOf(goal, reason)
        ).firstOrNull()
        if (existing != null) {
            db.exec("UPDATE mistakes SET hits=hits+1 WHERE id=?", arrayOf(existing.long("id")))
        } else {
            db.insert("mistakes", ContentValues().apply {
                put("goal", goal)
                put("reason", reason)
                put("steps", steps)
                put("hits", 1)
                put("created_at", System.currentTimeMillis())
            })
        }
    }

    fun clearMistakes() {
        db.exec("DELETE FROM mistakes")
    }

    // ---------- 自造工具 ----------

    fun tools(): List<ToolEntry> = db.rows("SELECT * FROM tools ORDER BY created_at DESC").map { r ->
        ToolEntry(
            id = r.long("id"),
            name = r.str("name"),
            runtime = r.str("runtime", "python"),
            code = r.str("code"),
            description = r.str("description"),
            runs = r.int("runs"),
            createdAt = r.long("created_at")
        )
    }

    fun saveTool(name: String, runtime: String, code: String, description: String): Long =
        db.insert("tools", ContentValues().apply {
            put("name", name)
            put("runtime", runtime)
            put("code", code)
            put("description", description)
            put("runs", 0)
            put("created_at", System.currentTimeMillis())
        })

    fun incrementToolRuns(id: Long) {
        db.exec("UPDATE tools SET runs=runs+1 WHERE id=?", arrayOf(id))
    }

    fun deleteTool(id: Long) {
        db.exec("DELETE FROM tools WHERE id=?", arrayOf(id))
    }

    // ---------- 审计 ----------

    fun audit(category: String, action: String, detail: String = "") {
        db.insert("audit", ContentValues().apply {
            put("category", category)
            put("action", action)
            put("detail", detail.take(500))
            put("ts", System.currentTimeMillis())
        })
        db.exec("DELETE FROM audit WHERE id NOT IN (SELECT id FROM audit ORDER BY ts DESC LIMIT 500)")
    }

    fun audits(limit: Int = 100): List<AuditEntry> =
        db.rows("SELECT * FROM audit ORDER BY ts DESC LIMIT $limit").map { r ->
            AuditEntry(
                id = r.long("id"),
                category = r.str("category"),
                action = r.str("action"),
                detail = r.str("detail"),
                ts = r.long("ts")
            )
        }
}
