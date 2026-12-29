package com.shadow.allthings.link

import android.util.Log
import com.shadow.allthings.core.SettingsStore
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Home Assistant WebSocket 实时订阅：auth → subscribe_events(state_changed)。
 * 断线只上报状态，不自动重连风暴；由界面再次连接或下次进入时重建。
 */
class HaWebSocket(private val settings: SettingsStore) {

    var onEntityState: ((HaEntity) -> Unit)? = null
    var onStatus: ((Boolean, String) -> Unit)? = null

    private val client = com.shadow.allthings.security.LanOnlyPolicy.install(
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
    ).build()

    private var socket: WebSocket? = null

    @Volatile
    private var running = false

    fun isRunning(): Boolean = running

    fun start() {
        stop()
        if (!HomeAssistantClient(settings).configured()) {
            onStatus?.invoke(false, "未配置 Home Assistant")
            return
        }
        val url = wsUrl() ?: run {
            onStatus?.invoke(false, "地址无法转换为 WebSocket")
            return
        }
        running = true
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, listener)
    }

    fun stop() {
        running = false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HaWebSocket") { socket?.close(1000, "bye") }
        socket = null
    }

    private fun wsUrl(): String? {
        val base = HomeAssistantClient.normalize(settings.haBaseUrl)
        if (base.isBlank()) return null
        return when {
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://") + "/api/websocket"
            base.startsWith("http://") -> "ws://" + base.removePrefix("http://") + "/api/websocket"
            else -> null
        }
    }

    private val listener = object : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            onStatus?.invoke(false, "WebSocket 已连接，等待鉴权…")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val json = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HaWebSocket") { JSONObject(text) }.getOrNull() ?: return
            when (json.optString("type")) {
                "auth_required" -> {
                    val auth = JSONObject()
                        .put("type", "auth")
                        .put("access_token", settings.haToken)
                    webSocket.send(auth.toString())
                }
                "auth_ok" -> {
                    onStatus?.invoke(true, "WebSocket 鉴权通过，订阅状态变化")
                    val subscribe = JSONObject()
                        .put("id", 1)
                        .put("type", "subscribe_events")
                        .put("event_type", "state_changed")
                    webSocket.send(subscribe.toString())
                }
                "auth_invalid" -> {
                    running = false
                    onStatus?.invoke(false, "WebSocket 鉴权失败：令牌无效")
                }
                "event" -> {
                    val newState = json.optJSONObject("event")
                        ?.optJSONObject("data")
                        ?.optJSONObject("new_state") ?: return
                    HaEntity.from(newState)?.let { onEntityState?.invoke(it) }
                }
                "result" -> {
                    if (!json.optBoolean("success", true)) {
                        onStatus?.invoke(true, "订阅被拒绝：${json.optString("error")}")
                    }
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            running = false
            Log.w("ShadowHA", "WebSocket 断开", t)
            onStatus?.invoke(false, "WebSocket 断开：${t.message ?: "网络异常"}")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            running = false
            onStatus?.invoke(false, "WebSocket 已关闭（$code）")
        }
    }
}
