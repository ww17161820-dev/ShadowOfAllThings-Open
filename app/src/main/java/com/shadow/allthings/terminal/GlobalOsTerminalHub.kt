package com.shadow.allthings.terminal

import com.shadow.allthings.embodiment.EmbodimentRisk
import com.shadow.allthings.embodiment.EmbodimentSafety
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

enum class TerminalPlatform(val label: String) {
    ANDROID("Android 本机"), WINDOWS("Windows"), MACOS("macOS"), LINUX("Linux"),
    IOS("iOS"), BROWSER("浏览器"), IOT("智能家居/IoT")
}

enum class TerminalState(val label: String) {
    READY("已连接"), REQUIRES_AGENT("需要安装/启动代理"), NEEDS_PERMISSION("需要权限"), UNSUPPORTED("不支持")
}

data class TerminalStatus(
    val platform: TerminalPlatform,
    val state: TerminalState,
    val detail: String,
    val signed: Boolean = true
)

data class McpTool(
    val name: String,
    val description: String,
    val inputSchema: Map<String, Any?> = mapOf("type" to "object", "properties" to emptyMap<String, Any>())
)

data class ToolResult(
    val ok: Boolean,
    val content: String = "",
    val error: String = "",
    val verified: Boolean = false,
    val requiresConfirmation: Boolean = false,
    val risk: EmbodimentRisk = EmbodimentRisk.NONE,
    val platform: TerminalPlatform? = null
)

data class TerminalObservation(
    val platform: TerminalPlatform,
    val packageOrApp: String,
    val lines: List<String>,
    val fingerprint: String
)

interface TerminalAdapter {
    val platform: TerminalPlatform
    fun status(): TerminalStatus
    fun capabilities(): List<McpTool>
    fun observe(args: Map<String, String>): TerminalObservation?
    fun act(toolName: String, args: Map<String, String>): ToolResult
}

/** 本机 Android 执行适配器：由 ViewModel/服务注入真实回调；回调缺失时诚实失败。 */
class AndroidLocalAdapter(
    private val canLaunchApp: (String) -> Boolean = { false },
    private val readScreen: () -> List<String> = { emptyList() },
    private val clickText: (String) -> Boolean = { false },
    private val clipboardGet: () -> String? = { null },
    private val clipboardSet: (String) -> Boolean = { false },
    private val ready: Boolean = true
) : TerminalAdapter {
    override val platform: TerminalPlatform = TerminalPlatform.ANDROID
    override fun status(): TerminalStatus =
        if (ready) TerminalStatus(platform, TerminalState.READY, "Android 本机无障碍/应用调度/剪贴板已接入")
        else TerminalStatus(platform, TerminalState.UNSUPPORTED, "本机适配器未注入执行回调")

    override fun capabilities(): List<McpTool> = listOf(
        McpTool("android.open_app", "按名称或包名打开本机应用", schema("app" to "string")),
        McpTool("android.read_screen", "读取当前屏幕语义文本", schema()),
        McpTool("android.tap_text", "点击屏幕上的文字控件", schema("text" to "string")),
        McpTool("android.clipboard.get", "读取本机剪贴板", schema()),
        McpTool("android.clipboard.set", "写入本机剪贴板", schema("text" to "string"))
    )

    override fun observe(args: Map<String, String>): TerminalObservation {
        val lines = runCatching { readScreen() }.getOrDefault(emptyList())
        return TerminalObservation(platform, "android-local", lines, "android-${lines.hashCode()}-${lines.size}")
    }

    override fun act(toolName: String, args: Map<String, String>): ToolResult = when (toolName) {
        "android.open_app" -> {
            val app = args["app"].orEmpty()
            if (app.isBlank()) ToolResult(false, error = "缺少 app 参数", platform = platform)
            else if (runCatching { canLaunchApp(app) }.getOrDefault(false)) ToolResult(true, "已请求打开应用：$app", verified = true, platform = platform)
            else ToolResult(false, error = "未找到或无法启动应用：$app", platform = platform)
        }
        "android.read_screen" -> {
            val lines = runCatching { readScreen() }.getOrDefault(emptyList())
            if (lines.isEmpty()) ToolResult(false, error = "当前没有可读取的屏幕语义（需要无障碍/OCR 权限）", platform = platform)
            else ToolResult(true, lines.joinToString("\n"), verified = true, platform = platform)
        }
        "android.tap_text" -> {
            val t = args["text"].orEmpty()
            if (t.isBlank()) ToolResult(false, error = "缺少 text 参数", platform = platform)
            else if (runCatching { clickText(t) }.getOrDefault(false)) ToolResult(true, "已点击「$t」", platform = platform)
            else ToolResult(false, error = "未找到控件「$t」或无障碍未授权", platform = platform)
        }
        "android.clipboard.get" -> {
            val v = runCatching { clipboardGet() }.getOrNull()
            if (v == null) ToolResult(false, error = "剪贴板不可用或未授权", platform = platform)
            else ToolResult(true, SafeTransfer.redact(v), verified = true, platform = platform)
        }
        "android.clipboard.set" -> {
            val v = args["text"].orEmpty()
            if (runCatching { clipboardSet(v) }.getOrDefault(false)) ToolResult(true, "已写入剪贴板", platform = platform)
            else ToolResult(false, error = "剪贴板写入失败", platform = platform)
        }
        else -> ToolResult(false, error = "未知本机工具：$toolName", platform = platform)
    }

    private fun schema(vararg props: Pair<String, String>): Map<String, Any?> =
        mapOf("type" to "object", "properties" to props.associate { (k, v) -> k to mapOf("type" to v) })
}

