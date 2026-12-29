package com.shadow.allthings.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// 4.5.0 全动态全息视觉：深空星云底 + 冷青 #00F0FF + 琥珀金 #FFB800 + 磨砂玻璃卡片
val ShadowVoid = Color(0xFF02040B)
val ShadowSurface = Color(0xCC0B1626)
val ShadowSurfaceHigh = Color(0xE6101C2E)
val ShadowViolet = Color(0xFF9A7CFF)
val ShadowCyan = Color(0xFF00F0FF)
val ShadowText = Color(0xFFE8F6FF)
val ShadowMuted = Color(0xFF8BA3B8)
val ShadowGreen = Color(0xFF38F8B0)
val ShadowAmber = Color(0xFFFFB800)
val ShadowRed = Color(0xFFFF5A6E)

private val ShadowScheme = darkColorScheme(
    primary = ShadowViolet,
    onPrimary = Color.White,
    secondary = ShadowCyan,
    onSecondary = Color(0xFF04131A),
    background = ShadowVoid,
    onBackground = ShadowText,
    surface = ShadowSurface,
    onSurface = ShadowText,
    surfaceVariant = ShadowSurfaceHigh,
    onSurfaceVariant = ShadowMuted,
    outline = Color(0xFF2C2D40),
    error = ShadowRed
)

private val ShadowTypography = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 13.5.sp, lineHeight = 21.sp),
    labelSmall = TextStyle(fontSize = 11.sp, letterSpacing = 0.6.sp)
)

@Composable
fun ShadowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ShadowScheme,
        typography = ShadowTypography,
        content = content
    )
}
