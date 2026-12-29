package com.shadow.allthings.swarm

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

enum class ResourceLevel { FULL, DEGRADED, CRITICAL }

data class ResourceSnapshot(
    val batteryPercent: Int,
    val charging: Boolean,
    val thermalStatus: Int,
    val availableMemMb: Long
)

data class ResourcePolicy(
    val level: ResourceLevel,
    val maxParallel: Int,
    val allowAutomation: Boolean,
    val note: String
)

/**
 * 资源守卫：实时感知电量/温度/内存，资源紧张自动降路，
 * 保护 8GB 手机不发烫、不杀穿后台。
 */
class ResourceGuard(private val context: Context) {

    fun snapshot(): ResourceSnapshot {
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val percent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
        val sticky = context.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.currentThermalStatus ?: 0
        } else 0
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return ResourceSnapshot(
            batteryPercent = percent.coerceIn(0, 100),
            charging = charging,
            thermalStatus = thermal,
            availableMemMb = info.availMem / (1024 * 1024)
        )
    }

    fun currentPolicy(): ResourcePolicy = policyOf(snapshot())

    companion object {
        /** 纯函数策略，便于单元测试与跨端复用。 */
        fun policyOf(s: ResourceSnapshot): ResourcePolicy {
            val critical = (!s.charging && s.batteryPercent <= 15) ||
                s.thermalStatus >= 3 ||
                s.availableMemMb < 320
            if (critical) {
                return ResourcePolicy(
                    ResourceLevel.CRITICAL, 1, false,
                    "资源紧张：电量 ${s.batteryPercent}%、温度等级 ${s.thermalStatus}、可用内存 ${s.availableMemMb}MB，" +
                        "已暂停重负载自动化"
                )
            }
            val degraded = (!s.charging && s.batteryPercent <= 30) ||
                s.thermalStatus >= 2 ||
                s.availableMemMb < 700
            if (degraded) {
                return ResourcePolicy(
                    ResourceLevel.DEGRADED, 2, true,
                    "降路运行：电量 ${s.batteryPercent}%、温度等级 ${s.thermalStatus}、可用内存 ${s.availableMemMb}MB"
                )
            }
            return ResourcePolicy(
                ResourceLevel.FULL, 3, true,
                "资源充足：电量 ${s.batteryPercent}%、温度等级 ${s.thermalStatus}、可用内存 ${s.availableMemMb}MB"
            )
        }
    }
}
