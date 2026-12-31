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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.core.CapabilityCard
import com.shadow.allthings.core.CapabilityGroup
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.omni.OmniCapabilityFabric
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet

/**
 * 影子意识主页 35 张独立可视化立体能力卡（默认收起，点「展开 35 卡」查看）：
 * 核心器官 + 黑科技（含 3D 数字生命、24 学科智能实验室），各自独立成卡，带实时绿/灰状态灯、一键开关与【立即测试】。
 */
@Composable
fun CapabilityDeck(vm: ShadowViewModel) {
    val cards = CapabilityRegistry.all
    val active = cards.count { vm.capabilityStates[it.id] ?: it.defaultOn }
    // 5.1.0：跟随全局唯一状态源 version 实时刷新，不再一次性 remember 静态快照
    val fabric = remember(vm.hub.revision) { runCatching { OmniCapabilityFabric.status() }.getOrNull() }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        ShadowSurfaceHigh.copy(alpha = 0.95f),
                        Color(0xFF1E2126).copy(alpha = 0.95f)
                    )
                )
            )
            .border(1.dp, ShadowCyan.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "影子意识 · 立体能力矩阵",
                    color = ShadowCyan, fontSize = 12.5.sp, fontWeight = FontWeight.Bold
                )
                Text(
                    "${cards.size} 张独立卡 · 核心器官 ${CapabilityRegistry.coreCount} + 黑科技 ${CapabilityRegistry.blackTechCount} · 绿灯 $active/${cards.size}",
                    color = ShadowMuted, fontSize = 10.5.sp
                )
                Text(
                    "数字人 ${fabric?.digitalOrgans ?: 0}/6 器官（健康 ${fabric?.organsHealthy ?: 0}）· 拟人语音 ${if (fabric?.voiceReady == true) "就绪" else "待命"} · 十万金标入口：首页「金标自检」或「＋全部功能 → 数字人 · 语音 · 金标」",
                    color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 13.sp
                )
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(ShadowCyan.copy(alpha = 0.12f))
                    .border(1.dp, ShadowCyan.copy(alpha = 0.35f), RoundedCornerShape(50))
                    .clickable { vm.capabilityDeckExpanded = !vm.capabilityDeckExpanded }
                    .semantics {
                        contentDescription = if (vm.capabilityDeckExpanded) "收起全部能力卡" else "展开全部 ${cards.size} 张能力卡"
                    }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    if (vm.capabilityDeckExpanded) "收起" else "展开 ${cards.size} 卡",
                    color = ShadowCyan, fontSize = 11.sp, fontWeight = FontWeight.Medium
                )
            }
        }
        if (!vm.capabilityDeckExpanded) return@Column
        Spacer(Modifier.height(8.dp))
        CapabilityGroup.entries.forEach { group ->
            val groupCards = cards.filter { it.group == group }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.width(6.dp).height(6.dp).clip(CircleShape)
                        .background(if (group == CapabilityGroup.CORE) ShadowCyan else ShadowViolet)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    "${group.label} · ${groupCards.size} 张",
                    color = if (group == CapabilityGroup.CORE) ShadowCyan else ShadowViolet,
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.height(5.dp))
            groupCards.chunked(2).forEach { pair ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    pair.forEach { card ->
                        CapabilityCardView(
                            card = card,
                            on = vm.capabilityStates[card.id] ?: card.defaultOn,
                            testing = vm.capabilityTestingId == card.id,
                            note = vm.capabilityNotes[card.id],
                            onToggle = { vm.toggleCapability(card.id) },
                            onTest = { vm.testCapability(card.id) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(5.dp))
            }
        }
    }
}

@Composable
private fun CapabilityCardView(
    card: CapabilityCard,
    on: Boolean,
    testing: Boolean,
    note: String?,
    onToggle: () -> Unit,
    onTest: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = if (card.group == CapabilityGroup.CORE) ShadowCyan else ShadowViolet
    val status = if (on) ShadowGreen else Color(0xFF9BA1A9)
    Column(
        modifier
            .semantics {
                contentDescription = "能力卡 ${card.title}，${if (on) "已启用" else "已关闭"}"
            }
            .clip(RoundedCornerShape(11.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        if (on) accent.copy(alpha = 0.13f) else Color(0xFF1E2126),
                        Color(0xFF1E2126)
                    )
                )
            )
            .border(
                1.dp,
                (if (on) accent else Color(0xFFF2F3F5)).copy(alpha = if (on) 0.45f else 0.8f),
                RoundedCornerShape(11.dp)
            )
            .padding(7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(7.dp).height(7.dp).clip(CircleShape).background(status)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                "${card.index.toString().padStart(2, '0')} ${card.title}",
                color = if (on) Color(0xFFF2F3F5) else ShadowMuted,
                fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            card.subtitle,
            color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 13.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(status.copy(alpha = 0.16f))
                    .border(1.dp, status.copy(alpha = 0.55f), RoundedCornerShape(50))
                    .clickable { onToggle() }
                    .semantics { contentDescription = "开关 ${card.title}，当前${if (on) "已启用" else "已关闭"}" }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(if (on) "已启用" else "已关闭", color = status, fontSize = 9.5.sp)
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(accent.copy(alpha = 0.14f))
                    .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .clickable { onTest() }
                    .semantics { contentDescription = "立即测试 ${card.title}" }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(if (testing) "测试中…" else "立即测试", color = accent, fontSize = 9.5.sp)
            }
        }
        if (!note.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                note, color = if (note.startsWith("✓")) ShadowGreen else ShadowMuted,
                fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis
            )
        }
    }
}
