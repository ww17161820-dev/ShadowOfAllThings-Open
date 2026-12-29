package com.shadow.allthings

import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.OecdTaxonomy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 七大一级分类与四阶封版规则：一级分类锁定七项，细分只能落到 sub_tags / tier。 */
class OecdTaxonomyTest {

    @Test
    fun exactlySevenLibraries() {
        assertEquals(7, KnowledgeLibrary.entries.size)
        assertEquals(
            listOf(
                "troubleshooting", "game", "reality",
                "encyclopedia", "programming", "security", "work"
            ),
            KnowledgeLibrary.entries.map { it.key }
        )
    }

    @Test
    fun oecdLabelsAndKeysUnique() {
        assertEquals(7, KnowledgeLibrary.entries.map { it.key }.toSet().size)
        assertEquals(7, KnowledgeLibrary.entries.map { it.label }.toSet().size)
        assertEquals("排障体系", KnowledgeLibrary.TROUBLESHOOTING.label)
        assertEquals("游戏策略", KnowledgeLibrary.GAME.label)
        assertEquals("生活法规", KnowledgeLibrary.REALITY.label)
        assertEquals("科学人文", KnowledgeLibrary.ENCYCLOPEDIA.label)
        assertEquals("编程架构", KnowledgeLibrary.PROGRAMMING.label)
        assertEquals("网络安全", KnowledgeLibrary.SECURITY.label)
        assertEquals("工作经验", KnowledgeLibrary.WORK.label)
    }

    @Test
    fun everyLibraryHasSubTagsAndFourTiers() {
        KnowledgeLibrary.entries.forEach { lib ->
            assertTrue("${lib.key} 缺少 sub_tags", OecdTaxonomy.subTags(lib).isNotEmpty())
        }
        assertEquals(4, KnowledgeStage.entries.size)
        assertEquals(listOf(1, 2, 3, 4), KnowledgeStage.entries.map { it.index })
        assertTrue(KnowledgeStage.L1.label.contains("零基础"))
        assertTrue(KnowledgeStage.L4.label.contains("博士"))
    }

    @Test
    fun classifyRoutesToLockedLibraries() {
        assertEquals(
            KnowledgeLibrary.TROUBLESHOOTING,
            OecdTaxonomy.classify("手机老是闪退怎么办")?.first
        )
        assertEquals(KnowledgeLibrary.SECURITY, OecdTaxonomy.classify("漏洞挖掘与攻防演练")?.first)
        assertEquals(KnowledgeLibrary.GAME, OecdTaxonomy.classify("这个副本用什么阵容")?.first)
        assertEquals(KnowledgeLibrary.PROGRAMMING, OecdTaxonomy.classify("Python 函数怎么写")?.first)
        assertEquals(KnowledgeLibrary.ENCYCLOPEDIA, OecdTaxonomy.classify("量子力学讲什么")?.first)
        assertEquals(KnowledgeLibrary.REALITY, OecdTaxonomy.classify("劳动法 试用期 规定")?.first)
        assertEquals(KnowledgeLibrary.WORK, OecdTaxonomy.classify("写一份销售周报的SOP")?.first)
        assertNull(OecdTaxonomy.classify("今天天气不错"))
    }

    @Test
    fun subTagComesFromWhitelist() {
        KnowledgeLibrary.entries.forEach { lib ->
            val whitelist = OecdTaxonomy.subTags(lib)
            OecdTaxonomy.RULES.filter { it.library == lib }.forEach { rule ->
                assertTrue(
                    "${lib.key} 的 sub_tag「${rule.subTag}」不在白名单，禁止新增一级分类",
                    whitelist.contains(rule.subTag)
                )
            }
        }
    }

    @Test
    fun tierHeuristicsCoverFourLevels() {
        assertEquals(KnowledgeStage.L1, OecdTaxonomy.tierOf("什么是变量", "短说明"))
        assertEquals(
            KnowledgeStage.L2,
            OecdTaxonomy.tierOf("实现原理", "这是一个比较完整的说明".repeat(6))
        )
        assertEquals(KnowledgeStage.L3, OecdTaxonomy.tierOf("架构设计", "并发与源码剖析"))
        assertEquals(KnowledgeStage.L4, OecdTaxonomy.tierOf("前沿研究", "博士级极端疑难与形式化验证"))
    }

    @Test
    fun authorityOnlyForMedicalLegal() {
        assertTrue(OecdTaxonomy.needsAuthority(KnowledgeLibrary.REALITY, listOf("临床医疗")))
        assertTrue(OecdTaxonomy.needsAuthority(KnowledgeLibrary.REALITY, listOf("法律法规")))
        assertFalse(OecdTaxonomy.needsAuthority(KnowledgeLibrary.PROGRAMMING, listOf("编程语言")))
        assertTrue(OecdTaxonomy.isAuthoritativeSource("https://www.gov.cn/zhengce/1.html"))
        assertTrue(OecdTaxonomy.isAuthoritativeSource("https://zh.wikipedia.org/wiki/劳动法"))
        assertFalse(OecdTaxonomy.isAuthoritativeSource("https://random-blog.example.com/post"))
    }

    @Test
    fun trustRequiresVerificationAndAuthority() {
        val base = KnowledgeEntry(
            id = 1,
            library = KnowledgeLibrary.REALITY,
            title = "试用期规定",
            stage = KnowledgeStage.L2,
            tags = listOf("劳动法"),
            content = "……",
            subTags = listOf("法律法规"),
            source = "https://www.gov.cn/x",
            verified = true,
            authorityChecked = false
        )
        assertFalse("医疗/法律未溯源不得标可信", base.trusted)
        assertTrue(base.pendingAuthority)
        assertTrue(base.copy(authorityChecked = true).trusted)

        val code = base.copy(
            library = KnowledgeLibrary.PROGRAMMING,
            subTags = listOf("编程语言"),
            authorityChecked = false
        )
        assertTrue("非医疗法律域，校验通过即可信", code.trusted)
        assertEquals(2, code.tier)
    }

    @Test
    fun categoryRulesPrioritizeProgrammingBeforeGame() {
        assertNotNull(OecdTaxonomy.classify("游戏里的代码怎么改"))
        assertEquals(
            KnowledgeLibrary.PROGRAMMING,
            OecdTaxonomy.classify("游戏里的代码怎么改")?.first
        )
    }

    @Test
    fun workLibraryIsSeventhAndRoutable() {
        assertEquals(KnowledgeLibrary.WORK, KnowledgeLibrary.from("work"))
        assertTrue(OecdTaxonomy.subTags(KnowledgeLibrary.WORK).contains("标准SOP"))
        assertEquals(KnowledgeLibrary.WORK, OecdTaxonomy.classify("帮我写一份项目复盘SOP")?.first)
        assertEquals(KnowledgeLibrary.WORK, OecdTaxonomy.classify("报销流程和发票要求")?.first)
    }
}
