package com.shadow.allthings.ui.pages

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
import androidx.compose.foundation.shape.CircleShape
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
import com.shadow.allthings.ui.components.ApexHomeHeader
import com.shadow.allthings.ui.components.ApexQuickPills
import com.shadow.allthings.ui.components.ApexInlineStage
import com.shadow.allthings.ui.components.GlassCard
import com.shadow.allthings.ui.components.Pill
import com.shadow.allthings.ui.components.StatPill
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import com.shadow.allthings.ui.theme.ShadowVoid

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubjectScreen(vm: ShadowViewModel) {
    val listState = rememberLazyListState()
    val imeVisible = WindowInsets.isImeVisible
    var universePanel by remember { mutableStateOf(false) }
    var universeCategory by remember { mutableStateOf<String?>(null) }
    val stageMode = if (vm.subjectWorldModel) Spatial3DMode.WORLD_MODEL else Spatial3DMode.AVATAR
    val stageHolder = remember { mutableStateOf<com.shadow.allthings.spatial.Spatial3DView?>(null) }
    val mood = when (vm.digitalPhase) {
        com.shadow.allthings.digital.LifePhase.LISTENING -> Spatial3DMood.LISTENING
        com.shadow.allthings.digital.LifePhase.THINKING,
        com.shadow.allthings.digital.LifePhase.ACTING -> Spatial3DMood.THINKING
        com.shadow.allthings.digital.LifePhase.SPEAKING -> Spatial3DMood.SPEAKING
        com.shadow.allthings.digital.LifePhase.DONE -> Spatial3DMood.DONE
        com.shadow.allthings.digital.LifePhase.ERROR -> Spatial3DMood.ERROR
        else -> Spatial3DMood.IDLE
    }

    // 消息/思考/输入法变化时滚到最新一条；输入法展开时压缩机甲区，保证对话内容始终可见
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

    DisposableEffect(Unit) {
        onDispose { runCatching { stageHolder.value?.onPause() } }
    }

    val worldGraph = androidx.compose.runtime.remember(vm.messages.size, vm.thinking, vm.hub.revision) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SubjectScreen") {
            com.shadow.allthings.core.AppGraph.world.graphSnapshot(48)
        }.getOrDefault(emptyList<String>() to emptyList<Pair<Int, Int>>())
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            com.shadow.allthings.ui.components.CrossPageStatusStrip(vm, "home")
            BrainStatusStrip(vm)
            // 1) 上方严格控制在 30% 高度以内；输入法展开时压缩到 12%，把空间让给对话流
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(if (imeVisible) 0.12f else 0.30f)
                    .clip(RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xCC02040B), Color(0xAA07121F), Color(0xE6050812))
                        )
                    )
            ) {
                // 保留 3D 孪生舞台作为机甲本体：v5.2.1 起 opaque 显示实心多面体装甲机甲
                AndroidView(
                    factory = { ctx ->
                        Spatial3DView(ctx).also { view ->
                            stageHolder.value = view
                            view.setMode(stageMode, worldGraph.first, worldGraph.second)
                            view.setMood(mood)
                        }
                    },
                    update = { view ->
                        view.setMode(stageMode, worldGraph.first, worldGraph.second)
                        view.setMood(mood)
                    },
                    modifier = Modifier.fillMaxSize().alpha(if (vm.subjectWorldModel) 0.55f else 1f)
                )
                ApexHomeHeader(
                    vm,
                    Modifier.fillMaxSize(),
                    onRotate = { dx, dy -> stageHolder.value?.rotateBy(dx, dy) },
                    onZoom = { factor -> stageHolder.value?.zoomBy(factor) }
                )
            }
            // 2) 下方足足 70% 高度：对话流 / 内嵌议会圆桌 / 自传与设备自检舞台
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(0.70f)
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(Color(0xE6070B14))
                    .border(1.dp, ShadowCyan.copy(alpha = 0.22f), RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .padding(top = 5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(7.dp).clip(CircleShape)
                            .background(if (vm.thinking) ShadowAmber else ShadowCyan)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("博士", color = ShadowCyan, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            vm.busyLabel != null -> "${vm.digitalPhase.label} · ${vm.busyLabel}"
                            vm.thinking -> "思考中 · 本地检索 / 技能召回 / 意图推演"
                            else -> vm.digitalPhase.label
                        },
                        color = ShadowMuted, fontSize = 9.5.sp, maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                }
                ApexQuickPills(
                    vm = vm,
                    onOpenCatalog = { vm.openCouncilCatalog() },
                    onOpenAutobiography = { vm.openAutobiographyStage() },
                    onOpenDigital = {
                        universeCategory = "digital"
                        universePanel = true
                    }
                )
                if (vm.councilRoundOpen) {
                    // 机甲点一下后，议会圆桌直接在下方 70% 展开；再点机甲收起
                    CouncilRoundtableContent(
                        vm = vm,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        initialShowCatalog = vm.councilCatalogAutoOpen
                    )
                } else if (vm.homeStageMode != "chat") {
                    ApexInlineStage(vm, Modifier.fillMaxWidth().weight(1f))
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
                    item { WorldLivingPanel(vm, inlineCouncil = true) }
                    if (vm.messages.isEmpty()) {
                        item {
                            Text(
                                "博士在。直接说话或输入指令。",
                                color = ShadowMuted, fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                            )
                        }
                    }
                    items(vm.messages) { msg -> MessageBubble(msg) }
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
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ShadowAmber.copy(alpha = 0.12f))
                            .padding(10.dp)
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
                            Text(
                                "接管", color = ShadowCyan, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(ShadowCyan.copy(alpha = 0.14f))
                                    .clickable { vm.takeoverCall() }.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                            if (vm.callSafetyMute != null) {
                                Text(
                                    "确认继续", color = ShadowGreen, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).background(ShadowGreen.copy(alpha = 0.14f))
                                        .clickable { vm.confirmCallContinue() }.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                            Text(
                                "结束通话", color = ShadowRed, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(ShadowRed.copy(alpha = 0.12f))
                                    .clickable { vm.endCall() }.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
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

                // 3) 底部主入口：一个大输入框 + 一个「干」按钮；其余入口收成一行小号辅助条
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 10.dp, end = 10.dp, bottom = 8.dp, top = 2.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(ShadowViolet.copy(alpha = 0.12f))
                                .border(1.dp, ShadowViolet.copy(alpha = 0.38f), RoundedCornerShape(50))
                                .clickable {
                                    universeCategory = null
                                    universePanel = true
                                }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text("＋ 全部功能", color = ShadowViolet, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background((if (vm.handsFreeOn) ShadowGreen else ShadowCyan).copy(alpha = 0.12f))
                                .border(
                                    1.dp,
                                    (if (vm.handsFreeOn) ShadowGreen else ShadowCyan).copy(alpha = 0.38f),
                                    RoundedCornerShape(50)
                                )
                                .clickable { vm.toggleHandsFree() }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text(
                                if (vm.handsFreeOn) "免提·开" else "免提",
                                color = if (vm.handsFreeOn) ShadowGreen else ShadowCyan,
                                fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = vm.input,
                            onValueChange = { vm.input = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("说一句话，我直接去做…", fontSize = 14.sp) },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                            maxLines = 3,
                            shape = RoundedCornerShape(24.dp),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                imeAction = androidx.compose.ui.text.input.ImeAction.Send
                            ),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                                onSend = { vm.send() }
                            ),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = ShadowSurfaceHigh,
                                unfocusedContainerColor = ShadowSurfaceHigh,
                                focusedIndicatorColor = ShadowCyan.copy(alpha = 0.55f),
                                unfocusedIndicatorColor = Color.Transparent,
                                cursorColor = ShadowCyan
                            )
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(listOf(ShadowCyan, ShadowViolet.copy(alpha = 0.85f)))
                                )
                                .clickable { vm.send() },
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("干", color = Color(0xFF04060C), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                Text("发送", color = Color(0xFF04060C), fontSize = 7.5.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
                if (vm.voiceHint != null) {
                    Text(
                        vm.voiceHint!!,
                        color = ShadowAmber, fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
                    )
                }
                } // end chat-stage else
            }
        }

        // 万物专家中心（v5.4.0-universal）
        if (vm.expertCenterOpen) {
            ExpertCenterPanel(vm) { vm.closeExpertCenter() }
        }

        // 全端无障碍功能中心
        if (vm.universalA11yOpen) {
            UniversalA11yCenter(vm) { vm.closeUniversalA11yCenter() }
        }

        // 4) 【＋ 全部功能】五大分类总抽屉
        if (universePanel) {
            FunctionCenterPanel(
                vm = vm,
                selected = universeCategory,
                onSelect = { universeCategory = it },
                onClose = { universePanel = false }
            )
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
            .padding(horizontal = 14.dp, vertical = 5.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xCC0A101C))
            .border(1.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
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
                .clip(RoundedCornerShape(1.dp))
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

@Composable
private fun CircleAction(symbol: String, color: Color, label: String = "", onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.45f), CircleShape)
            .clickable(onClick = onClick)
            .semantics { if (label.isNotBlank()) contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = color, fontSize = 16.sp)
    }
}

