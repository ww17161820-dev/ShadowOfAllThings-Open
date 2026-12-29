package com.shadow.allthings.link

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence

/**
 * MQTT 3.1.1 桥：连 broker、订阅、发布、留最近消息。
 *
 * 用 paho 的纯 Java 客户端（无原生库），QoS 1 + 自动重连 + 内存持久化：
 * 手机随时会被杀，落盘会话反而会留下半条脏消息，所以这里不启用文件持久化。
 */
class MqttBridge {

    private var client: MqttAsyncClient? = null
    private val recent = java.util.Collections.synchronizedList(java.util.ArrayList<String>())

    @Volatile
    var connected: Boolean = false
        private set

    @Volatile
    var lastError: String? = null
        private set

    fun state(): String = when {
        client == null -> "MQTT 未连接"
        connected -> "MQTT 已连接 ${client?.serverURI}"
        else -> "MQTT 已断开${lastError?.let { "：$it" } ?: ""}"
    }

    suspend fun connect(url: String, user: String, pass: String, clientIdHint: String = ""): String =
        withContext(Dispatchers.IO) {
            if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) {
                return@withContext "设备连接中枢能力卡已关闭（CapabilityGuard: device_link）"
            }
            val uri = normalize(url)
            com.shadow.allthings.security.LanOnlyPolicy.rejectionReason(uri)?.let { return@withContext it }
            return@withContext com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") {
                disconnect()
                val id = "shadow-" + (clientIdHint.ifBlank { System.currentTimeMillis().toString() })
                    .takeLast(12)
                val c = MqttAsyncClient(uri, id, MemoryPersistence())
                c.setCallback(object : MqttCallback {
                    override fun connectionLost(cause: Throwable?) {
                        connected = false
                        lastError = cause?.message ?: "连接断开"
                        push("⚠️ 连接断开：${lastError}")
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") {
                            com.shadow.allthings.bus.AutomationEventBus.emitHardware("mqtt", "connection_lost", lastError.orEmpty(), ok = false)
                        }
                    }

                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        val body = message?.payload?.let { String(it, Charsets.UTF_8) } ?: ""
                        push("📩 $topic → ${body.take(200)}")
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") {
                            com.shadow.allthings.bus.AutomationEventBus.emitHardware("mqtt", "message", topic.orEmpty(), ok = true)
                        }
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") {
                            com.shadow.allthings.sensing.EnvOmniHub.observeMqtt(topic.orEmpty(), body)
                        }
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) {}
                })
                val options = MqttConnectOptions().apply {
                    isAutomaticReconnect = true
                    isCleanSession = true
                    connectionTimeout = 8
                    keepAliveInterval = 30
                    if (user.isNotBlank()) userName = user
                    if (pass.isNotBlank()) password = pass.toCharArray()
                }
                c.connect(options).waitForCompletion(10_000)
                client = c
                connected = c.isConnected
                lastError = null
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") {
                    com.shadow.allthings.bus.AutomationEventBus.emitHardware("mqtt", "connect", uri, ok = connected)
                }
                "已连接 $uri（clientId=$id）"
            }.getOrElse {
                lastError = it.message
                connected = false
                "连接失败：${it.message ?: it.javaClass.simpleName}"
            }
        }

    fun subscribe(topic: String): String {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) return "设备连接中枢能力卡已关闭"
        val c = client ?: return "还没连接 broker：先说「MQTT 连接 tcp://host:1883」"
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") {
            c.subscribe(topic, 1)
            "已订阅 $topic（QoS 1），来消息用「MQTT 消息」查看"
        }.getOrElse { "订阅失败：${it.message}" }
    }

    fun publish(topic: String, payload: String): String {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) return "设备连接中枢能力卡已关闭"
        val c = client ?: return "还没连接 broker"
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") {
            val msg = MqttMessage(payload.toByteArray(Charsets.UTF_8))
            msg.qos = 1
            c.publish(topic, msg)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") {
                com.shadow.allthings.bus.AutomationEventBus.emitHardware("mqtt", "publish", topic, ok = true)
            }
            "已发布 $topic（${payload.length} 字）"
        }.getOrElse { "发布失败：${it.message}" }
    }

    fun messages(limit: Int = 8): List<String> = synchronized(recent) {
        recent.toList().takeLast(limit)
    }

    fun disconnect() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") { client?.takeIf { it.isConnected }?.disconnect()?.waitForCompletion(2000) }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MqttBridge") { client?.close() }
        client = null
        connected = false
    }

    private fun push(line: String) {
        synchronized(recent) {
            recent.add(line)
            while (recent.size > 50) recent.removeAt(0)
        }
    }

    private fun normalize(raw: String): String {
        val t = raw.trim()
        val withScheme = when {
            t.startsWith("tcp://") || t.startsWith("ssl://") || t.startsWith("ws://") ||
                t.startsWith("wss://") -> t
            else -> "tcp://$t"
        }
        // 没写端口时补默认 1883
        val body = withScheme.substringAfter("://")
        return if (body.contains(':')) withScheme else "$withScheme:1883"
    }

    companion object {
        private const val TAG = "MqttBridge"
    }
}
