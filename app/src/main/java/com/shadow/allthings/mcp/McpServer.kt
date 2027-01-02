package com.shadow.allthings.mcp

import android.util.Log
import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.diagnostics.ErrorCenter
import com.shadow.allthings.security.LocalApprovalBroker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MCP 服务节点：把本机 66 项工具箱 + 技能冷启动能力暴露成标准 JSON-RPC 2.0 接口。
 *
 * 实现说明（不吹）：实现 MCP 的 HTTP/JSON-RPC（initialize / tools/list / tools/call / ping）
 * 以及 HTTP/SSE 流式事件推送（GET /mcp/sse：ready + 心跳 + 每次 RPC 结果 message 事件）；
 * 不实现 stdio 与 OAuth（x402 计费墙为可选开关）。
 *
 * 安全：默认关闭；开启时强制非空 Bearer 令牌鉴权；只绑本机回环 127.0.0.1，不暴露到局域网。
 * 外部调用高危动作必须回本机由用户指纹/密码确认，远程传入 confirm=true 无效。
 */
object McpServer {

    private const val TAG = "McpServer"
    private const val MAX_BODY = 256 * 1024
    private const val LOOPBACK = "127.0.0.1"
    private const val MAX_HEADERS = 64
    private const val TOOL_PREFIX = "shadow_tool_"

    private val running = AtomicBoolean(false)
    private var server: ServerSocket? = null
    /** 协程化处理：审批挂起时不再占用固定线程池线程，连接数也不再被 6 线程卡死。 */
    private var scope: CoroutineScope? = null
    private var token: String = ""
    private val sseClients = java.util.concurrent.CopyOnWriteArrayList<Socket>()

    @Volatile var port: Int = 0
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var servedCalls: Int = 0
        private set

    /** x402 计费墙：非空时 tools/call 必须先通过 402 报价与收据校验。 */
    data class Paywall(val price: String, val wallet: String, val resource: String)

    @Volatile
    var paywall: Paywall? = null

    @Volatile
    var paidCalls: Int = 0
        private set

    @Volatile
    var lastSettlement: String = ""
        private set

    private var pendingQuote: X402.Quote? = null

    /** 批次 F3：启动时注入运行时（工具真实执行走注入实例，不再直读静态单例）。 */
    @Volatile
    private var runtime: com.shadow.allthings.core.ShadowRuntime? = null

    val isRunning: Boolean get() = running.get()

