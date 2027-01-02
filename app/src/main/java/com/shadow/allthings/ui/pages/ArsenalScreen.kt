package com.shadow.allthings.ui.pages

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.data.DexEntry
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.components.EmptyState
import com.shadow.allthings.ui.components.GlassCard
import com.shadow.allthings.ui.components.Pill
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import com.shadow.allthings.workflow.TriggerSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val tabs = listOf("技能卡", "错题本", "工具", "工作流", "游戏", "视觉", "全网库", "工具箱", "审计", "五客", "职业卡", "行业卡")

@Composable
fun ArsenalScreen(
    vm: ShadowViewModel,
    authenticate: (String, String, (Boolean) -> Unit) -> Unit = { _, _, _ -> }
) {
    val ui = vm.arsenalUiState
    var showToolDialog by remember { mutableStateOf(false) }
    var showWorkflowDialog by remember { mutableStateOf(false) }
    var showPipelineDialog by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                tabs.forEachIndexed { index, label ->
                    val selected = ui.arsenalTab == index
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(0.dp))
                            .background(if (selected) ShadowViolet.copy(alpha = 0.2f) else ShadowSurfaceHigh)
                            .border(
                                1.dp,
                                if (selected) ShadowViolet.copy(alpha = 0.55f) else Color(0xFFF2F3F5),
                                RoundedCornerShape(0.dp)
                            )
                            .clickable { vm.selectArsenalTab(index) }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(
                            label,
                            color = if (selected) ShadowViolet else ShadowMuted,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1
                        )
                    }
                }
            }
            // 右侧渐隐：提示横向页签还能继续滑动，而不是被截断
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(28.dp)
                    .height(36.dp)
                    .background(
                        SolidColor(Color(0xFF1E2126))
                    )
            )
        }

        com.shadow.allthings.ui.components.CrossPageStatusStrip(vm, "arsenal")
        // 2.1.0 第 35 卡：能力清单快捷视图（快捷入口 + 3D 游戏视角/立体走位辅助）
        val wheelNodes = com.shadow.allthings.core.CapabilityRegistry.all.map { "${it.index}. ${it.title}" }
        // 列表密集页签默认收起 3D 轮盘：真机 360x640 上轮盘占 176dp，会把全网库/工具箱/职业卡列表挤成 0 高度
        // v5.2.4：技能卡/错题本两个列表页签也默认收起——3D 画布会盖住卡片并抢点击，
        // 真机出现「点技能卡却跳到别的面板」，收回后点卡片就是点卡片。
        var wheelOpen by androidx.compose.runtime.remember(ui.arsenalTab) {
            androidx.compose.runtime.mutableStateOf(ui.arsenalTab !in setOf(0, 1, 6, 7, 8, 10, 11))
        }
        if (wheelOpen) {
            com.shadow.allthings.ui.components.MinimalStructureCard(
                mode = com.shadow.allthings.spatial.Spatial3DMode.TACTICAL_WHEEL,
                title = "全能执行兵器 · 能力清单",
                hint = "轮盘绑定 ${wheelNodes.size} 张真实能力卡，轻触槽位即跳转对应页签",
                height = 176.dp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                altMode = com.shadow.allthings.spatial.Spatial3DMode.GAME_ASSIST,
                altLabel = "辅助视角",
                labels = wheelNodes,
                onNodeTap = { index -> vm.selectArsenalTab(index % 12) }
            )
        } else {
            Text(
                "▸ 能力清单已收起 · 轮盘绑定 ${wheelNodes.size} 张真实能力卡 · 轻触展开",
                color = ShadowViolet, fontSize = 10.5.sp,
                modifier = Modifier
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .clickable { wheelOpen = true }
            )
        }
        // 2.1.1 P0-1：辅助视角真实调用 AccessibilityBridge 方位估算与平滑拉视角
        var assistMsg by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
        val assistTickState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
        var assistTick by assistTickState
        androidx.compose.runtime.LaunchedEffect(assistTick) {
            if (assistTick > 0) {
                val result = com.shadow.allthings.automation.AccessibilityBridge.gameSmoothTurn(18f)
                assistMsg = result.second
            }
        }
        androidx.compose.foundation.layout.Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "方位估算",
                color = ShadowViolet, fontSize = 10.sp,
                modifier = Modifier.clickable {
                    assistMsg = com.shadow.allthings.automation.AccessibilityBridge
                        .gameBearing(640f, 900f)?.label ?: "无障碍服务未就绪，无法估算方位"
                }
            )
            Spacer(Modifier.weight(1f))
            Text(
                "拟人化平滑拉视角",
                color = ShadowViolet, fontSize = 10.sp,
                modifier = Modifier.clickable { assistTick++ }
            )
        }
        if (assistMsg.isNotBlank()) {
            Text(
                assistMsg, color = ShadowMuted, fontSize = 9.sp,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
            )
        }

        when (ui.arsenalTab) {
            0 -> SkillList(vm)
            1 -> MistakeList(vm)
            2 -> ToolList(vm, { showToolDialog = true }, { showPipelineDialog = true })
            3 -> WorkflowList(vm) { showWorkflowDialog = true }
            4 -> GamePanel(vm)
            5 -> VisionPanel(vm)
            6 -> SkillDexPanel(vm)
            7 -> ToolBoxPanel(vm)
            8 -> AuditList(vm)
            9 -> FiveHatsPanel(vm, authenticate)
            10 -> CareerPanel(vm)
            11 -> IndustryCardsPanel(vm)
            else -> CareerPanel(vm)
        }
    }

    ui.dexDetail?.let { entry ->
        DexDetailDialog(vm, entry) { vm.clearDexDetail() }
    }

    if (showToolDialog) {
        ToolDialog(vm) { showToolDialog = false }
    }
    if (showWorkflowDialog) {
        WorkflowDialog(vm) { showWorkflowDialog = false }
    }
    if (showPipelineDialog) {
        PipelineDialog(vm) { showPipelineDialog = false }
    }
}

/**
 * B1：军械库卡片边框——四角各切 10dp 的圆角矩形，青色到紫色发丝线描边（1.2dp）。
 * 同时把平面底色底（0xB30C1A2A → 0xCC071120 垂直纯色）铺在切角多边形内部，
 * 四角不会溢出描边，卡片外观一次到位。
 */
private fun Modifier.armorFrame(
    cut: Dp = 10.dp,
    strokeWidth: Dp = 1.2.dp,
    from: Color = ShadowCyan,
    to: Color = ShadowViolet
): Modifier = this.drawWithContent {
    val c = cut.toPx().coerceAtMost(size.minDimension / 2f)
    val w = size.width
    val h = size.height
    val plate = Path().apply {
        moveTo(c, 0f)
        lineTo(w - c, 0f)
        lineTo(w, c)
        lineTo(w, h - c)
        lineTo(w - c, h)
        lineTo(c, h)
        lineTo(0f, h - c)
        lineTo(0f, c)
        close()
    }
    drawPath(
        path = plate,
        brush = SolidColor(Color(0xFF1E2126))
    )
    drawContent()
    drawPath(
        path = plate,
        brush = SolidColor(ShadowSurface),
        style = Stroke(width = strokeWidth.toPx())
    )
}