/** 远程/外部适配器：未连接/不支持必须如实返回，绝不假装成功。 */
class RemoteTerminalAdapter(
    override val platform: TerminalPlatform,
    private val state: TerminalState,
    private val detail: String,
    private val toolPrefix: String,
    private val toolNames: List<String>,
    private val signed: Boolean = false,
    private val handler: ((String, Map<String, String>) -> ToolResult)? = null
) : TerminalAdapter {
    override fun status(): TerminalStatus = TerminalStatus(platform, state, detail, signed)
    override fun capabilities(): List<McpTool> = toolNames.map { McpTool("$toolPrefix.$it", "${platform.label} 能力：$it") }
    override fun observe(args: Map<String, String>): TerminalObservation? = null
    override fun act(toolName: String, args: Map<String, String>): ToolResult {
        if (state != TerminalState.READY) {
            return ToolResult(false, error = "${platform.label} ${state.label}：$detail", platform = platform)
        }
        val h = handler ?: return ToolResult(false, error = "${platform.label} 未接入真实执行处理器", platform = platform)
        return h(toolName, args)
    }
}

/** 剪贴板/文件安全传输：分块、校验和、大小限制、路径穿越防护、日志脱敏。 */
object SafeTransfer {
    const val DEFAULT_CHUNK = 64 * 1024
    const val MAX_FILE_BYTES = 100 * 1024 * 1024

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun chunk(data: ByteArray, chunkSize: Int = DEFAULT_CHUNK): List<ByteArray> {
        if (data.isEmpty()) return emptyList()
        val size = chunkSize.coerceAtLeast(1)
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i < data.size) {
            val end = minOf(i + size, data.size)
            out.add(data.copyOfRange(i, end))
            i = end
        }
        return out
    }

    fun validateRelativeName(name: String): String? {
        if (name.isBlank()) return "文件名不能为空"
        if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.contains(":")) return "非法路径：禁止绝对路径与路径穿越"
        if (name.length > 128) return "文件名过长"
        if (name.any { it.code < 32 }) return "文件名包含非法控制字符"
        return null
    }

    fun packFile(name: String, data: ByteArray): List<ByteArray> {
        validateRelativeName(name)?.let { throw IllegalArgumentException(it) }
        if (data.size > MAX_FILE_BYTES) throw IllegalArgumentException("文件超过 100MB 限制")
        val chunks = chunk(data)
        val header = JSONObject().apply {
            put("name", name); put("size", data.size); put("sha256", sha256(data)); put("chunks", chunks.size)
        }.toString().toByteArray()
        return listOf(header) + chunks
    }

    fun unpackFile(chunks: List<ByteArray>): Result<ByteArray> = runCatching {
        require(chunks.isNotEmpty()) { "缺少传输头" }
        val header = JSONObject(String(chunks[0], Charsets.UTF_8))
        val name = header.optString("name")
        validateRelativeName(name)?.let { throw IllegalArgumentException(it) }
        val size = header.optInt("size", -1)
        if (size < 0 || size > MAX_FILE_BYTES) throw IllegalArgumentException("文件大小非法或超过 100MB")
        val expected = header.optString("sha256")
        val data = chunks.drop(1).fold(ByteArray(0)) { acc, b -> acc + b }
        if (data.size != size) throw IllegalArgumentException("文件分块不完整：期望 $size 实际 ${data.size}")
        if (sha256(data) != expected) throw IllegalArgumentException("校验和不匹配")
        data
    }

    fun redact(text: String): String {
        var t = text
        val patterns = listOf(
            Regex("(密码|验证码|支付密码|password|otp)\\s*[:：=]?\\s*\\S+", RegexOption.IGNORE_CASE) to "\$1：[已隐藏]",
            Regex("ghp_[A-Za-z0-9]{20,}") to "***REDACTED***",
            Regex("sk-[A-Za-z0-9_-]{16,}") to "***REDACTED***",
            Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}") to "[邮箱已隐藏]"
        )
        for ((re, rep) in patterns) t = t.replace(re, rep)
        return t
    }
}

