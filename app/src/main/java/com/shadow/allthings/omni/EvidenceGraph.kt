package com.shadow.allthings.omni

import com.shadow.allthings.graph.CausalSubgraph
import kotlin.math.roundToInt

enum class EvidenceRelation(val label: String) {
    SUPPORTS("支持"),
    CONTRADICTS("矛盾"),
    DERIVED_FROM("因果/来源"),
    RELATED("相关")
}

enum class ConflictPolicy(val label: String) {
    KEEP_BOTH("保留双方"),
    PREFER_TRUST("优先更高信任来源"),
    PREFER_RECENCY("优先更新来源"),
    PREFER_CONFIDENCE("优先更高置信度")
}

data class EvidenceAnchor(
    val id: String,
    val source: String,
    val version: String = "1",
    val location: String = "",
    val capturedAt: Long = 0L,
    val staleAfter: Long? = null,
    val transformation: String = "exact",
    val confidence: Float = 1f,
    val trust: TrustLevel = TrustLevel.LOCAL_TRUSTED,
    val text: String = ""
) {
    fun isStale(now: Long): Boolean = staleAfter != null && now > staleAfter

    fun toEvidence(): CapabilityEvidence = CapabilityEvidence(
        id = id,
        source = source,
        version = version,
        capturedAt = capturedAt,
        transformation = transformation,
        confidence = confidence.coerceIn(0f, 1f),
        trust = trust,
        staleAfter = staleAfter,
        summary = text.take(120)
    )
}

data class EvidenceClaim(
    val id: String,
    val text: String,
    val subject: String = "",
    val predicate: String = "",
    val obj: String = "",
    val anchorIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val confidence: Float = 1f
)

data class EvidenceEdge(
    val id: String,
    val fromClaimId: String,
    val toClaimId: String,
    val relation: EvidenceRelation,
    val observationCount: Int = 1,
    val source: String = "",
    val weight: Float = 1f,
    val createdAt: Long = 0L
)

data class EvidenceConflict(
    val claimA: EvidenceClaim,
    val claimB: EvidenceClaim,
    val edgeId: String,
    val observationCount: Int = 1,
    val detail: String = ""
)

data class ConflictResolution(
    val claimAId: String,
    val claimBId: String,
    val policy: ConflictPolicy,
    val winnerId: String? = null,
    val loserId: String? = null,
    val keepBoth: Boolean = true,
    val rationale: String,
    val at: Long = 0L
) {
    fun render(): String = buildString {
        append("冲突裁决[").append(policy.label).append("]：")
        if (keepBoth || winnerId == null) append("保留双方")
        else append("倾向 ").append(winnerId).append("，但败方证据仍保留")
        append("｜").append(rationale)
    }
}

data class EvidenceQueryResult(
    val query: String,
    val claims: List<EvidenceClaim>,
    val anchors: List<EvidenceAnchor>,
    val citations: List<CapabilityEvidence>,
    val conflicts: List<EvidenceConflict>,
    val staleAnchorIds: List<String>,
    val unanchoredClaimIds: List<String>,
    val rendered: String
) {
    fun summary(): String =
        "证据查询「${query.take(30)}」：主张 ${claims.size} 条，锚点 ${anchors.size} 个，引用 ${citations.size} 条" +
            if (conflicts.isNotEmpty()) "，冲突 ${conflicts.size} 条" else "" +
            if (staleAnchorIds.isNotEmpty()) "，过期锚点 ${staleAnchorIds.size} 个" else ""
}

data class EvidenceGraphStats(
    val anchors: Int,
    val claims: Int,
    val supportEdges: Int,
    val conflictEdges: Int,
    val derivedEdges: Int,
    val relatedEdges: Int,
    val staleAnchors: Int,
    val unanchoredClaims: Int
) {
    val edges: Int get() = supportEdges + conflictEdges + derivedEdges + relatedEdges

    fun render(): String =
        "证据图谱：主张 $claims 条｜锚点 $anchors 个｜边 $edges 条（支持 $supportEdges / 矛盾 $conflictEdges / 因果 $derivedEdges / 相关 $relatedEdges）" +
            "｜过期锚点 $staleAnchors｜无锚点主张 $unanchoredClaims"
}

