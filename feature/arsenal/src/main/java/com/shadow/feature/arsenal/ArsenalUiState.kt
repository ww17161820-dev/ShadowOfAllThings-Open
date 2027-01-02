package com.shadow.feature.arsenal

import android.graphics.Bitmap

/**
 * 批次 F4：Arsenal（军械库）投影模型。
 *
 * 军械库页面横跨 12 个页签，原始数据来自 app 侧的技能卡 / 工具 / 工作流 / 视觉 / 全网库 /
 * 五客 / 职业卡 / 行业卡等引擎；这些引擎与持久化实现仍留在 app 层。
 * 为了让页面模块不反向依赖 app，这里只保留页面渲染所需的只读投影：
 * 由 app 侧 ViewModel 在 `arsenalUiState` 里投影生成，交互再经 [ArsenalActions] 回填。
 */

/** 技能卡投影（自建技能）。 */
data class SkillCardUi(
    val id: Long,
    val name: String,
    val goal: String,
    val keywords: List<String>,
    val steps: String,
    val successCount: Int,
    val avgMs: Long,
    val reliability: Int
)

/** 错题本条目投影。 */
data class MistakeUi(
    val id: Long,
    val goal: String,
    val reason: String,
    val hits: Int,
    val createdAt: Long
)

/** 沙箱常用工具投影。 */
data class ToolUi(
    val id: Long,
    val name: String,
    val runtime: String,
    val description: String,
    val runs: Int
)

/** 定时工作流投影（触发条件已由 app 侧解析为可读摘要）。 */
data class WorkflowUi(
    val id: Long,
    val name: String,
    val enabled: Boolean,
    val triggerSummary: String,
    val steps: String,
    val lastRun: Long
)

/** 审计记录投影。 */
data class AuditUi(
    val id: Long,
    val category: String,
    val action: String,
    val detail: String,
    val ts: Long
)

/** 行业卡投影（GB/T 4754 大类逐类手写）。 */
data class IndustryCardUi(
    val code: String,
    val section: String,
    val name: String,
    val title: String,
    val goal: String,
    val sop: List<String>,
    val metrics: List<String>,
    val deliverables: List<String>,
    val keywords: List<String>,
    val discipline: String,
    val careerIndustry: String
)

/** 全网技能库条目投影（列表与详情共用）。 */
data class DexCardUi(
    val id: Long,
    val name: String,
    val cat: String,
    val sourceLabel: String,
    val desc: String,
    val blocked: Boolean,
    val warned: Boolean,
    val hits: List<String>,
    val body: String,
    val url: String
)

/** 全网技能库统计投影。 */
data class DexStatsUi(
    val total: Int = 0,
    val domains: Int = 0,
    val blocked: Int = 0,
    val fts5: Boolean = false
)

/** 职业卡投影。 */
data class CareerCardUi(
    val id: Long,
    val kind: String,
    val name: String,
    val industry: String,
    val position: String,
    val goal: String,
    val keywords: List<String>,
    val sop: String
)

/** 影子工具总线（89 项）条目投影。 */
data class ShadowToolUi(
    val id: Int,
    val name: String,
    val domain: String,
    val kindLabel: String,
    val hint: String,
    val needsPrivilege: Boolean
)

/** 特权通道状态投影。 */
data class PrivilegeUi(
    val modeLabel: String = "未启用",
    val enabled: Boolean = false,
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
    val rootAvailable: Boolean = false,
    val note: String = ""
)

/** 图标模板投影。 */
data class TemplateUi(val name: String)

/** 模板匹配命中投影。 */
data class TemplateHitUi(
    val centerX: Int,
    val centerY: Int,
    val score: Double
)

