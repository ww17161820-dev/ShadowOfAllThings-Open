package com.shadow.allthings.ui.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 兼容别名：呈现层已统一使用 MinimalPageShell / MinimalFlatCard 的通用极简命名。
 * 本文件不再包含任何呈现实现，只保留历史符号，供既有引用与历史单测继续工作。
 */
@Composable
fun HudCockpit(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    MinimalPageShell(modifier = modifier, content = content)
}

@Composable
fun HudGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    MinimalFlatCard(modifier = modifier, content = content)
}
