package com.shadow.allthings.diagnostics

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.shadow.allthings.BuildConfig
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.vision.VisionHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 一键诊断包：脱敏后的设备/权限/视觉/语音/纯原生算法状态 + 操作轨迹 + 崩溃栈 + 应用日志。
 * 默认不包含画面文字内容，避免把聊天记录、账号界面带出去。
 */
class DiagnosticsExporter(
    private val context: Context,
    private val runtime: ShadowRuntime
) {

    suspend fun export(includeScreenText: Boolean = false): Result<File> =
        withContext(Dispatchers.IO) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") {
                val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val zip = File(dir, "shadow-diag-$stamp.zip")
                ZipOutputStream(zip.outputStream().buffered()).use { out ->
                    put(out, "summary.txt", buildSummary(includeScreenText))
                    put(out, "trace.log", TraceLog.dump().joinToString("\n").ifBlank { "（暂无操作轨迹）" })
                    put(out, "logcat.txt", readLogcat())
                    put(out, "crash.txt", readCrash())
                    put(out, "errors.txt", ErrorCenter.summary())
                }
                TraceLog.add("diagnostics", "导出诊断包 ${zip.name}（${zip.length() / 1024} KB）")
                zip
            }
        }

    private fun put(out: ZipOutputStream, name: String, content: String) {
        out.putNextEntry(ZipEntry(name))
        out.write(TraceLog.redact(content).toByteArray(Charsets.UTF_8))
        out.closeEntry()
    }

    private fun buildSummary(includeScreenText: Boolean): String {
        val sb = StringBuilder()
        sb.appendLine("影子意识 · 诊断摘要")
        sb.appendLine("时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
        sb.appendLine("版本：${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        sb.appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} / ${Build.DEVICE}")
        sb.appendLine("系统：Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("ABI：${Build.SUPPORTED_ABIS.joinToString()}")
        sb.appendLine()

        sb.appendLine("== 权限状态 ==")
        sb.appendLine("无障碍服务：${if (isAccessibilityEnabled()) "已开启" else "未开启"}")
        sb.appendLine("无障碍运行实例：${if (AccessibilityBridge.isReady()) "已连接" else "未连接"}")
        sb.appendLine("通知：${if (NotificationManagerCompat.from(context).areNotificationsEnabled()) "允许" else "关闭"}")
        sb.appendLine("悬浮窗：${if (Settings.canDrawOverlays(context)) "允许" else "关闭"}")
        sb.appendLine("忽略电池优化：${if (isIgnoringBattery()) "是" else "否"}")
        sb.appendLine("录音权限：${if (hasPermission(android.Manifest.permission.RECORD_AUDIO)) "有" else "无"}")
        sb.appendLine("精确闹钟：${if (Build.VERSION.SDK_INT < 31 || alarmAllowed()) "可用" else "受限"}")
        sb.appendLine()

        sb.appendLine("== 视觉 ==")
        sb.appendLine("截屏服务：${if (VisionHub.isCaptureReady()) "已就绪" else "未授权/已停止"}")
        sb.appendLine("最近错误：${VisionHub.lastError ?: "无"}")
        val frame = VisionHub.latestFrame
        sb.appendLine("最近识屏：${if (frame == null) "无" else "${frame.width}x${frame.height}，${frame.blocks.size} 个文字块"}")
        if (frame != null) {
            sb.appendLine("最近识屏时间：${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(frame.capturedAt))}")
            if (includeScreenText) {
                sb.appendLine("画面文字（已截断）：")
                sb.appendLine(frame.plainText().take(1200))
            } else {
                sb.appendLine("画面文字：未包含（隐私默认关闭）")
            }
        }
        sb.appendLine("图标模板数：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.templates.list().size }.getOrDefault(0)}")
        sb.appendLine()

        sb.appendLine("== 端侧中文语音 ==")
        sb.appendLine("识别：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.asr.status() }.getOrDefault("未知")}")
        sb.appendLine("播报：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.voice.ttsStatus() }.getOrDefault("未知")}")
        sb.appendLine()

        sb.appendLine("== 推理引擎 ==")
        sb.appendLine("外部模型依赖：已彻底移除（无任何外部模型权重 / 无云端 API）")
        sb.appendLine()

        sb.appendLine("== 数据与配置 ==")
        sb.appendLine("技能卡：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.memory.skills().size }.getOrDefault(0)}")
        sb.appendLine("错题：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.memory.mistakes().size }.getOrDefault(0)}")
        sb.appendLine("工具：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.memory.tools().size }.getOrDefault(0)}")
        sb.appendLine("工作流：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.workflows.all().size }.getOrDefault(0)}")
        sb.appendLine("Home Assistant：${if (com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.settings.haBaseUrl }.getOrDefault("").isNotBlank()) "已配置" else "未配置"}")
        sb.appendLine("网络在线：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { runtime.network.isOnline() }.getOrDefault(false)}")
        sb.appendLine()
        sb.appendLine("== ErrorCenter 收敛错误 ==")
        sb.appendLine(ErrorCenter.summary(20))
        return sb.toString()
    }

    private fun isAccessibilityEnabled(): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") {
        val enabled = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        enabled.contains(context.packageName, ignoreCase = true) &&
            enabled.contains("ShadowAccessibilityService", ignoreCase = true)
    }.getOrDefault(false)

    private fun isIgnoringBattery(): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") {
        val power = context.getSystemService(PowerManager::class.java)
        power?.isIgnoringBatteryOptimizations(context.packageName) == true
    }.getOrDefault(false)

    private fun alarmAllowed(): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") {
        val manager = context.getSystemService(android.app.AlarmManager::class.java)
        Build.VERSION.SDK_INT < 31 || manager?.canScheduleExactAlarms() == true
    }.getOrDefault(false)

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun readCrash(): String {
        val file = File(context.filesDir, "diagnostics/last_crash.txt")
        if (!file.isFile) return "（暂无崩溃记录）"
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") { file.readText().take(32_000) }.getOrDefault("（读取失败）")
    }

    /** 只取本应用相关日志，避免把整机日志带走。 */
    private fun readLogcat(): String = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") {
        val process = Runtime.getRuntime().exec(
            arrayOf("logcat", "-d", "-t", "800", "-v", "time")
        )
        val text = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        val filtered = text.lineSequence()
            .filter { line ->
                line.contains("com.shadow.allthings") ||
                    line.contains("ShadowA11y") ||
                    line.contains("ShadowLlama") ||
                    line.contains("ShadowVision") ||
                    line.contains("AndroidRuntime")
            }
            .joinToString("\n")
        filtered.take(200_000).ifBlank { "（没有相关日志）" }
    }.getOrDefault("（读取日志失败：系统限制）")

    companion object {
        /** 崩溃时同步写入，保证下次导出能带上。 */
        fun recordCrash(context: Context, thread: Thread, throwable: Throwable) {
            ErrorCenter.record("Crash", "线程 ${thread.name}", throwable)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DiagnosticsExporter") {
                val dir = File(context.filesDir, "diagnostics").apply { mkdirs() }
                val text = buildString {
                    appendLine("时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
                    appendLine("线程：${thread.name}")
                    appendLine("异常：${throwable.javaClass.name}: ${throwable.message}")
                    appendLine(throwable.stackTraceToString().take(24_000))
                }
                File(dir, "last_crash.txt").writeText(text)
            }
        }
    }
}
