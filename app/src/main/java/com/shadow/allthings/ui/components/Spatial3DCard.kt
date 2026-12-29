package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.spatial.Spatial3DMood
import com.shadow.allthings.spatial.Spatial3DView
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowViolet

/**
 * 第 35 卡在五大中枢里复用的 Compose 容器：
 * 标题 + 可选「一键切换视图」+ OpenGL ES 3.0 实时 3D 视口 + 操作提示。
 *
 * altMode 用于意识页「战甲 ↔ 3D 立体思维状态图」这类一键切换场景。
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
    var current by remember(mode) { mutableStateOf(mode) }
    val holder = remember { mutableStateOf<Spatial3DView?>(null) }

    DisposableEffect(Unit) {
        onDispose { runCatching { holder.value?.onPause() } }
    }

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.verticalGradient(listOf(Color(0xFF080A12), Color(0xFF0C1018)))
            )
            .border(1.dp, ShadowCyan.copy(alpha = 0.22f), RoundedCornerShape(14.dp))
            .padding(vertical = 8.dp)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (current == mode) title else altLabel.ifBlank { altMode?.label ?: title },
                color = ShadowCyan,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            Text("单指旋转 · ${current.label}", color = ShadowMuted, fontSize = 9.sp)
        }
        if (altMode != null) {
            Text(
                if (current == mode) "一键切换：${altMode.label}" else "返回：${mode.label}",
                color = ShadowViolet,
                fontSize = 9.5.sp,
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clickable { current = if (current == mode) altMode else mode }
            )
        }
        AndroidView(
            factory = { ctx ->
                Spatial3DView(ctx).also { view ->
                    holder.value = view
                    view.onNodeTap = onNodeTap
                    view.setMode(current, labels, links)
                    view.setMood(mood)
                }
            },
            update = { view ->
                view.onNodeTap = onNodeTap
                view.setMode(current, labels, links)
                view.setMood(mood)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
        )
        Text(
            hint,
            color = ShadowMuted,
            fontSize = 9.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        )
    }
}
