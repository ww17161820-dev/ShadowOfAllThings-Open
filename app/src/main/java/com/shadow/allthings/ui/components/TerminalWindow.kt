package com.shadow.allthings.ui.components

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.shadow.allthings.terminal.ShadowLocalTerminal
import com.shadow.allthings.terminal.ShadowPty
import com.shadow.allthings.terminal.ShadowPtySession
import com.shadow.allthings.terminal.TerminalCommandRecord
import com.shadow.allthings.terminal.TerminalWebBridge
import com.shadow.allthings.terminal.TerminalWebHost
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowHairline
import com.shadow.allthings.ui.theme.ShadowMuted
import kotlinx.coroutines.delay

/** 快速键：PTY 里直接发控制字符（软键盘上没有这些键）。 */
private val QUICK_KEYS: List<Pair<String, String>> = listOf(
    "Ctrl-C" to "\u0003",
    "Tab" to "\t",
    "Esc" to "\u001B",
    "↑" to "\u001B[A",
    "↓" to "\u001B[B",
    "←" to "\u001B[D",
    "→" to "\u001B[C"
)

/**
 * 聊天内嵌的黑色终端小窗（批次 C + 真 PTY 升级）。
 *
 * · 上半区：真 PTY + xterm.js 的交互终端（WebView 加载 assets/terminal/index.html）；
 *   libshadowpty 不可用时自动退回 [ShadowLocalTerminal] 记录模式，绝不假装成功；
 * · 下半区：输入框 + 发送 + 快速键栏（Ctrl-C / Tab / Esc / 方向键）；
 * · 收起时只占一行状态；展开时工作区固定 200dp，不抢消息区。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TerminalWindow(modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    var lines by remember { mutableStateOf(emptyList<TerminalCommandRecord>()) }
    var running by remember { mutableStateOf(0) }
    val scroll = rememberScrollState()

    val bridge = remember { TerminalWebBridge() }
    val host = remember { TerminalWebHost() }
    val sessionRef = remember { mutableStateOf<ShadowPtySession?>(null) }
    var ptyReady by remember { mutableStateOf(false) }
    var cols by remember { mutableIntStateOf(80) }
    var rows by remember { mutableIntStateOf(24) }
    var input by remember { mutableStateOf("") }
    val main = remember { Handler(Looper.getMainLooper()) }

    LaunchedEffect(Unit) {
        while (true) {
            lines = ShadowLocalTerminal.recent(40)
            running = ShadowLocalTerminal.runningCount()
            delay(700)
        }
    }
    LaunchedEffect(open, lines.size) {
        if (open && !ptyReady && scroll.maxValue > 0) scroll.animateScrollTo(scroll.maxValue)
    }

    // PTY 桥接：按键 → PTY；尺寸 → TIOCSWINSZ
    bridge.onInput = { bytes -> sessionRef.value?.write(bytes) }
    bridge.onResize = { c, r ->
        cols = c
        rows = r
        sessionRef.value?.resize(r, c)
    }

    // 首次展开时拉起 PTY 会话
    LaunchedEffect(open) {
        if (open && sessionRef.value == null && ShadowPty.available) {
            val session = ShadowPtySession(object : ShadowPtySession.Listener {
                override fun onOutput(bytes: ByteArray) {
                    // 读取线程 → 主线程：交给 xterm.js
                    main.post { host.write(bytes) }
                }

                override fun onExit(code: Int) {
                    ptyReady = false
                }
            })
            if (session.start(rows, cols)) {
                sessionRef.value = session
                ptyReady = true
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            sessionRef.value?.close()
            sessionRef.value = null
            host.webView?.destroy()
            host.webView = null
        }
    }

    fun sendBuffer() {
        val s = input
        input = ""
        if (s.isEmpty()) return
        sessionRef.value?.write(s + "\r")
        host.eval("window.termFocus()")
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
            if (ptyReady) {
                // xterm.js 6.0.0 + 真 PTY
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(200.dp),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            setBackgroundColor(android.graphics.Color.BLACK)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = true
                            webViewClient = WebViewClient()
                            addJavascriptInterface(bridge, "Android")
                            loadUrl("file:///android_asset/terminal/index.html")
                            host.webView = this
                        }
                    },
                    update = { host.webView = it }
                )
                // 快速键栏
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    QUICK_KEYS.forEach { (label, chars) ->
                        Text(
                            label,
                            modifier = Modifier
                                .clickable { sessionRef.value?.write(chars) }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                            color = ShadowAmber,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
                // 输入框
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .background(Color(0xFF0B0D10))
                            .padding(horizontal = 6.dp, vertical = 5.dp)
                    ) {
                        if (input.isEmpty()) {
                            Text(
                                "输入命令…",
                                color = ShadowMuted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        BasicTextField(
                            value = input,
                            onValueChange = { input = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = Color(0xFFD5DAE1),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            ),
                            cursorBrush = SolidColor(ShadowAmber),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "发送",
                        modifier = Modifier
                            .clickable { sendBuffer() }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        color = ShadowAmber,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            } else {
                // 降级：显示真实命令记录（无 PTY 库时）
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
}
