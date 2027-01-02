package com.shadow.feature.browser

/**
 * 批次 F4：浏览器页单一不可变 UiState（随页面迁入 :feature:browser）。
 *
 * 授权 / 任务 / 全库计数 / 网络由 app 侧从全局唯一状态源派生后传入，
 * feature 模块不反向依赖 app；WebView / 标签页等视图瞬时状态仍留在 Compose 本地。
 */
data class BrowserUiState(
    val a11yGranted: Boolean = false,
    val taskBusy: Boolean = false,
    val taskLabel: String = "",
    val knowledgeTotal: Int = 0,
    val networkOnline: Boolean = true
)