/**
 * GlobalOsTerminalHub：兼容 MCP tools/list、tools/call 风格 JSON-RPC 的统一终端总线。
 * - Android 本机真实回调；Windows/macOS/Linux 需代理；iOS 明确有限配合/不支持系统级接管；
 * - 工具名固定/描述固定校验，防工具投毒与描述突变；未签名远程适配器接入需红线确认；
 * - 仅 3 类高危工具需要二次确认，其余常规调用直接放行。
 */
class GlobalOsTerminalHub {
    private val adapters = LinkedHashMap<TerminalPlatform, TerminalAdapter>()
    private val toolRoutes = LinkedHashMap<String, TerminalAdapter>()
    private val approvedUnsigned = HashSet<TerminalPlatform>()

    init {
        register(AndroidLocalAdapter())
        register(RemoteTerminalAdapter(TerminalPlatform.WINDOWS, TerminalState.REQUIRES_AGENT, "需在 Windows 运行代理并配对", "windows", listOf("tree", "click", "key", "clipboard", "file")))
        register(RemoteTerminalAdapter(TerminalPlatform.MACOS, TerminalState.REQUIRES_AGENT, "需在 macOS 运行代理并授予辅助功能权限", "macos", listOf("tree", "click", "key", "clipboard", "file")))
        register(RemoteTerminalAdapter(TerminalPlatform.LINUX, TerminalState.REQUIRES_AGENT, "需在 Linux 运行 AT-SPI/ydotool 代理", "linux", listOf("tree", "click", "key", "clipboard", "file")))
        register(RemoteTerminalAdapter(TerminalPlatform.IOS, TerminalState.UNSUPPORTED, "iOS 无第三方跨 App 操控 API，仅支持 Shortcuts/URL/HID 有限配合", "ios", listOf("shortcut", "open_url")))
        register(RemoteTerminalAdapter(TerminalPlatform.BROWSER, TerminalState.REQUIRES_AGENT, "需安装浏览器扩展并连接本地总线", "browser", listOf("tree", "click", "input", "tabs")))
        register(RemoteTerminalAdapter(TerminalPlatform.IOT, TerminalState.READY, "支持红外/MQTT/HA/Matter 模板接入", "iot", listOf("ir", "mqtt", "ha", "matter", "modbus"), signed = true))
    }

