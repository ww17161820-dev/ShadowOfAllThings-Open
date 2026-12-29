package com.shadow.allthings.link

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Tailscale 通道探测（纯本地，不做任何第三方登录）。
 *
 * Tailscale 使用 CGNAT 保留网段 100.64.0.0/10；只要系统里存在这个网段的网卡地址，
 * 就说明 Tailscale 已经在线，可以直接用 100.x 地址连内网设备（NAS / ROS 主机 / 打印机）。
 * 没有就如实说没有——不做"看起来能用"的乐观假设。
 */
object TailscaleProbe {

    data class State(
        val available: Boolean,
        val addresses: List<String>,
        val note: String
    )

    /** 100.64.0.0/10 → 第二段 64~127。 */
    fun isTailscaleAddress(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        val first = parts[0].toIntOrNull() ?: return false
        val second = parts[1].toIntOrNull() ?: return false
        return first == 100 && second in 64..127
    }

    fun probe(): State {
        val found = LinkedHashSet<String>()
        var interfaceCount = 0
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TailscaleProbe") {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            interfaces.forEach { nif ->
                if (!nif.isUp) return@forEach
                val ipv4 = nif.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .mapNotNull { it.hostAddress }
                val tailscale = ipv4.filter { isTailscaleAddress(it) }
                if (tailscale.isNotEmpty()) {
                    interfaceCount++
                    found.addAll(tailscale)
                }
            }
        }
        return if (found.isEmpty()) {
            State(
                available = false,
                addresses = emptyList(),
                note = "未检测到 Tailscale 通道（100.64.0.0/10 无地址）：安装 Tailscale 并登录后重新扫描即可直连"
            )
        } else {
            State(
                available = true,
                addresses = found.toList(),
                note = "Tailscale 通道在线（$interfaceCount 个接口）：${found.joinToString(" / ")}"
            )
        }
    }
}
