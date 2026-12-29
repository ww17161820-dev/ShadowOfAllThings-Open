package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shadow.allthings.life.PermissionGuide
import com.shadow.allthings.life.PermissionStepInfo
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet

/** 顶栏【一键启动】总控台：9 项真实状态、推荐顺序、返回自动刷新、不假绿勾。 */
@Composable
fun PermissionCenterPanel(vm: ShadowViewModel) {
    Dialog(onDismissRequest = { vm.closePermissionCenter() }) {
        val states = vm.permissionStepStatus()
        val coreReady = PermissionGuide.coreReady(states)
        Column(
            Modifier
                .fillMaxWidth(0.96f)
                .heightIn(max = 660.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowCyan.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("一键启动 · 权限总控台", color = ShadowCyan, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (coreReady) "核心权限已就绪 8/8 · 已就绪" else "按推荐顺序排好队，每开完一项返回自动打勾",
                        color = if (coreReady) ShadowGreen else ShadowAmber, fontSize = 10.5.sp
                    )
                }
                SmallPill("关闭", ShadowMuted) { vm.closePermissionCenter() }
            }
            Spacer(Modifier.height(8.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (coreReady) ShadowGreen.copy(alpha = 0.10f) else ShadowAmber.copy(alpha = 0.08f))
                    .border(
                        1.dp,
                        (if (coreReady) ShadowGreen else ShadowAmber).copy(alpha = 0.35f),
                        RoundedCornerShape(12.dp)
                    )
                    .padding(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        PermissionGuide.progress(states),
                        color = if (coreReady) ShadowGreen else ShadowAmber,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    SmallPill(
                        if (vm.permissionQueueActive) "■ 停止引导" else "▶ 开始一条龙",
                        if (vm.permissionQueueActive) ShadowAmber else ShadowGreen
                    ) {
                        if (vm.permissionQueueActive) vm.stopPermissionQueue() else vm.startPermissionQueue()
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(vm.permissionGuideNote, color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp)
            }
            Spacer(Modifier.height(8.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PermissionGuide.steps.forEachIndexed { index, step ->
                    val done = states[step.id] == true
                    val accent = when {
                        done -> ShadowGreen
                        step.required -> ShadowAmber
                        else -> ShadowMuted
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ShadowSurfaceHigh.copy(alpha = 0.65f))
                            .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                            .clickable { vm.openPermissionStep(step.id) }
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (done) "✅" else "○",
                                color = accent, fontSize = 12.sp
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "${index + 1}. ${step.title}",
                                color = if (done) ShadowGreen else ShadowCyan,
                                fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                PermissionGuide.statusLabel(states, step),
                                color = accent, fontSize = 9.5.sp
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(step.detail, color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp)
                        if (step.secondaryLabel.isNotBlank() || step.id == "home") {
                            Spacer(Modifier.height(5.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (step.secondaryLabel.isNotBlank()) {
                                    SmallPill(step.secondaryLabel, ShadowViolet) { vm.openAppDetailsSettings() }
                                }
                                if (step.id == "home" && done) {
                                    SmallPill("退出桌面", ShadowMuted) { vm.exitDefaultHome() }
                                }
                            }
                        }
                    }
                }
                if (vm.onboardingVisible) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ShadowViolet.copy(alpha = 0.10f))
                            .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                com.shadow.allthings.core.Onboarding.title() + " · 分层引导",
                                color = ShadowViolet, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            SmallPill("跳过引导", ShadowMuted) { vm.dismissOnboarding() }
                        }
                        Spacer(Modifier.height(4.dp))
                        com.shadow.allthings.core.Onboarding.tiers.forEach { tier ->
                            val status = when (tier.id) {
                                "goal" -> "随时可开始"
                                "core" -> if (coreReady) "已完成" else "待完成"
                                "optional" -> "可稍后开启"
                                "demo" -> if (vm.onboardingDemoDone) "已演示" else "待演示"
                                else -> "点右侧关闭引导"
                            }
                            val accent = when {
                                status.startsWith("已完成") || status.startsWith("已演示") -> ShadowGreen
                                tier.skippable -> ShadowMuted
                                else -> ShadowAmber
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                            ) {
                                Text(
                                    "${tier.title}　${tier.detail}",
                                    color = ShadowMuted, fontSize = 8.5.sp, lineHeight = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(4.dp))
                                if (tier.id == "demo") {
                                    SmallPill("演示", ShadowCyan) { vm.runOnboardingDemo() }
                                } else if (tier.id == "expand") {
                                    SmallPill("展开全部面板", ShadowGreen) { vm.dismissOnboarding() }
                                } else {
                                    Text(status, color = accent, fontSize = 8.5.sp)
                                }
                            }
                        }
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ShadowViolet.copy(alpha = 0.08f))
                        .padding(10.dp)
                ) {
                    Text("vivo / OriginOS 提示", color = ShadowViolet, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "若「看屏操控 / 文字助手 / 通知使用权」开关为灰色：到 设置 → 应用管理 → 万物之影 → 右上角 ⋮ → 允许受限设置，再回来开启。" +
                            "第 4 项绿勾只代表系统「忽略电池优化」已允许；自启动/后台弹出界面是 vivo 私有权限，系统不开放自动检测，请点「应用详情」手动确认。",
                        color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun SmallPill(text: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.42f), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
