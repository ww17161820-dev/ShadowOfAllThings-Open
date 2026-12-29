package com.shadow.allthings.core

import android.content.Context
import com.shadow.allthings.data.SystemMirror
import com.shadow.allthings.runtime.AuditFlow

/**
 * 覆盖安装升级维护：
 * - 只清理统计/展示缓存（stats_ / cache_ / catalog_ 前缀），绝不清用户聊天、技能、错题、审计与加密库；
 * - 版本变化时丢弃 SystemMirror 进程缓存，强制重新挂载并校验 APK 内的只读镜像；
 * - 记录升级日志，交给【实时执行日志】与诊断包展示。
 */
object UpgradeMaintenance {

    const val PREFS = "shadow_settings"
    const val KEY_VERSION = "last_installed_version_code"
    private val STAT_PREFIXES = listOf("stats_", "cache_", "catalog_", "kb_cache_", "mirror_cache_")

    @Volatile
    var lastNote: String = "未发生版本升级"
        private set

    @Volatile
    var upgraded: Boolean = false
        private set

    data class Result(
        val upgraded: Boolean,
        val fromVersion: Int,
        val toVersion: Int,
        val clearedKeys: Int,
        val mirrorInvalidated: Boolean,
        val note: String
    )

    fun maybeRun(context: Context, currentVersion: Int = com.shadow.allthings.BuildConfig.VERSION_CODE): Result {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getInt(KEY_VERSION, 0)
        if (last == currentVersion) {
            upgraded = false
            lastNote = "版本 $currentVersion 已同步"
            return Result(false, last, currentVersion, 0, false, lastNote)
        }
        var cleared = 0
        val editor = prefs.edit()
        prefs.all.keys.forEach { key ->
            if (STAT_PREFIXES.any { key.startsWith(it) }) {
                editor.remove(key)
                cleared++
            }
        }
        editor.putInt(KEY_VERSION, currentVersion)
        editor.apply()
        val mirrorOk = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UpgradeMaintenance") {
            SystemMirror.invalidateCache()
            // 清掉全量哈希标记，升级后的首次启动强制重新校验一次只读镜像。
            SystemMirror.clearMarker(context)
            // 2.0.4：1.16GB 全量 SHA-256 校验转入后台低优先级线程池，首帧零阻塞
            SystemMirror.scheduleBackgroundVerify(context)
            true
        }.getOrDefault(false)
        val note = if (last == 0) {
            "首次安装 v$currentVersion：已初始化统计并挂载只读镜像"
        } else {
            "检测到覆盖升级 $last → $currentVersion：已清理 $cleared 项统计缓存并强制重挂载只读镜像"
        }
        upgraded = last != 0
        lastNote = note
        AuditFlow.record("upgrade", if (last == 0) "首次安装" else "覆盖升级", note)
        return Result(last != currentVersion, last, currentVersion, cleared, mirrorOk, note)
    }

    /** 仅测试用：重置状态，避免跨用例干扰。 */
    fun resetForTest() {
        upgraded = false
        lastNote = "未发生版本升级"
    }
}
