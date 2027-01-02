package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.terminal.ShadowLocalTerminal
import com.shadow.allthings.terminal.TerminalCommandRecord
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowHairline
import com.shadow.allthings.ui.theme.ShadowMuted
import kotlinx.coroutines.delay

/**
 * 聊天内嵌的黑色终端小窗（批次 C）。
 *
 * · 数据全部来自 [ShadowLocalTerminal] 的真实记录与运行计数，不造任何假输出；
 * · 收起时只占一行状态（终端待命 / 运行中 N 个任务），点一下展开成黑底等宽终端；
 * · 每 700ms 采样一次，展开时自动滚到最新一行；不展开时不占消息区高度。
 */
@Composable
fun TerminalWindow(modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    var lines by remember { mutableStateOf(emptyList<TerminalCommandRecord>()) }
    var running by remember { mutableStateOf(0) }
    val scroll = rememberScrollState()

    LaunchedEffect(Unit) {
        while (true) {
            lines = ShadowLocalTerminal.recent(40)
            running = ShadowLocalTerminal.runningCount()
            delay(700)
        }
    }
    LaunchedEffect(open, lines.size) {
        if (open && scroll.maxValue > 0) scroll.animateScrollTo(scroll.maxValue)
    }

    Column(modifier.background(Color.Black)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { open = !open }
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(6.dp).background(if (running > 0) ShadowCyan else ShadowMuted, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(
                if (running > 0) "终端运行中 · $running 个任务" else "终端待命 · ${lines.size} 条记录",
                color = if (running > 0) ShadowCyan else ShadowMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            Spacer(Modifier.weight(1f))
            Text(if (open) "收起" else "展开", color = ShadowAmber, fontSize = 10.sp)
        }
        if (open) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(ShadowHairline))
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp, max = 168.dp)
                    .verticalScroll(scroll)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                if (lines.isEmpty()) {
                    Text(
                        "$ 终端空闲，等待命令或后台任务…",
                        color = ShadowMuted, fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace, lineHeight = 14.sp
                    )
                }
                lines.forEach { r ->
                    Text(
                        "$ " + r.command.replace("\n", " ").take(160),
                        color = Color(0xFFD5DAE1),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp
                    )
                    val out = buildString {
                        append(if (r.ok) "→ OK" else "→ FAIL")
                        append(" · ${r.elapsedMs}ms")
                        if (r.stdout.isNotBlank()) {
                            append(" · ").append(r.stdout.trim().replace("\n", " ").take(120))
                        } else if (r.stderr.isNotBlank()) {
                            append(" · ").append(r.stderr.trim().replace("\n", " ").take(120))
                        }
                    }
                    Text(
                        out,
                        color = if (r.ok) ShadowMuted else ShadowAmber,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp
                    )
                }
            }
        }
    }
}
