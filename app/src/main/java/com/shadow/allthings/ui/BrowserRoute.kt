package com.shadow.allthings.ui

import androidx.compose.runtime.Composable
import com.shadow.feature.browser.BrowserScreen
import com.shadow.allthings.ui.components.CrossPageStatusStrip

/**
 * 批次 F4：app 侧路由壳。
 * 把注入的单一 UiState、动作实现（ViewModel 实现 BrowserActions）与跨页唯一状态条
 * 接到 :feature:browser，页面模块本身不反向依赖 app。
 */
@Composable
fun BrowserRoute(vm: ShadowViewModel) {
    BrowserScreen(
        state = vm.browserUiState,
        actions = vm,
        statusStrip = { CrossPageStatusStrip(vm, "browser") }
    )
}
