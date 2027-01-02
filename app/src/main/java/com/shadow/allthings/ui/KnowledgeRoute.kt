package com.shadow.allthings.ui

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.ui.components.Pill
import com.shadow.allthings.ui.components.CrossPageStatusStrip
import com.shadow.allthings.ui.components.MinimalStructureCard
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import com.shadow.feature.knowledge.KnowledgeScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 批次 F4：app 侧路由壳。
 * 把注入的单一 UiState、动作实现（ViewModel 实现 KnowledgeActions）与跨页唯一状态条 /
 * 知识图谱与分子结构卡 / 学科实验室弹窗 / 自进化弹窗接到 :feature:knowledge，
 * 页面模块本身不反向依赖 app（实验室与进化引擎仍留在 app）。
 */
@Composable
fun KnowledgeRoute(vm: ShadowViewModel) {
    KnowledgeScreen(
        state = vm.knowledgeUiState,
        actions = vm,
        statusStrip = { CrossPageStatusStrip(vm, "knowledge") },
        nebulaCard = { nodes, onTap ->
            MinimalStructureCard(
                mode = Spatial3DMode.NEBULA,
                title = "百万宝库 · 知识图谱",
                hint = if (nodes.isEmpty()) {
                    "暂无检索词条：输入关键词检索后，图谱自动绑定真实结果"
                } else {
                    "星云绑定 ${nodes.size} 条真实词条，轻触节点即按其标题重新检索"
                },
                height = 200.dp,
                labels = nodes,
                onNodeTap = onTap
            )
        },
        moleculeCard = { formula, onTap ->
            MinimalStructureCard(
                mode = Spatial3DMode.MOLECULE,
                title = "数理化实验室 · 分子结构模型",
                hint = "当前化学式 $formula 的实时解析（原子球 + 化学键），轻触原子即检索其结构",
                height = 176.dp,
                labels = listOf(formula),
                onNodeTap = { onTap() }
            )
        },
        disciplineDialog = { engineId, onClose -> DisciplineQuickDialog(vm, engineId, onClose) },
        evolutionDialog = { onClose -> EvolutionDialog(vm, onClose) }
    )
}

@Composable
private fun DisciplineQuickDialog(vm: ShadowViewModel, engineId: String, onClose: () -> Unit) {
    val engine = androidx.compose.runtime.remember(engineId) {
        com.shadow.allthings.lab.OmniDisciplineLab.find(engineId)
    } ?: return
    var query by androidx.compose.runtime.remember(engineId) {
        androidx.compose.runtime.mutableStateOf(engine.sampleQuery)
    }
    var result by androidx.compose.runtime.remember(engineId) {
        androidx.compose.runtime.mutableStateOf<com.shadow.allthings.lab.LabResult?>(null)
    }
    var busy by androidx.compose.runtime.remember(engineId) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Dialog(onDismissRequest = { if (!busy) onClose() }) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowGreen.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                .padding(18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${engine.index}. ${engine.name}",
                        color = ShadowGreen, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                    )
                    Text("${engine.category.label} · 端侧沙箱 · 断网可用", color = ShadowMuted, fontSize = 10.sp)
                }
                Pill("24 学科", ShadowViolet)
            }
            Spacer(Modifier.height(6.dp))
            Text(engine.summary, color = ShadowMuted, fontSize = 11.sp, lineHeight = 16.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("输入本题参数或问题…", fontSize = 12.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowGreen.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowGreen.copy(alpha = 0.18f))
                        .border(1.dp, ShadowGreen.copy(alpha = 0.4f), RoundedCornerShape(0.dp))
                        .clickable(enabled = !busy && query.isNotBlank()) {
                            busy = true
                            scope.launch {
                                result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                    com.shadow.allthings.lab.OmniDisciplineLab.solve(query, engine.id)
                                }
                                busy = false
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) { Text(if (busy) "沙箱运算中…" else "立即运算", color = ShadowGreen, fontSize = 12.sp) }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowViolet.copy(alpha = 0.16f))
                        .clickable(enabled = !busy) {
                            onClose()
                            vm.send(query)
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) { Text("发到对话", color = ShadowViolet, fontSize = 12.sp) }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowSurfaceHigh)
                        .clickable(enabled = !busy) { onClose() }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) { Text("关闭", color = ShadowMuted, fontSize = 12.sp) }
            }
            result?.let { r ->
                Spacer(Modifier.height(10.dp))
                Text(
                    if (r.ok) "✅ ${r.harness} · ${r.elapsedMs}ms" else "❌ ${r.error}",
                    color = if (r.ok) ShadowGreen else ShadowAmber, fontSize = 11.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    r.output,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .verticalScroll(rememberScrollState())
                )
            }
        }
    }
}

