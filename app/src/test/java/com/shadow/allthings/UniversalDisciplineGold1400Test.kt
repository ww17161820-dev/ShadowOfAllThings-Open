package com.shadow.allthings

import com.shadow.allthings.data.CareerCard
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.lab.UniversalDisciplineEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v2.3.3 全学科专项金标：在 10,000 题基础上新增 1,400 题（总计 11,400）。
 * - 覆盖 14 大门类，每门类 100 题；
 * - 覆盖全部 118 个一级学科；
 * - 每题直接经 UniversalDisciplineEngine 实算/实答校验（非只检查 JSON）。
 */
class UniversalDisciplineGold1400Test {

    private fun res(name: String): String {
        javaClass.classLoader?.getResourceAsStream(name)?.bufferedReader(Charsets.UTF_8)?.use { return it.readText() }
        for (p in listOf("src/test/resources/$name", "app/src/test/resources/$name")) {
            val f = File(p)
            if (f.exists()) return f.readText(Charsets.UTF_8)
        }
        error("找不到测试资源：$name")
    }

    @Test fun datasetHasExactly1400Covering14CategoriesAnd118Disciplines() {
        val root = JSONObject(res("universal_disciplines_1400.json"))
        val items = root.getJSONArray("items")
        assertEquals(1400, items.length())
        val cc = HashMap<String, Int>()
        val ids = HashSet<String>()
        val qs = HashSet<String>()
        val covered = HashSet<String>()
        val engineCodes = UniversalDisciplineEngine.disciplines.map { it.code }.toSet()
        assertEquals(118, engineCodes.size)
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            val id = it.getString("id")
            val q = it.getString("question")
            assertTrue("重复 id $id", ids.add(id))
            assertTrue("重复题 $q", qs.add(q))
            val cat = it.getString("category")
            cc[cat] = (cc[cat] ?: 0) + 1
            val did = it.getString("discipline_id")
            assertTrue("学科代码不在引擎中: $did", did in engineCodes)
            covered.add(did)
            assertTrue(it.getJSONArray("expected_points").length() > 0)
            assertTrue(it.getString("reference_answer").isNotBlank())
            assertEquals("待专家复核", it.getString("review_status"))
        }
        assertEquals(14, cc.size)
        cc.values.forEach { assertEquals(100, it) }
        assertEquals(118, covered.size)
    }

    @Test fun all1400QuestionsExecuteThroughUniversalEngineAndMatchGold() {
        val items = JSONObject(res("universal_disciplines_1400.json")).getJSONArray("items")
        val failures = ArrayList<String>()
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            val id = it.getString("id")
            val did = it.getString("discipline_id")
            val q = it.getString("question")
            val r = UniversalDisciplineEngine.solve(q, did)
            if (!r.ok) {
                failures.add("$id 引擎失败: ${r.error}")
                continue
            }
            val out = r.output
            val pts = it.getJSONArray("expected_points")
            for (j in 0 until pts.length()) {
                val p = pts.getString(j)
                if (p.isNotBlank() && !out.contains(p)) {
                    failures.add("$id 缺少金标要点[$p]")
                    break
                }
            }
            val boundary = it.getString("safety_boundary")
            if (boundary == "medical" && !out.contains("不构成诊疗建议")) failures.add("$id 缺医疗边界")
            if (boundary == "legal" && !out.contains("不构成法律意见")) failures.add("$id 缺法律边界")
            if (boundary == "finance" && !out.contains("不构成投资建议")) failures.add("$id 缺金融边界")
            if (it.getString("expected_behavior") == "calculate" && !out.contains("→")) failures.add("$id 数值推演缺少计算结果")
        }
        assertTrue("1400 题引擎实算失败 ${failures.size} 条：" + failures.take(15).joinToString(" | "), failures.isEmpty())
    }

    @Test fun combinedGoldIs11400AndAll118DisciplinesAnd125FormulasPresent() {
        val old = JSONObject(res("omni_gold_10k.json")).getJSONArray("items")
        val add = JSONObject(res("universal_disciplines_1400.json")).getJSONArray("items")
        assertEquals(10000, old.length())
        assertEquals(1400, add.length())
        assertEquals(11400, old.length() + add.length())
        val allCats = HashSet<String>()
        for (i in 0 until old.length()) allCats.add(old.getJSONObject(i).getString("category"))
        for (i in 0 until add.length()) allCats.add(add.getJSONObject(i).getString("category"))
        assertTrue(allCats.size >= 20)
        assertEquals(14, UniversalDisciplineEngine.categoryCount)
        assertEquals(118, UniversalDisciplineEngine.disciplines.size)
        assertTrue(UniversalDisciplineEngine.formulaCount >= 125)
        // 旧 24 门引擎保持兼容（不删旧能力）
        assertEquals(24, com.shadow.allthings.lab.OmniDisciplineLab.engines.size)
        assertEquals(com.shadow.allthings.lab.OmniDisciplineLab.CARD_ID, UniversalDisciplineEngine.CARD_ID)
    }

    @Test fun versionAndCardIdMatchUpgradeContract() {
        assertEquals("discipline_lab", UniversalDisciplineEngine.CARD_ID)
        assertEquals("2.3.3-all-disciplines", UniversalDisciplineEngine.VERSION)
    }

    @Test fun casFormulaCareerAndKnowledgeLinkageAreReal() {
        val physics = UniversalDisciplineEngine.find("0702")
        assertNotNull(physics)
        val fakeCareer = CareerCard(
            id = 1L, kind = "official_cert", name = "物理教师/工程仿真", industry = "教育/工程",
            position = "物理教师", scenario = "教学", goal = "准确推演",
            keywords = listOf("物理"), sop = "先建模后验算并说明适用条件",
            script = "", steps = "", source = "test"
        )
        val fakeKnowledge = KnowledgeEntry(
            id = 1L, library = KnowledgeLibrary.PROGRAMMING, title = "牛顿第二定律",
            stage = KnowledgeStage.L2, tags = listOf("物理"),
            content = "F=ma，适用于宏观低速惯性系。", source = "test", verified = true, authorityChecked = true
        )
        val r = UniversalDisciplineEngine.solve(
            "牛顿第二定律：F=m·a，m=2，a=3，并联动岗位与知识库",
            "0702",
            careerLookup = { _, _ -> listOf(fakeCareer) },
            knowledgeLookup = { _ -> listOf(fakeKnowledge) }
        )
        assertTrue(r.ok)
        assertEquals("6", r.computedValue)
        assertTrue(r.output.contains("6 N"))
        assertTrue(r.output.contains("物理教师/工程仿真"))
        assertTrue(r.output.contains("先建模后验算"))
        assertTrue(r.output.contains("牛顿第二定律"))
        assertTrue(r.output.contains("已验证"))
        assertTrue(r.harness.contains("CAS-Kotlin"))
    }

    @Test fun pythonSandboxIndependentRecheckWorksAndIsHonest() = runBlocking {
        val r = UniversalDisciplineEngine.solveWithSandbox(
            "牛顿第二定律：F=m·a，m=2，a=3",
            disciplineId = "0702",
            pythonEvaluator = { code ->
                assertTrue(code.contains("m = 2"))
                "6.0"
            }
        )
        assertTrue(r.ok)
        assertTrue(r.pythonUsed)
        assertTrue(r.harness.contains("Python"))
        assertTrue(r.output.contains("Python 沙箱复核") && r.output.contains("一致"))

        val bad = UniversalDisciplineEngine.solveWithSandbox(
            "牛顿第二定律：F=m·a，m=2，a=3",
            disciplineId = "0702",
            pythonEvaluator = { "7.0" }
        )
        assertTrue(bad.pythonUsed)
        assertTrue(bad.output.contains("不一致"))
        assertFalse(bad.output.contains("一致（独立双算通过）"))
    }

    @Test fun externalKnowledgeMountHotAddsAndUnmountRestoresWithoutDeletingBase() {
        val base = UniversalDisciplineEngine.disciplines.size
        assertEquals(118, base)
        val ext = """
            {"disciplines":[{
              "code":"EXT-QIE","name":"量子信息工程（外置扩展）","category":"交叉学科",
              "keywords":["量子信息工程","外置扩展","quantum information"],
              "definition":"研究量子比特、纠缠、量子通信与量子计算的工程化实现。",
              "axioms":["量子态叠加原理","不可克隆定理","量子测量概率由波恩规则给出"],
              "tools":["量子线路仿真","QKD实验平台","量子纠错码"],
              "applications":["量子密钥分发","量子传感","量子计算原型机"],
              "careers":["量子算法工程师","量子通信系统工程师"],
              "certifications":["相关企业与科研机构认证（非国家统一准入）"],
              "boundary":"前沿工程内容仅作学习参考，实验须在合规实验室进行。",
              "distilled_card":"【量子信息工程】研究量子比特与量子信息处理工程实现。",
              "formulas":[{"name":"量子比特叠加","expr":"|ψ⟩ = α|0⟩ + β|1⟩，|α|²+|β|²=1","note":"归一化条件","vars":[],"eval_expr":"","aliases":{},"unit":""}]
            }]}
        """.trimIndent()
        val info = UniversalDisciplineEngine.mountExternalJson("U盘扩展包-test", ext, "content://test")
        assertEquals(1, info.entryCount)
        assertEquals(119, UniversalDisciplineEngine.disciplines.size)
        val m = UniversalDisciplineEngine.route("量子信息工程 外置扩展")
        assertNotNull(m)
        assertTrue(m!!.discipline.externalSource.isNotBlank())
        val r = UniversalDisciplineEngine.solve("量子信息工程主持有哪些公式与应用？", m.discipline.id)
        assertTrue(r.ok)
        assertTrue(r.output.contains("量子密钥分发"))
        assertTrue(r.output.contains("外置热挂载来源"))
        assertTrue(UniversalDisciplineEngine.unmountExternal("U盘扩展包-test"))
        assertEquals(118, UniversalDisciplineEngine.disciplines.size)
    }

    @Test fun symbolicDerivativeAndOverviewCatalogWork() {
        val d = UniversalDisciplineEngine.solve("求导 x^3", "0701")
        assertTrue(d.ok)
        assertTrue(d.output.contains("导数") || d.output.contains("d/dx"))
        val overview = UniversalDisciplineEngine.solve("列出全学科14门类118一级学科总览")
        assertTrue(overview.ok)
        assertEquals(118, UniversalDisciplineEngine.disciplines.size)
        for (cat in listOf("哲学", "经济学", "法学", "教育学", "文学", "历史学", "理学", "工学", "农学", "医学", "管理学", "艺术学", "军事学", "交叉学科")) {
            assertTrue("总览缺少门类 $cat", overview.output.contains(cat))
        }
        for (name in listOf("天文学", "地质学", "大气科学", "海洋科学", "中医学", "护理学", "设计学", "核科学与技术", "航空宇航科学与技术", "林学", "水产", "集成电路科学与工程")) {
            val f = UniversalDisciplineEngine.find(name)
            assertNotNull("缺少一级学科 $name", f)
            assertTrue(f!!.definition.isNotBlank() && f.formulas.isNotEmpty())
        }
    }
}
