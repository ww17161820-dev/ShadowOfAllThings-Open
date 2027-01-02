package com.shadow.allthings.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.digital.LifePhase
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.holo.HoloColors
import com.shadow.allthings.ui.holo.HoloGlassBox
import com.shadow.allthings.ui.holo.HoloStatusDot
import com.shadow.allthings.ui.holo.LocalHoloPhase
import com.shadow.allthings.ui.holo.LocalHoloPolicy
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 4.5.0 首页 30% 机甲舞台：
 *  - 深钛灰 + 曜石黑分段装甲、青金双色轮廓光、流光目镜、悬浮呼吸；
 *  - DigitalLifeCore 缩小嵌入胸口方舟反应堆正中；
 *  - 轻触机甲/反应堆打开或收起下方议会圆桌；打开时反应堆切琥珀金高速旋转；
 *  - 左右极简浮标显示电量/温度/网络/外设与 L0–L4 自主等级、一键急停。
 */
@Composable
fun ApexHomeHeader(
    vm: ShadowViewModel,
    modifier: Modifier = Modifier,
    onRotate: ((Float, Float) -> Unit)? = null,
    onZoom: ((Float) -> Unit)? = null
) {
    val body = vm.hub.body
    val rhythm = vm.hub.rhythm
    val appRuntime = com.shadow.allthings.ui.LocalShadowRuntime.current
    val organism = remember(vm.hub.revision) { com.shadow.allthings.omni.OmniOrganism.snapshot(appRuntime) }
    val councilOpen = vm.councilRoundOpen
    val phase = LocalHoloPhase.current
    val policy = LocalHoloPolicy.current
    val coreState = when (vm.digitalPhase) {
        LifePhase.LISTENING -> LifeState.LISTENING
        LifePhase.THINKING, LifePhase.ACTING -> LifeState.THINKING
        LifePhase.SPEAKING -> LifeState.EXECUTING
        else -> if (vm.thinking) LifeState.THINKING else LifeState.IDLE
    }
    val drift = if (policy.animate) sin(phase * 2f * PI).toFloat() * 4f else 0f
    val visorPulse = if (policy.animate) 0.55f + 0.45f * ((sin(phase * 2f * PI).toFloat() + 1f) / 2f) else 0.8f
    val reactorColor = if (councilOpen) HoloColors.Amber else HoloColors.Cyan
    val spin = if (policy.animate) phase * (if (councilOpen) 720f else 120f) else 0f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "代码绘制全身机甲与方舟反应堆，点一下打开或收起博士议会圆桌" }
            // v5.2.1：实心 3D 机甲接管主视觉——手指/鼠标拖动 360° 旋转，滚轮缩放，轻触仍打开议会圆桌
            .pointerInput(onRotate) {
                if (onRotate != null) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        onRotate.invoke(drag.x, drag.y)
                    }
                }
            }
            .pointerInput(onZoom) {
                if (onZoom != null) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Scroll) {
                                val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                if (dy != 0f) {
                                    onZoom.invoke(if (dy < 0f) 1.12f else 0.90f)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                }
            }
            .clickable { vm.toggleCouncilRoundtable() }
    ) {
        val stageHeight = maxHeight
        // v5.2.1：不再叠加扁平 2D 圆盘线条画；机甲本体由 Spatial3DView（OpenGL 实心多面体）承载，
        // 这里只保留状态浮标、方舟反应堆与徽标，全部浮在 3D 机甲之上。

        // 缩小版 DigitalLifeCore 嵌在方舟反应堆正中央
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = stageHeight * 0.308f - 26.dp)
                .size(52.dp)
        ) {
            DigitalLifeCore(
                state = coreState,
                battery = body.batteryPercent,
                thermal = body.thermalStatus,
                memMb = body.availableMemMb,
                online = body.online,
                rhythm = rhythm,
                voiceLine = rhythm?.voiceLine ?: vm.hub.voiceLine,
                phaseLabel = vm.hub.rhythmPhaseLabel,
                compact = true,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 左侧极简浮标：电量 / 温度 / 网络 / 外设
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            HoloStatusDot("${body.batteryPercent}%${if (body.charging) "⚡" else ""}", if (body.batteryPercent <= 15 && !body.charging) HoloColors.Red else HoloColors.Cyan, active = body.batteryPercent > 0)
            HoloStatusDot(if (body.thermalStatus >= 4) "高温" else "温${body.thermalStatus}", if (body.thermalStatus >= 4) HoloColors.Amber else HoloColors.Green, active = body.thermalStatus < 4)
            HoloStatusDot(if (body.online) "在线" else "离线", if (body.online) HoloColors.Green else HoloColors.Amber, active = body.online)
            HoloStatusDot("外设${body.peripherals.size}", if (body.peripherals.isEmpty()) HoloColors.TextMuted else HoloColors.Cyan, active = body.peripherals.isNotEmpty())
        }

        // 右侧极简浮标：L0–L4 自主等级 + 长期循环 + 一键急停
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 8.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // v5.0.0 全器官状态徽标：35 能力卡 / 89 工具 / 10 验收链路 / 自治等级，随唯一状态源刷新
            HoloGlassBox(accent = HoloColors.Amber) {
                Text(
                    text = organism.holoBadge(),
                    color = HoloColors.Cyan,
                    fontSize = 7.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .semantics { contentDescription = organism.summary() }
                )
            }
            HoloGlassBox(
                modifier = Modifier
                    .clickable { vm.cycleAutonomyLevel() }
                    .semantics { contentDescription = "切换自主等级，当前 ${vm.autonomyLevel.code}" }
            ) {
                Text(
                    text = "${vm.autonomyLevel.code} ${vm.autonomyLevel.label}",
                    color = if (vm.autonomyLevel == com.shadow.allthings.digital.AutonomyLevel.L4) HoloColors.Amber else HoloColors.Cyan,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                )
            }
            HoloGlassBox(
                modifier = Modifier.clickable { vm.toggleAutonomyLongTerm() },
                accent = if (vm.autonomyLongTerm) HoloColors.Green else HoloColors.Cyan
            ) {
                Text(
                    text = if (vm.autonomyLongTerm) "循环开" else "循环关",
                    color = if (vm.autonomyLongTerm) HoloColors.Green else HoloColors.TextMuted,
                    fontSize = 8.sp,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                )
            }
            HoloGlassBox(
                modifier = Modifier.clickable { vm.toggleAutonomyKillSwitch() },
                accent = if (vm.autonomyPaused) HoloColors.Red else HoloColors.Amber
            ) {
                Text(
                    text = if (vm.autonomyPaused) "▶ 恢复" else "🛑 急停",
                    color = if (vm.autonomyPaused) HoloColors.Green else HoloColors.Red,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                )
            }
            if (vm.autonomyCircuitOpen) {
                HoloGlassBox(
                    modifier = Modifier.clickable { vm.resetAutonomyCircuit() },
                    accent = HoloColors.Red
                ) {
                    Text(
                        text = "♻ 复位熔断",
                        color = HoloColors.Amber,
                        fontSize = 8.sp,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

/** 首页 70% 主舞台快捷胶囊。 */
@Composable
fun ApexQuickPills(
    vm: ShadowViewModel,
    onOpenCatalog: () -> Unit,
    onOpenAutobiography: () -> Unit,
    onOpenDigital: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        com.shadow.allthings.ui.holo.HoloQuickPill("118 主科", HoloColors.Cyan) {
            onOpenCatalog()
        }
        com.shadow.allthings.ui.holo.HoloQuickPill("设备自检", HoloColors.Amber) {
            vm.openAcceptanceStage()
        }
        com.shadow.allthings.ui.holo.HoloQuickPill("因果自传", HoloColors.Cyan) {
            onOpenAutobiography()
        }
        com.shadow.allthings.ui.holo.HoloQuickPill("金标自检", HoloColors.Amber) {
            onOpenDigital()
        }
        com.shadow.allthings.ui.holo.HoloQuickPill("🛠 无障碍自修", HoloColors.Amber) {
            vm.openA11yStage()
        }
    }
}
