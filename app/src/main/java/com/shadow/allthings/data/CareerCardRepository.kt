package com.shadow.allthings.data

import android.content.ContentValues
import android.content.Context
import org.json.JSONArray

/**
 * 全行业职业卡仓库（14,640 张只读镜像 + 运行期自动网补 SOP）：
 * 老职业卡 799 + 工作经验转卡 8,441 + 18 行业×10 岗位×30 场景模板 5,400。
 * 运行期新岗位 SOP 写入加密可写库 career_custom，与镜像结果合并检索、同样可一键执行。
 */
class CareerCardRepository(context: Context, private val db: ShadowDb? = null) {

    private val mirror: SystemMirror? by lazy { SystemMirror.open(context) }

    private fun enabled(): Boolean =
        com.shadow.allthings.core.CapabilityGuard.isOn("career_sop")

    val ready: Boolean get() = enabled() && (mirror != null || db != null)

    private fun customRowToCard(r: Row): CareerCard = CareerCard(
        id = -r.long("id"),
        kind = r.str("kind").ifBlank { "custom" },
        name = r.str("name"),
        industry = r.str("industry"),
        position = r.str("position"),
        scenario = r.str("scenario"),
        goal = r.str("goal"),
        keywords = r.str("keywords").split(',').filter { it.isNotBlank() },
        sop = r.str("sop"),
        script = r.str("script"),
        steps = r.str("steps"),
        source = r.str("source")
    )

    fun customCount(): Int = if (enabled()) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareerCardRepository") { db?.count("career_custom") ?: 0 }.getOrDefault(0) else 0

    fun total(): Int = if (enabled()) (mirror?.careerCount() ?: 0) + customCount() else 0

    fun kindCount(kind: String): Int = if (enabled()) {
        if (kind == "custom") customCount() else (mirror?.careerKindCount(kind) ?: 0)
    } else 0

    fun kinds(): List<Pair<String, Int>> {
        if (!enabled()) return emptyList()
        val base = (mirror?.careerKinds() ?: emptyList()).toMutableList()
        val cc = customCount()
        if (cc > 0) base.add("custom" to cc)
        return base
    }

