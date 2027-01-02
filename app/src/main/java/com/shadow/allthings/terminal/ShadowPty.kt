package com.shadow.allthings.terminal

/**
 * 真 PTY 原生桥（libshadowpty，forkpty + poll + TIOCSWINSZ）。
 *
 * 句柄就是 master fd；nativeSpawn 返回 fd，其余方法都传 fd。
 * 库不可用（如 JVM 单测）时 [available] = false，调用方走降级路径，绝不抛。
 */
object ShadowPty {

    val available: Boolean by lazy {
        runCatching { System.loadLibrary("shadowpty") }.isSuccess
    }

    /** 起一个 PTY 会话，返回 master fd；< 0 表示失败（-1 参数错 / -2 无槽 / -3 forkpty 失败）。 */
    external fun nativeSpawn(argv: Array<String>, env: Array<String>, rows: Int, cols: Int): Int

    /** 带超时读，>0 字节数；0 超时无数据；<0 结束或无效 fd。 */
    external fun nativeRead(fd: Int, buf: ByteArray, timeoutMs: Int): Int

    /** 写入（UTF-8 字节），返回实际写入字节数。 */
    external fun nativeWrite(fd: Int, data: ByteArray): Int

    /** 窗口尺寸变化（TIOCSWINSZ，内核发 SIGWINCH）。 */
    external fun nativeResize(fd: Int, rows: Int, cols: Int): Boolean

    /** 子进程 pid；无效 fd 返回 -1。 */
    external fun nativePid(fd: Int): Int

    /** 关闭会话并回收子进程。 */
    external fun nativeClose(fd: Int)

    /** 当前活跃槽位数（诊断用）。 */
    external fun nativeSlots(): Int
}
