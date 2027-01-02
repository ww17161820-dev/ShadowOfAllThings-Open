package com.shadow.allthings.terminal

/**
 * 一个 PTY 终端会话：起 /system/bin/sh（带 PTY），读线程把原始字节交给 [Listener]。
 *
 * 只管字节流与生命周期，不解析 ANSI（渲染在 xterm.js 那一侧做）。
 * 库不可用时 [start] 返回 false，调用方回退到 [ShadowLocalTerminal] 的记录模式。
 */
class ShadowPtySession(
    private val listener: Listener,
    private val shell: Array<String> = arrayOf("/system/bin/sh"),
    private val env: Array<String> = DEFAULT_ENV
) {

    interface Listener {
        /** 原生输出（原始字节，可能含 ANSI 序列）。在读取线程回调。 */
        fun onOutput(bytes: ByteArray)

        /** 会话结束（子进程退出或桥不可用）。 */
        fun onExit(code: Int)
    }

    @Volatile
    private var fd: Int = -1

    @Volatile
    private var closed: Boolean = false

    private var reader: Thread? = null

    val isRunning: Boolean
        get() = fd >= 0 && !closed

    val pid: Int
        get() {
            val f = fd
            if (f < 0 || !ShadowPty.available) return -1
            return runCatching { ShadowPty.nativePid(f) }.getOrDefault(-1)
        }

    /** 启动会话；成功返回 true。 */
    fun start(rows: Int = 24, cols: Int = 80): Boolean {
        if (!ShadowPty.available) return false
        if (fd >= 0) return true
        val f = runCatching { ShadowPty.nativeSpawn(shell, env, rows, cols) }.getOrDefault(-1)
        if (f < 0) return false
        fd = f
        closed = false
        reader = Thread({ readLoop(f) }, "shadow-pty-reader").apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun readLoop(f: Int) {
        val buf = ByteArray(4096)
        while (!closed && fd == f) {
            val n = try {
                ShadowPty.nativeRead(f, buf, 200)
            } catch (_: Throwable) {
                -2
            }
            if (n > 0) {
                listener.onOutput(buf.copyOf(n))
            } else if (n < 0) {
                break
            }
        }
        if (!closed) listener.onExit(0)
    }

    /** 发文本（自动按 UTF-8 编码）。 */
    fun write(text: String) {
        if (text.isEmpty()) return
        write(text.toByteArray(Charsets.UTF_8))
    }

    /** 发原始字节。 */
    fun write(bytes: ByteArray) {
        val f = fd
        if (f < 0 || bytes.isEmpty() || closed) return
        runCatching { ShadowPty.nativeWrite(f, bytes) }
    }

    fun resize(rows: Int, cols: Int) {
        val f = fd
        if (f < 0 || closed) return
        runCatching { ShadowPty.nativeResize(f, rows, cols) }
    }

    fun close() {
        if (closed) return
        closed = true
        val f = fd
        fd = -1
        if (f >= 0) runCatching { ShadowPty.nativeClose(f) }
    }

    companion object {
        /** 终端里用的环境：PATH 覆盖 Android 系统命令目录，TERM 让程序走 256 色。 */
        val DEFAULT_ENV = arrayOf(
            "HOME=/data/local/tmp",
            "PATH=/system/bin:/system/xbin:/vendor/bin:/product/bin",
            "TERM=xterm-256color",
            "LANG=C.UTF-8",
            "LC_ALL=C.UTF-8"
        )

        /** 指定 HOME（如应用私有目录）。 */
        fun envWithHome(home: String): Array<String> =
            DEFAULT_ENV.map { if (it.startsWith("HOME=")) "HOME=$home" else it }.toTypedArray()
    }
}