/** 套上卡片边框的卡片容器：只换外观，内容与点击行为原样保留。 */
@Composable
private fun ArmorCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .armorFrame()
            .padding(14.dp)
    ) {
        content()
    }
}

/** B3：图标位金属底——银灰到深灰线性纯色 + 1dp 青色 0.35 alpha 描边。 */
@Composable
private fun MetalBadge(glyph: String) {
    val shape = RoundedCornerShape(0.dp)
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(shape)
            .background(Color(0xFF1E2126))
            .border(1.dp, ShadowCyan.copy(alpha = 0.35f), shape),
        contentAlignment = Alignment.Center
    ) {
        Text(glyph, color = ShadowCyan, fontSize = 11.sp)
    }
}

@Composable
private fun SkillList(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    if (ui.skills.isEmpty()) {
        EmptyState("还没有技能卡。让影子真实走通一次动作链，成功后会自动沉淀。")
        return
    }
    var query by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("全部") }
    var hotFirst by remember { mutableStateOf(true) }
    var pendingDelete by remember { mutableStateOf<com.shadow.allthings.data.SkillCard?>(null) }

    val shown = remember(ui.skills, query, group, hotFirst) {
        ui.skills.asSequence()
            .filter { card ->
                query.isBlank() ||
                    card.name.contains(query, true) ||
                    card.goal.contains(query, true) ||
                    card.keywords.any { it.contains(query, true) }
            }
            .filter { card ->
                when (group) {
                    "场景自动化" -> card.isScenarioAutomation()
                    "基础原子动作" -> !card.isScenarioAutomation()
                    else -> true
                }
            }
            .sortedWith(
                if (hotFirst) compareByDescending<com.shadow.allthings.data.SkillCard> { it.successCount }
                    .thenBy { it.avgMs }
                else compareByDescending { it.id }
            )
            .toList()
    }

    Column(Modifier.fillMaxSize()) {
        // v5.2.4：把「自建技能」与「全网 9,581 技能库」分清，避免只看到一百多张就以为数据丢了
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "自建技能 ${ui.skills.size} 张 · 全网技能库 ${ui.dexStats.total} 张",
                color = ShadowMuted,
                fontSize = 10.sp
            )
            Spacer(Modifier.weight(1f))
            MiniAction("去全网库", ShadowCyan) { vm.selectArsenalTab(6) }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("搜技能名 / 目标 / 关键词", fontSize = 12.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurface,
                    unfocusedContainerColor = ShadowSurface,
                    focusedIndicatorColor = ShadowViolet.copy(alpha = 0.5f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            MiniAction(if (hotFirst) "热门优先" else "最新优先", ShadowAmber) {
                hotFirst = !hotFirst
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("全部", "场景自动化", "基础原子动作").forEach { c ->
                MiniAction(c, if (group == c) ShadowViolet else ShadowMuted) { group = c }
            }
            Text(
                "共 ${shown.size} 张 · 预置 ${ui.hub.presetSkills} 张",
                color = ShadowMuted, fontSize = 9.5.sp,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
        }
        LazyVerticalStaggeredGrid(
            columns = StaggeredGridCells.Fixed(2),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalItemSpacing = 8.dp,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(shown.size, key = { shown[it].id }) { index ->
                val card = shown[index]
                SkillTile(vm, card) { pendingDelete = card }
            }
        }
    }
    pendingDelete?.let { card ->
        Dialog(onDismissRequest = { pendingDelete = null }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(0.dp))
                    .background(ShadowSurface)
                    .border(1.dp, ShadowRed.copy(alpha = 0.45f), RoundedCornerShape(0.dp))
                    .padding(18.dp)
            ) {
                Text("删除技能卡 · 二次确认", color = ShadowRed, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "将删除「${card.name}」及其动作链轨迹，删除后不可恢复。",
                    color = ShadowMuted, fontSize = 12.sp, lineHeight = 18.sp
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MiniAction("确认删除", ShadowRed) {
                        vm.deleteSkill(card.id)
                        pendingDelete = null
                    }
                    MiniAction("取消", ShadowMuted) { pendingDelete = null }
                }
            }
        }
    }
}

/** 场景自动化 = 多步动作链或含打开应用；基础原子动作 = 单步点击/输入/滑动。 */
private fun com.shadow.allthings.data.SkillCard.isScenarioAutomation(): Boolean {
    val decoded = runCatching { ActionCodec.decode(steps) }.getOrDefault(emptyList())
    return decoded.size > 1 || decoded.any { it.type == com.shadow.allthings.data.ActionType.OPEN_APP }
}

private val WORK_TAGS = setOf(
    "标准SOP", "办公效率", "销售营销", "项目管理", "财务法务实务", "求职面试", "团队管理", "行业实战"
)

@Composable
private fun SkillTile(
    vm: ShadowViewModel,
    card: com.shadow.allthings.data.SkillCard,
    onDelete: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .armorFrame()
            // v5.2.4：整张卡点哪儿都算执行，不必精准戳中「执行」小按钮；内层按钮各自吞掉自己的点击
            .clip(RoundedCornerShape(0.dp))
            .clickable { vm.runSkill(card) }
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MetalBadge("⚙")
            Spacer(Modifier.width(6.dp))
            Text(
                card.name,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 17.sp,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(4.dp))
        if (card.successCount <= 0) {
            Text("暂无实测数据", color = ShadowMuted, fontSize = 9.5.sp)
        } else {
            Text(
                "成功率 ${card.reliability}% · ${card.avgMs}ms · 用 ${card.successCount} 次",
                color = ShadowMuted, fontSize = 9.5.sp
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            ActionCodec.describe(ActionCodec.decode(card.steps)).take(48),
            color = ShadowCyan, fontSize = 9.5.sp, lineHeight = 14.sp
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MiniAction("执行", ShadowGreen) { vm.runSkill(card) }
            MiniAction("删", ShadowRed, onClick = onDelete)
        }
    }
}

