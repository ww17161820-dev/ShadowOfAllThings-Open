package com.shadow.allthings.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.shadow.allthings.digital.RhythmReading
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowViolet
import kotlin.math.PI
import kotlin.math.sin

/** 数字生命的四种律动状态。 */
enum class LifeState { IDLE, THINKING, EXECUTING, LISTENING }

/**
 * 极简暗黑能量核心：纯 Canvas 绘制，无图片、无额外内存占用。
 * 待机慢速呼吸、思考高频脉冲、执行高能旋转、说话随声波起伏；
 * v4.0.0 起受生命节律相位驱动：低电疲惫/高温降载时呼吸与涟漪自动放慢，并展示一句话心声。
 */
@Composable
fun DigitalLifeCore(
    state: LifeState,
    battery: Int,
    thermal: Int,
    memMb: Long,
    online: Boolean,
    modifier: Modifier = Modifier,
    rhythm: RhythmReading? = null,
    voiceLine: String = "",
    phaseLabel: String = "",
    compact: Boolean = false
) {
    val transition = rememberInfiniteTransition(label = "lifeCore")
    val idle = state == LifeState.IDLE
    val throttle = rhythm?.throttleLoad == true
    val throttleFactor = if (throttle) 1.65f else 1f

    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                if (idle) (rhythm?.pulsePeriodMs ?: 3800) else (1900 * throttleFactor).toInt(),
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath"
    )

    val ripple by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                when (state) {
                    LifeState.THINKING -> (1300 * throttleFactor).toInt()
                    LifeState.LISTENING -> (1500 * throttleFactor).toInt()
                    LifeState.EXECUTING -> (1900 * throttleFactor).toInt()
                    LifeState.IDLE -> ((rhythm?.pulsePeriodMs ?: 4200) * 1.1f).toInt()
                },
                easing = LinearEasing
            )
        ),
        label = "ripple"
    )

    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                when (state) {
                    LifeState.THINKING -> (6000 * throttleFactor).toInt()
                    LifeState.EXECUTING -> (8000 * throttleFactor).toInt()
                    else -> 26000
                },
                easing = LinearEasing
            )
        ),
        label = "spin"
    )

    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(
                    when {
                        compact -> 96.dp
                        idle -> 132.dp
                        else -> 148.dp
                    }
                )
        ) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val base = size.minDimension * 0.26f

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ShadowCyan.copy(alpha = 0.10f + 0.10f * breath),
                        Color.Transparent
                    ),
                    center = center,
                    radius = base * 3.6f
                ),
                radius = base * 3.6f,
                center = center
            )

            repeat(3) { index ->
                val progress = (ripple + index / 3f) % 1f
                drawCircle(
                    color = ShadowCyan.copy(alpha = (1f - progress) * 0.18f),
                    radius = base * (1.15f + 1.9f * progress),
                    center = center,
                    style = Stroke(width = 1.1f)
                )
            }

            rotate(spin, pivot = center) {
                repeat(6) { i ->
                    rotate(i * 60f, pivot = center) {
                        drawArc(
                            color = ShadowViolet.copy(alpha = 0.40f),
                            startAngle = -13f,
                            sweepAngle = 26f,
                            useCenter = false,
                            topLeft = Offset(center.x - base * 1.82f, center.y - base * 1.82f),
                            size = Size(base * 3.64f, base * 3.64f),
                            style = Stroke(width = 2f)
                        )
                        drawCircle(
                            color = ShadowAmber.copy(alpha = 0.45f),
                            radius = 1.9f,
                            center = Offset(center.x, center.y - base * 1.82f)
                        )
                    }
                }
            }

            drawCircle(
                color = ShadowCyan.copy(alpha = 0.45f),
                radius = base,
                center = center,
                style = Stroke(width = 1.6f)
            )

            val voice = if (state == LifeState.LISTENING) {
                1f + 0.16f * sin(ripple * 4f * PI.toFloat())
            } else {
                1f + 0.07f * breath
            }
            val coreRadius = base * 0.52f * voice
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF1E2126),
                        ShadowCyan,
                        ShadowViolet.copy(alpha = 0.10f)
                    ),
                    center = center,
                    radius = coreRadius
                ),
                radius = coreRadius,
                center = center
            )
            drawCircle(
                color = Color(0xFFF2F3F5).copy(alpha = 0.55f + 0.25f * breath),
                radius = coreRadius * 0.30f,
                center = center
            )
        }

        Row(
            modifier = Modifier.padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("能量 $battery%", color = ShadowCyan, fontSize = 10.sp)
            Text("体温 ${thermalToTemp(thermal)}℃", color = ShadowAmber, fontSize = 10.sp)
            Text("专注 ${formatMem(memMb)}", color = ShadowViolet, fontSize = 10.sp)
            Text(if (online) "感知 在线" else "感知 离线", color = ShadowMuted, fontSize = 10.sp)
        }
        if (phaseLabel.isNotBlank()) {
            Text(
                "生命相位：$phaseLabel" + if (rhythm != null) " · ${rhythm.label}" else "",
                color = ShadowCyan, fontSize = 9.5.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        val line = voiceLine.ifBlank { rhythm?.voiceLine.orEmpty() }
        if (line.isNotBlank()) {
            Text(
                "「$line」",
                color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp,
                modifier = Modifier.padding(top = 2.dp, start = 12.dp, end = 12.dp)
            )
        }
    }
}

private fun thermalToTemp(status: Int): Int = 28 + status.coerceIn(0, 6) * 4

private fun formatMem(mb: Long): String =
    if (mb >= 1024) "%.1fG".format(mb / 1024f) else "${mb}M"
