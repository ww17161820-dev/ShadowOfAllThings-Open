package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.spatial.Spatial3DMood
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowText

/**
 * 兼容别名：五页结构清单已统一使用 MinimalStructureCard 的通用极简命名。
 * 本文件不再包含呈现实现，只保留历史符号与参数签名，供既有引用与历史单测继续工作。
 */
@Composable
fun Spatial3DCard(
    mode: Spatial3DMode,
    title: String,
    hint: String,
    modifier: Modifier = Modifier,
    height: Dp = 196.dp,
    mood: Spatial3DMood = Spatial3DMood.IDLE,
    altMode: Spatial3DMode? = null,
    altLabel: String = "",
    labels: List<String> = emptyList(),
    links: List<Pair<Int, Int>> = emptyList(),
    onNodeTap: ((Int) -> Unit)? = null
) {
    MinimalStructureCard(
        mode = mode,
        title = title,
        hint = hint,
        modifier = modifier,
        height = height,
        mood = mood,
        altMode = altMode,
        altLabel = altLabel,
        labels = labels,
        links = links,
        onNodeTap = onNodeTap
    )
}