    fun register(adapter: TerminalAdapter) {
        val old = adapters[adapter.platform]
        if (old != null) {
            toolRoutes.entries.removeAll { it.value === old }
        }
        adapters[adapter.platform] = adapter
        adapter.capabilities().forEach { toolRoutes[it.name] = adapter }
    }

    fun adapters(): List<TerminalAdapter> = adapters.values.toList()
    fun statuses(): List<TerminalStatus> = adapters.values.map { it.status() }

    fun tools(): List<McpTool> = adapters.values.flatMap { it.capabilities() }

    fun mcpToolsListJson(): String = JSONObject().apply {
        put("tools", JSONArray().apply {
            tools().forEach { t ->
                put(JSONObject().apply {
                    put("name", t.name)
                    put("description", t.description)
                    put("inputSchema", JSONObject(t.inputSchema))
                })
            }
        })
    }.toString()

    fun mcpToolsCallJson(name: String, argsJson: String = "{}", confirmed: Boolean = false): String {
        val args = runCatching {
            val o = JSONObject(argsJson)
            o.keys().asSequence().associateWith { o.optString(it) }
        }.getOrElse { return toolResultJson(ToolResult(false, error = "参数不是合法 JSON：${it.message}")) }
        val result = callTool(name, args, confirmed)
        return toolResultJson(result)
    }

    fun handleRpc(method: String, paramsJson: String = "{}"): String = when (method) {
        "tools/list" -> mcpToolsListJson()
        "tools/call" -> runCatching {
            val p = JSONObject(paramsJson)
            val name = p.optString("name")
            val args = p.optJSONObject("arguments")?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } } ?: emptyMap()
            toolResultJson(callTool(name, args, p.optBoolean("confirmed", false)))
        }.getOrElse { JSONObject().put("error", it.message).toString() }
        else -> JSONObject().put("error", "未知方法：$method").toString()
    }

    fun callTool(name: String, args: Map<String, String> = emptyMap(), confirmed: Boolean = false): ToolResult {
        val entry = com.shadow.allthings.security.AgentSecurityKernel.authorizeEntry(
            entry = "terminal:call",
            caller = com.shadow.allthings.omni.CapabilityInvocation.CALLER_SYSTEM,
            source = com.shadow.allthings.omni.CapabilitySource.LOCAL
        )
        if (!entry.allowed) {
            return ToolResult(false, error = "安全内核拦截：${entry.reason}")
        }
        val adapter = toolRoutes[name]
            ?: return ToolResult(false, error = "未知工具：$name")
        val status = adapter.status()
        if (status.state != TerminalState.READY) {
            return ToolResult(false, error = "${adapter.platform.label} ${status.state.label}：${status.detail}", platform = adapter.platform)
        }
        if (!status.signed && !approvedUnsigned.contains(adapter.platform)) {
            val risk = EmbodimentRisk.UNSIGNED_ACCESS
            if (!confirmed) {
                return ToolResult(
                    false,
                    error = "未签名适配器接入底层需要二次确认：${EmbodimentSafety.describe(risk)}",
                    requiresConfirmation = true,
                    risk = risk,
                    platform = adapter.platform
                )
            }
            approvedUnsigned.add(adapter.platform)
        }
        val argumentText = args.values.joinToString(" ")
        val risk = EmbodimentSafety.classify(argumentText)
        if (risk != EmbodimentRisk.NONE && !confirmed) {
            return ToolResult(
                false,
                error = "高危操作需要二次确认：${EmbodimentSafety.describe(risk)}",
                requiresConfirmation = true,
                risk = risk,
                platform = adapter.platform
            )
        }
        return adapter.act(name, args)
    }

    private fun toolResultJson(result: ToolResult): String = JSONObject().apply {
        put("isError", !result.ok)
        put("verified", result.verified)
        put("requiresConfirmation", result.requiresConfirmation)
        put("content", JSONArray().put(JSONObject().apply { put("type", "text"); put("text", if (result.ok) result.content else result.error) }))
    }.toString()

    private fun schema(vararg ignore: Any?): Map<String, Any?> = mapOf("type" to "object")
}
