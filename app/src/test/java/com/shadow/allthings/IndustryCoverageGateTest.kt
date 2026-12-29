package com.shadow.allthings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 行业对标门禁（GB/T 4754—2017 全部 20 门类 / 97 大类 + ISIC Rev.4 全部 21 section / 88 division）。
 *
 * 只校验映射资产本身与学科口径是否闭合：
 *  - 97 个 GB/T 大类代码连续、逐条挂接真实存在的 117 目录一级学科 + 18 行业职业能力包 + 检索关键词；
 *  - 88 个 ISIC division 逐条映射到真实存在的 GB/T 大类，且并集覆盖全部 97 个大类；
 *  - 学科口径为 14 门类 / 117 一级学科 / 36 博专 / 31 硕专，库内 118 条记录一字节不减。
 * 不新增、不删减任何技能卡 / 职业卡 / 知识条目。
 */
class IndustryCoverageGateTest {

    private fun readJson(path: String): JSONObject {
        val file = File(path)
        assertTrue("缺少资产文件：$path", file.isFile)
        return JSONObject(file.readText(Charsets.UTF_8))
    }

    @Test
    fun gbt4754All97DivisionsMapped() {
        val json = readJson("src/main/assets/industry/industry_coverage.json")
        assertEquals(20, json.getJSONArray("gbt_sections").length())
        val gbt = json.getJSONArray("gbt_divisions")
        assertEquals(97, gbt.length())
        val codes = (0 until gbt.length()).map { gbt.getJSONObject(it).getString("code") }
        assertEquals((1..97).map { String.format("%02d", it) }, codes)

        val disc = readJson("src/main/assets/disciplines/universal_disciplines.json")
        val arr = disc.getJSONArray("disciplines")
        val names = (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }.toSet()
        assertEquals(118, names.size)

        val career = json.getJSONArray("career_industries")
        val bundles = (0 until career.length()).map { career.getString(it) }.toSet()
        assertEquals(18, bundles.size)

        for (i in 0 until gbt.length()) {
            val o = gbt.getJSONObject(i)
            assertTrue("${o.getString("code")} 学科不存在: ${o.getString("discipline")}", o.getString("discipline") in names)
            assertTrue("${o.getString("code")} 职业能力包不存在", o.getString("career_industry") in bundles)
            assertTrue("${o.getString("code")} 缺检索关键词", o.getJSONArray("keywords").length() > 0)
        }
    }

    @Test
    fun isicRev4All88DivisionsMappedAndCoverGbt() {
        val json = readJson("src/main/assets/industry/industry_coverage.json")
        assertEquals(21, json.getJSONArray("isic_sections").length())
        val isic = json.getJSONArray("isic_divisions")
        assertEquals(88, isic.length())
        val gbt = json.getJSONArray("gbt_divisions")
        val gbtCodes = (0 until gbt.length()).map { gbt.getJSONObject(it).getString("code") }.toSet()
        val covered = HashSet<String>()
        for (i in 0 until isic.length()) {
            val o = isic.getJSONObject(i)
            val maps = o.getJSONArray("gbt")
            assertTrue("ISIC ${o.getString("code")} 未映射", maps.length() > 0)
            for (j in 0 until maps.length()) {
                val code = maps.getString(j)
                assertTrue("ISIC ${o.getString("code")} 映射到不存在的 GB/T 大类 $code", code in gbtCodes)
                covered.add(code)
            }
        }
        assertEquals("ISIC 未覆盖全部 GB/T 大类", gbtCodes, covered)
    }

    @Test
    fun isicRev5All87DivisionsMappedAndSupersedeRev4() {
        val json = readJson("src/main/assets/industry/industry_coverage.json")
        assertEquals(22, json.getJSONArray("isic_rev5_sections").length())
        val rev5 = json.getJSONArray("isic_rev5_divisions")
        assertEquals(87, rev5.length())
        val totals = json.getJSONObject("isic_rev5_totals")
        assertEquals(258, totals.getInt("groups"))
        assertEquals(463, totals.getInt("classes"))

        val gbt = json.getJSONArray("gbt_divisions")
        val gbtCodes = (0 until gbt.length()).map { gbt.getJSONObject(it).getString("code") }.toSet()
        val covered = HashSet<String>()
        val sections = (0 until json.getJSONArray("isic_rev5_sections").length())
            .map { json.getJSONArray("isic_rev5_sections").getJSONObject(it).getString("code") }.toSet()
        for (i in 0 until rev5.length()) {
            val o = rev5.getJSONObject(i)
            assertTrue("Rev.5 section 不存在: ${o.getString("section")}", o.getString("section") in sections)
            val maps = o.getJSONArray("gbt")
            assertTrue("Rev.5 ${o.getString("code")} 未映射", maps.length() > 0)
            for (j in 0 until maps.length()) {
                val code = maps.getString(j)
                assertTrue("Rev.5 ${o.getString("code")} 映射到不存在的 GB/T 大类 $code", code in gbtCodes)
                covered.add(code)
            }
        }
        assertEquals("Rev.5 未覆盖全部 GB/T 大类", gbtCodes, covered)

        // Rev.4 历史交叉一条不删，并在标准节点标注 superseded_by
        assertEquals(88, json.getJSONArray("isic_divisions").length())
        val standards = json.getJSONArray("standards")
        val rev4 = (0 until standards.length()).map { standards.getJSONObject(it) }
            .first { it.getString("id") == "ISIC Rev.4" }
        assertEquals("ISIC Rev.5", rev4.getString("superseded_by"))
        assertEquals("ISIC Rev.5", json.getJSONObject("isic_rev4_status").getString("superseded_by"))
        val gbtStandard = (0 until standards.length()).map { standards.getJSONObject(it) }
            .first { it.getString("id") == "GB/T 4754-2017" }
        assertTrue("GB/T 4754—2017 现行状态缺失", gbtStandard.getString("status").contains("现行有效"))
        assertTrue("修订计划 20253393-T-410 在途状态缺失", gbtStandard.getString("status").contains("20253393-T-410"))
    }

