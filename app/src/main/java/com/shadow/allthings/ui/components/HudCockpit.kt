package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.shadow.allthings.ui.theme.ShadowHairline
import com.shadow.allthings.ui.theme.ShadowSurface

/**
 * 5.5.0 五页共用的通用极简外壳（保留历史函数名以兼容所有引用）。
 *
 * 纯白平面 + 发丝线，无斜切装甲、无霓虹流光、无扫描线、无四角锁定括号、无 3D 层次，
 * 与全世界通用的开源页面模板一致；页面语义由 MinimalPageFrame 各自表达。
 */
@Composable
fun HudCockpit(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(ShadowSurface)
            .border(1.dp, ShadowHairline, shape),
        content = content
    )
}

/** 页内标准极简卡片：白底 + 发丝线，五页视觉密度统一。 */
@Composable
fun HudGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    HudCockpit(modifier = modifier, content = content)
}
