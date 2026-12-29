package com.shadow.allthings.workflow

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.shadow.allthings.bus.AutomationEventBus
import kotlinx.coroutines.launch

/**
 * 系统事件 → [AutomationEventBus] 桥（2.0.1）：
 * 时间滴答 / 电量与充电 / 网络变化三路注册后立即生效；
 * 通知与 App 切换由 NotificationBrainService、ShadowAccessibilityService 直接上报。
 */
object AutomationEventBridge {

    @Volatile
    private var started = false

    /** TIME_TICK 节流：系统每分钟一跳，最多每 55 秒分发一次，避免事件风暴。 */
    @Volatile
    private var lastTickAt = 0L
    private const val TICK_MIN_INTERVAL_MS = 55_000L

    private fun tickDetail(): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationEventBridge") {
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                    val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                    val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
                    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL
                    if (percent >= 0) {
                        AutomationEventBus.emitBattery(percent, charging)
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationEventBridge") {
                            com.shadow.allthings.omni.EnergyGovernor.observeBattery(percent, charging)
                        }
                    }
                }
            }, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val now = System.currentTimeMillis()
                    if (now - lastTickAt < TICK_MIN_INTERVAL_MS) return
                    lastTickAt = now
                    AutomationEventBus.emitTime(tickDetail())
                }
            }, IntentFilter(Intent.ACTION_TIME_TICK))
        }
        // 网络事件：复用既有 NetworkSentinel，避免重复注册连通性广播
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationEventBridge") {
            com.shadow.allthings.core.AppGraph.scope.launch {
                com.shadow.allthings.core.AppGraph.network.state.collect { state ->
                    AutomationEventBus.emitNetwork(state.online)
                }
            }
        }
        // 事件路由：任何事件进来都匹配一次工作流条件
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationEventBridge") {
            com.shadow.allthings.core.AppGraph.scope.launch {
                AutomationEventBus.events.collect { event ->
                    // 定时事件只在「确实配置了 time=」的工作流上分发，普通 tick 不打扰
                    if (event.kind == AutomationEventBus.Kind.TIME_TICK) {
                        AutomationEventRouter.routeTime(app, event)
                    } else {
                        AutomationEventRouter.route(app, event)
                    }
                }
            }
        }
    }
}
