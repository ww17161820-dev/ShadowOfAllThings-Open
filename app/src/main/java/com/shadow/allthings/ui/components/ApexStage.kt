package com.shadow.allthings.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.holo.HoloColors
import com.shadow.allthings.ui.holo.HoloGlassBox
import com.shadow.allthings.ui.holo.HoloQuickPill
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted

/**
 * 首页下方 70% 的内嵌舞台：因果自传 / 设备自检 / 无障碍自修。
 * 不弹全屏 Dialog，保持机甲与底部导航可见。
 */
@Composable
fun ApexInlineStage(vm: ShadowViewModel, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        when (vm.homeStageMode) {
            "autobiography" -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("因果自传 · 跨日章节 / 因果回溯 / 自我模型", color = HoloColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    HoloQuickPill("收起", HoloColors.Amber) { vm.closeHomeStage() }
                }
                if (vm.autobiographySummary.isNotBlank()) {
                    HoloGlassBox(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text(vm.autobiographySummary, color = HoloColors.Cyan, fontSize = 9.sp, lineHeight = 13.sp)
                            if (vm.autobiographyChapterText.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(vm.autobiographyChapterText, color = HoloColors.TextMuted, fontSize = 8.5.sp, lineHeight = 12.sp)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = vm.autobiographyQuery,
                    onValueChange = { vm.autobiographyQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("因果回溯：为什么前天任务卡住", fontSize = 9.sp) },
                    textStyle = TextStyle(fontSize = 11.sp, color = HoloColors.Cyan)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HoloQuickPill("因果回溯", HoloColors.Cyan) { vm.askAutobiography() }
                    HoloQuickPill("刷新", HoloColors.Amber) { vm.refreshAutobiography() }
                    HoloQuickPill("遗忘最近片段", HoloColors.Amber) { vm.forgetLatestAutobiographyEpisode() }
                }
                if (vm.autobiographyAnswerText.isNotBlank()) {
                    HoloGlassBox(modifier = Modifier.fillMaxWidth(), accent = HoloColors.Amber) {
                        Text(vm.autobiographyAnswerText, color = HoloColors.TextPrimary, fontSize = 9.sp, lineHeight = 13.sp, modifier = Modifier.padding(8.dp))
                    }
                }
                if (vm.autobiographySelfModelText.isNotBlank()) {
                    Text(vm.autobiographySelfModelText, color = HoloColors.TextMuted, fontSize = 8.sp, lineHeight = 12.sp)
                }
                OutlinedTextField(
                    value = vm.autobiographyFeedback,
                    onValueChange = { vm.autobiographyFeedback = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("自我模型纠错/遗忘", fontSize = 9.sp) },
                    textStyle = TextStyle(fontSize = 11.sp, color = HoloColors.Cyan)
                )
                HoloQuickPill("写入纠错", HoloColors.Green) { vm.correctAutobiographyFeedback(vm.autobiographyFeedback) }
            }

            "acceptance" -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("设备自检 / 验收中心 · 10 条全链路", color = HoloColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    HoloQuickPill("收起", HoloColors.Amber) { vm.closeHomeStage() }
                }
                if (vm.acceptanceSummary.isNotBlank()) {
                    HoloGlassBox(modifier = Modifier.fillMaxWidth(), accent = HoloColors.Amber) {
                        Text(vm.acceptanceSummary, color = HoloColors.Cyan, fontSize = 10.sp, modifier = Modifier.padding(8.dp))
                    }
                }
                com.shadow.allthings.ui.holo.HoloRadarScan(
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                    active = vm.acceptanceRunning || vm.acceptanceReport != null,
                    color = HoloColors.Cyan
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HoloQuickPill(if (vm.acceptanceRunning) "验收中…" else "重新验收", HoloColors.Green) { vm.runDeviceAcceptance() }
                    HoloQuickPill("导出离线报告", HoloColors.Amber) { vm.exportDeviceAcceptanceReport() }
                }
                if (vm.acceptanceExportPath.isNotBlank()) {
                    Text("已导出：${vm.acceptanceExportPath}", color = HoloColors.Green, fontSize = 8.sp, lineHeight = 12.sp)
                }
                if (vm.acceptanceReportText.isNotBlank()) {
                    Text(vm.acceptanceReportText, color = HoloColors.TextMuted, fontSize = 8.sp, lineHeight = 12.sp)
                }
            }

            "a11y" -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🛠 无障碍自修", color = HoloColors.Amber, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    HoloQuickPill("收起", HoloColors.Amber) { vm.closeHomeStage() }
                }
                HoloGlassBox(modifier = Modifier.fillMaxWidth(), accent = HoloColors.Amber) {
                    Text(
                        vm.a11ySelfRepairText.ifBlank { "正在检测无障碍服务与厂商受限设置…" },
                        color = HoloColors.TextPrimary,
                        fontSize = 9.sp,
                        lineHeight = 13.sp,
                        modifier = Modifier.padding(8.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HoloQuickPill("重新检测", HoloColors.Cyan) { vm.runA11ySelfRepair() }
                    HoloQuickPill("打开无障碍设置", HoloColors.Green) { vm.openAccessibilitySettings() }
                    HoloQuickPill("应用详情（vivo 受限设置）", HoloColors.Amber) { vm.openAppDetailsSettings() }
                }
            }
            else -> {}
        }
    }
}
