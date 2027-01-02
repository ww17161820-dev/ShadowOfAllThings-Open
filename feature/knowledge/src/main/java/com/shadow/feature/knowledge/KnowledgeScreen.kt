package com.shadow.feature.knowledge

import androidx.compose.ui.graphics.SolidColor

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.OecdTaxonomy
import com.shadow.allthings.ui.components.EmptyState
import com.shadow.allthings.ui.components.GlassCard
import com.shadow.allthings.ui.components.Pill
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun KnowledgeScreen(
    state: KnowledgeUiState,
    actions: KnowledgeActions,
    statusStrip: @Composable () -> Unit = {},
    nebulaCard: @Composable (List<String>, (Int) -> Unit) -> Unit = { _, _ -> },
    moleculeCard: @Composable (String, () -> Unit) -> Unit = { _, _ -> },
    disciplineDialog: @Composable (String, () -> Unit) -> Unit = { _, _ -> },
    evolutionDialog: @Composable (() -> Unit) -> Unit = {}
) {
    val ui = state
    // 第 33 卡：七大知识库分类页内嵌对应学科实验室快捷入口
    var labEngineId by androidx.compose.runtime.remember(ui.library) {
        androidx.compose.runtime.mutableStateOf<String?>(null)
    }
    // v5.6.4：自进化引擎入口（离线=固化，联网=进化）
    var evolutionOpen by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(false)
    }
    // 只订阅唯一权威源：不再本地旁路查询各库条数（旧 liveCounts 已删除）
    Column(Modifier.fillMaxSize()) {
        statusStrip()
        KnowledgeShelfHeader(ui, actions)
        KnowledgeLabStrip(ui, actions) { labEngineId = it }
        KnowledgeSearchRow(ui, actions) { evolutionOpen = true }


        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            // 2.1.0 第 35 卡：知识图谱（57.9 万条知识按学科球面撒点、三维连线）
            item {
                // 2.1.1 P0-1：星云只绑定当前真实检索词条，绝不使用写死的假词条兜底
                val nebulaNodes = ui.results.take(48).map { it.title }
                nebulaCard(nebulaNodes) { index ->
                    nebulaNodes.getOrNull(index)?.let { title ->
                        actions.onKbQueryChange(title)
                        actions.searchKb()
                    }
                }
            }
            item {
                // 2.1.1 P0-1：分子结构模型（绑定 CasEngine/化学式解析结果）
                val formula = ui.query.trim()
                    .takeIf { it.length in 2..24 && it.matches(Regex("^[A-Za-z0-9()]+$")) && it.any { c -> c.isUpperCase() } }
                    ?: "C6H12O6"
                moleculeCard(formula) {
                    actions.onKbQueryChange("$formula 分子结构")
                    actions.searchKb()
                }
            }
            if (ui.results.isEmpty()) {
                item {
                    EmptyState(
                        "${OecdTaxonomy.NO_RECORD}：当前筛选下没有条目。\n" +
                            "可换四阶 / sub_tag，或点右上「蒸馏」从公开主题采集入库。"
                    )
                }
            }
            // 稳定 key：57.9 万条结果滚动/刷新时只复用可见项，避免整表重组掉帧
            items(ui.results, key = { it.id }) { entry ->
                GlassCard(
                    modifier = Modifier.clickable { actions.selectEntry(entry) },
                    accent = ShadowCyan
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                entry.title,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Pill("T${entry.tier}", ShadowViolet)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            entry.content.replace("\n", " ").take(96) + if (entry.content.length > 96) "…" else "",
                            color = ShadowMuted, fontSize = 11.5.sp, lineHeight = 18.sp
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Pill(entry.evidenceLabel, if (entry.verified) ShadowGreen else ShadowAmber)
                            if (entry.pendingAuthority) Pill("待溯源", ShadowAmber)
                            entry.subTags.take(2).forEach { tag -> Pill(tag, ShadowCyan) }
                            entry.tags.take(2).forEach { tag -> Pill("#$tag", ShadowCyan) }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    KnowledgeEntryDialog(ui, actions)

    if (ui.distillOpen) DistillDialog(ui, actions)
    if (evolutionOpen) evolutionDialog { evolutionOpen = false }
    labEngineId?.let { id ->
        disciplineDialog(id) { labEngineId = null }
    }
}

@Composable
private fun DistillDialog(state: KnowledgeUiState, actions: KnowledgeActions) {
    // 批次 E：只读单一不可变 UiState；状态变更走 vm 的事件方法（事件上行）
    val ui = state
    Dialog(onDismissRequest = { if (!ui.distillBusy) actions.closeDistill() }) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowGreen.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                .padding(18.dp)
        ) {
            Text("知识蒸馏闭环", color = ShadowGreen, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "依据 ${ui.library.label} 规划 → 蛛网采集（只发公开主题）→ 蒸馏去重 → " +
                    "无头仿真预检 → ShadowLab 真机复核 → 【可信知识】入库。全程审计留痕。",
                color = ShadowMuted, fontSize = 11.sp, lineHeight = 17.sp
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = ui.distillTopic,
                onValueChange = { actions.onDistillTopicChange(it) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("公开主题，如：试用期 劳动法", fontSize = 12.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowGreen.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            if (ui.distillLines.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .height(200.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    ui.distillLines.forEach {
                        Text(it, color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowGreen.copy(alpha = 0.18f))
                        .clickable { if (!ui.distillBusy) actions.runKnowledgeDistill() }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        if (ui.distillBusy) "蒸馏中…" else "开始蒸馏",
                        color = ShadowGreen, fontSize = 12.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowSurfaceHigh)
                        .clickable { if (!ui.distillBusy) actions.closeDistill() }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) { Text("关闭", color = ShadowMuted, fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun StageChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
            .background(if (selected) ShadowCyan.copy(alpha = 0.16f) else ShadowSurfaceHigh)
            .border(
                1.dp,
                if (selected) ShadowCyan.copy(alpha = 0.5f) else Color(0xFFF2F3F5),
                RoundedCornerShape(0.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Text(text, color = if (selected) ShadowCyan else ShadowMuted, fontSize = 10.5.sp)
    }
}

/**
 * 书架陈列用的一册「书」：馆名 + 既有口径条数。
 * 这里的条数仅是陈列文案（既有事实，硬编码常量），页面顶部「全库口径」仍以 app 侧派生的唯一口径字段为准。
 */
private data class ShelfBook(
    val lib: KnowledgeLibrary,
    val hall: String,
    val countText: String
)

private val ShelfBooks = listOf(
    // 与 KnowledgeLibrary 枚举保持同一顺序：默认馆（排障体系）在最前，避免横滑书架上首屏看不到其他馆
    ShelfBook(KnowledgeLibrary.TROUBLESHOOTING, "排障体系", "1,492"),
    ShelfBook(KnowledgeLibrary.GAME, "游戏策略", "4,965"),
    ShelfBook(KnowledgeLibrary.REALITY, "生活法规", "98,208"),
    ShelfBook(KnowledgeLibrary.ENCYCLOPEDIA, "百科", "465,381"),
    ShelfBook(KnowledgeLibrary.PROGRAMMING, "编程架构", "8,758"),
    ShelfBook(KnowledgeLibrary.SECURITY, "网络安全", "644"),
    ShelfBook(KnowledgeLibrary.WORK, "工作经验", "8,990")
)

/** 圆角矩形：四角各切 [chamfer]，得到 8 个顶点。 */
private fun knowledgeChamferPath(width: Float, height: Float, chamfer: Float): Path {
    val c = chamfer.coerceAtMost(minOf(width, height) / 2f)
    return Path().apply {
        moveTo(c, 0f)
        lineTo(width - c, 0f)
        lineTo(width, c)
        lineTo(width, height - c)
        lineTo(width - c, height)
        lineTo(c, height)
        lineTo(0f, height - c)
        lineTo(0f, c)
        close()
    }
}

/** 单册「立体书脊」：左侧 6dp 竖向纯色高光 + 深蓝到深紫封面 + 右下角同心弧线 + 青色切角描边。 */
@Composable
private fun KnowledgeShelfCard(book: ShelfBook, selected: Boolean, onClick: () -> Unit) {
    val accent = if (selected) ShadowCyan else Color(0xFF8AA6FF)
    Box(
        modifier = Modifier
            .width(128.dp)
            .height(96.dp)
            .clickable(onClick = onClick)
            .drawWithContent {
                val w = size.width
                val h = size.height
                val path = knowledgeChamferPath(w, h, 8.dp.toPx())
                clipPath(path) {
                    // 封面：深蓝 → 深紫 斜向纯色
                    drawRect(
                        brush = SolidColor(Color(0xFF1E2126))
                    )
                    // 书脊：左侧 6dp 竖向纯色高光条
                    drawRect(
                        brush = SolidColor(ShadowViolet.copy(alpha = 0.30f)),
                        topLeft = Offset(0f, 0f),
                        size = Size(6.dp.toPx(), h)
                    )
                    // 右下角低透明度同心弧线装饰
                    val cx = w * 0.94f
                    val cy = h * 0.98f
                    listOf(0.46f, 0.32f, 0.18f).forEachIndexed { index, ratio ->
                        drawCircle(
                            color = accent.copy(alpha = 0.05f + index * 0.02f),
                            radius = w * ratio,
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.dp.toPx())
                        )
                    }
                }
                // 通用卡片边框：青色 1dp 纯色
                drawPath(
                    path = path,
                    brush = SolidColor(ShadowViolet.copy(alpha = if (selected) 0.85f else 0.35f)),
                    style = Stroke(width = 1.dp.toPx())
                )
                drawContent()
            }
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)
        ) {
            Text(
                book.hall,
                color = if (selected) ShadowCyan else Color(0xFF1E2126),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text("${book.countText} 条", color = ShadowMuted, fontSize = 9.5.sp)
        }
    }
}


// ===== 批次 B：KnowledgeScreen 组件拆分（搜索输入/筛选/书架/实验室/详情各自重组） =====

@Composable
private fun KnowledgeShelfHeader(state: KnowledgeUiState, actions: KnowledgeActions) {
    // 批次 E：只读单一不可变 UiState；状态变更走 vm 的事件方法（事件上行）
    val ui = state
    // 立体书架（纯视觉陈列）：七馆封面横排；点击复用既有 actions.selectLibrary，不新增任何检索逻辑
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("七大主馆书架", color = ShadowCyan, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(6.dp))
        Text("轻触封面切馆", color = ShadowMuted, fontSize = 9.sp)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ShelfBooks.forEach { book ->
            KnowledgeShelfCard(
                book = book,
                selected = ui.library == book.lib
            ) { actions.selectLibrary(book.lib) }
        }
    }
    // 一级分类：严格锁定 OECD 七大领域（第 7 类为工作经验）
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        KnowledgeLibrary.entries.forEach { lib ->
            val selected = ui.library == lib
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(0.dp))
                    .background(if (selected) ShadowViolet.copy(alpha = 0.22f) else ShadowSurfaceHigh)
                    .border(
                        1.dp,
                        if (selected) ShadowViolet.copy(alpha = 0.6f) else Color(0xFFF2F3F5),
                        RoundedCornerShape(0.dp)
                    )
                    .clickable { actions.selectLibrary(lib) }
                    .padding(horizontal = 13.dp, vertical = 7.dp)
            ) {
                Column {
                    Text(
                        lib.label,
                        color = if (selected) ShadowViolet else MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    )
                    Text(
                        if (selected) "全库口径" else lib.oecd.take(12),
                        color = ShadowMuted, fontSize = 9.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun KnowledgeLabStrip(state: KnowledgeUiState, actions: KnowledgeActions, onOpenLab: (String) -> Unit) {
    // 批次 E：只读单一不可变 UiState；状态变更走 vm 的事件方法（事件上行）
    val ui = state
    // 统一全库计数口径：四方官方 593,775 知识（含原七库 588,438 + 新增 5,337）/ 百科 420,000，派生总数 1,013,775，全部来自唯一权威源
    val hubLoading = ui.hubLoading
    Text(
        if (hubLoading) "全库口径：正在读取只读镜像…"
        else if (ui.hubError.isNotBlank())
            "全库读取失败：${ui.hubError.ifBlank { "请下拉刷新重试" }}"
        else "全库口径：七库 ${ui.sevenLibraryCount} 条 · 对话百科 ${ui.encyclopediaCount} 条 · 合计 ${ui.knowledgeTotal} 条",
        color = if (ui.hubError.isNotBlank()) ShadowAmber else ShadowCyan,
        fontSize = 10.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
    )
    Text(
        "七大一级分类 · ${ui.library.oecd}" +
            if (ui.library.authorityRequired) " · 医疗/法律强制溯源" else "",
        color = ShadowMuted, fontSize = 10.sp,
        modifier = Modifier.padding(horizontal = 16.dp)
    )

    // 对应知识库的学科实验室快捷入口（受第 33 卡 CapabilityGuard 总闸控制）
    val labOn = ui.labEnabled
    val quickLabs = ui.labs
    if (!labOn) {
        Text(
            "🧪 学科实验室已关闭（可在主体页第 33 卡重新开启）",
            color = ShadowMuted, fontSize = 9.5.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp)
        )
    }
    if (quickLabs.isNotEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("🧪 学科实验室（旧24门兼容）", color = ShadowGreen, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(0.dp))
                    .background(ShadowViolet.copy(alpha = 0.18f))
                    .border(1.dp, ShadowViolet.copy(alpha = 0.5f), RoundedCornerShape(0.dp))
                    .clickable { actions.sendText("全学科实验室") }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text("✦ 全学科总引擎 14 门类 · 118 一级学科", color = ShadowViolet, fontSize = 10.sp)
            }
            quickLabs.forEach { engine ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowGreen.copy(alpha = 0.12f))
                        .border(1.dp, ShadowGreen.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                        .clickable { onOpenLab(engine.id) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        "${engine.index}. ${engine.name.replace("引擎", "").take(8)}",
                        color = ShadowGreen, fontSize = 10.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun KnowledgeSearchRow(state: KnowledgeUiState, actions: KnowledgeActions, onOpenEvolution: () -> Unit) {
    // 批次 E：只读单一不可变 UiState；状态变更走 vm 的事件方法（事件上行）
    val ui = state
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = ui.query,
            onValueChange = { actions.onKbQueryChange(it) },
            modifier = Modifier.weight(1f),
            singleLine = true,
            placeholder = { Text("在七库中检索…", fontSize = 12.sp) },
            textStyle = MaterialTheme.typography.bodyMedium,
            shape = RoundedCornerShape(0.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = ShadowSurfaceHigh,
                unfocusedContainerColor = ShadowSurfaceHigh,
                focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
                unfocusedIndicatorColor = Color.Transparent
            )
        )
        // v5.6.4 自进化引擎入口：联网自动吸收现实世界新知识
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowGreen.copy(alpha = 0.14f))
                .border(1.dp, ShadowGreen.copy(alpha = 0.4f), RoundedCornerShape(0.dp))
                .clickable { onOpenEvolution() }
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) { Text("⚡进化", color = ShadowGreen, fontSize = 12.sp) }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowViolet.copy(alpha = 0.18f))
                .border(1.dp, ShadowViolet.copy(alpha = 0.4f), RoundedCornerShape(0.dp))
                .clickable { actions.searchKb() }
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) { Text("检索", color = ShadowViolet, fontSize = 12.sp) }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowGreen.copy(alpha = 0.16f))
                .border(1.dp, ShadowGreen.copy(alpha = 0.4f), RoundedCornerShape(0.dp))
                .clickable { actions.openDistill() }
                .padding(horizontal = 12.dp, vertical = 11.dp)
        ) { Text("蒸馏", color = ShadowGreen, fontSize = 12.sp) }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        StageChip("全部阶", ui.stage == null) { actions.selectStage(null) }
        KnowledgeStage.entries.forEach { stage ->
            StageChip(stage.label.substringBefore(" ·"), ui.stage == stage) { actions.selectStage(stage) }
        }
    }

    // sub_tags：OECD 一级分类下的细分筛选
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        StageChip("全部标签", ui.subTag == null) { actions.selectSubTag(null) }
        OecdTaxonomy.subTags(ui.library).forEach { tag ->
            StageChip(tag, ui.subTag == tag) { actions.selectSubTag(tag) }
        }
    }

    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            // 统一单一数据源：计数只读 app 侧派生的口径字段，不再暴露 kbLibraryTotal / kbTotal 旁路口径
            "七库 ${ui.sevenLibraryCount} 条 · ${ui.library.label} · 全库 ${ui.knowledgeTotal} 条" +
                " · 可信 ${ui.trusted}" +
                " · T1~T4 " + (1..4).joinToString("/") { (ui.tiers[it] ?: 0).toString() },
            color = ShadowMuted, fontSize = 10.sp
        )
        if (ui.loading) {
            Spacer(Modifier.padding(horizontal = 4.dp))
            Text("· 按需加载中…", color = ShadowAmber, fontSize = 10.sp)
        } else if (ui.note.isNotBlank()) {
            Spacer(Modifier.padding(horizontal = 4.dp))
            Text("· ${ui.note}", color = ShadowAmber, fontSize = 10.sp)
        }
    }
}

