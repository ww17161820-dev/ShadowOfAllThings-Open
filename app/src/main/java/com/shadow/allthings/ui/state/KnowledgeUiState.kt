package com.shadow.allthings.ui.state

import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage

/**
 * 批次 E：Knowledge（知识库）单一不可变 UiState。
 *
 * 页面只读这里的状态，不再散读 ViewModel 的零散 mutableStateOf；
 * 输入、选中、蒸馏等交互走 ViewModel 的事件方法（事件上行）。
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
    val hub: GlobalUiStateHub.State = GlobalUiStateHub.current
) {
    val hasResults: Boolean get() = results.isNotEmpty()
    val isReadingHub: Boolean get() = hub.phase == GlobalUiStateHub.Phase.LOADING || hub.phase == GlobalUiStateHub.Phase.SYNCING
    val hubFailed: Boolean get() = hub.phase == GlobalUiStateHub.Phase.ERROR
}
