package com.shadow.allthings.core.expert

import java.util.Locale

/** 一条检索命中：带原始分、质量加权后的分和命中依据。 */
data class ExpertSearchHit(
    val entry: ExpertEntry,
    val score: Double,
    val matchedBy: String
)

/**
 * 画像数据源：学科/行业常驻（轻量），职业/技能由镜像按查询返回，功能专家来自注册表，P0 专家来自专家包。
 * 单独抽成接口，方便 JVM 单测注入假数据源，也避免把 24,560 条明细全部解码进堆内存。
 */
interface ExpertCatalogSource {
    fun disciplines(): List<ExpertSeed>
    fun industries(): List<ExpertSeed>
    fun careerTotal(): Int
    fun skillTotal(): Int
    fun searchCareers(query: String, limit: Int): List<ExpertSeed>
    fun searchSkills(query: String, limit: Int): List<ExpertSeed>
    fun functionalEntries(): List<ExpertEntry> = ExpertCapabilityMapper.fromRegistries()
    fun p0Entries(): List<ExpertEntry> = emptyList()
    fun teams(): List<ExpertTeam> = emptyList()
    fun careerQualityCounts(): Map<ExpertQuality, Int> = emptyMap()
    fun skillQualityCounts(): Map<ExpertQuality, Int> = emptyMap()
    fun customEntries(): List<ExpertEntry> = emptyList()
}

/**
 * 万物专家目录（v5.4.0-universal）：统一检索 24,560 个虚拟专家画像。
 *
 * 口径：118 学科 + 97 行业 + 14,640 职业 + 9,581 技能 + 35 能力卡 + 89 工具 = 24,560 个画像；
 * 其中 124 个功能专家绑定真实注册表；P0 专家（专家中心首屏）单独计数，不混入画像总数。
 *
 * 内存策略：学科 118 + 行业 97 + 功能 124 + P0 24 常驻（轻量对象，约 1–2 MB）；
 * 职业/技能明细不常驻，检索时由来源按查询返回 top-k 再统一打分，避免几十 MB 的堆占用。
 */
class ExpertCatalog(private val source: ExpertCatalogSource) {

    val disciplines: List<ExpertEntry> by lazy { source.disciplines().map { it.toEntry() } }
    val industries: List<ExpertEntry> by lazy { source.industries().map { it.toEntry() } }
    val functional: List<ExpertEntry> by lazy { source.functionalEntries() }
    val p0: List<ExpertEntry> by lazy { source.p0Entries() }
    val teams: List<ExpertTeam> by lazy { source.teams() }
    val custom: List<ExpertEntry> by lazy { source.customEntries() }

    /** 常驻轻量条目：学科 + 行业 + 功能专家 + P0 + 自定义。 */
    val resident: List<ExpertEntry> by lazy { disciplines + industries + functional + p0 + custom }

    private val residentById: Map<String, ExpertEntry> by lazy {
        val m = LinkedHashMap<String, ExpertEntry>()
        for (e in resident) if (!m.containsKey(e.id)) m[e.id] = e
        m
    }

    fun find(id: String): ExpertEntry? = residentById[id]

    fun team(id: String): ExpertTeam? = teams.firstOrNull { it.id == id }

    /** 默认专家团：按目标关键词路由到 4 个固定团之一；拿不准时用产品交付团。 */
    fun pickTeam(goal: String): ExpertTeam? {
        if (teams.isEmpty()) return null
        val g = normalize(goal)
        val rule = when {
            containsAny(g, "安全", "隐私", "合规", "法务", "风控", "诈骗", "审计", "脱敏") -> "team:security"
            containsAny(g, "文案", "内容", "增长", "营销", "客服", "海报", "短视频", "小红书", "公众号") -> "team:content"
            containsAny(g, "测试", "验收", "构建", "发布", "签名", "代码", "缺陷", "回归", "apk", "android") -> "team:engineering"
            else -> "team:delivery"
        }
        return teams.firstOrNull { it.id == rule } ?: teams.first()
    }

    fun stats(): ExpertCatalogStats {
        val caps = functional.count { it.sourceKind == ExpertSourceKind.CAPABILITY }
        val tools = functional.count { it.sourceKind == ExpertSourceKind.TOOL }
        val careerQ = source.careerQualityCounts().ifEmpty {
            if (source.careerTotal() > 0) mapOf(ExpertQuality.STANDARD to source.careerTotal()) else emptyMap()
        }
        val skillQ = source.skillQualityCounts().ifEmpty {
            if (source.skillTotal() > 0) mapOf(ExpertQuality.OPEN_SOURCE to source.skillTotal()) else emptyMap()
        }
        // 质量分布只统计 24,560 个目录画像（不含额外 P0 专家与用户自定义专家）
        val quality = LinkedHashMap<ExpertQuality, Int>()
        for (q in ExpertQuality.entries) quality[q] = 0
        (disciplines + industries + functional).forEach { quality[it.quality] = (quality[it.quality] ?: 0) + 1 }
        careerQ.forEach { (q, n) -> quality[q] = (quality[q] ?: 0) + n }
        skillQ.forEach { (q, n) -> quality[q] = (quality[q] ?: 0) + n }
        val total = disciplines.size + industries.size + source.careerTotal() + source.skillTotal() + caps + tools
        return ExpertCatalogStats(
            disciplines = disciplines.size,
            industries = industries.size,
            careers = source.careerTotal(),
            skills = source.skillTotal(),
            capabilities = caps,
            tools = tools,
            p0 = p0.size,
            teams = teams.size,
            functionalBound = caps + tools,
            totalProfiles = total,
            curatedCount = quality[ExpertQuality.CURATED] ?: 0,
            advisorCount = resident.count { it.advisoryOnly },
            executorCount = resident.count { it.executable },
            qualityCounts = quality
        )
    }

