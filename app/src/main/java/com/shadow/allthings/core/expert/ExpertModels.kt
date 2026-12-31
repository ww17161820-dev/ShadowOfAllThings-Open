package com.shadow.allthings.core.expert

import java.util.Locale

/**
 * 《万物之影》万物专家中心 · 数据模型（v5.4.0-universal，全部原创实现）。
 *
 * 口径（对外统一）：
 *  - 万物专家目录 = 虚拟专家画像 / 专家视角 / 专家能力条目；
 *  - 118 学科 + 97 行业 + 14,640 职业 + 9,581 技能 + 35 能力卡 + 89 工具 = 24,560 个画像；
 *  - 其中 124 个功能专家绑定真实注册表（35 能力卡 + 89 工具），11 个专家团席位用于会诊自检；
 *  - 其余是知识 / 职业 / 技能画像，只用于检索、解释、学习和路由，不冒充真人专家。
 *
 * 本文件不包含任何第三方专家名称、头像、图标、提示词或专有文案。
 */

/** 12 大能力族：只使用通用岗位/领域分类名。 */
enum class ExpertFamily(val label: String) {
    PRODUCT_DELIVERY("产品与项目交付"),
    DESIGN_CONTENT("UI/UX 与内容创作"),
    ANDROID_ENGINEERING("Android 与端侧工程"),
    BACKEND_OPS("后端、云与运维"),
    DATA_SEARCH_AI("数据、搜索与 AI"),
    OFFICE_PRODUCTIVITY("办公效率"),
    MARKETING_ECOMMERCE("营销、电商与客服"),
    BUSINESS_FINANCE_LEGAL("商业、财务与法务"),
    LIFE_HEALTH("生活与健康"),
    LEARNING_CAREER("学习与职业"),
    INDUSTRIAL_HARDWARE("工业、硬件与特殊 IT"),
    SECURITY_PRIVACY("安全、隐私与高风险动作");

    companion object {
        fun from(raw: String?): ExpertFamily? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) || it.label == raw?.trim() }
    }
}

/** 画像来源资产：每一张卡片都必须能说清自己从哪来。 */
enum class ExpertSourceKind(val label: String) {
    DISCIPLINE("学科"),
    INDUSTRY("行业"),
    CAREER("职业"),
    SKILL("技能"),
    CAPABILITY("能力卡"),
    TOOL("工具"),
    SPECIALIST("专家中心")
}

/** 质量等级：骨架和旧版明显降权，不伪装成资深专家级内容。 */
enum class ExpertQuality(val label: String, val weight: Double) {
    CURATED("精编", 1.00),
    STANDARD("标准", 0.75),
    OPEN_SOURCE("开源", 0.60),
    SKELETON("骨架", 0.35),
    LEGACY("旧版", 0.25);

    companion object {
        fun from(raw: String?): ExpertQuality = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "精编", "curated" -> CURATED
            "开源", "open_source", "opensource" -> OPEN_SOURCE
            "骨架", "skeleton" -> SKELETON
            "旧版", "旧", "legacy" -> LEGACY
            else -> STANDARD
        }
    }
}

/** 执行型专家：能走白名单调用真实工具/能力自检；顾问型专家：只给方法论、清单和建议。 */
enum class ExpertKind(val label: String) {
    EXECUTOR("执行型"),
    ADVISOR("顾问型")
}

enum class ExpertRisk(val label: String) {
    LOW("低"),
    MEDIUM("中"),
    HIGH("高");

    companion object {
        fun from(raw: String?): ExpertRisk = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LOW
    }
}

/** 专家输出必须区分证据类型，避免把建议说成事实。 */
enum class ExpertEvidence(val label: String) {
    EXECUTED_FACT("已执行事实"),
    LOCAL_KB("本地知识库依据"),
    MODEL_ADVICE("模型建议"),
    UNVERIFIED("未验证内容"),
    NEEDS_CONFIRM("需要用户确认")
}

enum class ExpertStepStatus(val label: String) {
    DONE("已完成"),
    ADVISORY("仅顾问建议"),
    NEEDS_CONFIRM("待你确认"),
    BLOCKED("已拦截"),
    UNVERIFIED("未验证")
}

const val EXPERT_DEFAULT_DISCLAIMER =
    "本专家为《万物之影》内置虚拟角色实例，由本机规则与检索生成，非真人专家，不代表任何机构或品牌；" +
        "医疗、心理、法律、税务、投资等事项只做科普、风险清单与求助转介，不构成专业意见。"

const val EXPERT_TEAM_DISCLAIMER =
    "专家团由本机规则串行编排（本地无真并行，不伪造多位专家同时思考）；每位专家的输出都区分已执行事实、" +
        "本地知识库依据、模型建议、未验证内容与需确认动作；所有外部动作停在待确认，不会自行执行。"

/**
 * 一张专家卡片（同时也是「虚拟专家画像 / 专家能力条目」）。
 *
 * 所有字段都能在卡片详情里展示：来源资产、原始 id、质量等级、能力边界、是否可执行、是否仅顾问、是否离线。
 */
