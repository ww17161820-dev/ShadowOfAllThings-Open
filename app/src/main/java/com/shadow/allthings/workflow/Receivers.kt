package com.shadow.allthings.workflow

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.data.TaskEntry

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val runtime = runtimeFrom(context)
        runtime.ensureInit(context)
        if (!runtime.ready) return
        val workflowId = intent.getLongExtra(EXTRA_WORKFLOW_ID, -1L)
        if (workflowId <= 0) return
        val online = runtime.network.isOnline()
        val networkRequired = intent.getBooleanExtra(EXTRA_NETWORK_REQUIRED, false)
        if (networkRequired && !online) {
            runtime.tasks.enqueue("workflow", workflowId.toString(), networkRequired = true)
            // 离线入队也必须排下一次，不能因一次离线让每日任务永久停摆
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Receivers") {
                runtime.workflows.all().firstOrNull { it.id == workflowId }?.let { wf ->
                    if (TriggerSpec.scheduleOf(wf.trigger).startsWith("daily") ||
                        TriggerSpec.scheduleOf(wf.trigger).startsWith("interval")
                    ) runtime.alarms.schedule(wf)
                }
            }
            return
        }
        val service = Intent(context, ShadowForegroundService::class.java).apply {
            action = ShadowForegroundService.ACTION_RUN_WORKFLOW
            putExtra(ShadowForegroundService.EXTRA_WORKFLOW_ID, workflowId)
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Receivers") { ContextCompat.startForegroundService(context, service) }
    }

    companion object {
        const val ACTION_RUN_WORKFLOW = "com.shadow.allthings.action.ALARM_WORKFLOW"
        const val EXTRA_WORKFLOW_ID = "alarm_workflow_id"
        const val EXTRA_NETWORK_REQUIRED = "alarm_network_required"
    }
}

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        val runtime = runtimeFrom(context)
        runtime.ensureInit(context)
        if (!runtime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Receivers") { runtime.alarms.rescheduleAll(runtime.workflows.all()) }
        // 1.16.7：Dreamkeeper 3 点定时同样在重启后恢复
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Receivers") { com.shadow.allthings.dream.Dreamkeeper.schedule(context, runtime.settings.dreamEnabled) }
        // 开机补跑待办队列
        val pending = runtime.tasks.due(System.currentTimeMillis(), runtime.network.isOnline())
        if (pending.isNotEmpty()) {
            val service = Intent(context, ShadowForegroundService::class.java).apply {
                action = ShadowForegroundService.ACTION_DRAIN_QUEUE
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Receivers") { ContextCompat.startForegroundService(context, service) }
        }
        runtime.memory.audit("boot", "恢复定时与队列", "待办 ${pending.size} 条")
    }
}
