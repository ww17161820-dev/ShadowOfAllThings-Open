package com.shadow.allthings.core

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Android 16 AppFunctions 系统级能力协商桥接（对标 Eta AppFunctionsTool）。
 *
 * API 36+ 探测系统 `cmd app_function` 通道是否可用；低版本或无 Root 时
 * 自动降级到我方 CapabilityRegistry 等价抽象，不破坏纯单机零云端硬规格。
 */
data class AppFunctionsStatus(
    val apiLevel: Int,
    val nativeAvailable: Boolean,
    val fallbackActive: Boolean,
    val detail: String
)

object AppFunctionsBridge {

    private var last: AppFunctionsStatus =
        AppFunctionsStatus(Build.VERSION.SDK_INT, false, true, "尚未探测，使用 CapabilityRegistry 等价能力")

    fun status(): AppFunctionsStatus = last

    fun probe(context: Context? = null): AppFunctionsStatus {
        val api = Build.VERSION.SDK_INT
        val native = if (api >= 36) {
            runCatching {
                val p = Runtime.getRuntime().exec(arrayOf("cmd", "app_function", "list"))
                val code = p.waitFor()
                code == 0
            }.getOrDefault(false)
        } else false
        val fallback = !native
        val detail = when {
            native -> "Android 16 AppFunctions 原生通道可用（API $api）"
            api >= 36 -> "Android 16 原生通道需系统授权，已降级 CapabilityRegistry 等价能力"
            else -> "API $api < 36，已启用 CapabilityRegistry 33 项等价能力协商"
        }
        last = AppFunctionsStatus(api, native, fallback, detail)
        return last
    }

    fun describe(): String = status().detail

    fun capabilityCount(): Int = CapabilityRegistry.all.size

    fun syncToDisk(filesDir: File): String {
        val s = status()
        runCatching {
            File(filesDir, "app_functions_bridge.txt").writeText(
                "api=${s.apiLevel}\nnative=${s.nativeAvailable}\nfallback=${s.fallbackActive}\n${s.detail}\n",
                Charsets.UTF_8
            )
        }
        return s.detail
    }
}
