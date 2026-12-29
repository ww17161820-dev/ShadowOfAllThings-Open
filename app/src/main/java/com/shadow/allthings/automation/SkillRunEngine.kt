package com.shadow.allthings.automation

import android.content.Context
import com.shadow.allthings.script.JsRuntime
import com.shadow.allthings.script.PythonRuntime

/**
 * 技能卡多引擎执行器：把 [MobileCommandTranspiler.plan] 给出的计划真的跑起来。
 *
 * 四个引擎全部在手机上本地执行，不需要电脑、不需要填端口：
 *  · 本地 Linux 沙箱：ls/grep/sed/awk/jq/tar… 在 `filesDir/virtual_linux_sandbox` 内真实读写；
 *  · Python：内置 Chaquopy 受限沙箱真跑；
 *  · QuickJS：内置 QuickJS 引擎真跑；
 *  · HTTP：白名单只读 HTTPS 接口真实请求。
 *
 * 任何引擎失败都如实返回原因；绝不把「资料」当成「跑通」。
 */
object SkillRunEngine {

    data class Result(
        val ok: Boolean,
        val engine: SkillEngine,
        val output: String,
        val elapsedMs: Long = 0L
    ) {
        fun render(): String = buildString {
            append(if (ok) "✅ 真实执行成功" else "❌ 执行未通过")
            append(" · ").append(engine.label)
            if (elapsedMs > 0) append(" · ").append(elapsedMs).append("ms")
            append("\n").append(output.take(1200))
        }
    }

    /** 纯同步执行本地沙箱计划（不依赖 Android Context，便于纯 JVM 自检）。 */
    fun runShell(script: String, sandbox: VirtualLinuxSandbox): Result {
        val started = System.currentTimeMillis()
        val outcome = sandbox.run(script)
        return Result(
            ok = outcome.ok && outcome.output.isNotBlank(),
            engine = SkillEngine.SHELL,
            output = outcome.output,
            elapsedMs = System.currentTimeMillis() - started
        )
    }

    fun runHttp(call: HttpCallSpec): Result {
        val outcome = TranspiledHttpRunner.run(call)
        return Result(outcome.ok, SkillEngine.HTTP, outcome.detail, outcome.elapsedMs)
    }

    /** 按计划执行一张技能卡；[sandbox] 为空时本地沙箱不可用会如实说明。 */
    suspend fun run(
        context: Context,
        body: String,
        sandbox: VirtualLinuxSandbox
    ): Result {
        return when (val plan = MobileCommandTranspiler.plan(body)) {
            is SkillRunPlan.Http -> runHttp(plan.call)
            is SkillRunPlan.Shell -> runShell(plan.script, sandbox)
            is SkillRunPlan.Python -> {
                val outcome = PythonRuntime.run(context, plan.code)
                Result(
                    outcome.ok,
                    SkillEngine.PYTHON,
                    if (outcome.ok) outcome.output.ifBlank { "（脚本执行完成，无输出）" } else outcome.error,
                    outcome.elapsedMs
                )
            }
            is SkillRunPlan.Js -> {
                val outcome = JsRuntime.run(plan.code)
                Result(
                    outcome.ok,
                    SkillEngine.JAVASCRIPT,
                    if (outcome.ok) outcome.output.ifBlank { "（脚本执行完成，无输出）" } else outcome.error,
                    outcome.elapsedMs
                )
            }
            is SkillRunPlan.Material -> Result(false, SkillEngine.MATERIAL, plan.reason)
        }
    }

    /**
     * 从检索结果里挑第一张能真实跑通的卡执行。
     * 先按计划优先级尝试；全部失败时返回最后一条真实失败原因，绝不假装成功。
     */
    suspend fun runFirst(
        context: Context,
        items: List<Pair<String, String>>,
        sandbox: VirtualLinuxSandbox
    ): Pair<String, Result> {
        if (items.isEmpty()) {
            return "无候选技能卡" to Result(false, SkillEngine.MATERIAL, "检索结果为空", 0)
        }
        var last: Pair<String, Result>? = null
        items.forEach { (name, body) ->
            val result = run(context, body, sandbox)
            if (result.ok) return name to result
            last = name to result
        }
        return last ?: ("无候选技能卡" to Result(false, SkillEngine.MATERIAL, "没有可执行内容", 0))
    }
}
