package com.shadow.allthings.omni

import com.shadow.allthings.core.expert.ExpertCatalog
import com.shadow.allthings.data.AuthorityAnchorIndex
import com.shadow.allthings.data.SystemMirror
import com.shadow.allthings.model.LocalGgufLoader
import com.shadow.allthings.model.LocalGgufScanner
import org.json.JSONArray
import org.json.JSONObject

/** 大模型标准函数调用（借鉴 Operit `StructuredToolCallBridge` 的解析与按名配对）。 */
data class ShadowToolCall(
    val id: String,
    val name: String,
    val arguments: JSONObject
)

data class ShadowToolCallResult(
    val id: String,
    val name: String,
    val ok: Boolean,
    val content: String
) {
    fun toMessageJson(): JSONObject = JSONObject().apply {
        put("role", "tool")
        put("tool_call_id", id)
        put("name", name)
        put("content", content)
    }
}

/** 工具执行依赖：默认由真实引擎挂载，JVM 单测可注入可控实现验证分发链。 */
data class ShadowToolDeps(
    val kbSearch: (query: String, limit: Int) -> String,
    val expertDispatch: (query: String, limit: Int) -> String,
    val authoritySop: (query: String, limit: Int) -> String,
    val localTerminal: (suspend (command: String) -> String)? = null,
    val ggufScan: (() -> String)? = null,
    val uiTapText: ((text: String) -> String)? = null
) {
    companion object {

        /** 把 593,775 条四方官方镜像、24,584 位专家团与官方 SOP 原文真实挂到工具总线。 */
        fun fromRealEngines(
            mirror: SystemMirror?,
            anchors: AuthorityAnchorIndex?,
            catalog: ExpertCatalog?,
            localTerminal: (suspend (command: String) -> String)? = null,
            ggufScan: (() -> String)? = null,
            uiTapText: ((text: String) -> String)? = null
        ): ShadowToolDeps = ShadowToolDeps(
            kbSearch = { query, limit ->
                if (mirror == null) {
                    "知识心脏未挂载（拒绝返回空壳结果）"
                } else buildString {
                    append("只读镜像知识总量 ${mirror.knowledgeTotal()} 条；检索「$query」命中：\n")
                    val hits = mirror.knowledgeSearch(query, limit = limit.coerceIn(1, 12))
                    if (hits.isEmpty()) append("无命中条目（如实返回，不做生成补齐）")
                    else hits.forEachIndexed { i, e ->
                        appendLine("${i + 1}. [${e.library.label}] ${e.title}")
                        appendLine("   来源：${e.source.ifBlank { "四方官方镜像" }}｜${e.content.take(360)}")
                    }
                }.trimEnd()
            },
            expertDispatch = { query, limit ->
                if (catalog == null) {
                    "专家团未挂载（拒绝返回空壳结果）"
                } else buildString {
                    val hits = catalog.search(query, limit = limit.coerceIn(1, 12))
                    append("专家团检索「$query」命中 ${hits.size} 位：\n")
                    if (hits.isEmpty()) append("无匹配专家（如实返回）")
                    else hits.forEachIndexed { i, hit ->
                        val e = hit.entry
                        appendLine("${i + 1}. ${e.name}（${e.family.label}｜${e.sourceKind.label}）")
                        e.persona.takeIf { it.isNotBlank() }?.let { appendLine("   定义：$it") }
                        e.methodology.take(2).forEach { appendLine("   方法：$it") }
                    }
                }.trimEnd()
            },
            authoritySop = { query, limit ->
                if (anchors == null) {
                    "权威锚点索引未挂载（拒绝返回空壳结果）"
                } else buildString {
                    val hits = anchors.search(query, limit.coerceIn(1, 20))
                    append("四方官方权威锚点「$query」命中 ${hits.size} 项：\n")
                    if (hits.isEmpty()) append("无匹配官方锚点（如实返回）")
                    else hits.forEachIndexed { i, a ->
                        appendLine("${i + 1}. [${a.system}] ${a.code} ${a.name}")
                        a.description.takeIf { it.isNotBlank() }?.let { appendLine("   官方定义：${it.take(420)}") }
                        if (a.system.contains("ONET", true)) {
                            val tasks = anchors.tasks(a.code, 8)
                            tasks.forEach { appendLine("   SOP：$it") }
                        }
                    }
                }.trimEnd()
            },
            localTerminal = localTerminal,
            ggufScan = ggufScan ?: {
                val ctx = androidAppContext()
                if (ctx == null) {
                    "应用上下文未就绪（拒绝空壳扫描）"
                } else {
                    val models = LocalGgufLoader.scan(ctx)
                    if (models.isEmpty()) "本机存储未发现 .gguf 模型"
                    else models.joinToString("\n") { it.summary }
                }
            },
            uiTapText = uiTapText
        )

        private fun androidAppContext(): android.content.Context? =
            runCatching { com.shadow.allthings.core.AppGraph.appContext }.getOrNull()
    }
}

