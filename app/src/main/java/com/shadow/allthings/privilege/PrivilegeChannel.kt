package com.shadow.allthings.privilege

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.shadow.allthings.core.HeavyWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * 特权双通道：Shizuku（免 Root）与 libsu（Root）。
 *
 * 默认关闭：必须由用户在武器库里手动打开，且 Shizuku/Root 授权真实存在才会生效。
 * 任何一步失败都如实返回失败原因，绝不伪造"已破限"。
 */
object PrivilegeChannel {

    enum class Mode(val label: String) { OFF("未启用"), SHIZUKU("Shizuku"), ROOT("Root") }

    data class Status(
        val enabled: Boolean = false,
        val shizukuInstalled: Boolean = false,
        val shizukuRunning: Boolean = false,
        val shizukuGranted: Boolean = false,
        val rootAvailable: Boolean = false,
        val mode: Mode = Mode.OFF,
        val note: String = ""
    )

    data class Result(
        val ok: Boolean,
        val via: Mode,
        val code: Int = -1,
        val stdout: String = "",
        val stderr: String = ""
    ) {
        val detail: String
            get() = if (ok) "[${via.label}] 退出码 $code\n$stdout".trim()
            else "[${via.label}] 失败(code=$code)：${stderr.ifBlank { stdout }.take(400)}"
    }

    private const val TAG = "Privilege"
    private const val PREFS = "shadow_privilege"
    private const val KEY_ENABLED = "enabled"
    private const val REQUEST_CODE = 6001

    @Volatile var status: Status = Status()
        private set

    private var appContext: Context? = null

    private fun shizukuInstalled(context: Context?): Boolean {
        if (context == null) return false
        return runCatching {
            context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
            true
        }.getOrDefault(false)
    }

