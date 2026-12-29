package com.shadow.allthings.a2a

import android.util.Log
import com.shadow.allthings.diagnostics.ErrorCenter
import com.shadow.allthings.security.LocalApprovalBroker
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel

/**
 * A2A（Agent2Agent）接口层：默认仅监听本机回环 127.0.0.1，
 * 对外暴露 Agent Card，并用 JSON-RPC 2.0 接任务：兼容 v0.2 `tasks/send|get|cancel`、
 * v0.3 `message/send` 与 v1.0 `SendMessage/GetTask/CancelTask` 入口。
 * 强制非空 Token 鉴权（X-Shadow-Token / Authorization: Bearer；已禁用 ?token= URL 明文传参）。
 * 外部调用高危动作必须回本机由用户指纹/密码确认，远程 confirm=true 无效。
 */
class A2aServer(
    private val handler: suspend (String, Boolean) -> String,
    private val token: String = ""
) {
    /** 兼容旧调用/测试：无本机高危审批上下文时 approved=false。 */
    constructor(handler: suspend (String) -> String, token: String = "") : this({ text, _ -> handler(text) }, token)


    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var port: Int = 0
        private set

    private var server: ServerSocket? = null
    private var thread: Thread? = null
    /** 多线程处理：每个连接一个协程，慢任务不再阻塞其他 Agent 请求。 */
    private var scope: kotlinx.coroutines.CoroutineScope? = null

    /** 有状态任务表：支持 tasks/get 进度查询与 tasks/cancel 取消。 */
    private data class TaskRecord(
        val id: String,
        val state: String,
        val progress: Int,
        val text: String,
        val result: String,
        val createdAt: Long,
        val updatedAt: Long
    )

    private val tasks = java.util.concurrent.ConcurrentHashMap<String, TaskRecord>()

    fun taskCount(): Int = tasks.size

    fun clearTasksForTest() {
        tasks.clear()
    }

    fun start(preferredPort: Int = 8787): String {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("cross_device")) {
            return "跨设备互联能力卡已关闭（CapabilityGuard: cross_device）"
        }
        if (token.isBlank()) {
            return "A2A 启动失败：必须配置非空设备令牌，已拒绝无鉴权监听"
        }
        if (running) return "A2A 已在 http://127.0.0.1:$port"
        val socket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), preferredPort), 8)
            }
        }.recoverCatching {
            // 端口被占就退到 0（系统分配），仍只绑回环地址
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), 0), 8)
            }
        }.getOrNull() ?: return "A2A 启动失败：端口不可用"

        server = socket
        port = socket.localPort
        running = true
        val job = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
        )
        scope = job
        thread = Thread({
            while (running) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                job.launch {
                    try {
                        serve(client)
                    } catch (t: Throwable) {
                        Log.w(TAG, "A2A 请求处理失败", t)
                    } finally {
                        runCatching { client.close() }
                    }
                }
            }
        }, "shadow-a2a").apply { isDaemon = true; start() }
        return "A2A 已就绪：http://$LOOPBACK:$port（已强制 Token 鉴权，仅本机回环）\nAgent Card：/.well-known/agent.json（v1.0 兼容：/.well-known/agent-card.json）"
    }

    fun stop() {
        running = false
        runCatching { scope?.cancel() }
        scope = null
        runCatching { server?.close() }
        runCatching { thread?.interrupt() }
        server = null
        thread = null
        port = 0
    }

    // ------------------------------------------------------------ HTTP

    private suspend fun serve(client: Socket) {
        client.soTimeout = 8000
        val input = BufferedInputStream(client.getInputStream())
        val requestLine = readLine(input) ?: return
        // 2.0.4 P2：请求行长度上限，超长直接 414，杜绝缓冲区打满
        if (requestLine.length > MAX_LINE) {
            respond(client.getOutputStream(), 414, """{"error":"request line too long"}""")
            return
        }
        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0].uppercase()
        val fullPath = parts[1]
        val path = fullPath.substringBefore('?')

        var contentLength = 0
        var headerToken = ""
        var authHeader = ""
        var headerCount = 0
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            // Header 数量上限：超过即拒，防止 Header 洪水耗尽内存
            if (++headerCount > MAX_HEADERS) {
                respond(client.getOutputStream(), 431, """{"error":"too many headers"}""")
                return
            }
            val lower = line.lowercase()
            if (lower.startsWith("content-length:")) {
                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
            } else if (lower.startsWith("x-shadow-token:")) {
                headerToken = line.substringAfter(':').trim()
            } else if (lower.startsWith("authorization:")) {
                authHeader = line.substringAfter(':').trim()
            }
        }
        if (!authorized(headerToken, authHeader)) {
            respond(client.getOutputStream(), 401, """{"error":"unauthorized"}""")
            return
        }
        val body = if (contentLength in 1..1_000_000) {
            val buf = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(buf, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            String(buf, 0, read, Charsets.UTF_8)
        } else ""

        when {
            method == "GET" && path in setOf(
                "/.well-known/agent.json",
                "/.well-known/agent-card.json",
                "/agent-card.json"
            ) -> respond(client.getOutputStream(), 200, agentCard())

            method == "GET" && (path == "/healthz" || path == "/") ->
                respond(client.getOutputStream(), 200, """{"ok":true,"agent":"shadow-of-all-things"}""")

            method == "POST" -> respond(client.getOutputStream(), 200, handleRpc(body))

            else -> respond(client.getOutputStream(), 404, """{"error":"not found"}""")
        }
    }

    private fun authorized(headerToken: String, authHeader: String): Boolean {
        if (token.isBlank()) return false
        val bearer = authHeader.removePrefix("Bearer ").removePrefix("bearer ").trim()
        // 只接受请求头令牌：URL ?token= 已禁用（避免日志/历史记录泄露）
        val candidates = listOf(headerToken, bearer).filter { it.isNotBlank() }
        if (candidates.isEmpty()) return false
        return candidates.any { constantTimeEquals(it, token) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        a.indices.forEach { i -> diff = diff or (a[i].code xor b[i].code) }
        return diff == 0
    }

    private suspend fun handleRpc(body: String): String {
        val req = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("A2aServer") { JSONObject(body) }.getOrNull()
            ?: return errorReply(JSONObject.NULL, -32700, "请求不是合法 JSON")
        val id = req.opt("id") ?: JSONObject.NULL
        // 同时兼容 v0.2（tasks/send|get|cancel）、v0.3（message/send）与 v1.0（SendMessage/GetTask/CancelTask）
        val rpcMethod = when (req.optString("method")) {
            "SendMessage", "message/send", "tasks/send" -> "tasks/send"
            "GetTask", "tasks/status", "tasks/get" -> "tasks/get"
            "CancelTask", "tasks/cancel" -> "tasks/cancel"
            else -> req.optString("method")
        }
        val params = req.optJSONObject("params") ?: JSONObject()
        return when (rpcMethod) {
            "tasks/send" -> {
                val text = extractText(params)
                if (text.isBlank()) return errorReply(id, -32602, "params.message.parts 里没有文本")
                // 入口边界：A2A 已通过 Token 鉴权，再由安全内核校验来源与身份并留下回执
                val entry = com.shadow.allthings.security.AgentSecurityKernel.authorizeEntry(
                    entry = "a2a:task",
                    caller = com.shadow.allthings.omni.CapabilityInvocation.CALLER_A2A,
                    source = com.shadow.allthings.omni.CapabilitySource.A2A
                )
                if (!entry.allowed) {
                    return errorReply(id, -32003, "安全内核拦截：${entry.reason}")
                }
                // 高危统一门禁：外部远程调用必须回本机指纹/密码确认，禁止远程 confirm=true 绕过
                val decision = com.shadow.allthings.runtime.ExecutionGateway.decide(
                    com.shadow.allthings.runtime.ExecutionGateway.Request(
                        com.shadow.allthings.runtime.ExecutionGateway.Source.A2A,
                        "a2a.tasks/send",
                        text,
                        remoteConfirmed = params.optBoolean("confirm", false)
                    )
                )
                val risk = decision.risk
                var approved = false
                if (risk != null) {
                    approved = LocalApprovalBroker.request("A2A", risk, text)
                    if (!approved) {
                        return errorReply(
                            id, -32001,
                            "本机未确认：${risk.label}（远程 confirm=true 无效，必须在本机完成指纹/密码验证）"
                        )
                    }
                }
                val requestedId = params.optString("id").ifBlank { "task-" + UUID.randomUUID() }
                // 2.0.4 P2：禁止用外部传入的 id 覆盖已有任务
                val taskId = if (tasks.containsKey(requestedId)) "task-" + UUID.randomUUID() else requestedId
                val now = System.currentTimeMillis()
                val async = params.optBoolean("async", false) || params.optBoolean("background", false)
                if (async) {
                    tasks[taskId] = TaskRecord(taskId, "working", 0, text, "", now, now)
                    // 多线程：每个异步任务独立协程，不占用监听线程
                    scope?.launch {
                        val answer = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("A2aServer") {
                            handler(text, approved)
                        }.getOrElse { "处理失败：${it.message}" }
                        tasks.compute(taskId) { _, cur ->
                            // 已被取消的任务不再回写完成态
                            if (cur == null || cur.state == "canceled") cur
                            else cur.copy(state = "completed", progress = 100, result = answer.take(6000), updatedAt = System.currentTimeMillis())
                        }
                    }
                    return taskReply(id, taskId, "working", 0, "")
                }
                val answer = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("A2aServer") {
                    handler(text, approved)
                }.getOrElse { "处理失败：${it.message}" }
                tasks[taskId] = TaskRecord(taskId, "completed", 100, text, answer.take(6000), now, System.currentTimeMillis())
                taskReply(id, taskId, "completed", 100, answer.take(6000))
            }
            "tasks/get" -> {
                val taskId = params.optString("id").ifBlank { params.optString("taskId") }
                val record = tasks[taskId]
                    ?: return errorReply(id, -32001, "任务不存在：$taskId")
                taskReply(id, record.id, record.state, record.progress, record.result)
            }
            "tasks/cancel" -> {
                val taskId = params.optString("id").ifBlank { params.optString("taskId") }
                val record = tasks[taskId]
                    ?: return errorReply(id, -32001, "任务不存在：$taskId")
                if (record.state == "completed" || record.state == "failed") {
                    return errorReply(id, -32002, "任务已结束（${record.state}），无法取消")
                }
                val updated = record.copy(state = "canceled", updatedAt = System.currentTimeMillis())
                tasks[taskId] = updated
                taskReply(id, taskId, "canceled", updated.progress, updated.result)
            }

            else -> errorReply(id, -32601, "不支持的方法：$rpcMethod")
        }
    }

    private fun taskReply(id: Any?, taskId: String, state: String, progress: Int, answer: String): String =
        JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", JSONObject().apply {
                put("id", taskId)
                put("status", JSONObject().put("state", state))
                put("progress", progress)
                if (answer.isNotBlank()) {
                    put("artifacts", JSONArray().put(JSONObject().apply {
                        put("parts", JSONArray().put(JSONObject().apply {
                            put("type", "text")
                            put("text", answer)
                        }))
                    }))
                }
            })
        }.toString()

    private fun extractText(params: JSONObject): String {
        val direct = params.optString("text")
        if (direct.isNotBlank()) return direct
        val message = params.optJSONObject("message") ?: return ""
        val parts = message.optJSONArray("parts") ?: return message.optString("text")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            sb.append(part.optString("text"))
        }
        return sb.toString().trim()
    }

    private fun errorReply(id: Any?, code: Int, message: String): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", JSONObject().put("code", code).put("message", message))
    }.toString()

    private fun agentCard(): String = JSONObject().apply {
        put("name", "影子意识 Shadow of All Things")
        put("description", "端侧自律智能体：屏幕视觉、无障碍操作、技能库、脚本沙箱、蜂群 DAG。全程离线，无云端大模型。")
        put("url", "http://127.0.0.1:$port")
        put("version", com.shadow.allthings.omni.ProtocolCompatibility.SERVER_VERSION)
        put("protocolVersion", com.shadow.allthings.omni.ProtocolCompatibility.A2A_PROTOCOL_VERSION)
        put("supportedProtocolVersions", JSONArray().apply {
            com.shadow.allthings.omni.ProtocolCompatibility.A2A_SUPPORTED.forEach { put(it) }
        })
        put("preferredTransport", "JSONRPC")
        put("capabilities", JSONObject().apply {
            put("streaming", false)
            put("pushNotifications", false)
            put("stateTransitionHistory", true)
        })
        put("defaultInputModes", JSONArray().put("text/plain"))
        put("defaultOutputModes", JSONArray().put("text/plain"))
        put("skills", JSONArray().apply {
            put(JSONObject().apply {
                put("id", "knowledge")
                put("name", "七库检索")
                put("description", "在本地七大知识库与两万条对话百科中检索并返回出处")
                put("tags", JSONArray().put("knowledge").put("search"))
            })
            put(JSONObject().apply {
                put("id", "automation")
                put("name", "屏幕操作")
                put("description", "通过无障碍服务点击/输入/滑动，执行前后屏幕指纹校验")
                put("tags", JSONArray().put("automation").put("android"))
            })
            put(JSONObject().apply {
                put("id", "script")
                put("name", "脚本沙箱")
                put("description", "在受限沙箱里执行 Python / JS，超时与步数双上限")
                put("tags", JSONArray().put("code").put("sandbox"))
            })
            put(JSONObject().apply {
                put("id", "swarm")
                put("name", "蜂群 DAG")
                put("description", "把复合目标拆成有向无环图并行执行，支持断点续跑")
                put("tags", JSONArray().put("orchestration"))
            })
        })
    }.toString()

    private fun respond(out: OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"
            401 -> "Unauthorized"
            414 -> "URI Too Long"
            431 -> "Request Header Fields Too Large"
            else -> "Not Found"
        }
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "Connection: close\r\n\r\n"
        runCatching {
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            // 单行硬上限：超长立即返回已读内容，交给上层按 414 处理
            if (sb.length > MAX_LINE + 1) break
        }
        return sb.toString()
    }

    companion object {
        private const val TAG = "A2aServer"
        private const val LOOPBACK = "127.0.0.1"
        private const val MAX_LINE = 8192
        private const val MAX_HEADERS = 64
    }
}
