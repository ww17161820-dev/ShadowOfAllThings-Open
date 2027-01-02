package com.shadow.allthings.ui.components

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shadow.allthings.ui.Page
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet

/** v2.3.1 五大分类：主页只留「＋ 全部功能」入口，所有黑科技按类收拢。 */
data class FunctionCategory(
    val id: String,
    val title: String,
    val subtitle: String,
    val color: Color
)

val functionCategories: List<FunctionCategory> = listOf(
    FunctionCategory("daily", "常用与调度", "全机应用 · 系统体检 · 悬浮球 · 连续语音", ShadowGreen),
    FunctionCategory("a11y_hw", "全平台无障碍与外设", "全端无障碍 · 红外 · 蓝牙 HID · NFC/传感器 · 跨端总线", ShadowCyan),
    FunctionCategory("research", "博士研究院与知识", "1.16 GB 知识库 · 24 门学科 · 自主上网 · 结构图谱 · 35 卡", ShadowViolet),
    FunctionCategory("experts", "万物专家中心", "24,560 个画像全部绑定真实能力 · 4 个专家团真跑 · 全体专家大会诊", ShadowCyan),
    FunctionCategory("evolve", "自进化与技能库", "口述造技能 · 模板导入导出 · 定时工作流", ShadowAmber),
    FunctionCategory("digital", "数字人 · 语音 · 金标", "六器官总装 · 拟人语音 · 十万金标真实自测", ShadowCyan),
    FunctionCategory("security", "系统与安全", "三道红线 · 审计日志 · 默认桌面 · 设置", ShadowRed)
)

