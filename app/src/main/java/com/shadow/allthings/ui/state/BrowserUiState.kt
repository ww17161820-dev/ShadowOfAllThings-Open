package com.shadow.allthings.ui.state

import com.shadow.allthings.core.GlobalUiStateHub

/**
 * 批次 E：Browser（内置浏览器）单一不可变 UiState。
 *
 * 浏览器页的 WebView / 标签页 / 地址栏属于视图层瞬时状态，留在 Compose 本地；
 * 来自全局的授权、任务、全库口径与网络状态统一汇总到这里，页面只读它。
 */
data class BrowserUiState(
    val hub: GlobalUiStateHub.State = GlobalUiStateHub.current,
    val networkOnline: Boolean = true
) {
    val a11yGranted: Boolean get() = hub.a11yGranted
    val taskBusy: Boolean get() = hub.task.busy
    val taskLabel: String get() = hub.task.label
    val knowledgeTotal: Int get() = hub.knowledgeTotal
}
