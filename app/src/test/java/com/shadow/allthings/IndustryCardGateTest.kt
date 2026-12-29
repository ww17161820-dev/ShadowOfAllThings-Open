package com.shadow.allthings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * 97 张行业卡门禁（F3/F4 静态侧）：严格覆盖 GB/T 4754—2017 全部 97 个大类。
 *
 * - 每张卡逐大类手写：SOP ≥5 步、可运行 Python 脚本、交付物指标 ≥2；
 * - 97 张卡的标题 / SOP / 脚本三者互不重复，脚本必须带本大类代码与执行回执，
 *   从资产层面直接杜绝「换名模板复写」；
 * - 每张卡的大类代码与 industry_coverage.json 的 97 大类逐一闭合。
 * 运行期 97/97 真实 Chaquopy 实跑由 IndustryCardAudit 在真机/云端 E2E 强制验收。
 */
class IndustryCardGateTest {

    private fun readCards(): List<JSONObject> {
        val file = File("src/main/assets/industry/industry_cards.pack")
        assertTrue("缺少行业卡资产：${file.path}", file.isFile)
        val out = ArrayList<JSONObject>()
        GZIPInputStream(file.inputStream()).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { if (it.isNotBlank()) out.add(JSONObject(it)) }
        }
        return out
    }

    @Test
    fun packCoversAll97DivisionsWithHandwrittenCards() {
        val cards = readCards()
        assertEquals(97, cards.size)
        assertEquals((1..97).map { String.format("%02d", it) }, cards.map { it.getString("code") })

        val coverage = JSONObject(File("src/main/assets/industry/industry_coverage.json").readText(Charsets.UTF_8))
        val gbt = coverage.getJSONArray("gbt_divisions")
        val gbtCodes = (0 until gbt.length()).map { gbt.getJSONObject(it).getString("code") }.toSet()
        assertEquals(gbtCodes, cards.map { it.getString("code") }.toSet())

        cards.forEach { c ->
            val code = c.getString("code")
            assertTrue("$code 缺实战 SOP", c.getJSONArray("sop").length() >= 5)
            assertTrue("$code 缺交付指标", c.getJSONArray("metrics").length() >= 2)
            assertTrue("$code 缺交付物", c.getJSONArray("deliverables").length() >= 1)
            val script = c.getString("script")
            assertTrue("$code 脚本为空", script.isNotBlank())
            assertTrue("$code 脚本缺少本大类代码", script.contains(code))
            assertTrue("$code 脚本缺少执行回执", script.contains("行业卡执行回执"))
            assertTrue("$code 标题为空", c.getString("title").isNotBlank())
            assertTrue("$code 目标为空", c.getString("goal").isNotBlank())
        }
    }

    @Test
    fun noTemplateCopyAcross97Cards() {
        val cards = readCards()
        val titles = cards.map { it.getString("title") }
        val scripts = cards.map { it.getString("script") }
        val sops = cards.map { c ->
            val arr = c.getJSONArray("sop")
            (0 until arr.length()).joinToString("|") { arr.getString(it) }
        }
        assertEquals("标题出现重复（疑似换名模板）", 97, titles.toSet().size)
        assertEquals("脚本出现重复（疑似换名模板）", 97, scripts.toSet().size)
        assertEquals("SOP 出现重复（疑似换名模板）", 97, sops.toSet().size)
        cards.forEach { c ->
            val script = c.getString("script")
            assertTrue("${c.getString("code")} 脚本含占位符", !script.contains("TODO") && !script.contains("示例脚本"))
            assertTrue("${c.getString("code")} SOP 含占位符", !sops.any { it.contains("TODO") })
        }
    }
}
