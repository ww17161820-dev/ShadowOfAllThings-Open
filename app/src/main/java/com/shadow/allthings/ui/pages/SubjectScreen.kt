package com.shadow.allthings.ui.pages

import androidx.compose.ui.graphics.SolidColor

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.R
import com.shadow.allthings.data.ChatMessage
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.spatial.Spatial3DView
import com.shadow.allthings.spatial.Spatial3DMood
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.spatial.Spatial3DEngine
import com.shadow.allthings.ui.Page
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.verticalScroll
import com.shadow.allthings.ui.components.CapabilityDeck
import com.shadow.allthings.ui.components.FunctionCenterPanel
import com.shadow.allthings.ui.components.ExpertCenterPanel
import com.shadow.allthings.ui.components.UniversalA11yCenter
import com.shadow.allthings.ui.components.WorldLivingPanel
import com.shadow.allthings.ui.components.CouncilRoundtableContent
import com.shadow.allthings.ui.components.ApexQuickPills
import com.shadow.allthings.ui.components.ApexInlineStage
import com.shadow.allthings.ui.components.GlassCard
import com.shadow.allthings.ui.components.Pill
import com.shadow.allthings.ui.components.StatPill
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowHairline
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowText
import com.shadow.allthings.ui.theme.ShadowViolet
import com.shadow.allthings.ui.theme.ShadowVoid

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubjectScreen(vm: ShadowViewModel) {
    val listState = rememberLazyListState()
    val imeVisible = WindowInsets.isImeVisible
    // 一级页面只做一件事：对话。全部二级入口收进 entryDrawer / FunctionCenterPanel，
    // 功能一个不删，但不再占一级屏幕；一屏一事，黑底平面，无卡片无胶囊无装饰条。
    var entryDrawer by remember { mutableStateOf(false) }
    var universePanel by remember { mutableStateOf(false) }
    var universeCategory by remember { mutableStateOf<String?>(null) }

    // 消息/思考/输入法变化时滚到最新一条
    LaunchedEffect(vm.messages.size, vm.thinking, vm.digitalTask != null, vm.chainSteps.isNotEmpty(), imeVisible) {
        if (vm.messages.isEmpty() && !vm.thinking) return@LaunchedEffect
        val beforeMessages = 1 +
            (if (vm.chainSteps.isNotEmpty() || vm.thinking) 1 else 0) +
            (if (vm.digitalTask != null) 1 else 0) +
            1 +
            (if (vm.messages.isEmpty()) 1 else 0)
        val target = beforeMessages + vm.messages.size - 1 + (if (vm.thinking) 1 else 0)
        if (target >= 0) listState.animateScrollToItem(target)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(ShadowVoid)
            ) {
                // 五页唯一状态源的一行纯文字状态条（平面无卡片），其余入口全收二级
                com.shadow.allthings.ui.components.CrossPageStatusStrip(vm, "home")
                if (vm.councilRoundOpen) {
                    // 议会圆桌：从二级入口主动打开，占满内容区，点「收起」回到对话
                    CouncilRoundtableContent(
                        vm = vm,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        initialShowCatalog = vm.councilCatalogAutoOpen
                    )
                } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item { Spacer(Modifier.height(2.dp)) }
                    if (vm.chainSteps.isNotEmpty() || vm.thinking) {
                        item { ThinkingChainBar(vm) }
                    }
                    if (vm.digitalTask != null) {
                        item { DigitalTaskCard(vm) }
                    }
                    if (vm.messages.isEmpty()) {
                        item {
                            Text(
                                "博士在。直接说话或输入指令。",
                                color = ShadowMuted, fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                            )
                        }
                    }
                    items(
                        items = vm.messages,
                        key = { msg -> messageKey(msg) }
                    ) { msg -> MessageBubble(msg) }
                    if (vm.thinking) {
                        item {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Pill("影子思考中", ShadowViolet)
                                Spacer(Modifier.width(8.dp))
                                Text("本地检索 · 技能召回 · 意图推演", color = ShadowMuted, fontSize = 11.sp)
                            }
                        }
                    }
                    item { Spacer(Modifier.height(4.dp)) }
                }

                val callTick = vm.callUiTick
                val callState = vm.callAgent.state
                if (callTick >= 0 && ((callState != com.shadow.allthings.voice.AutonomousVoiceCallAgent.CallState.IDLE &&
                        callState != com.shadow.allthings.voice.AutonomousVoiceCallAgent.CallState.ENDED) ||
                        vm.callSafetyMute != null)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("📞 通话代聊 · ${callState.name}", color = ShadowAmber, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.weight(1f))
                            Text(
                                if (vm.callSafetyMute != null) "安全红线：${vm.callSafetyMute}" else "机主授权启动",
                                color = if (vm.callSafetyMute != null) ShadowRed else ShadowMuted,
                                fontSize = 10.sp
                            )
                        }
                        if (vm.callSafetyMute != null) {
                            Text("检测到敏感事项，已紧急静音。请点「确认继续」或「接管」亲自确认。", color = ShadowRed, fontSize = 10.sp)
                        }
                        vm.callAgent.subtitles().takeLast(5).forEach { sub ->
                            val who = when (sub.speaker) {
                                com.shadow.allthings.voice.AutonomousVoiceCallAgent.Speaker.REMOTE -> "对方"
                                com.shadow.allthings.voice.AutonomousVoiceCallAgent.Speaker.LOCAL -> "主人"
                                com.shadow.allthings.voice.AutonomousVoiceCallAgent.Speaker.ASSISTANT -> "博士"
                                else -> "系统"
                            }
                            Text("$who：${sub.text}", color = if (sub.sensitive) ShadowRed else ShadowMuted, fontSize = 10.sp, maxLines = 2)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                            Text("接管", color = ShadowCyan, fontSize = 11.sp,
                                modifier = Modifier.clickable { vm.takeoverCall() })
                            if (vm.callSafetyMute != null) {
                                Text("确认继续", color = ShadowGreen, fontSize = 11.sp,
                                    modifier = Modifier.clickable { vm.confirmCallContinue() })
                            }
                            Text("结束通话", color = ShadowRed, fontSize = 11.sp,
                                modifier = Modifier.clickable { vm.endCall() })
                        }
                    }
                }

                if (vm.partialText.isNotBlank()) {
                    Text(
                        "🎙 ${vm.partialText}",
                        color = ShadowCyan, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
                    )
                }

                // 输入栏拆成独立小组件：按键只重组 ChatInputBar，不再让整页对话树跟着重组。
                ChatInputBar(vm = vm, onOpenMore = { entryDrawer = true })
                if (vm.voiceHint != null) {
                    Text(
                        vm.voiceHint!!,
                        color = ShadowAmber, fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
                    )
                }
                } // end chat-stage else
            }
        }

        // 二级「更多」：全部入口收拢在此，一级页面不承载任何入口与状态条。
        if (entryDrawer) {
            androidx.compose.foundation.layout.Box(
                Modifier
                    .fillMaxSize()
                    .background(ShadowVoid)
                    .clickable { entryDrawer = false }
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .verticalScroll(rememberScrollState())
                        .background(ShadowVoid)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("更多", color = ShadowText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        Text("关闭", color = ShadowMuted, fontSize = 12.sp,
                            modifier = Modifier.clickable { entryDrawer = false })
                    }
                    WorldLivingPanel(vm, inlineCouncil = true)
                    ApexQuickPills(
                        vm = vm,
                        onOpenCatalog = { vm.openCouncilCatalog(); entryDrawer = false },
                        onOpenAutobiography = { vm.openAutobiographyStage(); entryDrawer = false },
                        onOpenDigital = {
                            universeCategory = "digital"
                            universePanel = true
                            entryDrawer = false
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        val pinned = vm.pinnedExpert
                        if (pinned != null) {
                            Text("${pinned.name} · 接单中 ✕", color = ShadowViolet, fontSize = 11.sp,
                                modifier = Modifier.clickable { vm.clearPinnedExpert() })
                        }
                        Text(
                            if (pinned == null) "＋ 召唤专家" else "换一位",
                            color = ShadowCyan, fontSize = 11.sp,
                            modifier = Modifier.clickable { vm.expertPickerOpen = true }
                        )
                        Text("＋ 全部功能", color = ShadowViolet, fontSize = 11.sp,
                            modifier = Modifier.clickable {
                                universeCategory = null
                                universePanel = true
                                entryDrawer = false
                            })
                        Text(
                            if (vm.handsFreeOn) "免提·开" else "免提",
                            color = if (vm.handsFreeOn) ShadowGreen else ShadowCyan, fontSize = 11.sp,
                            modifier = Modifier.clickable { vm.toggleHandsFree() }
                        )
                        Text(
                            if (vm.councilRoundOpen) "收起圆桌" else "议会圆桌",
                            color = ShadowViolet, fontSize = 11.sp,
                            modifier = Modifier.clickable {
                                vm.toggleCouncilRoundtable()
                                entryDrawer = false
                            }
                        )
                        Text("万物专家中心", color = ShadowCyan, fontSize = 11.sp,
                            modifier = Modifier.clickable { vm.openExpertCenter(); entryDrawer = false })
                        Text("无障碍功能中心", color = ShadowCyan, fontSize = 11.sp,
                            modifier = Modifier.clickable { vm.openUniversalA11yCenter(); entryDrawer = false })
                    }
                }
            }
        }

        if (vm.expertCenterOpen) {
            ExpertCenterPanel(vm) { vm.closeExpertCenter() }
        }
        if (vm.universalA11yOpen) {
            UniversalA11yCenter(vm) { vm.closeUniversalA11yCenter() }
        }
        if (universePanel) {
            FunctionCenterPanel(
                vm = vm,
                selected = universeCategory,
                onSelect = { universeCategory = it },
                onClose = { universePanel = false }
            )
        }
    }

    // 召唤专家选择器（医院式叫号）：从 24,560 画像常驻目录挑一位拉进对话
    if (vm.expertPickerOpen) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { vm.expertPickerOpen = false }) {
            var q by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
            var results by androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf(vm.searchExpertsForPicker(""))
            }
            Column(
                Modifier
                    .fillMaxWidth(0.94f)
                    .background(ShadowVoid)
                    .padding(14.dp)
            ) {
                Text("召唤专家进对话", color = ShadowText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = q,
                    onValueChange = {
                        q = it
                        results = vm.searchExpertsForPicker(it)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("搜专家 / 职业 / 技能 / 学科", fontSize = 10.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(0.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = ShadowVoid,
                        unfocusedContainerColor = ShadowVoid,
                        focusedIndicatorColor = ShadowHairline,
                        unfocusedIndicatorColor = ShadowHairline,
                        cursorColor = ShadowCyan
                    )
                )
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (results.isEmpty()) {
                        Text("没有命中，换个关键词。", color = ShadowMuted, fontSize = 10.sp)
                    } else {
                        results.forEach { e ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { vm.pinExpert(e) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(e.name, color = Color(0xFFF2F3F5), fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        e.bindingLabel + " · " + (if (e.offline) "离线可用" else "需联网"),
                                        color = ShadowMuted, fontSize = 9.sp, maxLines = 1
                                    )
                                }
                                Text("召唤", color = ShadowViolet, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("关闭", color = ShadowMuted, fontSize = 12.sp,
                    modifier = Modifier.clickable { vm.expertPickerOpen = false })
            }
        }
    }
}

@Composable
private fun DigitalTaskCard(vm: ShadowViewModel) {
    val task = vm.digitalTask ?: return
    val done = task.status == com.shadow.allthings.digital.TaskStatus.DONE
    val failed = task.status == com.shadow.allthings.digital.TaskStatus.FAILED
    val accent = when {
        failed -> ShadowRed
        done -> ShadowGreen
        else -> ShadowCyan
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(RoundedCornerShape(0.dp)).background(accent))
            Spacer(Modifier.width(6.dp))
            Text(
                task.title,
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Text(
                when {
                    done -> "完成"
                    failed -> "失败"
                    else -> "${(task.progress * 100).toInt()}%"
                },
                color = accent, fontSize = 9.5.sp
            )
        }
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .clip(RoundedCornerShape(0.dp))
                .background(accent.copy(alpha = 0.15f))
        ) {
            Box(
                Modifier
                    .fillMaxWidth(task.progress.coerceIn(0f, 1f))
                    .height(2.dp)
                    .background(accent)
            )
        }
        Spacer(Modifier.height(4.dp))
        task.steps.take(4).forEachIndexed { index, step ->
            val mark = when (step.status) {
                com.shadow.allthings.digital.StepStatus.DONE -> "✓"
                com.shadow.allthings.digital.StepStatus.ACTIVE -> "●"
                com.shadow.allthings.digital.StepStatus.FAILED -> "✗"
                com.shadow.allthings.digital.StepStatus.SKIPPED -> "—"
                else -> "○"
            }
            val color = when (step.status) {
                com.shadow.allthings.digital.StepStatus.DONE -> ShadowGreen
                com.shadow.allthings.digital.StepStatus.ACTIVE -> ShadowCyan
                com.shadow.allthings.digital.StepStatus.FAILED -> ShadowRed
                else -> ShadowMuted
            }
            Text(
                "$mark ${index + 1}. ${step.title}",
                color = color,
                fontSize = 9.5.sp,
                maxLines = 1,
                lineHeight = 14.sp
            )
        }
        if (task.steps.size > 4) {
            Text("… 其余 ${task.steps.size - 4} 步", color = ShadowMuted, fontSize = 9.sp)
        }
        Text(
            "眼睛：${vm.digitalScreenNote}",
            color = ShadowMuted,
            fontSize = 9.sp,
            maxLines = 1
        )
        if (task.note.isNotBlank() && (failed || done)) {
            Text(
                task.note.take(90),
                color = if (failed) ShadowAmber else ShadowMuted,
                fontSize = 9.sp,
                maxLines = 1
            )
        }
    }
}