@Composable
private fun DeckCell(
    label: String,
    value: String,
    unit: String,
    color: Color,
    modifier: Modifier = Modifier,
    sub: String = ""
) {
    Column(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.08f))
            .border(1.dp, color.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        Text(label, color = ShadowMuted, fontSize = 10.sp, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(unit, color = ShadowMuted, fontSize = 9.sp)
        }
        if (sub.isNotBlank()) {
            Text(sub, color = ShadowMuted, fontSize = 9.sp, maxLines = 1)
        }
    }
}

@Composable
private fun MiniAction(text: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.13f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .semantics { contentDescription = text }
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Text(text, color = color, fontSize = 11.sp)
    }
}

@Composable
private fun MessageBubble(msg: ChatMessage) {
    val isUser = msg.role == ChatMessage.ROLE_USER
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(if (isUser) 0.82f else 0.92f)
                .clip(RoundedCornerShape(16.dp))
                .background(if (isUser) ShadowViolet.copy(alpha = 0.18f) else Color(0xFF12131D))
                .border(
                    1.dp,
                    if (isUser) ShadowViolet.copy(alpha = 0.35f) else Color(0xFF23243A),
                    RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 13.dp, vertical = 10.dp)
        ) {
            Column {
                Text(
                    if (isUser) "你" else "影子",
                    color = if (isUser) ShadowViolet else ShadowCyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(msg.content, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, lineHeight = 22.sp)
            }
        }
    }
}