@Composable
private fun KnowledgeEntryDialog(state: KnowledgeUiState, actions: KnowledgeActions) {
    // 批次 E：只读单一不可变 UiState；状态变更走 vm 的事件方法（事件上行）
    val ui = state
    ui.selectedEntry?.let { entry ->
        Dialog(onDismissRequest = { actions.clearSelectedEntry() }) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(0.dp))
                    .background(ShadowSurface)
                    .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                    .padding(18.dp)
            ) {
                Text(entry.title, color = ShadowViolet, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill(entry.library.label, ShadowCyan)
                    Pill(entry.stage.label, ShadowViolet)
                    Pill(entry.evidenceLabel, if (entry.verified) ShadowGreen else ShadowAmber)
                    if (entry.pendingAuthority) Pill("待溯源", ShadowAmber)
                }
                Spacer(Modifier.height(8.dp))
                if (entry.subTags.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        entry.subTags.take(4).forEach { Pill(it, ShadowCyan) }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Text(
                    entry.content,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    modifier = Modifier
                        .height(300.dp)
                        .verticalScroll(rememberScrollState())
                )
                Spacer(Modifier.height(10.dp))
                if (entry.requiresProfessionalBoundary) {
                    Text(
                        entry.professionalBoundaryNote,
                        color = ShadowAmber, fontSize = 10.5.sp, lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Text(
                    "证据等级：${entry.evidenceLabel}（${if (entry.verified) "已核验" else if (entry.authorityChecked) "仅权威格式校验，仍待验证" else "未验证"}）",
                    color = ShadowMuted, fontSize = 10.sp
                )
                Text(
                    "来源：${entry.source.ifBlank { "未登记（不可标可信）" }}",
                    color = ShadowMuted, fontSize = 10.sp
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // v5.2.1 精致阅读器 · 语音听书：把整篇正文交给本地 TTS 朗读
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(0.dp))
                            .background(ShadowCyan.copy(alpha = 0.16f))
                            .clickable { actions.speakText("${entry.title}。${entry.content}") }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) { Text("🔊 听书", color = ShadowCyan, fontSize = 12.sp) }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(0.dp))
                            .background(ShadowViolet.copy(alpha = 0.16f))
                            .clickable {
                                val title = entry.title
                                actions.clearSelectedEntry()
                                actions.sendText("查知识库：$title")
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) { Text("让影子讲讲", color = ShadowViolet, fontSize = 12.sp) }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(0.dp))
                            .background(ShadowSurfaceHigh)
                            .clickable { actions.clearSelectedEntry() }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) { Text("关闭", color = ShadowMuted, fontSize = 12.sp) }
                }
            }
        }
    }
}
