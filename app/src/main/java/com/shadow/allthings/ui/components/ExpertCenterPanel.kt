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
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 万物专家中心（v5.5.0-minimal，极简风）。
 *
 * 只有四块：搜索框 + 筛选标签 + 结果卡片 + 详情 / 专家团。
 * 卡片如实标注：来源资产、质量等级、真实能力绑定、离线/联网、风险等级；
 * 未命中就返回空并直说，不编造专家；所有外部动作停在「待你确认」。
 */
@Composable
fun ExpertCenterPanel(vm: ShadowViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val appRuntime = com.shadow.allthings.ui.LocalShadowRuntime.current
    val repo = remember { ExpertCenterRepository(context.applicationContext, appRuntime) }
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
    // 专家工作台：选中的画像在这里输入任务 → 绑定的真实本地执行器 → 真实回执
    var workbenchEntry by remember { mutableStateOf<ExpertEntry?>(null) }
    var workbenchInput by remember { mutableStateOf("") }
    var workbenchBusy by remember { mutableStateOf(false) }
    var workbenchOutcome by remember { mutableStateOf<com.shadow.allthings.core.expert.ExpertWorkbench.Outcome?>(null) }
    // 全体专家大会诊（博士议会圆桌）：真实调用本机会诊引擎，不接云端
    var councilOpen by remember { mutableStateOf(false) }
    var councilQ by remember { mutableStateOf("") }
    var councilBusy by remember { mutableStateOf(false) }
    var councilOut by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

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
            .background(Color(0xFF1E2126))
            .verticalScroll(rememberScrollState())
            .padding(14.dp)
    ) {
        // 顶栏
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("万物专家中心", color = ShadowCyan, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(
                    stats?.let { "${it.totalProfiles} 个画像 · 全部绑定真实能力 · ${it.teams} 个专家团" }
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
            shape = RoundedCornerShape(0.dp),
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
            SmallPill("全体专家大会诊", ShadowViolet) {
                councilOpen = true
                councilOut = ""
            }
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
                    .clip(RoundedCornerShape(0.dp))
                    .background(Color(0xFF1E2126))
                    .border(1.dp, ShadowCyan.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                Text(entry.name, color = ShadowCyan, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(entry.cardSummary(), color = ShadowMuted, fontSize = 10.sp, lineHeight = 14.sp)
                Spacer(Modifier.height(6.dp))
                DetailLine("来源资产", "${entry.sourceAsset}（原始 id：${entry.rawId}）")
                DetailLine("质量等级", entry.quality.label)
                DetailLine("真实能力绑定", entry.bindingLabel)
                DetailLine("执行能力", if (entry.executable) "工作台可调用绑定的真实本地执行器" else "工作台按绑定真实执行：${entry.bindingLabel}")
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
                val officialBriefs = remember(entry.id) { repo.officialBrief(entry.name) }
                if (officialBriefs.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("官方依据（${officialBriefs.size} 条，来自只读镜像原文）", color = ShadowGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    officialBriefs.forEach { brief ->
                        Spacer(Modifier.height(4.dp))
                        Text("${brief.name}　${brief.code}", color = ShadowCyan, fontSize = 10.sp)
                        Text(brief.description, color = ShadowMuted, fontSize = 10.sp, lineHeight = 14.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallPill("进工作台干活", ShadowGreen) {
                        if (!entry.bound) {
                            note = "「${entry.name}」未绑定真实能力，工作台不会执行"
                        } else {
                            detail = null
                            workbenchEntry = entry
                            workbenchInput = ""
                            workbenchOutcome = null
                        }
                    }
                    SmallPill(if (repo.isFavorite(entry.id)) "取消收藏" else "收藏", ShadowAmber) {
                        repo.toggleFavorite(entry.id)
                        refreshTick++
                    }
                    SmallPill("关闭", ShadowMuted) { detail = null }
                }
            }
        }
    }

    // 全体专家大会诊弹窗：7 学科议员 + 4 特别席位，真实调用 DoctorCouncilEngine
    if (councilOpen) {
        Dialog(onDismissRequest = { if (!councilBusy) councilOpen = false }) {
            Column(
                Modifier
                    .fillMaxWidth(0.94f)
                    .clip(RoundedCornerShape(0.dp))
                    .background(Color(0xFF1E2126))
                    .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                Text("全体专家大会诊", color = ShadowViolet, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(
                    "全体专家以议员身份入席：按议题从 24,584 位画像全库召回，每位用自己绑定的真实执行器实跑出回执陈述" +
                        "（立场/证据/明确不知道/置信度）；魔鬼代言人 / 跨学科翻译官 / 伦理安全议员 / 主持元魂 4 特别席位交叉拆台收敛。",
                    color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = councilQ,
                    onValueChange = { councilQ = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("输入要会诊的问题，如：长期熬夜如何兼顾效率与健康", fontSize = 9.sp) },
                    maxLines = 3,
                    shape = RoundedCornerShape(0.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = ShadowSurfaceHigh,
                        unfocusedContainerColor = ShadowSurfaceHigh,
                        focusedIndicatorColor = ShadowViolet.copy(alpha = 0.5f),
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = ShadowCyan
                    )
                )
                Spacer(Modifier.height(8.dp))
                if (councilOut.isNotBlank()) {
                    SimpleCard("会诊纪要（全体专家）", councilOut, ShadowViolet)
                    Spacer(Modifier.height(6.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallPill(if (councilBusy) "会诊中…" else "召开 全体专家大会诊", ShadowViolet) {
                        if (councilBusy) return@SmallPill
                        val q = councilQ.trim().ifBlank { "请分析：长期熬夜后如何兼顾工作效率与健康？需要跨学科视角与可执行方案。" }
                        councilBusy = true
                        councilOut = ""
                        scope.launch {
                            val text = withContext(Dispatchers.IO) {
                                runCatching {
                                    val o = repo.runGrandConsultation(q)
                                    o.render()
                                }.getOrElse { "会诊引擎异常：${it.javaClass.simpleName}: ${it.message.orEmpty().take(80)}" }
                            }
                            councilOut = text
                            councilBusy = false
                        }
                    }
                    SmallPill("关闭", ShadowMuted) { if (!councilBusy) councilOpen = false }
                }
            }
        }
    }

    // 专家工作台弹窗：输入的活直接交给该专家绑定的真实本地执行器，回执原样展示
    workbenchEntry?.let { entry ->
        Dialog(onDismissRequest = { if (!workbenchBusy) workbenchEntry = null }) {
            Column(
                Modifier
                    .fillMaxWidth(0.94f)
                    .clip(RoundedCornerShape(0.dp))
                    .background(Color(0xFF1E2126))
                    .border(1.dp, ShadowGreen.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                Text("专家工作台 · ${entry.name}", color = ShadowGreen, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text("绑定的真实能力：${entry.bindingLabel}", color = ShadowCyan, fontSize = 10.sp, lineHeight = 14.sp)
                Text(
                    "输入任务后在本机执行器真实运行；失败、缺权限、资料型内容都会如实说明，不伪造已执行。",
                    color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = workbenchInput,
                    onValueChange = { workbenchInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(
                            when (entry.binding.kind) {
                                com.shadow.allthings.core.expert.ExpertBindingKind.DISCIPLINE_ENGINE ->
                                    "输入公式/学科问题，留空则给该学科概览"
                                com.shadow.allthings.core.expert.ExpertBindingKind.TOOL -> "工具参数（留空用默认）"
                                com.shadow.allthings.core.expert.ExpertBindingKind.CAPABILITY -> "可留空直接跑能力自检"
                                else -> "输入任务，如：检查/整理/生成…（留空按默认参数执行）"
                            },
                            fontSize = 9.sp
                        )
                    },
                    maxLines = 3,
                    shape = RoundedCornerShape(0.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = ShadowSurfaceHigh,
                        unfocusedContainerColor = ShadowSurfaceHigh,
                        focusedIndicatorColor = ShadowGreen.copy(alpha = 0.5f),
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = ShadowCyan
                    )
                )
                Spacer(Modifier.height(8.dp))
                workbenchOutcome?.let { o ->
                    SimpleCard(
                        if (o.ok) "已执行事实" else "未执行成功",
                        o.render(),
                        if (o.ok) ShadowGreen else ShadowAmber
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallPill(if (workbenchBusy) "执行中…" else "执行（本地真实运行）", ShadowGreen) {
                        if (workbenchBusy) return@SmallPill
                        workbenchBusy = true
                        workbenchOutcome = null
                        scope.launch {
                            val out = withContext(Dispatchers.IO) {
                                runCatching { repo.runWorkbench(entry, workbenchInput) }.getOrElse {
                                    com.shadow.allthings.core.expert.ExpertWorkbench.Outcome(
                                        false, "工作台异常",
                                        "${it.javaClass.simpleName}: ${it.message.orEmpty().take(100)}",
                                        com.shadow.allthings.core.expert.ExpertEvidence.UNVERIFIED
                                    )
                                }
                            }
                            workbenchOutcome = out
                            workbenchBusy = false
                        }
                    }
                    SmallPill("关闭", ShadowMuted) { if (!workbenchBusy) workbenchEntry = null }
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
                    .clip(RoundedCornerShape(0.dp))
                    .background(Color(0xFF1E2126))
                    .border(1.dp, ShadowGreen.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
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
                    shape = RoundedCornerShape(0.dp),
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
            .clip(RoundedCornerShape(0.dp))
            .background(Color(0xFF1E2126))
            .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(0.dp))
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
            .clip(RoundedCornerShape(0.dp))
            .background(ShadowSurfaceHigh.copy(alpha = 0.65f))
            .border(1.dp, accent.copy(alpha = 0.2f), RoundedCornerShape(0.dp))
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
            .clip(RoundedCornerShape(0.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(0.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(text, color = color, fontSize = 10.5.sp)
    }
}
