package com.shadow.allthings.debug

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/** 公网加密调试中继配置：手机主动外连，兼容 5G/Wi-Fi，无需手机暴露入站端口。 */
data class PublicDebugRelayConfig(
    val baseUrl: String
)

object ShadowDebugRelayDefaults {
    /** 已部署的纯原生加密调试中继（仅转发端到端密文帧，不保存任何用户数据）。 */
    const val PUBLIC_BASE_URL = "https://37s3h56atmw1wjeeu2t.traesite.cn"
}

/**
 * 纯原生 HTTPS 轮询反向隧道客户端：
 * - 手机只做 HTTPS 出站，天然穿过 5G/Wi-Fi NAT，无需公网 IP；
 * - 请求与响应均为 AES-256-GCM 端到端密文，中继看不到一次性调试钥匙与体检室明文；
 * - 与本地内部体检室共用同一 `handleHttp` 门禁与审计逻辑。
 */
class HttpPublicRelayTunnel(
    private val config: PublicDebugRelayConfig,
    private val sessionId: String,
    private val linkToken: String,
    private val keyProvider: () -> String,
    private val handler: (String, String, Map<String, String>, String) -> DebugHttpResponse
) {
    private val base = config.baseUrl.trim().trimEnd('/')
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    private var lastError: String = ""

    fun publicLink(): String = "$base/debug/$sessionId?lt=$linkToken"

    fun connect(timeoutMs: Int = 3500): Boolean {
        return runCatching {
            val resp = postJson(
                "/relay/v2/register",
                JSONObject().put("sid", sessionId).put("token", linkToken),
                timeoutMs
            ) ?: return false
            if (!resp.optBoolean("ok", false)) return false
            running.set(true)
            worker = Thread({ pollLoop() }, "shadow-debug-public-relay").apply {
                isDaemon = true
                start()
            }
            true
        }.getOrDefault(false)
    }

    private fun pollLoop() {
        try {
            sleepQuietly(60)
            while (running.get()) {
                val resp = runCatching {
                    postJson(
                        "/relay/v2/poll",
                        JSONObject().put("sid", sessionId).put("token", linkToken),
                        10000
                    )
                }.getOrNull()
                if (resp == null) {
                    lastError = "poll_network_error"
                    sleepQuietly(600)
                    continue
                }
                val http = resp.optInt("_http", 0)
                if (http == 404 || http == 403 || http == 410) {
                    lastError = resp.optString("error", "session_inactive")
                    sleepQuietly(1000)
                    continue
                }
                if (http !in 200..299) {
                    lastError = resp.optString("error", "poll_http_$http")
                    sleepQuietly(500)
                    continue
                }
                val req = resp.optJSONObject("req")
                if (req == null) {
                    sleepQuietly(400)
                    continue
                }
                val id = req.optString("id", "")
                val blob = req.optString("blob", "")
                if (id.isBlank() || blob.isBlank()) {
                    sleepQuietly(120)
                    continue
                }
                val key = waitForKey(2000)
                if (key.isBlank()) {
                    sleepQuietly(200)
                    continue
                }
                val plaintext = runCatching {
                    String(
                        TunnelCrypto.decrypt(Base64.getDecoder().decode(blob), key),
                        Charsets.UTF_8
                    )
                }.getOrNull()
                val response = if (plaintext == null) {
                    DebugHttpResponse(400, "{\"ok\":false,\"error\":\"bad_envelope\"}")
                } else {
                    runCatching { dispatch(plaintext) }.getOrElse {
                        DebugHttpResponse(500, "{\"ok\":false,\"error\":\"relay_dispatch_error\"}")
                    }
                }
                val responseBlob = encryptResponse(response, key)
                if (responseBlob != null) {
                    runCatching {
                        postJson(
                            "/relay/v2/respond",
                            JSONObject()
                                .put("sid", sessionId)
                                .put("token", linkToken)
                                .put("id", id)
                                .put("blob", responseBlob),
                            5000
                        )
                    }
                }
                sleepQuietly(20)
            }
        } finally {
            running.set(false)
        }
    }

    private fun dispatch(plaintext: String): DebugHttpResponse {
        val obj = JSONObject(plaintext)
        val method = obj.optString("method", "GET")
        val target = obj.optString("target", "/v1/debug/status")
        val headers = LinkedHashMap<String, String>()
        obj.optJSONObject("headers")?.let { h ->
            val it = h.keys()
            while (it.hasNext()) {
                val k = it.next()
                headers[k] = h.optString(k, "")
            }
        }
        val body = obj.optString("body", "")
        return handler(method, target, headers, body)
    }

    private fun encryptResponse(resp: DebugHttpResponse, key: String): String? {
        return runCatching {
            val payload = JSONObject()
                .put("code", resp.code)
                .put("body", resp.body)
                .put("contentType", resp.contentType)
                .toString()
                .toByteArray(Charsets.UTF_8)
            val encrypted = TunnelCrypto.encrypt(payload, key)
            Base64.getEncoder().encodeToString(encrypted)
        }.getOrNull()
    }

    private fun waitForKey(timeoutMs: Long): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val key = runCatching { keyProvider() }.getOrNull().orEmpty()
            if (key.isNotBlank()) return key
            sleepQuietly(25)
        }
        return ""
    }

    private fun postJson(path: String, payload: JSONObject, timeoutMs: Int): JSONObject? {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.useCaches = false
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val obj = if (text.isBlank()) JSONObject() else runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
            obj.put("_http", code)
            return obj
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun sleepQuietly(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }

    fun close() {
        running.set(false)
        worker?.interrupt()
        worker = null
        runCatching {
            postJson(
                "/relay/v2/close",
                JSONObject().put("sid", sessionId).put("token", linkToken),
                900
            )
        }
    }
}
