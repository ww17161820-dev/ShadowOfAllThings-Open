package com.shadow.allthings.data

/**
 * 七大知识库。一级分类严格锁定为 OECD 六大领域，不允许新增；
 * 所有细分靠 [subTags]（见 OecdTaxonomy）与 [KnowledgeStage]（四阶）表达。
 * 顺序即界面与检索优先级。
 */
enum class KnowledgeLibrary(
    val key: String,
    val label: String,
    val subtitle: String,
    /** OECD 一级领域归属（仅用于展示与验收核对，不产生新分类）。 */
    val oecd: String,
    /** 医疗 / 法律等条目强制权威溯源：未通过校验不得标可信。 */
    val authorityRequired: Boolean
) {
    TROUBLESHOOTING(
        "troubleshooting", "排障体系",
        "工程与技术 + 实践应用 · 六段式排障闭环",
        "工程与技术 + 实践应用", false
    ),
    GAME(
        "game", "游戏策略",
        "游戏机制 · 应用策略 · 现实事务推演",
        "应用实践", false
    ),
    REALITY(
        "reality", "生活法规",
        "社会科学 + 医药科学 · 法律/办事/经济/心理/临床",
        "社会科学 + 医药科学", true
    ),
    ENCYCLOPEDIA(
        "encyclopedia", "科学人文",
        "自然科学 + 农林科学 + 人文通识 · 从零到博士",
        "自然科学 + 农林科学 + 人文", false
    ),
    PROGRAMMING(
        "programming", "编程架构",
        "多语言编程 · 框架架构 · 自动化脚本",
        "工程与技术", false
    ),
    SECURITY(
        "security", "网络安全",
        "安全原理 · 五客攻防 · 合规审计",
        "工程与技术", false
    ),
    // 第七大一级分类：全人类全行业工作经验与实战 SOP（Tier 1~4 同四阶）
    WORK(
        "work", "工作经验",
        "全行业实战 SOP · 交付物模板 · 踩坑风控",
        "工程与技术 + 社会科学 + 实践应用", false
    );

    companion object {
        fun from(key: String): KnowledgeLibrary =
            entries.firstOrNull { it.key == key } ?: PROGRAMMING
    }
}

/** 四阶：从零基础到博士。其他库复用同一字段标注难度层级（= tier 1~4）。 */
enum class KnowledgeStage(val index: Int, val label: String) {
    L1(1, "第一阶 · 零基础入门"),
    L2(2, "第二阶 · 本科实战进阶"),
    L3(3, "第三阶 · 硕士架构专精"),
    L4(4, "第四阶 · 博士前沿疑难");

    companion object {
        fun of(index: Int): KnowledgeStage = entries.firstOrNull { it.index == index } ?: L1
    }
}

/** 三层真实证据分级：不把“权威格式校验”冒充“已验证”，也不把未验证内容藏起来。 */
enum class EvidenceLevel(val label: String) {
    VERIFIED("已验证"),
    AUTHORITY_CHECKED("权威校验·待验证"),
    UNVERIFIED("待验证");

    companion object {
        fun of(verified: Boolean, authorityChecked: Boolean): EvidenceLevel = when {
            verified -> VERIFIED
            authorityChecked -> AUTHORITY_CHECKED
            else -> UNVERIFIED
        }
    }
}

data class KnowledgeEntry(
    val id: Long,
    val library: KnowledgeLibrary,
    val title: String,
    val stage: KnowledgeStage,
    val tags: List<String>,
    val content: String,
    val score: Double = 0.0,
    /** OECD sub_tags：一级分类之下的细分标签。 */
    val subTags: List<String> = emptyList(),
    /** 采集来源（URL / assets 路径）；空表示无溯源。 */
    val source: String = "",
    /** 是否经过蒸馏闭环校验（可信知识）。 */
    val verified: Boolean = false,
    /** 医疗 / 法律类条目是否通过权威源校验。 */
    val authorityChecked: Boolean = false
) {
    /** 四阶层级（= stage.index），便于外部以 tier 语义读取。 */
    val tier: Int get() = stage.index

    /**
     * 可信判定（2.1.1 P0-4 硬校验）：
     *  · 高敏权威子标签：必须 verified && authority_checked 且 source 属于官方机构/严格点边界官方域名；
     *    COIG-CQIA 等通用网文语料即使被打过 authority_checked 标记也一律不可信；
     *  · 普通条目：verified 且来源不是通用网文语料即可。
     */
    val trusted: Boolean
        get() = if (OecdTaxonomy.needsAuthority(library, subTags)) {
            verified && authorityChecked && AuthorityPolicy.isOfficialSource(source)
        } else {
            verified && !AuthorityPolicy.isNonAuthoritativeCorpus(source)
        }

    /** 是否仍待权威溯源（用于界面如实标注；非权威语料的高敏条目恒为 true）。 */
    val pendingAuthority: Boolean
        get() = OecdTaxonomy.needsAuthority(library, subTags) &&
            (!authorityChecked || !AuthorityPolicy.isOfficialSource(source))

    /** 三层证据等级：verified / authority_checked / unverified，绝不混称。 */
    val evidenceLevel: EvidenceLevel
        get() = EvidenceLevel.of(verified, authorityChecked)
    val evidenceLabel: String get() = evidenceLevel.label

    private val boundaryText: String
        get() = (listOf(title, library.label) + tags + subTags + source).joinToString(" ")

    /** 医疗/法律/金融自动专业边界提示，避免通识条目被当作执业意见。 */
    val professionalBoundaryDomains: List<String>
        get() = buildList {
            val t = boundaryText
            if (listOf("医疗", "临床", "诊疗", "用药", "药物", "疾病", "护理", "医学", "急救", "疫苗", "医院", "医师", "药师", "健康")
                    .any { t.contains(it) }) add("医疗健康")
            if (listOf("法律", "法规", "法条", "合同", "劳动", "诉讼", "民法典", "刑法", "赔偿", "权利", "义务", "专利", "商标", "著作权", "合规")
                    .any { t.contains(it) }) add("法律合规")
            if (listOf("金融", "银行", "证券", "保险", "投资", "理财", "基金", "贷款", "会计", "财务", "税务", "审计", "估值")
                    .any { t.contains(it) }) add("经济金融")
        }
    val requiresProfessionalBoundary: Boolean get() = professionalBoundaryDomains.isNotEmpty()
    val professionalBoundaryNote: String
        get() = professionalBoundaryDomains.joinToString(" ") { d ->
            when (d) {
                "医疗健康" -> "医疗健康内容仅作通识学习参考，不构成诊疗建议；具体诊断用药请咨询执业医师/药师。"
                "法律合规" -> "法律内容仅作通识参考，不构成法律意见；具体案件请咨询执业律师并以现行法律法规为准。"
                else -> "经济金融内容仅作学习参考，不构成投资建议；市场有风险，决策请咨询持牌专业人士。"
            }
        }
}

