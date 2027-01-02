package com.shadow.allthings.data

import android.content.Context
import org.json.JSONObject
import java.util.zip.GZIPInputStream

/**
 * GB/T 4754—2017 全部 97 个行业大类的纯金行业卡（assets/industry/industry_cards.pack）。
 *
 * 每张卡逐大类手写：6 步实战 SOP + 可运行 Python 脚本 + 交付物指标；只读资产，
 * 不改动 9,581 张技能卡、14,640 张职业卡与 1.22 GB 只读镜像。
 */
class IndustryCardRepository(private val context: Context) {

    data class Card(
        val code: String,
        val section: String,
        val name: String,
        val title: String,
        val goal: String,
        val sop: List<String>,
        val script: String,
        val metrics: List<String>,
        val deliverables: List<String>,
        val keywords: List<String>,
        val discipline: String,
        val careerIndustry: String,
        val standard: String
    )

    private val cache: List<Card> by lazy { load() }

    fun all(): List<Card> = cache

    fun total(): Int = cache.size

    fun find(code: String): Card? = cache.firstOrNull { it.code == code }

    private fun load(): List<Card> {
        val out = ArrayList<Card>()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("IndustryCardRepository") {
            context.assets.open("industry/industry_cards.pack").use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { line ->
                        if (line.isBlank()) return@forEach
                        val o = JSONObject(line)
                        out.add(
                            Card(
                                code = o.optString("code"),
                                section = o.optString("section"),
                                name = o.optString("name"),
                                title = o.optString("title"),
                                goal = o.optString("goal"),
                                sop = o.optJSONArray("sop").toStringList(),
                                script = o.optString("script"),
                                metrics = o.optJSONArray("metrics").toStringList(),
                                deliverables = o.optJSONArray("deliverables").toStringList(),
                                keywords = o.optJSONArray("keywords").toStringList(),
                                discipline = o.optString("discipline"),
                                careerIndustry = o.optString("career_industry"),
                                standard = o.optString("standard")
                            )
                        )
                    }
                }
            }
        }
        return out.sortedBy { it.code }
    }
}

private fun org.json.JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
}
