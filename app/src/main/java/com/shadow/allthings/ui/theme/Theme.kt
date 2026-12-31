package com.shadow.allthings.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 5.5.0 通用极简平面设计令牌。
 *
 * 五页（意识 / 浏览器 / 适配器 / 知识库 / 武器库）共用同一套全世界通用的开源模板语言：
 * 白底、单一墨色强调、发丝级分隔线、无渐变、无发光、无 3D、无装饰动画。
 * 常量名保持向后兼容，所有历史引用自动落到极简色板，不需要改业务代码。
 */
val ShadowVoid = Color(0xFFFAFAFA)
val ShadowSurface = Color(0xFFFFFFFF)
val ShadowSurfaceHigh = Color(0xFFF3F4F6)
val ShadowViolet = Color(0xFF111827)
val ShadowCyan = Color(0xFF2563EB)
val ShadowText = Color(0xFF111827)
val ShadowMuted = Color(0xFF6B7280)
val ShadowGreen = Color(0xFF15803D)
val ShadowAmber = Color(0xFFB45309)
val ShadowRed = Color(0xFFB91C1C)

/** 发丝级分隔线：全局唯一的线条颜色。 */
val ShadowHairline = Color(0xFFE5E7EB)

private val ShadowScheme = lightColorScheme(
    primary = ShadowViolet,
    onPrimary = Color.White,
    secondary = ShadowCyan,
    onSecondary = Color.White,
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
