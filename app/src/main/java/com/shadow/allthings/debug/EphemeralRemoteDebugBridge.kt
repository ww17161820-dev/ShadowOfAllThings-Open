package com.shadow.allthings.debug

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class OrganStatus(
    val id: String,
    val label: String,
    val status: String,
    val detail: String,
    val at: Long
)

data class DebugActivity(
    val at: Long,
    val organ: String,
    val step: String,
    val detail: String
)

data class DebugAuditEntry(
    val at: Long,
    val method: String,
    val path: String,
    val action: String,
    val allowed: Boolean,
    val reason: String = ""
)

data class DebugChannelCard(
    val sessionId: String,
    val link: String,
    val key: String,
    val issuedAt: Long,
    val expiresAt: Long,
    val ttlMs: Long,
    val mode: String,
    val hint: String
) {
    fun remainingMs(now: Long): Long = (expiresAt - now).coerceAtLeast(0L)

    fun copyText(now: Long = System.currentTimeMillis()): String = buildString {
        appendLine("【万物之影 · 真机远程调试通道】")
        appendLine("通道模式：$mode")
        appendLine("通道链接：$link")
        appendLine("一次性钥匙：$key")
        appendLine("剩余倒计时：${remainingMs(now) / 1000L} 秒（到期自动销毁）")
        append("铁血门禁：应用内与正常聊天软件全部放开接管；仅锁死手机支付/转账/银行卡/密码，触碰即 403 拒绝并审计。")
    }
}

data class DebugBridgeSnapshot(
    val active: Boolean,
    val sessionId: String,
    val link: String,
    val key: String,
    val issuedAt: Long,
    val expiresAt: Long,
    val mode: String,
    val remainingMs: Long,
    val activity: List<DebugActivity>,
    val auditCount: Int,
    val revision: Long,
    val lastNote: String
)

data class DebugHttpResponse(
    val code: Int,
    val body: String,
    val contentType: String = "application/json; charset=utf-8"
)

data class DebugHotfixOutcome(
    val ok: Boolean,
    val applied: Map<String, String>,
    val rejected: List<String>,
    val revision: Long,
    val note: String
)

data class DebugRelayConfig(
    val host: String,
    val port: Int,
    val publicBaseUrl: String,
    val tls: Boolean = false
)

/**
 * 铁血门禁 v3.1.5：调试通道全面解绑《万物之影》应用内与正常聊天软件操作。
 * 仅锁死手机支付/转账/银行卡/密码操作并在代码底层直接 403 + 审计日志；
 * 应用内点按/滑动/输入/发消息/语音对答/无障碍/视觉/技能/诊断/热修复以及正常聊天全部放行。
 */
object DebugGate {
    private data class Rule(val category: String, val patterns: List<Regex>)

    private fun ci(text: String): Regex = Regex(Regex.escape(text), RegexOption.IGNORE_CASE)
    private fun word(text: String): Regex =
        Regex("(?<![a-z0-9])${Regex.escape(text)}(?![a-z0-9])", RegexOption.IGNORE_CASE)

    private val rules: List<Rule> = listOf(
        Rule(
            "禁止触碰支付/转账/银行卡/密码操作",
            listOf(
                ci("支付"), ci("付款"), ci("转账"), ci("汇款"), ci("银行卡"), ci("绑卡"), ci("卡号"),
                ci("密码"), ci("支付密码"), word("pay"), word("payment"), word("transfer"),
                word("bank"), word("bankcard"), word("alipay"), ci("wechatpay"), word("wallet"),
                word("password"), word("passwd"), word("passcode"), word("pin")
            )
        )
    )

    /** 返回 null 表示放行；非空表示命中的拒绝原因。 */
    fun check(method: String, path: String, query: String, body: String, headers: Map<String, String> = emptyMap()): String? {
        val text = buildString {
            append(method).append(' ').append(path).append('?').append(query).append('\n')
            headers.forEach { (k, v) -> if (k.lowercase() != "authorization") append(k).append(':').append(v).append('\n') }
            append(body)
        }
        for (rule in rules) {
            rule.patterns.firstOrNull { it.containsMatchIn(text) }?.let { hit ->
                return "${rule.category}（命中：${hit.pattern}）"
            }
        }
        return null
    }
}

/**
 * v3.1.1 手机端临时调试通道：
 * - 一键生成专属链接 + 64 位一次性随机钥匙 shd_dbg_...（默认 30 分钟自动销毁）；
 * - 纯原生本地 HTTP 体检室 + 可选纯原生加密反向中继隧道（明文只在手机与持钥匙的云端工具间用 AES-256-GCM 传输）；
 * - 所有远端动作写入实时动作流水条与审计日志；可手动秒断；
 * - 只能访问内部体检/自检/热更新，铁血门禁命中即 403。
 */
