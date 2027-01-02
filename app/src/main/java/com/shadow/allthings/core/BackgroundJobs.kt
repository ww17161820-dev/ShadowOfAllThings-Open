package com.shadow.allthings.core

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 全局后台任务：不随界面关闭而取消，完成后发通知并写审计。
 * 用于本地长文档解析、批量采集这类「挂断后仍要继续」的任务。
 */
object BackgroundJobs {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun launch(context: Context, label: String, block: suspend () -> String): Job = scope.launch {
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BackgroundJobs") { block() }
        val text = result.getOrElse { "失败：${it.message ?: it.javaClass.simpleName}" }
        notify(context, label, text)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BackgroundJobs") { runtimeFrom(context.applicationContext).memory.audit("后台任务", "$label → ${text.take(80)}") }
        Log.i("BackgroundJobs", "$label：${text.take(120)}")
    }

    private fun notify(context: Context, label: String, text: String) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BackgroundJobs") {
            val notification = NotificationCompat.Builder(context, ShadowApp.CHANNEL_ALERTS)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("影子后台任务完成 · $label")
                .setContentText(text.take(80))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(500)))
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(7411, notification)
        }.onFailure { Log.w("BackgroundJobs", "通知失败", it) }
    }
}
