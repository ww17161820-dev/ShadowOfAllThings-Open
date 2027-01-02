package com.shadow.allthings.core.expert

import android.content.Context
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.data.CareerCard
import com.shadow.allthings.data.IndustryCardRepository
import com.shadow.allthings.living.DisciplineSeatCatalog
import java.util.Locale

/**
 * Android 侧数据源：从应用自身资产/镜像/注册表构建 24,560 个虚拟专家画像。
 *
 *  - 学科 118：DisciplineSeatCatalog（应用内置全学科资产）
 *  - 行业 97：IndustryCardRepository（GB/T 4754 行业卡）
 *  - 职业 14,640：镜像职业卡（按查询返回，不常驻明细）
 *  - 技能 9,581：SkillDex（按查询返回，不常驻明细）
 *  - 能力卡 35 + 工具 89：ExpertCapabilityMapper 映射真实注册表
 *  - P0 专家 24 + 专家团 4：assets/experts/expert_packs.json（原创内容）
 */
class ExpertAndroidSource(
    private val context: Context,
    private val runtime: ShadowRuntime,
    private val customEntries: List<ExpertEntry> = emptyList()
) : ExpertCatalogSource {

    private val pack: ExpertPackCodec.Pack by lazy {
        val text = runCatching {
            context.assets.open("experts/expert_packs.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
        ExpertPackCodec.parsePack(text)
    }

    private val industriesRepo: IndustryCardRepository by lazy { IndustryCardRepository(context) }

    override fun disciplines(): List<ExpertSeed> = runCatching {
        DisciplineSeatCatalog.all().map { d ->
            ExpertSeed(
                id = "discipline:${d.id}",
                rawId = d.id,
                name = "${d.name}学科画像",
                family = familyOfDiscipline(d.category),
                sourceKind = ExpertSourceKind.DISCIPLINE,
                sourceAsset = "assets/disciplines/universal_disciplines.json（14 门类 / 118 学科）",
                tags = (listOf(d.name, d.category) + d.keywords + d.careers).filter { it.isNotBlank() }.distinct(),
                summary = d.definition,
                quality = ExpertQuality.CURATED,
                boundary = d.careerBoundary.ifBlank { "学科画像只做检索、解释与学习辅助，不替代持证专业人士。" }
            )
        }
    }.getOrDefault(emptyList())

    override fun industries(): List<ExpertSeed> = runCatching {
        industriesRepo.all().map { c ->
            ExpertSeed(
                id = "industry:${c.code}",
                rawId = c.code,
                name = "${c.name}行业画像",
                family = familyOfIndustry(c.section, c.name),
                sourceKind = ExpertSourceKind.INDUSTRY,
                sourceAsset = "assets/industry/industry_cards.pack（GB/T 4754—2017 97 大类）",
                tags = (listOf(c.name, c.section) + c.keywords.filter { it.isNotBlank() }).distinct(),
                summary = c.goal,
                quality = ExpertQuality.CURATED,
                boundary = "行业画像只做流程参考与常识科普，不替代持证专业人士、监管要求或企业制度。"
            )
        }
    }.getOrDefault(emptyList())

    override fun careerTotal(): Int = runCatching {
        if (runtime.ready && runtime.careersReady) runtime.careers.total()
        else com.shadow.allthings.data.SystemMirror.open(context)?.careerCount() ?: 0
    }.getOrDefault(0)

    override fun skillTotal(): Int = runCatching {
        if (runtime.ready && runtime.dexReady) runtime.dex.total()
        else com.shadow.allthings.data.SystemMirror.open(context)?.skillsCount() ?: 0
    }.getOrDefault(0)

    override fun searchCareers(query: String, limit: Int): List<ExpertSeed> = runCatching {
        if (!runtime.ready || !runtime.careersReady) return emptyList()
        runtime.careers.search(query, limit = limit).map(::careerSeed)
    }.getOrDefault(emptyList())

    override fun searchSkills(query: String, limit: Int): List<ExpertSeed> = runCatching {
        if (!runtime.ready || !runtime.dexReady) return emptyList()
        runtime.dex.search(query, limit = limit).map { d ->
            ExpertSeed(
                id = "skill:${d.id}",
                rawId = d.id.toString(),
                name = "${d.name}技能画像",
                family = familyOfText(d.name + " " + d.cat),
                sourceKind = ExpertSourceKind.SKILL,
                sourceAsset = "技能库 ${d.sourceLabel}（开源条目，风险标记：${d.risk}）",
                tags = (listOf(d.name, d.cat) + d.hits).filter { it.isNotBlank() }.distinct(),
                summary = d.desc.take(80),
                quality = ExpertQuality.OPEN_SOURCE,
                boundary = "开源技能画像，使用前核对来源许可证与风险标记（${d.risk}）；不冒充原作者，不替代人工复核。"
            )
        }
    }.getOrDefault(emptyList())

    override fun functionalEntries(): List<ExpertEntry> = ExpertCapabilityMapper.fromRegistries()

    override fun p0Entries(): List<ExpertEntry> = pack.experts

    override fun teams(): List<ExpertTeam> = pack.teams

    override fun careerQualityCounts(): Map<ExpertQuality, Int> = runCatching {
        if (!runtime.ready || !runtime.careersReady) return emptyMap()
        val out = LinkedHashMap<ExpertQuality, Int>()
        runtime.careers.kinds().forEach { (kind, count) ->
            val q = qualityOfCareerKind(kind)
            out[q] = (out[q] ?: 0) + count
        }
        out
    }.getOrDefault(emptyMap())

    override fun skillQualityCounts(): Map<ExpertQuality, Int> =
        if (skillTotal() > 0) mapOf(ExpertQuality.OPEN_SOURCE to skillTotal()) else emptyMap()

    override fun customEntries(): List<ExpertEntry> = customEntries

    private fun careerSeed(c: CareerCard): ExpertSeed {
        val rawText = ExpertCareerNaming.simplified(listOf(c.name, c.industry, c.scenario, c.goal).joinToString(" "))
        return ExpertSeed(
            id = "career:${c.id}",
            rawId = c.id.toString(),
            name = ExpertCareerNaming.displayName(c.name, c.position, c.kind, c.id),
            family = familyOfText(rawText),
            sourceKind = ExpertSourceKind.CAREER,
            sourceAsset = c.source.ifBlank { "应用内置职业卡镜像" } + "（${qualityOfCareerKind(c.kind).label}）",
            tags = (c.keywords + listOf(c.name, c.industry, c.scenario, c.position)).map(ExpertCareerNaming::simplified)
                .filter { it.isNotBlank() }.distinct(),
            summary = ExpertCareerNaming.simplified(c.goal).take(80),
            quality = qualityOfCareerKind(c.kind),
            boundary = ExpertCareerNaming.boundary(c.kind)
        )
    }

    companion object {
        fun qualityOfCareerKind(kind: String): ExpertQuality = when {
            kind.contains("精编") || kind.contains("curated", true) -> ExpertQuality.CURATED
            kind.contains("骨架") || kind.contains("skeleton", true) -> ExpertQuality.SKELETON
            kind.contains("旧") || kind.contains("legacy", true) -> ExpertQuality.LEGACY
            else -> ExpertQuality.STANDARD
        }

        fun familyOfDiscipline(category: String): ExpertFamily = when {
            category.contains("医") -> ExpertFamily.LIFE_HEALTH
            category.contains("教育") -> ExpertFamily.LEARNING_CAREER
            category.contains("经济") || category.contains("管理") -> ExpertFamily.BUSINESS_FINANCE_LEGAL
            category.contains("法") || category.contains("军事") -> ExpertFamily.SECURITY_PRIVACY
            category.contains("文") || category.contains("艺术") || category.contains("哲学") || category.contains("历史") -> ExpertFamily.DESIGN_CONTENT
            category.contains("工") || category.contains("农") || category.contains("理") || category.contains("交叉") -> ExpertFamily.INDUSTRIAL_HARDWARE
            else -> ExpertFamily.DATA_SEARCH_AI
        }

        fun familyOfIndustry(section: String, name: String): ExpertFamily {
            val s = "$section $name".lowercase(Locale.ROOT)
            return when {
                s.contains("卫生") || s.contains("社会") || s.contains("居民") -> ExpertFamily.LIFE_HEALTH
                s.contains("教育") -> ExpertFamily.LEARNING_CAREER
                s.contains("金融") || s.contains("租赁") || s.contains("商务") || s.contains("房地产") -> ExpertFamily.BUSINESS_FINANCE_LEGAL
                s.contains("信息传输") || s.contains("软件") || s.contains("互联网") -> ExpertFamily.DATA_SEARCH_AI
                s.contains("文化") || s.contains("娱乐") || s.contains("设计") || s.contains("广告") -> ExpertFamily.DESIGN_CONTENT
                s.contains("批发") || s.contains("零售") || s.contains("住宿") || s.contains("餐饮") -> ExpertFamily.MARKETING_ECOMMERCE
                s.contains("制造") || s.contains("建筑") || s.contains("电力") || s.contains("采矿") || s.contains("交通") -> ExpertFamily.INDUSTRIAL_HARDWARE
                else -> ExpertFamily.BACKEND_OPS
            }
        }

        fun familyOfText(text: String): ExpertFamily {
            val t = text.lowercase(Locale.ROOT)
            fun has(vararg w: String) = w.any { t.contains(it) }
            return when {
                has("医疗", "医生", "护士", "护理", "健康", "营养", "睡眠", "心理", "康复") -> ExpertFamily.LIFE_HEALTH
                has("法律", "律师", "合规", "隐私", "安全", "风控", "网络安全") -> ExpertFamily.SECURITY_PRIVACY
                has("财务", "会计", "税", "金融", "审计", "投资", "成本", "预算") -> ExpertFamily.BUSINESS_FINANCE_LEGAL
                has("设计", "ui", "ux", "文案", "写作", "视频", "剪辑", "海报", "翻译") -> ExpertFamily.DESIGN_CONTENT
                has("营销", "运营", "电商", "客服", "销售", "新媒体", "直播", "推广") -> ExpertFamily.MARKETING_ECOMMERCE
                has("教育", "教师", "培训", "学习", "考试", "简历", "面试", "职业规划") -> ExpertFamily.LEARNING_CAREER
                has("android", "kotlin", "java", "gradle", "ndk", "ios", "鸿蒙", "客户端", "测试", "qa", "构建") -> ExpertFamily.ANDROID_ENGINEERING
                has("后端", "运维", "数据库", "服务器", "devops", "ci/cd", "docker", "k8s", "网络") -> ExpertFamily.BACKEND_OPS
                has("数据", "算法", "ai", "机器学习", "大模型", "sql", "检索", "分析") -> ExpertFamily.DATA_SEARCH_AI
                has("办公", "excel", "word", "ppt", "文档", "表格", "纪要", "行政", "助理") -> ExpertFamily.OFFICE_PRODUCTIVITY
                has("嵌入式", "硬件", "物联网", "iot", "机器人", "fpga", "plc", "机械", "电子", "制造", "工业") -> ExpertFamily.INDUSTRIAL_HARDWARE
                else -> ExpertFamily.OFFICE_PRODUCTIVITY
            }
        }
    }
}
