package com.shadow.allthings.knowledge

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * v2.0 可信知识晋升：
 * 候选池 candidate_knowledge → 多源/权威交叉验证 → verified(global)
 * 本机真机实操成功 + postcondition 验证通过 → verified_practice(device/app_version 作用域)
 * 个人经验不会被卡死在候选池，但也不会盲目冒充全局事实。
 */
class KnowledgePromotion(private val file: File? = null) {

    data class Candidate(
        val id: String,
        val claim: String,
        val answer: String,
        val sources: List<String> = emptyList(),
        val engine: String = "",
        val verified: Boolean = false,
        val verifiedKind: String = "candidate", // candidate | source | cross_source | local_practice
        val scope: String = "global",           // global | device:<id> | app:<pkg>@<ver>
        val evidenceTraceId: String = "",
        val postcondition: String = "",
        val createdAt: Long = System.currentTimeMillis(),
        val verifiedAt: Long = 0L
    )

    private val items = LinkedHashMap<String, Candidate>()

    init { load() }

    @Synchronized
    fun addCandidate(
        claim: String,
        answer: String,
        sources: List<String> = emptyList(),
        engine: String = ""
    ): Candidate {
        val id = fingerprint(claim)
        // 2.1.1 P1-19：投毒防护——候选入池前必须先过注入排毒门，命中即丢弃（不落库）
        if (com.shadow.allthings.runtime.WebContentIsolator.containsInjection(claim) ||
            com.shadow.allthings.runtime.WebContentIsolator.containsInjection(answer)
        ) {
            return Candidate(id, claim.trim(), "", emptyList(), engine)
        }
        val old = items[id]
        if (old != null) {
            // 2.1.1 P1-19：已晋升的权威条目严禁被后续未核验的更长候选覆盖并继承 verified
            if (old.verified && old.verifiedKind != "candidate") {
                val merged = old.copy(sources = (old.sources + sources).distinct().take(12))
                items[id] = merged
                save()
                return merged
            }
            // 合并来源，不覆盖已晋升状态
            val merged = old.copy(
                sources = (old.sources + sources).distinct().take(12),
                answer = if (answer.length > old.answer.length) answer else old.answer,
                engine = engine.ifBlank { old.engine }
            )
            items[id] = merged
            save()
            return merged
        }
        val c = Candidate(id, claim.trim(), answer.trim(), sources.distinct(), engine)
        items[id] = c
        save()
        return c
    }

    fun get(id: String): Candidate? = items[id]

    fun all(): List<Candidate> = items.values.toList()

    /**
     * 多源/权威晋升：同事实 ≥2 个独立域名，或权威站点（gov/edu/wikipedia/官方）来源。
     * 否则留在候选池。
     */
    @Synchronized
    fun promoteBySources(id: String): Candidate? {
        val c = items[id] ?: return null
        if (c.verifiedKind == "local_practice" || c.verifiedKind == "cross_source") return c
        val domains = c.sources.mapNotNull { hostOf(it) }.distinct()
        // 2.1.1 P1-19：严格点边界——evilwikipedia.org / wikipedia.org.evil.com / fake-wikipedia.org 一律不算权威
        val authoritative = domains.any { d -> isAuthoritativeHost(d) }
        val kind = when {
            authoritative -> "source"
            domains.size >= 2 -> "cross_source"
            else -> "candidate"
        }
        if (kind == "candidate") return c
        val updated = c.copy(verified = true, verifiedKind = kind, verifiedAt = System.currentTimeMillis(), scope = "global")
        items[id] = updated
        save()
        return updated
    }

    /**
     * 本机真机实操验真晋升：工作流/技能实际执行成功且 postcondition 达成，
     * 立即高可信，并记录 traceId 与作用域（避免一次偶然成功膨胀成全局事实）。
     */
    @Synchronized
    fun promoteByPractice(
        id: String,
        traceId: String,
        postcondition: String,
        appScope: String = "device",
        sessionKey: String = ""
    ): Candidate? {
        val c = items[id] ?: return null
        val old = c.evidenceTraceId.takeIf { it.isNotBlank() && it != traceId }
        val evidence = if (old.isNullOrBlank()) "trace:$traceId" else "trace:$traceId;prev:$old"
        val updated = c.copy(
            verified = true,
            verifiedKind = "local_practice",
            scope = if (appScope.contains(":")) appScope else "device:${appScope.ifBlank { "local" }}",
            evidenceTraceId = evidence,
            postcondition = postcondition,
            verifiedAt = System.currentTimeMillis()
        )
        items[id] = updated
        save()
        return updated
    }

