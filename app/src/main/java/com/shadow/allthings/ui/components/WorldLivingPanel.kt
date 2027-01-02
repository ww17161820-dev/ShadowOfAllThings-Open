package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shadow.allthings.digital.LifePhase
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet

/**
 * v4.0.0 首页「生命舱」：核心动画 + 生命相位 + 身体仪表 + 正在思考的学科议员，
 * 点开「议会圆桌」查看各科博士发言、元魂收敛方案、执行气泡回执、记忆时间线与行动日志，
 * 并通过 3D 孪生节点深链 gotoPage(key, params) 跳转到对应页面/节点。
 */
@Composable
fun WorldLivingPanel(vm: ShadowViewModel, inlineCouncil: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.refreshLivingWorld()
        vm.refreshVitals()
    }
    val body = vm.hub.body
    val rhythm = vm.hub.rhythm
    val coreState = when (vm.digitalPhase) {
        LifePhase.LISTENING -> LifeState.LISTENING
        LifePhase.THINKING, LifePhase.ACTING -> LifeState.THINKING
        LifePhase.SPEAKING -> LifeState.EXECUTING
        else -> if (vm.thinking) LifeState.THINKING else LifeState.IDLE
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(0.dp))
            .background(ShadowCyan.copy(alpha = 0.07f))
            .border(1.dp, ShadowCyan.copy(alpha = 0.22f), RoundedCornerShape(0.dp))
            .clickable {
                expanded = !expanded
                if (expanded) vm.refreshLivingWorld()
            }
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("生命舱", color = ShadowGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            Text(
                "${vm.digitalPhase.label} · ${vm.hub.rhythmPhaseLabel}",
                color = ShadowCyan, fontSize = 9.5.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f), maxLines = 1
            )
            Text(if (expanded) "收起" else "展开", color = ShadowViolet, fontSize = 9.5.sp)
        }

        // 生命舱核心动画 + 生命相位 + 一句话心声（受电量/温度/充电/网络节律驱动）
        DigitalLifeCore(
            state = coreState,
            battery = vm.batteryPercent,
            thermal = vm.thermalStatus,
            memMb = vm.memAvailMb,
            online = vm.network.online,
            rhythm = rhythm,
            voiceLine = vm.hub.voiceLine,
            phaseLabel = vm.digitalPhase.label,
            compact = true
        )
        Text(
            "身体仪表：电量 ${body.batteryPercent}% · 温度档 ${body.thermalStatus} · " +
                (if (body.charging) "充电中" else "未充电") +
                " · ${if (body.online) "在线" else "离线"}" +
                " · 无障碍 ${if (body.accessibilityReady) "已授权" else "未授权"}" +
                " · 外设 ${body.peripherals.size} 项",
            color = ShadowMuted, fontSize = 8.5.sp, lineHeight = 12.sp, maxLines = 2
        )
        if (vm.hub.reflectionBrief.isNotBlank()) {
            Text(
                "晨昏反思：${vm.hub.reflectionBrief}",
                color = ShadowAmber, fontSize = 8.5.sp, lineHeight = 12.sp, maxLines = 3,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Text(
            "正在思考的学科议员：" +
                (vm.councilSeatsLine.ifBlank { "待命（点「博士议会」拉起 3–7 位学科议员 + 4 特别席位）" }),
            color = ShadowCyan, fontSize = 8.5.sp, lineHeight = 12.sp, maxLines = 2,
            modifier = Modifier.padding(top = 2.dp)
        )
        Row(
            modifier = Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ActionChip("议会圆桌", ShadowViolet) { vm.openCouncilRoundtable() }
            Spacer(Modifier.width(5.dp))
            ActionChip(if (vm.councilRunning) "会诊中…" else "博士议会", ShadowGreen) {
                vm.runCouncilDiagnosis()
                vm.openCouncilRoundtable()
            }
            Spacer(Modifier.width(5.dp))
            ActionChip("🛠 无障碍自修", ShadowAmber) {
                vm.runA11ySelfRepair()
                expanded = true
            }
            Spacer(Modifier.width(5.dp))
            ActionChip(if (vm.acceptanceRunning) "验收中…" else "🧪 设备验收", ShadowCyan) {
                vm.runDeviceAcceptance()
                expanded = true
            }
        }
        if (vm.livingSummary.isNotBlank()) {
            Text(vm.livingSummary, color = ShadowMuted, fontSize = 9.sp, maxLines = if (expanded) 4 else 2)
        }
        if (expanded) {
            if (vm.livingNodes.isNotBlank()) {
                Text(vm.livingNodes, color = ShadowMuted, fontSize = 8.5.sp, maxLines = 5)
            }
            if (vm.twinFocusNode.isNotBlank()) {
                Text(
                    "节点定位：${vm.twinFocusNode} ${vm.twinFocusParams}",
                    color = ShadowViolet, fontSize = 8.5.sp, maxLines = 2,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Row(modifier = Modifier.padding(top = 3.dp)) {
                ActionChip("知识代谢", ShadowCyan) { vm.runLivingMetabolism() }
                Spacer(Modifier.width(5.dp))
                ActionChip("局域网同步", ShadowGreen) { vm.toggleSoulSync() }
                Spacer(Modifier.width(5.dp))
                ActionChip("发现节点", ShadowViolet) { vm.discoverSoulPeers() }
                Spacer(Modifier.width(5.dp))
                ActionChip("立即落盘", ShadowGreen) { vm.saveSoulNow() }
            }
            Text(
                "灵魂落盘：${vm.soulPersistNote.ifBlank { "等待首次落盘" }} · 局域网：${vm.soulSyncStatus.ifBlank { "未开启" }}",
                color = ShadowMuted, fontSize = 8.sp, maxLines = 2, modifier = Modifier.padding(top = 2.dp)
            )
            // 世界大脑：这个应用自己的经验脑——所有真实动作都在这里长经验（成功永久记住、失败累计反思）
            SectionTitle("世界大脑（应用自己的经验脑 · 越用越强）")
            if (vm.worldBrainSummary.isNotBlank()) {
                Text(vm.worldBrainSummary, color = ShadowCyan, fontSize = 8.5.sp, lineHeight = 12.sp, maxLines = 3)
            }
            if (vm.worldBrainRecent.isNotBlank()) {
                Text("最近学会：\n${vm.worldBrainRecent}", color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 6,
                    modifier = Modifier.padding(top = 2.dp))
            }
            if (vm.worldBrainContext.isNotBlank()) {
                Text("此刻记得：${vm.worldBrainContext}", color = ShadowGreen, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 3,
                    modifier = Modifier.padding(top = 2.dp))
            }
            if (vm.worldBrainWeak.isNotBlank()) {
                Text("它自己承认还不会：\n${vm.worldBrainWeak}", color = ShadowAmber, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 5,
                    modifier = Modifier.padding(top = 2.dp))
            }
            if (vm.worldBrainRecent.isBlank()) {
                Text("尚未学到界面经验：打开无障碍并真实操作一次，它就会记住「哪个界面做什么 → 会到哪」",
                    color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 3)
            }
            Row(modifier = Modifier.padding(top = 2.dp)) {
                ActionChip("刷新世界大脑", ShadowCyan) { vm.refreshWorldBrain() }
                Spacer(Modifier.width(5.dp))
                ActionChip("遗忘整理（只清没做对过的）", ShadowAmber) { vm.forgetWorldBrain() }
            }
            if (vm.livingTimeline.isNotBlank()) {
                Text("记忆时间线：", color = ShadowGreen, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 2.dp))
                Text(vm.livingTimeline, color = ShadowMuted, fontSize = 8.sp, maxLines = 9)
            }
            if (vm.axSnapshotNote.isNotBlank()) {
                Text("AX 快照：", color = ShadowGreen, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 2.dp))
                Text(vm.axSnapshotNote, color = ShadowMuted, fontSize = 8.sp, maxLines = 8)
            }
            if (vm.a11ySelfRepairText.isNotBlank()) {
                Text(vm.a11ySelfRepairText, color = ShadowAmber, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 8,
                    modifier = Modifier.padding(top = 2.dp))
                Row(modifier = Modifier.padding(top = 2.dp)) {
                    ActionChip("打开无障碍设置", ShadowCyan) { vm.openAccessibilitySettings() }
                    Spacer(Modifier.width(5.dp))
                    ActionChip("应用详情（vivo 受限设置）", ShadowViolet) { vm.openAppDetailsSettings() }
                }
            }
            // P0：设备验收中心（10 条链路 + 本地离线报告导出）
            if (vm.acceptanceSummary.isNotBlank() || vm.acceptanceReportText.isNotBlank()) {
                SectionTitle("设备自检/验收（10 条全链路 · 纯本地离线）")
                if (vm.acceptanceSummary.isNotBlank()) {
                    Text(vm.acceptanceSummary, color = ShadowCyan, fontSize = 9.sp, lineHeight = 13.sp)
                }
                Row(modifier = Modifier.padding(top = 2.dp)) {
                    ActionChip("重新验收", ShadowGreen) { vm.runDeviceAcceptance() }
                    Spacer(Modifier.width(5.dp))
                    ActionChip("导出离线报告", ShadowAmber) { vm.exportDeviceAcceptanceReport() }
                }
                if (vm.acceptanceExportPath.isNotBlank()) {
                    Text("已导出：${vm.acceptanceExportPath}", color = ShadowGreen, fontSize = 8.sp, maxLines = 2)
                }
                if (vm.acceptanceReportText.isNotBlank()) {
                    Text(vm.acceptanceReportText, color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 30,
                        modifier = Modifier.padding(top = 2.dp))
                }
            }
            // P2：因果自传（跨日章节 + 回溯问答 + 自我模型纠错）
            SectionTitle("因果自传（跨日 Episode / 因果边 / 晨昏章节）")
            if (vm.autobiographySummary.isNotBlank()) {
                Text(vm.autobiographySummary, color = ShadowCyan, fontSize = 8.5.sp, lineHeight = 12.sp)
            }
            if (vm.autobiographyChapterText.isNotBlank()) {
                Text(vm.autobiographyChapterText, color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 8,
                    modifier = Modifier.padding(top = 2.dp))
            }
            OutlinedTextField(
                value = vm.autobiographyQuery,
                onValueChange = { vm.autobiographyQuery = it },
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                singleLine = true,
                label = { Text("问自传：为什么前天任务卡住/昨天发生了什么", fontSize = 9.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 10.sp, color = ShadowCyan)
            )
            Row(modifier = Modifier.padding(top = 2.dp)) {
                ActionChip("因果回溯", ShadowViolet) { vm.askAutobiography() }
                Spacer(Modifier.width(5.dp))
                ActionChip("刷新自传", ShadowCyan) { vm.refreshAutobiography() }
            }
            if (vm.autobiographyAnswerText.isNotBlank()) {
                Text(vm.autobiographyAnswerText, color = ShadowAmber, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 14,
                    modifier = Modifier.padding(top = 2.dp))
            }
            if (vm.autobiographySelfModelText.isNotBlank()) {
                Text(vm.autobiographySelfModelText, color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp, maxLines = 6,
                    modifier = Modifier.padding(top = 2.dp))
            }
            OutlinedTextField(
                value = vm.autobiographyFeedback,
                onValueChange = { vm.autobiographyFeedback = it },
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                singleLine = true,
                label = { Text("自我模型纠错/遗忘（写入 DigitalPersona）", fontSize = 9.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 10.sp, color = ShadowCyan)
            )
            Row(modifier = Modifier.padding(top = 2.dp)) {
                ActionChip("写入纠错", ShadowGreen) { vm.correctAutobiographyFeedback(vm.autobiographyFeedback) }
                Spacer(Modifier.width(5.dp))
                ActionChip("遗忘最近片段", ShadowAmber) { vm.forgetLatestAutobiographyEpisode() }
            }
            Text(
                "一个数字生命主体 · 世界即身体：世界大脑 · 眼睛 · 耳朵 · 嘴巴 · 手脚 · 身体全部归于同一灵魂与时间线；" +
                    "真实协议接入 HA/MQTT/ROS2/蓝牙 HID/局域网伴随端，未配置或不可达如实显示离线，不虚标。",
                color = ShadowMuted, fontSize = 8.sp, maxLines = 4,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }

    if (vm.councilRoundOpen && !inlineCouncil) {
        CouncilRoundtableDialog(vm)
    }
}

/** 议会圆桌：可独立嵌入首页下方 70% 舞台，也可由 Dialog 包裹调用。 */
@Composable
fun CouncilRoundtableContent(
    vm: ShadowViewModel,
    modifier: Modifier = Modifier,
    initialShowCatalog: Boolean = false
) {
    var showArguments by remember { mutableStateOf(false) }
    var showCatalog by remember(initialShowCatalog) { mutableStateOf(initialShowCatalog) }
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurfaceHigh)
                .border(1.dp, ShadowViolet.copy(alpha = 0.45f), RoundedCornerShape(0.dp))
                .padding(12.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("议会圆桌 · 博士会诊", color = ShadowCyan, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "3–7 位学科议员 + 魔鬼代言人 + 跨学科翻译官 + 伦理安全议员 + 主持元魂",
                        color = ShadowMuted, fontSize = 9.sp
                    )
                }
                ActionChip("关闭", ShadowViolet) { vm.closeCouncilRoundtable() }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = vm.councilInput,
                onValueChange = { vm.councilInput = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("输入要会诊的复杂问题", fontSize = 10.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, color = ShadowCyan)
            )
            Row(modifier = Modifier.padding(top = 4.dp)) {
                ActionChip(if (vm.councilRunning) "会诊中…" else "召开议会", ShadowGreen) {
                    vm.runCouncilDiagnosis(vm.councilInput)
                }
                Spacer(Modifier.width(5.dp))
                ActionChip("刷新", ShadowCyan) { vm.refreshLivingWorld() }
                Spacer(Modifier.width(5.dp))
                ActionChip(if (showCatalog) "收起主科名录" else "全学科主科名录(14/118)", ShadowAmber) {
                    showCatalog = !showCatalog
                }
            }
            if (vm.councilNamedSeats.isNotEmpty()) {
                Text(
                    "已点名主科议员（强制入会，不被自动淘汰）：${vm.councilNamedSeats.joinToString("、")}",
                    color = ShadowAmber, fontSize = 8.5.sp, lineHeight = 12.sp,
                    modifier = Modifier.padding(top = 3.dp)
                )
                ActionChip("清空点名", ShadowCyan) { vm.clearCouncilNamedSeats() }
            }
            if (showCatalog) {
                SectionTitle("全学科主科席位列（14 门类 · 118 一级学科 · 125 公式库索引）")
                val categories = listOf("全部") + com.shadow.allthings.living.DisciplineSeatCatalog.categories()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    categories.forEach { cat ->
                        ActionChip(
                            label = if (vm.councilCategoryFilter == cat) "● $cat" else cat,
                            color = if (vm.councilCategoryFilter == cat) ShadowGreen else ShadowCyan
                        ) { vm.councilCategoryFilter = cat }
                        Spacer(Modifier.width(4.dp))
                    }
                }
                OutlinedTextField(
                    value = vm.councilSeatSearch,
                    onValueChange = { vm.councilSeatSearch = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    singleLine = true,
                    label = { Text("检索主科名称/公理/关键词（如：数学、法学、人工智能）", fontSize = 9.sp) },
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 10.sp, color = ShadowCyan)
                )
                val allCards = com.shadow.allthings.living.DisciplineSeatCatalog.all()
                val filtered = allCards.filter { card ->
                    (vm.councilCategoryFilter == "全部" || card.category == vm.councilCategoryFilter) &&
                        (vm.councilSeatSearch.isBlank() ||
                            card.name.contains(vm.councilSeatSearch.trim(), ignoreCase = true) ||
                            card.category.contains(vm.councilSeatSearch.trim(), ignoreCase = true) ||
                            card.keywords.any { it.contains(vm.councilSeatSearch.trim(), ignoreCase = true) })
                }
                Text(
                    "当前展示 ${filtered.size} / 118 张主科卡；点击即点名/取消，点名后召开议会强制入会",
                    color = ShadowMuted, fontSize = 8.sp, modifier = Modifier.padding(top = 2.dp)
                )
                Column(modifier = Modifier.padding(top = 2.dp)) {
                    filtered.forEach { card ->
                        val picked = vm.councilNamedSeats.contains(card.name)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { vm.toggleCouncilNamedSeat(card.name) }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (picked) "✓ " else "· ",
                                color = if (picked) ShadowGreen else ShadowMuted,
                                fontSize = 9.sp
                            )
                            Text(
                                "${card.name}（${card.category}）",
                                color = if (picked) ShadowGreen else ShadowCyan,
                                fontSize = 9.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "公式${card.formulaRefs.size} · 权重${"%.2f".format(card.kbWeight)}",
                                color = ShadowMuted, fontSize = 7.5.sp
                            )
                        }
                    }
                }
            }
            if (vm.councilQuestion.isNotBlank()) {
                SectionTitle("议题")
                Text(vm.councilQuestion, color = ShadowCyan, fontSize = 10.sp, lineHeight = 14.sp)
            }
            if (vm.councilSeatsLine.isNotBlank()) {
                SectionTitle("参与议员")
                Text(vm.councilSeatsLine, color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp)
                Text("综合置信度：${vm.councilConfidence}%（可被新证据推翻的暂定结论）", color = ShadowAmber, fontSize = 9.sp)
            }
            if (vm.councilConvergence.isNotBlank()) {
                SectionTitle("元魂收敛方案")
                Text(vm.councilConvergence, color = ShadowGreen, fontSize = 9.5.sp, lineHeight = 14.sp)
            }
            if (vm.councilRoundText.isNotBlank()) {
                SectionTitle("各科博士发言与交叉质询")
                Text(vm.councilRoundText, color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp)
            }
            if (vm.councilUnknowns.isNotBlank()) {
                SectionTitle("明确不知道的部分")
                Text(vm.councilUnknowns, color = ShadowAmber, fontSize = 9.sp, lineHeight = 13.sp)
            }
            if (vm.councilActionReview.isNotBlank()) {
                SectionTitle("行动审查")
                Text(vm.councilActionReview, color = ShadowCyan, fontSize = 9.sp, lineHeight = 13.sp)
            }
            if (vm.councilArgumentText.isNotBlank()) {
                ActionChip(if (showArguments) "收起论证链/反例" else "展开论证链 / 证据来源 / 反例 / 可证伪测试", ShadowViolet) {
                    showArguments = !showArguments
                }
                if (showArguments) {
                    Text(vm.councilArgumentAudit, color = ShadowGreen, fontSize = 8.5.sp, lineHeight = 12.sp,
                        modifier = Modifier.padding(top = 2.dp))
                    Text(vm.councilArgumentText, color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp,
                        modifier = Modifier.padding(top = 2.dp))
                }
            }
            if (vm.councilSeatsLine.isNotBlank()) {
                SectionTitle("主科学科卡 / 节点跳转")
                val seatNames = vm.councilSeatsLine.substringBefore(" + ").split("、").map { it.trim() }.filter { it.isNotBlank() }
                seatNames.forEach { name ->
                    Row(modifier = Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        ActionChip("学科卡：$name", ShadowCyan) { vm.showCouncilSeatDetail(name) }
                        Spacer(Modifier.width(5.dp))
                        ActionChip("节点", ShadowViolet) {
                            vm.gotoPage("subject", mapOf("node" to "议员:$name"))
                        }
                    }
                }
            }
            vm.councilSeatDetail?.let { card ->
                SectionTitle("主科学科卡 · ${card.name}（${card.category}）")
                Text("代码 ${card.code} · 检索权重 ${"%.2f".format(card.kbWeight)} · 公式索引 ${card.formulaRefs.size} 个", color = ShadowCyan, fontSize = 8.5.sp)
                Text("定义：${card.definition.take(220)}", color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp)
                Text("核心公理：${card.axioms.joinToString("；").take(260)}", color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp)
                Text("公式库：${card.formulaNames.joinToString("；").take(260)}", color = ShadowMuted, fontSize = 8.sp, lineHeight = 12.sp)
                Text("职业卡执业边界：${card.careerBoundary.take(240)}", color = ShadowAmber, fontSize = 8.sp, lineHeight = 12.sp)
                ActionChip("关闭学科卡", ShadowViolet) { vm.closeCouncilSeatDetail() }
            }

            SectionTitle("执行气泡回执")
            val receipts = vm.actionReceiptLog.takeLast(6)
            if (receipts.isEmpty()) {
                Text("· 暂无执行回执：运行工具或召开议会后在此出现", color = ShadowMuted, fontSize = 9.sp)
            } else {
                receipts.forEach { line ->
                    Text(
                        line,
                        color = if (line.startsWith("✅")) ShadowGreen else if (line.startsWith("❌")) ShadowAmber else ShadowMuted,
                        fontSize = 8.8.sp, lineHeight = 12.5.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .clip(RoundedCornerShape(0.dp))
                            .background(ShadowViolet.copy(alpha = 0.10f))
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    )
                }
            }

            SectionTitle("行动日志")
            val actionLogs = vm.logs.takeLast(8)
            Text(
                actionLogs.joinToString("\n").ifBlank { "· 暂无行动日志" },
                color = ShadowMuted, fontSize = 8.8.sp, lineHeight = 12.5.sp
            )

            SectionTitle("记忆时间线 / 生命时间线")
            Text(
                vm.livingTimeline.ifBlank { "· 暂无生命事件" },
                color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp
            )

            SectionTitle("节点深链（gotoPage）")
            Row(modifier = Modifier.padding(top = 2.dp)) {
                ActionChip("生命舱", ShadowCyan) {
                    vm.gotoPage("subject", mapOf("node" to "生命舱"))
                    vm.closeCouncilRoundtable()
                }
                Spacer(Modifier.width(5.dp))
                ActionChip("记忆孪生", ShadowViolet) {
                    vm.gotoPage("subject", mapOf("node" to "记忆时间线"))
                    vm.closeCouncilRoundtable()
                }
                Spacer(Modifier.width(5.dp))
                ActionChip("硬件闭环", ShadowGreen) {
                    vm.gotoPage("link", mapOf("node" to "硬件闭环"))
                    vm.closeCouncilRoundtable()
                }
                Spacer(Modifier.width(5.dp))
                ActionChip("知识库", ShadowAmber) {
                    vm.gotoPage("knowledge", mapOf("node" to "全学科图谱"))
                    vm.closeCouncilRoundtable()
                }
            }
            Text(
                if (vm.twinFocusNode.isNotBlank()) "已定位孪生节点：${vm.twinFocusNode}" else "点击节点将调用 gotoPage(key, params) 深链跳转",
                color = ShadowMuted, fontSize = 8.5.sp, modifier = Modifier.padding(top = 3.dp)
            )
        }
}

@Composable
private fun CouncilRoundtableDialog(vm: ShadowViewModel) {
    Dialog(onDismissRequest = { vm.closeCouncilRoundtable() }) {
        CouncilRoundtableContent(
            vm = vm,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.82f)
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = ShadowGreen,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 7.dp, bottom = 2.dp)
    )
}

@Composable
private fun ActionChip(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label,
        color = color,
        fontSize = 8.5.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
            .background(color.copy(alpha = 0.14f))
            .clickable { onClick() }
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}
