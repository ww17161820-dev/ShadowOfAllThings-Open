package com.shadow.allthings.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowMuted

/**
 * 五页共用设计层（v5.2.4）。
 *
 * 只借「信息架构 + 交互范式」这类行业公器：一屏一件事、顶部真实遥测、底部拇指可达、
 * 长任务可打断。视觉全部自建：深空黑底 + 单一青色主光 + 琥珀告警，不复制任何产品的视觉资产。
 * 所有数值必须来自真实状态，禁止为了好看编数字。
 */
object ShadowMetrics {
    // 间距：4 的倍数，全站只准用这几档，避免各页各写各的
    val gapXs = 4.dp
    val gapS = 8.dp
    val gapM = 12.dp
    val gapL = 16.dp
    val gapXl = 24.dp

    // 圆角：小控件 / 卡片 / 大面板
    val radiusS = 8.dp
    val radiusM = 12.dp
    val radiusL = 20.dp

    // 字号：一屏最多出现这五级
    val typeMicro = 10.sp
    val typeCaption = 11.sp
    val typeBody = 13.sp
    val typeTitle = 16.sp
    val typeHero = 26.sp
}

/** 页面元信息：序号、页名、一句话定位、主光色。五页各自填，骨架共用。 */
data class PageMeta(
    val index: Int,
    val total: Int,
    val title: String,
    val tagline: String,
    val accent: Color = ShadowCyan
)

/**
 * 统一页头：左侧「02/05 浏览器 · 一句话定位」，右侧真实遥测胶囊。
 * 不做交互、不抢主体，只负责回答"我在哪、系统现在什么状态"。
 */
@Composable
fun PageHeaderStrip(
    meta: PageMeta,
    telemetry: List<Pair<String, String>>,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ShadowMetrics.gapL, vertical = ShadowMetrics.gapS),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${meta.index.toString().padStart(2, '0')}/${meta.total.toString().padStart(2, '0')}",
            color = meta.accent.copy(alpha = 0.85f),
            fontSize = ShadowMetrics.typeMicro,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
        Spacer(Modifier.width(ShadowMetrics.gapS))
        Text(
            text = meta.title,
            color = Color.White,
            fontSize = ShadowMetrics.typeTitle,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
        Spacer(Modifier.width(ShadowMetrics.gapS))
        Text(
            text = meta.tagline,
            color = ShadowMuted,
            fontSize = ShadowMetrics.typeMicro,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(ShadowMetrics.gapXs)) {
            telemetry.take(3).forEach { (label, value) ->
                TelemetryPill(label, value)
            }
        }
    }
}

/** 遥测胶囊：标签在上、真实值在下，数值只来自运行状态。 */
@Composable
fun TelemetryPill(label: String, value: String, tone: Color = ShadowCyan) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(ShadowMetrics.radiusS))
            .background(tone.copy(alpha = 0.06f))
            .border(0.6.dp, tone.copy(alpha = 0.28f), RoundedCornerShape(ShadowMetrics.radiusS))
            .padding(horizontal = ShadowMetrics.gapS, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .width(4.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(tone.copy(alpha = 0.9f))
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = "$label $value",
            color = tone.copy(alpha = 0.92f),
            fontSize = ShadowMetrics.typeMicro,
            maxLines = 1
        )
    }
}
