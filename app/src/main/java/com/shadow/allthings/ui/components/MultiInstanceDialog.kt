package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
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
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowViolet

/**
 * 隐形虚拟屏多开面板：新建/释放 VirtualDisplay、查看 displayId、跨屏投放、HID 键位预览。
 *
 * 所有结果都以系统返回为准：不支持、未授权、Shizuku 不可用都会如实显示原因。
 */
@Composable
fun MultiInstanceDialog(vm: ShadowViewModel) {
    Dialog(onDismissRequest = { vm.closeMultiInstance() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .height(540.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                .padding(18.dp)
        ) {
            Text("隐形虚拟屏多开", color = ShadowViolet, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(
                "VirtualDisplay 私有通道 + Shizuku 跨屏投放 + 虚拟手柄映射",
                color = ShadowMuted, fontSize = 10.5.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(vm.multiStatusLine(), color = ShadowCyan, fontSize = 11.sp)
            Spacer(Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NumberField("宽", vm.multiDispWidth) { vm.multiDispWidth = it }
                    NumberField("高", vm.multiDispHeight) { vm.multiDispHeight = it }
                    NumberField("DPI", vm.multiDispDpi) { vm.multiDispDpi = it }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("＋ 新建虚拟屏", ShadowViolet) { vm.createMultiInstance() }
                    Pill("申请授权", ShadowAmber) { vm.requestShizuku() }
                    Pill("刷新", ShadowAmber) { vm.refreshMultiInstance() }
                    Pill("全部释放", ShadowRed) { vm.closeAllMultiInstances() }
                }
                Spacer(Modifier.height(6.dp))
                Text(vm.multiNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)

                Spacer(Modifier.height(10.dp))
                Text("目标应用包名（跨屏投放用）", color = ShadowCyan, fontSize = 11.sp)
                OutlinedTextField(
                    value = vm.multiPackage,
                    onValueChange = { vm.multiPackage = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp)
                )
                Spacer(Modifier.height(8.dp))

                if (vm.multiInstances.isEmpty()) {
                    Text("还没有实例。点「新建虚拟屏」后系统返回 displayId 才算成功。", color = ShadowMuted, fontSize = 10.sp)
                } else {
                    vm.multiInstances.forEach { instance ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${instance.name} · display=${instance.displayId} · " +
                                    "${instance.width}x${instance.height}@${instance.dpi}",
                                color = ShadowMuted, fontSize = 10.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Pill("投放", ShadowCyan) { vm.launchMultiPackage(instance.name) }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("虚拟手柄 / 键鼠 HID 映射（1920×1080 预览）", color = ShadowCyan, fontSize = 11.sp)
                Spacer(Modifier.height(3.dp))
                vm.hidPreview().forEach {
                    Text(it, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "注入仍走无障碍手势或 Shizuku 通道；未授权时本表仅为键位预览，" +
                        "钱/库/未签名接入三类动作仍需二次确认。",
                    color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
                )
            }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
    Column(modifier = Modifier.padding(end = 8.dp)) {
        Text(label, color = ShadowMuted, fontSize = 9.5.sp)
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            modifier = Modifier.width(92.dp),
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp)
        )
    }
}

@Composable
private fun Pill(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text,
        color = color,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.12f))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}