data class ExpertEntry(
    val id: String,
    val name: String,
    val family: ExpertFamily,
    val sourceKind: ExpertSourceKind,
    val sourceAsset: String,
    val rawId: String,
    val tags: List<String>,
    val iconKey: String,
    val persona: String,
    val methodology: List<String>,
    val sampleQuestions: List<String>,
    val allowedToolIds: List<Int>,
    val allowedCapabilityIds: List<String>,
    val knowledgeScope: List<String>,
    val pageRoute: String?,
    val advisoryOnly: Boolean,
    val offline: Boolean,
    val risk: ExpertRisk,
    val quality: ExpertQuality,
    val boundary: String,
    val disclaimer: String = EXPERT_DEFAULT_DISCLAIMER,
    val version: String = "1.0",
    val custom: Boolean = false
) {
    val kind: ExpertKind get() = if (advisoryOnly) ExpertKind.ADVISOR else ExpertKind.EXECUTOR
    val kindLabel: String get() = kind.label
    val onlineCapable: Boolean get() = !offline
    val executable: Boolean
        get() = !advisoryOnly && (allowedToolIds.isNotEmpty() || allowedCapabilityIds.isNotEmpty())

    /** 卡片摘要（UI 与测试共用，不依赖 Android 资源）。 */
    fun cardSummary(): String = buildString {
        append(name).append(" · ").append(family.label).append(" · ").append(sourceKind.label).append("画像")
        append("｜质量：").append(quality.label)
        append("｜").append(kindLabel)
        append(if (executable) "（可调用本地白名单工具/自检）" else "（仅顾问建议）")
        append("｜").append(if (offline) "离线可用" else "需联网")
        append("｜风险：").append(risk.label)
    }
}

/** 外部资产（学科/行业/职业/技能）转换为画像时的轻量种子，不携带第三方身份。 */
data class ExpertSeed(
    val id: String,
    val rawId: String,
    val name: String,
    val family: ExpertFamily,
    val sourceKind: ExpertSourceKind,
    val sourceAsset: String,
    val tags: List<String> = emptyList(),
    val summary: String = "",
    val quality: ExpertQuality = ExpertQuality.STANDARD,
    val boundary: String = "",
    val risk: ExpertRisk = ExpertRisk.LOW,
    val advisoryOnly: Boolean = true,
    val offline: Boolean = true
) {
    fun toEntry(): ExpertEntry = ExpertEntry(
        id = id,
        name = name,
        family = family,
        sourceKind = sourceKind,
        sourceAsset = sourceAsset,
        rawId = rawId,
        tags = (tags + summary.take(48)).filter { it.isNotBlank() }.distinct().take(16),
        iconKey = sourceKind.name.lowercase(Locale.ROOT),
        persona = "以「$name」的$sourceKind.label 画像视角做检索、解释与学习辅助；只依据本机资产，不冒充真人从业者。",
        methodology = listOf(
            "先定位来源资产（$sourceAsset）与质量等级（${quality.label}）",
            "再按关键词命中的条目给出摘要与边界，不编造未收录内容",
            "涉及持证、医疗、法律、税务、投资等事项只做科普与转介"
        ),
        sampleQuestions = listOf("介绍一下$name", "$name 相关的要点和边界"),
        allowedToolIds = emptyList(),
        allowedCapabilityIds = emptyList(),
        knowledgeScope = listOf(sourceKind.label + "画像", sourceAsset),
        pageRoute = "expert:detail:$id",
        advisoryOnly = advisoryOnly,
        offline = offline,
        risk = risk,
        quality = quality,
        boundary = boundary.ifBlank {
            "该条目为${sourceKind.label}画像（${quality.label}），只用于检索、解释、学习与路由；" +
                "不代表真人专家，不替代持证专业人士。"
        }
    )
}

/** 专家团：团长 + 固定成员，全部来自专家目录。 */
data class ExpertTeam(
    val id: String,
    val name: String,
    val leadId: String,
    val memberIds: List<String>,
    val description: String,
    val sampleQuestions: List<String>,
    val disclaimer: String = EXPERT_TEAM_DISCLAIMER,
    val version: String = "1.0"
)

data class ExpertTeamStep(
    val index: Int,
    val expertId: String,
    val expertName: String,
    val title: String,
    /** 本地只有串行执行，文案明确写「串行」，不伪造并行。 */
    val mode: String = "串行",
    val toolIds: List<Int> = emptyList(),
    val capabilityIds: List<String> = emptyList(),
    val status: ExpertStepStatus,
    val evidence: List<ExpertEvidence>,
    val output: String,
    val requiresConfirm: Boolean = false
)

data class ExpertTeamRun(
    val teamId: String,
    val teamName: String,
    val goal: String,
    val steps: List<ExpertTeamStep>,
    val report: String,
    val remainingRisks: List<String>,
    val elapsedMs: Long
)

data class ExpertCatalogStats(
    val disciplines: Int,
    val industries: Int,
    val careers: Int,
    val skills: Int,
    val capabilities: Int,
    val tools: Int,
    val p0: Int,
    val teams: Int,
    val functionalBound: Int,
    val totalProfiles: Int,
    val curatedCount: Int,
    val advisorCount: Int,
    val executorCount: Int,
    val qualityCounts: Map<ExpertQuality, Int>
) {
    /** 供统计页原样展示，避免口头数字和代码口径漂移。 */
    fun sourceLine(): String =
        "来源：$disciplines 学科 + $industries 行业 + $careers 职业 + $skills 技能 + " +
            "$capabilities 能力卡 + $tools 工具 = ${String.format(Locale.US, "%,d", totalProfiles)} 个画像；" +
            "其中 $functionalBound 个功能专家绑定真实注册表，另有 $p0 位专家中心 P0 专家（不计入画像总数）。"
}
