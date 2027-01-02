package com.shadow.allthings.data

import android.content.Context
import android.util.Log
import com.shadow.allthings.automation.ActionCodec
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * 第 7 大一级分类【工作经验】的第二轨产出：可直接执行的技能卡。
 *
 * 卡面来自 scripts/build_work_sop.py 的真实开源工作语料（COIG-CQIA 职场/法律/电商/金融
 * 子集 + 开源技能仓库配方），每条卡是一段 CHAT 步骤链：命中后由助手中枢按 SOP 直接产出
 * 交付物，不再重复摸索。危险词条（转账/密码/验证码/破解等）在导入期直接拦截。
 */
class WorkSkillPack(
    private val context: Context,
    private val memory: AutomationMemoryRepository,
    private val db: ShadowDb
) {

    companion object {
        private const val TAG = "WorkSkillPack"
        // 扩展名不能是 .gz：AGP 打包会解压 gz 资产，运行时就找不到同名文件
        private const val ASSET = "skills/work_cards.pack"
        private const val MARK = "work_cards_v1"
        private const val MAX_CARDS = 900

        /** 硬刹车词表：工作卡里出现这些词一律不导入，避免把风险动作固化成"肌肉记忆"。 */
        private val BLOCK = listOf(
            "转账", "汇款", "红包", "验证码", "密码", "破解", "外挂", "刷单", "洗钱",
            "代开发票", "虚假", "诈骗", "赌博"
        )
    }

    fun isImported(): Boolean =
        db.rows("SELECT v FROM skillmeta WHERE k=?", arrayOf(MARK)).firstOrNull() != null

    /** 首次启动注入；返回新增卡数。 */
    fun install(force: Boolean = false): Int {
        if (!force && isImported()) return 0
        val existing = memory.skills().map { it.name }.toMutableSet()
        var added = 0
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorkSkillPack") {
            context.assets.open(ASSET).use { raw ->
                val stream = maybeGzip(raw)
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null && added < MAX_CARDS) {
                        val card = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorkSkillPack") { parse(line) }.getOrNull()
                        if (card != null && existing.add(card.name)) {
                            memory.saveSkill(
                                name = card.name,
                                goal = card.goal,
                                keywords = card.keywords,
                                steps = ActionCodec.encode(card.steps),
                                successCount = 1,
                                failCount = 0,
                                avgMs = 0
                            )
                            added++
                        }
                        line = reader.readLine()
                    }
                }
            }
            db.exec("INSERT OR REPLACE INTO skillmeta(k,v) VALUES(?,?)", arrayOf<Any?>(MARK, added.toString()))
            memory.audit("work", "工作经验技能卡注入", "新增 $added 张")
        }.onFailure {
            Log.w(TAG, "工作经验技能卡导入失败", it)
        }
        return added
    }

    private fun maybeGzip(raw: InputStream): InputStream {
        val buffered = BufferedInputStream(raw)
        buffered.mark(2)
        val gz = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()
        return if (gz) GZIPInputStream(buffered) else buffered
    }

    private fun parse(line: String): Card? {
        val obj = JSONObject(line)
        val name = obj.optString("name").trim()
        val goal = obj.optString("goal").trim()
        if (name.isBlank() || goal.isBlank()) return null
        if (BLOCK.any { it in line }) return null
        val keywords = ArrayList<String>()
        obj.optJSONArray("keywords")?.let { arr: JSONArray ->
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { keywords.add(it) }
            }
        }
        val steps = ArrayList<ActionStep>()
        obj.optJSONArray("steps")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val type = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorkSkillPack") { ActionType.valueOf(s.optString("type")) }
                    .getOrDefault(ActionType.CHAT)
                steps.add(
                    ActionStep(
                        type = type,
                        target = s.optString("target"),
                        value = s.optString("value"),
                        expect = s.optString("expect")
                    )
                )
            }
        }
        if (steps.isEmpty()) return null
        return Card(name, goal, keywords, steps)
    }

    private data class Card(
        val name: String,
        val goal: String,
        val keywords: List<String>,
        val steps: List<ActionStep>
    )
}