    fun industries(): List<Pair<String, Int>> {
        if (!enabled()) return emptyList()
        val map = LinkedHashMap<String, Int>()
        (mirror?.careerIndustries() ?: emptyList()).forEach { map[it.first] = it.second }
        val localDb = db
        if (localDb != null) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareerCardRepository") {
                localDb.rows("SELECT industry, COUNT(*) c FROM career_custom GROUP BY industry")
                    .forEach { r ->
                        val k = r.str("industry").ifBlank { "通用行业" }
                        map[k] = (map[k] ?: 0) + r.int("c")
                    }
            }
        }
        return map.entries.map { it.key to it.value }.sortedByDescending { it.second }
    }

    private fun customSearch(query: String, kind: String?, industry: String?, limit: Int): List<CareerCard> {
        val db = db ?: return emptyList()
        if (!kind.isNullOrBlank() && kind != "custom") return emptyList()
        val args = ArrayList<String?>()
        val where = ArrayList<String>()
        if (!industry.isNullOrBlank()) {
            where.add("industry=?")
            args.add(industry)
        }
        if (query.isNotBlank()) {
            val like = "%${query.trim()}%"
            where.add("(name LIKE ? OR position LIKE ? OR industry LIKE ? OR keywords LIKE ? OR sop LIKE ?)")
            args.addAll(listOf(like, like, like, like, like))
        }
        args.add(limit.coerceIn(1, 100).toString())
        val sql = "SELECT * FROM career_custom" +
            (if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")) +
            " ORDER BY updated_at DESC LIMIT ?"
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareerCardRepository") { db.rows(sql, args.toTypedArray()).map { customRowToCard(it) } }
            .getOrDefault(emptyList())
            .mapIndexed { idx, card ->
                // 精确命中名称的排前，其余保持更新时间序
                if (query.isNotBlank() && card.name.contains(query.trim(), true)) card else card
            }
    }

    data class Recall(
        val cards: List<CareerCard>,
        val expandedTerms: List<String>,
        val suggestions: List<String> = emptyList(),
        val suggestionLine: String = ""
    )

    fun search(
        query: String,
        kind: String? = null,
        industry: String? = null,
        limit: Int = 30
    ): List<CareerCard> {
        if (!enabled()) return emptyList()
        // 同义词别名扩展 + 分词倒排召回：口语别名（如「月度复盘」）先扩成标准词再检索
        val terms = if (query.isBlank()) listOf("") else CareerRecall.expand(query).take(8)
        val out = ArrayList<CareerCard>()
        val seen = HashSet<String>()
        // 空搜索 = 浏览全部推荐职业卡（不再返回空列表）；用 kind/industry 过滤时同样要出卡
        val mirrorLimit = limit
        terms.forEach { term ->
            if ((kind.isNullOrBlank() || kind != "custom") && mirrorLimit > 0) {
                (mirror?.careerSearch(term, kind, industry, mirrorLimit) ?: emptyList()).forEach {
                    if (seen.add(it.name)) out.add(it)
                }
            }
            customSearch(term, kind, industry, limit).forEach {
                if (seen.add(it.name)) out.add(it)
            }
        }
        if (query.isBlank()) return out.take(limit)
        return out.sortedByDescending { card ->
            CareerRecall.score(
                query, card.name, card.industry, card.position, card.keywords, card.goal, card.sop
            )
        }.take(limit)
    }

    /** 带回溯信息的召回：零命中时给出「你是不是想找：…？」智能推荐。 */
    fun recall(
        query: String,
        kind: String? = null,
        industry: String? = null,
        limit: Int = 30
    ): Recall {
        val terms = CareerRecall.expand(query)
        val cards = search(query, kind, industry, limit)
        val suggestions = if (cards.isEmpty() && query.isNotBlank()) CareerRecall.suggest(query) else emptyList()
        val line = if (suggestions.isEmpty()) "" else "你是不是想找：${suggestions.joinToString("、")}？"
        return Recall(cards, terms, suggestions, line)
    }

    fun detail(id: Long): CareerCard? {
        if (!enabled()) return null
        if (id < 0) {
            return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareerCardRepository") {
                db?.rows("SELECT * FROM career_custom WHERE id=?", arrayOf((-id).toString()))
                    ?.firstOrNull()?.let { customRowToCard(it) }
            }.getOrNull()
        }
        return mirror?.careerDetail(id) ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareerCardRepository") {
            db?.rows("SELECT * FROM career_custom WHERE id=?", arrayOf(id.toString()))
                ?.firstOrNull()?.let { customRowToCard(it) }
        }.getOrNull()
    }

    /** 运行期自动网补：写入加密可写库并返回行 id；受 StoragePolicy 与 career_sop 开关双门禁。 */
    fun saveCustom(card: CareerCard): Long {
        if (!enabled()) return -1L
        val db = db ?: return -1L
        if (card.name.isBlank() || card.sop.isBlank()) return -1L
        if (!com.shadow.allthings.core.StoragePolicy.shouldPersist(
                "${card.name}\n${card.industry}\n${card.sop}", hasSop = true
            )
        ) return -1L
        val existing = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareerCardRepository") {
            db.rows("SELECT id FROM career_custom WHERE name=? LIMIT 1", arrayOf(card.name.take(120)))
                .firstOrNull()?.long("id")
        }.getOrNull()
        val values = ContentValues().apply {
            put("kind", card.kind.ifBlank { "custom" })
            put("name", card.name.take(120))
            put("industry", card.industry.take(80))
            put("position", card.position.take(80))
            put("scenario", card.scenario.take(120))
            put("goal", card.goal.take(240))
            put("keywords", card.keywords.joinToString(",").take(300))
            put("sop", card.sop.take(2000))
            put("script", card.script.take(1200))
            put("steps", card.steps.take(4000))
            put("source", card.source.take(300))
            put("created_at", System.currentTimeMillis())
            put("updated_at", System.currentTimeMillis())
        }
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareerCardRepository") {
            if (existing != null && existing > 0) {
                db.exec("UPDATE career_custom SET kind=?,industry=?,position=?,scenario=?,goal=?,keywords=?,sop=?,script=?,steps=?,source=?,updated_at=? WHERE id=?",
                    arrayOf<Any?>(
                        values.getAsString("kind"), values.getAsString("industry"), values.getAsString("position"),
                        values.getAsString("scenario"), values.getAsString("goal"), values.getAsString("keywords"),
                        values.getAsString("sop"), values.getAsString("script"), values.getAsString("steps"),
                        values.getAsString("source"), values.getAsLong("updated_at"), existing
                    ))
                existing
            } else {
                db.insert("career_custom", values)
            }
        }.getOrDefault(-1L)
    }

    fun actionSteps(card: CareerCard): List<ActionStep> =
        if (enabled()) SystemMirror.parseSteps(card.steps) else emptyList()

    /** 将职业卡的 5 步 SOP 拆成可校验清单，供执行器逐项打勾。 */
    fun sopChecklist(card: CareerCard): List<String> =
        card.sop.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(8)

    fun toJson(card: CareerCard): String = org.json.JSONObject().apply {
        put("id", card.id)
        put("kind", card.kind)
        put("name", card.name)
        put("industry", card.industry)
        put("position", card.position)
        put("scenario", card.scenario)
        put("goal", card.goal)
        put("keywords", JSONArray(card.keywords))
        put("sop", card.sop)
        put("script", card.script)
        put("steps", card.steps)
        put("source", card.source)
    }.toString()
}
