package com.shadow.allthings.bus

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 无人值守事件闭环（2.0.1）。
 *
 * 通知 / 时间 / 网络 / 电量 / App 切换五大来源统一进入本总线，
 * 由 WorkflowEngine 侧按 TriggerSpec 条件匹配后交 WorkManager 可靠调度执行。
 * 纯 Kotlin，零 Android 依赖，可直接单测匹配逻辑。
 */
object AutomationEventBus {

    enum class Kind { TIME_TICK, NETWORK, BATTERY, CHARGING, NOTIFICATION, APP_SWITCH, HARDWARE }

    data class Event(
        val kind: Kind,
        val source: String,
        val detail: String = "",
        val packageName: String = "",
        val online: Boolean? = null,
        val batteryPercent: Int? = null,
        val charging: Boolean? = null,
        /** 硬件事件来源：usb/ble/bt_hid/ir/sensor/shizuku/mqtt/modbus/serial_hid。 */
        val hardware: String = "",
        val ok: Boolean? = null,
        val at: Long = System.currentTimeMillis()
    )

    private val _events = MutableSharedFlow<Event>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<Event> = _events.asSharedFlow()

    @Volatile
    var lastEvent: Event? = null
        private set

    @Volatile
    var deliveredCount: Long = 0L
        private set

    fun emit(event: Event) {
        lastEvent = event
        deliveredCount++
        _events.tryEmit(event)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationEventBus") {
            com.shadow.allthings.runtime.EventDispatcher.publish(
                "automation.${event.kind.name.lowercase()}", event.source, event.detail.take(160)
            )
        }
    }

    fun emitTime(detail: String = "tick") = emit(Event(Kind.TIME_TICK, "system", detail))
    fun emitNetwork(online: Boolean) = emit(Event(Kind.NETWORK, "system", if (online) "online" else "offline", online = online))
    fun emitBattery(percent: Int, charging: Boolean) =
        emit(Event(Kind.BATTERY, "system", "$percent%", batteryPercent = percent, charging = charging))
    fun emitNotification(pkg: String, title: String) =
        emit(Event(Kind.NOTIFICATION, "notification", title, packageName = pkg))
    fun emitAppSwitch(pkg: String) =
        emit(Event(Kind.APP_SWITCH, "a11y", pkg, packageName = pkg))

    /** 4.0.0 硬件事件源：USB/BLE/蓝牙 HID/红外/传感器/Shizuku/MQTT/Modbus/串口 HID 统一入总线。 */
    fun emitHardware(transport: String, action: String, detail: String = "", ok: Boolean = true) {
        val label = transport.trim().lowercase().ifBlank { "hardware" }
        emit(
            Event(
                kind = Kind.HARDWARE,
                source = label,
                detail = "$action${if (detail.isBlank()) "" else "：${detail.take(160)}"}",
                hardware = label,
                ok = ok
            )
        )
    }

    /** 4.3.0 P0 设备验收审计事件：附带 requestId 便于全链路追踪（纯本地，不外传）。 */
    fun emitDiagnostic(requestId: String, chain: String, status: String, detail: String = "") {
        emit(
            Event(
                kind = Kind.HARDWARE,
                source = "diagnostic",
                detail = "requestId=$requestId|chain=$chain|status=$status|${detail.take(160)}",
                hardware = "diagnostic",
                ok = status.equals("PASS", ignoreCase = true)
            )
        )
    }

    /**
     * 事件是否满足 trigger 的条件（排程部分由 WorkManager/AlarmScheduler 负责）：
     *  net= / charging= / battery>= / screen=（前台应用或通知标题）/ notify=（通知包含）。
     * 任一条件不满足即 false；未知条件保守视为不匹配（宁可不跑，不误跑）。
     */
    fun satisfied(trigger: String, event: Event): Boolean {
        val spec = com.shadow.allthings.workflow.TriggerSpec.parse(trigger)
        if (spec.conditions.isEmpty()) return false
        for (c in spec.conditions) {
            val ok = when (c.kind) {
                com.shadow.allthings.workflow.TriggerSpec.Kind.NET ->
                    event.online != null && (event.online == (c.value == "online"))
                com.shadow.allthings.workflow.TriggerSpec.Kind.CHARGING ->
                    event.charging != null && (event.charging == (c.value == "on"))
                com.shadow.allthings.workflow.TriggerSpec.Kind.BATTERY -> {
                    val level = event.batteryPercent ?: return false
                    val target = c.value.toIntOrNull() ?: return false
                    when (c.op) {
                        ">=" -> level >= target
                        "<=" -> level <= target
                        ">" -> level > target
                        "<" -> level < target
                        else -> level == target
                    }
                }
                com.shadow.allthings.workflow.TriggerSpec.Kind.SCREEN ->
                    (event.kind == Kind.APP_SWITCH && event.packageName.contains(c.value, true)) ||
                        (event.kind == Kind.NOTIFICATION && event.detail.contains(c.value, true))
                com.shadow.allthings.workflow.TriggerSpec.Kind.APP ->
                    event.kind == Kind.APP_SWITCH && event.packageName.contains(c.value, true)
                com.shadow.allthings.workflow.TriggerSpec.Kind.NOTIFY ->
                    event.kind == Kind.NOTIFICATION && event.detail.contains(c.value, true)
                com.shadow.allthings.workflow.TriggerSpec.Kind.TIME -> {
                    // 定时条件：HH:mm 与 TIME_TICK 的 detail 精确匹配（两侧都归一化为 HH:mm）
                    event.kind == Kind.TIME_TICK &&
                        com.shadow.allthings.workflow.TriggerSpec.normalizeTime(event.detail) ==
                        com.shadow.allthings.workflow.TriggerSpec.normalizeTime(c.value)
                }
                // P1-18：INVALID / UNKNOWN 一律不匹配（fail-closed，宁可不跑也不误跑）
                com.shadow.allthings.workflow.TriggerSpec.Kind.INVALID,
                com.shadow.allthings.workflow.TriggerSpec.Kind.UNKNOWN -> false
            }
            if (!ok) return false
        }
        return true
    }

    fun resetForTest() {
        lastEvent = null
        deliveredCount = 0
    }
}
