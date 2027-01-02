package com.shadow.allthings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.ui.components.ApexQuickPills
import com.shadow.allthings.ui.components.CouncilRoundtableContent
import com.shadow.allthings.ui.components.CrossPageStatusStrip
import com.shadow.allthings.ui.components.ExpertCenterPanel
import com.shadow.allthings.ui.components.FunctionCenterPanel
import com.shadow.allthings.ui.components.TerminalWindow
import com.shadow.allthings.ui.components.UniversalA11yCenter
import com.shadow.allthings.ui.components.WorldLivingPanel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowHairline
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowText
import com.shadow.allthings.ui.theme.ShadowViolet
import com.shadow.allthings.ui.theme.ShadowVoid
import com.shadow.feature.subject.SubjectScreen

/**
 * 批次 F4：app 侧路由壳。
 * 把注入的单一 UiState、动作实现（ViewModel 实现 SubjectActions）与跨页唯一状态条 /
 * 议会圆桌 / 终端小窗 / 通话条 / 世界活体面板 / 快捷入口 / 专家中心 / 无障碍中心 /
 * 全部功能面板 / 专家选择器接到 :feature:subject，页面模块本身不反向依赖 app。
 */
@Composable
fun SubjectRoute(vm: ShadowViewModel) {
    SubjectScreen(
        state = vm.subjectUiState,
        actions = vm,
        statusStrip = { CrossPageStatusStrip(vm, "home") },
        councilRoundtable = { initialShowCatalog ->
            CouncilRoundtableContent(
                vm = vm,
                modifier = Modifier.fillMaxWidth().weight(1f),
                initialShowCatalog = initialShowCatalog
            )
        },
        terminalWindow = { TerminalWindow(Modifier.fillMaxWidth()) },
        callStrip = { CallAgentStrip(vm) },
        worldLivingPanel = { WorldLivingPanel(vm, inlineCouncil = true) },
        apexQuickPills = { onOpenCatalog, onOpenAutobiography, onOpenDigital ->
            ApexQuickPills(
                vm = vm,
                onOpenCatalog = onOpenCatalog,
                onOpenAutobiography = onOpenAutobiography,
                onOpenDigital = onOpenDigital
            )
        },
        expertCenter = { ExpertCenterPanel(vm) { vm.closeExpertCenter() } },
        universalA11y = { UniversalA11yCenter(vm) { vm.closeUniversalA11yCenter() } },
        functionCenter = { selected, onSelect, onClose ->
            FunctionCenterPanel(vm = vm, selected = selected, onSelect = onSelect, onClose = onClose)
        },
        expertPicker = { ExpertPickerDialog(vm) }
    )
}

@Composable
private fun CallAgentStrip(vm: ShadowViewModel) {
    val callTick = vm.callUiTick
    val callState = vm.callAgent.state
    if (callTick >= 0 && ((callState != com.shadow.allthings.voice.AutonomousVoiceCallAgent.CallState.IDLE &&
            callState != com.shadow.allthings.voice.AutonomousVoiceCallAgent.CallState.ENDED) ||
            vm.callSafetyMute != null)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("📞 通话代聊 · ${callState.name}", color = ShadowAmber, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(
                    if (vm.callSafetyMute != null) "安全红线：${vm.callSafetyMute}" else "机主授权启动",
                    color = if (vm.callSafetyMute != null) ShadowRed else ShadowMuted,
                    fontSize = 10.sp
                )
            }
            if (vm.callSafetyMute != null) {
                Text("检测到敏感事项，已紧急静音。请点「确认继续」或「接管」亲自确认。", color = ShadowRed, fontSize = 10.sp)
            }
            vm.callAgent.subtitles().takeLast(5).forEach { sub ->
                val who = when (sub.speaker) {
                    com.shadow.allthings.voice.AutonomousVoiceCallAgent.Speaker.REMOTE -> "对方"
                    com.shadow.allthings.voice.AutonomousVoiceCallAgent.Speaker.LOCAL -> "主人"
                    com.shadow.allthings.voice.AutonomousVoiceCallAgent.Speaker.ASSISTANT -> "博士"
                    else -> "系统"
                }
                Text("$who：${sub.text}", color = if (sub.sensitive) ShadowRed else ShadowMuted, fontSize = 10.sp, maxLines = 2)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                Text("接管", color = ShadowCyan, fontSize = 11.sp,
                    modifier = Modifier.clickable { vm.takeoverCall() })
                if (vm.callSafetyMute != null) {
                    Text("确认继续", color = ShadowGreen, fontSize = 11.sp,
                        modifier = Modifier.clickable { vm.confirmCallContinue() })
                }
                Text("结束通话", color = ShadowRed, fontSize = 11.sp,
                    modifier = Modifier.clickable { vm.endCall() })
            }
        }
    }
}

@Composable
private fun ExpertPickerDialog(vm: ShadowViewModel) {
    if (!vm.expertPickerOpen) return
    androidx.compose.ui.window.Dialog(onDismissRequest = { vm.expertPickerOpen = false }) {
        var q by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
        var results by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf(vm.searchExpertsForPicker(""))
        }
        Column(
            Modifier
                .fillMaxWidth(0.94f)
                .background(ShadowVoid)
                .padding(14.dp)
        ) {
            Text("召唤专家进对话", color = ShadowText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = q,
                onValueChange = {
                    q = it
                    results = vm.searchExpertsForPicker(it)
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("搜专家 / 职业 / 技能 / 学科", fontSize = 10.sp) },
                singleLine = true,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowVoid,
                    unfocusedContainerColor = ShadowVoid,
                    focusedIndicatorColor = ShadowHairline,
                    unfocusedIndicatorColor = ShadowHairline,
                    cursorColor = ShadowCyan
                )
            )
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (results.isEmpty()) {
                    Text("没有命中，换个关键词。", color = ShadowMuted, fontSize = 10.sp)
                } else {
                    results.forEach { e ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { vm.pinExpert(e) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(e.name, color = Color(0xFFF2F3F5), fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    e.bindingLabel + " · " + (if (e.offline) "离线可用" else "需联网"),
                                    color = ShadowMuted, fontSize = 9.sp, maxLines = 1
                                )
                            }
                            Text("召唤", color = ShadowViolet, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text("关闭", color = ShadowMuted, fontSize = 12.sp,
                modifier = Modifier.clickable { vm.expertPickerOpen = false })
        }
    }
}