@Composable
fun FunctionCenterPanel(
    vm: ShadowViewModel,
    selected: String?,
    onSelect: (String?) -> Unit,
    onClose: () -> Unit
) {
    BackHandler {
        if (selected != null) onSelect(null) else onClose()
    }
    var researchOpen by remember { mutableStateOf(false) }
    var researchQuery by remember { mutableStateOf("") }
    val importSkillLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importSkillTemplates(uri)
    }
    val exportSkillLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.exportSkillTemplates(uri)
    }
    LaunchedEffect(selected) {
        if (selected == "research") vm.capabilityDeckExpanded = true
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF1E2126))
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp)
        ) {
            val current = functionCategories.firstOrNull { it.id == selected }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (current == null) "全部功能 · ${functionCategories.size} 大分类" else "全部功能 · ${current.title}",
                        color = ShadowCyan, fontSize = 16.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (current == null) "主页只留入口；后台全部能力、35 张能力卡与 1.16 GB 知识库零删除，全部分类收拢"
                        else current.subtitle,
                        color = ShadowMuted, fontSize = 10.sp
                    )
                }
                if (selected != null) {
                    SmallBtn("← 全部分类", ShadowViolet) { onSelect(null) }
                    Spacer(Modifier.width(6.dp))
                }
                SmallBtn("返回博士", ShadowViolet, onClose)
            }
            Spacer(Modifier.height(10.dp))

            if (selected == null) {
                functionCategories.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { cat ->
                            Column(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(0.dp))
                                    .background(cat.color.copy(alpha = 0.10f))
                                    .border(1.dp, cat.color.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                                    .clickable { onSelect(cat.id) }
                                    .padding(12.dp)
                            ) {
                                Text(cat.title, color = cat.color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(3.dp))
                                Text(cat.subtitle, color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 13.sp)
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    functionCategories.forEach { cat ->
                        SmallBtn(cat.title, if (cat.id == selected) cat.color else ShadowMuted) { onSelect(cat.id) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                when (selected) {
                    "daily" -> DailyCategory(vm)
                    "a11y_hw" -> A11yHardwareCategory(vm, onClose)
                    "research" -> ResearchCategory(vm, onClose) { researchOpen = true }
                    "experts" -> ExpertCategory(vm, onClose)
                    "evolve" -> EvolveCategory(vm, onClose, importSkillLauncher, exportSkillLauncher)
                    "digital" -> DigitalCategory(vm, onClose)
                    "security" -> SecurityCategory(vm, onClose)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (researchOpen) {
        Dialog(onDismissRequest = { researchOpen = false }) {
            Column(
                Modifier
                    .fillMaxWidth(0.92f)
                    .clip(RoundedCornerShape(0.dp))
                    .background(Color(0xFF1E2126))
                    .border(1.dp, ShadowViolet.copy(alpha = 0.45f), RoundedCornerShape(0.dp))
                    .padding(16.dp)
            ) {
                Text("自主上网研究", color = ShadowCyan, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("像现实博士一样检索多源、净化防注入、抽取摘要并沉淀进本地大脑。", color = ShadowMuted, fontSize = 10.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = researchQuery,
                    onValueChange = { researchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("输入要研究的问题，例如：Android 16 无障碍新特性") },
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
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SmallBtn("取消", ShadowMuted) { researchOpen = false }
                    Spacer(Modifier.width(8.dp))
                    SmallBtn("开始检索并学习", ShadowGreen) {
                        val q = researchQuery.trim()
                        if (q.isNotBlank()) {
                            researchOpen = false
                            onClose()
                            vm.startWebResearch(q)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpertCategory(vm: ShadowViewModel, onClose: () -> Unit) {
    ActionGrid(
        listOf(
            ActionItem("打开万物专家中心（搜索 / 收藏 / 专家团）", ShadowCyan) { onClose(); vm.openExpertCenter() },
            ActionItem("让专家团帮我做方案", ShadowGreen) { onClose(); vm.openExpertCenter(); vm.runExpertTeam("帮我把这个想法做成方案") },
            ActionItem("叫测试专家检查应用", ShadowAmber) { onClose(); vm.openExpertCenter("测试"); vm.runExpertTeam("叫测试专家检查应用", "team:engineering") },
            ActionItem("搜索数据专家", ShadowViolet) { onClose(); vm.openExpertCenter("数据") }
        )
    )
    InfoCard(
        "万物专家中心（口径）",
        "24,560 个画像 = 118 学科 + 97 行业 + 14,640 职业 + 9,581 技能 + 35 能力卡 + 89 工具；24,560 个画像 + 24 位 P0 专家全部绑定真实本地执行器（学科引擎 / 行业·职业卡脚本 / 技能执行器 / 能力卡自检 / 白名单工具 / 全体专家大会诊）。\n" +
            "全部为虚拟专家画像 / 专家视角，不是真人专家；骨架与旧版降权标注；高危动作停在「待你确认」。\n" +
            "也可在对话里直接说：打开专家中心 / 叫测试专家检查应用 / 让专家团帮我做方案。"
    )
}

@Composable
private fun DailyCategory(vm: ShadowViewModel) {
    ActionGrid(
        listOf(
            ActionItem(if (vm.appSchedulerOpen) "收起全机应用调度" else "全机应用调度 / 喊名秒开", ShadowViolet) { vm.toggleAppScheduler() },
            ActionItem(if (vm.selfAuditRunning) "体检中…" else "一键全系统体检", ShadowGreen) { vm.runSelfAudit() },
            ActionItem(if (vm.bubbleOn) "关闭全屏悬浮球" else "全屏悬浮球", ShadowGreen) { vm.toggleBubble() },
            ActionItem(if (vm.handsFreeOn) "关闭语音连续对话" else "语音连续对话 / 免提", ShadowCyan) { vm.toggleHandsFree() },
            ActionItem("识屏编号", ShadowCyan) { vm.readScreenOnce() },
            ActionItem("自主探索", ShadowViolet) { vm.send("自主探索：打开设置并找到显示设置") },
            ActionItem(if (vm.arsenalUiState.recordingDemo) "结束造卡（${vm.arsenalUiState.recordedSteps}）" else "演示造卡", if (vm.arsenalUiState.recordingDemo) ShadowRed else ShadowViolet) {
                if (vm.arsenalUiState.recordingDemo) vm.stopDemoRecord() else vm.startDemoRecord()
            },
            ActionItem(if (vm.imAutoOn) "关闭消息辅助" else "消息辅助", ShadowAmber) { vm.toggleImAuto() },
            ActionItem("职业卡", ShadowCyan) { vm.openCareerPanel() },
            ActionItem(if (vm.ghostPipOn) "关闭幽灵画中画" else "幽灵画中画", ShadowViolet) { vm.toggleGhostPip() }
        )
    )
    if (vm.selfAuditReport.isNotBlank()) InfoCard("最近一次体检", vm.selfAuditReport)
    InfoCard(
        "调度状态",
        "全屏悬浮球：${if (vm.bubbleOn) "已开启" else "未开启"} · 连续语音：${if (vm.handsFreeOn) "已开启" else "未开启"}" +
            " · 全机应用调度：${if (vm.appSchedulerOpen) "已展开" else "未展开"}" +
            (if (vm.defaultHomeNote.isNotBlank()) "\n默认桌面：${vm.defaultHomeNote}" else "")
    )
    if (vm.appSchedulerOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("【全机应用调度】", color = ShadowViolet, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("点应用秒开；也可在对话里直接喊应用名。", color = ShadowMuted, fontSize = 9.5.sp)
            }
            SmallBtn("刷新", ShadowCyan) { vm.refreshInstalledApps() }
        }
        Spacer(Modifier.height(6.dp))
        if (vm.installedApps.isEmpty()) {
            InfoCard("应用列表", "暂无应用列表，点「刷新」读取本机可启动应用。")
        } else {
            vm.installedApps.take(36).chunked(3).forEach { rowApps ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowApps.forEach { app ->
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(0.dp))
                                .background(ShadowViolet.copy(alpha = 0.12f))
                                .clickable { vm.launchApp(app.packageName) }
                                .padding(horizontal = 8.dp, vertical = 7.dp)
                        ) {
                            Text(app.label, color = ShadowCyan, fontSize = 11.sp, maxLines = 1)
                            Text(app.packageName, color = ShadowMuted, fontSize = 8.sp, maxLines = 1)
                        }
                    }
                    if (rowApps.size < 3) repeat(3 - rowApps.size) { Spacer(Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(5.dp))
            }
        }
    }
}

@Composable
private fun A11yHardwareCategory(vm: ShadowViewModel, onClose: () -> Unit) {
    ActionGrid(
        listOf(
            ActionItem("全平台无障碍中心", ShadowCyan) { onClose(); vm.openUniversalA11yCenter() },
            ActionItem("万能全协议红外遥控", ShadowAmber) { onClose(); vm.send("红外遥控 电视") },
            ActionItem("蓝牙 HID 连电脑", ShadowViolet) { onClose(); vm.send("蓝牙键鼠 HID 连接") },
            ActionItem("NFC / 传感器五脏六腑自检", ShadowGreen) { vm.embodimentSelfCheck() },
            ActionItem("跨端设备总线", ShadowCyan) { onClose(); vm.switchPage(Page.LINK) },
            ActionItem("视觉感知 / 授权截屏", ShadowCyan) { vm.authorizeVision() },
            ActionItem("全端终端状态", ShadowGreen) { vm.personaSelfCheck() }
        )
    )
    if (vm.embodimentSelfCheckText.isNotBlank()) InfoCard("五脏六腑自检", vm.embodimentSelfCheckText)
    val terminal = vm.osTerminalHub.statuses().joinToString(" · ") { "${it.platform.label}:${it.state.label}" }
    InfoCard(
        "跨端设备总线 / 全端终端",
        "本机 Android 直连 · Windows/macOS/Linux 代理 · iOS 不支持系统级操控 · MQTT/HA/ROS2/MAVLink/Modbus\n$terminal\n" +
            "红外协议：标准编码 + 任意 20k–60kHz 原始码；无红外发射头的机型会如实提示不支持，不假成功。"
    )
    InfoCard("权限提示", "外设/语音/无障碍需先在顶栏「一键启动」里完成对应授权；未授权时入口会如实反馈原因。")
}

@Composable
private fun ResearchCategory(vm: ShadowViewModel, onClose: () -> Unit, onResearch: () -> Unit) {
    val externalKnowledgeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.mountExternalKnowledge(uri)
    }
    ActionGrid(
        listOf(
            ActionItem("1.16 GB 百万离线知识库", ShadowCyan) { onClose(); vm.switchPage(Page.KNOWLEDGE) },
            ActionItem("全学科总引擎（14 门类 · 118 一级学科 · 原 24 门学科实验室升级）", ShadowGreen) { onClose(); vm.send("全学科实验室") },
            ActionItem("外置扩展知识库热挂载", ShadowAmber) {
                externalKnowledgeLauncher.launch(arrayOf("application/json", "application/zip", "text/plain", "*/*"))
            },
            ActionItem("自主上网研究", ShadowViolet) { onResearch() },
            ActionItem(if (vm.subjectWorldModel) "返回结构清单" else "结构图谱", ShadowCyan) {
                vm.subjectWorldModel = !vm.subjectWorldModel
                onClose()
            },
            ActionItem("博士人格自检", ShadowAmber) { vm.personaSelfCheck() },
            ActionItem("一键全系统体检", ShadowGreen) { vm.runSelfAudit() }
        )
    )
    InfoCard(
        "离线研究院",
        "七大知识库 ${vm.hub.sevenLibraryCount} 条 · 对话百科 ${vm.hub.encyclopediaCount} 条 · " +
            "技能卡 ${vm.hub.skillTotal} 张 · 一级学科 ${vm.totalDisciplines} 个（14 门类）· 能力卡 ${vm.totalCapabilities} 张\n" +
            "全学科总引擎 = 蒸馏知识库 + CasEngine + QuickJS/Python 沙箱 + 公式推演 + 14,640 职业卡联动；" +
            "外置扩展包通过系统文件选择器热挂载本地/U盘 JSON/ZIP，不覆盖内置数据。"
    )
    if (vm.externalKnowledgeNote.isNotBlank()) InfoCard("外置扩展知识库热挂载", vm.externalKnowledgeNote)
    val mounts = com.shadow.allthings.lab.UniversalDisciplineEngine.mounts
    if (mounts.isNotEmpty()) {
        InfoCard(
            "当前已挂载扩展库",
            mounts.joinToString("\n") { "• ${it.name}：${it.entryCount} 条（${it.uri}）" }
        )
    }
    if (vm.personaSelfCheckText.isNotBlank()) InfoCard("博士人格", vm.personaSelfCheckText)
    Text(
        "全部 ${vm.totalCapabilities} 张能力卡（零丢失）",
        color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp)
    )
    CapabilityDeck(vm)
}

@Composable
private fun EvolveCategory(
    vm: ShadowViewModel,
    onClose: () -> Unit,
    importSkillLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>,
    exportSkillLauncher: androidx.activity.result.ActivityResultLauncher<String>
) {
    val docLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importDocument(uri)
    }
    ActionGrid(
        listOf(
            ActionItem("口述新建技能卡", ShadowViolet) {
                vm.input = "新建技能："
                vm.showVoiceHint("在下方输入或语音：新建技能：打开设置，点击 WLAN，输入…")
                onClose()
            },
            ActionItem(
                if (vm.visualTeachingOn) "结束手势示教（已录 ${vm.visualTeachingSteps} 步）" else "手势示教学习",
                ShadowAmber
            ) { vm.toggleVisualTeaching(); if (!vm.visualTeachingOn) onClose() },
            ActionItem("本地文档 / 长图直读", ShadowGreen) {
                docLauncher.launch(arrayOf("application/pdf", "text/*", "application/json", "text/csv", "image/*", "*/*"))
            },
            ActionItem("导入技能模板 JSON", ShadowCyan) { importSkillLauncher.launch(arrayOf("application/json", "text/*")) },
            ActionItem("导出技能模板 JSON", ShadowGreen) { exportSkillLauncher.launch("shadow-skill-templates.json") },
            ActionItem("定时自动化工作流", ShadowAmber) { vm.selectArsenalTab(3); onClose(); vm.switchPage(Page.ARSENAL) },
            ActionItem("技能卡库 / 已学技能", ShadowViolet) { vm.selectArsenalTab(0); onClose(); vm.switchPage(Page.ARSENAL) },
            ActionItem("设备模板 / 自进化", ShadowCyan) { vm.selectArsenalTab(0); onClose(); vm.switchPage(Page.ARSENAL) }
        )
    )
    InfoCard(
        "自进化资产",
        "技能模板 ${vm.skillStore.all().size} 个 · 设备模板 ${vm.deviceStore.all().size} 个 · " +
            "四层记忆 ${vm.lifeMemory.all().size} 条\n" +
            "口述或输入「新建技能：…」即可生成技能卡；模板 JSON 可导入导出，无需重新打包。"
    )
    MemoryLifecyclePanel(vm)
    if (vm.documentNote.isNotBlank()) InfoCard("最近直读文档", vm.documentNote + "\n可直接输入「问文档：你的问题」继续追问。")
    InfoCard("用法", "手势示教：开启后切到目标 App 正常操作一遍，回本应用结束示教即可生成可泛化技能卡（相似界面/控件特征内有效）。\n" +
        "文档直读：支持 TXT / CSV / JSON / PDF（内置渲染 + OCR）/ 相册长图，全程本地解析。")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DigitalCategory(vm: ShadowViewModel, onClose: () -> Unit) {
    LaunchedEffect(Unit) { vm.refreshDigitalHumanUi() }
    val organRequester = remember { BringIntoViewRequester() }
    val voiceRequester = remember { BringIntoViewRequester() }
    val selfTestRequester = remember { BringIntoViewRequester() }
    val drawRequester = remember { BringIntoViewRequester() }
    var scrollTarget by remember { mutableStateOf("") }
    LaunchedEffect(scrollTarget) {
        if (scrollTarget.isNotBlank()) {
            kotlinx.coroutines.delay(450)
            when (scrollTarget) {
                "organ" -> organRequester.bringIntoView()
                "voice" -> voiceRequester.bringIntoView()
                "self" -> selfTestRequester.bringIntoView()
                "draw" -> drawRequester.bringIntoView()
            }
            scrollTarget = ""
        }
    }
    ActionGrid(
        listOf(
            ActionItem("刷新数字人 · 语音 · 金标真实状态", ShadowCyan, actionId = "digital.refresh") {
                vm.refreshDigitalHumanUi()
                scrollTarget = "organ"
            },
            ActionItem("六器官健康诊断（真实运行）", ShadowGreen, actionId = "digital.organ_diagnose") {
                vm.runDigitalOrganDiagnosis()
                scrollTarget = "organ"
            },
            ActionItem("拟人语音 ToBI 韵律与声线自检（算法）", ShadowViolet, actionId = "voice.prosody_self_check") {
                vm.runNaturalVoiceSelfCheck()
                scrollTarget = "voice"
            },
            ActionItem(
                if (vm.goldSelfTestRunning) "十万金标自测运行中…" else "十万金标自测（100,000 题）",
                ShadowAmber,
                actionId = "gold.self_test_100k"
            ) {
                vm.runGoldSelfTestUi()
                scrollTarget = "self"
            },
            ActionItem("抽考十万题（随机 10 题）", ShadowCyan, actionId = "gold.draw_10") {
                vm.runGoldDrawUi(10)
                scrollTarget = "draw"
            },
            ActionItem("抽考十万题（随机 50 题）", ShadowViolet, actionId = "gold.draw_50") {
                vm.runGoldDrawUi(50)
                scrollTarget = "draw"
            },
            ActionItem("打开设备验收链路（10 链真实探针）", ShadowGreen, actionId = "digital.acceptance_entry") {
                vm.runDeviceAcceptance()
                scrollTarget = "organ"
            },
            ActionItem("回到对话页直接发话", ShadowCyan, actionId = "digital.back_chat") {
                onClose()
                vm.switchPage(Page.SUBJECT)
            }
        )
    )
    InfoCard(
        "数字人 · 六器官 · 拟人语音 · 十万金标",
        vm.digitalHumanSummary.ifBlank {
            "尚未读取状态，点「刷新数字人 · 语音 · 金标真实状态」读取实际门面、六器官与语音模块。"
        }
    )
    InfoCard(
        "六器官健康诊断",
        vm.digitalOrganDiagnosisText.ifBlank { "尚未诊断。点「六器官健康诊断（真实运行）」查看 6 器官健康/调用/降级详情。" },
        Modifier.bringIntoViewRequester(organRequester)
    )
    InfoCard(
        "拟人语音韵律自检",
        vm.naturalVoiceSelfCheckText.ifBlank { "尚未自检。点「拟人语音 ToBI 韵律与声线自检（算法）」查看四级边界、口音纠错与生命相位声线。" },
        Modifier.bringIntoViewRequester(voiceRequester)
    )
    InfoCard(
        "十万金标自测结果",
        vm.goldSelfTestReport.ifBlank { "尚未运行。点「十万金标自测（100,000 题）」真实执行 10 组 × 10,000 题并显示结果（自动质检口径，不冒充真机实测）。" },
        Modifier.bringIntoViewRequester(selfTestRequester)
    )
    InfoCard(
        "十万金标抽考结果",
        vm.goldDrawResultText.ifBlank { "尚未抽考。点「抽考十万题」随机抽题并显示题目、预期规则与真实判定。" },
        Modifier.bringIntoViewRequester(drawRequester)
    )
}

@Composable
private fun SecurityCategory(vm: ShadowViewModel, onClose: () -> Unit) {
    var showRedlines by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshDebugBridge() }
    ActionGrid(
        listOf(
            ActionItem(
                if (vm.debugActive) "重新生成调试通道与钥匙" else "真机远程调试密钥 · 一键生成调试通道与钥匙",
                ShadowRed
            ) { vm.generateDebugChannel() },
            ActionItem(if (showRedlines) "收起三道安全红线" else "三道安全红线设置", ShadowRed) { showRedlines = !showRedlines },
            ActionItem("审计日志", ShadowAmber) { vm.selectArsenalTab(8); onClose(); vm.switchPage(Page.ARSENAL) },
            ActionItem(if (vm.isDefaultHome()) "默认桌面 ✓" else "默认桌面挂载", ShadowCyan) { vm.requestDefaultHome() },
            ActionItem("退出默认桌面", ShadowMuted) { vm.exitDefaultHome() },
            ActionItem("权限总控台", ShadowGreen) { onClose(); vm.openPermissionCenter() },
            // v5.2.4 第 2 节：真手 Shizuku 入口——点一次即请求系统级注入授权，结果立刻回显
            ActionItem("Shizuku 系统级注入（真手）", ShadowCyan) {
                val r = com.shadow.allthings.automation.ShizukuBridge.requestPermission()
                vm.showVoiceHint("${r.second} · ${com.shadow.allthings.automation.ShizukuBridge.statusText()}")
            },
            ActionItem("应用设置", ShadowViolet) { onClose(); vm.openSettings() }
        )
    )
    com.shadow.allthings.ui.components.DebugBridgeSecuritySection(vm)
    ModelBrainSection()
    SensesConsole()
    if (showRedlines) {
        InfoCard(
            "三道安全红线（不可关闭）",
            "1. 往外转账付款\n2. 清空数据库\n3. 未签名强行接入底层\n\n" +
                "仅这三类高危动作需要二次确认；其余常规操作一路绿灯。红线由人格内核与安全网关共同守护，不提供绕过开关。"
        )
    }
    InfoCard(
        "安全状态",
        "红线 ${com.shadow.allthings.life.BoschPersonaCore.forbiddenAutoActions.size} 类 · 实时审计 ${vm.arsenalUiState.audits.size} 步 · " +
            "默认桌面：${if (vm.isDefaultHome()) "已挂载" else "未挂载"}" +
            (if (vm.arsenalUiState.audits.isNotEmpty()) "\n最近：${vm.arsenalUiState.audits.take(3).joinToString("；") { it.action }}" else "")
    )
}

@Composable
private fun InfoCard(title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        Modifier
            .fillMaxWidth()
            .then(modifier)
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(0.dp))
            .background(ShadowSurfaceHigh.copy(alpha = 0.65f))
            .padding(10.dp)
    ) {
        Text(title, color = ShadowCyan, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        Text(body, color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp)
    }
}

private data class ActionItem(
    val label: String,
    val color: Color,
    val actionId: String = "",
    val onClick: () -> Unit
)

@Composable
private fun ActionGrid(items: List<ActionItem>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        items.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { item ->
                    Box(
                        Modifier
                            .weight(1f)
                            .semantics {
                                contentDescription = "功能按钮 " + item.actionId.ifBlank { item.label }
                            }
                            .clip(RoundedCornerShape(0.dp))
                            .background(item.color.copy(alpha = 0.10f))
                            .border(1.dp, item.color.copy(alpha = 0.35f), RoundedCornerShape(0.dp))
                            .clickable { item.onClick() }
                            .padding(horizontal = 10.dp, vertical = 11.dp)
                    ) {
                        Text(item.label, color = item.color, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 2)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SmallBtn(text: String, color: Color, onClick: () -> Unit) {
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
