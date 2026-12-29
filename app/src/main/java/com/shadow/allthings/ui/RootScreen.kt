package com.shadow.allthings.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.fragment.app.FragmentActivity
import androidx.core.content.FileProvider
import com.shadow.allthings.security.LocalApprovalBroker
import com.shadow.allthings.security.SecureGate
import com.shadow.allthings.ui.pages.ArsenalScreen
import com.shadow.allthings.ui.pages.BrowserScreen
import com.shadow.allthings.ui.pages.KnowledgeScreen
import com.shadow.allthings.ui.pages.LinkScreen
import com.shadow.allthings.ui.pages.SubjectScreen
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet

@Composable
fun RootScreen(vm: ShadowViewModel, activity: FragmentActivity) {
    val diagnosticsContext = LocalContext.current
    // 长任务期间轻量前台保活；任务结束由服务在空闲 10 分钟后自动释放
    LaunchedEffect(vm.busyLabel) {
        val label = vm.busyLabel
        if (label != null) {
            com.shadow.allthings.workflow.ShadowForegroundService.acquire(diagnosticsContext, label)
        } else {
            com.shadow.allthings.workflow.ShadowForegroundService.release(diagnosticsContext)
        }
    }
    // v5.2 P3：五页全景运镜 + 三档渲染节流统一由 RenderGovernor 调度（待机 30fps / 交互 60fps / 反射休眠）
    LaunchedEffect(vm.page) {
        com.shadow.allthings.spatial.RenderGovernor.onPage(
            com.shadow.allthings.spatial.PanoramaPage.of(vm.page.name)
        )
    }
    LaunchedEffect(vm.busyLabel) {
        com.shadow.allthings.spatial.RenderGovernor.onBusy(vm.busyLabel != null)
    }
    LaunchedEffect(vm.diagnosticsFile) {
        val file = vm.diagnosticsFile ?: return@LaunchedEffect
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("RootScreen") {
            val uri = FileProvider.getUriForFile(
                diagnosticsContext,
                "${diagnosticsContext.packageName}.fileprovider",
                file
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "万物之影诊断包")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            diagnosticsContext.startActivity(Intent.createChooser(send, "回传诊断包"))
        }.onFailure {
            android.widget.Toast.makeText(
                diagnosticsContext, "分享失败：${it.message}", android.widget.Toast.LENGTH_LONG
            ).show()
        }
        vm.clearDiagnosticsFile()
    }
    com.shadow.allthings.ui.holo.HoloAmbientHost(
        body = vm.hub.body,
        rhythm = vm.hub.rhythm,
        modifier = Modifier.fillMaxSize()
    ) {
    Scaffold(
        containerColor = Color.Transparent,
        topBar = { ShadowTopBar(vm) },
        bottomBar = { ShadowBottomBar(vm) }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (vm.bootError != null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("启动自检未通过", color = ShadowRed, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text(vm.bootError!!, color = ShadowMuted, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    Text("请重启应用；若仍失败，检查存储空间与系统 WebView/密钥服务。", color = ShadowMuted, fontSize = 11.sp)
                }
            } else {
                // v5.2 P3.1：五页统一装进「机甲战术座舱」HUD 外壳（磨砂玻璃 + 斜切霓虹装甲边框 + 扫描微光）
                // v5.2.1 全设备自适应：手机全宽；平板/电脑/车机宽屏居中限宽，横竖屏都不拉伸。
                // v5.2.4 五页统一骨架：顶部真实遥测条 + 统一过场 + 机甲座舱外壳
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                    val meta = when (vm.page) {
                        Page.SUBJECT -> com.shadow.allthings.ui.design.PageMeta(1, 5, "影子意识", "对话 · 器官 · 任务")
                        Page.BROWSER -> com.shadow.allthings.ui.design.PageMeta(2, 5, "浏览器", "浏览 · 提纯 · 入库")
                        Page.LINK -> com.shadow.allthings.ui.design.PageMeta(3, 5, "适配器", "连接 · 体检 · 授权")
                        Page.KNOWLEDGE -> com.shadow.allthings.ui.design.PageMeta(4, 5, "知识库", "检索 · 引用 · 溯源")
                        Page.ARSENAL -> com.shadow.allthings.ui.design.PageMeta(5, 5, "武器库", "工具 · 技能 · 职业卡")
                    }
                    val a11yReady = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("RootScreen") {
                        com.shadow.allthings.automation.AccessibilityBridge.isReady()
                    }.getOrDefault(false)
                    com.shadow.allthings.ui.design.PageHeaderStrip(
                        meta = meta,
                        telemetry = listOf(
                            "手脚" to if (a11yReady) "在手" else "未接",
                            "语音" to if (vm.handsFreeOn) "免提" else "待命",
                            "大脑" to if (vm.thinking) "思考" else "待机"
                        )
                    )
                    androidx.compose.foundation.layout.BoxWithConstraints(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        val wide = maxWidth >= 720.dp
                        com.shadow.allthings.ui.components.HudCockpit(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxHeight()
                                .width(if (wide) minOf(maxWidth, 1080.dp) else maxWidth)
                                .padding(horizontal = if (wide) 24.dp else 6.dp)
                        ) {
                            // 统一过场：切页淡入 + 轻微上移，200ms；不改变任何页面内部状态
                            androidx.compose.animation.AnimatedContent(targetState = vm.page) { current ->
                                when (current) {
                                    Page.SUBJECT -> SubjectScreen(vm)
                                    Page.BROWSER -> BrowserScreen(vm)
                                    Page.LINK -> LinkScreen(vm) { title, subtitle, callback ->
                                        SecureGate.authenticate(activity, title, subtitle, callback)
                                    }
                                    Page.KNOWLEDGE -> KnowledgeScreen(vm)
                                    Page.ARSENAL -> ArsenalScreen(vm) { title, subtitle, callback ->
                                        SecureGate.authenticate(activity, title, subtitle, callback)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 主页不再悬浮任何「影」按钮：助手中枢从设置/顶栏入口进入，悬浮球仅退后台时显示

            // v3.1.1 调试通道开启期间：全局顶部固定实时监控条 + 醒目红色秒断按钮
            com.shadow.allthings.ui.components.DebugBridgeMonitorBar(
                vm,
                Modifier.align(Alignment.TopCenter)
            )
        }
    }

    if (vm.openAssistant) {
        com.shadow.allthings.assistant.AssistantStreamCard { vm.hideAssistant() }
    }

    if (vm.permissionCenterOpen) {
        com.shadow.allthings.ui.components.PermissionCenterPanel(vm)
    }
    if (vm.showSettings) SettingsDialog(vm)
    if (vm.showFfmpegWizard) {
        com.shadow.allthings.ui.components.FfmpegWizardDialog(vm)
    }
    if (vm.showMultiInstance) {
        com.shadow.allthings.ui.components.MultiInstanceDialog(vm)
    }
    if (vm.pendingClear) {
        Dialog(onDismissRequest = { vm.cancelClear() }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(ShadowSurface)
                    .border(1.dp, ShadowRed.copy(alpha = 0.4f), RoundedCornerShape(22.dp))
                    .padding(18.dp)
            ) {
                Text("清空记忆 · 高危动作", color = ShadowRed, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "将清空聊天记录、技能卡与错题本，七大知识库保留。此动作不可撤销，必须指纹或密码确认。",
                    color = ShadowMuted, fontSize = 12.sp, lineHeight = 19.sp
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ConfirmPill("验证并清空", ShadowRed) {
                        SecureGate.authenticate(
                            activity, "清空记忆", "需要确认你的身份"
                        ) { ok -> if (ok) vm.clearMemoryNow() else vm.cancelClear() }
                    }
                    ConfirmPill("取消", ShadowMuted) { vm.cancelClear() }
                }
            }
        }
    }
    val riskText = vm.pendingRiskText
    val riskKind = vm.pendingRiskKind
    if (riskText != null && riskKind != null) {
        Dialog(onDismissRequest = { vm.cancelPendingRisk() }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(ShadowSurface)
                    .border(1.dp, ShadowAmber.copy(alpha = 0.5f), RoundedCornerShape(22.dp))
                    .padding(18.dp)
            ) {
                Text("${riskKind.label} · 高危确认", color = ShadowAmber, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "仅「转账资金 / 清空数据库 / 未签名强行接入底层」三类操作需要确认，其余全部一路绿灯。\n操作：${riskText.take(120)}",
                    color = ShadowMuted, fontSize = 12.sp, lineHeight = 19.sp
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ConfirmPill("验证并继续", ShadowAmber) {
                        SecureGate.authenticate(activity, riskKind.label, "高危操作需要确认身份") { ok ->
                            if (ok) vm.confirmPendingRisk() else vm.cancelPendingRisk()
                        }
                    }
                    ConfirmPill("取消", ShadowMuted) { vm.cancelPendingRisk() }
                }
            }
        }
    }
    // 外部 MCP/A2A 高危请求：必须回到本机经 SecureGate 指纹/密码确认，远程 confirm 无效
    val remoteApproval by LocalApprovalBroker.pending.collectAsState()
    val remoteRequest = remoteApproval
    if (remoteRequest != null) {
        Dialog(onDismissRequest = { LocalApprovalBroker.deny(remoteRequest.id) }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(ShadowSurface)
                    .border(1.dp, ShadowRed.copy(alpha = 0.5f), RoundedCornerShape(22.dp))
                    .padding(18.dp)
            ) {
                Text("外部调用 · ${remoteRequest.risk.label}", color = ShadowRed, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "来源：${remoteRequest.source}\n操作：${remoteRequest.command.take(140)}\n\n" +
                        "外部传入的 confirm=true 无效，必须在本机完成指纹/密码验证才会执行；超时自动拒绝。",
                    color = ShadowMuted, fontSize = 12.sp, lineHeight = 19.sp
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ConfirmPill("本机验证并允许", ShadowRed) {
                        SecureGate.authenticate(
                            activity, remoteRequest.risk.label, "外部 ${remoteRequest.source} 请求高危操作"
                        ) { ok ->
                            if (ok) LocalApprovalBroker.approve(remoteRequest.id)
                            else LocalApprovalBroker.deny(remoteRequest.id)
                        }
                    }
                    ConfirmPill("拒绝", ShadowMuted) { LocalApprovalBroker.deny(remoteRequest.id) }
                }
            }
        }
    }
    }
}

@Composable
private fun ShadowTopBar(vm: ShadowViewModel) {
    val phase = vm.digitalPhase
    val phaseLabel: String
    val phaseColor: Color
    when (phase) {
        com.shadow.allthings.digital.LifePhase.LISTENING -> { phaseLabel = "倾听"; phaseColor = ShadowCyan }
        com.shadow.allthings.digital.LifePhase.THINKING,
        com.shadow.allthings.digital.LifePhase.SPEAKING -> { phaseLabel = "思考"; phaseColor = ShadowAmber }
        com.shadow.allthings.digital.LifePhase.ACTING -> { phaseLabel = "执行"; phaseColor = ShadowViolet }
        else -> { phaseLabel = "待机"; phaseColor = ShadowGreen }
    }
    val ready = vm.corePermissionsReady()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xCC040710))
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "万物之影",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.width(9.dp))
            Box(
                Modifier.size(7.dp).clip(CircleShape).background(phaseColor)
            )
            Spacer(Modifier.width(4.dp))
            Text(phaseLabel, color = phaseColor, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background((if (ready) ShadowGreen else ShadowAmber).copy(alpha = 0.14f))
                .border(
                    1.dp,
                    (if (ready) ShadowGreen else ShadowAmber).copy(alpha = 0.45f),
                    RoundedCornerShape(50)
                )
                .clickable { vm.openPermissionCenter() }
                .semantics { contentDescription = if (ready) "核心权限已就绪，打开权限总控台" else "一键启动，打开权限总控台" }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                if (ready) "已就绪" else "一键启动",
                color = if (ready) ShadowGreen else ShadowAmber,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(ShadowSurfaceHigh)
                .border(1.dp, Color(0xFF23243A), RoundedCornerShape(50))
                .clickable { vm.openSettings() }
                .semantics { contentDescription = "打开设置" }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text("设置", color = ShadowCyan, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun ShadowBottomBar(vm: ShadowViewModel) {
    // 虚拟宇宙悬浮星环导航：半透明玻璃坞，不再像传统底部标签栏
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x9904060D))
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xF20A0E1A))
                .border(1.dp, ShadowCyan.copy(alpha = 0.18f), RoundedCornerShape(24.dp))
                .padding(horizontal = 4.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Page.entries.forEach { p ->
                val selected = vm.page == p
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) ShadowViolet.copy(alpha = 0.12f) else Color.Transparent)
                        .clickable { vm.switchPage(p) }
                        .semantics {
                            contentDescription = "底部导航：${p.label}" + if (selected) "，当前页" else ""
                        }
                        .padding(horizontal = 2.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        p.icon,
                        color = if (selected) ShadowViolet else ShadowMuted,
                        fontSize = 13.sp,
                        maxLines = 1
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        p.label,
                        color = if (selected) ShadowViolet else ShadowMuted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmPill(text: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.15f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(text, color = color, fontSize = 12.sp)
    }
}

