package com.shadow.allthings.workflow

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.shadow.allthings.data.WorkflowEntry
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 精确定时：整点闹钟唤醒 + 开机恢复 + 每日滚动排程。
 * trigger 支持 "daily:HH:mm"，"interval:分钟"，"manual"。
 */
class AlarmScheduler(private val context: Context) {

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun canScheduleExact(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) alarmManager.canScheduleExactAlarms() else true

    fun schedule(workflow: WorkflowEntry) {
        val next = nextTrigger(workflow.trigger, System.currentTimeMillis()) ?: return
        val pending = pendingIntent(
            workflow.id,
            com.shadow.allthings.runtime.UnifiedScheduler.requiresNetwork(workflow.trigger)
        )
        val shown = try {
            if (canScheduleExact()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "定时排程失败 workflow=${workflow.id}", t)
            false
        }
        if (shown) Log.i(TAG, "已排程 workflow=${workflow.id} at=$next")
    }

    fun cancel(id: Long) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AlarmScheduler") { alarmManager.cancel(pendingIntent(id, false)) }
    }

    fun rescheduleAll(workflows: List<WorkflowEntry>) {
        workflows.filter { it.enabled }.forEach { schedule(it) }
    }

    private fun pendingIntent(id: Long, networkRequired: Boolean): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_RUN_WORKFLOW
            putExtra(AlarmReceiver.EXTRA_WORKFLOW_ID, id)
            putExtra(AlarmReceiver.EXTRA_NETWORK_REQUIRED, networkRequired)
        }
        return PendingIntent.getBroadcast(
            context,
            (id % Int.MAX_VALUE).toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        private const val TAG = "AlarmScheduler"

        /** 计算下一次触发时间；支持 once/daily/interval；条件段（|net=...）自动忽略。 */
        fun nextTrigger(trigger: String, now: Long): Long? {
            val schedule = trigger.substringBefore('|')
            val normalized = when {
                schedule.startsWith("interval:") -> {
                    val minutes = schedule.substringAfter(':').toLongOrNull()?.coerceIn(1, 24 * 60)
                    if (minutes == null) return null
                    "interval:$minutes"
                }
                else -> schedule
            }
            return com.shadow.allthings.runtime.UnifiedScheduler.nextTrigger(normalized, now)
        }
    }
}
