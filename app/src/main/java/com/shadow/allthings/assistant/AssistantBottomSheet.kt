package com.shadow.allthings.assistant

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowText
import com.shadow.allthings.ui.theme.ShadowViolet
import kotlinx.coroutines.launch

/** 快捷指令：点一下就等于打字发送。 */
private val QUICK_CHIPS = listOf(
    "自检",
    "搜索 应用闪退",
    "打开 设置",
    "打开 蓝牙",
    "点击 开始游戏",
    "返回",
    "回桌面",
    "知识库"
)

/**
 * 主界面中央透明对话流卡片：不再弹出模态小窗，回复直接流式落在页面上。
 * 所有回答都由 [AssistantCore] 在本机算出来，不走网络、不调云模型。
 */
@Composable
fun AssistantStreamCard(onClose: () -> Unit) {
    val messages = remember {
        mutableStateListOf(
            AssistantMessage(
                false,
                "我在。五级路由全本地：技能卡 → 器官/页面 → 系统与应用 → 无障碍与工具 → 七大知识库百科。" +
                    "只说「打开」「搜索」「点击」我会追问一次；说「算了」随时中断。"
            )
        )
    }
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val context = androidx.compose.ui.platform.LocalContext.current

    fun submit(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        messages.add(AssistantMessage(true, text))
        com.shadow.allthings.care.ProactiveWatcher.touch(context)
        com.shadow.allthings.memory.PreferenceMemory.learn(context, text)?.let {
            messages.add(AssistantMessage(false, "记下了：${it.value}"))
        }
        val reply = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantBottomSheet") { OmniAssistantHub.submit(text, OmniAssistantHub.Source.TEXT) }
            .getOrElse {
                OmniAssistantHub.HubReply(
                    "助手中枢异常：${it.message}",
                    OmniAssistantHub.Level.DIALOGUE,
                    0
                )
            }
        messages.add(
            AssistantMessage(
                false,
                "${reply.text}\n· ${reply.level.label} · ${reply.elapsedMs}ms"
            )
        )
        scope.launch { listState.animateScrollToItem(messages.lastIndex) }

        val screenIntent = ScreenContext.isScreenQuery(text)
        // 需要看屏：读取当前屏幕 OCR 并展示本地文本摘录（不调用任何外部推理）。
        if (screenIntent) {
            messages.add(AssistantMessage(false, "正在读取当前屏幕…"))
            val at = messages.lastIndex
            scope.launch { listState.animateScrollToItem(messages.lastIndex) }
            scope.launch {
                val snap = ScreenContext.read()
                if (snap == null) {
                    messages[at] = AssistantMessage(
                        false,
                        "没读到屏幕内容。请先在设置里授予截屏权限，再让我看一次。"
                    )
                    return@launch
                }
                messages[at] = AssistantMessage(
                    false,
                    "已读取屏幕（${snap.blocks} 个文本块）。\n内容摘录：" + snap.text.take(260)
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .height(460.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xE60A0B12))
                .border(1.dp, ShadowViolet.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .imePadding()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("影子助手", color = ShadowViolet, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.widthIn(min = 8.dp))
                Text(
                    "纯本地 · 检索模式",
                    color = ShadowGreen,
                    fontSize = 10.sp
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "关闭",
                    color = ShadowMuted,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onClose() }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            Spacer(Modifier.height(6.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(messages.size) { index ->
                    val message = messages[index]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start
                    ) {
                        Text(
                            text = message.text,
                            color = if (message.fromUser) Color.Black else ShadowText,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier
                                .widthIn(max = 300.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (message.fromUser) ShadowViolet else ShadowSurfaceHigh)
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QUICK_CHIPS.forEach { chip ->
                    Text(
                        text = chip,
                        color = ShadowCyan,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .border(1.dp, ShadowCyan.copy(alpha = 0.35f), RoundedCornerShape(50))
                            .clickable { submit(chip) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp)
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("打字交给影子…", color = ShadowMuted, fontSize = 12.sp) },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(color = ShadowText, fontSize = 13.sp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        submit(input)
                        input = ""
                    }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ShadowViolet,
                        unfocusedBorderColor = ShadowMuted.copy(alpha = 0.4f),
                        cursorColor = ShadowViolet
                    )
                )
                Text(
                    "发送",
                    color = Color.Black,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(ShadowViolet)
                        .clickable {
                            submit(input)
                            input = ""
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
        }
    }
}
