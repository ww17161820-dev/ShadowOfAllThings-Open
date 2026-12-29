package com.shadow.allthings.living

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 通用真实连接器：把已有协议客户端（Home Assistant / MQTT / rosbridge / 蓝牙 HID / 局域网伴随端）
 * 以可测试的探针与执行钩子接入 WorldMesh。钩子返回 null 时一律如实 Unavailable，不假装成功。
 */
class FunctionalConnector(
    override val id: String,
    override val name: String,
    override val kind: WorldNodeKind,
    override val accesses: Set<WorldAccess>,
    override val requiresCompanion: Boolean = false,
    private val endpointProvider: () -> String = { "" },
    private val probeHook: (Long) -> WorldNodeStatus = { WorldNodeStatus.ONLINE },
    private val detailHook: () -> String = { "" },
    private val observeHook: (Long) -> String? = { null },
    private val invokeHook: (String, Map<String, String>, Long) -> String? = { _, _, _ -> null }
) : WorldConnector {
    override val endpoint: String get() = runCatching { endpointProvider() }.getOrDefault("")

    override fun probe(now: Long): WorldNodeStatus =
        runCatching { probeHook(now) }.getOrDefault(WorldNodeStatus.OFFLINE)

    override fun detail(): String = runCatching { detailHook() }.getOrDefault("")

    override fun observe(now: Long): WorldResult {
        val v = runCatching { observeHook(now) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return WorldResult.Unavailable("${name}未取得真实观测数据")
        return WorldResult.Ok(v.take(600), v)
    }

    override fun invoke(action: String, params: Map<String, String>, now: Long): WorldResult {
        val v = runCatching { invokeHook(action, params, now) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return WorldResult.Unavailable("${name}未完成动作：$action")
        return WorldResult.Ok(v.take(600), v)
    }
}

/**
 * 局域网伴随端 HTTP 协议（纯 JDK，无第三方依赖）：
 * GET /health → 在线探活；GET /observe → 观测摘要；POST /act（表单 action=&k=v）→ 执行。
 * 仅接受用户显式配置的 http(s) 地址；不可达或返回非 2xx 一律失败，不虚报。
 */
object CompanionHttp {
    data class Response(val code: Int, val body: String)

    fun request(
        baseUrl: String,
        path: String,
        method: String = "GET",
        form: Map<String, String> = emptyMap(),
        timeoutMs: Int = 2500
    ): Response? {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isBlank() || !(base.startsWith("http://") || base.startsWith("https://"))) return null
        return runCatching {
            val conn = (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "text/plain, application/json")
                if (method != "GET") {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                    val encoded = form.entries.joinToString("&") { (k, v) ->
                        "${enc(k)}=${enc(v)}"
                    }
                    outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()
            Response(code, body.take(8000))
        }.getOrNull()
    }

    fun health(baseUrl: String): String? =
        request(baseUrl, "/health", timeoutMs = 1200)?.takeIf { it.code in 200..299 }?.body?.ifBlank { "ok" }

    fun observe(baseUrl: String): String? =
        request(baseUrl, "/observe", timeoutMs = 2800)?.takeIf { it.code in 200..299 }?.body?.takeIf { it.isNotBlank() }

    fun act(baseUrl: String, action: String, params: Map<String, String>): String? =
        request(baseUrl, "/act", "POST", params + ("action" to action), timeoutMs = 5000)
            ?.takeIf { it.code in 200..299 }?.body?.takeIf { it.isNotBlank() }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
