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
 * 5.5.0 五页复用的极简结构清单（保留历史函数名与参数，去掉 OpenGL 3D 视口）。
 *
 * 原来这里是一块可单指旋转的 3D 立体视图；按通用极简模板改为平面文字清单：
 * 标题 + 节点行 + 关系行 + 提示，点击节点仍走真实 onNodeTap 回调，无任何假逻辑。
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
    // 极简清单只展示前 5 个节点，其余以计数收束，保持页面短小、可滚动、不遮挡下方真实入口。
    val shownLabels = labels.take(5).ifEmpty { listOf(mode.label) }
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ShadowSurface)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = ShadowText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
                altLabel.ifBlank { altMode?.label ?: mode.label },
                color = ShadowMuted,
                fontSize = 10.sp,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        MinimalDivider(modifier = Modifier.padding(vertical = 8.dp))
        shownLabels.forEachIndexed { index, label ->
            Text(
                "${index + 1}. $label${if (mood == Spatial3DMood.IDLE) "" else " · ${mood.name}"}",
                color = ShadowText,
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (onNodeTap != null) Modifier.clickable { onNodeTap(index) } else Modifier)
                    .padding(vertical = 4.dp)
            )
            if (index < shownLabels.lastIndex) {
                MinimalDivider()
            }
        }
        Text(
            "节点 ${labels.size} 个" + if (links.isNotEmpty()) " · 关系 ${links.size} 条" else "",
            color = ShadowMuted,
            fontSize = 10.sp,
            modifier = Modifier.padding(top = 8.dp)
        )
        Text(hint, color = ShadowMuted, fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
