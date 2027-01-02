package com.shadow.allthings.workflow

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.shadow.allthings.core.runtimeFrom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 前台挂机服务：定时工作流与离线队列的落地执行者，常驻低优先级通知。
 */
class ShadowForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 后台服务不依赖静态单例：首次使用时从 Hilt 入口取注入运行时。 */
    private val runtime by lazy { runtimeFrom(this) }

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat("定时与离线队列已接管")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_WARM
        when (action) {
            ACTION_RUN_WORKFLOW -> {
                val id = intent?.getLongExtra(EXTRA_WORKFLOW_ID, -1L) ?: -1L
                if (id > 0) {
                    scope.launch {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowForegroundService") { runtime.engine.runWorkflow(id) }
                            .onFailure { Log.w(TAG, "工作流执行失败 $id", it) }
                        stopSelf(startId)
                    }
                } else stopSelf(startId)
            }
            ACTION_DRAIN_QUEUE -> {
                scope.launch {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowForegroundService") { runtime.engine.drainQueue() }
                        .onFailure { Log.w(TAG, "队列重放失败", it) }
                    stopSelf(startId)
                }
            }
            ACTION_RUN_STEPS -> {
                val name = intent?.getStringExtra(EXTRA_NAME) ?: "临时工作流"
                val raw = intent?.getStringExtra(EXTRA_STEPS).orEmpty()
                scope.launch {
                    val steps = com.shadow.allthings.automation.ActionCodec.decode(raw)
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowForegroundService") { runtime.engine.runSteps(name, steps) }
                        .onFailure { Log.w(TAG, "临时工作流失败", it) }
                    stopSelf(startId)
                }
            }
            ACTION_KEEP_ALIVE -> {
                val reason = intent?.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "长任务守护" }
                startForegroundCompat(reason)
                scheduleIdleStop()
            }
            ACTION_RELEASE -> scheduleIdleStop()
            else -> stopSelf(startId)
        }
        return if (intent?.action == ACTION_KEEP_ALIVE) START_STICKY else START_NOT_STICKY
    }

    /** 空闲 10 分钟自动退出，避免长期占着前台通知与内存。 */
    private fun scheduleIdleStop() {
        handler.removeCallbacks(idleStop)
        handler.postDelayed(idleStop, IDLE_STOP_MS)
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val idleStop = Runnable {
        if (refs <= 0) {
            Log.i(TAG, "守护任务已空闲 ${IDLE_STOP_MS / 60_000} 分钟，自动释放前台服务")
            stopSelf()
        } else {
            scheduleIdleStop()
        }
    }

    private fun startForegroundCompat(reason: String) {
        val notification = Notifier.runningNotification(this, reason + " · 低功耗待命（空闲 10 分钟自动释放）")
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                startForeground(Notifier.RUNNING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                startForeground(Notifier.RUNNING_ID, notification, 0)
            }
            else -> startForeground(Notifier.RUNNING_ID, notification)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        onServiceGone()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ShadowFgService"
        private const val IDLE_STOP_MS = 10 * 60_000L
        const val ACTION_RUN_WORKFLOW = "com.shadow.allthings.action.RUN_WORKFLOW"
        const val ACTION_DRAIN_QUEUE = "com.shadow.allthings.action.DRAIN_QUEUE"
        const val ACTION_RUN_STEPS = "com.shadow.allthings.action.RUN_STEPS"
        const val ACTION_WARM = "com.shadow.allthings.action.WARM"
        const val ACTION_KEEP_ALIVE = "com.shadow.allthings.action.KEEP_ALIVE"
        const val ACTION_RELEASE = "com.shadow.allthings.action.RELEASE"
        const val EXTRA_WORKFLOW_ID = "workflow_id"
        const val EXTRA_NAME = "workflow_name"
        const val EXTRA_STEPS = "workflow_steps"

        /** 正在执行的长任务计数：>0 时服务常驻，归零后空闲 10 分钟自动释放。 */
        @Volatile
        private var refs: Int = 0

        @Volatile
        private var started: Boolean = false

        fun acquire(context: android.content.Context, reason: String) {
            refs++
            started = true
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowForegroundService") {
                androidx.core.content.ContextCompat.startForegroundService(
                    context,
                    Intent(context, ShadowForegroundService::class.java)
                        .setAction(ACTION_KEEP_ALIVE)
                        .putExtra(EXTRA_NAME, reason)
                )
            }.onFailure { Log.w(TAG, "守护服务启动失败", it) }
        }

        fun release(context: android.content.Context) {
            refs = (refs - 1).coerceAtLeast(0)
            if (!started) return
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowForegroundService") {
                context.startService(
                    Intent(context, ShadowForegroundService::class.java).setAction(ACTION_RELEASE)
                )
            }
        }

        fun activeTaskCount(): Int = refs

        internal fun onServiceGone() {
            started = false
            refs = 0
        }
    }
}
