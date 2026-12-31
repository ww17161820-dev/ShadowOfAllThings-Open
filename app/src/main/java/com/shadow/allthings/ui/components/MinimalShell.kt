package com.shadow.allthings.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.shadow.allthings.core.MinimalMotionPolicy
import com.shadow.allthings.core.MinimalMotionPolicyResolver
import com.shadow.allthings.digital.BodySnapshot
import com.shadow.allthings.digital.RhythmReading
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.spatial.Spatial3DMood
import com.shadow.allthings.ui.theme.ShadowHairline
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowText
import com.shadow.allthings.ui.theme.ShadowVoid

/**
 * 5.6.0 呈现层通用极简外壳（借鉴全世界通用开源页面骨架）。
 *
 * 架构上属于 PRESENTATION 层：只消费状态、只发事件，不直接碰数据源，不做业务判断。
 * 省电/降级策略由 core 层 MinimalMotionPolicyResolver 给出，UI 通过 CompositionLocal 消费，
 * 与"状态向下、事件向上"的单向数据流一致；纯色背景，无动画、无渐变、无粒子、无 3D 层次。
 */
val LocalMinimalMotionPolicy = compositionLocalOf {
    MinimalMotionPolicyResolver.resolve(true, true, 80, false, 0)
}

@Composable
private fun rememberScreenOnState(): State<Boolean> {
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
private fun rememberAppVisibleState(): State<Boolean> {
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

/** 全应用唯一宿主：统一暗色纯色背景与降级策略，页面共享，不重复创建动画/绘制层。 */
@Composable
fun MinimalAppHost(
    body: BodySnapshot,
    rhythm: RhythmReading?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val screenOn by rememberScreenOnState()
    val appVisible by rememberAppVisibleState()
    val policy = remember(
        screenOn, appVisible, rhythm?.throttleLoad, rhythm?.fatigue,
        body.batteryPercent, body.charging, body.thermalStatus
    ) {
        MinimalMotionPolicyResolver.resolve(
            appVisible = appVisible,
            screenOn = screenOn,
            batteryPercent = body.batteryPercent,
            charging = body.charging,
            thermalStatus = body.thermalStatus
        )
    }
    // 节律读数只作为状态输入的 key，不驱动任何视觉动画；降级完全由 core 层策略决定。
    CompositionLocalProvider(LocalMinimalMotionPolicy provides policy) {
        Box(modifier = modifier.background(ShadowVoid)) {
            content()
        }
    }
}

/** 五页共用的通用极简外壳：纯色平面 + 发丝线，自适应宽屏限宽由调用方决定。 */
@Composable
fun MinimalPageShell(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(ShadowSurface)
            .border(1.dp, ShadowHairline, shape),
        content = content
    )
}

/** 页内标准极简卡片：与外壳同一套令牌，五页视觉密度统一。 */
@Composable
fun MinimalFlatCard(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    MinimalPageShell(modifier = modifier, content = content)
}

/**
 * 五页复用的极简结构清单：标题 + 节点行 + 关系行 + 提示。
 * 节点点击走真实 onNodeTap 回调，无假交互；不创建任何立体视图或投影层。
 */
@Composable
fun MinimalStructureCard(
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
            val phaseSuffix = if (mood == Spatial3DMood.IDLE) "" else " · ${mood.name}"
            Text(
                "${index + 1}. $label$phaseSuffix",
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

/** 供兼容层与诊断读取当前降级策略，不做任何绘制。 */
@Composable
fun currentMinimalMotionPolicy(): MinimalMotionPolicy = LocalMinimalMotionPolicy.current
