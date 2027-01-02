package com.shadow.allthings.terminal

import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView

/**
 * WebView 里的 xterm.js 与原生之间的桥。
 *
 * JS 侧约定（见 assets/terminal/index.html）：
 *  · Android.write(b64)       —— 用户按键 → PTY（base64 的 UTF-8 字节）
 *  · Android.resize(cols, rows) —— 尺寸变化 → PTY（TIOCSWINSZ）
 */
class TerminalWebBridge {

    @Volatile
    var onInput: ((ByteArray) -> Unit)? = null

    @Volatile
    var onResize: ((cols: Int, rows: Int) -> Unit)? = null

    /** JS 线程调用，内部只做解码 + 回调，不碰 UI。 */
    @JavascriptInterface
    fun write(b64: String) {
        val bytes = runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull() ?: return
        if (bytes.isEmpty()) return
        onInput?.invoke(bytes)
    }

    @JavascriptInterface
    fun resize(cols: Int, rows: Int) {
        if (cols <= 0 || rows <= 0) return
        onResize?.invoke(cols, rows)
    }
}

/** 保存 WebView 引用并负责把字节喂给 xterm.js（base64 转义后走 evaluateJavascript）。 */
class TerminalWebHost {

    @Volatile
    var webView: WebView? = null

    /** 主线程调用：把 PTY 输出写进 xterm.js（原始字节，xterm 自己解析 ANSI）。 */
    fun write(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        eval("window.termWrite('$b64')")
    }

    fun reset() = eval("window.termReset()")

    fun eval(js: String) {
        val w = webView ?: return
        w.post { runCatching { w.evaluateJavascript(js, null) } }
    }
}
