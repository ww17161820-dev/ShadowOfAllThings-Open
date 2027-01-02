package com.shadow.allthings.care

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.core.ShadowApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 主动关怀触发器：低电量、长时间没互动两类，本地定时检查，只在必要时发一条通知。
 * 冷却时间写在本地，避免反复打扰。判断逻辑抽成纯函数便于单测。
 */
object ProactiveWatcher {

    private const val PREFS = "shadow_proactive"
    private const val KEY_LOW_AT = "low_at"
    private const val KEY_QUIET_AT = "quiet_at"
    private const val KEY_TOUCH_AT = "touch_at"

    private const val LOW_BATTERY_COOLDOWN = 6 * 60 * 60 * 1000L
    private const val QUIET_COOLDOWN = 4 * 60 * 60 * 1000L
    private const val QUIET_GAP = 3 * 60 * 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun lowBatteryNudge(percent: Int, charging: Boolean, lastLowAt: Long, now: Long): Boolean =
        percent in 1..20 && !charging && now - lastLowAt > LOW_BATTERY_COOLDOWN

    fun quietNudge(lastTouchAt: Long, lastQuietAt: Long, now: Long): Boolean =
        lastTouchAt > 0 && now - lastTouchAt > QUIET_GAP && now - lastQuietAt > QUIET_COOLDOWN

    /** 每次与助手交互时调用，刷新「最近互动时间」。 */
    fun touch(context: Context) {
        prefs(context).edit().putLong(KEY_TOUCH_AT, System.currentTimeMillis()).apply()
    }

    fun start(context: Context) {
        val app = context.applicationContext
        scope.launch {
            while (true) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ProactiveWatcher") { tick(app) }.onFailure { Log.w("ProactiveWatcher", "检查失败", it) }
                delay(15 * 60 * 1000L)
            }
        }
    }

    private fun tick(context: Context) {
        val runtime = runtimeFrom(context)
        if (!runtime.ready) return
        val now = System.currentTimeMillis()
        val snapshot = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ProactiveWatcher") { runtime.guard.snapshot() }.getOrNull() ?: return
        val p = prefs(context)
        if (lowBatteryNudge(snapshot.batteryPercent, snapshot.charging, p.getLong(KEY_LOW_AT, 0), now)) {
            p.edit().putLong(KEY_LOW_AT, now).apply()
            notify(context, "电量只剩 ${snapshot.batteryPercent}%", "建议先充电，后台灌库与模型加载会暂停以省电。")
            CareMemory.remember(context, "关怀", "低电量 ${snapshot.batteryPercent}% 提醒")
        }
        val lastTouch = p.getLong(KEY_TOUCH_AT, 0)
        if (quietNudge(lastTouch, p.getLong(KEY_QUIET_AT, 0), now)) {
            p.edit().putLong(KEY_QUIET_AT, now).apply()
            notify(context, "好久没聊了", "我在。说「自检」看看状态，或直接告诉我你要做什么。")
            CareMemory.remember(context, "关怀", "长时间未互动主动打招呼")
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun notify(context: Context, title: String, text: String) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ProactiveWatcher") {
            val notification = NotificationCompat.Builder(context, ShadowApp.CHANNEL_ALERTS)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(7412, notification)
        }.onFailure { Log.w("ProactiveWatcher", "通知失败", it) }
    }
}
