package com.shadow.feature.knowledge

import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage

/** 学科实验室快捷入口的展示投影（id / 序号 / 名称），由 app 侧从实验室引擎注入。 */
data class QuickLab(
    val id: String,
    val index: Int,
    val name: String
)

/**
 * 批次 E / F4：Knowledge（知识库）单一不可变 UiState（随页面迁入 :feature:knowledge）。
 *
 * 页面只读这里的状态，不再散读 ViewModel 的零散 mutableStateOf；
 * 输入、选中、蒸馏等交互走 [KnowledgeActions]（事件上行）。
 * 全库口径 / 实验室开关与清单由 app 侧从全局唯一状态源派生后扁平传入，
 * feature 模块不反向依赖 app。
 */
data class KnowledgeUiState(
    val library: KnowledgeLibrary = KnowledgeLibrary.TROUBLESHOOTING,
    val stage: KnowledgeStage? = null,
    val subTag: String? = null,
    val query: String = "",
    val results: List<KnowledgeEntry> = emptyList(),
    val selectedEntry: KnowledgeEntry? = null,
    val loading: Boolean = false,
    val note: String = "",
    val trusted: Int = 0,
    val tiers: Map<Int, Int> = emptyMap(),
    val distillTopic: String = "",
    val distillBusy: Boolean = false,
    val distillLines: List<String> = emptyList(),
    val distillOpen: Boolean = false,
    // 批次 F4：跨页共享口径（由 app 侧从全局唯一状态源派生）
    val hubLoading: Boolean = false,
    val hubError: String = "",
    val sevenLibraryCount: Int = 0,
    val encyclopediaCount: Int = 0,
    val knowledgeTotal: Int = 0,
    // 批次 F4：学科实验室总闸与快捷入口（app 侧从实验室引擎投影）
    val labEnabled: Boolean = false,
    val labs: List<QuickLab> = emptyList()
) {
    val hasResults: Boolean get() = results.isNotEmpty()
    val isReadingHub: Boolean get() = hubLoading
    val hubFailed: Boolean get() = hubError.isNotBlank()
}
