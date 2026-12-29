package com.shadow.allthings.data

import android.content.ContentValues
import android.util.Log

/**
 * 七大知识库扩容：把 20,000 条对话百科按 OECD 分类法分流进七大知识库。
 *
 * 为什么这么做：七大知识库原本只有 76 条人工种子，敞开检索时常"查不到"。
 * 扩容用的是**已有的真实语料**（chatbook 表），按 [OecdTaxonomy] 的规则分流，
 * 同时打上 sub_tag 与四阶 tier，不打标、不编造。
 * 幂等：只要已有「对话百科」来源的条目就跳过，不会重复灌库。
 */
object KnowledgeExpander {

    private const val TAG = "KnowledgeExpander"
    const val PER_LIBRARY = 700
    const val TAG_CHATBOOK = "对话百科"

    /** 纯规则分流，纯函数，便于单测；与打包脚本同一套 OECD 规则。 */
    fun classify(question: String, answer: String): KnowledgeLibrary? =
        OecdTaxonomy.classify(question + " " + answer.take(200))?.first

    /** 返回本次写入条数（幂等命中原有数量时返回 0）。 */
    fun expand(db: ShadowDb, knowledge: KnowledgeRepository, perLibrary: Int = PER_LIBRARY): Int {
        val done = db.count("knowledge", "tags LIKE ?", arrayOf("%$TAG_CHATBOOK%"))
        if (done > 0) return 0
        val chatbookCount = db.count("chatbook")
        if (chatbookCount == 0) return 0

        val known = HashMap<String, MutableSet<String>>()
        db.rows("SELECT library, title FROM knowledge").forEach { r ->
            known.getOrPut(r.str("library")) { mutableSetOf() }.add(r.str("title"))
        }
        val counts = HashMap<String, Int>()
        var inserted = 0
        var offset = 0
        val page = 1000
        val startedAt = System.currentTimeMillis()

        while (offset < chatbookCount) {
            val rows = db.rows("SELECT question, answer FROM chatbook ORDER BY id LIMIT $page OFFSET $offset")
            if (rows.isEmpty()) break
            offset += page
            db.transaction {
                rows.forEach { row ->
                    val question = row.str("question")
                    val answer = row.str("answer")
                    if (question.isBlank() || answer.length < 30) return@forEach
                    val matched = OecdTaxonomy.classify(question + " " + answer.take(160))
                        ?: return@forEach
                    val library = matched.first
                    val used = counts[library.key] ?: 0
                    if (used >= perLibrary) return@forEach
                    val titles = known.getOrPut(library.key) { mutableSetOf() }
                    if (!titles.add(question)) return@forEach
                    val stage = OecdTaxonomy.tierOf(question, answer)
                    db.insert("knowledge", ContentValues().apply {
                        put("library", library.key)
                        put("title", question.take(120))
                        put("stage", stage.index)
                        put("tags", TAG_CHATBOOK)
                        put("sub_tags", matched.second)
                        put("content", answer.take(900))
                        put("source", "chatbook")
                        put("verified", 0)
                        put("authority_checked", 0)
                        put("updated_at", System.currentTimeMillis())
                    })
                    counts[library.key] = used + 1
                    inserted++
                }
            }
        }
        if (inserted > 0) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeExpander") { knowledge.refresh() }
            Log.i(TAG, "七大知识库扩容完成：新增 $inserted 条，用时 ${System.currentTimeMillis() - startedAt}ms，分库 $counts")
        }
        return inserted
    }
}
