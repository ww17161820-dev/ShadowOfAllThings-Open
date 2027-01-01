package com.shadow.allthings.core.evolution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 新职业自动挂卡桥（v5.6.6）单测：关键词挂靠映射 / 卡生成 / 去重 / 持久化 / 脚本回执字样。
 * 全部走临时目录，不依赖 Android，不联网。
 */
class EvolutionCareerBridgeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun entry(title: String, content: String = "该新职业需求旺盛") =
        EvolutionEngine.EvolutionEntry(
            id = 1L, title = title, content = content,
            source = "test", url = "https://example.org/x", topic = "新职业", fetchedAt = 0L
        )

    @Test
    fun keywordMapsToGbtParentOrFallback() {
        assertEquals("65" to "软件和信息技术服务业",
            EvolutionCareerBridge.parentFor("AI提示词工程师成为新职业"))
        assertEquals("79" to "居民服务业",
            EvolutionCareerBridge.parentFor("银发规划师岗位缺口扩大"))
        // 未命中映射 → 兜底大类
        assertEquals(EvolutionCareerBridge.fallbackParent,
            EvolutionCareerBridge.parentFor("星际旅游向导"))
    }

    @Test
    fun autoBridgeGeneratesExecutableCardForCareerSignal() {
        val st = EvolutionCareerBridge.CareerStore(tmp.newFolder("evolution"))
        val cards = EvolutionCareerBridge.autoBridgeInto(st, listOf(
            entry("GitHub 项目：ai-prompt-engineer", "提示词工程师成为新职业")
        ))
        assertEquals(1, cards.size)
        val c = cards.first()
        // id 从 9,000,001 起编，正整数，与镜像职业卡不冲突
        assertEquals(9_000_001L, c.id)
        assertTrue(c.id > 0L)
        // 六步 SOP
        assertEquals(6, c.sop.size)
        assertTrue(c.sop.first().contains("ai-prompt-engineer") || c.sop.first().contains("本次服务目标"))
        // 脚本真回执字样 + 默认假设明示
        assertTrue(c.script.contains("新职业卡执行回执"))
        assertTrue(c.script.contains("出厂默认假设"))
        assertTrue(c.script.contains("assert 0 < readiness < 1"))
        // 挂靠留痕
        assertTrue(c.sourceUrl == "https://example.org/x")
        assertTrue(c.parentCode.isNotBlank())
    }

    @Test
    fun nonCareerSignalEntriesAreNotBridged() {
        val st = EvolutionCareerBridge.CareerStore(tmp.newFolder("evolution"))
        val cards = EvolutionCareerBridge.autoBridgeInto(st, listOf(
            entry("量子纠错新里程碑", "量子比特纠错取得突破"),
            entry("劳动法新司法解释", "试用期条款解读")
        ))
        assertTrue(cards.isEmpty())
        assertEquals(0, st.count())
    }

    @Test
    fun duplicateCareerIsNotBridgedTwice() {
        val st = EvolutionCareerBridge.CareerStore(tmp.newFolder("evolution"))
        val e = entry("养老管家", "银发照护新职业")
        assertEquals(1, EvolutionCareerBridge.autoBridgeInto(st, listOf(e)).size)
        assertEquals(0, EvolutionCareerBridge.autoBridgeInto(st, listOf(e)).size)
        assertEquals(1, st.count())
    }

    @Test
    fun careerStorePersistsAcrossReloadAndSupportsFindSearch() {
        val dir = tmp.newFolder("evolution")
        EvolutionCareerBridge.autoBridgeInto(
            EvolutionCareerBridge.CareerStore(dir),
            listOf(entry("健康管理顾问", "健康服务新岗位"))
        )
        // 重开（模拟进程重启）
        val st2 = EvolutionCareerBridge.CareerStore(dir)
        assertEquals(1, st2.count())
        val c = st2.find(9_000_001L)
        assertNotNull(c)
        assertEquals("健康管理顾问", c!!.name)
        assertNull(st2.find(12345L))
        assertEquals(1, st2.search("健康管理").size)
        assertFalse(st2.isDuplicate("健康管理顾问", c.parentCode).not())
    }

    @Test
    fun evolutionReportCarriesBridgedCount() {
        val r = EvolutionEngine.EvolutionReport("t", 3, 2, 1, emptyList(), 10L, 2, bridgedCareers = 1)
        assertTrue(r.render().contains("自动挂卡"))
        assertTrue(r.render().contains("可执行职业卡"))
    }
}
