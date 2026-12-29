package com.shadow.allthings.link

import com.shadow.allthings.core.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Home Assistant 实体（REST 与 WebSocket 共用）。 */
data class HaEntity(
    val entityId: String,
    val name: String,
    val state: String,
    val unit: String = "",
    val icon: String = ""
) {
    val domain: String get() = entityId.substringBefore('.')
    val objectId: String get() = entityId.substringAfter('.', entityId)

    val active: Boolean
        get() = state in setOf("on", "open", "opening", "playing", "home", "heat", "cool", "unlocked")

    val controllable: Boolean
        get() = domain in CONTROLLABLE

    val readableState: String
        get() = when {
            unit.isNotBlank() -> "$state $unit"
            state == "unavailable" -> "不可用"
            state == "unknown" -> "未知"
            else -> state
        }

    /** 主操作：开/关/打开/关闭/执行。 */
    fun toggleService(): String? = when (domain) {
        "light", "switch", "fan", "input_boolean", "automation", "media_player" ->
            if (active) "turn_off" else "turn_on"
        "cover" -> if (active) "close_cover" else "open_cover"
        "scene", "script" -> "turn_on"
        "vacuum" -> if (active) "return_to_base" else "start"
        else -> null
    }

    fun actionLabel(): String = when (domain) {
        "scene" -> "执行场景"
        "script" -> "运行脚本"
        "automation" -> if (active) "停用" else "启用"
        else -> if (active) "关闭" else "打开"
    }

    companion object {
        val CONTROLLABLE = setOf(
            "light", "switch", "fan", "input_boolean", "cover",
            "scene", "script", "automation", "media_player", "vacuum"
        )

        fun from(json: JSONObject): HaEntity? {
            val id = json.optString("entity_id").ifBlank { return null }
            val attributes = json.optJSONObject("attributes")
            return HaEntity(
                entityId = id,
                name = attributes?.optString("friendly_name")?.takeIf { it.isNotBlank() }
                    ?: id.substringAfter('.'),
                state = json.optString("state", "unknown"),
                unit = attributes?.optString("unit_of_measurement").orEmpty(),
                icon = attributes?.optString("icon").orEmpty()
            )
        }
    }
}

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