@Composable
private fun EvolutionDialog(vm: ShadowViewModel, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var topic by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var report by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    var history by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    var total by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }

    fun refreshHistory() {
        val m = com.shadow.allthings.core.evolution.EvolutionEngine.history(ctx)
        val arr = m.optJSONArray("sessions")
        total = m.optInt("total", 0)
        history = buildString {
            if (arr == null || arr.length() == 0) {
                append("（还没有进化记录——联网首次进化后会在这里留下快照）")
            } else {
                append("进化档案（最近 5 次快照）：\n")
                for (i in (arr.length() - 1).coerceAtMost(4) downTo 0) {
                    val s = arr.optJSONObject(i) ?: continue
                    val at = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT)
                        .format(java.util.Date(s.optLong("at", s.optLong("fetchedAt", 0))))
                    append("  · ").append(at).append(" 「").append(s.optString("topic").take(24))
                    if (s.has("blocked")) {
                        append("」进化暂停：").append(s.optString("blocked").take(30))
                    } else {
                        append("」抓 ").append(s.optInt("fetched", 0))
                            .append(" 条 · 吸收 ").append(s.optInt("absorbed", 0)).append(" 条")
                    }
                    append("\n")
                }
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) { refreshHistory() }

    Dialog(onDismissRequest = { if (!busy) onClose() }) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowGreen.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                .padding(18.dp)
        ) {
            Text("⚡ 自进化引擎", color = ShadowGreen, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "离线=固化：镜像+引擎+脚本完整可用，一条不少。\n" +
                    "联网=进化：自动实查现实世界公开网页（维基百科 / Hacker News / GitHub），" +
                    "与本地知识 diff 去重后吸收进进化层，越用越强。\n" +
                    "全程零云端大模型 API；会诊「明确不知道」的盲区也会自动定向进化补新。",
                color = ShadowMuted, fontSize = 11.sp, lineHeight = 17.sp
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = topic,
                onValueChange = { topic = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("进化主题，如：量子计算 最新进展", fontSize = 12.sp) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ShadowSurfaceHigh,
                    unfocusedContainerColor = ShadowSurfaceHigh,
                    focusedIndicatorColor = ShadowGreen.copy(alpha = 0.4f),
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            if (report.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    report,
                    color = if (report.contains("未吸收任何新知识") || report.contains("暂停")) ShadowAmber else ShadowGreen,
                    fontSize = 10.5.sp, lineHeight = 16.sp
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(history, color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 15.sp)
            Text(
                "进化层现有 $total 条新知识（检索时进化层优先、只读镜像兜底，镜像永不改写）",
                color = ShadowCyan, fontSize = 9.5.sp
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowGreen.copy(alpha = 0.18f))
                        .clickable {
                            if (busy) return@clickable
                            busy = true
                            scope.launch {
                                val r = withContext(Dispatchers.IO) {
                                    if (!vm.capabilityOn("web_skills")) null
                                    else com.shadow.allthings.core.evolution.EvolutionEngine.evolve(ctx, topic)
                                }
                                report = r?.render()
                                    ?: "全网能力卡总闸已关闭，进化暂停——固化能力完整可用，不受影响。"
                                busy = false
                                refreshHistory()
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        if (busy) "进化中（真实联网实查）…" else "开始进化",
                        color = ShadowGreen, fontSize = 12.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(0.dp))
                        .background(ShadowSurfaceHigh)
                        .clickable { if (!busy) onClose() }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) { Text("关闭", color = ShadowMuted, fontSize = 12.sp) }
            }
        }
    }
}
