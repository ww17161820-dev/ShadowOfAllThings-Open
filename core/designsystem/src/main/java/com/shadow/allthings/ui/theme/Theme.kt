package com.shadow.allthings.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 5.6.0 通用暗色极简平面设计令牌。
 *
 * 五页（意识 / 浏览器 / 适配器 / 知识库 / 武器库）共用同一套全世界通用的开源模板语言：
 * 近黑底、近白字、单一低饱和强调、发丝级分隔线，无渐变、无发光、无 3D、无装饰动画。
 * 常量名保持向后兼容，所有历史引用自动落到暗色极简色板，不需要改业务代码。
 */
val ShadowVoid = Color(0xFF0B0C0E)
val ShadowSurface = Color(0xFF141619)
val ShadowSurfaceHigh = Color(0xFF1E2126)
val ShadowViolet = Color(0xFF8AA6FF)
val ShadowCyan = Color(0xFF8AA6FF)
val ShadowText = Color(0xFFF2F3F5)
val ShadowMuted = Color(0xFF9BA1A9)
val ShadowGreen = Color(0xFF63B98C)
val ShadowAmber = Color(0xFFD7A45C)
val ShadowRed = Color(0xFFE07A7A)

/** 发丝级分隔线：全局唯一的线条颜色。 */
val ShadowHairline = Color(0xFF2A2E33)

private val ShadowScheme = darkColorScheme(
    primary = ShadowViolet,
    onPrimary = ShadowVoid,
    secondary = ShadowCyan,
    onSecondary = ShadowVoid,
    background = ShadowVoid,
    onBackground = ShadowText,
    surface = ShadowSurface,
    onSurface = ShadowText,
    surfaceVariant = ShadowSurfaceHigh,
    onSurfaceVariant = ShadowMuted,
    outline = ShadowHairline,
    error = ShadowRed
)

private val ShadowTypography = Typography(
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
    labelSmall = TextStyle(fontSize = 11.sp)
)

@Composable
fun ShadowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ShadowScheme,
        typography = ShadowTypography,
        content = content
    )
}
