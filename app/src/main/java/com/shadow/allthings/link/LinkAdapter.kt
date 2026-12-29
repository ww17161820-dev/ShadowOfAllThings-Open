package com.shadow.allthings.link

import android.content.Context
import android.net.wifi.WifiManager
import com.shadow.allthings.data.DeviceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL

/**
 * 万能连接适配器：局域网并行探测 → 端口指纹 → HTTP 真实回读 → 设备入库。
 * 公网地址走同样的 probe，不做乐观假设。
 */
class LinkAdapter(
    private val context: Context,
    private val devices: DeviceRepository
) {

    data class Discovered(
        val name: String,
        val address: String,
        val kind: String,
        val state: String
    )

    private val ports = listOf(8123, 80, 8080, 443, 22, 5555)

    suspend fun scanLan(): List<Discovered> = withContext(Dispatchers.IO) {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) return@withContext emptyList()
        val base = localSubnet() ?: return@withContext emptyList()
        val semaphore = Semaphore(48)
        val found = coroutineScope {
            (1..254).map { host ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        probeHost("$base.$host", quick = true)
                    }
                }
            }.awaitAll().filterNotNull()
        }
        found.sortedBy { it.address }
    }

    suspend fun probe(address: String): Discovered? = withContext(Dispatchers.IO) {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) return@withContext null
        val target = address.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        probeHost(target, quick = false)
    }

    private suspend fun probeHost(address: String, quick: Boolean): Discovered? {
        val host = address.substringBefore(':')
        val explicitPort = address.substringAfter(':', "").toIntOrNull()
        val candidates = if (explicitPort != null) listOf(explicitPort) else ports
        for (port in candidates) {
            val open = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LinkAdapter") {
                Socket().use {
                    it.connect(InetSocketAddress(host, port), if (quick) 130 else 700)
                    true
                }
            }.getOrDefault(false)
            if (!open) continue
            val kind = when (port) {
                8123 -> "Home Assistant / 智能家居"
                5555 -> "ADB 调试设备"
                22 -> "SSH 主机"
                443 -> "HTTPS 服务"
                else -> "HTTP 设备"
            }
            val http = if (port == 22 || port == 5555) null else readHttp(host, port)
            val display = "http://$host:$port"
            val state = http?.first ?: "端口开放（$port）"
            val name = http?.second ?: "$kind @ $host"
            devices.upsert(name, display, kind, state)
            return Discovered(name, display, kind, state)
        }
        return null
    }

    /** 真实回读：状态码 + Server/标题，而不是"连上了"的猜测。 */
    private fun readHttp(host: String, port: Int): Pair<String, String?>? {
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LinkAdapter") {
            val scheme = if (port == 443) "https" else "http"
            val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated("$scheme://$host:$port/", "GET", 900).apply {
                connectTimeout = 900
                readTimeout = 1200
            }
            val code = conn.responseCode
            val server = conn.getHeaderField("Server").orEmpty()
            val body = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LinkAdapter") {
                conn.inputStream.bufferedReader().use { it.readText().take(4000) }
            }.getOrDefault("")
            conn.disconnect()
            val title = Regex("<title[^>]*>([^<]{1,60})</title>", RegexOption.IGNORE_CASE)
                .find(body)?.groupValues?.getOrNull(1)?.trim()
            val state = buildString {
                append("HTTP $code")
                if (server.isNotBlank()) append(" · $server")
            }
            state to title
        }.getOrNull()
    }

    private fun localSubnet(): String? {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LinkAdapter") {
            NetworkInterface.getNetworkInterfaces().toList().forEach { nif ->
                if (!nif.isUp || nif.isLoopback) return@forEach
                nif.inetAddresses.toList().forEach { addr ->
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        val parts = addr.hostAddress?.split('.') ?: return@forEach
                        if (parts.size == 4) return "${parts[0]}.${parts[1]}.${parts[2]}"
                    }
                }
            }
        }
        // 退化路径：WiFi 管理器（部分设备 NetworkInterface 不可用）
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LinkAdapter") {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val ip = wifi.connectionInfo.ipAddress
            if (ip != 0) {
                return String.format(
                    "%d.%d.%d",
                    ip and 0xff, (ip shr 8) and 0xff, (ip shr 16) and 0xff
                )
            }
        }
        return null
    }
}