    @Test
    fun disciplineCaliberIs117And136And31() {
        val caliber = readJson("src/main/assets/disciplines/discipline_caliber_2022.json")
        val counts = caliber.getJSONObject("counts")
        assertEquals(14, counts.getInt("categories"))
        assertEquals(117, counts.getInt("first_level"))
        assertEquals(36, counts.getInt("doctoral_professional"))
        assertEquals(31, counts.getInt("master_professional"))

        assertEquals(14, caliber.getJSONArray("categories").length())
        assertTrue("GB/T 4754—2017 现行状态未写入口径注释", caliber.getString("gbt_note").contains("现行有效"))
        assertTrue("第 1 号修改单未写入口径注释", caliber.getString("gbt_note").contains("第 1 号修改单"))
        assertTrue("修订计划 20253393-T-410 未写入口径注释", caliber.getString("gbt_note").contains("20253393-T-410"))
        val first = caliber.getJSONArray("first_level")
        assertEquals(117, first.length())
        val codes = (0 until first.length()).map { first.getJSONObject(it).getString("code") }
        assertEquals(117, codes.toSet().size)
        val names = (0 until first.length()).map { first.getJSONObject(it).getString("name") }.toSet()
        assertEquals(117, names.size)

        val degrees = caliber.getJSONObject("professional_degrees")
        val doctoral = degrees.getJSONArray("doctoral")
        val master = degrees.getJSONArray("master")
        assertEquals(36, doctoral.length())
        assertEquals(31, master.length())
        val dCodes = (0 until doctoral.length()).map { doctoral.getJSONObject(it).getString("code") }
        val mCodes = (0 until master.length()).map { master.getJSONObject(it).getString("code") }
        assertEquals(36, dCodes.toSet().size)
        assertEquals(31, mCodes.toSet().size)
        assertTrue("博专代码第三位必须从 5 起（51–59…）", dCodes.all { it[2] >= '5' })
        assertTrue("硕专代码第三位必须从 5 起（51–59…）", mCodes.all { it[2] >= '5' })

        // 目录内有、镜像缺失的 5 个一级学科已在口径资产完整补录
        val supplement = caliber.getJSONArray("catalog_supplement")
        assertEquals(5, supplement.length())
        val supplementNames = (0 until supplement.length()).map { supplement.getJSONObject(it).getString("name") }
        assertTrue(supplementNames.all { it in names })

        // 旧版 118 条记录逐条映射到 2022 口径；库内记录一字节不减
        val disc = readJson("src/main/assets/disciplines/universal_disciplines.json")
        val arr = disc.getJSONArray("disciplines")
        assertEquals(118, arr.length())
        val dataset = (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }.toSet()
        assertEquals(118, dataset.size)
        val mapping = caliber.getJSONArray("legacy_mapping")
        assertEquals(118, mapping.length())
        val legacyNames = (0 until mapping.length()).map { mapping.getJSONObject(it).getString("legacy_name") }.toSet()
        assertEquals("旧版记录必须与 118 条镜像逐一闭合", dataset, legacyNames)
        for (i in 0 until mapping.length()) {
            val m = mapping.getJSONObject(i)
            val target = m.getString("caliber_name")
            if (m.getString("relation") == "to_professional") {
                assertTrue("$target 不在 2022 专业学位目录", target in dNames(doctoral) + mNames(master))
            } else {
                assertTrue("$target 不在 2022 一级学科目录", target in names)
            }
        }
        val categories = (0 until arr.length()).map { arr.getJSONObject(it).getString("category") }.toSet()
        assertEquals(14, categories.size)
    }

    private fun dNames(arr: org.json.JSONArray): Set<String> =
        (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }.toSet()

    private fun mNames(arr: org.json.JSONArray): Set<String> = dNames(arr)
}