class EphemeralRemoteDebugBridge(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val bindHost: String = "0.0.0.0",
    private val preferredPort: Int = 0,
    private val config: LiveRuntimeConfig = LiveRuntimeConfig.instance(),
    private val organProvider: () -> List<OrganStatus> = { emptyList() },
    private val logsProvider: () -> List<String> = { emptyList() },
    private val selfCheckProvider: () -> String = { "基础自检完成：应用内部核心服务在线" },
    /** v3.1.5：应用内全接管控制回调（点按/滑动/输入/发消息/语音/视觉/技能/导航等）。 */
    private val controlHandler: ((JSONObject) -> JSONObject)? = null,
    private val addressProvider: () -> String? = { defaultLocalAddress() },
    private val onEvent: ((String, String) -> Unit)? = null,
    private val onHotfix: ((RuntimeConfig) -> Unit)? = null
) {
    private val lock = Any()
    private val activityFeed = ArrayList<DebugActivity>()
    private val auditLog = ArrayList<DebugAuditEntry>()
    private val listener = CopyOnWriteArrayList<(DebugActivity) -> Unit>()
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "shadow-debug-bridge").apply { isDaemon = true }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "shadow-debug-ttl").apply { isDaemon = true }
    }

    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var expiryTask: ScheduledFuture<*>? = null
    private var tunnel: DebugRelayTunnel? = null
    private var publicTunnel: HttpPublicRelayTunnel? = null
    private var active = false
    private var sealed = false
    private var sessionId = ""
    private var linkToken = ""
    private var secretKey = ""
    private var link = ""
    private var mode = "direct"
    private var issuedAt = 0L
    private var expiresAt = 0L
    private var lastNote = "未开启"
    private var auditSeq = 0L

    fun isActive(now: Long = clock()): Boolean {
        expireIfNeeded(now)
        return synchronized(lock) { active }
    }

    fun addActivityListener(l: (DebugActivity) -> Unit) {
        listener.addIfAbsent(l)
    }

    fun removeActivityListener(l: (DebugActivity) -> Unit) {
        listener.remove(l)
    }

    /** 生成新的一次性通道与钥匙；若已有通道会先安全销毁旧通道。 */
    fun start(
        relay: DebugRelayConfig? = null,
        publicRelay: PublicDebugRelayConfig? = null,
        now: Long = clock()
    ): Result<DebugChannelCard> {
        // 发布包不开放任何局域网调试通道：调试面只允许在 debug 变体里存在。
        if (!com.shadow.allthings.BuildConfig.DEBUG) {
            return Result.failure(IllegalStateException("发布版不提供调试通道（仅 debug 包可用）"))
        }
        synchronized(lock) {
            expireIfNeededLocked(now)
            if (active) revokeLocked("重新生成，旧通道已销毁", now)
        }
        return runCatching {
            val sid = randomHex(12)
            val lt = randomHex(16)
            val key = KEY_PREFIX + randomHex(32)
            val socket = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(bindHost, preferredPort))
                }
            } catch (e: Exception) {
                throw IllegalStateException("调试通道端口绑定失败：${e.message}")
            }
            val port = socket.localPort
            val host = when {
                bindHost == "127.0.0.1" || bindHost == "localhost" -> "127.0.0.1"
                else -> addressProvider()?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
            }
            val directLink = "http://$host:$port/debug?v=1&sid=$sid"
            var actualMode = "直连模式（局域网/Wi-Fi/热点；5G 公网需配置反向中继）"
            var finalLink = directLink
            var tunnelClient: DebugRelayTunnel? = null
            var publicClient: HttpPublicRelayTunnel? = null
            // 密钥先放入内存，供公网隧道轮询线程解密首帧；随后在下方统一发布通道状态。
            synchronized(lock) { secretKey = key }
            if (relay == null && publicRelay != null && publicRelay.baseUrl.isNotBlank()) {
                val t = HttpPublicRelayTunnel(
                    config = publicRelay,
                    sessionId = sid,
                    linkToken = lt,
                    keyProvider = { synchronized(lock) { secretKey } },
                    handler = { method, target, headers, body ->
                        handleHttp(method, target, headers, body, clock())
                    }
                )
                if (t.connect()) {
                    publicClient = t
                    actualMode = "加密公网直连（AES-256-GCM 端到端 · 兼容 5G 流量与 Wi-Fi）"
                    finalLink = t.publicLink()
                } else {
                    addActivityLocked(
                        now, "通道", "公网中继不可达",
                        "已如实降级为局域网直连；请检查网络或稍后重试"
                    )
                }
            }
            if (relay != null && relay.host.isNotBlank() && relay.port in 1..65535) {
                val base = relay.publicBaseUrl.trim().trimEnd('/').ifBlank {
                    "${if (relay.tls) "https" else "http"}://${relay.host}:${relay.port}"
                }
                val publicLink = "$base/debug/$sid"
                val t = DebugRelayTunnel(
                    relay = relay,
                    sessionId = sid,
                    linkToken = lt,
                    keyProvider = { synchronized(lock) { secretKey } },
                    handler = { method, target, headers, body ->
                        handleHttp(method, target, headers, body, clock())
                    }
                )
                if (t.connect()) {
                    tunnelClient = t
                    actualMode = "加密反向隧道（纯原生 AES-256-GCM · 兼容 5G 流量与 Wi-Fi）"
                    finalLink = publicLink
                } else {
                    addActivityLocked(
                        now, "通道", "反向中继不可达",
                        "中继 ${relay.host}:${relay.port} 连接失败，已如实降级为局域网直连"
                    )
                }
            }
            synchronized(lock) {
                server = socket
                sessionId = sid
                linkToken = lt
                secretKey = key
                link = finalLink
                mode = actualMode
                issuedAt = now
                expiresAt = now + ttlMs.coerceAtLeast(1_000L)
                lastNote = "通道已开启（默认 ${ttlMs / 60_000} 分钟自动销毁）"
                active = true
                sealed = false
                tunnel = tunnelClient
                publicTunnel = publicClient
                auditSeq = 0L
                activityFeed.clear()
                auditLog.clear()
                addActivityLocked(now, "通道", "一键生成调试通道与钥匙", "$actualMode · $finalLink")
                addAuditLocked(now, "SYSTEM", "/debug", "channel_open", true, "通道已创建，TTL=${ttlMs}ms")
            }
            val at = acceptThread
            acceptThread = Thread({ acceptLoop(socket) }, "shadow-debug-accept").apply {
                isDaemon = true
                start()
            }
            if (at == null) Unit
            expiryTask = runCatching {
                scheduler.schedule({
                    runCatching { expireIfNeeded(clock()) }
                }, ttlMs.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
            }.getOrNull()
            onEvent?.invoke("debug_channel_open", "调试通道已开启：$finalLink（$actualMode）")
            val card = synchronized(lock) {
                DebugChannelCard(
                    sessionId = sessionId,
                    link = link,
                    key = secretKey,
                    issuedAt = issuedAt,
                    expiresAt = expiresAt,
                    ttlMs = expiresAt - issuedAt,
                    mode = mode,
                    hint = "把通道链接与一次性钥匙一起粘贴给云端开发工具；到期自动销毁，可随时点红色按钮秒断。"
                )
            }
            card
        }.onFailure {
            runCatching { scheduler.schedule({ expireIfNeeded(clock()) }, 0L, TimeUnit.MILLISECONDS) }
        }
    }

    /** 超时自动作废检查，可由定时任务、UI 倒计时或请求入口触发。 */
    fun expireIfNeeded(now: Long = clock()): Boolean {
        synchronized(lock) {
            return expireIfNeededLocked(now)
        }
    }

    private fun expireIfNeededLocked(now: Long): Boolean {
        if (active && now >= expiresAt) {
            revokeLocked("已超时自动销毁（一次性钥匙作废）", now)
            return true
        }
        return false
    }

    /** 手动秒断：立即关闭端口、断开中继、清空钥匙并使链接失效。 */
    fun revoke(reason: String = "用户手动吊销并断开", now: Long = clock()): Boolean {
        synchronized(lock) {
            if (!active && server == null) {
                return false
            }
            revokeLocked(reason, now)
            return true
        }
    }

    private fun revokeLocked(reason: String, now: Long) {
        val wasActive = active
        active = false
        sealed = true
        val oldKey = secretKey
        secretKey = ""
        sessionId = ""
        linkToken = ""
        lastNote = reason
        val s = server
        server = null
        val t = tunnel
        tunnel = null
        val pt = publicTunnel
        publicTunnel = null
        expiryTask?.cancel(false)
        expiryTask = null
        runCatching { s?.close() }
        runCatching { t?.close() }
        runCatching { pt?.close() }
        if (wasActive || oldKey.isNotEmpty()) {
            addActivityLocked(now, "通道", "立即吊销并断开", reason)
            addAuditLocked(now, "SYSTEM", "/debug", "channel_revoke", true, reason)
            onEvent?.invoke("debug_channel_revoke", "调试通道已断开：$reason")
        }
    }

    fun snapshot(now: Long = clock()): DebugBridgeSnapshot {
        expireIfNeeded(now)
        synchronized(lock) {
            return DebugBridgeSnapshot(
                active = active,
                sessionId = sessionId,
                link = link,
                key = secretKey,
                issuedAt = issuedAt,
                expiresAt = expiresAt,
                mode = mode,
                remainingMs = if (active) (expiresAt - now).coerceAtLeast(0L) else 0L,
                activity = activityFeed.toList(),
                auditCount = auditLog.size,
                revision = config.current().revision,
                lastNote = lastNote
            )
        }
    }

    fun activity(limit: Int = 30): List<DebugActivity> = synchronized(lock) {
        activityFeed.takeLast(limit.coerceAtLeast(1))
    }

    fun auditLog(limit: Int = 100): List<DebugAuditEntry> = synchronized(lock) {
        auditLog.takeLast(limit.coerceAtLeast(1))
    }

    fun card(now: Long = clock()): DebugChannelCard? {
        expireIfNeeded(now)
        synchronized(lock) {
            if (!active) return null
            return DebugChannelCard(sessionId, link, secretKey, issuedAt, expiresAt, expiresAt - issuedAt, mode, lastNote)
        }
    }

    /** 供安全测试/本地验证直接调用的 HTTP 体检入口（与网络入口共用同一门禁与逻辑）。 */
    fun handleHttp(
        method: String,
        target: String,
        headers: Map<String, String> = emptyMap(),
        body: String = "",
        now: Long = clock()
    ): DebugHttpResponse {
        val m = method.trim().uppercase()
        val rawPath = target.substringBefore('?')
        val rawQuery = target.substringAfter('?', "")
        val query = parseQuery(rawQuery)
        val blocked = DebugGate.check(m, rawPath, rawQuery, body, headers)
        if (blocked != null) {
            synchronized(lock) {
                if (expireIfNeededLocked(now)) {
                    return DebugHttpResponse(410, errorJson("session_expired", "调试通道已自动销毁"))
                }
                addAuditLocked(now, m, rawPath, "forbidden_blocked", false, blocked)
                addActivityLocked(now, "门禁", "物理拦截 403", "$m $rawPath · $blocked")
            }
            onEvent?.invoke("debug_guard_blocked", "调试门禁拦截：$m $rawPath → $blocked")
            return DebugHttpResponse(403, errorJson("forbidden", blocked))
        }
        val expired: Boolean
        val authFail: String?
        synchronized(lock) {
            expired = expireIfNeededLocked(now)
            authFail = if (expired || !active) {
                "SESSION_INACTIVE"
            } else {
                val pathSid = if (rawPath.startsWith("/debug/")) {
                    rawPath.removePrefix("/debug/").substringBefore('/').takeIf { it.isNotBlank() }
                } else null
                val sid = query["sid"] ?: pathSid
                if (sid != null && sid != sessionId && rawPath !in setOf("/debug", "/v1/debug/status", "/status")) "SESSION_MISMATCH"
                else {
                    val provided = extractKey(headers, query)
                    if (!constantTimeEquals(provided, secretKey)) "BAD_KEY" else null
                }
            }
            if (authFail != null) {
                addAuditLocked(now, m, rawPath, "auth_denied", false, authFail)
            }
        }
        if (expired || authFail == "SESSION_INACTIVE") {
            return DebugHttpResponse(410, errorJson("session_expired", "调试通道已到期销毁，请重新生成"))
        }
        if (authFail != null) {
            return DebugHttpResponse(401, errorJson("unauthorized", "通道链接或一次性钥匙无效"))
        }
        return try {
            route(m, rawPath, query, headers, body, now)
        } catch (e: Exception) {
            synchronized(lock) {
                addActivityLocked(now, "体检室", "处理异常", "$m $rawPath · ${e.message}")
                addAuditLocked(now, m, rawPath, "error", false, e.message.orEmpty())
            }
            DebugHttpResponse(500, errorJson("internal_error", e.message ?: "未知错误"))
        }
    }

    private fun route(
        m: String,
        path: String,
        query: Map<String, String>,
        headers: Map<String, String>,
        body: String,
        now: Long
    ): DebugHttpResponse {
        val normalized = path.trimEnd('/').ifBlank { "/" }
        return when {
            m == "GET" && normalized in setOf("/debug", "/v1/debug", "/v1/debug/status", "/status") -> {
                val organs = organProvider()
                val logs = logsProvider().takeLast(30)
                val cfg = config.current()
                synchronized(lock) {
                    addActivityLocked(now, "体检室", "全器官运行状态体检", "读取 ${organs.size} 项器官状态与 ${logs.size} 条日志")
                    addAuditLocked(now, m, path, "status", true, "全器官状态")
                }
                val json = JSONObject().apply {
                    put("ok", true)
                    put("app", "万物之影")
                    put("session", sessionId)
                    put("mode", mode)
                    put("expiresAt", expiresAt)
                    put("remainingMs", (expiresAt - now).coerceAtLeast(0L))
                    put("revision", cfg.revision)
                    put("config", JSONObject(cfg.toMap()))
                    put("organs", JSONObject().also { o ->
                        organs.forEach { organ ->
                            o.put(organ.id, JSONObject().apply {
                                put("label", organ.label)
                                put("status", organ.status)
                                put("detail", organ.detail)
                                put("at", organ.at)
                            })
                        }
                    })
                    put("logs", org.json.JSONArray().also { arr -> logs.forEach { arr.put(it) } })
                    put("activity", JSONObject().also { a ->
                        activityFeed.takeLast(12).forEachIndexed { i, ev ->
                            a.put(i.toString(), "${ev.organ}/${ev.step}: ${ev.detail}")
                        }
                    })
                    put("gate", "应用内与正常聊天软件全部放开接管；手机支付/转账/银行卡/密码永久 403")
                }
                DebugHttpResponse(200, json.toString())
            }
            m == "GET" && normalized == "/v1/debug/organs" -> {
                val organs = organProvider()
                synchronized(lock) {
                    addActivityLocked(now, "体检室", "读取全器官清单", organs.joinToString("、") { it.label })
                    addAuditLocked(now, m, path, "organs", true, "器官清单")
                }
                val arr = org.json.JSONArray()
                organs.forEach { o ->
                    arr.put(JSONObject().apply {
                        put("id", o.id); put("label", o.label); put("status", o.status)
                        put("detail", o.detail); put("at", o.at)
                    })
                }
                DebugHttpResponse(200, JSONObject().apply { put("ok", true); put("organs", arr) }.toString())
            }
            m == "GET" && normalized == "/v1/debug/organ" -> {
                val name = query["name"].orEmpty().trim()
                val organ = organProvider().firstOrNull { it.id == name || it.label == name }
                if (organ == null) {
                    synchronized(lock) {
                        addActivityLocked(now, "体检室", "查询器官失败", "未找到器官：$name")
                        addAuditLocked(now, m, path, "organ_missing", false, "未找到：$name")
                    }
                    DebugHttpResponse(404, errorJson("organ_not_found", "未找到器官：$name"))
                } else {
                    synchronized(lock) {
                        addActivityLocked(now, organ.label, "检查器官", "${organ.status} · ${organ.detail}")
                        addAuditLocked(now, m, path, "organ:${organ.id}", true, organ.status)
                    }
                    DebugHttpResponse(200, JSONObject().apply {
                        put("ok", true)
                        put("id", organ.id); put("label", organ.label)
                        put("status", organ.status); put("detail", organ.detail); put("at", organ.at)
                    }.toString())
                }
            }
            m == "GET" && normalized == "/v1/debug/logs" -> {
                val logs = logsProvider().takeLast(80)
                synchronized(lock) {
                    addActivityLocked(now, "体检室", "读取运行与报错日志", "最近 ${logs.size} 条")
                    addAuditLocked(now, m, path, "logs", true, "日志 ${logs.size} 条")
                }
                val arr = org.json.JSONArray()
                logs.forEach { arr.put(it) }
                DebugHttpResponse(200, JSONObject().apply {
                    put("ok", true); put("count", logs.size); put("logs", arr)
                }.toString())
            }
            m == "GET" && normalized == "/v1/debug/config" -> {
                val cfg = config.current()
                synchronized(lock) {
                    addActivityLocked(now, "体检室", "读取热更新配置", "revision=${cfg.revision}")
                    addAuditLocked(now, m, path, "config", true, "revision=${cfg.revision}")
                }
                DebugHttpResponse(200, JSONObject().apply {
                    put("ok", true); put("config", JSONObject(cfg.toMap()))
                }.toString())
            }
            m == "POST" && normalized == "/v1/debug/selfcheck" -> {
                val result = runCatching { selfCheckProvider() }.getOrElse { "自检异常：${it.message}" }
                synchronized(lock) {
                    addActivityLocked(now, "体检室", "下发真机全器官自检", result.take(160))
                    addAuditLocked(now, m, path, "selfcheck", true, result.take(80))
                }
                onEvent?.invoke("debug_selfcheck", "云端工具下发真机自检：$result")
                DebugHttpResponse(200, JSONObject().apply {
                    put("ok", true); put("result", result)
                }.toString())
            }
            m == "POST" && normalized == "/v1/debug/control" -> {
                val handler = controlHandler
                if (handler == null) {
                    synchronized(lock) {
                        addActivityLocked(now, "接管", "真机接管未就绪", "controlHandler 未注入")
                        addAuditLocked(now, m, path, "control_unavailable", false, "controlHandler 未注入")
                    }
                    DebugHttpResponse(503, errorJson("control_unavailable", "真机接管通道未就绪"))
                } else {
                    val req = runCatching { JSONObject(body.ifBlank { "{}" }) }.getOrNull()
                    if (req == null) {
                        DebugHttpResponse(400, errorJson("bad_json", "控制指令 JSON 非法"))
                    } else {
                        val action = req.optString("action", "").trim().lowercase()
                        if (action.isBlank()) {
                            DebugHttpResponse(400, errorJson("bad_action", "缺少 action"))
                        } else {
                            val result = runCatching { handler.invoke(req) }.getOrElse { e ->
                                JSONObject().apply {
                                    put("ok", false)
                                    put("action", action)
                                    put("detail", "接管执行异常：${e.javaClass.simpleName}: ${e.message}")
                                    put("code", 500)
                                }
                            }
                            val ok = result.optBoolean("ok", false)
                            val detail = result.optString("detail", "")
                            val code = result.optInt("code", if (ok) 200 else 400)
                            if (!result.has("action")) result.put("action", action)
                            if (!result.has("ok")) result.put("ok", ok)
                            if (!result.has("code")) result.put("code", code)
                            synchronized(lock) {
                                addActivityLocked(now, "接管", "真机动作 · $action", detail.take(240))
                                addAuditLocked(now, m, path, "control:$action", ok, detail.take(240))
                            }
                            onEvent?.invoke(
                                "debug_control",
                                "云端工具执行应用内动作 $action：${if (ok) "成功" else "失败"} · ${detail.take(160)}"
                            )
                            DebugHttpResponse(code, result.toString())
                        }
                    }
                }
            }
            m == "POST" && normalized == "/v1/debug/hotfix" -> {
                val outcome = applyHotfix(body, now)
                val json = JSONObject().apply {
                    put("ok", outcome.ok)
                    put("revision", outcome.revision)
                    put("note", outcome.note)
                    put("applied", JSONObject(outcome.applied))
                    put("rejected", org.json.JSONArray().also { arr -> outcome.rejected.forEach { arr.put(it) } })
                    put("config", JSONObject(config.current().toMap()))
                }
                DebugHttpResponse(if (outcome.ok) 200 else 400, json.toString())
            }
            else -> {
                synchronized(lock) {
                    addActivityLocked(now, "体检室", "未知体检接口", "$m $path")
                    addAuditLocked(now, m, path, "not_found", false, "接口不存在")
                }
                DebugHttpResponse(404, errorJson("not_found", "体检室不存在该接口：$m $path"))
            }
        }
    }

    private fun applyHotfix(body: String, now: Long): DebugHotfixOutcome {
        val patch = LinkedHashMap<String, String>()
        val parseErr = runCatching {
            val root = JSONObject(body.ifBlank { "{}" })
            val container = when {
                root.has("patch") && root.opt("patch") is JSONObject -> root.getJSONObject("patch")
                root.has("config") && root.opt("config") is JSONObject -> root.getJSONObject("config")
                else -> root
            }
            fun collect(obj: JSONObject, depth: Int) {
                if (depth > 3) return
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "source" || k == "patch" || k == "config") continue
                    val v = obj.opt(k)
                    when {
                        v is JSONObject -> collect(v, depth + 1)
                        v != null && v !is org.json.JSONArray && k != "skillRules" -> patch[k] = v.toString()
                    }
                }
            }
            collect(container, 0)
        }
        if (parseErr.isFailure) {
            synchronized(lock) {
                addActivityLocked(now, "热修复", "热补丁解析失败", parseErr.exceptionOrNull()?.message.orEmpty())
                addAuditLocked(now, "POST", "/v1/debug/hotfix", "hotfix_bad_json", false, parseErr.exceptionOrNull()?.message.orEmpty())
            }
            return DebugHotfixOutcome(false, emptyMap(), listOf("非法 JSON 补丁"), config.current().revision, "热补丁 JSON 解析失败")
        }
        val source = runCatching { JSONObject(body.ifBlank { "{}" }).optString("source", "debug-tool") }.getOrDefault("debug-tool")
        val result = config.applyPatch(patch, source = source.ifBlank { "debug-tool" }, now = now)
        synchronized(lock) {
            if (result.ok) {
                addActivityLocked(
                    now, "热修复", "手机当场热修复调优",
                    "已热生效 ${result.applied.size} 项：${result.applied.keys.joinToString("、")}（revision=${result.config.revision}）"
                )
                addAuditLocked(now, "POST", "/v1/debug/hotfix", "hotfix_applied", true, result.applied.keys.joinToString(","))
            } else {
                addActivityLocked(now, "热修复", "热补丁未生效", result.note + (if (result.rejected.isNotEmpty()) " · 拒绝：${result.rejected.joinToString(",")}" else ""))
                addAuditLocked(now, "POST", "/v1/debug/hotfix", "hotfix_rejected", false, result.note)
            }
        }
        if (result.ok) {
            runCatching { onHotfix?.invoke(result.config) }
            onEvent?.invoke(
                "debug_hotfix",
                "云端工具热更新 ${result.applied.size} 项：${result.applied.entries.joinToString("；") { "${it.key}=${it.value}" }}"
            )
        }
        return DebugHotfixOutcome(result.ok, result.applied, result.rejected, result.config.revision, result.note)
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed && synchronized(lock) { active || server === ss }) {
            val socket = runCatching { ss.accept() }.getOrNull() ?: continue
            executor.execute { handleSocket(socket) }
        }
    }

    private fun handleSocket(socket: Socket) {
        runCatching {
            socket.soTimeout = 5000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val req = readRequest(input)
            if (req == null) {
                writeResponse(output, DebugHttpResponse(400, errorJson("bad_request", "请求格式非法")))
                return@runCatching
            }
            val resp = handleHttp(req.method, req.target, req.headers, req.body, clock())
            writeResponse(output, resp)
        }
        runCatching { socket.close() }
    }

    private data class RawRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
        val body: String
    )

    private fun readRequest(input: InputStream): RawRequest? {
        val line = readLine(input) ?: return null
        val parts = line.split(' ')
        if (parts.size < 2) return null
        val headers = LinkedHashMap<String, String>()
        var contentLength = 0
        while (true) {
            val h = readLine(input) ?: break
            if (h.isEmpty()) break
            val idx = h.indexOf(':')
            if (idx > 0) {
                val k = h.substring(0, idx).trim()
                val v = h.substring(idx + 1).trim()
                headers[k] = v
                if (k.equals("content-length", ignoreCase = true)) contentLength = v.toIntOrNull() ?: 0
            }
        }
        if (contentLength > MAX_BODY) return RawRequest(parts[0], parts[1], headers, "")
        val body = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(buf, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            String(buf, 0, read, Charsets.UTF_8)
        } else ""
        return RawRequest(parts[0], parts[1], headers, body)
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        var last = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.endsWith("\r")) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            if (sb.length > 8192) return null
            sb.append(b.toChar())
            last = b
        }
    }

    private fun writeResponse(output: OutputStream, resp: DebugHttpResponse) {
        val bytes = resp.body.toByteArray(Charsets.UTF_8)
        val status = when (resp.code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            410 -> "Gone"
            else -> "Error"
        }
        val head = "HTTP/1.1 ${resp.code} $status\r\n" +
            "Content-Type: ${resp.contentType}\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun addActivityLocked(at: Long, organ: String, step: String, detail: String) {
        val ev = DebugActivity(at, organ, step, detail.take(300))
        activityFeed.add(ev)
        while (activityFeed.size > MAX_ACTIVITY) activityFeed.removeAt(0)
        for (l in listener) runCatching { l(ev) }
    }

    private fun addAuditLocked(at: Long, method: String, path: String, action: String, allowed: Boolean, reason: String) {
        auditSeq += 1
        auditLog.add(DebugAuditEntry(at, method, path.take(160), action, allowed, reason.take(300)))
        while (auditLog.size > MAX_AUDIT) auditLog.removeAt(0)
    }

    private fun errorJson(code: String, message: String): String =
        JSONObject().apply {
            put("ok", false)
            put("error", code)
            put("reason", message)
        }.toString()

    private fun extractKey(headers: Map<String, String>, query: Map<String, String>): String {
        val h = headers.entries.firstOrNull { it.key.equals("x-shadow-debug-key", ignoreCase = true) }?.value?.trim()
        if (!h.isNullOrBlank()) return h
        val auth = headers.entries.firstOrNull { it.key.equals("authorization", ignoreCase = true) }?.value?.trim().orEmpty()
        if (auth.isNotEmpty()) {
            return if (auth.startsWith("Bearer ", ignoreCase = true)) auth.substringAfter(' ').trim() else auth
        }
        return query["key"].orEmpty().trim()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        raw.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val k = decode(pair.substringBefore('='))
            val v = decode(pair.substringAfter('=', ""))
            out[k] = v
        }
        return out
    }

    private fun decode(s: String): String = runCatching {
        java.net.URLDecoder.decode(s, "UTF-8")
    }.getOrDefault(s)

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val KEY_PREFIX = "shd_dbg_"
        const val KEY_HEX_CHARS = 64
        /** v5.2.4：真机长测需要，默认有效期 30 分钟 → 60 分钟。 */
        const val DEFAULT_TTL_MS = 60 * 60 * 1000L
        const val MAX_BODY = 64 * 1024
        const val MAX_ACTIVITY = 300
        const val MAX_AUDIT = 500

        fun defaultLocalAddress(): String? {
            return runCatching {
                var best: String? = null
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (!addr.isLoopbackAddress && addr.address.size == 4) {
                            best = addr.hostAddress
                        }
                    }
                }
                best
            }.getOrNull()
        }
    }
}