    /** 估算常驻轻索引字节数：每个画像约 180 字节（仅用于统计页说明，不是实测内存）。 */
    fun estimatedResidentIndexBytes(): Long = stats().totalProfiles * 180L

    fun byFamily(family: ExpertFamily, limit: Int = 60): List<ExpertEntry> =
        resident.filter { it.family == family }.sortedWith(
            compareByDescending<ExpertEntry> { it.quality.weight }
                .thenByDescending { it.custom }
                .thenBy { it.name }
        ).take(limit.coerceIn(1, 200))

    /**
     * 统一检索：常驻条目 + 职业/技能按需召回，质量加权、低质降权、低于阈值返回空。
     * query 为空时进入浏览态（按 family / sourceKind 过滤常驻条目），不会把无关结果当命中。
     */
    fun search(
        query: String,
        family: ExpertFamily? = null,
        sourceKind: ExpertSourceKind? = null,
        limit: Int = 30,
        includeDomain: Boolean = true
    ): List<ExpertSearchHit> {
        val safeLimit = limit.coerceIn(1, 100)
        val q = normalize(query)
        if (q.isEmpty()) {
            return resident.asSequence()
                .filter { family == null || it.family == family }
                .filter { sourceKind == null || it.sourceKind == sourceKind }
                .sortedWith(compareByDescending<ExpertEntry> { it.quality.weight }.thenBy { it.name })
                .take(safeLimit)
                .map { ExpertSearchHit(it, 0.0, "browse") }
                .toList()
        }
        val hits = ArrayList<ExpertSearchHit>()
        for (e in resident) {
            if (family != null && e.family != family) continue
            if (sourceKind != null && e.sourceKind != sourceKind) continue
            val s = scoreEntry(e, q)
            if (s != null) hits += s
        }
        val wantDomain = sourceKind == null ||
            sourceKind == ExpertSourceKind.CAREER || sourceKind == ExpertSourceKind.SKILL
        if (includeDomain && wantDomain) {
            val domainSeeds = ArrayList<ExpertSeed>()
            if (family == null || family in setOf(ExpertFamily.DATA_SEARCH_AI, ExpertFamily.OFFICE_PRODUCTIVITY)) {
                // 中英混排/无空格查询（如「Excel表格」）拆成词条再召回，避免整串匹配失败
                for (term in domainTerms(query)) {
                    if (sourceKind == null || sourceKind == ExpertSourceKind.SKILL) {
                        domainSeeds += runCatching { source.searchSkills(term, safeLimit) }.getOrDefault(emptyList())
                    }
                    if (sourceKind == null || sourceKind == ExpertSourceKind.CAREER) {
                        domainSeeds += runCatching { source.searchCareers(term, safeLimit) }.getOrDefault(emptyList())
                    }
                }
            }
            for (seed in domainSeeds) {
                if (family != null && seed.family != family) continue
                if (sourceKind != null && seed.sourceKind != sourceKind) continue
                val entry = seed.toEntry()
                val s = scoreEntry(entry, q) ?: continue
                hits += s
            }
        }
        return dedupeAndSort(hits, q, safeLimit)
    }

    /** 仅查常驻条目（不触发镜像/职业技能检索，适合主线程或快速筛选）。 */
    fun searchResident(
        query: String,
        family: ExpertFamily? = null,
        sourceKind: ExpertSourceKind? = null,
        limit: Int = 30
    ): List<ExpertSearchHit> = search(query, family, sourceKind, limit, includeDomain = false)

    /**
     * 功能路由：把目标路由到绑定真实注册表的功能专家（能力卡/工具）或 P0 执行型专家。
     * 只从常驻条目里找，未命中返回空，不猜。
     */
    fun routeFunctional(query: String, limit: Int = 3): List<ExpertEntry> {
        val q = normalize(query)
        if (q.isEmpty()) return emptyList()
        val candidates = resident.filter {
            it.sourceKind == ExpertSourceKind.CAPABILITY ||
                it.sourceKind == ExpertSourceKind.TOOL ||
                (it.sourceKind == ExpertSourceKind.SPECIALIST && it.executable)
        }
        return candidates.mapNotNull { e -> scoreEntry(e, q)?.let { e to it.score } }
            .filter { (_, score) -> score >= MIN_ROUTE_SCORE }
            .sortedByDescending { it.second }
            .take(limit.coerceIn(1, 10))
            .map { it.first }
    }

