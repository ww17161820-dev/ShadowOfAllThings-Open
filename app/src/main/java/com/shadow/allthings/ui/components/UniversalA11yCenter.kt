package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import com.shadow.allthings.universal.A11yModule
import com.shadow.allthings.universal.A11yModuleState
import com.shadow.allthings.universal.A11yModuleStatus
import com.shadow.allthings.universal.BridgeOs

/** 全平台无障碍功能中心：手机/电脑/感官六大内置模块集中管理与自检。 */
@Composable
fun UniversalA11yCenter(vm: ShadowViewModel, onClose: () -> Unit) {
    val statuses = vm.universalModuleStatuses()
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF111827), Color(0xFF111827))))
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("全端无障碍 · 功能中心", color = ShadowCyan, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "数字生命内置感官与手脚：手机 / 电脑 / 感官统一调度",
                        color = ShadowMuted, fontSize = 10.sp
                    )
                }
                CenterAction("返回数字生命", ShadowViolet, onClose)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CenterAction("全端自检", ShadowGreen) { vm.universalSelfCheck() }
                CenterAction("🛠 无障碍自修", ShadowAmber) { vm.runA11ySelfRepair() }
                CenterAction("全屏读屏", ShadowCyan) { vm.universalReadScreen(false) }
                CenterAction("屏幕摘要", ShadowViolet) { vm.universalReadScreen(true) }
                CenterAction(if (vm.recordingDemo) "停止宏录制" else "开始宏录制", ShadowAmber) { vm.universalStartOrStopMacro() }
                CenterAction("原生五脏六腑自检", ShadowGreen) { vm.embodimentSelfCheck() }
                CenterAction(if (vm.handsFreeOn) "连续对话·开" else "连续对话", ShadowCyan) { vm.toggleHandsFree() }
            }
            if (vm.embodimentSelfCheckText.isNotBlank() && vm.embodimentSelfCheckText != "原生五脏六腑待自检") {
                Text(
                    vm.embodimentSelfCheckText,
                    color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (vm.a11ySelfRepairText.isNotBlank()) {
                Text(
                    vm.a11ySelfRepairText,
                    color = ShadowAmber, fontSize = 9.sp, lineHeight = 13.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (vm.axSnapshotNote.isNotBlank()) {
                Text(
                    "AX 快照（编号 ref）：\n${vm.axSnapshotNote}",
                    color = ShadowMuted, fontSize = 8.5.sp, lineHeight = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "手机本机：Android 无障碍 / 纯手写传统像素 OCR / TTS / 蓝牙 HID。电脑端：生成一次性已签名代理（Windows UIA、macOS AX、Linux AT-SPI）。iOS 明确不支持系统级读屏控制。",
                color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
            )
            Spacer(Modifier.height(8.dp))

            statuses.forEach { status ->
                ModuleCardWithStatus(status) {
                    when (status.module) {
                        A11yModule.SEMANTIC_TREE -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CenterAction("读取界面树", ShadowCyan) { vm.universalReadScreen(false) }
                            CenterAction("全端自检", ShadowGreen) { vm.universalSelfCheck() }
                        }
                        A11yModule.READ_ALOUD -> Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CenterAction("全屏朗读", ShadowCyan) { vm.universalReadScreen(false) }
                            CenterAction("摘要播报", ShadowViolet) { vm.universalReadScreen(true) }
                            CenterAction("随选朗读", ShadowGreen) { vm.universalReadScreen(false) }
                        }
                        A11yModule.KEYBOARD_POINTER -> Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CenterAction("验证 Ctrl+Shift+T", ShadowCyan) { vm.universalPreviewKeyCombo() }
                            CenterAction("验证贝塞尔滑动", ShadowGreen) { vm.universalPreviewPointer() }
                        }
                        A11yModule.SWITCH_MACRO -> Column {
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                CenterAction(if (vm.recordingDemo) "停止并保存宏" else "开始宏录制", ShadowAmber) { vm.universalStartOrStopMacro() }
                                CenterAction("启动开关扫描", ShadowCyan) { vm.universalStartSwitchScan() }
                                CenterAction("下一个开关", ShadowViolet) { vm.universalScanNext() }
                                CenterAction("触发当前", ShadowGreen) { vm.universalScanTrigger() }
                            }
                            if (vm.universalScanItems.isNotEmpty()) {
                                val current = vm.universalScanItems.getOrNull(vm.universalScanIndex)
                                Text(
                                    "开关扫描：${vm.universalScanIndex + 1}/${vm.universalScanItems.size} · 当前 ${current ?: "未选中"}",
                                    color = ShadowCyan, fontSize = 9.5.sp,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }
                        A11yModule.AUDIO_CAPTION -> Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CenterAction("启动字幕管线", ShadowCyan) { vm.universalStartCaption() }
                            CenterAction("字幕/状态自检", ShadowViolet) { vm.universalCheckCaption() }
                        }
                        A11yModule.CROSS_DEVICE_BRIDGE -> Column {
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                CenterAction("Windows 代理", ShadowCyan) { vm.universalGenerateAgent(BridgeOs.WINDOWS) }
                                CenterAction("macOS 代理", ShadowViolet) { vm.universalGenerateAgent(BridgeOs.MACOS) }
                                CenterAction("Linux 代理", ShadowGreen) { vm.universalGenerateAgent(BridgeOs.LINUX) }
                            }
                            if (vm.universalAgentScript.isNotBlank()) {
                                Text(
                                    "已生成 ${vm.universalAgentOs?.label.orEmpty()} 代理（${vm.universalAgentScript.length} 字符），已复制到剪贴板；配对码：${vm.universalPairingToken}",
                                    color = ShadowCyan, fontSize = 9.5.sp, lineHeight = 14.sp,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 180.dp)
                                        .padding(top = 4.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF111827))
                                        .border(1.dp, ShadowCyan.copy(alpha = 0.2f), RoundedCornerShape(8.dp))
                                ) {
                                    Text(
                                        vm.universalAgentScript,
                                        color = ShadowMuted,
                                        fontSize = 8.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        lineHeight = 12.sp,
                                        modifier = Modifier.padding(8.dp).verticalScroll(rememberScrollState())
                                    )
                                }
                                Text(
                                    "安全：未签名或指纹变化必须二次确认；含转账/删库/关机/未签名接入的远程指令需展示详情并二次确认。",
                                    color = ShadowAmber, fontSize = 9.5.sp, lineHeight = 14.sp,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            if (vm.universalA11yResult.isNotBlank()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ShadowSurfaceHigh.copy(alpha = 0.7f))
                        .border(1.dp, ShadowCyan.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                        .padding(10.dp)
                ) {
                    Text("引擎回执", color = ShadowCyan, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(3.dp))
                    Text(vm.universalA11yResult, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                }
                Spacer(Modifier.height(6.dp))
            }
            if (vm.universalA11yNote.isNotBlank()) {
                Text(
                    "备注：${vm.universalA11yNote}",
                    color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
                )
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun ModuleCardWithStatus(status: A11yModuleStatus, content: @Composable () -> Unit) {
    val (color, label) = when (status.state) {
        A11yModuleState.READY -> ShadowGreen to "已就绪"
        A11yModuleState.NEEDS_PERMISSION -> ShadowAmber to "需授权"
        A11yModuleState.NEEDS_MODEL -> ShadowAmber to "需本地声学增强"
        A11yModuleState.DEGRADED -> ShadowCyan to "降级可用"
        A11yModuleState.UNSUPPORTED -> ShadowRed to "不支持"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ShadowSurfaceHigh.copy(alpha = 0.62f))
            .border(1.dp, color.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(status.module.label, color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(3.dp))
        Text(status.detail, color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp)
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@Composable
private fun CenterAction(label: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(label, color = color, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
    }
}
