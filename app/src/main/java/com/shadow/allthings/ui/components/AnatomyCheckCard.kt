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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.core.AnatomyArea
import com.shadow.allthings.core.AnatomyItem
import com.shadow.allthings.core.AnatomyReport
import com.shadow.allthings.core.FullAnatomyCheck
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowViolet

/**
 * 第 3 页【连接】置顶 · 全维度解剖体检中心（万物通用版）。
 *
 * 一次真实跑完：九大系统 + 全部能力卡探针 + 24 门学科实算 + 89 项工具连通性 +
 * 沙箱/技能库 + 职业卡 + 1.22GB 知识库检索 + 806MB 专属大脑 + 三级记忆 + 五大页面。
 * 失败项直接给出系统授权页跳转；无线远程入口默认关闭，安全优先。
 */
@Composable
fun AnatomyCheckCard(vm: ShadowViewModel) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.refreshAnatomyLast() }
    val brain = androidx.compose.runtime.remember(vm.hub.revision) {
        FullAnatomyCheck.brainQuick(context)
    }
    val report = vm.anatomyReport
    // 默认收起明细：第 3 页顶部保持紧凑，不遮挡下方 3D 数字孪生与设备列表
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF111827), Color(0xFF111827), Color(0xFF111827)),
                    start = Offset(0f, 0f),
                    end = Offset(1200f, 900f)
                )
            )
            .border(1.dp, ShadowCyan.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🩺", fontSize = 15.sp)
            Spacer(Modifier.width(6.dp))
            Text(
                "全维度解剖体检中心 · 万物通用",
                color = ShadowCyan, fontSize = 13.5.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (brain.weightsReady) ShadowGreen.copy(alpha = 0.16f) else ShadowAmber.copy(alpha = 0.16f))
                    .border(
                        1.dp,
                        if (brain.weightsReady) ShadowGreen.copy(alpha = 0.5f) else ShadowAmber.copy(alpha = 0.5f),
                        RoundedCornerShape(50)
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    brain.label,
                    color = if (brain.weightsReady) ShadowGreen else ShadowAmber,
                    fontSize = 9.sp, fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        // 主按钮：一键全维度解剖体检
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(
                    if (vm.anatomyRunning) {
                        Brush.linearGradient(listOf(ShadowViolet.copy(alpha = 0.20f), ShadowViolet.copy(alpha = 0.20f)))
                    } else {
                        Brush.linearGradient(listOf(ShadowCyan.copy(alpha = 0.28f), ShadowViolet.copy(alpha = 0.22f)))
                    }
                )
                .border(
                    1.dp,
                    if (vm.anatomyRunning) ShadowViolet.copy(alpha = 0.6f) else ShadowCyan.copy(alpha = 0.7f),
                    RoundedCornerShape(12.dp)
                )
                .clickable(enabled = !vm.anatomyRunning) { vm.runFullAnatomyCheck() }
                .padding(vertical = 11.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                if (vm.anatomyRunning) "解剖体检进行中 · 逐项真实探针…" else "▶ 一键全维度解剖体检",
                color = if (vm.anatomyRunning) ShadowViolet else ShadowCyan,
                fontSize = 14.5.sp, fontWeight = FontWeight.Bold
            )
        }
        if (vm.anatomyNote.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                vm.anatomyNote, color = ShadowMuted, fontSize = 9.sp, lineHeight = 12.sp,
                maxLines = 2
            )
        }
        if (report != null) {
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (report.allGreen) ShadowGreen.copy(alpha = 0.18f) else ShadowAmber.copy(alpha = 0.18f))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        if (report.allGreen) "全绿 ${report.green}/${report.total}"
                        else "绿灯 ${report.green}/${report.total} · 待修复 ${report.failed.size}",
                        color = if (report.allGreen) ShadowGreen else ShadowAmber,
                        fontSize = 9.sp, fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text("${report.elapsedMs}ms · ${report.timeLabel()}", color = ShadowMuted, fontSize = 9.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    if (expanded) "收起明细 ▲" else "展开明细 ▼",
                    color = ShadowCyan, fontSize = 9.sp,
                    modifier = Modifier.clickable { expanded = !expanded }
                )
            }
            if (expanded) {
                Spacer(Modifier.height(6.dp))
                AnatomySummary(report)
                val fixes = report.failed
                    .filter { it.fixStepId != null }
                    .distinctBy { it.fixStepId }
                    .take(6)
                if (fixes.isNotEmpty()) {
                    Spacer(Modifier.height(5.dp))
                    Text("待修复（点一下直接跳系统授权页）", color = ShadowAmber, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(3.dp))
                    fixes.forEach { item -> FixRow(item) { id -> vm.openAnatomyFix(id) } }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallPill("一键修权限", ShadowAmber) {
                        // 权限链路整段加安全罩：任何 ROM 异常都不许把体检卡点崩
                        com.shadow.allthings.diagnostics.ErrorCenter
                            .runCatching("AnatomyCheckCard") { vm.startPermissionQueue() }
                            .onFailure { vm.showVoiceHint("权限引导启动失败：${it.message}") }
                    }
                    SmallPill("重跑体检", ShadowCyan) { vm.runFullAnatomyCheck() }
                    SmallPill("语音听报告", ShadowViolet) { vm.speakAnatomyReport() }
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "语音说「开始全面解剖体检」启动 · 手机/平板/车机/电视/电脑通用 · 无线远程入口默认关闭（安全）",
            color = ShadowMuted, fontSize = 8.5.sp, maxLines = 1, lineHeight = 11.sp
        )
    }
}

