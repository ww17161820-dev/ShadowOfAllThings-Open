package com.shadow.allthings.automation

/**
 * 工具参数契约：对标 PalmClaw `ToolArgumentsValidator` + `ToolRegistry.execute`。
 *
 * 端侧 1B 模型输出的 JSON 参数会有毛刺（缺字段、类型错、超长、越界枚举），
 * 以前直接丢给引擎，得到的是"❌ 执行异常"这种无法自愈的失败。
 * 现在执行前先做确定性校验，失败时返回结构化 recovery_hint，让智能体能自己改参数重试。
 *
 * 5.6.2 全覆盖：除 k=v 形态外，补上 89 项工具真正使用的位置参数形态
 *（`x,y` / `540 1500 540 600 300` / `host:port|unitId|start|count`），
 * 契约清单与 [ToolRegistry] 的 hint 声明联动自检，避免"声明了契约但实际参数被跳过"。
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
        /** k=v / k:v 命名参数契约。 */
        val params: List<Param> = emptyList(),
        /** 位置参数契约：按 [separator] 切分后逐位校验，多余段忽略以免误伤自由文本。 */
        val positional: List<Param> = emptyList(),
        /** 位置参数切分字符集合。 */
        val separator: String = ", ",
        val timeoutMs: Long = 8_000L
    )

    sealed class Check {
        object Pass : Check()
        data class Fail(val code: String, val param: String, val hint: String) : Check() {
            /** 结构化恢复提示：可直接拼进下一轮提示，不需要人读日志。 */
            fun recovery(): String = "[$code] 参数 $param 不合法；$hint"
        }
    }

    /** 按声明式契约校验命名参数；无契约的工具直接放行（保持 89 项工具全开放）。 */
    fun validate(spec: Spec, args: Map<String, String>): Check {
        if (spec.params.isEmpty()) return Check.Pass
        for (p in spec.params) {
            val raw = args[p.name]
            if (raw == null || raw.isBlank()) {
                if (p.required) return Check.Fail("MISSING_PARAM", p.name, "必须提供 ${p.name}（${p.kind}）")
                continue
            }
            val check = checkParam(p, raw)
            if (check is Check.Fail) return check
        }
        return Check.Pass
    }

    /** 位置参数校验：只验声明过的位，多余段一律忽略（自由文本/中文不会因空格被拒）。 */
    fun validatePositional(spec: Spec, raw: String): Check {
        val shape = spec.positional
        if (shape.isEmpty()) return Check.Pass
        val parts = if (spec.separator.isEmpty()) listOf(raw.trim())
        else raw.split(*spec.separator.toCharArray()).map { it.trim() }.filter { it.isNotEmpty() }
        val required = shape.count { it.required }
        if (parts.size < required) {
            val missing = shape.getOrNull(parts.size)?.name ?: shape.last().name
            return Check.Fail("MISSING_PARAM", missing,
                "需要 $required 个位置参数（${shape.joinToString("/") { it.name }}），当前 ${parts.size} 个")
        }
        val maxTotal = shape.maxOf { it.maxLen } * shape.size.coerceAtLeast(2)
        if (raw.length > maxTotal) {
            return Check.Fail("TOO_LONG", shape.first().name, "参数总长 ${raw.length} 超过 $maxTotal")
        }
        shape.forEachIndexed { i, p ->
            val v = parts.getOrNull(i) ?: return@forEachIndexed
            val check = checkParam(p, v)
            if (check is Check.Fail) return check
        }
        return Check.Pass
    }

    /** 执行入口统一调用：自动识别命名参数形态与位置参数形态。 */
    fun validateRaw(spec: Spec, raw: String): Check {
        if (raw.isBlank()) return Check.Pass
        val kv = parseArgs(raw)
        val named = spec.params.map { it.name }.toSet()
        if (kv.isNotEmpty() && named.isNotEmpty() && kv.keys.any { it in named }) {
            return validate(spec, kv)
        }
        return validatePositional(spec, raw)
    }

    private fun checkParam(p: Param, raw: String): Check {
        if (raw.length > p.maxLen) {
            return Check.Fail("TOO_LONG", p.name, "${p.name} 最长 ${p.maxLen} 字符，当前 ${raw.length}")
        }
        return when (p.kind) {
            ParamKind.STRING -> Check.Pass
            ParamKind.INT, ParamKind.LONG -> {
                val v = raw.toLongOrNull() ?: return Check.Fail(
                    "TYPE_MISMATCH", p.name, "${p.name} 需要整数，收到「${raw.take(40)}」"
                )
                if (v < p.min || v > p.max) return Check.Fail(
                    "OUT_OF_RANGE", p.name, "${p.name} 需在 ${p.min}..${p.max} 之间，收到 $v"
                )
                Check.Pass
            }
            ParamKind.BOOL -> if (raw.lowercase() !in setOf("true", "false", "1", "0", "是", "否")) {
                Check.Fail("TYPE_MISMATCH", p.name, "${p.name} 需要布尔值")
            } else Check.Pass
            ParamKind.ENUM -> if (p.values.isNotEmpty() && raw !in p.values) {
                Check.Fail("UNKNOWN_ENUM", p.name, "${p.name} 只能取 ${p.values.joinToString("/")}")
            } else Check.Pass
        }
    }

    private fun i(name: String, min: Long = 0, max: Long = 100_000) =
        Param(name, ParamKind.INT, min = min, max = max)
    private fun s(name: String, maxLen: Int = 2048, required: Boolean = true) =
        Param(name, ParamKind.STRING, required = required, maxLen = maxLen)

    /**
     * 内置契约：覆盖 [ToolRegistry] 中所有带结构化参数提示的 spec，以及自带数值/枚举默认参数的 spec。
     * 纯自由文本与 Python/QuickJS 脚本不设形态契约，只由安全内核约束。
     */
    private val specs: Map<String, Spec> = listOf(
        // ---------- 命名参数契约（k=v / k:v）----------
        Spec("tap-point", listOf(i("x", 0, 10_000), i("y", 0, 10_000)),
            listOf(i("x", 0, 10_000), i("y", 0, 10_000)), ", "),
        Spec("wait", listOf(Param("ms", ParamKind.LONG, min = 0, max = 60_000)),
            listOf(Param("ms", ParamKind.LONG, min = 0, max = 60_000)), ", "),
        Spec("swipe", listOf(i("dx", -10_000, 10_000), i("dy", -10_000, 10_000)),
            listOf(i("x1", 0, 10_000), i("y1", 0, 10_000), i("x2", 0, 10_000),
                i("y2", 0, 10_000), i("duration", 0, 60_000)), " "),
        Spec("scroll", listOf(Param("direction", ParamKind.ENUM,
            values = setOf("up", "down", "left", "right"))),
            listOf(Param("direction", ParamKind.ENUM,
                values = setOf("up", "down", "left", "right"))), ", "),
        // ---------- 操控 / 视觉 / 破限 ----------
        Spec("tap", positional = listOf(i("x", 0, 10_000), i("y", 0, 10_000)), separator = " "),
        Spec("key", positional = listOf(i("keycode", 0, 1000)), separator = " "),
        Spec("getprop", positional = listOf(s("property", 256))),
        Spec("shell", positional = listOf(s("command", 4096))),
        Spec("input", positional = listOf(s("text", 2048))),
        Spec("open-app", positional = listOf(s("target", 256))),
        Spec("tap-text", positional = listOf(s("label", 512))),
        Spec("tap-desc", positional = listOf(s("desc", 512))),
        Spec("tap-template", positional = listOf(s("template", 256))),
        Spec("contains", positional = listOf(s("keyword", 512))),
        Spec("expect", positional = listOf(s("word", 512))),
        Spec("force-stop", positional = listOf(s("package", 256))),
        // ---------- 七大知识库 ----------
        Spec("dex-search", positional = listOf(s("query", 1024))),
        Spec("kb-search", positional = listOf(s("keyword", 1024))),
        Spec("forge", positional = listOf(s("skill", 512))),
        // ---------- 硬件：BLE / USB / HID / 红外 ----------
        Spec("ble-connect", positional = listOf(s("mac", 64))),
        Spec("ble-read", positional = listOf(s("serviceUuid", 128), s("charUuid", 128))),
        Spec("ble-write", positional = listOf(s("service", 128), s("char", 128),
            s("payload", 1024), s("expect", 1024, required = false)), separator = ",|"),
        Spec("bt-hid-text", positional = listOf(s("text", 2048))),
        Spec("bt-hid-mouse", positional = listOf(i("dx", -10_000, 10_000),
            i("dy", -10_000, 10_000), i("buttons", 0, 7)), separator = ","),
        Spec("ir-send", positional = listOf(s("brand", 64), s("category", 64)), separator = ","),
        Spec("usb-open", positional = listOf(s("deviceId", 128))),
        Spec("usb-write", positional = listOf(s("payload", 1024), s("expect", 1024)), separator = "|"),
        // ---------- 硬件：MQTT / Modbus / 串口 HID ----------
        Spec("mqtt-connect", positional = listOf(s("address", 256), s("user", 128),
            s("password", 128, required = false)), separator = "|"),
        Spec("mqtt-publish", positional = listOf(s("topic", 256), s("payload", 4096)), separator = "|"),
        Spec("mqtt-subscribe", positional = listOf(s("topic", 256)), separator = "|"),
        Spec("modbus-read", positional = listOf(s("hostPort", 256), i("unitId", 0, 255),
            i("start", 0, 65_535), i("count", 1, 125)), separator = "|"),
        Spec("modbus-write", positional = listOf(s("hostPort", 256), i("unitId", 0, 255),
            i("addr", 0, 65_535), i("value", 0, 65_535)), separator = "|"),
        Spec("serial-ch9329", positional = listOf(s("hostPort", 256), s("text", 2048),
            s("expect", 2048, required = false)), separator = "|"),
        Spec("serial-esp32", positional = listOf(s("hostPort", 256), s("text", 2048),
            s("expect", 2048, required = false)), separator = "|")
    ).associateBy { it.tool }

    fun specOf(tool: String): Spec? = specs[tool]
    fun coveredSpecs(): Set<String> = specs.keys.toSet()
    fun structuredSpecs(): Set<String> =
        ToolRegistry.tools.filter { it.hint.isNotEmpty() }.map { it.spec }.toSet()

    /** 从自由文本参数中抽出 `k=v,k=v` 或 `k:v` 形式的键值；抽不到则返回空，交给位置参数校验。 */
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
        // 与 89 项真实工具注册表联动：所有带参数提示的 spec 必须有契约
        val missing = structuredSpecs() - specs.keys
        if (missing.isNotEmpty()) issues += "结构化参数工具缺少契约：${missing.sorted().joinToString()}"
        // 所有自带默认参数的工具都必须能通过自己的契约，杜绝契约误伤
        ToolRegistry.tools.filter { it.arg.isNotBlank() }.forEach { t ->
            val spec = specs[t.spec] ?: return@forEach
            val c = validateRaw(spec, t.arg)
            if (c is Check.Fail) issues += "${t.name} 自带参数被契约误伤：${c.code} ${c.param}"
        }
        return issues
    }
}
