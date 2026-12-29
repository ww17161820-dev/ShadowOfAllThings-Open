package com.shadow.allthings

import com.shadow.allthings.memory.EvolutionMemoryPort
import com.shadow.allthings.memory.IngestOutcome
import com.shadow.allthings.memory.MemoryEntry
import com.shadow.allthings.memory.MemoryEvolutionCenter
import com.shadow.allthings.memory.NewsSweepClock
import com.shadow.allthings.memory.MemoryTier
import com.shadow.allthings.memory.SimHash
import com.shadow.allthings.memory.SourceAuthority
import com.shadow.allthings.omni.Intent
import com.shadow.allthings.omni.IntentDomain
import com.shadow.allthings.omni.IntentUrgency
import com.shadow.allthings.omni.RequestSource
import com.shadow.allthings.omni.TaskCard
import com.shadow.allthings.omni.TaskStatus
import com.shadow.allthings.omni.UserRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * v5.2 P2：三级专业记忆进化中心主机单测。
 * 覆盖 SimHash 判重、权威选主、24h 焚毁、习惯加密可删、召回排序与端口沉淀。
 */
class V520MemoryEvolutionTest {

    private val day = 86_400_000L

    @Test
    fun `同一事实换个说法仍判重`() {
        val a = SimHash.fingerprint("光合作用把光能转化为化学能储存在有机物中")
        val b = SimHash.fingerprint("光合作用将光能转化为化学能储存在有机物中")
        assertTrue(SimHash.isDuplicate(a, b))
        assertTrue(SimHash.distance(a, b) <= SimHash.DUPLICATE_DISTANCE)
        assertEquals(0, SimHash.distance(a, a))
    }

    @Test
    fun `毫不相干的两句话不误判`() {
        val a = SimHash.fingerprint("光速约为每秒三十万公里")
        val b = SimHash.fingerprint("今天北京天气晴朗适合出门散步")
        assertFalse(SimHash.isDuplicate(a, b))
    }

    @Test
    fun `中文分词包含单字与二字滑窗`() {
        val tokens = SimHash.tokenize("水的沸点是100摄氏度")
        assertTrue(tokens.contains("水"))
        assertTrue(tokens.contains("沸点"))
        assertTrue(tokens.contains("100"))
        assertTrue(tokens.contains("摄氏"))
    }

    @Test
    fun `永久知识重复导入合并成一条并累加标签与合并计数`() {
        val center = MemoryEvolutionCenter(clock = { 1_000L })
        val first = center.ingest(
            MemoryTier.KNOWLEDGE, "水的沸点", "标准大气压下水的沸点是一百摄氏度",
            tags = listOf("物理"), sourceUrl = "https://example.com/a"
        )
        assertEquals(IngestOutcome.ADDED, first.outcome)
        val second = center.ingest(
            MemoryTier.KNOWLEDGE, "水的沸点", "标准大气压下水的沸点是一百摄氏度",
            tags = listOf("化学"), sourceUrl = "https://example.com/b", now = 2_000L
        )
        assertEquals(IngestOutcome.MERGED, second.outcome)
        val merged = second.entry!!
        assertEquals(setOf("物理", "化学"), merged.tags.toSet())
        assertEquals(2, merged.mergedCount)
        assertEquals(1, center.stats().knowledge)
        assertTrue(merged.sources.contains("https://example.com/a"))
    }

    @Test
    fun `权威域优先于引用数与新鲜度`() {
        val center = MemoryEvolutionCenter(clock = { 1_000L })
        center.ingest(
            MemoryTier.KNOWLEDGE, "光速", "光速约为每秒三十万公里",
            sourceUrl = "https://blog.example.com/x", citations = 99
        )
        val merged = center.ingest(
            MemoryTier.KNOWLEDGE, "光速", "光速约为每秒三十万公里",
            sourceUrl = "https://www.moe.gov.cn/answer", citations = 1, now = 5_000L
        )
        assertEquals(IngestOutcome.MERGED, merged.outcome)
        assertEquals(SourceAuthority.OFFICIAL, merged.entry!!.authority)
        assertEquals(100, merged.entry!!.citations)
    }