    /** Application 阶段调用：仅当已安装 Shizuku 时才注册 binder 监听，避免未安装机型产生初始化异常噪声。 */
    fun attach(context: Context) {
        appContext = context.applicationContext
        if (shizukuInstalled(appContext)) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PrivilegeChannel") {
                Shizuku.addBinderReceivedListenerSticky { refresh() }
                Shizuku.addBinderDeadListener { refresh() }
                Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
            }.onFailure { Log.w(TAG, "Shizuku 监听注册失败", it) }
        }
        refresh()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    /** 用户开关：关闭后立即回落到纯无障碍通道。 */
    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        refresh()
    }

    @Synchronized
    fun refresh(): Status {
        val context = appContext
        if (context == null) {
            status = Status(note = "尚未附着应用上下文")
            return status
        }
        val installed = shizukuInstalled(context)
        val running = installed && runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = running && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val enabled = isEnabled(context)
        // Root 探测只在用户打开通道后才做，避免弹授权框打扰
        val root = if (enabled) detectRoot() else false
        val mode = when {
            !enabled -> Mode.OFF
            granted -> Mode.SHIZUKU
            root -> Mode.ROOT
            else -> Mode.OFF
        }
        val note = when {
            !enabled -> "特权通道已关闭（默认）。开启后才尝试 Shizuku / Root。"
            !installed && !root -> "未检测到 Shizuku，也未取得 Root：保持无障碍通道。"
            installed && !running -> "已安装 Shizuku 但未运行：请先在 Shizuku 中启动服务。"
            running && !granted -> "Shizuku 已运行，尚未授权给影子意识。"
            mode == Mode.SHIZUKU -> "Shizuku 通道就绪：以 shell 权限执行 input/screencap。"
            mode == Mode.ROOT -> "Root 通道就绪。"
            else -> "特权通道未就绪。"
        }
        status = Status(enabled, installed, running, granted, root, mode, note)
        return status
    }

    fun requestShizukuPermission() {
        if (!shizukuInstalled(appContext)) return
        runCatching {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQUEST_CODE)
            }
        }.onFailure { Log.w(TAG, "请求 Shizuku 授权失败", it) }
    }

    val active: Boolean get() = status.mode != Mode.OFF

    /**
     * 动作白名单（2.0.1 P0）：特权通道不再接受任意 shell 字符串，
     * 只接受这里声明的参数化动作；参数逐个校验后再拼固定模板，杜绝命令注入。
     */
    sealed interface Action {
        val describe: String
        data class Tap(val x: Int, val y: Int) : Action {
            override val describe get() = "点击 ($x,$y)"
        }
        data class LongPress(val x: Int, val y: Int, val ms: Long = 800) : Action {
            override val describe get() = "长按 ($x,$y) ${ms}ms"
        }
        data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val ms: Long = 320) : Action {
            override val describe get() = "滑动 ($x1,$y1)→($x2,$y2) ${ms}ms"
        }
        data class KeyEvent(val code: Int) : Action {
            override val describe get() = "按键 $code"
        }
        data class Launch(val packageName: String) : Action {
            override val describe get() = "启动 $packageName"
        }
        data class ForceStop(val packageName: String) : Action {
            override val describe get() = "强停 $packageName"
        }
        data class GetProp(val key: String) : Action {
            override val describe get() = "读取属性 $key"
        }
        data class Screencap(val path: String) : Action {
            override val describe get() = "截屏到 $path"
        }
        data class DumpUi(val path: String) : Action {
            override val describe get() = "导出 UI 到 $path"
        }
        data object ScreenSize : Action {
            override val describe get() = "读取屏幕尺寸"
        }
        data object ForegroundApp : Action {
            override val describe get() = "读取前台应用"
        }
        /** SSH 只允许固定 shadow-desktop helper，目标与载荷分别校验并转义。 */
        data class SshDesktop(val target: String, val payloadJson: String) : Action {
            // 2.0.4 P2：审批摘要必须包含真实 payload，用户确认的是「要下发什么」，而不是只看到目标。
            override val describe get() = "SSH 远程下发 $target，载荷 $payloadJson"
        }
    }

    /** 参数化动作 → 固定 shell 模板；任何参数非法直接失败。 */
    private fun buildCommand(action: Action): String? = when (action) {
        is Action.Tap -> "input tap ${action.x} ${action.y}"
        is Action.LongPress -> "input swipe ${action.x} ${action.y} ${action.x} ${action.y} ${action.ms}"
        is Action.Swipe -> "input swipe ${action.x1} ${action.y1} ${action.x2} ${action.y2} ${action.ms}"
        is Action.KeyEvent -> "input keyevent ${action.code}"
        is Action.Launch -> if (validPackage(action.packageName))
            "monkey -p ${action.packageName} -c android.intent.category.LAUNCHER 1" else null
        is Action.ForceStop -> if (validPackage(action.packageName)) "am force-stop ${action.packageName}" else null
        is Action.GetProp -> if (validToken(action.key)) "getprop '${action.key}'" else null
        is Action.Screencap -> if (validToken(action.path)) "screencap -p '${action.path}'" else null
        is Action.DumpUi -> if (validToken(action.path)) "uiautomator dump '${action.path}'" else null
        Action.ScreenSize -> "wm size"
        Action.ForegroundApp -> "dumpsys activity activities | grep mResumedActivity"
        is Action.SshDesktop -> {
            // 2.0.4 P2：目标禁止 .. 穿越与 - 开头参数注入
            if (!action.target.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]*@[A-Za-z0-9][A-Za-z0-9_.:-]*"))) null
            else if (action.target.contains("..") || action.payloadJson.contains('\u0000')) null
            else {
                val quoted = "'" + action.payloadJson.replace("'", "'\\''") + "'"
                "ssh -o BatchMode=yes -o ConnectTimeout=5 ${action.target} shadow-desktop $quoted"
            }
        }
    }

    /** 统一执行入口：白名单动作 → 固定模板；高危三类需确认。 */
    suspend fun exec(action: Action, confirmed: Boolean = false): Result = withContext(HeavyWork.dispatcher) {
        val risk = com.shadow.allthings.security.HighRiskPolicy.classify(action.describe)
        if (risk != null && !confirmed) {
            return@withContext Result(
                false, status.mode,
                stderr = "需要确认：${risk.label}（高危操作必须经过确认）"
            )
        }
        val command = buildCommand(action)
            ?: return@withContext Result(false, status.mode, stderr = "参数非法，已拒绝执行：${action.describe}")
        when (status.mode) {
            Mode.SHIZUKU -> com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PrivilegeChannel") { shizukuExec(command) }
                .getOrElse { Result(false, Mode.SHIZUKU, stderr = it.message ?: "Shizuku 执行异常") }
            Mode.ROOT -> com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PrivilegeChannel") { rootExec(command) }
                .getOrElse { Result(false, Mode.ROOT, stderr = it.message ?: "Root 执行异常") }
            Mode.OFF -> Result(
                false, Mode.OFF,
                stderr = "特权通道未开启或未授权：${status.note}"
            )
        }
    }

    /** 兼容旧调用点：只允许三字以内的固定只读动作别名，其余一律拒绝。 */
    suspend fun execLegacySafe(alias: String, confirmed: Boolean = false): Result = when (alias.trim()) {
        "uiautomator-dump" -> exec(Action.DumpUi("/sdcard/Download/shadow_ui.xml"), confirmed)
        "screen-size" -> exec(Action.ScreenSize, confirmed)
        "foreground-app" -> exec(Action.ForegroundApp, confirmed)
        else -> Result(false, status.mode, stderr = "未在白名单内的特权动作：$alias")
    }

    private fun shizukuExec(command: String): Result {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        method.isAccessible = true
        val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
        val stdout = process.inputStream.bufferedReader().readText()
        val stderr = process.errorStream.bufferedReader().readText()
        val code = process.waitFor()
        return Result(code == 0, Mode.SHIZUKU, code, stdout, stderr)
    }

    private fun rootExec(command: String): Result {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        return Result(code == 0, Mode.ROOT, code, output, if (code == 0) "" else output)
    }

    /** 真实 Root 探测：跑一次 `su -c id`，看是否拿到 uid=0。结果缓存，避免反复 fork。 */
    @Volatile private var rootCache: Boolean? = null

    private fun detectRoot(): Boolean {
        rootCache?.let { return it }
        val granted = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PrivilegeChannel") {
            val process = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            val code = process.waitFor()
            code == 0 && out.contains("uid=0")
        }.getOrDefault(false)
        rootCache = granted
        return granted
    }

    // ---------------------------------------------------------- 常用破限动作

    suspend fun tap(x: Int, y: Int): Result = exec(Action.Tap(x, y))

    suspend fun longPress(x: Int, y: Int, ms: Long = 800): Result =
        exec(Action.LongPress(x, y, ms))

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long = 320): Result =
        exec(Action.Swipe(x1, y1, x2, y2, ms))

    suspend fun keyEvent(code: Int): Result = exec(Action.KeyEvent(code))

    /** v2.0：文本输入不再经过 shell，改走无障碍 ACTION_SET_TEXT / IME 直灌；彻底删除 confirmed=true 绕过。 */
    suspend fun inputText(text: String): Result = withContext(Dispatchers.Main) {
        val r = com.shadow.allthings.automation.AccessibilityBridge.perform(
            com.shadow.allthings.data.ActionStep(
                com.shadow.allthings.data.ActionType.INPUT_TEXT,
                value = text
            )
        )
        Result(r.ok, Mode.OFF, if (r.ok) 0 else -1, r.detail, if (r.ok) "" else r.detail)
    }

    private fun validPackage(pkg: String): Boolean = pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))

    /** 2.0.4 P2：参数只允许安全字符，且禁止 .. 路径穿越与 - 开头（防被当成命令选项）。 */
    private fun validToken(s: String): Boolean =
        s.isNotEmpty() && !s.startsWith("-") && !s.contains("..") &&
            s.matches(Regex("[A-Za-z0-9_.:/@-]+"))

    suspend fun launch(packageName: String): Result = exec(Action.Launch(packageName))

    suspend fun forceStop(packageName: String): Result = exec(Action.ForceStop(packageName))

    suspend fun foregroundApp(): Result = exec(Action.ForegroundApp)

    suspend fun screenSize(): Result = exec(Action.ScreenSize)

    suspend fun screencap(path: String): Result = exec(Action.Screencap(path))

    suspend fun dumpUi(path: String): Result = exec(Action.DumpUi(path))

    suspend fun getprop(key: String): Result = exec(Action.GetProp(key))
}
