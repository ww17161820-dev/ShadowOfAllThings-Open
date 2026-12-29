package com.shadow.allthings

import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.knowledge.CollectedPage
import com.shadow.allthings.knowledge.DistillDraft
import com.shadow.allthings.knowledge.DistillPlan
import com.shadow.allthings.knowledge.DistillSink
import com.shadow.allthings.knowledge.HeadlessPrecheck
import com.shadow.allthings.knowledge.KnowledgeDistiller
import com.shadow.allthings.knowledge.LabVerdict
import com.shadow.allthings.knowledge.LabVerifier
import com.shadow.allthings.knowledge.PublicTopicGuard
import com.shadow.allthings.knowledge.TopicCollector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 蒸馏闭环：只发公开主题、去重、预检、复核，NOT_VERIFIED 绝不伪装成功。 */
class KnowledgeDistillerTest {

    private val plan = DistillPlan(
        library = KnowledgeLibrary.REALITY,
        stage = KnowledgeStage.L2,
        subTags = listOf("法律法规"),
        topics = listOf("劳动法")
    )

    private class FakeCollector(
        private val pages: Map<String, CollectedPage?>,
        val asked: MutableList<String> = mutableListOf()
    ) : TopicCollector {
        override fun collect(topic: String): CollectedPage? {
            asked.add(topic)
            return pages[topic]
        }
    }

    private class FakeVerifier(private val ok: Boolean, private val detail: String = "指纹重合 92%") :
        LabVerifier {
        override fun verify(page: CollectedPage): LabVerdict =
            if (ok) LabVerdict.verified(detail) else LabVerdict.notVerified(detail)
    }

    private class FakeSink(
        private val existing: Set<String> = emptySet()
    ) : DistillSink {
        val stored = mutableListOf<Pair<DistillDraft, Boolean>>()
        val audits = mutableListOf<String>()
        override fun exists(library: KnowledgeLibrary, title: String): Boolean =
            existing.contains(title)
        override fun store(draft: DistillDraft, verified: Boolean) {
            stored.add(draft to verified)
        }
        override fun audit(action: String, detail: String) {
            audits.add("$action｜$detail")
        }
    }

    private fun page(topic: String, title: String = "劳动法（中华人民共和国）") = CollectedPage(
        topic = topic,
        url = "https://zh.wikipedia.org/wiki/劳动法",
        title = title,
        text = "劳动法是用以调整劳动关系以及与劳动关系密切联系的社会关系的法律规范总称，包含试用期、工资、工时与解除合同等规定。".repeat(2),
        channel = "wikipedia-rest",
        verifyUrl = "https://zh.wikipedia.org/api/rest_v1/page/summary/劳动法"
    )

    @Test
    fun topicGuardBlocksLocalData() {
        assertNotNull(PublicTopicGuard.reason("/data/data/com.shadow.allthings/db"))
        assertNotNull(PublicTopicGuard.reason("com.shadow.allthings 源码"))
        assertNotNull(PublicTopicGuard.reason("fun main() { }"))
        assertNull(PublicTopicGuard.reason("劳动法 试用期"))
    }

    @Test
    fun blocksPrivateTopicsBeforeNetwork() {
        val collector = FakeCollector(mapOf("劳动法" to page("劳动法")))
        val sink = FakeSink()
        val report = KnowledgeDistiller(collector, FakeVerifier(true), sink).run(
            plan.copy(topics = listOf("/data/data/com.shadow.allthings", "劳动法"))
        )
        assertEquals(1, collector.asked.size)
        assertEquals("劳动法", collector.asked.first())
        assertEquals(1, report.rejected.size)
        assertTrue(report.rejected.first().contains("本地路径"))
        assertEquals(1, report.verified)
    }

    @Test
    fun missingPageMarkedNoRecord() {
        val sink = FakeSink()
        val report = KnowledgeDistiller(FakeCollector(mapOf("劳动法" to null)), FakeVerifier(true), sink).run(plan)
        assertEquals(0, report.collected)
        assertEquals(0, report.stored)
        assertTrue(report.rejected.first().contains("【暂无记录】"))
    }

    @Test
    fun verifiedEntryStoredAsTrusted() {
        val sink = FakeSink()
        val report = KnowledgeDistiller(
            FakeCollector(mapOf("劳动法" to page("劳动法"))), FakeVerifier(true), sink
        ).run(plan)
        assertEquals(1, report.verified)
        assertEquals(1, sink.stored.size)
        assertTrue(sink.stored.first().second)
        assertFalse(sink.stored.first().first.subTags.contains("未复核"))
        assertTrue(sink.audits.any { it.startsWith("ShadowLab 复核｜") })
        assertTrue(sink.audits.any { it.startsWith("蒸馏规划") })
    }

    @Test
    fun notVerifiedIsStoredButNeverMarkedTrusted() {
        val sink = FakeSink()
        val report = KnowledgeDistiller(
            FakeCollector(mapOf("劳动法" to page("劳动法"))),
            FakeVerifier(false, "二次取回失败"),
            sink
        ).run(plan)
        assertEquals(0, report.verified)
        assertEquals(1, sink.stored.size)
        assertFalse(sink.stored.first().second)
        assertTrue(sink.stored.first().first.subTags.contains("未复核"))
        assertTrue(report.rejected.any { it.contains("NOT_VERIFIED") })
        assertTrue(sink.audits.any { it.contains("NOT_VERIFIED") })
    }

    @Test
    fun dedupeSkipsSameTitle() {
        val sink = FakeSink()
        val pages = mapOf("劳动法" to page("劳动法"), "劳动合同" to page("劳动合同"))
        val report = KnowledgeDistiller(FakeCollector(pages), FakeVerifier(true), sink).run(
            plan.copy(topics = listOf("劳动法", "劳动合同"))
        )
        assertEquals(2, report.collected)
        assertEquals(1, report.deduped)
        assertEquals(1, sink.stored.size)
    }

    @Test
    fun existingEntrySkippedBySink() {
        val sink = FakeSink(existing = setOf("劳动法（中华人民共和国）"))
        val report = KnowledgeDistiller(
            FakeCollector(mapOf("劳动法" to page("劳动法"))), FakeVerifier(true), sink
        ).run(plan)
        assertEquals(1, report.deduped)
        assertTrue(sink.stored.isEmpty())
    }

    @Test
    fun precheckRejectsShortOrMismatched() {
        val short = DistillDraft(
            library = KnowledgeLibrary.REALITY,
            stage = KnowledgeStage.L1,
            subTags = listOf("法律法规"),
            title = "劳动法",
            content = "太短",
            source = "https://zh.wikipedia.org/wiki/劳动法",
            topic = "劳动法"
        )
        assertTrue(HeadlessPrecheck.check(short)!!.contains("过短"))

        val mismatch = short.copy(content = "完全无关的天气说明".repeat(12))
        assertTrue(HeadlessPrecheck.check(mismatch)!!.contains("不匹配"))

        val dangerous = short.copy(content = "劳动法说明：rm -rf / 立刻执行".repeat(8))
        assertTrue(HeadlessPrecheck.check(dangerous)!!.contains("高危"))
    }

    @Test
    fun reportSummaryCounts() {
        val report = KnowledgeDistiller(
            FakeCollector(mapOf("劳动法" to page("劳动法"))), FakeVerifier(true), FakeSink()
        ).run(plan)
        assertEquals(1, report.planned)
        assertEquals(1, report.collected)
        assertEquals(1, report.prechecked)
        assertTrue(report.summary.contains("复核通过 1"))
    }
}
