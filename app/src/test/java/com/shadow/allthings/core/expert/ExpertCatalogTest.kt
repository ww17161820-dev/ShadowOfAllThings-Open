package com.shadow.allthings.core.expert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 万物专家目录回归测试（v5.5.0-minimal）：
 *  - 口径：118 学科 + 97 行业 + 14,640 职业 + 9,581 技能 + 35 能力卡 + 89 工具 = 24,560 画像，124 功能专家绑定真实注册表；
 *  - 字段齐全、id 唯一、分类非空、P0 有真实路由或明确顾问、风险专家有免责声明；
 *  - 中文检索（职业/技能/学科/生活）、无关问题返回空、骨架/旧版降权靠后、功能路由命中真实注册表。
 */
class ExpertCatalogTest {

    private fun source() = ExpertTestSource(
        careerSeeds = listOf(
            ExpertTestSource.career(1, "护士职业画像", ExpertQuality.CURATED, listOf("护士", "护理", "医院")),
            ExpertTestSource.career(2, "护士职业画像（骨架）", ExpertQuality.SKELETON, listOf("护士", "护理")),
            ExpertTestSource.career(3, "护士职业画像（旧版）", ExpertQuality.LEGACY, listOf("护士", "护理")),
            ExpertTestSource.career(4, "数据分析师职业画像", ExpertQuality.STANDARD, listOf("数据分析", "数据", "报表"))
        ),
        skillSeeds = listOf(
            ExpertTestSource.skill(101, "Excel 表格整理技能画像", listOf("Excel", "表格", "办公")),
            ExpertTestSource.skill(102, "Android 构建排障技能画像", listOf("Android", "构建", "排障")),
            ExpertTestSource.skill(103, "水族箱养护技能画像", listOf("水族箱", "养鱼", "生活"))
        )
    )

    private fun catalog(): ExpertCatalog = ExpertCatalog(source())

    @Test
    fun catalogCountsMatchUnifiedDefinition() {
        val c = catalog()
        val stats = c.stats()
        assertEquals(118, stats.disciplines)
        assertEquals(97, stats.industries)
        assertEquals(14640, stats.careers)
        assertEquals(9581, stats.skills)
        assertEquals(35, stats.capabilities)
        assertEquals(89, stats.tools)
        assertEquals(124, stats.functionalBound)
        assertEquals(24560, stats.totalProfiles)
        assertEquals(24, stats.p0)
        assertEquals(4, stats.teams)
        assertTrue(stats.sourceLine().contains("24,560"))
        assertTrue(stats.sourceLine().contains("124 个功能专家"))
        assertEquals(124, c.functional.size)
    }

    @Test
    fun packAndTeamsAreWellFormed() {
        val src = source()
        assertTrue("专家包解析不应有错误：${src.pack.errors}", src.pack.errors.isEmpty())
        val c = ExpertCatalog(src)
        assertEquals(24, c.p0.size)
        assertEquals(4, c.teams.size)
        c.teams.forEach { t ->
            assertNotNull("团长必须在目录中：${t.id}", c.find(t.leadId))
            t.memberIds.forEach { m -> assertNotNull("成员必须在目录中：${t.id}/$m", c.find(m)) }
            assertTrue(t.disclaimer.isNotBlank())
        }
    }

    @Test
    fun everyProfileIsBoundToARealLocalExecutor() {
        val c = catalog()
        // 24,560 目录画像 + 24 P0 专家：全部必须有真实能力绑定，且绑定校验 0 错误
        val all = c.resident + c.functional
        assertTrue("目录不应为空", all.isNotEmpty())
        all.forEach { e ->
            assertTrue("画像未绑定真实能力：${e.id}", e.bound)
            val errs = com.shadow.allthings.core.expert.ExpertWorkbench.validate(e)
            assertTrue("绑定校验失败：${e.id} -> $errs", errs.isEmpty())
        }
        val byKind = all.groupBy { it.binding.kind }
        assertTrue("应存在学科引擎绑定", (byKind[ExpertBindingKind.DISCIPLINE_ENGINE]?.size ?: 0) >= 118)
        assertTrue("应存在行业卡绑定", (byKind[ExpertBindingKind.INDUSTRY_SCRIPT]?.size ?: 0) >= 97)
        assertTrue("应存在能力卡/工具绑定", (byKind[ExpertBindingKind.CAPABILITY]?.size ?: 0) >= 30)
        assertTrue("应存在工具绑定", (byKind[ExpertBindingKind.TOOL]?.size ?: 0) >= 89)
        c.p0.forEach { e ->
            assertTrue("P0 专家未绑定：${e.id}", e.bound)
            val errs = com.shadow.allthings.core.expert.ExpertWorkbench.validate(e)
            assertTrue("P0 绑定校验失败：${e.id} -> $errs", errs.isEmpty())
        }
    }

    @Test
    fun idsAreUniqueAndCategoriesPresent() {
        val c = catalog()
        val ids = c.resident.map { it.id }
        assertEquals("常驻目录 id 不应重复", ids.size, ids.distinct().size)
        val all = c.resident + c.functional
        assertTrue(all.all { it.name.isNotBlank() })
        assertTrue(all.all { it.family.label.isNotBlank() })
        assertTrue(all.all { it.sourceKind.label.isNotBlank() && it.sourceAsset.isNotBlank() })
        assertTrue(c.p0.all { it.methodology.isNotEmpty() && it.sampleQuestions.isNotEmpty() && it.boundary.isNotBlank() })
    }

