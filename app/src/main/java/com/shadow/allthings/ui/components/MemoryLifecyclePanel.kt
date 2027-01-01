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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet

/**
 * 记忆生命周期 + 断点续跑 + 本地 Linux 工作区面板。
 *
 * 三块都是真实闭环：
 *  · 记忆行显示来源/置信度/最后使用，一键遗忘真的删除并清 TTL；
 *  · 未完成任务显示已完成步数，点「继续」从断点步骤真实续跑；
 *  · 本地沙箱按钮真的执行 ls / grep / sha256sum 并回显输出。
 */
@Composable
fun MemoryLifecyclePanel(vm: ShadowViewModel) {
    var expanded by remember { mutableStateOf(false) }
    val rows = vm.memoryPanelRows(if (expanded) 8 else 3)
    val runs = vm.resumableRuns()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(0.dp))
            .background(ShadowSurfaceHigh.copy(alpha = 0.55f))
            .border(1.dp, ShadowViolet.copy(alpha = 0.30f), RoundedCornerShape(0.dp))
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "记忆 · 续跑 · 本地工作区",
                color = ShadowViolet, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            PanelPill(if (expanded) "收起" else "展开全部", ShadowCyan) { expanded = !expanded }
        }
        Spacer(Modifier.height(4.dp))
        Text("四层记忆 ${vm.lifeMemory.all().size} 条 · 可一键遗忘/改写", color = ShadowMuted, fontSize = 9.sp)
        Spacer(Modifier.height(4.dp))
        rows.forEach { record ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    record.panelLine(),
                    color = ShadowMuted, fontSize = 8.5.sp, lineHeight = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(4.dp))
                PanelPill("遗忘", ShadowAmber) { vm.forgetMemoryRow(record.id) }
            }
            Spacer(Modifier.height(3.dp))
        }
        if (rows.isEmpty()) {
            Text("暂无记忆：正常对话或说「记住…」就会写入。", color = ShadowMuted, fontSize = 9.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (runs.isEmpty()) "断点续跑：没有中断的任务" else "断点续跑：${runs.size} 个中断任务",
            color = ShadowGreen, fontSize = 9.sp, fontWeight = FontWeight.Medium
        )
        runs.take(if (expanded) 3 else 1).forEach { run ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    run.render() + "｜已完成 ${run.steps.count { it.status.label == "完成" }}/${run.steps.size} 步",
                    color = ShadowMuted, fontSize = 8.5.sp, lineHeight = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(4.dp))
                PanelPill("继续", ShadowGreen) { vm.resumeInterruptedRun(run.runId) }
            }
            Spacer(Modifier.height(3.dp))
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PanelPill("本地 Linux 沙箱真跑", ShadowCyan) { vm.runVirtualLinuxDemo() }
            PanelPill("整理记忆（TTL 清扫）", ShadowViolet) { vm.sweepMemoryLifecycle() }
        }
    }
}

@Composable
private fun PanelPill(text: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Text(
        text,
        color = color,
        fontSize = 8.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.40f), RoundedCornerShape(0.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp)
    )
}