/** OCR 文字块投影。 */
data class VisionBlockUi(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/** 当前屏幕 OCR 结果投影。 */
data class VisionFrameUi(
    val width: Int,
    val height: Int,
    val blocks: List<VisionBlockUi>,
    val packageName: String = ""
)

/** 五客身份选项投影。 */
data class HatKindUi(
    val key: String,
    val label: String,
    val risk: String
)

/** 五客能力目录条目投影。 */
data class HatCapUi(
    val kindLabel: String,
    val kindRisk: String,
    val actions: List<String>,
    val scopeRule: String,
    val banned: String
)

/** 五客执行与独立校验记录投影（status 取 HatStatus 枚举名）。 */
data class HatOutcomeUi(
    val status: String,
    val detail: String,
    val evidence: String,
    val trail: List<String>
)

/** 全局唯一状态源中与军械库相关的口径投影。 */
data class ArsenalHubUi(
    val presetSkills: Int = 0,
    val careerCount: Int = 0
)

/**
 * 军械库单一不可变 UiState（随页面迁入 :feature:arsenal）。
 *
 * 12 个页签（技能/错题/工具/工作流/挂机/视觉/全网库/工具箱/审计/五客/职业卡/行业卡）
 * 的读取状态全部汇总在这里；输入与切换走 [ArsenalActions]（事件上行）。
 */
data class ArsenalUiState(
    val arsenalTab: Int = 0,
    val skills: List<SkillCardUi> = emptyList(),
    val mistakes: List<MistakeUi> = emptyList(),
    val tools: List<ToolUi> = emptyList(),
    val workflows: List<WorkflowUi> = emptyList(),
    val audits: List<AuditUi> = emptyList(),
    val industryAuditResult: String = "",
    val industryAuditRunning: Boolean = false,
    val industryCards: List<IndustryCardUi> = emptyList(),
    val industryCardReceipt: String = "",
    val industryCardRunning: Boolean = false,
    val industryCardAuditResult: String = "",
    val industryCardAuditRunning: Boolean = false,
    val recordingDemo: Boolean = false,
    val recordedSteps: Int = 0,
    val toolResults: Map<Long, String> = emptyMap(),
    val toolArg: String = "",
    val toolOutput: String = "",
    val shadowTools: List<ShadowToolUi> = emptyList(),
    val privilege: PrivilegeUi = PrivilegeUi(),
    val dexQuery: String = "",
    val dexResults: List<DexCardUi> = emptyList(),
    val dexDomains: List<Pair<String, Int>> = emptyList(),
    val dexDomain: String? = null,
    val dexProgress: Float = 0f,
    val dexMs: Long = 0L,
    val dexDetail: DexCardUi? = null,
    val dexStats: DexStatsUi = DexStatsUi(),
    val careerQuery: String = "",
    val careerResults: List<CareerCardUi> = emptyList(),
    val careerKind: String? = null,
    val careerKinds: List<Pair<String, Int>> = emptyList(),
    val careerIndustries: List<Pair<String, Int>> = emptyList(),
    val careerSuggestion: String = "",
    val careerMs: Long = 0L,
    val careerBusy: Boolean = false,
    val hatKinds: List<HatKindUi> = emptyList(),
    val hatCatalog: List<HatCapUi> = emptyList(),
    val hatKindKey: String = "white",
    val hatTarget: String = "",
    val hatAction: String = "",
    val hatScopeNote: String = "",
    val hatMinutesText: String = "30",
    val hatDrill: Boolean = false,
    val hatConsent: Boolean = true,
    val hatOutcomes: List<HatOutcomeUi> = emptyList(),
    val hatBusy: Boolean = false,
    val hatGateHint: String = "闸门：填写目标与授权范围后可执行",
    val gameMaxRounds: Int = 80,
    val gamePlanText: String = "",
    val gameGoalScene: String = "",
    val gameRunning: Boolean = false,
    val gameScene: String = "未识别",
    val gameRound: Int = 0,
    val gameLog: List<String> = emptyList(),
    val visionReady: Boolean = false,
    val visionBusy: Boolean = false,
    val visionError: String? = null,
    val visionBitmap: Bitmap? = null,
    val visionFrame: VisionFrameUi? = null,
    val visionQuery: String = "",
    val templates: List<TemplateUi> = emptyList(),
    val templateHits: List<TemplateHitUi> = emptyList(),
    val templateStatus: String = "",
    val templateMatchName: String = "",
    val scriptTemplateNames: List<String> = emptyList(),
    val hub: ArsenalHubUi = ArsenalHubUi()
) {
    /** 全网技能库是否已就绪。 */
    val dexReady: Boolean get() = dexStats.total > 0

    /** 工具列表最后一条输出（工具页签顶部摘要用）。 */
    val lastToolResult: String? get() = toolResults.values.lastOrNull()
}