/**
 * v5.1 阶段 3：MRGraph 式证据图谱（0 模型）。
 *
 * · 原文锚点是第一等公民：主张必须尽量挂回原文/来源；
 * · 实体/主张用稳定 id，关系边记录观察次数；
 * · 支持/矛盾显式建边，冲突默认可保留双方并走显式策略裁决；
 * · 查询返回主张、锚点、引用、冲突、过期锚点与无锚点提示。
 */
object EvidenceGraph {

    private const val MAX_ANCHORS = 4_000
    private const val MAX_CLAIMS = 4_000
    private const val MAX_EDGES = 8_000
    private val lock = Any()
    private val anchors = LinkedHashMap<String, EvidenceAnchor>()
    private val claims = LinkedHashMap<String, EvidenceClaim>()
    private val edges = LinkedHashMap<String, EvidenceEdge>()
    private var anchorSeq = 0
    private var claimSeq = 0

    fun addAnchor(anchor: EvidenceAnchor): EvidenceAnchor {
        synchronized(lock) {
            val id = anchor.id.trim().ifBlank { "anchor-${++anchorSeq}" }
            val normalized = anchor.copy(
                id = id,
                text = anchor.text.take(2000),
                confidence = anchor.confidence.coerceIn(0f, 1f)
            )
            anchors[id] = normalized
            trimLocked()
            return normalized
        }
    }

    fun addClaim(claim: EvidenceClaim): EvidenceClaim {
        synchronized(lock) {
            val id = claim.id.trim().ifBlank { "claim-${++claimSeq}" }
            val normalized = claim.copy(
                id = id,
                text = claim.text.trim().take(1200),
                anchorIds = claim.anchorIds.distinct(),
                confidence = claim.confidence.coerceIn(0f, 1f)
            )
            claims[id] = normalized
            trimLocked()
            return normalized
        }
    }

    fun link(
        fromClaimId: String,
        toClaimId: String,
        relation: EvidenceRelation,
        observationCount: Int = 1,
        source: String = "",
        weight: Float = 1f,
        now: Long = 0L
    ): EvidenceEdge? {
        synchronized(lock) {
            if (fromClaimId == toClaimId) return null
            if (!claims.containsKey(fromClaimId) || !claims.containsKey(toClaimId)) return null
            val key = "$fromClaimId|$toClaimId|${relation.name}"
            val addObs = observationCount.coerceAtLeast(1)
            val existing = edges[key]
            val updated = if (existing == null) {
                EvidenceEdge(
                    id = "edge-${edges.size + 1}",
                    fromClaimId = fromClaimId,
                    toClaimId = toClaimId,
                    relation = relation,
                    observationCount = addObs,
                    source = source,
                    weight = weight.coerceIn(0f, 1f),
                    createdAt = now
                )
            } else {
                existing.copy(
                    observationCount = existing.observationCount + addObs,
                    weight = maxOf(existing.weight, weight.coerceIn(0f, 1f)),
                    source = source.ifBlank { existing.source }
                )
            }
            edges[key] = updated
            trimLocked()
            return updated
        }
    }

    fun anchor(id: String): EvidenceAnchor? = synchronized(lock) { anchors[id] }

    fun claim(id: String): EvidenceClaim? = synchronized(lock) { claims[id] }

    fun allClaims(): List<EvidenceClaim> = synchronized(lock) { claims.values.toList() }

    fun allAnchors(): List<EvidenceAnchor> = synchronized(lock) { anchors.values.toList() }

    fun allEdges(): List<EvidenceEdge> = synchronized(lock) { edges.values.toList() }

