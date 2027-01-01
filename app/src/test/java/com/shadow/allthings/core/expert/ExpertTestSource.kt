package com.shadow.allthings.core.expert

import java.io.File

/** JVM 单测用的假数据源：真实读取仓库里的专家包，学科/行业/职业/技能用可控数据代替镜像。 */
class ExpertTestSource(
    private val careerSeeds: List<ExpertSeed> = emptyList(),
    private val skillSeeds: List<ExpertSeed> = emptyList(),
    private val unknownCareerQuery: Set<String> = setOf("量子纠缠的平行宇宙", "完全不存在的关键词", "zzzz")
) : ExpertCatalogSource {

    val pack: ExpertPackCodec.Pack by lazy {
        val f = locate("src/main/assets/experts/expert_packs.json")
        ExpertPackCodec.parsePack(f.readText(Charsets.UTF_8))
    }

    override fun disciplines(): List<ExpertSeed> = (1..118).map { i ->
        ExpertSeed(
            id = "discipline:d$i", rawId = "d$i", name = "学科$i 画像",
            family = ExpertFamily.DATA_SEARCH_AI,
            sourceKind = ExpertSourceKind.DISCIPLINE,
            sourceAsset = "universal_disciplines.json",
            tags = listOf("学科$i", "学科${i}领域"),
            quality = ExpertQuality.CURATED
        )
    }

    override fun industries(): List<ExpertSeed> = (1..97).map { i ->
        val code = "%02d".format(i)
        ExpertSeed(
            id = "industry:i$i", rawId = code, name = "行业$i 画像",
            family = ExpertFamily.BACKEND_OPS,
            sourceKind = ExpertSourceKind.INDUSTRY,
            sourceAsset = "industry_cards.pack",
            tags = listOf("行业$i", "行业${i}领域"),
            quality = ExpertQuality.CURATED
        )
    }

    override fun careerTotal(): Int = 14640
    override fun skillTotal(): Int = 9581

    override fun searchCareers(query: String, limit: Int): List<ExpertSeed> {
        if (query.trim() in unknownCareerQuery) return emptyList()
        val q = query.lowercase()
        return careerSeeds.filter { s ->
            s.tags.any { it.lowercase().contains(q) } || s.name.lowercase().contains(q)
        }.take(limit)
    }

    override fun searchSkills(query: String, limit: Int): List<ExpertSeed> {
        if (query.trim() in unknownCareerQuery) return emptyList()
        val q = query.lowercase()
        return skillSeeds.filter { s ->
            s.tags.any { it.lowercase().contains(q) } || s.name.lowercase().contains(q)
        }.take(limit)
    }

    override fun p0Entries(): List<ExpertEntry> = pack.experts
    override fun teams(): List<ExpertTeam> = pack.teams

    override fun careerQualityCounts(): Map<ExpertQuality, Int> = mapOf(
        ExpertQuality.CURATED to 1000,
        ExpertQuality.STANDARD to 9000,
        ExpertQuality.SKELETON to 3000,
        ExpertQuality.LEGACY to 1640
    )

    override fun skillQualityCounts(): Map<ExpertQuality, Int> = mapOf(ExpertQuality.OPEN_SOURCE to 9581)

    override fun customEntries(): List<ExpertEntry> = emptyList()

    companion object {
        fun locate(relative: String): File {
            val candidates = listOf(
                File(relative),
                File("../$relative"),
                File("../../$relative"),
                File("../app/$relative"),
                File("app/$relative")
            )
            return candidates.firstOrNull { it.exists() }
                ?: error("找不到文件 $relative（cwd=${File(".").absolutePath}）")
        }

        fun career(id: Long, name: String, quality: ExpertQuality, tags: List<String>): ExpertSeed = ExpertSeed(
            id = "career:$id", rawId = id.toString(), name = name,
            family = ExpertFamily.LIFE_HEALTH, sourceKind = ExpertSourceKind.CAREER,
            sourceAsset = "内置职业卡镜像", tags = tags, quality = quality
        )

        fun skill(id: Long, name: String, tags: List<String>): ExpertSeed = ExpertSeed(
            id = "skill:$id", rawId = id.toString(), name = name,
            family = ExpertFamily.OFFICE_PRODUCTIVITY, sourceKind = ExpertSourceKind.SKILL,
            sourceAsset = "开源技能库", tags = tags, quality = ExpertQuality.OPEN_SOURCE
        )
    }
}
