package com.shadow.allthings.workflow

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.shadow.allthings.vision.VisionHub

/**
 * 条件触发器：在工作流真正执行前逐条核验，任一不满足就本次跳过。
 * 屏幕类条件走真实截图 + 本地 OCR，不做"大概在"的猜测。
 */
object TriggerEvaluator {

    data class Verdict(val satisfied: Boolean, val reason: String)

    suspend fun evaluate(
        context: Context,
        conditions: List<TriggerSpec.Condition>,
        online: Boolean,
        currentApp: String = "",
        currentNotification: String = "",
        nowMinutes: Int = -1
    ): Verdict {
        if (conditions.isEmpty()) return Verdict(true, "无条件")
        val minutes = if (nowMinutes >= 0) nowMinutes else {
            val cal = java.util.Calendar.getInstance()
            cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        }
        for (condition in conditions) {
            when (condition.kind) {
                TriggerSpec.Kind.INVALID, TriggerSpec.Kind.UNKNOWN ->
                    // 2.1.1 P1-18：fail-closed —— 非法条件绝不静默放过
                    return Verdict(false, "触发条件非法，已拒绝执行：${condition.value}")
                TriggerSpec.Kind.NET -> {
                    val wantOnline = condition.value == "online"
                    if (online != wantOnline) {
                        return Verdict(
                            false,
                            "需要网络${if (wantOnline) "在线" else "离线"}，当前${if (online) "在线" else "离线"}"
                        )
                    }
                }
                TriggerSpec.Kind.CHARGING -> {
                    val want = condition.value == "on"
                    val charging = isCharging(context)
                    if (charging != want) {
                        return Verdict(false, "需要${if (want) "正在充电" else "未充电"}，当前${if (charging) "充电中" else "未充电"}")
                    }
                }
                TriggerSpec.Kind.BATTERY -> {
                    val level = batteryPercent(context)
                    if (level < 0) return Verdict(false, "读不到电量")
                    val target = condition.value.toIntOrNull() ?: return Verdict(false, "电量条件格式错误")
                    val ok = when (condition.op) {
                        ">=" -> level >= target
                        "<=" -> level <= target
                        ">" -> level > target
                        "<" -> level < target
                        else -> level == target
                    }
                    if (!ok) return Verdict(false, "电量 $level% 不满足 ${condition.op}$target%")
                }
                TriggerSpec.Kind.SCREEN -> {
                    val hit = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TriggerEvaluator") { VisionHub.screenContains(condition.value) }.getOrDefault(false)
                    if (!hit) return Verdict(false, "画面里没有「${condition.value}」")
                }
                // 2.1.1 P1-18：事件型/定时型条件在定时或手动路径下没有匹配上下文时一律判 false
                TriggerSpec.Kind.APP -> {
                    if (currentApp.isBlank() || currentApp != condition.value) {
                        return Verdict(false, "当前前台应用（${currentApp.ifBlank { "未知" }}）不是 ${condition.value}")
                    }
                }
                TriggerSpec.Kind.NOTIFY -> {
                    if (currentNotification.isBlank() || !currentNotification.contains(condition.value)) {
                        return Verdict(false, "当前通知内容不包含「${condition.value}」")
                    }
                }
                TriggerSpec.Kind.TIME -> {
                    val target = TriggerSpec.normalizeTime(condition.value)
                        ?: return Verdict(false, "定时条件格式非法：${condition.value}")
                    val parts = target.split(':')
                    val targetMinutes = parts[0].toInt() * 60 + parts[1].toInt()
                    if (minutes != targetMinutes) {
                        return Verdict(false, "当前 %02d:%02d 不是目标 %s".format(minutes / 60, minutes % 60, target))
                    }
                }
            }
        }
        return Verdict(true, conditions.joinToString("、") { it.describe() })
    }

    fun batteryPercent(context: Context): Int {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TriggerEvaluator") {
            val manager = context.getSystemService(BatteryManager::class.java)
            val value = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (value in 0..100) return value
        }
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TriggerEvaluator") {
            val intent = context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            ) ?: return@runCatching -1
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) level * 100 / scale else -1
        }.getOrDefault(-1)
    }

    private fun isCharging(context: Context): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TriggerEvaluator") {
        val manager = context.getSystemService(BatteryManager::class.java)
        manager?.isCharging == true
    }.getOrDefault(false)
}