    private fun dedupeAndSort(hits: List<ExpertSearchHit>, q: String, limit: Int): List<ExpertSearchHit> {
        val best = LinkedHashMap<String, ExpertSearchHit>()
        for (h in hits) {
            val old = best[h.entry.id]
            if (old == null || h.score > old.score) best[h.entry.id] = h
        }
        return best.values.sortedWith(
            compareByDescending<ExpertSearchHit> { it.score }
                .thenByDescending { it.entry.quality.weight }
                .thenBy { it.entry.name }
        ).take(limit)
    }

    private fun scoreEntry(e: ExpertEntry, q: String): ExpertSearchHit? {
        val name = compact(e.name)
        val qc = compact(q)
        val familyLabel = compact(e.family.label)
        val tags = e.tags.map { compact(it) }.filter { it.isNotEmpty() }
        var raw = 0.0
        var by = ""
        // 精确/包含比较都忽略空格，避免「Excel表格」与「Excel 表格」匹配不上
        when {
            name.isNotEmpty() && name == qc -> { raw += 140.0; by = "名称精确" }
            name.length >= 2 && qc.contains(name) -> { raw += 95.0; by = "名称被问题包含" }
            qc.length >= 2 && name.contains(qc) -> { raw += 80.0; by = "名称包含关键词" }
        }
        for (tag in tags) {
            when {
                tag == qc -> { raw += 55.0; if (by.isEmpty()) by = "标签精确" }
                tag.length >= 2 && qc.contains(tag) -> { raw += 40.0; if (by.isEmpty()) by = "标签命中" }
                qc.length >= 2 && tag.contains(qc) -> { raw += 30.0; if (by.isEmpty()) by = "标签包含" }
            }
        }
        if (familyLabel.isNotEmpty() && (qc.contains(familyLabel) || familyLabel.contains(qc))) {
            raw += 25.0
            if (by.isEmpty()) by = "能力族"
        }
        if (qc.length >= 2 && e.knowledgeScope.any { compact(it).contains(qc) }) {
            raw += 10.0
            if (by.isEmpty()) by = "知识域"
        }
        if (raw <= 0.0) return null
        val bias = when (e.sourceKind) {
            ExpertSourceKind.SPECIALIST -> 8.0
            ExpertSourceKind.CAPABILITY, ExpertSourceKind.TOOL -> 4.0
            else -> 0.0
        }
        val weighted = raw * e.quality.weight + bias
        if (weighted < MIN_SCORE) return null
        return ExpertSearchHit(e, weighted, by.ifEmpty { "综合" })
    }

    companion object {
        /** 命中阈值：低于此分视为无关，返回空，不硬凑结果。 */
        const val MIN_SCORE = 18.0
        /** 功能路由阈值更高：只有明确命中才把目标交给可执行专家。 */
        const val MIN_ROUTE_SCORE = 30.0

        fun normalize(s: String): String = s.trim().lowercase(Locale.ROOT)
            .replace('\u3000', ' ')
            .replace(Regex("\\s+"), " ")

        /** 去掉全部空白后的紧凑形式：中英混排查询（Excel表格 / Excel 表格）共用同一口径。 */
        fun compact(s: String): String = normalize(s).replace(" ", "")

        /** 把查询拆成可召回的词条：空格分词 + 中英边界拆分（最多 4 个，保序去重）。 */
        fun domainTerms(raw: String): List<String> {
            val base = raw.trim()
            if (base.isEmpty()) return emptyList()
            val out = LinkedHashMap<String, String>()
            out[normalize(base)] = base
            for (token in base.split(Regex("\\s+"))) {
                if (token.isBlank()) continue
                out[normalize(token)] = token
                Regex("[A-Za-z0-9_]+|[^A-Za-z0-9_\\s]+").findAll(token).forEach { m ->
                    val part = m.value
                    if (part.length >= 2) out[normalize(part)] = part
                }
            }
            return out.values.take(4)
        }

        private fun containsAny(haystack: String, vararg words: String): Boolean = words.any { haystack.contains(it) }

        /** 生成「检索/路由用」的轻量种子，兼容 JSON 专家包解析出的域名画像。 */
        fun seed(
            id: String,
            rawId: String,
            name: String,
            family: ExpertFamily,
            sourceKind: ExpertSourceKind,
            sourceAsset: String,
            tags: List<String> = emptyList(),
            summary: String = "",
            quality: ExpertQuality = ExpertQuality.STANDARD,
            boundary: String = "",
            risk: ExpertRisk = ExpertRisk.LOW
        ): ExpertSeed = ExpertSeed(id, rawId, name, family, sourceKind, sourceAsset, tags, summary, quality, boundary, risk)
    }
}
