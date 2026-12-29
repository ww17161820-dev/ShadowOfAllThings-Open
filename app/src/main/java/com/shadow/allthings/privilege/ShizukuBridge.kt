package com.shadow.allthings.privilege

import android.content.Context
import android.content.pm.PackageManager
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Shizuku 通道：不 Root 情况下借用 ADB 权限执行系统级命令。
 *
 * 铁律：
 *  1. 未安装 / 未运行 / 未授权都如实返回状态，绝不假装可用；
 *  2. 只执行用户明确触发的命令（多开投放、输入注入），全部留审计；
 *  3. 钱、库、未签名接入三类高危动作仍走二次确认，不在此处放行。
 */
object ShizukuBridge {

    const val PACKAGE = "moe.shizuku.privileged.api"

    enum class State(val label: String) {
        NOT_INSTALLED("未安装 Shizuku"),
        NOT_RUNNING("Shizuku 已安装但服务未启动"),
        NO_PERMISSION("Shizuku 未授权给本应用"),
        READY("Shizuku 已就绪")
    }

    data class ExecResult(val ok: Boolean, val output: String)

    fun installed(context: Context?): Boolean {
        val ctx = context ?: return false
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShizukuBridge") {
            ctx.packageManager.getPackageInfo(PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    /** 状态探测全部包裹异常：Shizuku 进程随时可能被杀，不能因此让宿主闪退。 */
    fun state(context: Context?): State = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShizukuBridge") {
        if (!rikka.shizuku.Shizuku.pingBinder()) {
            return@runCatching if (installed(context)) State.NOT_RUNNING else State.NOT_INSTALLED
        }
        val granted = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShizukuBridge") { rikka.shizuku.Shizuku.checkSelfPermission() }
            .getOrNull() == PackageManager.PERMISSION_GRANTED
        if (granted) State.READY else State.NO_PERMISSION
    }.getOrDefault(if (installed(context)) State.NOT_RUNNING else State.NOT_INSTALLED)

    /** 拉起 Shizuku 授权对话框；用户拒绝或未运行都只是保持当前状态。 */
    fun requestPermission(requestCode: Int = 4301) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShizukuBridge") {
            if (rikka.shizuku.Shizuku.isPreV11()) return
            if (rikka.shizuku.Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                rikka.shizuku.Shizuku.requestPermission(requestCode)
            }
        }
    }

    /** 执行一条 shell 命令；输出截断到 4,000 字，避免日志爆量。 */
    fun exec(command: String): ExecResult {
        val current = state(null)
        if (current != State.READY) return ExecResult(false, "Shizuku 不可用：${current.label}")
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShizukuBridge") {
            val process = newProcess(arrayOf("sh", "-c", command))
                ?: return ExecResult(false, "Shizuku 未提供可用的进程通道")
            val out = BufferedReader(InputStreamReader(process.inputStream)).readText()
            val err = BufferedReader(InputStreamReader(process.errorStream)).readText()
            val code = process.waitFor()
            ExecResult(code == 0, (out + err).trim().take(4000))
        }.getOrElse { ExecResult(false, "执行失败：${it.message ?: it.javaClass.simpleName}") }
    }

    /**
     * Shizuku 13 把 newProcess 标为私有，这里通过反射调用公开的 Process 通道；
     * 反射失败（版本变更 / 未授权）一律返回 null，由 [exec] 如实报错。
     */
    private fun newProcess(command: Array<String>): Process? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShizukuBridge") {
        val method = Class.forName("rikka.shizuku.Shizuku").getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        )
        method.isAccessible = true
        method.invoke(null, command, null, null) as? Process
    }.getOrNull()
}
