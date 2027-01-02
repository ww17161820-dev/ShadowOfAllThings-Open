package com.shadow.allthings.core

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.automation.ActionChainExecutor
import com.shadow.allthings.data.AutomationMemoryRepository
import com.shadow.allthings.data.ChatRepository
import com.shadow.allthings.data.DeviceRepository
import com.shadow.allthings.data.KnowledgeRepository
import com.shadow.allthings.data.ShadowDb
import com.shadow.allthings.data.TaskRepository
import com.shadow.allthings.data.WorkflowRepository
import com.shadow.allthings.dialog.Brain
import com.shadow.allthings.dialog.LocalBrain
import com.shadow.allthings.dialog.ModelBrain
import com.shadow.allthings.dialog.NetworkSentinel
import com.shadow.allthings.dialog.VoiceIo
import com.shadow.allthings.link.LinkAdapter
import com.shadow.allthings.living.CompanionHttp
import com.shadow.allthings.living.FunctionalConnector
import com.shadow.allthings.living.WorldAccess
import com.shadow.allthings.living.WorldNodeKind
import com.shadow.allthings.living.WorldNodeStatus
import com.shadow.allthings.script.ScriptSandbox
import com.shadow.allthings.skill.SkillMiner
import com.shadow.allthings.swarm.ResourceGuard
import com.shadow.allthings.swarm.SwarmCoordinator
import com.shadow.allthings.swarm.TaskPlanner
import com.shadow.allthings.workflow.AlarmScheduler
import com.shadow.allthings.workflow.WorkflowEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class ShadowApp : Application(), androidx.work.Configuration.Provider {

    /**
     * v5.2.1：清单里移除了 androidx.startup 的 InitializationProvider（避免主线程提前加载
     * SQLCipher/Chaquopy 导致点开秒退），WorkManager 因此改为「按需初始化」。
     * 实现 Configuration.Provider 后，WorkManager.getInstance() 会走这里拿配置，
     * 定时工作流与新闻 24h 焚毁清扫恢复可靠调度，不会再抛「WorkManager is not initialized」。
     */
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder()
            .setMinimumLoggingLevel(Log.WARN)
            .build()

    /**
     * 比 onCreate 更早：先把崩溃兜底挂上，再让任何库有机会初始化。
     * 这里不碰数据库 / Keystore / Python / OpenCV / 语音引擎。
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { installCrashRecorder(base.applicationContext ?: base) }
    }

    override fun onCreate() {
        super.onCreate()
        // 只做通知渠道这种"失败也无所谓"的事；核心装配全部交给首帧之后的 LaunchedEffect。
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { createChannels(this) }
        // 端侧推理内存调度（llama.cpp / PocketPal AI 思路）：通用内存压力感知，大脑轻量常驻、告急降载
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.runtime.ModelMemoryGovernor.attach(this@ShadowApp)
        }
        // 国内 + 国际（联合国体系）官方分类锚点索引，只读镜像查询，失败静默降级
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.data.AuthorityAnchorIndex.attach(this@ShadowApp)
        }
        // 5.6.0 架构契约自检：分层、单向数据流、开源对标、丝滑预算、自动化闭环与能力注册表完整性。
        // 纯内存校验不碰磁盘，失败只记录不阻断启动，符合优雅降级原则（对标 OpenClaw 不阻塞主链路）。
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            val issues = com.shadow.allthings.core.AppArchitecture.verify() +
                com.shadow.allthings.core.AutomationArchitecture.verify() +
                com.shadow.allthings.core.SmoothRuntime.verify() +
                com.shadow.allthings.core.LiveWiringContract.verify() +
                com.shadow.allthings.voice.VoiceStreamBridge.verify()
            if (issues.isNotEmpty()) Log.w("ShadowApp", "架构契约自检异常: ${issues.joinToString("; ")}")
        }
        // v5.2 崩溃护盾：先落好目录，后续任何未捕获异常都能写进 last_crash.json
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.core.CrashShield.configure(filesDir)
        }
        // v5.2.1：WorkManager 按需初始化（清单已移除 androidx.startup，避免主线程提前加载重库）。
        // 这里在重算力池先点火一次，定时工作流与新闻 24h 焚毁清扫不再抛「未初始化」。
        kotlinx.coroutines.CoroutineScope(SupervisorJob() + com.shadow.allthings.core.HeavyWork.dispatcher).launch {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                androidx.work.WorkManager.getInstance(this@ShadowApp)
            }.onFailure { Log.w("ShadowApp", "WorkManager 初始化失败", it) }
        }
        // 专属大脑权重已作为未压缩资产封在 APK 内，首条对话按 fd 零拷贝 mmap 直接加载；
        // 不再在首启后台复制 0.8GB 到私有目录（避免双份存储与首启 IO）。
        if (com.shadow.allthings.core.CrashShield.isSafeMode()) {
            kotlinx.coroutines.CoroutineScope(SupervisorJob() + com.shadow.allthings.core.HeavyWork.dispatcher).launch {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.omni.IncidentResponse.report(
                        kind = com.shadow.allthings.omni.IncidentKind.CRASH,
                        title = "启动进入安全模式",
                        detail = com.shadow.allthings.core.CrashShield.summary().summary().take(300),
                        source = "crash-shield"
                    )
                }
            }
        }
    }

    /** 系统内存压力回调：分档释放画面缓存与推理内存，优先保前台。 */
    override fun onTrimMemory(level: Int) {        super.onTrimMemory(level)
        when {
            level >= TRIM_MEMORY_COMPLETE || level == TRIM_MEMORY_RUNNING_CRITICAL -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.omni.EnergyGovernor.observeMemoryPressure(2)
                }
                // 8 GB 保护：濒危时直接释放原生推理会话（KV cache + 临时缓冲 + 权重 mmap）
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.dialog.NativeBrainKernel.releaseSession()
                }
                com.shadow.allthings.swarm.MemorySentinel.trim(this, aggressive = true, reason = "系统内存濒危")
            }
            level >= TRIM_MEMORY_MODERATE || level == TRIM_MEMORY_RUNNING_LOW -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.omni.EnergyGovernor.observeMemoryPressure(1)
                }
                com.shadow.allthings.swarm.MemorySentinel.trim(this, aggressive = false, reason = "系统内存紧张")
            }
            level == TRIM_MEMORY_UI_HIDDEN -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.omni.EnergyGovernor.observeMemoryPressure(0)
                }
                // 切后台即回收原生推理会话：权重 mmap 与 KV cache 不常驻，回来再按需重开
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.dialog.NativeBrainKernel.releaseSession()
                }
                com.shadow.allthings.swarm.MemorySentinel.trim(this, aggressive = false, reason = "界面退到后台")
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.omni.EnergyGovernor.observeMemoryPressure(2)
        }
        com.shadow.allthings.swarm.MemorySentinel.trim(this, aggressive = true, reason = "系统低内存")
    }

    /** 崩溃先落盘再拉起诊断页，最后交回系统默认处理。捕获 Throwable，含 Error 级原生崩溃。 */
    private fun installCrashRecorder(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                val sw = java.io.StringWriter()
                throwable.printStackTrace(java.io.PrintWriter(sw))
                val stack = "线程：${thread.name}\n时间：${java.util.Date()}\n\n${sw}"
                context.getSharedPreferences(com.shadow.allthings.ui.CrashActivity.PREFS, Context.MODE_PRIVATE)
                    .edit().putString(com.shadow.allthings.ui.CrashActivity.KEY_LAST, stack).apply()
                com.shadow.allthings.ui.CrashActivity.launch(context, stack)
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                com.shadow.allthings.diagnostics.DiagnosticsExporter
                    .recordCrash(context, thread, throwable)
            }
            // v5.2：崩溃先落 last_crash.json，重启后 60 秒内二次崩溃自动进安全模式
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                com.shadow.allthings.core.CrashShield.configure(context.filesDir)
                com.shadow.allthings.core.CrashShield.record(
                    thread = thread.name,
                    error = throwable.javaClass.name,
                    detail = throwable.message ?: ""
                )
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                com.shadow.allthings.omni.IncidentResponse.report(
                    kind = com.shadow.allthings.omni.IncidentKind.CRASH,
                    title = "未捕获异常：${throwable.javaClass.simpleName}",
                    detail = (throwable.message ?: "").take(300),
                    source = "crash-handler"
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val scheduler = NotificationChannel(
            CHANNEL_SCHEDULER,
            "影子定时与挂机",
            NotificationManager.IMPORTANCE_LOW
        ).apply { description = "定时工作流与后台自动化任务" }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "影子提醒",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = "工作流执行结果与重要事件" }
        manager.createNotificationChannels(listOf(scheduler, alerts))
    }

    companion object {
        const val CHANNEL_SCHEDULER = "shadow_scheduler"
        const val CHANNEL_ALERTS = "shadow_alerts"
    }
}
