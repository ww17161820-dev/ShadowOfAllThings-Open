package com.shadow.allthings

import com.shadow.allthings.graph.CausalEdge
import com.shadow.allthings.graph.CausalLayer
import com.shadow.allthings.graph.CausalNode
import com.shadow.allthings.graph.CausalSubgraph
import com.shadow.allthings.living.ContextAssembler
import com.shadow.allthings.living.ContextSection
import com.shadow.allthings.living.DoctorLifeKernel
import com.shadow.allthings.omni.ConflictPolicy
import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.omni.EvidenceAnchor
import com.shadow.allthings.omni.EvidenceClaim
import com.shadow.allthings.omni.EvidenceGraph
import com.shadow.allthings.omni.EvidenceRelation
import com.shadow.allthings.omni.OmniOrganism
import com.shadow.allthings.omni.TrustLevel
import com.shadow.allthings.perception.OcrRegion
import com.shadow.allthings.perception.OcrReliability
import com.shadow.allthings.perception.OcrReviewQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WanboOmniStage3Test {

    @Before
    fun setUp() {
        EvidenceGraph.resetForTest()
        OcrReviewQueue.resetForTest()
        DurableRunJournal.resetForTest()
    }

    @Test
    fun `上下文装配带来源引用 过期标记与预算裁剪`() {
        val asm = ContextAssembler(80)
        val out = asm.assemble(
            "测试",
            listOf(
                ContextSection(
                    "旧来源", "旧内容".repeat(20), priority = 10,
                    source = "web", version = "2", capturedAt = 10L,
                    confidence = 0.7f, trust = TrustLevel.UNTRUSTED_WEB,
                    staleAfter = 50L, invalidatedBy = "内容更新", evidenceId = "ev-old"
                ),
                ContextSection(
                    "新来源", "新内容", priority = 5,
                    source = "local", capturedAt = 40L, confidence = 0.95f,
                    evidenceId = "ev-new"
                ),
                ContextSection("低优", "低优内容".repeat(30), priority = 1)
            ),
            now = 100L
        )
        assertTrue(out.usedChars <= 80)
        assertTrue(out.citations.size >= 2)
        val old = out.citations.first { it.sectionName == "旧来源" }
        assertTrue(old.stale)
        assertEquals("ev-old", old.evidenceId)
        assertEquals(TrustLevel.UNTRUSTED_WEB, old.trust)
        assertEquals("内容更新", old.invalidatedBy)
        assertEquals("web", old.asEvidence().source)
        assertTrue(out.staleSections.contains("旧来源"))
        assertTrue(out.summary().contains("过期 旧来源"))
        assertTrue(out.dropped.contains("低优"))
    }

    @Test
    fun `生命内核上下文携带引用并接入证据图谱`() {
        val kernel = DoctorLifeKernel(
            causalProvider = { query ->
                CausalSubgraph(
                    query = query,
                    nodes = listOf(
                        CausalNode("n1", "因果测试节点", CausalLayer.KNOWLEDGE, "因果测试摘要A"),
                        CausalNode("n2", "因果测试结果", CausalLayer.KNOWLEDGE, "因果测试摘要B")
                    ),
                    edges = listOf(
                        CausalEdge("n1", "n2", CausalLayer.KNOWLEDGE, 0.8, "导致", "test")
                    ),
                    paths = listOf(listOf("n1", "n2")),
                    summary = "测试子图"
                )
            }
        )
        val turn = kernel.begin("因果测试", source = "test", now = 9_000L)
        assertTrue(turn.context.citations.isNotEmpty())
        assertTrue(turn.context.citations.any { it.sectionName == "当前话语" && it.trust == TrustLevel.USER_INPUT })
        assertTrue(turn.context.sections.any { it.name == "证据图谱" })
        assertNotNull(EvidenceGraph.claim("causal:n1"))
        assertNotNull(EvidenceGraph.claim("causal:n2"))
        assertTrue(EvidenceGraph.allEdges().any { it.relation == EvidenceRelation.DERIVED_FROM })
        assertTrue(turn.context.citations.any { it.sectionName == "证据图谱" })
        kernel.finish(turn, "完成", ok = true, now = 9_100L)
        kernel.discourse.reset()
    }

    @Test
    fun `证据图谱查询返回锚点引用 过期与冲突`() {
        EvidenceGraph.addAnchor(
            EvidenceAnchor(
                id = "a1", source = "web", version = "v1", location = "p1",
                capturedAt = 100L, staleAfter = 200L, trust = TrustLevel.UNTRUSTED_WEB,
                text = "北京今天晴"
            )
        )
        EvidenceGraph.addAnchor(
            EvidenceAnchor(
                id = "a2", source = "local", version = "v2", location = "p2",
                capturedAt = 150L, trust = TrustLevel.LOCAL_TRUSTED, confidence = 0.9f,
                text = "北京今天雨"
            )
        )
        EvidenceGraph.addClaim(EvidenceClaim("c1", "北京今天晴", subject = "北京", anchorIds = listOf("a1"), confidence = 0.6f))
        EvidenceGraph.addClaim(EvidenceClaim("c2", "北京今天雨", subject = "北京", anchorIds = listOf("a2"), confidence = 0.9f))
        EvidenceGraph.addClaim(EvidenceClaim("c3", "北京无锚点说法", confidence = 0.5f))

        val e1 = EvidenceGraph.link("c1", "c2", EvidenceRelation.CONTRADICTS, 2, "test", 0.8f, 160L)
        val e2 = EvidenceGraph.link("c1", "c2", EvidenceRelation.CONTRADICTS, 1, "test", 0.9f, 170L)
        assertNotNull(e1)
        assertEquals(3, e2?.observationCount)

        val res = EvidenceGraph.query("北京", limit = 5, now = 250L)
        assertTrue(res.claims.any { it.id == "c1" })
        assertTrue(res.claims.any { it.id == "c2" })
        assertTrue(res.claims.any { it.id == "c3" })
        assertEquals(1, res.conflicts.size)
        assertTrue(res.staleAnchorIds.contains("a1"))
        assertTrue(res.unanchoredClaimIds.contains("c3"))
        assertTrue(res.citations.any { it.id == "a1" })
        assertTrue(res.rendered.contains("过期"))
        assertTrue(res.rendered.contains("冲突"))
        assertTrue(res.summary().contains("主张"))
        assertTrue(EvidenceGraph.summary(now = 250L).contains("矛盾 1"))
    }

    @Test
    fun `证据冲突按显式策略裁决且败方证据保留`() {
        EvidenceGraph.addAnchor(
            EvidenceAnchor("old", "web", capturedAt = 100L, trust = TrustLevel.UNTRUSTED_WEB, text = "旧说法")
        )
        EvidenceGraph.addAnchor(
            EvidenceAnchor("new", "local", capturedAt = 150L, trust = TrustLevel.LOCAL_TRUSTED, confidence = 0.9f, text = "新说法")
        )
        EvidenceGraph.addClaim(EvidenceClaim("c1", "旧说法", anchorIds = listOf("old"), confidence = 0.6f))
        EvidenceGraph.addClaim(EvidenceClaim("c2", "新说法", anchorIds = listOf("new"), confidence = 0.9f))
        EvidenceGraph.link("c1", "c2", EvidenceRelation.CONTRADICTS, 1, "test", 1f, 160L)

        val keep = EvidenceGraph.resolveConflict("c1", "c2", ConflictPolicy.KEEP_BOTH, 200L)
        assertTrue(keep?.keepBoth == true)
        assertNull(keep?.winnerId)

        val trust = EvidenceGraph.resolveConflict("c1", "c2", ConflictPolicy.PREFER_TRUST, 200L)
        assertEquals("c2", trust?.winnerId)
        assertEquals("c1", trust?.loserId)
        assertFalse(trust?.keepBoth == true)

        val recent = EvidenceGraph.resolveConflict("c1", "c2", ConflictPolicy.PREFER_RECENCY, 200L)
        assertEquals("c2", recent?.winnerId)

        val conf = EvidenceGraph.resolveConflict("c1", "c2", ConflictPolicy.PREFER_CONFIDENCE, 200L)
        assertEquals("c2", conf?.winnerId)
        assertEquals("裁决后仍保留双方证据", 2, EvidenceGraph.allClaims().size)
        assertEquals(1, EvidenceGraph.arbitrateAll(ConflictPolicy.KEEP_BOTH, 200L).size)
    }

    @Test
    fun `因果子图转成证据主张与锚点`() {
        val sub = CausalSubgraph(
            query = "因果A",
            nodes = listOf(
                CausalNode("n1", "因果A", CausalLayer.KNOWLEDGE, "摘要A"),
                CausalNode("n2", "因果B", CausalLayer.KNOWLEDGE, "摘要B")
            ),
            edges = listOf(CausalEdge("n1", "n2", CausalLayer.KNOWLEDGE, 2.0, "导致", "test")),
            paths = emptyList(),
            summary = "子图"
        )
        val added = EvidenceGraph.ingestCausalSubgraph(sub, now = 300L)
        assertEquals(2, added)
        assertNotNull(EvidenceGraph.claim("causal:n1"))
        assertNotNull(EvidenceGraph.anchor("causal-anchor:n1"))
        val edge = EvidenceGraph.allEdges().firstOrNull { it.fromClaimId == "causal:n1" }
        assertEquals(EvidenceRelation.DERIVED_FROM, edge?.relation)
        assertEquals(2, edge?.observationCount)
        val res = EvidenceGraph.query("因果A", limit = 3, now = 300L)
        assertTrue(res.claims.any { it.id == "causal:n1" })
        assertEquals(2, EvidenceGraph.stats(300L).claims)
        assertTrue(EvidenceGraph.contextSummary("因果A", 3, 300L).isNotBlank())
        assertEquals("", EvidenceGraph.contextSummary("完全不匹配的词", 3, 300L))
    }

    @Test
    fun `OCR 高置信通过 低置信进入复核队列`() {
        val good = OcrReliability.assess(
            listOf(OcrRegion("姓名 张三", 0.95f, "1,1,100,20", "doc")),
            now = 400L
        )
        assertTrue(good.verified)
        assertFalse(good.needsReview)
        assertEquals(0, good.reviewItems.size)

        val bad = OcrReliability.assessAndEnqueue(
            listOf(OcrRegion("金额 100", 0.75f, "1,1,100,20", "screen")),
            expectedKeyFields = listOf("金额", "日期"),
            now = 410L
        )
        assertFalse(bad.verified)
        assertTrue(bad.needsReview)
        assertTrue(bad.keyFieldIssues.any { it.contains("关键字段缺失：日期") })
        assertTrue(bad.keyFieldIssues.any { it.contains("关键字段置信不足：金额") })
        assertTrue(bad.keyFieldIssues.any { it.contains("关键字段低置信：金额") })
        assertTrue(bad.summary().contains("待复核"))
        val pending = OcrReviewQueue.pending()
        assertEquals(1, pending.size)
        val resolved = OcrReviewQueue.resolve(pending.single().id, "金额 100 元", now = 420L)
        assertTrue(resolved?.resolved == true)
        assertTrue(OcrReviewQueue.pending().isEmpty())
        assertTrue(OcrReviewQueue.summary().contains("待复核 0"))

        val blank = OcrReliability.assess(listOf(OcrRegion("", 0.99f)), now = 430L)
        assertTrue(blank.needsReview)
        assertFalse(blank.verified)
    }

    @Test
    fun `OCR 两遍一致性检查`() {
        assertEquals(1f, OcrReliability.twoPassConsistency("你好世界", "你好 世界"))
        assertEquals(0f, OcrReliability.twoPassConsistency("", "你好"))
        val score = OcrReliability.twoPassConsistency("你好世界", "你好世")
        assertTrue(score < 1f && score > 0.5f)
        assertTrue(OcrReliability.consistencyNote("你好世界", "你好世", 0.95f).contains("需复核"))
        assertTrue(OcrReliability.consistencyNote("你好世界", "你好世界", 0.95f).contains("一致"))
    }

    @Test
    fun `全器官快照包含证据与 OCR 复核状态`() {
        val summary = OmniOrganism.snapshot().summary()
        assertTrue(summary.contains("证据"))
        assertTrue(summary.contains("OCR 待复核"))
    }
}
