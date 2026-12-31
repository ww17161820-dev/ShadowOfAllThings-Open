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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shadow.allthings.core.expert.ExpertCatalogStats
import com.shadow.allthings.core.expert.ExpertCenterRepository
import com.shadow.allthings.core.expert.ExpertEntry
import com.shadow.allthings.core.expert.ExpertFamily
import com.shadow.allthings.core.expert.ExpertSearchHit
import com.shadow.allthings.core.expert.ExpertSourceKind
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 万物专家中心（v5.4.0-universal，极简风）。
 *
 * 只有四块：搜索框 + 筛选标签 + 结果卡片 + 详情 / 专家团。
 * 卡片如实标注：来源资产、质量等级、执行型/顾问型、离线/联网、风险等级；
 * 未命中就返回空并直说，不编造专家；所有外部动作停在「待你确认」。
 */
@Composable
fun ExpertCenterPanel(vm: ShadowViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val repo = remember { ExpertCenterRepository(context.applicationContext) }
    var stats by remember { mutableStateOf<ExpertCatalogStats?>(null) }
    var query by remember { mutableStateOf(vm.expertCenterQuery) }
    var mode by remember { mutableStateOf("all") }
    var results by remember { mutableStateOf<List<ExpertSearchHit>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var detail by remember { mutableStateOf<ExpertEntry?>(null) }
    var teamGoal by remember { mutableStateOf("") }
    var teamDialog by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) {
        loading = true
        val s = withContext(Dispatchers.IO) {
            runCatching { repo.catalog().stats() }.getOrNull()
        }
        stats = s
        loading = false
    }

    LaunchedEffect(query, mode, refreshTick, stats) {
        if (stats == null) return@LaunchedEffect
        loading = true
        results = withContext(Dispatchers.IO) {
            runCatching {
                val c = repo.catalog()
                when (mode) {
                    "fav" -> repo.favorites().mapNotNull { c.find(it) }.map { ExpertSearchHit(it, 0.0, "favorite") }
                    "recent" -> repo.recent().mapNotNull { c.find(it) }.map { ExpertSearchHit(it, 0.0, "recent") }
                    "func" -> if (query.isBlank()) {
                        c.searchResident("", limit = 40).filter {
                            it.entry.sourceKind == ExpertSourceKind.CAPABILITY ||
                                it.entry.sourceKind == ExpertSourceKind.TOOL
                        }
                    } else {
                        c.routeFunctional(query, 12).map { ExpertSearchHit(it, 0.0, "route") }
                    }
                    "team" -> c.teams.mapNotNull { t ->
                        c.find(t.leadId)?.let { ExpertSearchHit(it, 0.0, "team:${t.name}") }
                    }
                    else -> c.search(query, limit = 30)
                }
            }.getOrDefault(emptyList())
        }
        loading = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xF4070A14))
            .verticalScroll(rememberScrollState())
            .padding(14.dp)
    ) {
        // 顶栏
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("万物专家中心", color = ShadowCyan, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(
                    stats?.let { "${it.totalProfiles} 个画像 · ${it.functionalBound} 个功能专家 · ${it.teams} 个专家团" }
                        ?: "正在加载本地目录…",
                    color = ShadowMuted, fontSize = 10.sp
                )
            }
            SmallPill("返回", ShadowViolet) { onClose() }
        }
        Spacer(Modifier.height(8.dp))

        // 搜索框（极简：一个输入框）
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("搜索专家 / 功能 / 职业 / 技能，如 测试、数据、法律、Android", fontSize = 9.sp) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = ShadowSurfaceHigh,
                unfocusedContainerColor = ShadowSurfaceHigh,
                focusedIndicatorColor = ShadowCyan.copy(alpha = 0.5f),
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = ShadowCyan
            )
        )
        Spacer(Modifier.height(8.dp))

        // 筛选标签
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "all" to "全部",
                "func" to "功能专家",
                "fav" to "收藏",
                "recent" to "最近",
                "team" to "专家团"
            ).forEach { (id, label) ->
                SmallPill(label, if (mode == id) ShadowCyan else ShadowMuted) { mode = id }
            }
            SmallPill("让专家团干活", ShadowGreen) { teamDialog = true }
        }
        Spacer(Modifier.height(8.dp))

        if (note.isNotBlank()) {
            SimpleCard("提示", note, ShadowAmber)
            Spacer(Modifier.height(6.dp))
        }

        // 专家团报告
        if (vm.expertTeamReport.isNotBlank()) {
            SimpleCard(
                if (vm.expertTeamRunning) "专家团运行中…" else "专家团报告（串行 · 高危动作停在待确认）",
                vm.expertTeamReport,
                ShadowGreen
            )
            Spacer(Modifier.height(6.dp))
        }

        // 统计口径（来源必须写清）
        stats?.let { s ->
            SimpleCard(
                "口径与来源",
                s.sourceLine() + "\n质量分布：" + s.qualityCounts.entries.joinToString(" · ") { "${it.key.label} ${it.value}" } +
                    "\n说明：这些是虚拟专家画像 / 专家视角，不是真人专家；骨架与旧版内容会降权并标注。",
                ShadowViolet
            )
            Spacer(Modifier.height(6.dp))
        }

        if (loading && results.isEmpty()) {
            Text("正在检索本地目录…", color = ShadowMuted, fontSize = 10.sp, modifier = Modifier.padding(vertical = 12.dp))
        } else if (results.isEmpty()) {
            SimpleCard(
                "没有命中",
                if (query.isBlank()) "当前筛选下没有条目；换个标签或直接搜索关键词。" else "本地目录没有足够贴近「$query」的条目，不编造专家。",
                ShadowMuted
            )
        } else {
            results.forEach { hit ->
                ExpertRowCard(
                    entry = hit.entry,
                    matchedBy = hit.matchedBy,
                    favorite = repo.isFavorite(hit.entry.id),
                    onClick = {
                        detail = hit.entry
                        repo.markRecent(hit.entry.id)
                    },
                    onFavorite = {
                        val now = repo.toggleFavorite(hit.entry.id)
                        note = if (now) "已收藏「${hit.entry.name}」" else "已取消收藏「${hit.entry.name}」"
                        refreshTick++
                    }
                )
                Spacer(Modifier.height(6.dp))
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    // 详情弹窗
    detail?.let { entry ->
        Dialog(onDismissRequest = { detail = null }) {
            Column(
                Modifier
                    .fillMaxWidth(0.94f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF0B1020))
                    .border(1.dp, ShadowCyan.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                Text(entry.name, color = ShadowCyan, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(entry.cardSummary(), color = ShadowMuted, fontSize = 10.sp, lineHeight = 14.sp)
                Spacer(Modifier.height(6.dp))
                DetailLine("来源资产", "${entry.sourceAsset}（原始 id：${entry.rawId}）")
                DetailLine("质量等级", entry.quality.label)
                DetailLine("执行能力", if (entry.executable) "可调用白名单工具 / 自检" else "仅顾问建议（不操作手机）")
                DetailLine("联网", if (entry.offline) "完全离线可用" else "需要联网")
                DetailLine("风险等级", entry.risk.label)
                if (entry.allowedToolIds.isNotEmpty()) DetailLine("工具白名单", entry.allowedToolIds.joinToString("、") { "#$it" })
                if (entry.allowedCapabilityIds.isNotEmpty()) DetailLine("能力白名单", entry.allowedCapabilityIds.joinToString("、"))
                DetailLine("知识域", entry.knowledgeScope.joinToString("、"))
                DetailLine("人设", entry.persona)
                DetailLine("方法论", entry.methodology.joinToString("；"))
                DetailLine("示例问题", entry.sampleQuestions.joinToString("；"))
                DetailLine("能力边界", entry.boundary)
                DetailLine("免责声明", entry.disclaimer)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallPill(if (repo.isFavorite(entry.id)) "取消收藏" else "收藏", ShadowAmber) {
                        repo.toggleFavorite(entry.id)
                        refreshTick++
                    }
                    SmallPill("关闭", ShadowMuted) { detail = null }
                }
            }
        }
    }

    // 专家团弹窗（极简：一个目标框 + 开始）
    if (teamDialog) {
        Dialog(onDismissRequest = { teamDialog = false }) {
            Column(
                Modifier
                    .fillMaxWidth(0.94f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF0B1020))
                    .border(1.dp, ShadowGreen.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .padding(14.dp)
            ) {
                Text("让专家团帮我做方案", color = ShadowGreen, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "团长拆解 → 分配专家 → 本地串行执行 → 安全/QA 复核 → 汇总中文报告。本地无真并行，不伪造；外部动作停在待你确认。",
                    color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = teamGoal,
                    onValueChange = { teamGoal = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("目标，如 叫测试专家检查应用 / 帮我写一份内容方案", fontSize = 9.sp) },
                    maxLines = 3,
                    shape = RoundedCornerShape(12.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = ShadowSurfaceHigh,
                        unfocusedContainerColor = ShadowSurfaceHigh,
                        focusedIndicatorColor = ShadowGreen.copy(alpha = 0.5f),
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = ShadowCyan
                    )
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallPill("开始（串行）", ShadowGreen) {
                        val g = teamGoal.trim()
                        if (g.isEmpty()) {
                            note = "请先输入目标，例如：叫测试专家检查应用。"
                        } else {
                            teamDialog = false
                            vm.runExpertTeam(g)
                            note = "已提交专家团任务，结果见上方报告。"
                        }
                    }
                    SmallPill("取消", ShadowMuted) { teamDialog = false }
                }
            }
        }
    }
}

@Composable
private fun ExpertRowCard(
    entry: ExpertEntry,
    matchedBy: String,
    favorite: Boolean,
    onClick: () -> Unit,
    onFavorite: () -> Unit
) {
    val accent = when {
        entry.executable -> ShadowCyan
        entry.risk.label == "高" -> ShadowRed
        else -> ShadowViolet
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0E1222))
            .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.name, color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(if (favorite) "★" else "☆", color = ShadowAmber, fontSize = 13.sp, modifier = Modifier.clickable { onFavorite() })
        }
        Spacer(Modifier.height(3.dp))
        Text(entry.cardSummary(), color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp)
        Spacer(Modifier.height(2.dp))
        Text("命中方式：$matchedBy", color = ShadowMuted.copy(alpha = 0.7f), fontSize = 8.5.sp)
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    if (value.isBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text("$label：", color = ShadowCyan, fontSize = 10.sp, modifier = Modifier.width(66.dp))
        Text(value, color = ShadowMuted, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SimpleCard(title: String, body: String, accent: Color) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ShadowSurfaceHigh.copy(alpha = 0.65f))
            .border(1.dp, accent.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        Text(title, color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        Text(body, color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp)
    }
}

@Composable
private fun SmallPill(text: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(text, color = color, fontSize = 10.5.sp)
    }
}
