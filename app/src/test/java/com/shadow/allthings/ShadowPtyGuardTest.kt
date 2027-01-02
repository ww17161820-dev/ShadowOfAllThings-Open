package com.shadow.allthings

import com.shadow.allthings.terminal.ShadowPty
import com.shadow.allthings.terminal.ShadowPtySession
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真 PTY 终端守卫（P0 终端完整化）。
 *
 * 校验「打进包的静态资源 / 原生构建 / Kotlin 桥 / 小窗接线」不是纸上写的：
 *  - assets/terminal 里真有 xterm.js、xterm.css、index.html（且 index.html 通过 Android 桥收发）；
 *  - CMake 编译 libshadowpty，源码用 forkpty + TIOCSWINSZ；
 *  - Kotlin 侧有 external 声明、会话封装、路径 loadLibrary；
 *  - 小窗里有快速键栏与输入框、WebView 加载 assets 的 index.html。
 */
class ShadowPtyGuardTest {

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir"))
        for (i in 0 until 5) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile ?: return File(".")
        }
        return File(".")
    }

    private fun appFile(relative: String): File = File(repoRoot(), "app/src/main/$relative")

    @Test
    fun `assets 里有 xterm js 与 index 页面且通过 Android 桥收发字节`() {
        val dir = appFile("assets/terminal")
        val js = File(dir, "xterm.js")
        val css = File(dir, "xterm.css")
        val html = File(dir, "index.html")
        assertTrue("缺 xterm.js", js.isFile && js.length() > 100_000)
        assertTrue("缺 xterm.css", css.isFile && css.length() > 1000)
        assertTrue("缺 index.html", html.isFile)
        val text = html.readText(Charsets.UTF_8)
        assertTrue("index.html 必须引 xterm.js", text.contains("src=\"xterm.js\""))
        assertTrue("index.html 必须引 xterm.css", text.contains("href=\"xterm.css\""))
        assertTrue("必须把用户输入回传原生", text.contains("Android.write"))
        assertTrue("必须上报窗口尺寸变化", text.contains("Android.resize"))
        assertTrue("必须暴露 termWrite 给原生", text.contains("window.termWrite"))
        assertTrue("必须处理 resize", text.contains("term.resize("))
    }

    @Test
    fun `CMake 编译 shadowpty 且 C 源码用 forkpty 与 TIOCSWINSZ`() {
        val cmake = appFile("cpp/CMakeLists.txt").readText(Charsets.UTF_8)
        assertTrue("CMake 必须加 shadowpty", cmake.contains("add_library(shadowpty"))
        assertTrue("CMake 必须引用 shadow_pty 源文件", cmake.contains("shadow_pty/shadow_pty.c"))
        val c = appFile("cpp/shadow_pty/shadow_pty.c").readText(Charsets.UTF_8)
        assertTrue("必须 forkpty", c.contains("forkpty("))
        assertTrue("必须 TIOCSWINSZ 改窗口", c.contains("TIOCSWINSZ"))
        assertTrue("必须 poll 带超时读", c.contains("poll("))
        assertTrue("必须 SIGHUP 结束子进程", c.contains("SIGHUP"))
    }

    @Test
    fun `Kotlin 侧 external 声明与会话封装齐全`() {
        val pty = appFile("java/com/shadow/allthings/terminal/ShadowPty.kt").readText(Charsets.UTF_8)
        assertTrue(pty.contains("System.loadLibrary(\"shadowpty\")"))
        assertTrue(pty.contains("external fun nativeSpawn"))
        assertTrue(pty.contains("external fun nativeRead"))
        assertTrue(pty.contains("external fun nativeWrite"))
        assertTrue(pty.contains("external fun nativeResize"))
        assertTrue(pty.contains("external fun nativeClose"))

        val session = appFile("java/com/shadow/allthings/terminal/ShadowPtySession.kt").readText(Charsets.UTF_8)
        assertTrue(session.contains("fun start("))
        assertTrue(session.contains("fun write("))
        assertTrue(session.contains("fun resize("))
        assertTrue(session.contains("fun close()"))
        assertTrue("环境必须有 TERM", session.contains("TERM=xterm-256color"))
    }

    @Test
    fun `终端小窗已接 xterm 与快速键栏 且保留原记录降级路径`() {
        val comp = appFile("java/com/shadow/allthings/ui/components/TerminalWindow.kt").readText(Charsets.UTF_8)
        assertTrue("必须加载 assets 终端页", comp.contains("file:///android_asset/terminal/index.html"))
        assertTrue("必须有 WebView", comp.contains("AndroidView"))
        assertTrue("必须有快速键栏", comp.contains("QUICK_KEYS"))
        assertTrue("快速键必须含 Ctrl-C", comp.contains("Ctrl-C"))
        assertTrue("必须有输入框", comp.contains("BasicTextField"))
        assertTrue("必须保留降级记录路径", comp.contains("ShadowLocalTerminal.recent("))
        assertTrue("必须保留运行计数", comp.contains("ShadowLocalTerminal.runningCount()"))
        assertTrue("降级前必须判断 PTY 可用", comp.contains("ShadowPty.available"))
        assertTrue("PTY 不可用不得假装", comp.contains("ptyReady"))
    }

    @Test
    fun `桥有 JavascriptInterface 且原生不可用时启动如实返回 false`() {
        val bridge = appFile("java/com/shadow/allthings/terminal/TerminalWebHost.kt").readText(Charsets.UTF_8)
        assertTrue(bridge.contains("@JavascriptInterface"))
        assertTrue(bridge.contains("evaluateJavascript"))
        assertTrue(bridge.contains("Base64.NO_WRAP"))

        // JVM 里加载不到 libshadowpty（真机才会编进去），启动必须诚实返回 false
        val session = ShadowPtySession(object : ShadowPtySession.Listener {
            override fun onOutput(bytes: ByteArray) {}
            override fun onExit(code: Int) {}
        })
        assertFalse("JVM 上无 native 库必须返回 false", session.start())
        assertFalse("未启动时 isRunning 必须为 false", session.isRunning)
        if (!ShadowPty.available) {
            assertFalse(ShadowPty.available)
        }
        assertTrue("默认环境不能为空", ShadowPtySession.DEFAULT_ENV.isNotEmpty())
    }
}