/** 稳定唯一 key：持久消息用数据库 id，临时消息按时间戳+角色+内容摘要派生，避免无 key 导致整表重建。 */
private fun messageKey(msg: ChatMessage): String =
    if (msg.id > 0L) "m-${msg.id}" else "t-${msg.ts}-${msg.role}-${msg.content.hashCode()}"

/** 对话输入栏（独立重组作用域）：输入状态变化只影响本组件，不牵引整页对话列表重组。 */
@Composable
private fun ChatInputBar(vm: ShadowViewModel, onOpenMore: () -> Unit) {
    // 一级只留一条发丝线 + 一行输入 + 两个文字动作：发送 / 更多。
    Box(Modifier.fillMaxWidth().height(1.dp).background(ShadowHairline))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = vm.input,
            onValueChange = { vm.input = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text("说一句话，我直接去做…", fontSize = 14.sp) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
            maxLines = 3,
            shape = RoundedCornerShape(0.dp),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                imeAction = androidx.compose.ui.text.input.ImeAction.Send
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onSend = { vm.send() }
            ),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = ShadowVoid,
                unfocusedContainerColor = ShadowVoid,
                focusedIndicatorColor = ShadowHairline,
                unfocusedIndicatorColor = ShadowHairline,
                cursorColor = ShadowCyan
            )
        )
        Spacer(Modifier.width(10.dp))
        Text(
            "发送", color = ShadowCyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clickable { vm.send() }.padding(vertical = 6.dp)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            "更多", color = ShadowMuted, fontSize = 13.sp,
            modifier = Modifier.clickable { onOpenMore() }.padding(vertical = 6.dp)
        )
    }
}