@Composable
private fun SettingsDialog(vm: ShadowViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var token by remember { mutableStateOf("") }
    var voice by remember { mutableStateOf(vm.voiceEnabled) }
    var swarm by remember { mutableStateOf(vm.swarmEnabled) }
    var learn by remember { mutableStateOf(vm.autoLearn) }
    var rate by remember { mutableStateOf(vm.speechRate) }
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) vm.setAvatar(uri) }
    val ocrPackPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importResourcePack(uri, com.shadow.allthings.vision.ResourcePackManager.Kind.OCR)
    }
    val ffmpegPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.importFfmpeg(uri) }
    var backupPass by remember { mutableStateOf("") }
    var githubToken by remember { mutableStateOf("") }
    val backupExportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) vm.exportBackupTo(uri, backupPass) }
    val backupImportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.importBackupFrom(uri, backupPass) }
    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) vm.toggleHandsFree() else vm.onPermissionDenied("麦克风") }
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.toggleFaceWatch(context as? androidx.lifecycle.LifecycleOwner)
        else vm.onPermissionDenied("摄像头")
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        vm.refreshCtBridge()
        vm.refreshSearch()
        vm.refreshMemory()
        vm.refreshVoiceEngines()
    }
    var x402Price by remember { mutableStateOf(vm.x402Price) }
    var x402Wallet by remember { mutableStateOf(vm.x402Wallet) }

    Dialog(onDismissRequest = { vm.closeSettings() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .height(560.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                .padding(18.dp)
        ) {
            Text("万物之影 · 设置", color = ShadowViolet, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text("纯本地原生：意图状态机 + FTS5 检索 + 对话百科 + 符号推理，全程零外部接口", color = ShadowMuted, fontSize = 10.5.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ConfirmPill(
                    if (vm.diagnosticsBusy) "打包中…" else "📦 一键导出诊断包",
                    ShadowAmber
                ) { vm.exportDiagnostics() }
                Text("真机出问题时发我", color = ShadowMuted, fontSize = 9.5.sp)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                "包含权限、无障碍、截屏/OCR 状态、最近操作轨迹、崩溃栈与应用日志；已脱敏，不含密钥和画面文字。",
                color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
            )
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                Field(token, { token = it }, "设备接入令牌（可选）")
                Spacer(Modifier.height(10.dp))
                ToggleRow("语音播报", voice) { voice = it }
                ToggleRow("蜂群并行", swarm) { swarm = it }
                ToggleRow("成功自动沉淀技能", learn) { learn = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("注入预置技能包", ShadowViolet) { vm.reinstallSeedSkills() }
                }
                Text(
                    "内置 ${vm.skills.size} 张技能卡 · ${vm.workflows.size} 条工作流 · ${vm.tools.size} 个工具，安装即可直接调用。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "端侧语音：${vm.voiceEngineStatus}\n" +
                        "语音听写与语音播报均为端侧内置引擎，自动适配系统 TTS 并以媒体通道发声，无系统 TTS 时由内置中文拼音波形合成自动接管。",
                    color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp
                )
                Spacer(Modifier.height(12.dp))
                Text("全能助手中枢", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(vm.hubNote, color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill(
                        if (vm.bubbleOn) "关闭悬浮球" else "开启悬浮球",
                        ShadowAmber
                    ) { vm.toggleBubble() }
                    ConfirmPill("打开助手", ShadowViolet) {
                        vm.closeSettings()
                        vm.showAssistant()
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "悬浮球仅在退后台时显示（主页不显示、避免重叠），需要「显示在其他应用上层」权限；" +
                        "最高自由度：仅 ①转账资金 ②清空数据库 ③未签名强行接入底层 这 3 类高危动作需确认，其余全开放一路绿灯。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "跨会话记忆流 · ${vm.memoryCount} 条",
                    color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(3.dp))
                Text(vm.memoryNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("刷新", ShadowCyan) { vm.refreshMemory() }
                    ConfirmPill("清空记忆", ShadowRed) { vm.clearMemories() }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "多引擎搜索路由（零配置即可用 · 可选增强）",
                    color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "默认零配置：影子浏览器 WebView 真实渲染 + 维基/GitHub 权威源 + HTML 兜底；" +
                        "填了 SearXNG/API Key 后与 WebView 并发交叉核验，密钥只进 Keystore。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                var searxngInput by remember(vm.searchSearxngUrl) { mutableStateOf(vm.searchSearxngUrl) }
                var googleCxInput by remember(vm.searchGoogleCx) { mutableStateOf(vm.searchGoogleCx) }
                var braveInput by remember { mutableStateOf("") }
                var tavilyInput by remember { mutableStateOf("") }
                var serperInput by remember { mutableStateOf("") }
                var googleKeyInput by remember { mutableStateOf("") }
                Field(searxngInput, { searxngInput = it }, "SearXNG 地址（可选，如 https://searx.example.com）")
                Spacer(Modifier.height(5.dp))
                Field(googleCxInput, { googleCxInput = it }, "Google CSE cx（配合 Google API Key）")
                Spacer(Modifier.height(5.dp))
                Field(braveInput, { braveInput = it }, "Brave Search API Key（只进 Keystore，回显为空）")
                Spacer(Modifier.height(5.dp))
                Field(tavilyInput, { tavilyInput = it }, "Tavily API Key（只进 Keystore，回显为空）")
                Spacer(Modifier.height(5.dp))
                Field(serperInput, { serperInput = it }, "Serper API Key（只进 Keystore，回显为空）")
                Spacer(Modifier.height(5.dp))
                Field(googleKeyInput, { googleKeyInput = it }, "Google CSE API Key（只进 Keystore，回显为空）")
                Spacer(Modifier.height(4.dp))
                Text(vm.searchNote, color = ShadowCyan, fontSize = 10.sp, lineHeight = 15.sp)
                Spacer(Modifier.height(4.dp))
                ConfirmPill("保存并重建搜索路由", ShadowViolet) {
                    vm.applySearch(searxngInput, googleCxInput, braveInput, tavilyInput, serperInput, googleKeyInput)
                    braveInput = ""; tavilyInput = ""; serperInput = ""; googleKeyInput = ""
                }
                Spacer(Modifier.height(10.dp))
                Text("语速：${"%.1f".format(rate)}x", color = ShadowMuted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.8f, 1.0f, 1.2f, 1.5f).forEach { v ->
                        ConfirmPill(
                            "${"%.1f".format(v)}x",
                            if (rate == v) ShadowCyan else ShadowMuted
                        ) { rate = v }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("操控与联动", color = ShadowViolet, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                ToggleRow("拟人轨迹（贝塞尔随机点按/滑动）", vm.humanMotion) {
                    vm.useHumanMotion(it)
                }
                ToggleRow("剪贴板哨兵（仅输入法激活时）", vm.imeClipboardWatch) {
                    vm.useImeClipboard(it)
                }
                Spacer(Modifier.height(4.dp))
                Field(
                    vm.notifyTargets,
                    { vm.useNotifyTargets(it) },
                    "通知体检目标应用（包名，逗号分隔；留空=全机可用）"
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("启用暗影输入法", ShadowCyan) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("RootScreen") {
                            context.startActivity(android.content.Intent(
                                android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS
                            ))
                        }
                    }
                    ConfirmPill("切换输入法", ShadowMuted) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("RootScreen") {
                            val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                                as android.view.inputmethod.InputMethodManager
                            imm.showInputMethodPicker()
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "输入法启用后：任意界面打字或复制，命中技能卡直接执行。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(10.dp))
                Text("MCP 服务节点", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(vm.mcpNote, color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill(if (vm.mcpRunning) "停止 MCP" else "启动 MCP", ShadowAmber) {
                        vm.toggleMcp()
                    }
                    ConfirmPill("刷新状态", ShadowMuted) { vm.refreshMcp() }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "HTTP + JSON-RPC（initialize / tools/list / tools/call / ping）+ HTTP/SSE 流式事件推送（GET /mcp/sse），" +
                        "仅监听 127.0.0.1 回环，强制非空 Bearer 令牌；外部高危动作需回本机指纹/密码确认，远程 confirm=true 无效。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(10.dp))
                Text("跨端远程下发（MCP / SSH）", color = ShadowViolet, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                var remoteMcp by remember(vm.remoteMcpUrl) { mutableStateOf(vm.remoteMcpUrl) }
                var remoteSsh by remember(vm.remoteSshTarget) { mutableStateOf(vm.remoteSshTarget) }
                var remoteToken by remember { mutableStateOf("") }
                Field(remoteMcp, { remoteMcp = it }, "远程 MCP 地址，如 http://192.168.1.20:8787/mcp")
                Spacer(Modifier.height(5.dp))
                Field(remoteSsh, { remoteSsh = it }, "或 SSH 目标 user@host（远端需有 shadow-desktop helper）")
                Spacer(Modifier.height(5.dp))
                Field(remoteToken, { remoteToken = it }, "远程 MCP 令牌（只进 Keystore）")
                Spacer(Modifier.height(4.dp))
                if (vm.remoteNote.isNotBlank()) {
                    Text(vm.remoteNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                    Spacer(Modifier.height(4.dp))
                }
                ConfirmPill("保存远程目标", ShadowViolet) {
                    vm.applyRemoteTargets(remoteMcp, remoteSsh, remoteToken)
                }
                Spacer(Modifier.height(12.dp))
                Text("幽灵窗与主界面", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill(
                        if (vm.ghostPipOn) "关闭幽灵窗" else "开启幽灵窗",
                        ShadowViolet
                    ) { vm.toggleGhostPip() }
                }
                if (vm.ghostPipNote.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(vm.ghostPipNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                }
                Spacer(Modifier.height(12.dp))
                Text("本地加密备份中心（纯本地文件 · 零服务器）", color = ShadowGreen, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(
                    "导出内容：聊天、技能卡、错题、工作流、能力开关与常用设置；口令经 PBKDF2(12 万次) 派生 AES-256-GCM 加密，文件只落在你选择的位置。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Field(backupPass, { backupPass = it }, "备份口令（至少 4 位，不落盘）")
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("导出加密备份", ShadowGreen) {
                        if (backupPass.isBlank()) vm.note("请先填写备份口令（至少 4 位）")
                        else backupExportPicker.launch("shadow-backup-${System.currentTimeMillis()}.shadowbak")
                    }
                    ConfirmPill("导入并恢复", ShadowCyan) {
                        if (backupPass.isBlank()) vm.note("请先填写备份口令")
                        else backupImportPicker.launch(arrayOf("*/*"))
                    }
                }
                if (vm.backupNote.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(vm.backupNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                }
                Spacer(Modifier.height(8.dp))
                Text("GitHub 私人仓库 Release 版本检测", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Field(githubToken, { githubToken = it }, "只读 Token（私有仓库检测用，可选，不保存）")
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("检查 Release 更新", ShadowCyan) { vm.checkUpdate(githubToken) }
                }
                if (vm.updateNote.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(vm.updateNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                }
                Spacer(Modifier.height(12.dp))
                Text("知识底座 · 只读系统镜像", color = ShadowAmber, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(
                    "镜像已随安装包直挂，0 灌库、0 等待；当前页 ${vm.kbResults.size} 条",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(12.dp))
                Text("自动蒸馏（夜间充电静置）", color = ShadowGreen, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                ToggleRow("每晚 03:40 七大知识库 × 四阶轮转自动蒸馏", vm.distillAutoOn) {
                    vm.useDistillAuto(it)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill(if (vm.distillBusy) "蒸馏中…" else "立即跑一轮", ShadowGreen) {
                        vm.runDistillNow()
                    }
                }
                if (vm.distillAutoNote.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(vm.distillAutoNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                }
                Spacer(Modifier.height(12.dp))
                Text("纯本地符号推理中枢", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "HTN 规划 + CAS 符号计算 + BM25 本体推理；未知问题只走内置浏览器与联网资料检索，" +
                        "结果经本地核验后沉淀回知识库，不调用任何外部推理接口。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(12.dp))
                Text("免提 / 声纹 / 代聊 / 视觉", color = ShadowAmber, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill(
                        if (vm.handsFreeOn) "关闭免提监听" else "全双工免提监听",
                        if (vm.handsFreeOn) ShadowRed else ShadowGreen
                    ) {
                        if (vm.handsFreeOn) vm.toggleHandsFree()
                        else micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                    }
                    ConfirmPill("录入声纹", ShadowCyan) { vm.enrollVoiceprint() }
                    ConfirmPill("验证声纹", ShadowViolet) { vm.verifyVoiceprint() }
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill(
                        if (vm.imAutoOn) "关闭微信/QQ 代聊" else "开启微信/QQ 代聊",
                        if (vm.imAutoOn) ShadowRed else ShadowAmber
                    ) { vm.toggleImAuto() }
                    ConfirmPill(
                        if (vm.faceWatchOn) "关闭摄像感知" else "开启摄像感知",
                        if (vm.faceWatchOn) ShadowRed else ShadowCyan
                    ) {
                        if (vm.faceWatchOn) vm.toggleFaceWatch(null)
                        else cameraPermission.launch(android.Manifest.permission.CAMERA)
                    }
                    ConfirmPill("清空关怀记忆", ShadowMuted) { vm.clearCareMemory() }
                }
                Spacer(Modifier.height(4.dp))
                Text(vm.voiceprintNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("🔓 权限总控台（一键启动）", ShadowGreen) { vm.openPermissionCenter() }
                    ConfirmPill(
                        if (vm.a11yReady) "无障碍 已开" else "无障碍 未开 · 去开",
                        if (vm.a11yReady) ShadowGreen else ShadowAmber
                    ) { if (!vm.a11yReady) vm.openAccessibilitySettings() }
                    ConfirmPill(
                        if (vm.notificationListenerGranted()) "通知使用权 已开" else "通知使用权 未开 · 去开",
                        if (vm.notificationListenerGranted()) ShadowGreen else ShadowAmber
                    ) { if (!vm.notificationListenerGranted()) vm.openNotificationListenerSettings() }
                    ConfirmPill("应用权限页", ShadowMuted) { vm.openAppDetailsSettings() }
                }
                Text(vm.permissionGuideNote, color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp)
                Text(
                    "代聊仅生成建议通知，遇转账/红包/验证码自动刹车；全自动发送未开放。" +
                        "免提需要麦克风与通知权限，识别与回答全在本地。",
                    color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "侧载提示：Android 13+ 若「无障碍/通知使用权」开关为灰色，请到 系统设置 → 应用 → 万物之影 → 右上角菜单「允许受限设置」，" +
                        "完成后再回来开启无障碍与通知权限。",
                    color = ShadowAmber, fontSize = 9.5.sp, lineHeight = 14.sp
                )
                Spacer(Modifier.height(12.dp))
                Text("助手长期记忆与屏幕感知", color = ShadowGreen, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(vm.assistMemNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("刷新记忆", ShadowCyan) { vm.refreshAssistMemory() }
                    ConfirmPill("清空记忆", ShadowMuted) { vm.clearAssistMemory() }
                    ConfirmPill(if (vm.screenBusy) "读取中…" else "读一次屏幕", ShadowViolet) { vm.readScreenOnce() }
                }
                if (vm.screenNote.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(vm.screenNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                }
                Text(
                    "聊天中说「我叫…」「我喜欢…」会自动记住；说「这个页面写的什么」会先读屏再结合本地知识库回答。" +
                        "低电量与长时间未互动会主动提醒一次，不重复打扰。",
                    color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
                )
                Spacer(Modifier.height(12.dp))
                Text("隐形虚拟屏多开（游戏底层系统 ⑥）", color = ShadowViolet, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(
                    "VirtualDisplay 私有抓帧通道 + Shizuku 跨屏投放 + 虚拟手柄 HID 映射；最多 3 个实例。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("打开多开面板", ShadowViolet) { vm.openMultiInstance() }
                    ConfirmPill("释放全部", ShadowRed) { vm.closeAllMultiInstances() }
                }
                Spacer(Modifier.height(12.dp))
                Text("可选资源包（缺失只降级附属能力）", color = ShadowViolet, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(vm.resourcePackNote, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("导入 OCR 术语包", ShadowCyan) {
                        ocrPackPicker.launch(arrayOf("application/zip", "*/*"))
                    }
                }
                vm.resourcePacks.forEach { pack ->
                    Spacer(Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${pack.kind.label}·${pack.name} v${pack.version}",
                            color = ShadowMuted, fontSize = 10.sp,
                            modifier = Modifier.weight(1f)
                        )
                        ConfirmPill("删除", ShadowRed) { vm.deleteResourcePack(pack.kind, pack.name) }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("FFmpeg 音视频通道（可选导入）", color = ShadowAmber, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(
                    vm.ffmpegStatus.ifBlank { "未检测" },
                    color = if (vm.ffmpegAvailable) ShadowGreen else ShadowMuted,
                    fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill(if (vm.ffmpegBusy) "导入中…" else "导入 ffmpeg", ShadowAmber) {
                        ffmpegPicker.launch(arrayOf("application/octet-stream", "*/*"))
                    }
                    ConfirmPill("重新检测", ShadowMuted) { vm.refreshFfmpeg() }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("🎬 打开成片向导", ShadowViolet) {
                        vm.closeSettings()
                        vm.openFfmpegWizard()
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    "向导：选视频 → 裁剪 / 缩放 / 抽音 → 导出成片，结果可一键分享到相册或聊天。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Text(
                    "未导入时只保留 MediaMuxer 无损封装，转码/裁剪会明确报缺失，不假装成功。",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(12.dp))
                Text("x402 / AP2 计费协商", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Text(vm.x402Note, color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp)
                Spacer(Modifier.height(4.dp))
                Field(x402Price, { x402Price = it }, "单次报价（USDC）")
                Spacer(Modifier.height(4.dp))
                Field(x402Wallet, { x402Wallet = it }, "收款钱包地址（留空 = 未结算）")
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConfirmPill("开启计费墙", ShadowAmber) {
                        vm.useX402(true, x402Price, x402Wallet)
                    }
                    ConfirmPill("关闭计费墙", ShadowMuted) {
                        vm.useX402(false, x402Price, x402Wallet)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "纯本地原生：本地对话、七大知识库检索、技能卡、屏幕操控、脚本沙箱、定时挂机全部在线下闭环。",
                    color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ConfirmPill("保存", ShadowGreen) {
                    vm.saveSettings(voice, swarm, learn, rate, token)
                }
                ConfirmPill("关闭", ShadowMuted) { vm.closeSettings() }
            }
        }
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label, fontSize = 11.sp) },
        textStyle = MaterialTheme.typography.bodyMedium,
        shape = RoundedCornerShape(14.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = ShadowSurfaceHigh,
            unfocusedContainerColor = ShadowSurfaceHigh,
            focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
            unfocusedIndicatorColor = Color.Transparent
        )
    )
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ShadowViolet,
                checkedTrackColor = ShadowViolet.copy(alpha = 0.35f),
                uncheckedThumbColor = ShadowMuted
            )
        )
    }
}
