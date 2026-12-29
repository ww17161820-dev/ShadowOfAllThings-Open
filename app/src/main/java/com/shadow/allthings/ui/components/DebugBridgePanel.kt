package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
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

/** 调试开启期间全局顶部固定监控条：实时播报远端动作 + 醒目红色秒断按钮。 */
@Composable
fun DebugBridgeMonitorBar(vm: ShadowViewModel, modifier: Modifier = Modifier) {
    if (!vm.debugActive) return
    // v5.2.4：默认收起成一行细条，避免盖住顶部页签（真机远程接管时点不进「视觉」页）
    val expanded = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val latest = vm.debugActivityText.lineSequence().lastOrNull().orEmpty().ifBlank { "· 等待远端体检动作" }
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(ShadowRed.copy(alpha = 0.18f))
            .border(1.dp, ShadowRed.copy(alpha = 0.75f), RoundedCornerShape(10.dp))
            .clickable { expanded.value = !expanded.value }
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("调试中", color = ShadowRed, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
            Text(
                if (expanded.value) " · 实时动作流水条（点此收起）" else " · ${latest.take(28)}",
                color = ShadowMuted, fontSize = 8.5.sp, maxLines = 1,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
            )
            Text("${vm.debugRemainingSec}s", color = ShadowAmber, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        if (expanded.value) {
            Text(latest.take(96), color = ShadowMuted, fontSize = 8.5.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.padding(top = 2.dp))
            DebugRedButton("立即吊销并断开") { vm.revokeDebugChannel() }
        }
    }
}

/** “＋全部功能 → 系统总控与安全 → 真机远程调试密钥”完整面板。 */
@Composable
fun DebugBridgeSecuritySection(vm: ShadowViewModel) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (vm.debugCardVisible || vm.debugActive) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ShadowRed.copy(alpha = 0.10f))
                    .border(1.dp, ShadowRed.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("临时加密调试通道", color = ShadowRed, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text("剩余 ${vm.debugRemainingSec}s", color = ShadowAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.padding(top = 3.dp))
                Text("通道模式：${vm.debugMode.ifBlank { "—" }}", color = ShadowCyan, fontSize = 9.5.sp)
                Text("通道链接：${vm.debugLink.ifBlank { "—" }}", color = ShadowGreen, fontSize = 9.5.sp)
                Text("一次性钥匙：${vm.debugKey.ifBlank { "已销毁" }}", color = ShadowAmber, fontSize = 9.5.sp)
                Text("默认 30 分钟自动销毁；到期或手动秒断后链接与钥匙立即作废。", color = ShadowMuted, fontSize = 8.5.sp, modifier = Modifier.padding(top = 2.dp))
                Row(modifier = Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    DebugActionButton("复制全部", ShadowCyan) { vm.copyDebugCard() }
                    Spacer(Modifier.width(6.dp))
                    DebugRedButton("立即吊销并断开") { vm.revokeDebugChannel() }
                }
                Spacer(Modifier.padding(top = 5.dp))
                Text("正在调试监控中 · 实时动作流水条", color = ShadowRed, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                Text(vm.debugActivityText.ifBlank { "· 暂无远端动作" }, color = ShadowMuted, fontSize = 8.5.sp, lineHeight = 12.sp)
                if (vm.debugLiveNote.isNotBlank()) {
                    Text(vm.debugLiveNote, color = ShadowGreen, fontSize = 8.5.sp, modifier = Modifier.padding(top = 2.dp))
                }
                Text("审计记录 ${vm.debugAuditCount} 条 · ${vm.debugLastNote}", color = ShadowMuted, fontSize = 8.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.padding(top = 6.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(ShadowSurfaceHigh.copy(alpha = 0.65f))
                .padding(10.dp)
        ) {
            Text("真机远程调试密钥 · 使用说明", color = ShadowCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.padding(top = 3.dp))
            Text(
                "点击【一键生成调试通道与钥匙】后弹出可复制的完整卡片：专属通道链接 + 64 位一次性随机钥匙 shd_dbg_... + 倒计时（默认 30 分钟自动销毁）。\n" +
                    "云端开发工具持有效链接与钥匙可进入《万物之影》内部体检室：读取语音耳朵/嘴巴、对话大脑、无障碍、屏幕视觉、传感器等全器官状态与报错日志，发起真机自检，并下发热更新参数/技能规则补丁（音量、语速、引擎、听写灵敏度、静音打断阈值、抓帧频率、点击滑动偏移、技能步骤/验签/重试规则），手机当场保存并 0 秒热生效，无需重新打包。\n" +
                    "铁血门禁：全面解绑接管——《万物之影》应用内与正常聊天软件（点按/滑动/输入/发消息/语音对答/无障碍/视觉/技能/诊断/热修复/正常聊天全部放开）；仅锁死手机支付/转账/银行卡/密码，代码底层直接 403 拒绝并写入审计日志。\n" +
                    "5G/Wi-Fi 可达：默认通过内置公网加密中继，手机只做 HTTPS 出站，请求/响应全程端到端 AES-256-GCM 加密，中继只转发密文帧、看不到体检室内容；也支持在设置中填写自有反向中继主机/端口/公开地址来优先使用自有中继。",
                color = ShadowMuted, fontSize = 8.8.sp, lineHeight = 13.sp
            )
        }
    }
}

@Composable
private fun DebugActionButton(label: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Text(
        label,
        color = color,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp)
    )
}

@Composable
private fun DebugRedButton(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = ShadowRed,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ShadowRed.copy(alpha = 0.20f))
            .border(1.dp, ShadowRed.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp)
    )
}
