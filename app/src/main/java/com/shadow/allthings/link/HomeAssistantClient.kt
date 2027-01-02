package com.shadow.allthings.link

import com.shadow.allthings.core.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Home Assistant REST 控制：状态读取 + 服务调用。
 * 令牌走 Keystore 加密存储；任何失败都返回可读原因，不假装成功。
 */
class HomeAssistantClient(private val settings: SettingsStore) {

    fun configured(): Boolean =
        settings.haBaseUrl.isNotBlank() && settings.haToken.isNotBlank()

    fun baseUrl(): String = normalize(settings.haBaseUrl)

    /** 返回 API 自述信息；null 表示连不上或鉴权失败。 */
    suspend fun ping(): String? = withContext(Dispatchers.IO) {
        if (!configured()) return@withContext null
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HomeAssistantClient") {
            val (code, body) = request("/api/", "GET")
            if (code !in 200..299) return@withContext null
            JSONObject(body).optString("message").ifBlank { "API 已连接" }
        }.getOrNull()
    }

    suspend fun states(): List<HaEntity> = withContext(Dispatchers.IO) {
        if (!configured()) return@withContext emptyList()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HomeAssistantClient") {
            val (code, body) = request("/api/states", "GET")
            if (code !in 200..299) return@withContext emptyList()
            val array = JSONArray(body)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HomeAssistantClient") { array.getJSONObject(i) }.getOrNull() ?: continue
                    HaEntity.from(obj)?.let { add(it) }
                }
            }.sortedWith(compareBy({ it.domain }, { it.name }))
        }.getOrDefault(emptyList())
    }

    suspend fun toggle(entity: HaEntity): String? {
        val service = entity.toggleService() ?: return "该实体不支持直接控制"
        return callService(entity.domain, service, entity.entityId)
    }

    suspend fun callService(domain: String, service: String, entityId: String): String? =
        withContext(Dispatchers.IO) {
            if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) {
                return@withContext "设备连接中枢能力卡已关闭（CapabilityGuard: device_link）"
            }
            if (!configured()) return@withContext "未配置 Home Assistant 地址或令牌"
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HomeAssistantClient") {
                val body = JSONObject().put("entity_id", entityId).toString()
                val (code, text) = request("/api/services/$domain/$service", "POST", body)
                if (code in 200..299) null
                else "HTTP $code：${text.take(160)}"
            }.getOrElse { "请求失败：${it.message}" }
        }

    private fun request(path: String, method: String, body: String? = null): Pair<Int, String> {
        val fullUrl = baseUrl() + path
        val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(fullUrl, method, 6000).apply {
            readTimeout = 9000
            setRequestProperty("Authorization", "Bearer ${settings.haToken}")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        fun normalize(raw: String): String {
            var base = raw.trim()
            if (base.isEmpty()) return ""
            if (!base.startsWith("http://") && !base.startsWith("https://")) {
                base = "http://$base"
            }
            return base.trimEnd('/')
        }
    }
}
