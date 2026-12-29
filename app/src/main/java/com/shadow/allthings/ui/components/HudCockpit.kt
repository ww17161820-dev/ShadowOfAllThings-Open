package com.shadow.allthings.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowViolet

/**
 * v5.2 P3.1：科幻机甲战术座舱（HUD）外壳。
 *
 * 五页共用同一套视觉语言，杜绝「白底方框」：
 *  · 深空蓝黑半透明磨砂玻璃底，自带三层纵向通透层次；
 *  · 斜切装甲边框 + 霓虹青蓝流光描边，四角带机甲锁定括号；
 *  · 一条极慢的自上而下扫描线，只做微光不抢注意力。
 *
 * 全部用 Canvas 绘制，零图片资源；单帧只画 1 条线 + 1 条描边路径，开销可忽略。
 */
@Composable
fun HudCockpit(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val transition = rememberInfiniteTransition(label = "hud-cockpit")
    val scanPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "hud-scan"
    )
    val glass = Brush.verticalGradient(
        0f to Color(0xE6091424),
        0.45f to Color(0xF00B1A2C),
        1f to Color(0xEA050E1A)
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(glass)
            .drawWithContent {
                drawContent()
                val w = size.width
                val h = size.height
                val cut = 18.dp.toPx()
                val armor = Path().apply {
                    moveTo(cut, 0f)
                    lineTo(w - cut, 0f)
                    lineTo(w, cut)
                    lineTo(w, h - cut)
                    lineTo(w - cut, h)
                    lineTo(cut, h)
                    lineTo(0f, h - cut)
                    lineTo(0f, cut)
                    close()
                }
                drawPath(
                    path = armor,
                    brush = Brush.linearGradient(
                        listOf(
                            ShadowCyan.copy(alpha = 0.92f),
                            ShadowViolet.copy(alpha = 0.55f),
                            ShadowCyan.copy(alpha = 0.85f)
                        )
                    ),
                    style = Stroke(width = 2.0.dp.toPx())
                )
                // 自上而下扫描微光：一条亮线 + 一段渐隐光带，保证肉眼可见但不抢注意力
                val scanY = h * scanPhase
                val band = 26.dp.toPx()
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(
                            Color.Transparent,
                            ShadowCyan.copy(alpha = 0.10f),
                            ShadowCyan.copy(alpha = 0.16f)
                        ),
                        startY = (scanY - band).coerceAtLeast(0f),
                        endY = scanY
                    ),
                    topLeft = Offset(0f, (scanY - band).coerceAtLeast(0f)),
                    size = androidx.compose.ui.geometry.Size(w, band.coerceAtMost(scanY))
                )
                drawLine(
                    color = ShadowCyan.copy(alpha = 0.22f),
                    start = Offset(0f, scanY),
                    end = Offset(w, scanY),
                    strokeWidth = 1.4.dp.toPx()
                )
                // 四角机甲锁定括号
                val bracket = 20.dp.toPx()
                val stroke = 3.0.dp.toPx()
                val tone = ShadowCyan.copy(alpha = 0.95f)
                drawLine(tone, Offset(0f, bracket), Offset(0f, 0f), stroke)
                drawLine(tone, Offset(0f, 0f), Offset(bracket, 0f), stroke)
                drawLine(tone, Offset(w - bracket, 0f), Offset(w, 0f), stroke)
                drawLine(tone, Offset(w, 0f), Offset(w, bracket), stroke)
                drawLine(tone, Offset(0f, h - bracket), Offset(0f, h), stroke)
                drawLine(tone, Offset(0f, h), Offset(bracket, h), stroke)
                drawLine(tone, Offset(w - bracket, h), Offset(w, h), stroke)
                drawLine(tone, Offset(w, h), Offset(w, h - bracket), stroke)
            },
        content = content
    )
}

/** 座舱内的标准玻璃卡片：用于页内分组，保持五页同一视觉密度。 */
@Composable
fun HudGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.verticalGradient(
                    0f to Color(0xB30C1A2A),
                    1f to Color(0xCC071120)
                )
            )
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.linearGradient(
                        listOf(
                            ShadowCyan.copy(alpha = 0.34f),
                            Color.Transparent,
                            ShadowViolet.copy(alpha = 0.26f)
                        )
                    ),
                    style = Stroke(width = 1.dp.toPx())
                )
            },
        content = content
    )
}