    fun conflicts(): List<EvidenceConflict> = synchronized(lock) {
        edges.values
            .filter { it.relation == EvidenceRelation.CONTRADICTS }
            .mapNotNull { e ->
                val a = claims[e.fromClaimId] ?: return@mapNotNull null
                val b = claims[e.toClaimId] ?: return@mapNotNull null
                EvidenceConflict(a, b, e.id, e.observationCount)
            }
    }

    fun resolveConflict(
        claimAId: String,
        claimBId: String,
        policy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
        now: Long = 0L
    ): ConflictResolution? = synchronized(lock) {
        val a = claims[claimAId] ?: return null
        val b = claims[claimBId] ?: return null
        val edge = edges.values.firstOrNull {
            it.relation == EvidenceRelation.CONTRADICTS &&
                ((it.fromClaimId == claimAId && it.toClaimId == claimBId) ||
                    (it.fromClaimId == claimBId && it.toClaimId == claimAId))
        }
        val base = when (policy) {
            ConflictPolicy.KEEP_BOTH -> ConflictResolution(
                claimAId, claimBId, policy, keepBoth = true,
                rationale = "按策略保留双方证据，等待更多来源", at = now
            )
            ConflictPolicy.PREFER_TRUST -> {
                val ta = trustScore(a)
                val tb = trustScore(b)
                if (ta == tb) ConflictResolution(
                    claimAId, claimBId, policy, keepBoth = true,
                    rationale = "双方信任等级相同，保留双方", at = now
                ) else {
                    val aWin = ta > tb
                    ConflictResolution(
                        claimAId, claimBId, policy,
                        winnerId = if (aWin) claimAId else claimBId,
                        loserId = if (aWin) claimBId else claimAId,
                        keepBoth = false,
                        rationale = "依据来源信任等级优先（${if (aWin) ta else tb} > ${if (aWin) tb else ta}），败方证据仍保留",
                        at = now
                    )
                }
            }
            ConflictPolicy.PREFER_RECENCY -> {
                val ta = latestCapturedAt(a)
                val tb = latestCapturedAt(b)
                if (ta == tb) ConflictResolution(
                    claimAId, claimBId, policy, keepBoth = true,
                    rationale = "双方采集时间相同，保留双方", at = now
                ) else {
                    val aWin = ta > tb
                    ConflictResolution(
                        claimAId, claimBId, policy,
                        winnerId = if (aWin) claimAId else claimBId,
                        loserId = if (aWin) claimBId else claimAId,
                        keepBoth = false,
                        rationale = "依据来源更新时间优先（$ta > $tb），败方证据仍保留",
                        at = now
                    )
                }
            }
            ConflictPolicy.PREFER_CONFIDENCE -> {
                val ca = claimConfidence(a)
                val cb = claimConfidence(b)
                if (ca == cb) ConflictResolution(
                    claimAId, claimBId, policy, keepBoth = true,
                    rationale = "双方置信度相同，保留双方", at = now
                ) else {
                    val aWin = ca > cb
                    ConflictResolution(
                        claimAId, claimBId, policy,
                        winnerId = if (aWin) claimAId else claimBId,
                        loserId = if (aWin) claimBId else claimAId,
                        keepBoth = false,
                        rationale = "依据置信度优先（${"%.2f".format(ca)} > ${"%.2f".format(cb)}），败方证据仍保留",
                        at = now
                    )
                }
            }
        }
        if (edge == null && policy != ConflictPolicy.KEEP_BOTH) {
            base.copy(keepBoth = true, winnerId = null, loserId = null, rationale = "未找到显式矛盾边，保留双方")
        } else base
    }

    fun arbitrateAll(policy: ConflictPolicy = ConflictPolicy.KEEP_BOTH, now: Long = 0L): List<ConflictResolution> =
        conflicts().mapNotNull { c -> resolveConflict(c.claimA.id, c.claimB.id, policy, now) }

