package com.shadow.allthings.ui.state

import android.graphics.Bitmap
import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.data.AuditEntry
import com.shadow.allthings.data.CareerCard
import com.shadow.allthings.data.DexEntry
import com.shadow.allthings.data.DexStats
import com.shadow.allthings.data.IndustryCardRepository
import com.shadow.allthings.data.MistakeEntry
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.data.ToolEntry
import com.shadow.allthings.data.WorkflowEntry
import com.shadow.allthings.privilege.PrivilegeChannel
import com.shadow.allthings.security.HatKind
import com.shadow.allthings.security.HatOutcome
import com.shadow.allthings.vision.TemplateMatcher
import com.shadow.allthings.vision.TemplateStore
import com.shadow.allthings.vision.VisionFrame

/**
 * 批次 E：Arsenal（军械库）单一不可变 UiState。
 *
 * 12 个页签（技能/错题/工具/工作流/挂机/视觉/全网库/工具箱/审计/五客/职业卡/行业卡）
 * 的读取状态全部汇总在这里；输入与切换走 ViewModel 的事件方法（事件上行）。
 */
data class ArsenalUiState(
    val arsenalTab: Int = 0,
    val skills: List<SkillCard> = emptyList(),
    val mistakes: List<MistakeEntry> = emptyList(),
    val tools: List<ToolEntry> = emptyList(),
    val workflows: List<WorkflowEntry> = emptyList(),
    val audits: List<AuditEntry> = emptyList(),
    val industryAuditResult: String = "",
    val industryAuditRunning: Boolean = false,
    val industryCards: List<IndustryCardRepository.Card> = emptyList(),
    val industryCardReceipt: String = "",
    val industryCardRunning: Boolean = false,
    val industryCardAuditResult: String = "",
    val industryCardAuditRunning: Boolean = false,
    val recordingDemo: Boolean = false,
    val recordedSteps: Int = 0,
    val toolResults: Map<Long, String> = emptyMap(),
    val toolArg: String = "",
    val toolOutput: String = "",
    val shadowTools: List<ShadowTool> = ToolRegistry.tools,
    val privilege: PrivilegeChannel.Status = PrivilegeChannel.Status(),
    val dexQuery: String = "",
    val dexResults: List<DexEntry> = emptyList(),
    val dexDomains: List<Pair<String, Int>> = emptyList(),
    val dexDomain: String? = null,
    val dexProgress: Float = 0f,
    val dexMs: Long = 0L,
    val dexDetail: DexEntry? = null,
    val dexStats: DexStats = DexStats(),
    val careerQuery: String = "",
    val careerResults: List<CareerCard> = emptyList(),
    val careerKind: String? = null,
    val careerKinds: List<Pair<String, Int>> = emptyList(),
    val careerIndustries: List<Pair<String, Int>> = emptyList(),
    val careerSuggestion: String = "",
    val careerMs: Long = 0L,
    val careerBusy: Boolean = false,
    val hatKind: HatKind = HatKind.WHITE,
    val hatTarget: String = "",
    val hatAction: String = "",
    val hatScopeNote: String = "",
    val hatMinutesText: String = "30",
    val hatDrill: Boolean = false,
    val hatConsent: Boolean = true,
    val hatOutcomes: List<HatOutcome> = emptyList(),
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
    val visionFrame: VisionFrame? = null,
    val visionQuery: String = "",
    val templates: List<TemplateStore.Template> = emptyList(),
    val templateHits: List<TemplateMatcher.Hit> = emptyList(),
    val templateStatus: String = "",
    val templateMatchName: String = "",
    val hub: GlobalUiStateHub.State = GlobalUiStateHub.current
) {
    /** 全网技能库是否已就绪。 */
    val dexReady: Boolean get() = dexStats.total > 0

    /** 工具列表最后一条输出（工具页签顶部摘要用）。 */
    val lastToolResult: String? get() = toolResults.values.lastOrNull()
}