    @Test
    fun p0ExpertsHaveRealRouteOrAreExplicitlyAdvisory() {
        val c = catalog()
        for (e in c.p0) {
            if (e.advisoryOnly) continue
            assertTrue(
                "非顾问型 P0 必须绑定真实能力卡或工具：${e.id}",
                e.allowedCapabilityIds.isNotEmpty() || e.allowedToolIds.isNotEmpty()
            )
            val errors = ExpertCapabilityMapper.validateWhitelist(e)
            assertTrue("白名单非法：${e.id} -> $errors", errors.isEmpty())
        }
        // 顾问型专家绝不能偷偷带工具白名单
        c.p0.filter { it.advisoryOnly }.forEach {
            assertFalse("顾问型不应可执行：${it.id}", it.executable)
        }
    }

    @Test
    fun highRiskExpertsCarryDisclaimer() {
        val c = catalog()
        val riskExperts = c.p0.filter { it.risk == ExpertRisk.HIGH || it.risk == ExpertRisk.MEDIUM }
        assertTrue("至少应有高风险/中风险专家用于免责校验", riskExperts.isNotEmpty())
        riskExperts.forEach {
            assertTrue("风险专家必须有免责声明：${it.id}", it.disclaimer.isNotBlank() && it.disclaimer.length >= 20)
        }
        assertTrue(c.p0.all { it.disclaimer.isNotBlank() })
    }

    @Test
    fun chineseSearchHitsCareerSkillDisciplineAndLife() {
        val c = catalog()
        assertTrue(c.search("护士").any { it.entry.sourceKind == ExpertSourceKind.CAREER })
        assertTrue(c.search("Excel表格").any { it.entry.name.contains("Excel") })
        assertTrue(c.search("Android 构建").any { it.entry.name.contains("Android") })
        assertTrue(c.search("水族箱").any { it.entry.name.contains("水族箱") })
        assertTrue(c.search("数据分析").any { it.entry.name.contains("数据分析") })
        assertTrue(c.search("学科12").any { it.entry.sourceKind == ExpertSourceKind.DISCIPLINE })
        assertTrue(c.search("行业7").any { it.entry.sourceKind == ExpertSourceKind.INDUSTRY })
        assertTrue(c.search("护士", sourceKind = ExpertSourceKind.CAREER).isNotEmpty())
        assertTrue(c.search("不存在的职业名", sourceKind = ExpertSourceKind.CAREER).isEmpty())
    }

    @Test
    fun skeletonAndLegacyRankBelowCurated() {
        val hits = catalog().search("护士")
        val curated = hits.indexOfFirst { it.entry.quality == ExpertQuality.CURATED }
        val skeleton = hits.indexOfFirst { it.entry.quality == ExpertQuality.SKELETON }
        val legacy = hits.indexOfFirst { it.entry.quality == ExpertQuality.LEGACY }
        assertTrue("精编应命中：$hits", curated >= 0)
        if (skeleton >= 0) assertTrue("骨架必须排在精编之后", skeleton > curated)
        if (legacy >= 0) assertTrue("旧版必须排在精编之后", legacy > curated)
        // 同类内容里骨架分数必须严格低于精编
        val sCurated = hits.first { it.entry.quality == ExpertQuality.CURATED }.score
        val sSkeleton = hits.firstOrNull { it.entry.quality == ExpertQuality.SKELETON }?.score
        if (sSkeleton != null) assertTrue(sCurated > sSkeleton)
    }

    @Test
    fun unrelatedQueryReturnsEmpty() {
        val c = catalog()
        assertTrue(c.search("量子纠缠的平行宇宙").isEmpty())
        assertTrue(c.search("zzzz").isEmpty())
        assertTrue(c.search("完全不存在关键词qwerty").isEmpty())
        assertTrue(c.search("   ").isEmpty() == false) // 空查询进入浏览态，不是命中
        assertTrue(c.search("   ").all { it.matchedBy == "browse" })
    }

    @Test
    fun functionalRouteLandsOnRealRegistry() {
        val c = catalog()
        val routed = c.routeFunctional("帮我计算一下 23*17")
        assertTrue("功能路由应有命中", routed.isNotEmpty())
        routed.forEach {
            assertTrue(
                "只能路由到能力卡/工具/可执行专长：${it.id}",
                it.sourceKind == ExpertSourceKind.CAPABILITY ||
                    it.sourceKind == ExpertSourceKind.TOOL ||
                    (it.sourceKind == ExpertSourceKind.SPECIALIST && it.executable)
            )
        }
        val capabilityExperts = c.functional.filter { it.sourceKind == ExpertSourceKind.CAPABILITY }
        val toolExperts = c.functional.filter { it.sourceKind == ExpertSourceKind.TOOL }
        assertEquals(35, capabilityExperts.size)
        assertEquals(89, toolExperts.size)
        assertTrue(capabilityExperts.all { it.allowedCapabilityIds.size == 1 })
        assertTrue(toolExperts.all { it.allowedToolIds.size == 1 })
        // 能力卡专家绑定真实 CapabilityProbe：id 必须存在于注册表
        val realCapIds = com.shadow.allthings.core.CapabilityRegistry.all.map { it.id }.toSet()
        assertTrue(capabilityExperts.all { it.rawId in realCapIds })
        val realToolIds = com.shadow.allthings.automation.ToolRegistry.tools.map { it.id }.toSet()
        assertTrue(toolExperts.all { it.rawId.toInt() in realToolIds })
    }

    @Test
    fun teamRoutingPrefersMatchingFamily() {
        val c = catalog()
        assertEquals("team:security", c.pickTeam("帮我检查隐私合规和转账风险")!!.id)
        assertEquals("team:content", c.pickTeam("写一篇小红书文案")!!.id)
        assertEquals("team:engineering", c.pickTeam("叫测试专家检查应用 APK 回归")!!.id)
        assertEquals("team:delivery", c.pickTeam("帮我把这个想法做成方案")!!.id)
        assertNull(c.team("team:not-exists"))
    }
}
