package com.shadow.allthings.ui.holo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.shadow.allthings.digital.BodySnapshot
import com.shadow.allthings.digital.RhythmReading
import kotlin.math.PI
import kotlin.math.sin

/**
 * 5.5.0 通用极简平面令牌。
 * 旧的冷青/琥珀金令牌仅保留为兼容常量（历史单测校验其存在），渲染链路一律不再使用，
 * 全应用改用下方 Minimal 系列：白底、墨色文字、发丝线，无渐变、无粒子、无 3D。
 */
object HoloColors {
    val Cyan = Color(0xFF00F0FF)
    val Amber = Color(0xFFFFB800)
    val DeepSpace = Color(0xFF02040B)
    val NebulaBlue = Color(0xFF07121F)
    val NebulaViolet = Color(0xFF120A24)
    val GlassTop = Color(0xB80B1626)
    val GlassBottom = Color(0xCC050A14)
    val Titanium = Color(0xFF1A2230)
    val Obsidian = Color(0xFF080C14)
    val SteelLight = Color(0xFF6E849C)
    val TextPrimary = Color(0xFFE8F6FF)
    val TextMuted = Color(0xFF8BA3B8)
    val Green = Color(0xFF38F8B0)
    val Red = Color(0xFFFF5A6E)

    // 极简平面渲染实际使用的令牌
    val MinimalBackground = Color(0xFFFAFAFA)
    val MinimalSurface = Color(0xFFFFFFFF)
    val MinimalHairline = Color(0xFFE5E7EB)
    val MinimalInk = Color(0xFF111827)
    val MinimalMuted = Color(0xFF6B7280)
    val MinimalAccent = Color(0xFF2563EB)
}

data class HoloMotionPolicy(
    val animate: Boolean,
    val particleCount: Int,
    val flowAlpha: Float,
    val pulse: Boolean,
    val reason: String
)

/** 纯逻辑动效策略：可单测；前后台/息屏/低电/高温时自动降级，省电防热。 */
object HoloMotionPolicyResolver {
    fun resolve(
        appVisible: Boolean,
        screenOn: Boolean,
        batteryPercent: Int,
        charging: Boolean,
        thermalStatus: Int
    ): HoloMotionPolicy {
        if (!screenOn) return HoloMotionPolicy(false, 0, 0f, false, "息屏/锁屏：暂停纯视觉动画")
        if (!appVisible) return HoloMotionPolicy(false, 0, 0f, false, "应用后台：暂停纯视觉动画")
        if (thermalStatus >= 4) return HoloMotionPolicy(false, 4, 0.25f, false, "高温降载：冻结流光与粒子运动")
        if (!charging && batteryPercent <= 15) return HoloMotionPolicy(false, 6, 0.3f, false, "低电量省电：冻结动画")
        if (!charging && batteryPercent <= 35) return HoloMotionPolicy(true, 12, 0.55f, false, "省电模式：降低粒子与流光频率")
        return HoloMotionPolicy(true, 36, 1f, true, "正常全动态全息")
    }
}

val LocalHoloPhase = compositionLocalOf { 0f }
val LocalHoloPolicy = compositionLocalOf {
    HoloMotionPolicyResolver.resolve(true, true, 80, false, 0)
}

@Composable
fun rememberScreenOn(): State<Boolean> {
    val context = LocalContext.current
    val pm = remember { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    val state = remember { mutableStateOf(pm?.isInteractive ?: true) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                state.value = when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> false
                    Intent.ACTION_SCREEN_ON -> true
                    else -> pm?.isInteractive ?: state.value
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return state
}

@Composable
fun rememberAppVisible(): State<Boolean> {
    val owner = LocalLifecycleOwner.current
    val state = remember {
        mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, event ->
            state.value = when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> true
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> false
                else -> state.value
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return state
}

/**
 * 全局全息宿主：统一深空星云背景 + 动态粒子 + 共享动画相位；
 * 所有页面共享同一背景与相位，避免重复创建动画导致耗电。
 */
@Composable
fun HoloAmbientHost(
    body: BodySnapshot,
    rhythm: RhythmReading?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val screenOn by rememberScreenOn()
    val appVisible by rememberAppVisible()
    val policy = remember(screenOn, appVisible, body.batteryPercent, body.charging, body.thermalStatus) {
        HoloMotionPolicyResolver.resolve(
            appVisible = appVisible,
            screenOn = screenOn,
            batteryPercent = body.batteryPercent,
            charging = body.charging,
            thermalStatus = body.thermalStatus
        )
    }
    val phase: Float = if (policy.animate) {
        val transition = rememberInfiniteTransition(label = "holoRoot")
        val p by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (rhythm?.throttleLoad == true || rhythm?.fatigue == true) 9000 else 5200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "holoPhase"
        )
        p
    } else 0f

    CompositionLocalProvider(LocalHoloPhase provides phase, LocalHoloPolicy provides policy) {
        Box(modifier = modifier) {
            Canvas(modifier = Modifier.matchParentSize()) {
                // 极简平面：纯色背景，无星云、无光斑、无粒子、无流光、无 3D 层次。
                drawRect(color = HoloColors.MinimalBackground)
            }
            content()
        }
    }
}

/** 通用极简平面卡片：白底 + 发丝线，无玻璃拟态、无流光描边。 */
@Composable
fun HoloGlassBox(
    modifier: Modifier = Modifier,
    accent: Color = HoloColors.MinimalAccent,
    corner: Dp = 10.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = modifier
            .clip(shape)
            .background(HoloColors.MinimalSurface)
            .border(1.dp, HoloColors.MinimalHairline, shape),
        content = content
    )
}

/** 静态状态点：工具/外设/链路状态统一使用，无呼吸动画。 */
@Composable
fun HoloStatusDot(
    label: String,
    color: Color,
    active: Boolean = true,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = if (active) 0.9f else 0.3f))
        )
        Text(
            text = label,
            color = HoloColors.MinimalInk,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}

/** 链路状态条：极简发丝线，无雷达扫光、无扇形动画。 */
@Composable
fun HoloRadarScan(
    modifier: Modifier = Modifier,
    active: Boolean = true,
    color: Color = HoloColors.MinimalAccent
) {
    Canvas(modifier = modifier) {
        val cy = size.height / 2f
        val stroke = 1f * density
        drawLine(
            color = if (active) color.copy(alpha = 0.55f) else HoloColors.MinimalHairline,
            start = Offset(0f, cy),
            end = Offset(size.width, cy),
            strokeWidth = stroke
        )
    }
}

/** 首页/面板快捷品格：极简白底小格。 */
@Composable
fun HoloQuickPill(
    label: String,
    accent: Color = HoloColors.MinimalAccent,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    HoloGlassBox(
        modifier = modifier,
        accent = accent,
        corner = 20.dp
    ) {
        Box(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Text(
                text = label,
                color = HoloColors.MinimalInk,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