@Composable
private fun MessageBubble(msg: ChatMessage) {
    val isUser = msg.role == ChatMessage.ROLE_USER
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Text(
            if (isUser) "你" else "影子",
            color = if (isUser) ShadowMuted else ShadowCyan,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(2.dp))
        Text(msg.content, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, lineHeight = 22.sp)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(ShadowHairline))
    }
}

@Composable
private fun ThinkingChainBar(vm: ShadowViewModel) {
    val steps = vm.chainSteps
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp)
            .clickable { vm.chainExpanded = !vm.chainExpanded }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                vm.chainTitle,
                color = ShadowMuted, fontSize = 10.5.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                if (steps.isEmpty()) "暂无步骤" else "${steps.size} 步 · ${if (vm.chainExpanded) "收起" else "展开"}",
                color = ShadowMuted, fontSize = 9.5.sp
            )
        }
        if (vm.chainExpanded && steps.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            steps.takeLast(10).forEachIndexed { idx, step ->
                Text(
                    step,
                    color = if (idx == steps.takeLast(10).lastIndex) ShadowCyan else ShadowMuted,
                    fontSize = 9.5.sp, lineHeight = 14.sp
                )
            }
        } else if (steps.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                steps.last().take(64),
                color = ShadowMuted, fontSize = 9.5.sp, maxLines = 1
            )
        }
    }
}

// 极简平面黑：大脑真实状态由「全维度解剖体检」与跨页状态条如实回执，首页不再重复铺状态行。
