package com.shadow.allthings.data

import android.content.ContentValues
import android.content.Context
import android.util.Log
import com.shadow.allthings.core.HeavyWork
import com.shadow.allthings.core.SettingsStore
import org.json.JSONObject
import java.io.BufferedInputStream
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 对话百科：20,000+ 条结构化问答卡（真实中文语料，SkillScanner 已排毒）。
 *
 * 零大模型：靠关键词命中 + 长度归一打分回答日常闲聊与生活常识，
 * 查不到就如实说查不到，绝不用"编一段"来充数。
 */
class ChatbookRepository(
    private val db: ShadowDb,
    private val context: Context
) {
    private companion object {
        const val TAG = "Chatbook"
        const val ASSET = "knowledge/chatbook.pack"
    }

    @Volatile var ready: Boolean = false
        private set
    @Volatile var count: Int = 0
        private set
    @Volatile var lastSearchMs: Long = 0
        private set

    private val mirror: SystemMirror? by lazy { SystemMirror.open(context) }

    /** 全量对话百科条数（优先镜像 meta_summary，其次已导入计数）。 */
    fun countNow(): Int = mirror?.chatbookCount()?.takeIf { it > 0 } ?: count

    /** 首次启动后台流式解压入库；已入过就不再重复，除非版本号提升。 */
    suspend fun bootstrap(settings: SettingsStore? = null): Int = withContext(HeavyWork.dispatcher) {
        mirror?.let {
            count = it.chatbookCount()
            ready = count > 0
            Log.i(TAG, "对话百科由只读系统镜像直挂：$count 条")
            return@withContext count
        }
        db.exec(
            "CREATE TABLE IF NOT EXISTS chatbook(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, question TEXT NOT NULL, " +
                "answer TEXT NOT NULL, tags TEXT NOT NULL DEFAULT '', " +
                "UNIQUE(question))"
        )
        db.exec("CREATE INDEX IF NOT EXISTS idx_chatbook_q ON chatbook(question)")
        count = db.rows("SELECT COUNT(*) c FROM chatbook").firstOrNull()?.int("c") ?: 0
        val assetCount = readAssetCount()
        if (count >= assetCount && assetCount > 0) {
            ready = true
            Log.i(TAG, "对话百科已在库：$count 条")
            return@withContext count
        }
        val started = System.currentTimeMillis()
        var imported = 0
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ChatbookRepository") {
            context.assets.open(ASSET).use { raw ->
                GZIPInputStream(BufferedInputStream(raw, 64 * 1024)).bufferedReader().use { reader ->
                    var batch = ArrayList<Pair<String, String>>(400)
                    val tags = ArrayList<String>(400)
                    reader.lineSequence().forEach { line ->
                        if (line.isBlank()) return@forEach
                        val obj = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ChatbookRepository") { JSONObject(line) }.getOrNull() ?: return@forEach
                        val q = obj.optString("q").trim()
                        val a = obj.optString("a").trim()
                        if (q.isBlank() || a.isBlank()) return@forEach
                        batch.add(q to a)
                        tags.add(obj.optString("t"))
                        if (batch.size >= 400) {
                            imported += flush(batch, tags)
                            batch = ArrayList(400)
                            tags.clear()
                        }
                    }
                    if (batch.isNotEmpty()) imported += flush(batch, tags)
                }
            }
        }.onFailure { Log.w(TAG, "对话百科导入中断（已入库 $imported 条）", it) }
        count = db.rows("SELECT COUNT(*) c FROM chatbook").firstOrNull()?.int("c") ?: imported
        ready = count > 0
        Log.i(TAG, "对话百科入库 $count 条，耗时 ${System.currentTimeMillis() - started}ms")
        count
    }

    private fun readAssetCount(): Int = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ChatbookRepository") {
        context.assets.open("knowledge/chatbook.count").bufferedReader().use { it.readText().trim().toInt() }
    }.getOrDefault(0)

    private fun flush(batch: List<Pair<String, String>>, tags: List<String>): Int {
        var ok = 0
        db.transaction {
            batch.forEachIndexed { index, (q, a) ->
                val values = ContentValues().apply {
                    put("question", q)
                    put("answer", a)
                    put("tags", tags.getOrNull(index) ?: "")
                }
                if (db.insert("chatbook", values) > 0) ok++
            }
        }
        return ok
    }

    /**
     * 检索最贴近的一条问答。中文按二元切分打分，英文按整词；
     * 分数 = 命中词覆盖率的平方 × 长度惩罚，避免长答案靠字数取胜。
     */
    fun ask(question: String, limit: Int = 3): List<Pair<String, String>> {
        mirror?.let {
            val res = it.chatbookAsk(question, limit)
            lastSearchMs = it.lastSearchMs
            return res
        }
        val started = System.nanoTime()
        val keys = terms(question)
        if (keys.isEmpty()) {
            lastSearchMs = 0
            return emptyList()
        }
        // 先用最长的词粗筛，避免全表扫
        val like = "%${keys.maxByOrNull { it.length }!!}%"
        val rows = db.rows(
            "SELECT question, answer FROM chatbook WHERE question LIKE ? LIMIT 400",
            arrayOf(like)
        )
        val scored = rows.mapNotNull { row ->
            val q = row.str("question")
            val a = row.str("answer")
            val hit = keys.count { q.contains(it) }
            if (hit == 0) {
                null
            } else {
                val coverage = hit.toDouble() / keys.size
                val lengthPenalty = 1.0 + kotlin.math.ln(1.0 + q.length / 40.0)
                (q to a) to (coverage * coverage / lengthPenalty)
            }
        }
        val result = scored.sortedByDescending { it.second }
            .filter { it.second >= 0.18 }
            .take(limit)
            .map { it.first }
        lastSearchMs = (System.nanoTime() - started) / 1_000_000
        return result
    }

    /** 二次兜底：短问句直接找最像的原句。 */
    private fun terms(text: String): List<String> {
        val clean = text.trim().lowercase().replace(Regex("[\\s，。！？、,.!?；:：\"'（）()]+"), " ")
        val out = LinkedHashSet<String>()
        Regex("[a-z0-9][a-z0-9_+.#-]{1,20}").findAll(clean).forEach { out.add(it.value) }
        val cjk = clean.filter { it in '\u4e00'..'\u9fff' }
        if (cjk.length == 1) out.add(cjk)
        for (i in 0 until (cjk.length - 1)) out.add(cjk.substring(i, i + 2))
        return out.take(24).toList()
    }
}