@Composable
private fun AnatomySummary(report: AnatomyReport) {
    // 总览：全绿 / 待修复
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(if (report.allGreen) ShadowGreen.copy(alpha = 0.18f) else ShadowAmber.copy(alpha = 0.18f))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                if (report.allGreen) "全绿 ${report.green}/${report.total}"
                else "绿灯 ${report.green}/${report.total} · 待修复 ${report.failed.size}",
                color = if (report.allGreen) ShadowGreen else ShadowAmber,
                fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.width(6.dp))
        Text("${report.elapsedMs}ms · ${report.timeLabel()}", color = ShadowMuted, fontSize = 9.sp)
    }
    Spacer(Modifier.height(5.dp))
    AnatomyArea.entries.forEach { area ->
        val list = report.of(area)
        if (list.isEmpty()) return@forEach
        val green = list.count { it.ok }
        val ok = green == list.size
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(5.dp).height(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (ok) ShadowGreen else ShadowRed)
            )
            Spacer(Modifier.width(5.dp))
            Text(area.label, color = if (ok) ShadowMuted else Color(0xFFF3F4F6), fontSize = 9.5.sp, modifier = Modifier.weight(1f))
            Text("$green/${list.size}", color = if (ok) ShadowGreen else ShadowAmber, fontSize = 9.5.sp)
        }
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0xFF111827))
        ) {
            Box(
                Modifier
                    .fillMaxWidth(green.toFloat() / list.size.coerceAtLeast(1))
                    .height(2.dp)
                    .background(if (ok) ShadowGreen.copy(alpha = 0.75f) else ShadowAmber.copy(alpha = 0.75f))
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun FixRow(item: AnatomyItem, onFix: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(ShadowRed.copy(alpha = 0.08f))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${item.label}：${item.status}",
            color = Color(0xFFF3F4F6), fontSize = 9.5.sp,
            modifier = Modifier.weight(1f), maxLines = 1
        )
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(ShadowAmber.copy(alpha = 0.16f))
                .clickable { item.fixStepId?.let(onFix) }
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text("去修复", color = ShadowAmber, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    Spacer(Modifier.height(3.dp))
}

@Composable
private fun SmallPill(text: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}
