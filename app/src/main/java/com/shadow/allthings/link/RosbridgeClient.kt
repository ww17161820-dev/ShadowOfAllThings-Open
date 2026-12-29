package com.shadow.allthings.link

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * ROS2 硬件直连：走 rosbridge 的 WebSocket JSON 协议（ws://host:9090）。
 *
 * 只实现真实协议：publish / subscribe / subscribe 回调。
 * 没填地址、连不上、协议报错都原样回传，绝不假装"已下发指令"。
 */
class RosbridgeClient {

    private val client = com.shadow.allthings.security.LanOnlyPolicy.install(
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // 长连接不断读
            .pingInterval(20, TimeUnit.SECONDS)
    ).build()

    private var socket: WebSocket? = null

    @Volatile
    var connected: Boolean = false
        private set

    @Volatile
    var status: String = "未连接"
        private set

    @Volatile
    var lastMessage: String = ""
        private set

    private var onMessage: ((String) -> Unit)? = null

    fun connect(url: String, listener: ((String) -> Unit)? = null): Result<String> {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) {
            return Result.failure(IllegalStateException("设备连接中枢能力卡已关闭（CapabilityGuard: device_link）"))
        }
        val target = url.trim()
        if (!isValidUrl(target)) {
            return Result.failure(IllegalArgumentException("地址无效，应形如 ws://192.168.1.20:9090"))
        }
        disconnect()
        onMessage = listener
        val request = Request.Builder().url(target).build()
        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connected = true
                status = "已连接 $target"
                Log.i(TAG, status)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                lastMessage = text.take(2000)
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("RosbridgeClient") { onMessage?.invoke(text) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connected = false
                status = "连接失败：${t.message ?: t.javaClass.simpleName}"
                Log.w(TAG, status, t)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connected = false
                status = "已断开（$code $reason）"
            }
        })
        socket = ws
        status = "正在连接 $target…"
        return Result.success("正在连接 $target")
    }

    fun publish(topic: String, message: JSONObject): Result<String> {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) {
            return Result.failure(IllegalStateException("设备连接中枢能力卡已关闭"))
        }
        val ws = socket
        if (ws == null || !connected) return Result.failure(IllegalStateException("rosbridge 未连接"))
        if (topic.isBlank()) return Result.failure(IllegalArgumentException("主题不能为空"))
        val frame = publishFrame(topic, message)
        val sent = ws.send(frame)
        return if (sent) Result.success("已下发 $topic：${message.toString().take(160)}")
        else Result.failure(IllegalStateException("发送失败：连接已关闭"))
    }

    fun subscribe(topic: String, messageType: String): Result<String> {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) {
            return Result.failure(IllegalStateException("设备连接中枢能力卡已关闭"))
        }
        val ws = socket
        if (ws == null || !connected) return Result.failure(IllegalStateException("rosbridge 未连接"))
        if (topic.isBlank()) return Result.failure(IllegalArgumentException("主题不能为空"))
        val sent = ws.send(subscribeFrame(topic, messageType))
        return if (sent) Result.success("已订阅 $topic" + if (messageType.isBlank()) "" else "（$messageType）")
        else Result.failure(IllegalStateException("订阅失败：连接已关闭"))
    }

    fun disconnect() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("RosbridgeClient") { socket?.close(1000, "client close") }
        socket = null
        connected = false
        status = "未连接"
    }

    companion object {
        private const val TAG = "Rosbridge"

        fun isValidUrl(url: String): Boolean =
            Regex("^wss?://[^\\s]+$", RegexOption.IGNORE_CASE).matches(url.trim())

        fun publishFrame(topic: String, message: JSONObject): String =
            JSONObject()
                .put("op", "publish")
                .put("topic", topic)
                .put("msg", message)
                .toString()

        fun subscribeFrame(topic: String, messageType: String = ""): String {
            val frame = JSONObject().put("op", "subscribe").put("topic", topic)
            if (messageType.isNotBlank()) frame.put("type", messageType)
            return frame.toString()
        }

        /** 把用户输入的 JSON 文本安全解析成对象；失败返回 null，由调用方如实报错。 */
        fun parseMessage(text: String): JSONObject? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("RosbridgeClient") { JSONObject(text) }.getOrNull()
    }
}
