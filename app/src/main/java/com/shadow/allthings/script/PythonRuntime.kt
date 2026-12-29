package com.shadow.allthings.script

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Chaquopy Python 沙箱外壳。脚本在受限 builtins + 步数/时间双重上限下执行。
 */
object PythonRuntime {

    private val started = AtomicBoolean(false)

    @Volatile
    private var unsafeNote: String? = null

    /**
     * 安装包只带 arm64 原生库、却跑在 x86/x86_64 转译层（例如云端 x86_64 模拟器装 arm64 包）时，
     * 加载 libpython3.so 会触发 SIGILL 直接把整个进程打崩（真机日志：ndk_translation Undefined instruction）。
     * 这里在加载前判定，宁可如实报告不可用，也不让 App 崩溃。
     */
    fun abiExecutionUnsafe(context: Context): Boolean {
        val libDir = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PythonRuntime") {
            java.io.File(context.applicationInfo.nativeLibraryDir).name.lowercase()
        }.getOrDefault("")
        val deviceAbis = android.os.Build.SUPPORTED_ABIS.map { it.lowercase() }
        val packageArm = libDir.contains("arm64") || libDir.contains("armeabi")
        val deviceArm = deviceAbis.any { it.contains("arm64") || it.contains("armeabi") }
        val packageX86 = libDir.contains("x86")
        val deviceX86 = deviceAbis.any { it.contains("x86") }
        return (packageArm && !deviceArm) || (packageX86 && !deviceX86)
    }

    fun unavailableReason(context: Context): String =
        if (abiExecutionUnsafe(context)) {
            "当前是 arm64 安装包运行在 x86 转译环境（原生 Python 会触发 SIGILL），已在加载前拦截"
        } else "Python 运行时未就绪（当前 ABI 不支持）"

    @Synchronized
    fun ensureStarted(context: Context): Boolean {
        if (started.get()) return true
        if (abiExecutionUnsafe(context)) {
            unsafeNote = unavailableReason(context)
            return false
        }
        if (!Python.isStarted()) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PythonRuntime") { Python.start(AndroidPlatform(context.applicationContext)) }
                .onFailure { return false }
        }
        started.set(Python.isStarted())
        return started.get()
    }

    /** 供上层如实展示：本机是否可真实执行 Python 沙箱。 */
    fun availabilityNote(context: Context): String = unsafeNote ?: unavailableReason(context)

    data class Outcome(val ok: Boolean, val output: String, val error: String, val elapsedMs: Long)

    suspend fun run(context: Context, code: String, timeoutMs: Long = 2500): Outcome =
        withContext(com.shadow.allthings.core.HeavyWork.dispatcher) {
            if (!ensureStarted(context)) {
                return@withContext Outcome(false, "", unavailableReason(context), 0)
            }
            val startedAt = System.currentTimeMillis()
            // v5.2：Chaquopy 解释器是进程内单实例且独占 GIL，这里显式互斥串行；
            // 排队超时直接放弃，绝不让 Python 长任务堵住 compute 车道里的 QuickJS / CAS 任务。
            var callError: String? = null
            val lease = com.shadow.allthings.core.RuntimeCore.withChaquopy(timeoutMs + 5_000L) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PythonRuntime") {
                    Python.getInstance()
                        .getModule("shadow_runtime")
                        .callAttr("run", code, timeoutMs.toInt(), 200_000)
                        .toString()
                }.getOrElse {
                    callError = it.message
                    ""
                }
            }
            val elapsed = System.currentTimeMillis() - startedAt
            if (lease.timedOut) {
                return@withContext Outcome(
                    false, "", "Python 解释器正被长任务占用（单实例互斥），本次执行排队超时已放弃", elapsed
                )
            }
            callError?.let {
                return@withContext Outcome(false, "", "Python 调用失败：$it", elapsed)
            }
            val raw = lease.value
                ?: return@withContext Outcome(false, "", "Python 未返回结果", elapsed)
            val json = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PythonRuntime") { JSONObject(raw) }.getOrNull()
                ?: return@withContext Outcome(
                    false, raw.take(1000), "返回格式异常", elapsed
                )
            Outcome(
                ok = json.optBoolean("ok"),
                output = json.optString("output").take(4000),
                error = json.optString("error").take(1500),
                elapsedMs = json.optLong("elapsed_ms", elapsed)
            )
        }
}