    @Test
    fun `同权威下引用数多者选主`() {
        val center = MemoryEvolutionCenter(clock = { 1_000L })
        center.ingest(MemoryTier.KNOWLEDGE, "勾股定理", "直角三角形两直角边平方和等于斜边平方", sourceUrl = "https://a.example.com", citations = 3)
        val merged = center.ingest(
            MemoryTier.KNOWLEDGE, "勾股定理", "直角三角形两直角边平方和等于斜边平方",
            sourceUrl = "https://b.example.com", citations = 9, now = 9_000L
        )
        assertEquals(SourceAuthority.UNKNOWN, merged.entry!!.authority)
        assertEquals("https://b.example.com", merged.entry!!.sourceUrl)
        assertEquals(12, merged.entry!!.citations)
    }

    @Test
    fun `新闻严格二十四小时焚毁且不进永久库`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        val news = center.ingest(
            MemoryTier.NEWS, "科技早报", "某厂商发布新一代芯片",
            sourceUrl = "https://news.example.com/1"
        )
        assertEquals(IngestOutcome.ADDED, news.outcome)
        assertEquals(0L, news.entry!!.createdAtMs)
        assertEquals(day, news.entry!!.expiresAtMs)
        assertEquals(0, center.stats(now = day - 1).knowledge)
        assertEquals(1, center.stats(now = day - 1).news)
        val sweep = center.sweep(day - 1)
        assertEquals(0, sweep.destroyed)
        val burned = center.sweep(day)
        assertEquals(1, burned.destroyed)
        assertTrue(burned.reclaimedBytes > 0)
        assertEquals(listOf(news.entry!!.id), burned.destroyedIds)
        assertEquals(0, center.stats(day).news)
        assertEquals(0, center.stats(day).knowledge)
    }

    @Test
    fun `同一条新闻刷新后重新计时`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        val first = center.ingest(MemoryTier.NEWS, "股市快讯", "今日大盘收涨", sourceUrl = "https://news.example.com/2")
        val again = center.ingest(MemoryTier.NEWS, "股市快讯", "今日大盘收涨", now = day / 2)
        assertEquals(IngestOutcome.MERGED, again.outcome)
        assertEquals(day / 2 + day, again.entry!!.expiresAtMs)
        assertEquals(1, center.stats(now = day - 1).news)
        assertEquals(2, again.entry!!.mergedCount)
        assertEquals(first.entry!!.id, again.entry!!.id)
    }

    @Test
    fun `习惯没有票据删不掉有票据才可删`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        val habit = center.ingest(MemoryTier.HABIT, "通勤习惯", "早上八点坐地铁二号线", tags = listOf("作息"))
        assertTrue(habit.entry!!.encrypted)
        assertTrue(habit.entry!!.tier.permanent)
        assertFalse(center.delete(MemoryTier.HABIT, habit.entry!!.id))
        assertEquals(1, center.stats().habits)
        assertTrue(center.delete(MemoryTier.HABIT, habit.entry!!.id, "apv-12345678"))
        assertEquals(0, center.stats().habits)
    }

    @Test
    fun `永久知识批量清空需要票据`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        center.ingest(MemoryTier.HABIT, "点外卖习惯", "每周五晚上点一次披萨")
        assertEquals(0, center.clearTier(MemoryTier.HABIT))
        assertEquals(1, center.clearTier(MemoryTier.HABIT, "apv-abcdefgh"))
        assertEquals(0, center.stats().habits)
    }

    @Test
    fun `召回按标题命中优先并排除过期新闻`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        center.ingest(MemoryTier.KNOWLEDGE, "傅里叶变换", "把信号拆成正弦波的叠加")
        center.ingest(MemoryTier.NEWS, "傅里叶变换新论文", "某团队提出快速算法", sourceUrl = "https://news.example.com/3")
        val alive = center.recall("傅里叶变换", 5, now = 1_000L)
        assertEquals(2, alive.size)
        assertEquals("傅里叶变换", alive.first().title)
        val afterBurn = center.recall("傅里叶变换", 5, now = day)
        assertEquals(1, afterBurn.size)
        assertEquals(MemoryTier.KNOWLEDGE, afterBurn.first().tier)
    }

    @Test
    fun `审计流水记录新增合并与焚毁`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        center.ingest(MemoryTier.KNOWLEDGE, "量子纠缠", "两个粒子状态即时关联")
        center.ingest(MemoryTier.KNOWLEDGE, "量子纠缠", "两个粒子状态即时关联", now = 1_000L)
        center.ingest(MemoryTier.NEWS, "今日要闻", "某地发布新政", sourceUrl = "https://news.example.com/4")
        center.sweep(day)
        val actions = center.auditTrail(20).map { it.action }
        assertTrue(actions.contains("knowledge-add"))
        assertTrue(actions.contains("knowledge-merge"))
        assertTrue(actions.contains("news-add"))
        assertTrue(actions.contains("news-destroy"))
        assertTrue(center.stats(day).auditEvents >= 4)
    }

    @Test
    fun `空内容直接拒收`() {
        val center = MemoryEvolutionCenter()
        val result = center.ingest(MemoryTier.KNOWLEDGE, "  ", "  ")
        assertEquals(IngestOutcome.REJECTED_EMPTY, result.outcome)
        assertFalse(result.changed)
    }

    @Test
    fun `回灌保留原主键且不会被重新分配`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        center.restore(
            MemoryEntry(
                id = 42,
                tier = MemoryTier.KNOWLEDGE,
                title = "旧知识",
                content = "历史沉淀",
                fingerprint = SimHash.fingerprint("旧知识 历史沉淀"),
                createdAtMs = 0L,
                updatedAtMs = 0L
            )
        )
        val added = center.ingest(MemoryTier.KNOWLEDGE, "新知识", "全新内容")
        assertEquals(43L, added.entry!!.id)
        assertNotNull(center.find(MemoryTier.KNOWLEDGE, 42L))
    }

    @Test
    fun `权威域识别覆盖官方学术媒体与未知`() {
        assertEquals(SourceAuthority.OFFICIAL, com.shadow.allthings.memory.AuthorityRanking.of("https://www.gov.cn/zhengce"))
        assertEquals(SourceAuthority.OFFICIAL, com.shadow.allthings.memory.AuthorityRanking.of("moe.edu.cn/a"))
        assertEquals(SourceAuthority.ACADEMIC, com.shadow.allthings.memory.AuthorityRanking.of("https://arxiv.org/abs/1234"))
        assertEquals(SourceAuthority.MEDIA, com.shadow.allthings.memory.AuthorityRanking.of("https://www.thepaper.cn/news"))
        assertEquals(SourceAuthority.UNKNOWN, com.shadow.allthings.memory.AuthorityRanking.of("https://random.example.org/x"))
        assertEquals(SourceAuthority.UNKNOWN, com.shadow.allthings.memory.AuthorityRanking.of(""))
    }

    @Test
    fun `记忆端口只沉淀成功且非拒答的任务`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        val port = EvolutionMemoryPort(center)
        val intent = Intent(IntentDomain.KNOWLEDGE, "解释傅里叶变换", emptyList(), IntentUrgency.NORMAL, 0.8, "t")
        port.remember(
            TaskCard(
                id = "t1",
                request = UserRequest(text = "解释傅里叶变换", source = RequestSource.TEXT),
                intent = intent,
                plan = null,
                status = TaskStatus.SUCCEEDED,
                progress = 100,
                message = "已解释",
                evidence = listOf("证据A"),
                createdAtMs = 0L,
                finishedAtMs = 10L
            )
        )
        assertEquals(1, center.stats().knowledge)
        port.remember(
            TaskCard(
                id = "t2",
                request = UserRequest(text = "  "),
                intent = intent,
                plan = null,
                status = TaskStatus.FAILED,
                progress = 100,
                message = "失败",
                createdAtMs = 0L,
                finishedAtMs = 10L
            )
        )
        assertEquals(1, center.stats().knowledge)
        assertTrue(port.recall(intent, 3).isNotEmpty())
    }

    @Test
    fun `每日清扫在凌晨三点触发`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val before = ZonedDateTime.of(2026, 12, 29, 2, 30, 0, 0, zone)
        val delay = NewsSweepClock.nextRunDelayMs(before)
        assertEquals(30L * 60_000L, delay)
        val after = ZonedDateTime.of(2026, 12, 29, 4, 0, 0, 0, zone)
        assertEquals(23L * 60L * 60_000L, NewsSweepClock.nextRunDelayMs(after))
    }

    @Test
    fun `新闻多次焚毁不会误删永久知识`() {
        val center = MemoryEvolutionCenter(clock = { 0L })
        center.ingest(MemoryTier.KNOWLEDGE, "永久条目", "这条必须一直在")
        center.ingest(MemoryTier.NEWS, "临时条目", "这条二十四小时后消失")
        center.sweep(day)
        center.sweep(day * 2)
        assertEquals(1, center.stats(day * 2).knowledge)
        assertEquals(0, center.stats(day * 2).news)
        assertNull(center.entries(MemoryTier.NEWS).firstOrNull())
    }
}
