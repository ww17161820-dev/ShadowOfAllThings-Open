package com.shadow.allthings.swarm

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.shadow.allthings.vision.VisionHub

/**
 * 8GB 手机内存水位卫士：监听系统可用内存与组件回调的 trim 级别，
 * 分档释放非关键缓存，避免后台挂机 + 前台界面同时吃掉内存后闪退。
 */
object MemorySentinel {

    data class Snapshot(
        val availMb: Long,
        val totalMb: Long,
        val lowMemory: Boolean,
        val critical: Boolean
    )

    /** 可用内存低于该值视为紧张，需要主动释放画面缓存。 */
    const val TIGHT_MB = 420L

    /** 可用内存低于该值视为濒危，连推理内存一起放掉。 */
    const val CRITICAL_MB = 220L

    @Volatile
    var lastTrimNote: String = ""
        private set

    fun snapshot(context: Context): Snapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availMb = info.availMem / (1024 * 1024)
        return Snapshot(
            availMb = availMb,
            totalMb = info.totalMem / (1024 * 1024),
            lowMemory = info.lowMemory,
            critical = availMb <= CRITICAL_MB
        )
    }

    /**
     * 按需释放缓存。[aggressive] 为真时连端侧推理内存一起释放。
     * 返回一句可展示的说明，方便诊断包里留痕。
     */
    fun trim(context: Context, aggressive: Boolean = false, reason: String = ""): String {
        VisionHub.reset()
        var note = "已释放画面缓存"
        if (aggressive) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemorySentinel") { java.io.File(context.cacheDir, "pycache").deleteRecursively() }
                .onFailure { Log.w("MemorySentinel", "释放沙箱缓存失败", it) }
            note += "、沙箱缓存"
        }
        val snap = snapshot(context)
        if (snap.critical) note += "；可用内存仅 ${snap.availMb}MB，建议暂停高耗任务"
        if (reason.isNotBlank()) note = "$reason：$note"
        lastTrimNote = note
        return note
    }

    /** 每次进入前台/定时巡检调用：水位过低就自动降压。 */
    fun guard(context: Context): String? {
        val snap = snapshot(context)
        return when {
            snap.critical || snap.lowMemory -> trim(context, aggressive = true, reason = "内存濒危")
            snap.availMb <= TIGHT_MB -> trim(context, aggressive = false, reason = "内存紧张")
            else -> null
        }
    }
}