    fun query(text: String, limit: Int = 5, now: Long = System.currentTimeMillis()): EvidenceQueryResult {
        val q = text.trim().lowercase()
        val max = limit.coerceIn(1, 10)
        val terms = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        val grams = if (q.length >= 2) {
            (0 until q.length - 1).map { q.substring(it, it + 2) }.distinct().take(16)
        } else emptyList()

        val matched = synchronized(lock) {
            claims.values.mapNotNull { c ->
                val hay = listOf(c.text, c.subject, c.predicate, c.obj).joinToString(" ").lowercase()
                var score = if (q.isBlank()) 1.0 else 0.0
                if (q.isNotBlank()) {
                    score += terms.count { hay.contains(it) } * 3.0
                    score += grams.count { hay.contains(it) } * 0.4
                    if (hay.contains(q)) score += 2.0
                }
                if (score <= 0.0) return@mapNotNull null
                val cs = anchorsOf(c)
                val total = score + c.confidence + cs.size * 0.2
                Triple(c, total, cs)
            }.sortedByDescending { it.second }.take(max)
        }
        val selectedClaims = matched.map { it.first }
        val selectedIds = selectedClaims.map { it.id }.toSet()
        val selectedAnchors = matched.flatMap { it.third }.distinctBy { it.id }
        val staleIds = selectedAnchors.filter { it.isStale(now) }.map { it.id }
        val unanchoredIds = selectedClaims.filter { anchorsOf(it).isEmpty() }.map { it.id }
        val selectedConflicts = synchronized(lock) {
            edges.values.filter { it.relation == EvidenceRelation.CONTRADICTS }
                .filter { it.fromClaimId in selectedIds || it.toClaimId in selectedIds }
                .mapNotNull { e ->
                    val a = claims[e.fromClaimId] ?: return@mapNotNull null
                    val b = claims[e.toClaimId] ?: return@mapNotNull null
                    EvidenceConflict(a, b, e.id, e.observationCount)
                }
        }
        val rendered = buildString {
            append("证据查询：").append(text.take(60)).append('\n')
            selectedClaims.forEach { c ->
                val cs = anchorsOf(c)
                append("· 主张：").append(c.text.take(120))
                append("（锚点 ").append(cs.size).append("，置信 ").append("%.2f".format(c.confidence)).append("）")
                if (cs.isEmpty()) append("［无原文锚点］")
                append('\n')
                cs.take(2).forEach { a ->
                    append("  来源 ").append(a.source)
                    append(" v").append(a.version)
                    if (a.location.isNotBlank()) append(" @").append(a.location.take(40))
                    append(" · ").append(a.text.take(80))
                    if (a.isStale(now)) append("［过期］")
                    append('\n')
                }
            }
            selectedConflicts.forEach { c ->
                append("⚠ 冲突：").append(c.claimA.text.take(40)).append(" ↔ ")
                    .append(c.claimB.text.take(40)).append("（观察 ").append(c.observationCount)
                    .append(" 次，选择策略保留双方）\n")
            }
        }.trim()
        return EvidenceQueryResult(
            query = text,
            claims = selectedClaims,
            anchors = selectedAnchors,
            citations = selectedAnchors.map { it.toEvidence() },
            conflicts = selectedConflicts,
            staleAnchorIds = staleIds,
            unanchoredClaimIds = unanchoredIds,
            rendered = rendered
        )
    }

    fun contextSummary(query: String, limit: Int = 3, now: Long = System.currentTimeMillis()): String {
        if (query.isBlank()) return ""
        val res = query(query, limit, now)
        return if (res.claims.isEmpty()) "" else res.rendered
    }