@Composable
private fun ThinkingChainBar(vm: ShadowViewModel) {
    val steps = vm.chainSteps
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ShadowSurfaceHigh.copy(alpha = 0.88f))
            .border(1.dp, ShadowCyan.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
            .clickable { vm.chainExpanded = !vm.chainExpanded }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (vm.thinking) ShadowAmber else ShadowGreen)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                vm.chainTitle,
                color = ShadowCyan, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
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

@Composable
private fun IntroCard(vm: ShadowViewModel) {
    GlassCard {
        Column {
            Text("影无形，万物皆可连", color = ShadowViolet, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                "生不息，进化永不停；脑自有，万物我都有。",
                color = ShadowCyan, fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "七大知识库（${vm.hub.sevenLibraryCount} 条）与 ${vm.hub.encyclopediaCount} 条对话百科、" +
                    "${vm.hub.presetSkills} 张技能卡、${vm.hub.careerCount} 张职业卡已预编译进只读系统镜像，" +
                    "点开即满血；你的新增知识只写独立加密库。断网也能听懂你、查资料、点屏幕、跑脚本、开口说话。",
                color = ShadowMuted, fontSize = 12.sp, lineHeight = 19.sp
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("看屏操控", ShadowViolet)
                Pill("技能沉淀", ShadowGreen)
                Pill("脚本沙箱", ShadowCyan)
                Pill("蜂群并行", ShadowAmber)
            }
        }
    }
}

/**
 * v5.2.1 首页顶部大脑状态条：直接读真实权重文件与开关，
 * 明确告诉用户「现在是专属 806MB 大脑还是规则大脑兜底」，不做任何美化。
 */
@Composable
private fun BrainStatusStrip(vm: ShadowViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val status = androidx.compose.runtime.remember(vm.hub.revision) {
        com.shadow.allthings.core.FullAnatomyCheck.brainQuick(context)
    }
    val tone = when {
        status.weightsReady && status.enabled -> ShadowGreen
        status.weightsReady -> ShadowAmber
        else -> ShadowCyan
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(tone))
        Spacer(Modifier.width(5.dp))
        Text(
            "专属 806MB 大脑 · ${status.label}",
            color = tone, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.width(8.dp))
        Text(
            status.detail,
            color = ShadowMuted, fontSize = 9.sp, maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        if (!status.weightsReady) {
            Text("预热中", color = ShadowAmber, fontSize = 9.sp)
        }
    }
}