data class SkillCard(
    val id: Long,
    val name: String,
    val goal: String,
    val keywords: List<String>,
    val steps: String,
    val successCount: Int,
    val failCount: Int,
    val avgMs: Long,
    val createdAt: Long,
    val lastUsed: Long
) {
    val reliability: Int
        get() {
            val total = successCount + failCount
            return if (total == 0) 0 else (successCount * 100 / total)
        }
}

data class MistakeEntry(
    val id: Long,
    val goal: String,
    val reason: String,
    val steps: String,
    val hits: Int,
    val createdAt: Long
)

data class ToolEntry(
    val id: Long,
    val name: String,
    val runtime: String,
    val code: String,
    val description: String,
    val runs: Int,
    val createdAt: Long
)

data class TaskEntry(
    val id: Long,
    val kind: String,
    val payload: String,
    val status: String,
    val networkRequired: Boolean,
    val earliestAt: Long,
    val createdAt: Long,
    val result: String
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_DONE = "DONE"
        const val STATUS_FAILED = "FAILED"
    }
}

data class WorkflowEntry(
    val id: Long,
    val name: String,
    val trigger: String,
    val steps: String,
    val enabled: Boolean,
    val lastRun: Long
)

data class ChatMessage(
    val id: Long,
    val role: String,
    val content: String,
    val ts: Long,
    val pending: Boolean = false
) {
    companion object {
        const val ROLE_USER = "user"
        const val ROLE_SHADOW = "shadow"
        const val ROLE_SYSTEM = "system"
    }
}

data class DeviceEntry(
    val id: Long,
    val name: String,
    val address: String,
    val kind: String,
    val state: String,
    val lastSeen: Long
)

data class AuditEntry(
    val id: Long,
    val category: String,
    val action: String,
    val detail: String,
    val ts: Long
)

/** 单步自动化动作，可序列化为 JSON 后进技能卡与工作流。 */
enum class ActionType {
    TAP_TEXT,
    TAP_ID,
    TAP_DESC,
    TAP_POINT,
    SWIPE,
    SCROLL_FORWARD,
    BACK,
    HOME,
    OPEN_APP,
    /** 打开网址：用系统浏览器/对应 App 打开链接（技能库锻造出的真实可执行卡）。 */
    OPEN_URL,
    INPUT_TEXT,
    WAIT,
    SCREENSHOT_CHECK,
    /** 截图 + 本地 OCR，按画面文字坐标点击（无障碍读不到节点的自绘/游戏界面）。 */
    TAP_VISION_TEXT,
    /** 截图 + OpenCV 模板匹配，按图标/按钮图片坐标点击。 */
    TAP_TEMPLATE,
    /** 截图 + 本地 OCR，读取当前画面文字（可用于条件判断与内容提取）。 */
    VISION_READ,
    SCRIPT,
    CHAT,
    HTTP,
    NOTIFY
}

data class ActionStep(
    val type: ActionType,
    val target: String = "",
    val value: String = "",
    val x: Int = 0,
    val y: Int = 0,
    val durationMs: Long = 0,
    val expect: String = ""
)

data class ActionResult(
    val ok: Boolean,
    val detail: String,
    val elapsedMs: Long = 0,
    /** 操作前后屏幕指纹是否一致（用于判断动作是否真的生效）。 */
    val verified: Boolean = false,
    val fingerprintBefore: String = "",
    val fingerprintAfter: String = ""
)