@Composable
private fun MistakeList(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    if (ui.mistakes.isEmpty()) {
        EmptyState("错题本是空的。失败轨迹会在这里避坑，绝不污染技能库。")
        return
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        items(ui.mistakes, key = { it.id }) { m ->
            GlassCard(accent = ShadowAmber) {
                Column {
                    Text(m.goal, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.5.sp)
                    Spacer(Modifier.height(3.dp))
                    Text(m.reason, color = ShadowAmber, fontSize = 11.sp)
                    Text(
                        "踩坑 ${m.hits} 次 · " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                            .format(Date(m.createdAt)),
                        color = ShadowMuted, fontSize = 10.sp
                    )
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ToolList(vm: ShadowViewModel, onCreate: () -> Unit, onPipeline: () -> Unit) {
    val ui = vm.arsenalUiState
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MiniAction("＋ 新建工具", ShadowCyan, onClick = onCreate)
            MiniAction("模块流水线", ShadowViolet, onClick = onPipeline)
            if (ui.recordingDemo) {
                MiniAction("结束造卡（${ui.recordedSteps}）", ShadowRed) { vm.stopDemoRecord() }
            } else {
                MiniAction("演示造卡", ShadowAmber) { vm.startDemoRecord() }
            }
            ui.toolResults.values.lastOrNull()?.let { result ->
                Text(result.take(40), color = ShadowMuted, fontSize = 10.sp)
            }
        }
        if (ui.tools.isEmpty()) {
            EmptyState("沙箱里还没有常用工具。写一段 Python/JS，跑通后一键沉淀。")
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(ui.tools, key = { it.id }) { tool ->
                    GlassCard(accent = ShadowCyan) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tool.name, color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Pill(tool.runtime, ShadowCyan)
                            }
                            if (tool.description.isNotBlank()) {
                                Text(tool.description, color = ShadowMuted, fontSize = 11.sp)
                            }
                            Text("已运行 ${tool.runs} 次", color = ShadowMuted, fontSize = 10.sp)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MiniAction("运行", ShadowGreen) { vm.runTool(tool) }
                                MiniAction("删除", ShadowRed) { vm.deleteTool(tool.id) }
                            }
                            ui.toolResults[tool.id]?.let {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    it,
                                    color = ShadowCyan, fontSize = 11.sp, lineHeight = 17.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(140.dp)
                                        .verticalScroll(rememberScrollState())
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun WorkflowList(vm: ShadowViewModel, onCreate: () -> Unit) {
    val ui = vm.arsenalUiState
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp)
        ) {
            MiniAction("＋ 新建定时工作流", ShadowViolet, onClick = onCreate)
        }
        if (ui.workflows.isEmpty()) {
            EmptyState("还没有工作流。说「每天 8:00 执行早报」也能直接建一条。")
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(ui.workflows, key = { it.id }) { wf ->
                    GlassCard(accent = ShadowViolet) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    wf.name, color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = wf.enabled,
                                    onCheckedChange = { vm.toggleWorkflow(wf, it) },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = ShadowViolet,
                                        checkedTrackColor = ShadowViolet.copy(alpha = 0.35f),
                                        uncheckedThumbColor = ShadowMuted
                                    )
                                )
                            }
                            Text("触发：${TriggerSpec.parse(wf.trigger).summary()}", color = ShadowMuted, fontSize = 10.5.sp)
                            Text(
                                ActionCodec.describe(ActionCodec.decode(wf.steps)),
                                color = ShadowCyan, fontSize = 11.sp
                            )
                            // 可视化步骤串联：每一步一张小卡，箭头连接，最多展示 8 步
                            val parsedSteps = ActionCodec.decode(wf.steps)
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                parsedSteps.take(8).forEachIndexed { idx, step ->
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(0.dp))
                                            .background(ShadowViolet.copy(alpha = 0.12f))
                                            .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                                            .padding(horizontal = 6.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            "${idx + 1}.${step.type.name}" + if (step.target.isNotBlank()) " ${step.target.take(10)}" else "",
                                            color = ShadowCyan, fontSize = 9.5.sp, maxLines = 1
                                        )
                                    }
                                    if (idx < minOf(parsedSteps.size, 8) - 1) {
                                        Text("→", color = ShadowMuted, fontSize = 10.sp)
                                    }
                                }
                                if (parsedSteps.size > 8) {
                                    Text("… +${parsedSteps.size - 8}", color = ShadowMuted, fontSize = 9.5.sp)
                                }
                            }
                            Text(
                                "上次：${if (wf.lastRun == 0L) "未运行" else SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(wf.lastRun))}",
                                color = ShadowMuted, fontSize = 10.sp
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MiniAction("立即执行", ShadowGreen) { vm.runWorkflowNow(wf) }
                                MiniAction("删除", ShadowRed) { vm.deleteWorkflow(wf) }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun AuditList(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    Column(Modifier.fillMaxSize()) {
        GlassCard(accent = ShadowCyan) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "行业对标覆盖自检",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    MiniAction(
                        if (ui.industryAuditRunning) "自检中…" else "开始自检",
                        if (ui.industryAuditRunning) ShadowMuted else ShadowGreen
                    ) { vm.runIndustryCoverageAudit() }
                }
                Text(
                    "GB/T 4754—2017 全部 20 门类 / 97 大类 + ISIC Rev.4 全部 21 section / 88 division",
                    color = ShadowMuted, fontSize = 10.sp
                )
                if (ui.industryAuditResult.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        ui.industryAuditResult,
                        color = ShadowCyan, fontSize = 10.5.sp, lineHeight = 15.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        GlassCard(accent = ShadowGreen) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "行业卡脚本全量实跑",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    MiniAction(
                        if (ui.industryCardAuditRunning) "实跑中…" else "开始全跑",
                        if (ui.industryCardAuditRunning) ShadowMuted else ShadowGreen
                    ) { vm.runIndustryCardAudit() }
                }
                Text(
                    "GB/T 4754—2017 全部 97 个大类 → 97 张手写行业卡脚本逐张进 Chaquopy 沙箱",
                    color = ShadowMuted, fontSize = 10.sp
                )
                if (ui.industryCardAuditResult.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        ui.industryCardAuditResult,
                        color = ShadowGreen, fontSize = 10.5.sp, lineHeight = 15.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (ui.audits.isEmpty()) {
            EmptyState("暂无审计记录。脚本、工具、清库等关键动作都会留痕。")
            return@Column
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            items(ui.audits, key = { it.id }) { a ->
                GlassCard(accent = ShadowMuted) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Pill(a.category, ShadowCyan)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "  " + SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(a.ts)),
                                color = ShadowMuted, fontSize = 10.sp
                            )
                        }
                        Text(a.action, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.5.sp)
                        if (a.detail.isNotBlank()) {
                            Text(a.detail, color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun GamePanel(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    val templatePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.importTemplate(uri) }
    var rounds by remember { mutableStateOf(ui.gameMaxRounds.toString()) }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            GlassCard(accent = ShadowGreen) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "画面状态机挂机",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Pill(
                            if (ui.gameRunning) "运行中 · 第${ui.gameRound}轮" else "待机",
                            if (ui.gameRunning) ShadowGreen else ShadowMuted
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "当前场景：${ui.gameScene} · 关键词优先，未命中时用多尺度图标匹配；卡死/弹窗自动恢复。",
                        color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniAction(
                            if (ui.gameRunning) "运行中" else "开始挂机",
                            ShadowGreen
                        ) {
                            vm.onGameMaxRoundsChange(rounds.toIntOrNull() ?: 80)
                            vm.startGame()
                        }
                        MiniAction("停止", ShadowRed) { vm.stopGame() }
                        MiniAction("识屏一次", ShadowCyan) { vm.detectGameSceneNow() }
                        MiniAction("恢复示例", ShadowMuted) {
                            vm.onGamePlanTextChange(com.shadow.allthings.game.DEFAULT_GAME_PLAN_SAMPLE)
                        }
                    }
                }
            }
        }
        item {
            GlassCard(accent = ShadowCyan) {
                Column {
                    Text(
                        "场景计划",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.gamePlanText,
                        onValueChange = { vm.onGamePlanTextChange(it) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 8,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace, fontSize = 10.5.sp
                        ),
                        shape = RoundedCornerShape(0.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = ShadowSurfaceHigh,
                            unfocusedContainerColor = ShadowSurfaceHigh,
                            focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) {
                            DialogField(ui.gameGoalScene, { vm.onGameGoalSceneChange(it) }, "到达即停的场景（可空）")
                        }
                        Box(Modifier.weight(0.55f)) {
                            DialogField(rounds, { rounds = it }, "最大轮数")
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "动作：tap:文字 / img:图标 / swipe:dx,dy / wait:毫秒 / back / dismiss",
                        color = ShadowMuted, fontSize = 9.5.sp
                    )
                }
            }
        }
        item {
            GlassCard(accent = ShadowViolet) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "图标模板",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        MiniAction("导入图标", ShadowCyan) {
                            templatePicker.launch(arrayOf("image/*"))
                        }
                    }
                    if (ui.templates.isEmpty()) {
                        Text(
                            "还没有模板。纯图形按钮先截图裁剪，再从这里导入；不同分辨率会自动多尺度匹配。",
                            color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                        )
                    } else {
                        ui.templates.take(8).forEach { template ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    template.name,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                MiniAction("试匹配", ShadowCyan) { vm.matchTemplate(template.name) }
                                MiniAction("删", ShadowMuted) { vm.deleteTemplate(template.name) }
                            }
                        }
                    }
                }
            }
        }
        if (ui.gameLog.isNotEmpty()) {
            item {
                GlassCard(accent = ShadowMuted) {
                    Column {
                        Text(
                            "运行日志",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(4.dp))
                        ui.gameLog.takeLast(14).forEach { line ->
                            Text(
                                line,
                                color = if (line.contains("卡死") || line.contains("失败")) ShadowAmber
                                else ShadowMuted,
                                fontSize = 10.sp, lineHeight = 15.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisionPanel(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    val templatePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.importTemplate(uri) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
    ) {
        GlassCard(accent = ShadowCyan) {
            Column {
                Text(
                    "真视觉 · 截图 + 本地中文 OCR",
                    color = ShadowCyan, fontSize = 15.sp, fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "游戏、地图、自绘界面这类无障碍读不到节点的画面，直接截图后本地识别文字，再按文字坐标点击。" +
                        "截图只留在内存，不上传、不落盘。",
                    color = ShadowMuted, fontSize = 11.sp, lineHeight = 17.sp
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MiniAction(
                        if (ui.visionReady) "重新识别当前屏幕" else "授权截屏并识别",
                        ShadowCyan
                    ) {
                        if (ui.visionReady) vm.captureVision() else vm.authorizeVision()
                    }
                    if (ui.visionReady) {
                        MiniAction("停止看屏", ShadowMuted) { vm.stopVision() }
                    }
                    if (ui.visionBusy) {
                        Text("识别中…", color = ShadowMuted, fontSize = 10.5.sp)
                    }
                }
                ui.visionError?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = ShadowRed, fontSize = 11.sp)
                }
                ui.visionFrame?.let { frame ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "识别到 ${frame.blocks.size} 段文字 · ${frame.width}×${frame.height}" +
                            if (frame.packageName.isBlank()) "" else " · ${frame.packageName}",
                        color = ShadowGreen, fontSize = 10.5.sp
                    )
                    ui.visionBitmap?.let { bmp ->
                        Spacer(Modifier.height(6.dp))
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(230.dp)
                                .clip(RoundedCornerShape(0.dp))
                                .border(1.dp, ShadowSurfaceHigh, RoundedCornerShape(0.dp))
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "当前屏幕截图",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                            // 瞄准框：把 OCR 识别到的文字块按缩放比画成赛博十字框
                            val boxW = constraints.maxWidth.toFloat()
                            val boxH = constraints.maxHeight.toFloat()
                            val scale = minOf(
                                boxW / frame.width.coerceAtLeast(1),
                                boxH / frame.height.coerceAtLeast(1)
                            )
                            val offX = (boxW - frame.width * scale) / 2f
                            val offY = (boxH - frame.height * scale) / 2f
                            Canvas(Modifier.fillMaxSize()) {
                                frame.blocks.take(12).forEachIndexed { index, block ->
                                    val l = offX + block.left * scale
                                    val t = offY + block.top * scale
                                    val r = offX + block.right * scale
                                    val b = offY + block.bottom * scale
                                    val accent = if (index == 0) ShadowAmber else ShadowCyan
                                    drawRoundRect(
                                        color = accent.copy(alpha = 0.85f),
                                        topLeft = androidx.compose.ui.geometry.Offset(l, t),
                                        size = androidx.compose.ui.geometry.Size(
                                            (r - l).coerceAtLeast(1f), (b - t).coerceAtLeast(1f)
                                        ),
                                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(3f, 3f),
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.6f)
                                    )
                                    val cx = (l + r) / 2f
                                    val cy = (t + b) / 2f
                                    drawLine(accent, androidx.compose.ui.geometry.Offset(cx - 9f, cy),
                                        androidx.compose.ui.geometry.Offset(cx + 9f, cy), strokeWidth = 1f)
                                    drawLine(accent, androidx.compose.ui.geometry.Offset(cx, cy - 9f),
                                        androidx.compose.ui.geometry.Offset(cx, cy + 9f), strokeWidth = 1f)
                                }
                                // 暗影激光扫描线：顶部一条随帧变化的横线
                                val y = (frame.blocks.size * 37 % 100) / 100f * boxH
                                drawLine(
                                    color = ShadowGreen.copy(alpha = 0.35f),
                                    start = androidx.compose.ui.geometry.Offset(0f, y),
                                    end = androidx.compose.ui.geometry.Offset(boxW, y),
                                    strokeWidth = 1.2f
                                )
                            }
                        }
                    }
                }
            }
        }

        if (ui.visionFrame != null) {
            Spacer(Modifier.height(10.dp))
            GlassCard(accent = ShadowGreen) {
                Column {
                    Text(
                        "图标模板（OpenCV 找图）",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "纯图形按钮没有文字时，从相册导入按钮截图，按图找位置并用类人偏移点击。",
                        color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MiniAction("导入图标模板", ShadowCyan) {
                            templatePicker.launch(arrayOf("image/*"))
                        }
                        if (ui.templateStatus.isNotBlank()) {
                            Text(ui.templateStatus, color = ShadowMuted, fontSize = 10.sp)
                        }
                    }
                    if (ui.templates.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        ui.templates.forEach { template ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    template.name,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                MiniAction("匹配", ShadowCyan) { vm.matchTemplate(template.name) }
                                MiniAction("点它", ShadowGreen) { vm.tapTemplate(template.name) }
                                MiniAction("删", ShadowMuted) { vm.deleteTemplate(template.name) }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                    if (ui.templateHits.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("匹配结果（${ui.templateMatchName}）", color = ShadowMuted, fontSize = 10.sp)
                        ui.templateHits.take(6).forEach { hit ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "(${hit.centerX},${hit.centerY}) · 匹配度 ${"%.2f".format(hit.score)}",
                                    color = ShadowGreen, fontSize = 10.5.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                MiniAction("点这里", ShadowGreen) {
                                    vm.tapTemplate(ui.templateMatchName)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            GlassCard(accent = ShadowGreen) {
                Column {
                    Text(
                        "按画面文字点击",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = ui.visionQuery,
                            onValueChange = { vm.onVisionQueryChange(it) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text("输入画面上的文字，如「开始游戏」", fontSize = 11.sp) },
                            textStyle = MaterialTheme.typography.bodyMedium,
                            shape = RoundedCornerShape(0.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = ShadowSurfaceHigh,
                                unfocusedContainerColor = ShadowSurfaceHigh,
                                focusedIndicatorColor = ShadowGreen.copy(alpha = 0.4f),
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                        MiniAction("点击", ShadowGreen) { vm.tapVisionText() }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text("画面文字（点一下即按坐标点击）", color = ShadowMuted, fontSize = 10.5.sp)
            Spacer(Modifier.height(5.dp))
            ui.visionFrame?.blocks?.take(60)?.forEach { block ->
                GlassCard(accent = ShadowSurfaceHigh) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { vm.tapVisionText(block.text) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            block.text,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "(${block.centerX},${block.centerY})",
                            color = ShadowMuted, fontSize = 9.5.sp
                        )
                    }
                }
                Spacer(Modifier.height(5.dp))
            }
        } else {
            Spacer(Modifier.height(10.dp))
            EmptyState("还没有画面。点上方「授权截屏并识别」，系统会弹一次截屏授权。")
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SkillDexPanel(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    val stats = ui.dexStats
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "全网技能库",
                    color = ShadowGreen, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    "  " + if (stats.total > 0)
                        "${stats.total} 条 · ${stats.domains} 领域 · 拦截 ${stats.blocked}"
                    else "后台流式点火中…",
                    color = ShadowMuted, fontSize = 10.5.sp
                )
            }
            if (!ui.dexReady && ui.dexProgress < 1f) {
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowSurfaceHigh)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(ui.dexProgress.coerceIn(0.02f, 1f))
                            .height(3.dp)
                            .background(ShadowGreen)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "正在解压 + 安全审计 + 建索引 ${(ui.dexProgress * 100).toInt()}%",
                    color = ShadowMuted, fontSize = 9.5.sp
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = ui.dexQuery,
                onValueChange = { vm.onDexQuery(it) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text("说人话：抓网页正文 / 手游挂机 / 电商比价…", color = ShadowMuted, fontSize = 11.5.sp)
                },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowGreen.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DomainChip("全部", ui.dexDomain == null) { vm.pickDexDomain(null) }
                ui.dexDomains.take(14).forEach { (cat, count) ->
                    DomainChip("$cat $count", ui.dexDomain == cat) { vm.pickDexDomain(cat) }
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "命中耗时 ${ui.dexMs}ms · 索引 " +
                    if (stats.fts5) "FTS5 trigram + BM25" else "BM25 倒排（本机 SQLCipher 未带 FTS5）",
                color = ShadowMuted, fontSize = 9.5.sp
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MiniAction("锻造本页可执行卡", ShadowGreen) { vm.forgeDexBatch() }
                MiniAction("领域母版卡", ShadowViolet) { vm.forgeDexDomainPack() }
                MiniAction("联网补给新技能", ShadowCyan) {
                    vm.webSearchSkills(ui.dexQuery.ifBlank { "自动化" })
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (ui.dexResults.isEmpty()) {
            EmptyState("没有命中。换个说法，或等后台点亮完成。")
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(ui.dexResults, key = { it.id }) { entry ->
                    GlassCard(
                        accent = when {
                            entry.blocked -> ShadowRed
                            entry.warned -> ShadowAmber
                            else -> ShadowGreen
                        }
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    entry.name,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                if (entry.blocked) Pill("已拦截", ShadowRed)
                                else if (entry.warned) Pill("需留意", ShadowAmber)
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                entry.cat + " · " + entry.sourceLabel,
                                color = ShadowMuted, fontSize = 9.5.sp
                            )
                            if (entry.desc.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    entry.desc.take(140),
                                    color = ShadowCyan, fontSize = 11.sp, lineHeight = 16.sp
                                )
                            }
                            Spacer(Modifier.height(7.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MiniAction("立即执行", if (entry.blocked) ShadowRed else ShadowGreen) {
                                    vm.runDexCard(entry)
                                }
                                MiniAction("看正文", ShadowViolet) { vm.showDexDetail(entry) }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun IndustryCardsPanel(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.loadIndustryCards() }
    var query by remember { mutableStateOf("") }
    var expandedCode by remember { mutableStateOf<String?>(null) }
    val shown = remember(ui.industryCards, query) {
        val q = query.trim()
        if (q.isBlank()) ui.industryCards
        else ui.industryCards.filter {
            it.code.contains(q) || it.name.contains(q, true) || it.title.contains(q, true) ||
                it.keywords.any { k -> k.contains(q, true) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Text(
                "行业卡 · GB/T 4754—2017 全部 97 个大类 · 逐类手写",
                color = ShadowAmber, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
            )
            Text(
                "共 ${ui.industryCards.size} 张 · 当前显示 ${shown.size} 张 · 6 步 SOP + 可运行脚本 + 交付指标",
                color = ShadowMuted, fontSize = 10.sp
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("搜大类编号/名称/动作：01、17、纺织、产能…", color = ShadowMuted, fontSize = 11.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowAmber.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            if (ui.industryCardReceipt.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    ui.industryCardReceipt,
                    color = if (ui.industryCardReceipt.startsWith("行业卡执行回执")) ShadowGreen else ShadowRed,
                    fontSize = 10.5.sp, lineHeight = 15.sp
                )
            }
            Spacer(Modifier.height(6.dp))
        }
        if (shown.isEmpty()) {
            EmptyState(if (ui.industryCards.isEmpty()) "正在加载 97 张行业卡…" else "没有命中行业卡；清空搜索框查看全部 97 张。")
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(shown, key = { it.code }) { card ->
                    val expanded = expandedCode == card.code
                    GlassCard(accent = ShadowAmber) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Pill("${card.code} ${card.section}", ShadowAmber)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "  ${card.name}",
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 13.sp, fontWeight = FontWeight.Medium
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(card.title, color = ShadowAmber, fontSize = 11.5.sp)
                            Text(
                                "挂接学科：${card.discipline} · 职业包：${card.careerIndustry}",
                                color = ShadowMuted, fontSize = 9.5.sp
                            )
                            if (card.goal.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(card.goal.take(120), color = ShadowCyan, fontSize = 11.sp, lineHeight = 16.sp)
                            }
                            if (expanded) {
                                Spacer(Modifier.height(6.dp))
                                Text("实战 SOP", color = ShadowAmber, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                card.sop.forEachIndexed { idx, step ->
                                    Text(
                                        "${idx + 1}. $step",
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontSize = 10.5.sp, lineHeight = 15.sp
                                    )
                                }
                                Spacer(Modifier.height(5.dp))
                                Text("交付物指标", color = ShadowGreen, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Text(card.metrics.joinToString(" · "), color = ShadowGreen, fontSize = 10.5.sp, lineHeight = 15.sp)
                                Text("交付物：" + card.deliverables.joinToString("、"), color = ShadowMuted, fontSize = 10.sp)
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    "脚本：Python（Chaquopy 沙箱，白名单模块 + 步数/时间上限）",
                                    color = ShadowMuted, fontSize = 9.5.sp
                                )
                            }
                            Spacer(Modifier.height(7.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MiniAction(
                                    if (ui.industryCardRunning) "执行中…" else "一键执行",
                                    if (ui.industryCardRunning) ShadowMuted else ShadowGreen
                                ) { vm.runIndustryCard(card) }
                                MiniAction(if (expanded) "收起" else "看 SOP", ShadowViolet) {
                                    expandedCode = if (expanded) null else card.code
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

/** 职业卡四层真实分级映射：A 官方证书精编 / B 职业分类骨架 / C 历史精编 / D 开源语料参考。 */
private fun careerKindLabel(kind: String): String = when (kind.trim().lowercase()) {
    "official_cert" -> "官方证书精编"
    "skeleton" -> "职业分类骨架"
    "work" -> "开源语料参考"
    "old" -> "历史精编"
    "template" -> "旧模板已归档"
    "custom" -> "自建补充"
    else -> kind.ifBlank { "未分类" }
}

@Composable
private fun CareerPanel(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    var expandedId by remember { mutableStateOf<Long?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (ui.careerResults.isEmpty() && !ui.careerBusy) vm.refreshCareers()
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "职业卡 · 四层真实分级 · 共 ${ui.hub.careerCount} 张",
                    color = ShadowCyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                )
                Text(
                    "  " + when {
                        ui.hub.careerCount > 0 -> "${ui.hub.careerCount} 张 · 检索 ${ui.careerMs}ms"
                        ui.careerBusy -> "加载中…"
                        else -> "能力卡已关闭或镜像未就绪"
                    },
                    color = ShadowMuted, fontSize = 10.5.sp
                )
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ui.careerQuery,
                onValueChange = { vm.onCareerQuery(it) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("搜岗位/场景/行业：月度复盘、客服投诉、财务对账…", color = ShadowMuted, fontSize = 11.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DomainChip("全部", ui.careerKind == null) { vm.pickCareerKind(null) }
                ui.careerKinds.take(8).forEach { (kind, count) ->
                    DomainChip("${careerKindLabel(kind)} $count", ui.careerKind == kind) { vm.pickCareerKind(kind) }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ui.careerIndustries.take(14).forEach { (industry, count) ->
                    DomainChip("$industry $count", false) { vm.onCareerQuery(industry) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (ui.careerResults.isEmpty()) {
            if (!ui.careerBusy && ui.careerSuggestion.isNotBlank()) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Text(ui.careerSuggestion, color = ShadowCyan, fontSize = 12.sp, lineHeight = 18.sp)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ui.careerSuggestion
                            .removePrefix("你是不是想找：")
                            .removeSuffix("？")
                            .split("、")
                            .filter { it.isNotBlank() }
                            .forEach { tag ->
                                DomainChip(tag, false) { vm.onCareerQuery(tag) }
                            }
                    }
                }
            }
            EmptyState(if (ui.careerBusy) "正在加载职业卡…" else "没有命中职业卡；清空搜索框可查看全部推荐职业卡。")
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(ui.careerResults, key = { it.id }) { card ->
                    val expanded = expandedId == card.id
                    GlassCard(accent = ShadowCyan) {
                        Column {
                            Text(
                                card.name,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "${card.industry} / ${card.position} · ${careerKindLabel(card.kind)}",
                                color = ShadowMuted, fontSize = 9.5.sp
                            )
                            if (card.goal.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(card.goal.take(120), color = ShadowCyan, fontSize = 11.sp, lineHeight = 16.sp)
                            }
                            if (expanded) {
                                Spacer(Modifier.height(6.dp))
                                Text("五步 SOP", color = ShadowAmber, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    card.sop.ifBlank { "（该卡未附 SOP 文本）" }.take(900),
                                    color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp
                                )
                                if (card.keywords.isNotEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text("关键词：" + card.keywords.take(10).joinToString("、"), color = ShadowMuted, fontSize = 10.sp)
                                }
                            }
                            Spacer(Modifier.height(7.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MiniAction("一键执行", ShadowGreen) { vm.runCareerCard(card) }
                                MiniAction(if (expanded) "收起" else "看 SOP", ShadowViolet) {
                                    expandedId = if (expanded) null else card.id
                                }
                                MiniAction("以该卡提问", ShadowCyan) { vm.askCareerCard(card) }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun ToolBoxPanel(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    var query by remember { mutableStateOf("") }
    val filtered = remember(ui.shadowTools, query) {
        val q = query.trim()
        if (q.isBlank()) ui.shadowTools
        else ui.shadowTools.filter { t ->
            t.id.toString() == q || t.id.toString().startsWith(q) ||
                t.name.contains(q, true) || t.domain.contains(q, true) ||
                t.kind.label.contains(q, true) || t.hint.contains(q, true)
        }
    }
    val grouped = remember(filtered) { filtered.groupBy { it.domain } }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("搜工具名 / 编号 / 领域", color = ShadowMuted, fontSize = 11.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            // 检索态收起特权卡：320x640 小屏上把高度让给工具列表，保证命中的工具一定能点
            if (query.isBlank()) {
                Spacer(Modifier.height(6.dp))
                ToolPrivilegeCard(vm)
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ui.toolArg,
                onValueChange = { vm.onToolArgChange(it) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("工具参数（坐标/文字/包名/检索词/Shell）", color = ShadowMuted, fontSize = 11.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowAmber.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            if (ui.toolOutput.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        // 输出区限高：否则一次长回显会把 89 项工具列表挤压到不可见，滚不到后面的工具
                        .heightIn(max = 72.dp)
                        .verticalScroll(rememberScrollState())
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowSurfaceHigh)
                        .padding(10.dp)
                ) {
                    Text(
                        ui.toolOutput.take(900),
                        color = ShadowCyan, fontSize = 10.5.sp, lineHeight = 15.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "工具共 ${ui.shadowTools.size} 项 · 当前显示 ${filtered.size} 项",
                color = ShadowAmber, fontSize = 10.5.sp
            )
            Spacer(Modifier.height(6.dp))
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            grouped.forEach { (domain, list) ->
                item {
                    Text(
                        "$domain · ${list.size} 项",
                        color = ShadowAmber, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                    )
                }
                items(list, key = { it.id }) { tool ->
                    GlassCard(accent = if (tool.needsPrivilege) ShadowAmber else ShadowCyan) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${tool.id}. ${tool.name}",
                                    color = MaterialTheme.colorScheme.onSurface, fontSize = 12.5.sp
                                )
                                if (tool.hint.isNotBlank()) {
                                    Text(tool.hint, color = ShadowMuted, fontSize = 9.5.sp)
                                }
                            }
                            Pill(tool.kind.label, if (tool.needsPrivilege) ShadowAmber else ShadowCyan)
                            MiniAction("运行", ShadowGreen) { vm.runShadowTool(tool) }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun ToolPrivilegeCard(vm: ShadowViewModel) {
    val ui = vm.arsenalUiState
    GlassCard(accent = if (ui.privilege.mode.label == "未启用") ShadowMuted else ShadowGreen) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "特权通道 · ${ui.privilege.mode.label}",
                    color = ShadowAmber, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = ui.privilege.enabled,
                    onCheckedChange = { vm.togglePrivilege(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = ShadowGreen.copy(alpha = 0.5f))
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Shizuku 安装=${yn(ui.privilege.shizukuInstalled)} 运行=${yn(ui.privilege.shizukuRunning)} " +
                    "授权=${yn(ui.privilege.shizukuGranted)} · Root=${yn(ui.privilege.rootAvailable)}",
                color = ShadowMuted, fontSize = 10.sp
            )
            Spacer(Modifier.height(3.dp))
            Text(ui.privilege.note, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
        }
    }
}

private fun yn(value: Boolean) = if (value) "是" else "否"

@Composable
private fun DomainChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
            .background(if (active) ShadowGreen.copy(alpha = 0.18f) else ShadowSurfaceHigh)
            .border(
                1.dp,
                if (active) ShadowGreen.copy(alpha = 0.5f) else Color(0xFFF2F3F5),
                RoundedCornerShape(0.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            label,
            color = if (active) ShadowGreen else ShadowMuted,
            fontSize = 10.sp
        )
    }
}

@Composable
private fun DexDetailDialog(vm: ShadowViewModel, entry: DexEntry, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.82f)
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowGreen.copy(alpha = 0.3f), RoundedCornerShape(0.dp))
                .padding(18.dp)
        ) {
            Text(
                entry.name,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                entry.cat + " · " + entry.sourceLabel,
                color = ShadowMuted, fontSize = 10.sp
            )
            if (entry.hits.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "SkillScanner：" + entry.hits.joinToString("、"),
                    color = if (entry.blocked) ShadowRed else ShadowAmber,
                    fontSize = 10.5.sp
                )
            }
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    entry.body.ifBlank { entry.desc.ifBlank { "该条目只登记了元信息，正文在原始仓库。" } },
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.86f),
                    fontSize = 11.5.sp, lineHeight = 17.sp,
                    fontFamily = FontFamily.Monospace
                )
                if (entry.url.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(entry.url, color = ShadowCyan, fontSize = 9.5.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MiniAction("交给影子执行", if (entry.blocked) ShadowRed else ShadowGreen) {
                    vm.runDexCard(entry)
                }
                MiniAction("锻造成技能卡", ShadowAmber) { vm.forgeDexCard(entry) }
                MiniAction("关闭", ShadowMuted, onDismiss)
            }
        }
    }
}

@Composable
private fun MiniAction(text: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(0.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(text, color = color, fontSize = 11.sp)
    }
}

@Composable
private fun ToolDialog(vm: ShadowViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var code by remember {
        mutableStateOf("from datetime import datetime\nprint(datetime.now().strftime('%Y-%m-%d %H:%M:%S'))")
    }
    var description by remember { mutableStateOf("") }
    var runtime by remember { mutableStateOf("python") }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowCyan.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                .padding(18.dp)
        ) {
            Text("造一个工具", color = ShadowCyan, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MiniAction("Python", if (runtime == "python") ShadowCyan else ShadowMuted) { runtime = "python" }
                MiniAction("JS", if (runtime == "js") ShadowCyan else ShadowMuted) { runtime = "js" }
            }
            Spacer(Modifier.height(8.dp))
            DialogField(name, { name = it }, "工具名")
            Spacer(Modifier.height(6.dp))
            DialogField(description, { description = it }, "说明（可选）")
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp),
                textStyle = MaterialTheme.typography.bodyMedium,
                label = { Text("代码", fontSize = 11.sp) },
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MiniAction("运行并保存", ShadowGreen) {
                        vm.runAndSaveTool(name, runtime, code, description)
                        onDismiss()
                    }
                    MiniAction("取消", ShadowMuted, onDismiss)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MiniAction("模板合成并运行", ShadowCyan) {
                        val goal = description.ifBlank { name }
                        if (goal.isNotBlank()) {
                            vm.synthesizeScript(goal)
                            onDismiss()
                        }
                    }
                }
                Text(
                    "零大模型：按内置规则模板合成可执行脚本；没有匹配模板会如实告诉你，不会硬编。",
                    color = ShadowMuted, fontSize = 9.5.sp
                )
            }
        }
    }
}

@Composable
private fun WorkflowDialog(vm: ShadowViewModel, onDismiss: () -> Unit) {
    var time by remember { mutableStateOf("08:00") }
    var goal by remember { mutableStateOf("查知识库：全场景排障") }
    var condition by remember { mutableStateOf("") }
    var daily by remember { mutableStateOf(true) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                .padding(18.dp)
        ) {
            Text("新建定时工作流", color = ShadowViolet, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text("每天到点精确唤醒，断网自动入队，联网静默补齐", color = ShadowMuted, fontSize = 11.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MiniAction(if (daily) "每天重复" else "每天（点此切换）", if (daily) ShadowGreen else ShadowMuted) { daily = true }
                MiniAction(if (!daily) "仅执行一次" else "仅一次（点此切换）", if (!daily) ShadowGreen else ShadowMuted) { daily = false }
            }
            Spacer(Modifier.height(6.dp))
            DialogField(time, { time = it }, "时间 HH:mm")
            Spacer(Modifier.height(6.dp))
            DialogField(goal, { goal = it }, "要执行什么（自然语言即可）")
            Spacer(Modifier.height(6.dp))
            DialogField(
                condition, { condition = it },
                "条件触发（可选）：net=online、battery>=30、charging=on、screen=微信"
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MiniAction("建立并排程", ShadowGreen) {
                    vm.createWorkflow(time.trim(), goal.trim(), daily = daily, condition = condition.trim())
                    onDismiss()
                }
                MiniAction("取消", ShadowMuted, onDismiss)
            }
        }
    }
}

@Composable
private fun PipelineDialog(vm: ShadowViewModel, onDismiss: () -> Unit) {
    var goal by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                .padding(18.dp)
        ) {
            Text(
                "模板合成脚本",
                color = ShadowViolet, fontSize = 17.sp, fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "零大模型：用内置规则模板把大白话落成能真跑的脚本（时间/词频/JSON/正文提纯/哈希/正则/随机/进制…），" +
                    "命中即执行并沉淀进工具库；没有匹配模板会如实告诉你。",
                color = ShadowMuted, fontSize = 11.sp, lineHeight = 17.sp
            )
            Spacer(Modifier.height(10.dp))
            DialogField(goal, { goal = it }, "需求（例如：统计这段文字的词频）")
            Spacer(Modifier.height(10.dp))
            Text(
                "内置模板：" + com.shadow.allthings.script.ScriptSynthesizer.templateNames.joinToString("、"),
                color = ShadowMuted, fontSize = 10.sp
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MiniAction("合成并运行", ShadowGreen) {
                    if (goal.isNotBlank()) {
                        vm.synthesizeScript(goal)
                        onDismiss()
                    }
                }
                MiniAction("取消", ShadowMuted, onDismiss)
            }
        }
    }
}

@Composable
private fun DialogField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label, fontSize = 11.sp) },
        textStyle = MaterialTheme.typography.bodyMedium,
        shape = RoundedCornerShape(0.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = ShadowSurfaceHigh,
            unfocusedContainerColor = ShadowSurfaceHigh,
            focusedIndicatorColor = ShadowViolet.copy(alpha = 0.4f),
            unfocusedIndicatorColor = Color.Transparent
        )
    )
}

/**
 * 五客安全体系面板：能力目录 + 授权范围 + 安全闸门 + 执行 + 独立校验 + 审计。
 * 高危动作（黑客/红客）必须先经 SecureGate 指纹或密码确认。
 */
@Composable
private fun FiveHatsPanel(
    vm: ShadowViewModel,
    authenticate: (String, String, (Boolean) -> Unit) -> Unit
) {
    val ui = vm.arsenalUiState
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        GlassCard(accent = ShadowRed) {
            Column {
                Text(
                    "五客 · 受控能力目录",
                    color = ShadowRed, fontSize = 14.sp, fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "统一铁律：明确授权范围 → 安全闸门 → 执行 → 独立结果校验 → 完整审计；" +
                        "未授权目标一律阻断，失败与 NOT_VERIFIED 如实留档。",
                    color = ShadowAmber, fontSize = 10.5.sp, lineHeight = 16.sp
                )
                Spacer(Modifier.height(8.dp))
                com.shadow.allthings.security.FiveHats.catalog().forEach { cap ->
                    Column(modifier = Modifier.padding(vertical = 3.dp)) {
                        Text(
                            "· ${cap.kind.label}（${cap.kind.risk}）：${cap.actions.joinToString("、")}",
                            color = MaterialTheme.colorScheme.onSurface, fontSize = 11.5.sp
                        )
                        Text(
                            "授权范围：${cap.scopeRule}｜禁止：${cap.banned}",
                            color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
                        )
                    }
                }
            }
        }

        GlassCard(accent = ShadowViolet) {
            Column {
                Text(
                    "执行授权动作",
                    color = ShadowViolet, fontSize = 14.sp, fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.shadow.allthings.security.HatKind.entries.forEach { kind ->
                        val selected = ui.hatKind == kind
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(0.dp))
                                .background(if (selected) ShadowViolet.copy(alpha = 0.22f) else ShadowSurfaceHigh)
                                .border(
                                    1.dp,
                                    if (selected) ShadowViolet.copy(alpha = 0.55f) else Color(0xFFF2F3F5),
                                    RoundedCornerShape(0.dp)
                                )
                                .clickable { vm.selectHatKind(kind) }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                kind.label,
                                color = if (selected) ShadowViolet else ShadowMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                DialogField(ui.hatTarget, { vm.onHatTargetChange(it) }, "授权目标（包名 / 域名 / IOC）")
                Spacer(Modifier.height(8.dp))
                DialogField(ui.hatAction, { vm.onHatActionChange(it) }, "动作 / 代码 / 样本片段")
                Spacer(Modifier.height(8.dp))
                DialogField(ui.hatScopeNote, { vm.onHatScopeNoteChange(it) }, "授权范围说明（客户/工单号）")
                Spacer(Modifier.height(8.dp))
                DialogField(ui.hatMinutesText, { vm.onHatMinutesTextChange(it) }, "授权有效期（分钟，1~720）")
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("授权攻防演练模式", color = ShadowMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    Switch(
                        checked = ui.hatDrill,
                        onCheckedChange = { vm.onHatDrillChange(it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = ShadowRed.copy(alpha = 0.6f))
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("已获得书面授权", color = ShadowMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    Switch(
                        checked = ui.hatConsent,
                        onCheckedChange = { vm.onHatConsentChange(it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = ShadowGreen.copy(alpha = 0.6f))
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(ui.hatGateHint, color = ShadowAmber, fontSize = 10.5.sp, lineHeight = 16.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(0.dp))
                            .background(ShadowRed.copy(alpha = 0.18f))
                            .border(1.dp, ShadowRed.copy(alpha = 0.4f), RoundedCornerShape(0.dp))
                            .clickable {
                                if (ui.hatBusy) return@clickable
                                authenticate("五客执行确认", "五客可能执行高危动作，需要管理员确认") { ok ->
                                    if (ok) vm.runHat(true)
                                }
                            }
                            .padding(horizontal = 18.dp, vertical = 9.dp)
                    ) {
                        Text(
                            if (ui.hatBusy) "执行中…" else "执行",
                            color = ShadowRed, fontSize = 12.sp
                        )
                    }
                }
            }
        }

        if (ui.hatOutcomes.isNotEmpty()) {
            GlassCard(accent = ShadowGreen) {
                Column {
                    Text(
                        "五客执行与校验记录",
                        color = ShadowGreen, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                    )
                    ui.hatOutcomes.forEach { outcome ->
                        val color = when (outcome.status) {
                            com.shadow.allthings.security.HatStatus.VERIFIED -> ShadowGreen
                            com.shadow.allthings.security.HatStatus.NOT_VERIFIED -> ShadowAmber
                            com.shadow.allthings.security.HatStatus.NEEDS_ADMIN -> ShadowViolet
                            else -> ShadowRed
                        }
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Text("${outcome.status}｜${outcome.detail}", color = color, fontSize = 11.sp)
                            if (outcome.evidence.isNotBlank()) {
                                Text("证据：${outcome.evidence.take(140)}", color = ShadowMuted, fontSize = 9.5.sp)
                            }
                            outcome.trail.takeLast(2).forEach {
                                Text("· $it", color = ShadowMuted, fontSize = 9.5.sp)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}
