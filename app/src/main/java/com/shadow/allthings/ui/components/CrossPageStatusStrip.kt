package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.core.CrossPageUiModels
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh

/**
 * 五页共用唯一状态源状态条：只读 [GlobalUiStateHub] 派生出的 [CrossPageUiModels.PageUiState]，
 * 后台操作（无痕模式/适配器扫描/任务进行/计数刷新）后五个页面同步更新。
 */
@Composable
fun CrossPageStatusStrip(
    vm: ShadowViewModel,
    pageId: String,
    modifier: Modifier = Modifier
) {
    val ui = CrossPageUiModels.derive(vm.hub).forPage(pageId)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp)
            .background(ShadowSurfaceHigh.copy(alpha = 0.72f), RoundedCornerShape(8.dp))
            .border(1.dp, ShadowCyan.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .background(
                    if (ui.adapterActive) ShadowCyan.copy(alpha = 0.18f) else Color(0xFF111827),
                    RoundedCornerShape(50)
                )
                .padding(horizontal = 5.dp, vertical = 1.dp)
        ) {
            Text(ui.pageName, color = ShadowCyan, fontSize = 8.5.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            "  ${ui.summary}",
            color = ShadowMuted,
            fontSize = 8.5.sp,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
    }
}
