package com.shadow.allthings.automation

/**
 * v5.2.4 第 2 节：真手（对标 Shizuku + UIAutomator2 注入思路）。
 *
 * 无障碍 `dispatchGesture` 对自绘游戏界面和部分系统确认框会返回「已执行但界面无变化」，
 * 这一层用 Shizuku（免 Root 的 shell 级权限）直接 `input tap` / `input swipe` 注入。
 *
 * 诚实边界：Shizuku 必须由用户安装并授权；未安装/未授权时本层一律返回失败原因，
 * 不做任何“假成功”，调用方据此回落无障碍通道。
 */
object ShizukuBridge {

    const val PERMISSION_REQUEST_CODE = 0x5060

    /** Shizuku 服务是否在跑（用户是否装了并能连上）。 */
    fun available(): Boolean = runCatching {
        rikka.shizuku.Shizuku.pingBinder()
    }.getOrDefault(false)

    fun hasPermission(): Boolean = runCatching {
        rikka.shizuku.Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** 弹一次 Shizuku 授权请求（幂等，已授权时不弹）。 */
    fun requestPermission(): Pair<Boolean, String> {
        if (!available()) return false to "Shizuku 未运行：请先安装并启动 Shizuku"
        if (hasPermission()) return true to "Shizuku 已授权"
        return runCatching {
            rikka.shizuku.Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            true to "已向 Shizuku 发起授权请求"
        }.getOrElse { false to "授权请求失败：${it.javaClass.simpleName}: ${it.message}" }
    }

    /** 执行一条 shell 命令；返回 (是否成功, 输出或失败原因)。 */
    fun shell(command: String): Pair<Boolean, String> {
        if (!available()) return false to "Shizuku 未运行"
        if (!hasPermission()) return false to "Shizuku 未授权：请在 Shizuku 里允许《万物之影》"
        return runCatching {
            // 对标 Shizuku 13.x 官方 API：Shizuku.newProcess 已 private，
            // 必须走服务端 Binder 上的 IShizukuService.newProcess（依赖 dev.rikka.shizuku:aidl）
            val binder = rikka.shizuku.Shizuku.getBinder()
                ?: return@runCatching false to "Shizuku binder 不可用（服务可能刚重启）"
            val service = moe.shizuku.server.IShizukuService.Stub.asInterface(binder)
            val process = service.newProcess(arrayOf("sh", "-c", command), null, null)
            val out = android.os.ParcelFileDescriptor.AutoCloseInputStream(process.inputStream)
                .bufferedReader().use { it.readText() }.trim()
            val code = process.waitFor()
            val err = runCatching {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(process.errorStream)
                    .bufferedReader().use { it.readText() }.trim()
            }.getOrDefault("")
            runCatching { process.destroy() }
            if (code == 0) true to (out.ifBlank { "rc=0" }).take(200)
            else false to "rc=$code ${(err.ifBlank { out }).take(120)}"
        }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }
    }

    /** 系统级点击：自绘游戏弹窗与系统确认框的兜底通道。 */
    fun tap(x: Int, y: Int): Pair<Boolean, String> = shell("input tap $x $y")

    /** 系统级滑动（多指并发由调用方串行下发）。 */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 220): Pair<Boolean, String> =
        shell("input swipe $x1 $y1 $x2 $y2 ${durationMs.coerceIn(50, 2000)}")

    /** 输入文本（游戏内聊天框等自绘输入）。 */
    fun text(content: String): Pair<Boolean, String> {
        if (content.isBlank()) return false to "待输入文本为空"
        val escaped = content.replace("\\", "\\\\").replace("'", "'\\''").replace(" ", "%s")
        return shell("input text '$escaped'")
    }

    /** 一条可读状态，供页面直接展示。 */
    fun statusText(): String = when {
        !available() -> "Shizuku 未运行（需用户安装并启动）"
        !hasPermission() -> "Shizuku 已运行 · 未授权"
        else -> "Shizuku 已授权 · 系统级注入可用"
    }
}