    /** 实战胜率衰减：App 升级/页面变化或连续失败后可主动降权。 */
    @Synchronized
    fun decayPractice(id: String, reason: String = "app_changed"): Candidate? {
        val c = items[id] ?: return null
        if (c.verifiedKind != "local_practice") return c
        val updated = c.copy(verifiedKind = "candidate", verified = false, answer = c.answer, scope = "global:$reason")
        items[id] = updated
        save()
        return updated
    }

    fun stats(): Map<String, Int> = mapOf(
        "total" to items.size,
        "verified" to items.values.count { it.verified },
        "practice" to items.values.count { it.verifiedKind == "local_practice" }
    )

    /**
     * 检索主知识库时联动：只把已晋升条目（多源/权威/真机实操）纳入召回，
     * 候选池里未验证内容不进入检索结果。
     */
    @Synchronized
    fun promotedForSearch(query: String, limit: Int = 4): List<Candidate> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        return items.values.asSequence()
            .filter { it.verified }
            .map { c ->
                val direct = c.claim.contains(q, true) || c.answer.contains(q, true)
                val score = if (direct) 1.0 else com.shadow.allthings.data.TextTokens.score(q, c.claim, emptyList(), c.answer)
                c to score
            }
            .filter { it.second > 0.35 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
            .toList()
    }

    @Synchronized
    fun save() {
        val f = file ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val arr = JSONArray()
            items.values.forEach { c ->
                arr.put(JSONObject().apply {
                    put("id", c.id); put("claim", c.claim); put("answer", c.answer)
                    put("sources", JSONArray(c.sources)); put("engine", c.engine)
                    put("verified", c.verified); put("verifiedKind", c.verifiedKind); put("scope", c.scope)
                    put("trace", c.evidenceTraceId); put("post", c.postcondition)
                    put("createdAt", c.createdAt); put("verifiedAt", c.verifiedAt)
                })
            }
            f.writeText(arr.toString())
        }
    }

    private fun load() {
        val f = file ?: return
        if (!f.isFile) return
        runCatching {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val src = o.optJSONArray("sources")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                val c = Candidate(
                    id = o.getString("id"), claim = o.getString("claim"), answer = o.optString("answer"),
                    sources = src, engine = o.optString("engine"), verified = o.optBoolean("verified"),
                    verifiedKind = o.optString("verifiedKind", "candidate"), scope = o.optString("scope", "global"),
                    evidenceTraceId = o.optString("trace"), postcondition = o.optString("post"),
                    createdAt = o.optLong("createdAt"), verifiedAt = o.optLong("verifiedAt")
                )
                items[c.id] = c
            }
        }
    }

    companion object {
        fun hostOf(url: String): String? = runCatching {
            java.net.URI(url).host?.lowercase()?.takeIf { it.isNotBlank() }
        }.getOrNull()

        /** 2.1.1 P1-19：严格点边界的权威域名判定（绝不用裸 contains / endsWith 字符串）。 */
        val authoritativeDomains = listOf(
            "gov", "gov.cn", "edu", "edu.cn", "wikipedia.org", "wikidata.org",
            "who.int", "nih.gov", "ac.cn", "org.cn"
        )

        fun isAuthoritativeHost(host: String): Boolean {
            val h = host.lowercase().trimEnd('.')
            if (h.isBlank()) return false
            return authoritativeDomains.any { d -> h == d || h.endsWith(".$d") }
        }

        fun fingerprint(claim: String): String {
            val norm = claim.trim().lowercase().replace(Regex("\\s+"), " ")
            val md = java.security.MessageDigest.getInstance("SHA-256").digest(norm.toByteArray())
            return md.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