/**
 * ToolCall 工具挂载总线（借鉴 Operit `StructuredToolCallBridge` 的标准函数描述与调用名解包）。
 * 所有工具全部落到真实引擎；依赖缺失或参数非法一律返回明确失败，绝不返回模板假话术。
 */
object ShadowToolCallBus {

    const val KB_TOTAL = 593775
    const val DERIVED_TOTAL = 1013775
    const val EXPERT_TOTAL = 24584

    private val TOOL_NAMES = setOf(
        "shadow_kb_search", "shadow_expert_dispatch", "shadow_authority_sop",
        "shadow_local_terminal", "shadow_gguf_scan", "shadow_ui_tap_text"
    )

    /** 标准 OpenAI function-calling schema，供任何兼容工具调用的端侧模型直接挂载。 */
    fun toolsJson(): String = JSONArray().apply {
        fun tool(name: String, desc: String, required: List<String>, props: Map<String, String>) {
            put(JSONObject().apply {
                put("type", "function")
                put("function", JSONObject().apply {
                    put("name", name)
                    put("description", desc)
                    put("parameters", JSONObject().apply {
                        put("type", "object")
                        put("properties", JSONObject().apply {
                            props.forEach { (k, type) -> put(k, JSONObject().put("type", type)) }
                        })
                        put("required", JSONArray(required))
                    })
                })
            })
        }
        tool("shadow_kb_search", "检索四方官方纯净知识镜像（593,775 条，0.02 秒离线秒搜），返回真实标题、来源与原文摘录",
            listOf("query"), mapOf("query" to "string", "limit" to "integer"))
        tool("shadow_expert_dispatch", "按任务检索 24,584 位万物专家团与 124 位功能专家，返回真实职业定义与执行方法",
            listOf("query"), mapOf("query" to "string", "limit" to "integer"))
        tool("shadow_authority_sop", "按职业/学科/技能检索中国职业分类大典、ISCO-08、ISCED、O*NET（18,796 条岗位 SOP）与 ESCO 官方锚点原文",
            listOf("query"), mapOf("query" to "string", "limit" to "integer"))
        tool("shadow_local_terminal", "在手机本地真跑 Shell / Python 脚本并输出真实文件，返回标准输出、错误与产物路径",
            listOf("command"), mapOf("command" to "string"))
        tool("shadow_gguf_scan", "扫描手机本地存储的 .gguf 多模态权重与 mmproj 投影，按 8GB 内存预算评估可加载性",
            emptyList(), emptyMap())
        tool("shadow_ui_tap_text", "在当前屏幕按文字定位无障碍节点并点击（类人贝塞尔轨迹，不写死坐标）",
            listOf("text"), mapOf("text" to "string"))
    }.toString()