    /** 启动服务；[token] 为空或跨设备能力卡关闭时拒绝启动；只监听 127.0.0.1 回环。 */
    @Synchronized
    fun start(port: Int, token: String, runtime: com.shadow.allthings.core.ShadowRuntime? = null): Result<String> {
        if (running.get()) return Result.success("已在 127.0.0.1:${this.port} 运行")
        if (token.isBlank()) return Result.failure(IllegalStateException("必须先设置非空访问令牌"))
        if (!CapabilityGuard.isOn("cross_device")) {
            return Result.failure(IllegalStateException("跨设备互联能力卡已关闭（CapabilityGuard: cross_device）"))
        }
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") {
            this.token = token
            if (runtime != null) this.runtime = runtime
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), port))
            this.port = socket.localPort
            server = socket
            val job = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = job
            running.set(true)
            lastError = null
            Thread({
                while (running.get()) {
                    val client = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") { socket.accept() }.getOrNull() ?: break
                    job.launch { handle(client) }
                }
            }, "mcp-accept").apply { isDaemon = true }.start()
            Log.i(TAG, "MCP 已监听 $LOOPBACK:${this.port}")
            "MCP 已启动：http://$LOOPBACK:${this.port}/mcp（仅本机回环，强制 Bearer 令牌）"
        }.onFailure {
            lastError = it.message
            running.set(false)
            Log.w(TAG, "MCP 启动失败", it)
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        port = 0
        sseClients.forEach { c ->
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") { c.close() }
        }
        sseClients.clear()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") { server?.close() }
        server = null
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") { scope?.cancel() }
        scope = null
        Log.i(TAG, "MCP 已停止")
    }

    // ------------------------------------------------------------ HTTP

    private suspend fun handle(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore('?')

            var contentLength = 0
            var auth = ""
            var payment = ""
            var headerCount = 0
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                // 2.0.4 P2：Header 数量上限，防 Header 洪水
                if (++headerCount > MAX_HEADERS) {
                    respond(socket, 431, JSONObject().put("error", "too many headers").toString())
                    return
                }
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                when (key) {
                    "content-length" -> contentLength = value.toIntOrNull() ?: 0
                    "authorization" -> auth = value
                    "x-payment" -> payment = value
                }
            }
            val body = if (contentLength in 1..MAX_BODY) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else ""

            if (!authorized(auth)) {
                respond(socket, 401, JSONObject().put("error", "unauthorized").toString())
                return
            }
            // x402 计费墙：只拦 tools/call，initialize / tools/list / ping 保持免费
            val wall = paywall
            if (method == "POST" && wall != null) {
                val rpc = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") { JSONObject(body) }.getOrNull()
                if (rpc?.optString("method") == "tools/call") {
                    val quote = synchronized(this) {
                        val existing = pendingQuote
                        if (existing != null &&
                            existing.payTo.equals(wall.wallet, ignoreCase = true) &&
                            existing.amount == X402.normalizeAmount(wall.price) &&
                            System.currentTimeMillis() <= existing.expiresAt
                        ) {
                            existing
                        } else {
                            X402.quote(wall.price, wall.wallet, wall.resource).also { pendingQuote = it }
                        }
                    }
                    val verdict = X402.verify(payment, quote)
                    lastSettlement = verdict.reason
                    if (!verdict.settled) {
                        respond(socket, 402, X402.challenge(quote), contentType = "application/json; charset=utf-8")
                        return
                    }
                    paidCalls++
                    synchronized(this) { pendingQuote = null }
                }
            }
            if (method == "GET" && path == "/mcp/sse") {
                serveSse(socket)
                return
            }
            if (method == "GET") {
                respond(
                    socket, 200,
                    JSONObject()
                        .put("service", "shadow-of-all-things")
                        .put("transport", "http-jsonrpc+sse")
                        .put("sse", "/mcp/sse")
                        .put("protocolVersion", com.shadow.allthings.omni.ProtocolCompatibility.MCP_PROTOCOL_VERSION)
                        .put("tools", ToolRegistry.tools.size)
                        .put("served", servedCalls)
                        .put("path", path)
                        .toString(),
                    contentType = "application/json; charset=utf-8"
                )
                return
            }
            if (method != "POST") {
                respond(socket, 405, JSONObject().put("error", "method not allowed").toString())
                return
            }
            val reply = dispatch(body)
            respond(socket, 200, reply, contentType = "application/json; charset=utf-8")
            broadcastSse("message", reply)
        }
    }

    /** HTTP/SSE 流式事件推送：先发 ready，再每 5 秒心跳，期间有 RPC 结果实时 message 推送。 */
    private suspend fun serveSse(socket: Socket) {
        sseClients.add(socket)
        try {
            val out: OutputStream = socket.getOutputStream()
            val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/event-stream; charset=utf-8\r\n" +
                "Cache-Control: no-cache\r\n" +
                "Connection: keep-alive\r\n" +
                "X-Accel-Buffering: no\r\n\r\n"
            out.write(header.toByteArray(Charsets.UTF_8))
            val ready = JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", "notifications/ready")
                .put("params", JSONObject()
                    .put("transport", "http-sse")
                    .put("endpoint", "/mcp")
                    .put("tools", ToolRegistry.tools.size))
            writeSse(out, "ready", ready.toString())
            var ticks = 0
            while (running.get() && !socket.isClosed) {
                try {
                    delay(5000)
                } catch (_: InterruptedException) {
                    break
                }
                if (!running.get() || socket.isClosed) break
                // 心跳：SSE 注释行，保持连接活性
                synchronized(socket) {
                    out.write(": ping ${++ticks}\n\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        } catch (t: Throwable) {
            if (running.get()) Log.w(TAG, "SSE 连接结束", t)
        } finally {
            sseClients.remove(socket)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") { socket.close() }
        }
    }

    private fun writeSse(out: OutputStream, event: String, data: String) {
        val payload = "event: $event\ndata: $data\n\n".toByteArray(Charsets.UTF_8)
        out.write(payload)
        out.flush()
    }

    private fun broadcastSse(event: String, data: String) {
        if (sseClients.isEmpty()) return
        val payload = "event: $event\ndata: $data\n\n".toByteArray(Charsets.UTF_8)
        sseClients.toList().forEach { client ->
            val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") {
                synchronized(client) {
                    client.getOutputStream().write(payload)
                    client.getOutputStream().flush()
                }
                true
            }.getOrDefault(false)
            if (!ok) {
                sseClients.remove(client)
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") { client.close() }
            }
        }
    }

    private fun authorized(header: String): Boolean {
        if (token.isBlank()) return false
        val provided = header.removePrefix("Bearer ").trim()
        if (provided.isEmpty()) return false
        // 定长比较，避免时序侧信道泄露
        if (provided.length != token.length) return false
        var diff = 0
        provided.indices.forEach { i -> diff = diff or (provided[i].code xor token[i].code) }
        return diff == 0
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder(64)
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 8192) return null
        }
    }

    private fun respond(socket: Socket, code: Int, body: String, contentType: String = "text/plain; charset=utf-8") {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val header = buildString {
                append("HTTP/1.1 ").append(code).append(' ')
                append(if (code == 200) "OK" else "Error").append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                append("Content-Length: ").append(bytes.size).append("\r\n")
                append("Connection: close\r\n\r\n")
            }
            val out: OutputStream = socket.getOutputStream()
            out.write(header.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }.onFailure { Log.w(TAG, "响应写入失败", it) }
    }

    // ------------------------------------------------------------ JSON-RPC

    private suspend fun dispatch(raw: String): String {
        val request = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") { JSONObject(raw) }.getOrNull()
            ?: return error(null, -32700, "Parse error")
        val id = request.opt("id")
        val method = request.optString("method")
        val params = request.optJSONObject("params") ?: JSONObject()
        return when (method) {
            "initialize" -> result(
                id, JSONObject()
                    .put(
                        "protocolVersion",
                        com.shadow.allthings.omni.ProtocolCompatibility.negotiateMcp(
                            params.optString("protocolVersion")
                        )
                    )
                    .put(
                        "protocolVersions",
                        JSONArray().apply {
                            com.shadow.allthings.omni.ProtocolCompatibility.MCP_SUPPORTED.forEach { put(it) }
                        }
                    )
                    .put("serverInfo", JSONObject()
                        .put("name", "shadow-of-all-things")
                        .put("version", com.shadow.allthings.omni.ProtocolCompatibility.SERVER_VERSION))
                    .put("capabilities", JSONObject().put("tools", JSONObject()).put("tasks", JSONObject()))
            )
            "ping" -> result(id, JSONObject())
            "tools/list" -> result(id, JSONObject().put("tools", toolDescriptors()))
            "tools/call" -> callTool(id, params)
            "tasks/get" -> tasksGet(id, params)
            "tasks/cancel" -> tasksCancel(id, params)
            "" -> error(id, -32600, "Invalid Request")
            else -> error(id, -32601, "Method not found: $method")
        }
    }

    private fun toolDescriptors(): JSONArray {
        val array = JSONArray()
        ToolRegistry.tools.forEach { tool ->
            array.put(
                JSONObject()
                    .put("name", toolName(tool))
                    .put("description", "${tool.name}（${tool.kind.label}）" +
                        if (tool.hint.isNotBlank()) " · ${tool.hint}" else "")
                    .put("inputSchema", JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject()
                            .put("arg", JSONObject()
                                .put("type", "string")
                                .put("description", tool.hint.ifBlank { "可留空使用默认参数" })))
                        .put("required", JSONArray()))
            )
        }
        return array
    }

    private fun toolName(tool: ShadowTool): String = "$TOOL_PREFIX${tool.id}"

    private suspend fun callTool(id: Any?, params: JSONObject): String {
        val name = params.optString("name")
        // 2.0.4 P2：工具名必须带 shadow_tool_ 前缀，杜绝借任意名称探测非暴露能力
        if (!name.startsWith(TOOL_PREFIX)) {
            return error(id, -32602, "Invalid tool name: $name")
        }
        // 入口边界：MCP 已通过 Token 鉴权，再由安全内核校验来源与身份并留下回执
        val entry = com.shadow.allthings.security.AgentSecurityKernel.authorizeEntry(
            entry = "mcp:tools/call",
            caller = com.shadow.allthings.omni.CapabilityInvocation.CALLER_MCP,
            source = com.shadow.allthings.omni.CapabilitySource.MCP
        )
        if (!entry.allowed) {
            return error(id, -32003, "Security kernel: ${entry.reason}")
        }
        val args = params.optJSONObject("arguments") ?: JSONObject()
        val idPart = name.substringAfterLast('_').toIntOrNull()
        val tool = ToolRegistry.tools.firstOrNull { it.id == idPart }
            ?: return error(id, -32602, "Unknown tool: $name")
        // 高危统一门禁：外部远程调用必须回本机指纹/密码确认，禁止远程 confirm=true 绕过
        val arg = args.optString("arg")
        val decision = com.shadow.allthings.runtime.ExecutionGateway.decide(
            com.shadow.allthings.runtime.ExecutionGateway.Request(
                com.shadow.allthings.runtime.ExecutionGateway.Source.MCP,
                "tool:${tool.id}",
                "${tool.name} $arg",
                remoteConfirmed = args.optBoolean("confirm", false)
            )
        )
        val risk = decision.risk
        var localConfirmed = false
        if (risk != null) {
            // 异步挂起等待本机审批：挂起期间线程回到调度器，不占用连接线程池
            localConfirmed = LocalApprovalBroker.request("MCP", risk, "${tool.name} $arg")
            if (!localConfirmed) {
                return result(
                    id,
                    JSONObject()
                        .put("content", JSONArray().put(JSONObject()
                            .put("type", "text")
                            .put("text", "本机未确认：${risk.label}（远程 confirm=true 无效，必须在本机完成指纹/密码验证）")))
                        .put("isError", true)
                )
            }
        }
        servedCalls++
        val rt = runtime
        val output = if (rt == null) {
            "❌ 核心运行时未就绪，工具未执行"
        } else com.shadow.allthings.diagnostics.ErrorCenter.runCatching("McpServer") {
            ToolRegistry.execute(
                tool,
                rt,
                arg,
                confirmed = localConfirmed,
                caller = com.shadow.allthings.omni.CapabilityInvocation.CALLER_MCP,
                source = com.shadow.allthings.omni.CapabilitySource.MCP,
                localFreedom = false
            )
        }.getOrElse { "执行异常：${it.message}" }
        return result(
            id,
            JSONObject()
                .put("content", JSONArray().put(JSONObject()
                    .put("type", "text")
                    .put("text", output)))
                .put("isError", output.startsWith("❌"))
        )
    }

    private fun result(id: Any?, payload: JSONObject): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("result", payload).toString()

    private fun tasksGet(id: Any?, params: JSONObject): String {
        val taskId = params.optString("taskId").ifBlank { params.optString("task_id") }.trim()
        if (taskId.isBlank()) return error(id, -32602, "Missing taskId")
        val task = com.shadow.allthings.omni.DurableRunJournal.mcpTaskJson(taskId)
            ?: return error(id, -32004, "Task not found: $taskId")
        return result(id, task)
    }

    private fun tasksCancel(id: Any?, params: JSONObject): String {
        val taskId = params.optString("taskId").ifBlank { params.optString("task_id") }.trim()
        if (taskId.isBlank()) return error(id, -32602, "Missing taskId")
        val rec = com.shadow.allthings.omni.DurableRunJournal.cancel(taskId, "MCP tasks/cancel")
            ?: return error(id, -32004, "Task not found: $taskId")
        val task = com.shadow.allthings.omni.DurableRunJournal.mcpTaskJson(rec.runId)
            ?: return error(id, -32004, "Task not found: $taskId")
        return result(id, task)
    }

    private fun error(id: Any?, code: Int, message: String): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message)).toString()
}