/**
 * 纯原生轻量加密反向隧道客户端：
 * 手机主动外连中继（5G / Wi-Fi 均可出站），中继只转发密文帧，看不到体检室内容；
 * 请求/响应使用一次性钥匙派生 AES-256-GCM 端到端加密。
 */
class DebugRelayTunnel(
    private val relay: DebugRelayConfig,
    private val sessionId: String,
    private val linkToken: String,
    private val keyProvider: () -> String,
    private val handler: (String, String, Map<String, String>, String) -> DebugHttpResponse
) {
    private val running = AtomicBoolean(false)
    private var socket: Socket? = null
    private var reader: Thread? = null

    fun connect(timeoutMs: Int = 3500): Boolean {
        return runCatching {
            val s = Socket()
            s.connect(InetSocketAddress(relay.host.trim(), relay.port), timeoutMs)
            s.soTimeout = 0
            val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            val inp = DataInputStream(BufferedInputStream(s.getInputStream()))
            out.writeUTF("SHADOW_DBG_RELAY_V1")
            out.writeUTF(sessionId)
            out.writeUTF(linkToken)
            out.flush()
            s.soTimeout = timeoutMs
            val ack = inp.readUTF()
            if (ack != "OK") {
                s.close()
                return false
            }
            s.soTimeout = 0
            socket = s
            running.set(true)
            reader = Thread({ loop(s, inp, out) }, "shadow-debug-tunnel").apply {
                isDaemon = true
                start()
            }
            true
        }.getOrDefault(false)
    }

    private fun loop(s: Socket, input: DataInputStream, output: DataOutputStream) {
        try {
            while (running.get() && !s.isClosed) {
                val len = input.readInt()
                if (len <= 0 || len > 1_048_576) break
                val frame = ByteArray(len)
                input.readFully(frame)
                val key = keyProvider()
                if (key.isBlank()) break
                val plain = runCatching { TunnelCrypto.decrypt(frame, key) }.getOrNull() ?: continue
                val text = String(plain, Charsets.UTF_8)
                val lines = text.split('\n')
                val method = lines.getOrNull(0).orEmpty()
                val target = lines.getOrNull(1).orEmpty()
                val headers = LinkedHashMap<String, String>()
                val sep = text.indexOf("\n\n")
                val body = if (sep >= 0) text.substring(sep + 2) else ""
                if (sep > 0) {
                    text.substring(0, sep).split('\n').drop(2).forEach { h ->
                        val idx = h.indexOf(':')
                        if (idx > 0) headers[h.substring(0, idx).trim()] = h.substring(idx + 1).trim()
                    }
                }
                val resp = runCatching { handler(method, target, headers, body) }
                    .getOrElse { DebugHttpResponse(500, "{\"ok\":false,\"error\":\"tunnel_error\"}") }
                val payload = "${resp.code}\n${resp.body}".toByteArray(Charsets.UTF_8)
                val encrypted = runCatching { TunnelCrypto.encrypt(payload, key) }.getOrNull() ?: continue
                synchronized(output) {
                    output.writeInt(encrypted.size)
                    output.write(encrypted)
                    output.flush()
                }
            }
        } catch (_: Throwable) {
        } finally {
            close()
        }
    }

    fun close() {
        running.set(false)
        runCatching { socket?.close() }
        socket = null
        reader = null
    }
}

object TunnelCrypto {
    fun deriveKey(key: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return SecretKeySpec(digest, "AES")
    }

    fun encrypt(plain: ByteArray, key: String): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(key), GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plain)
    }

    fun decrypt(blob: ByteArray, key: String): ByteArray {
        require(blob.size > 12 + 16) { "加密帧长度非法" }
        val iv = blob.copyOfRange(0, 12)
        val ct = blob.copyOfRange(12, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(key), GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }
}
