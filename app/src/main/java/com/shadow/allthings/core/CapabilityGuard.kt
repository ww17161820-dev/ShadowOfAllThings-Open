package com.shadow.allthings.core

import android.content.Context

/**
 * 能力总闸：33 张能力卡的实时开关。
 * 每个模块执行入口都必须先过这里，关闭时真正休眠拦截，而不是只改 UI 颜色。
 */
object CapabilityGuard {

    const val PREFS = "shadow_settings"

    @Volatile
    var appContext: Context? = null

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    fun on(id: String, defaultOn: Boolean = true): Boolean {
        val ctx = appContext ?: AppGraph.appContextOrNull() ?: return defaultOn
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityGuard") {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean("capability_$id", defaultOn)
        }.getOrDefault(defaultOn)
    }

    fun set(id: String, on: Boolean) {
        val ctx = appContext ?: AppGraph.appContextOrNull() ?: return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityGuard") {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("capability_$id", on).apply()
        }
    }

    /** 测试用：临时覆盖开关。传 null 清除覆盖。 */
    fun override(id: String, value: Boolean?) {
        if (value == null) overrides.remove(id) else overrides[id] = value
    }

    private val overrides = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun isOn(id: String, defaultOn: Boolean = true): Boolean =
        overrides[id] ?: on(id, defaultOn)
}
