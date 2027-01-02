package com.shadow.allthings.script

/**
 * QuickJS 原生桥（quickjs-ng 0.10.1，随包编译 arm64-v8a）。
 *
 * 与 Rhino 的分工：沙箱里 JS 优先走 QuickJS（ES2023 子集、启动快、内存可控），
 * 原生库没装载成功时自动回退 Rhino，保证「脚本永远能跑」这条底线不破。
 */
object QuickJsBridge {

    data class Outcome(
        val available: Boolean,
        val ok: Boolean,
        val output: String,
        val error: String,
        val elapsedMs: Long
    )

    private val loaded: Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("QuickJsBridge") { System.loadLibrary("shadowquickjs") }.isSuccess

    val available: Boolean get() = loaded

    private external fun nativeEval(code: String, timeoutMs: Int, memoryKb: Int): Array<String>?

    /** 带宿主回调的求值：脚本里 __shadowNative 同步回调到 [ScriptApiHost.nativeDispatch]。 */
    private external fun nativeEvalHost(code: String, timeoutMs: Int, memoryKb: Int): Array<String>?

    private external fun nativeVersion(): String

    fun version(): String = if (!loaded) "未装载" else com.shadow.allthings.diagnostics.ErrorCenter.runCatching("QuickJsBridge") { nativeVersion() }.getOrDefault("未知")

    /** 内置可信 CAS 专用：单独放宽步数/超时/内存，不与不可信用户脚本共用限制。 */
    fun runTrusted(code: String, timeoutMs: Long = 20_000, memoryKb: Int = 96 * 1024): Outcome {
        if (!loaded) return Outcome(false, false, "", "QuickJS 原生库未装载", 0)
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("QuickJsBridge") {
            nativeEval(code, timeoutMs.toInt().coerceIn(100, 30_000), memoryKb.coerceIn(1024, 256 * 1024))
        }.getOrNull() ?: return Outcome(true, false, "", "原生调用失败", 0)
        return Outcome(
            available = true,
            ok = result.getOrNull(0) == "1",
            output = result.getOrNull(1).orEmpty(),
            error = result.getOrNull(2).orEmpty(),
            elapsedMs = result.getOrNull(3)?.toLongOrNull() ?: 0L
        )
    }

    fun run(code: String, timeoutMs: Long = 2500, memoryKb: Int = 32 * 1024): Outcome {
        if (!loaded) return Outcome(false, false, "", "QuickJS 原生库未装载", 0)
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("QuickJsBridge") {
            nativeEval(
                code,
                timeoutMs.toInt().coerceIn(50, 10_000),
                memoryKb.coerceIn(1024, 128 * 1024)
            )
        }.getOrNull() ?: return Outcome(true, false, "", "原生调用失败", 0)
        return Outcome(
            available = true,
            ok = result.getOrNull(0) == "1",
            output = result.getOrNull(1).orEmpty(),
            error = result.getOrNull(2).orEmpty(),
            elapsedMs = result.getOrNull(3)?.toLongOrNull() ?: 0L
        )
    }

    /**
     * 带脚本 API 宿主的求值：宿主回调绑定到当前线程，执行完自动解绑。
     * 原生库未装载时返回 available=false，由调用方回退 [JsRuntime.runHosted]。
     */
    fun runHosted(
        code: String,
        timeoutMs: Long = 2500,
        memoryKb: Int = 32 * 1024,
        host: (String, String) -> String
    ): Outcome {
        if (!loaded) return Outcome(false, false, "", "QuickJS 原生库未装载", 0)
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("QuickJsBridge") {
            ScriptApiHost.withHost(host) {
                nativeEvalHost(
                    code,
                    timeoutMs.toInt().coerceIn(50, 10_000),
                    memoryKb.coerceIn(1024, 128 * 1024)
                )
            }
        }.getOrNull() ?: return Outcome(true, false, "", "原生调用失败", 0)
        return Outcome(
            available = true,
            ok = result.getOrNull(0) == "1",
            output = result.getOrNull(1).orEmpty(),
            error = result.getOrNull(2).orEmpty(),
            elapsedMs = result.getOrNull(3)?.toLongOrNull() ?: 0L
        )
    }
}