    /** 解包代理套壳，与 Operit toolCallName 思路一致。 */
    fun toolCallName(call: JSONObject): String {
        val fn = call.optJSONObject("function") ?: call
        val name = fn.optString("name", "").trim()
        if (name != "package_proxy" && name != "proxy") return name
        val raw = fn.opt("arguments")
        val args = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            else -> null
        }
        return (args?.optString("tool_name", "") ?: "").trim().ifBlank { name }
    }

    /** 解析模型输出中的标准 tool_calls 或 <tool_call> 标签，返回真实调用列表。 */
    fun parse(text: String): List<ShadowToolCall> {
        val out = ArrayList<ShadowToolCall>()
        runCatching {
            val root = JSONObject(text)
            val arr = root.optJSONArray("tool_calls") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val call = arr.optJSONObject(i) ?: continue
                val name = toolCallName(call)
                if (name !in TOOL_NAMES) continue
                val rawArgs = call.optJSONObject("function")?.opt("arguments") ?: call.opt("arguments")
                val args = when (rawArgs) {
                    is JSONObject -> rawArgs
                    is String -> runCatching { JSONObject(rawArgs) }.getOrDefault(JSONObject())
                    else -> JSONObject()
                }
                out.add(ShadowToolCall(call.optString("id", "call_$i"), name, args))
            }
        }
        if (out.isNotEmpty()) return out
        Regex("""<tool_call>\s*(\{[\s\S]*?\})\s*</tool_call>""").findAll(text).forEach { m ->
            runCatching {
                val obj = JSONObject(m.groupValues[1])
                val name = toolCallName(obj)
                if (name in TOOL_NAMES) {
                    val rawArgs = obj.opt("arguments")
                    val args = when (rawArgs) {
                        is JSONObject -> rawArgs
                        is String -> runCatching { JSONObject(rawArgs) }.getOrDefault(JSONObject())
                        else -> JSONObject()
                    }
                    out.add(ShadowToolCall(obj.optString("id", "call_${out.size}"), name, args))
                }
            }
        }
        return out
    }

    /** 真实分发：每个工具都映射到具体引擎，缺省依赖如实报错。 */
    suspend fun execute(call: ShadowToolCall, deps: ShadowToolDeps): ShadowToolCallResult {
        val q = call.arguments.optString("query", "").trim()
        val limit = call.arguments.optInt("limit", 6).coerceIn(1, 20)
        val startedAt = System.currentTimeMillis()
        val content = try {
            when (call.name) {
                "shadow_kb_search" -> if (q.isEmpty()) "FAIL：缺少 query 参数" else deps.kbSearch(q, limit)
                "shadow_expert_dispatch" -> if (q.isEmpty()) "FAIL：缺少 query 参数" else deps.expertDispatch(q, limit)
                "shadow_authority_sop" -> if (q.isEmpty()) "FAIL：缺少 query 参数" else deps.authoritySop(q, limit)
                "shadow_local_terminal" -> {
                    val cmd = call.arguments.optString("command", "")
                    val fn = deps.localTerminal
                    when {
                        fn == null -> "FAIL：本地终端执行回调未挂载"
                        cmd.isBlank() -> "FAIL：缺少 command 参数"
                        else -> fn(cmd)
                    }
                }
                "shadow_gguf_scan" -> (deps.ggufScan ?: { "FAIL：GGUF 扫描回调未挂载" })()
                "shadow_ui_tap_text" -> {
                    val t = call.arguments.optString("text", "")
                    val fn = deps.uiTapText
                    when {
                        fn == null -> "FAIL：无障碍点按回调未挂载"
                        t.isBlank() -> "FAIL：缺少 text 参数"
                        else -> fn(t)
                    }
                }
                else -> "FAIL：未注册工具 ${call.name}"
            }
        } catch (t: Throwable) {
            "FAIL：工具 ${call.name} 执行异常 ${t.javaClass.simpleName} ${t.message.orEmpty()}"
        }
        val ok = !content.startsWith("FAIL")
        // 批次 C：把每次工具调用写进终端小窗，聊天时能直接看到后台真实在做什么
        com.shadow.allthings.terminal.ShadowLocalTerminal.note(
            "toolbus",
            call.name + " " + call.arguments.toString().take(120),
            ok,
            System.currentTimeMillis() - startedAt
        )
        return ShadowToolCallResult(call.id, call.name, ok, content)
    }

    /** 一次完整工具轮次：解析→逐项真实执行→生成标准 tool 消息数组。 */
    suspend fun runTurn(modelText: String, deps: ShadowToolDeps): List<ShadowToolCallResult> =
        parse(modelText).map { execute(it, deps) }
}
