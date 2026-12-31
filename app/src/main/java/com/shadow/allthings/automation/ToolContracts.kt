package com.shadow.allthings.automation

/**
 * 工具参数契约：对标 PalmClaw `ToolArgumentsValidator` + `ToolRegistry.execute`。
 *
 * 端侧 1B 模型输出的 JSON 参数会有毛刺（缺字段、类型错、超长、越界枚举），
 * 以前直接丢给引擎，得到的是"❌ 执行异常"这种无法自愈的失败。
 * 现在执行前先做确定性校验，失败时返回结构化 recovery_hint，让智能体能自己改参数重试。
 * 纯 Kotlin，无 Android 依赖，可 JVM 单测。
 */
object ToolContracts {

    enum class ParamKind { STRING, INT, LONG, BOOL, ENUM }

    data class Param(
        val name: String,
        val kind: ParamKind,
        val required: Boolean = true,
        val values: Set<String> = emptySet(),
        val maxLen: Int = 4096,
        val min: Long = Long.MIN_VALUE,
        val max: Long = Long.MAX_VALUE
    )

    data class Spec(
        val tool: String,
        val params: List<Param> = emptyList(),
        val timeoutMs: Long = 8_000L
    )

    sealed class Check {
        object Pass : Check()
        data class Fail(val code: String, val param: String, val hint: String) : Check() {
            /** 结构化恢复提示：可直接拼进下一轮提示，不需要人读日志。 */
            fun recovery(): String = "[$code] 参数 $param 不合法；$hint"
        }
    }

    /** 按声明式契约校验参数；无契约的工具直接放行（保持 89 项工具全开放）。 */
    fun validate(spec: Spec, args: Map<String, String>): Check {
        if (spec.params.isEmpty()) return Check.Pass
        for (p in spec.params) {
            val raw = args[p.name]
            if (raw == null || raw.isBlank()) {
                if (p.required) return Check.Fail("MISSING_PARAM", p.name, "必须提供 ${p.name}（${p.kind}）")
                continue
            }
            if (raw.length > p.maxLen) {
                return Check.Fail("TOO_LONG", p.name, "${p.name} 最长 ${p.maxLen} 字符，当前 ${raw.length}")
            }
            when (p.kind) {
                ParamKind.STRING -> Unit
                ParamKind.INT, ParamKind.LONG -> {
                    val v = raw.toLongOrNull() ?: return Check.Fail(
                        "TYPE_MISMATCH", p.name, "${p.name} 需要整数，收到「${raw.take(40)}」"
                    )
                    if (v < p.min || v > p.max) return Check.Fail(
                        "OUT_OF_RANGE", p.name, "${p.name} 需在 ${p.min}..${p.max} 之间，收到 $v"
                    )
                }
                ParamKind.BOOL -> if (raw.lowercase() !in setOf("true", "false", "1", "0", "是", "否")) {
                    return Check.Fail("TYPE_MISMATCH", p.name, "${p.name} 需要布尔值")
                }
                ParamKind.ENUM -> if (p.values.isNotEmpty() && raw !in p.values) {
                    return Check.Fail("UNKNOWN_ENUM", p.name, "${p.name} 只能取 ${p.values.joinToString("/")}")
                }
            }
        }
        return Check.Pass
    }

    /** 内置契约：只给参数形态明确的动作加，避免误伤自由文本工具。 */
    private val specs: Map<String, Spec> = listOf(
        Spec("tap-point", listOf(Param("x", ParamKind.INT, min = 0, max = 10_000),
            Param("y", ParamKind.INT, min = 0, max = 10_000))),
        Spec("wait", listOf(Param("ms", ParamKind.LONG, min = 0, max = 60_000))),
        Spec("swipe", listOf(Param("dx", ParamKind.INT, min = -10_000, max = 10_000),
            Param("dy", ParamKind.INT, min = -10_000, max = 10_000))),
        Spec("scroll", listOf(Param("direction", ParamKind.ENUM, values = setOf("up", "down", "left", "right"))))
    ).associateBy { it.tool }

    fun specOf(tool: String): Spec? = specs[tool]

    /** 从自由文本参数中抽出 `k=v,k=v` 或 `k:v` 形式的键值；抽不到则返回空，交给原执行器。 */
    fun parseArgs(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = HashMap<String, String>()
        raw.split(',', '，', ';', '；').forEach { seg ->
            val s = seg.trim()
            val i = s.indexOfFirst { it == '=' || it == ':' }
            if (i > 0) out[s.substring(0, i).trim()] = s.substring(i + 1).trim()
        }
        return out
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (specs.isEmpty()) issues += "缺少工具参数契约"
        specs.values.forEach {
            if (it.timeoutMs <= 0) issues += "${it.tool} 超时预算异常"
            if (validate(it, emptyMap()) is Check.Pass && it.params.any { p -> p.required }) {
                issues += "${it.tool} 必填参数未生效"
            }
        }
        return issues
    }
}
