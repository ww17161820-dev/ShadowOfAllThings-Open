package com.shadow.allthings.script

import android.content.Context

/**
 * 脚本沙箱总入口：静态闸门 → 运行时隔离 → 结果归档。
 */
class ScriptSandbox(private val context: Context) {

    @Volatile
    private var attached: com.shadow.allthings.core.ShadowRuntime? = null

    /**
     * 绑定运行时宿主：脚本里调用 click/swipe/text/launch/http/file 时，
     * 经 [ScriptApiRouter] 路由到真实引擎（无障碍 / 网络 / 沙箱文件）。
     */
    fun attach(runtime: com.shadow.allthings.core.ShadowRuntime) {
        attached = runtime
    }

    data class Result(
        val ok: Boolean,
        val runtime: String,
        val output: String,
        val error: String,
        val elapsedMs: Long,
        val blocked: Boolean = false
    ) {
        fun display(): String = when {
            blocked -> "⛔ $error"
            !ok -> "❌ ${error.ifBlank { "执行失败" }}\n$output".trim()
            else -> output.ifBlank { "（脚本执行完成，无输出）" }
        }
    }

    suspend fun run(code: String, runtime: String = "python", timeoutMs: Long = 2500): Result {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("script_sandbox")) {
            return Result(false, runtime, "", "脚本沙箱能力卡已关闭（CapabilityGuard: script_sandbox）", 0, blocked = true)
        }
        val effective = adaptLegacyBootstrap(code, runtime)
        val verdict = ScriptGuard.inspect(effective, runtime)
        if (!verdict.allowed) {
            return Result(false, runtime, "", verdict.reason, 0, blocked = true)
        }
        return if (runtime.lowercase().startsWith("py")) {
            val outcome = PythonRuntime.run(context, effective, timeoutMs)
            Result(outcome.ok, "python", outcome.output, outcome.error, outcome.elapsedMs)
        } else {
            val host = attached
            if (host != null && ScriptApiRouter.looksLikeApiScript(code)) {
                runJsWithApi(code, timeoutMs, host)
            } else {
                // JS 优先走 QuickJS（原生、ES2023 子集）；原生库不可用时静默回退 Rhino
                val quick = QuickJsBridge.run(code, timeoutMs)
                if (quick.available) {
                    Result(quick.ok, "quickjs", quick.output, quick.error, quick.elapsedMs)
                } else {
                    val outcome = JsRuntime.run(code, timeoutMs)
                    Result(outcome.ok, "js", outcome.output, outcome.error, outcome.elapsedMs)
                }
            }
        }
    }

    /**
     * 脚本 API 路径：先过静态闸门再做一次 API 预检，注入薄包装后带宿主回调执行。
     * 每个脚本一份独立调用预算（防死循环刷动作）；QuickJS 不可用时同口径回退 Rhino。
     */
    private fun runJsWithApi(code: String, timeoutMs: Long, host: com.shadow.allthings.core.ShadowRuntime): Result {
        val wrapped = ScriptApiRouter.prelude() + "\n" + code
        val session = host.scriptApiSession()
        val quick = QuickJsBridge.runHosted(wrapped, timeoutMs, host = session)
        if (quick.available) {
            return Result(quick.ok, "quickjs", quick.output, quick.error, quick.elapsedMs)
        }
        val outcome = JsRuntime.runHosted(wrapped, timeoutMs, session)
        return Result(outcome.ok, "js", outcome.output, outcome.error, outcome.elapsedMs)
    }

    /**
     * 兼容内置镜像里旧版职业卡/技能卡的 `__main__` 引导段：
     * 受限沙箱不提供 sys 模块、`__name__` 为 `__shadow__`，直接执行会误报越权或静默不跑；
     * 仅改写这段引导，不放宽任何能力边界。
     */
    private fun adaptLegacyBootstrap(code: String, runtime: String): String {
        if (!runtime.lowercase().startsWith("py")) return code
        val guard = Regex("if\\s+__name__\\s*==\\s*(['\"])__main__\\1\\s*:")
        if (!guard.containsMatchIn(code)) return code
        return code
            .replace("import json, sys, time", "import json, time")
            .replace("import json,sys,time", "import json,time")
            .replace(Regex("(?m)^\\s*import\\s+sys\\s*$"), "")
            .replace(", sys,", ",")
            .replace("sys.exit(run())", "run()")
            .replace("sys.exit(main())", "main()")
            .let { guard.replace(it, "if True:") }
    }
}