    /** 将因果子图转成证据锚点/主张，避免每个子系统各存一份不可回源的结论。 */
    fun ingestCausalSubgraph(subgraph: CausalSubgraph, now: Long = 0L): Int {
        if (subgraph.isEmpty) return 0
        val prefix = "causal:"
        val anchorPrefix = "causal-anchor:"
        var added = 0
        subgraph.nodes.forEach { n ->
            val anchorId = anchorPrefix + n.id
            val text = (n.label + " " + n.summary).trim()
            addAnchor(
                EvidenceAnchor(
                    id = anchorId,
                    source = "causal:${n.layer.name.lowercase()}",
                    version = "1",
                    location = n.id,
                    capturedAt = now,
                    transformation = "extractive",
                    confidence = 0.8f,
                    text = text
                )
            )
            addClaim(
                EvidenceClaim(
                    id = prefix + n.id,
                    text = text.take(400),
                    subject = n.label,
                    anchorIds = listOf(anchorId),
                    createdAt = now,
                    confidence = 0.8f
                )
            )
            added++
        }
        subgraph.edges.forEach { e ->
            val from = prefix + e.from
            val to = prefix + e.to
            if (claim(from) != null && claim(to) != null) {
                val relation = if (
                    e.relation.contains("矛盾") || e.relation.contains("冲突") ||
                    e.relation.lowercase().contains("contradict")
                ) EvidenceRelation.CONTRADICTS else EvidenceRelation.DERIVED_FROM
                link(
                    fromClaimId = from,
                    toClaimId = to,
                    relation = relation,
                    observationCount = e.weight.roundToInt().coerceAtLeast(1),
                    source = "causal:${e.relation}",
                    weight = e.weight.toFloat().coerceIn(0f, 1f),
                    now = now
                )
            }
        }
        return added
    }

    fun stats(now: Long = System.currentTimeMillis()): EvidenceGraphStats = synchronized(lock) {
        val edgeList = edges.values.toList()
        EvidenceGraphStats(
            anchors = anchors.size,
            claims = claims.size,
            supportEdges = edgeList.count { it.relation == EvidenceRelation.SUPPORTS },
            conflictEdges = edgeList.count { it.relation == EvidenceRelation.CONTRADICTS },
            derivedEdges = edgeList.count { it.relation == EvidenceRelation.DERIVED_FROM },
            relatedEdges = edgeList.count { it.relation == EvidenceRelation.RELATED },
            staleAnchors = anchors.values.count { it.isStale(now) },
            unanchoredClaims = claims.values.count { it.anchorIds.none { id -> anchors.containsKey(id) } }
        )
    }

    fun summary(now: Long = System.currentTimeMillis()): String = stats(now).render()

    fun resetForTest() {
        synchronized(lock) {
            anchors.clear()
            claims.clear()
            edges.clear()
            anchorSeq = 0
            claimSeq = 0
        }
    }

    private fun anchorsOf(claim: EvidenceClaim): List<EvidenceAnchor> = synchronized(lock) {
        claim.anchorIds.mapNotNull { anchors[it] }
    }

    private fun trustScore(claim: EvidenceClaim): Int {
        val list = anchorsOf(claim)
        if (list.isEmpty()) return 0
        return list.maxOf { a ->
            when (a.trust) {
                TrustLevel.LOCAL_TRUSTED -> 4
                TrustLevel.USER_INPUT -> 3
                TrustLevel.INTER_AGENT -> 2
                TrustLevel.UNTRUSTED_WEB, TrustLevel.UNTRUSTED_TOOL -> 1
            }
        }
    }

    private fun latestCapturedAt(claim: EvidenceClaim): Long =
        anchorsOf(claim).maxOfOrNull { it.capturedAt } ?: claim.createdAt

    private fun claimConfidence(claim: EvidenceClaim): Float {
        val list = anchorsOf(claim)
        if (list.isEmpty()) return claim.confidence
        return list.map { it.confidence }.average().toFloat() * claim.confidence
    }

    private fun trimLocked() {
        while (anchors.size > MAX_ANCHORS) {
            val first = anchors.keys.firstOrNull() ?: break
            anchors.remove(first)
        }
        while (claims.size > MAX_CLAIMS) {
            val first = claims.keys.firstOrNull() ?: break
            claims.remove(first)
        }
        while (edges.size > MAX_EDGES) {
            val first = edges.keys.firstOrNull() ?: break
            edges.remove(first)
        }
    }
}
