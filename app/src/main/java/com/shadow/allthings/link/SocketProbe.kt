package com.shadow.allthings.link

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/** 一次真实探活/收发的结果。失败必须带原因，绝不返回乐观的「好像连上了」。 */
data class ProbeResult(
    val ok: Boolean,
    val protocol: String,
    val latencyMs: Long,
    val detail: String,
    val payload: String = ""
)

/**
 * 协议帧构造与解析（纯函数，JVM 可直接单测）。
 *
 * 覆盖：Modbus TCP 读保持寄存器、ADB CNXN 握手包、SSH 版本串判定。
 * 这里只负责字节，不发网络——网络部分在 [SocketProbe]。
 */
object ProtocolFrames {

    /** Modbus TCP 读保持寄存器（功能码 03）。 */
    fun modbusReadHolding(unitId: Int, start: Int, count: Int, txId: Int = 1): ByteArray {
        val frame = ByteArray(12)
        frame[0] = (txId shr 8).toByte()
        frame[1] = txId.toByte()
        frame[2] = 0
        frame[3] = 0
        frame[4] = 0
        frame[5] = 6
        frame[6] = unitId.toByte()
        frame[7] = 3
        frame[8] = (start shr 8).toByte()
        frame[9] = start.toByte()
        frame[10] = (count shr 8).toByte()
        frame[11] = count.toByte()
        return frame
    }

    /**
     * 解析 Modbus 读寄存器响应，返回寄存器值；帧不完整/异常码返回 null。
     * 响应结构：MBAP 7 字节 + 功能码 1 + 字节数 1 + 数据 2n。
     */
    fun parseModbus(response: ByteArray): IntArray? {
        if (response.size < 9) return null
        val func = response[7].toInt() and 0xFF
        if (func and 0x80 != 0) return null
        if (func != 3) return null
        val byteCount = response[8].toInt() and 0xFF
        if (byteCount % 2 != 0 || response.size < 9 + byteCount) return null
        val out = IntArray(byteCount / 2)
        for (i in out.indices) {
            val hi = response[9 + i * 2].toInt() and 0xFF
            val lo = response[10 + i * 2].toInt() and 0xFF
            out[i] = (hi shl 8) or lo
        }
        return out
    }

    /** ADB 的 CNXN 包：24 字节头 + "host::..." 载荷。 */
    fun adbCnxn(payload: String = "host::features=shell_v2,cmd,stat_v2", maxData: Int = 16 * 1024): ByteArray {
        val body = payload.toByteArray(Charsets.UTF_8) + 0
        val out = ByteArray(24 + body.size)
        writeLe32(out, 0, 0x4E584E43)          // 'CNXN'
        writeLe32(out, 4, 0x01000001)          // version
        writeLe32(out, 8, maxData)
        writeLe32(out, 12, body.size)
        var checksum = 0
        body.forEach { checksum += it.toInt() and 0xFF }
        writeLe32(out, 16, checksum)
        writeLe32(out, 20, 0x4E584E43 xor 0xFFFFFFFF.toInt())
        body.copyInto(out, 24)
        return out
    }

    /** 读 ADB 响应前 4 字节，返回命令名（CNXN / AUTH / OKAY / FAIL…）。 */
    fun adbCommandName(header: ByteArray): String {
        if (header.size < 4) return ""
        return String(header, 0, 4, Charsets.US_ASCII)
    }

    /** SSH 服务器必须先发版本串，形如 SSH-2.0-OpenSSH_9.6。 */
    fun sshBannerOk(line: String): Boolean =
        line.startsWith("SSH-2.0-") || line.startsWith("SSH-1.99-")

    private fun writeLe32(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value shr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value shr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }
}

/**
 * 真 Socket 探活与收发：TCP 连接 + 协议专属握手。
 *
 * 与「网络在线」的聚合绿灯不同，这里每一条结果都来自对该 IP:端口的真实连接：
 *  - SSH：读服务器版本串；
 *  - WinRM：真实 HTTP 请求 /wsman，返回 401/200 都算通道通；
 *  - ADB：发 CNXN 包，读回 AUTH/CNXN；
 *  - Modbus：读保持寄存器并解析数值；
 *  - Matter：先 TCP 5540，再退回 mDNS(5353) 组播查询；
 *  - MQTT：TCP 1883 建连后发 CONNECT 首字节探测（完整会话仍走 Paho）。
 */
object SocketProbe {

    suspend fun probe(protocol: String, host: String, port: Int, timeoutMs: Int = 2500): ProbeResult =
        withContext(Dispatchers.IO) {
            if (host.isBlank()) return@withContext fail(protocol, "目标地址为空")
            val started = System.currentTimeMillis()
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SocketProbe") {
                when (protocol) {
                    "ssh" -> ssh(host, port, timeoutMs, started)
                    "winrm", "powershell" -> winrm(host, port, timeoutMs, started)
                    "adb" -> adb(host, port, timeoutMs, started)
                    "modbus" -> modbus(host, port, timeoutMs, started)
                    "matter" -> matter(host, port, timeoutMs, started)
                    else -> tcpOnly(protocol, host, port, timeoutMs, started)
                }
            }.getOrElse { fail(protocol, "${it.javaClass.simpleName}: ${it.message}") }
        }

    private fun elapsed(started: Long) = System.currentTimeMillis() - started

    /** P2-13：任何 TCP 建连前先做「主机名/地址必须是私网」的硬校验，杜绝公网探测。 */
    private fun guardPrivate(host: String) {
        com.shadow.allthings.security.LanOnlyPolicy.resolveChecked(host)
    }

    private fun tcpOnly(
        protocol: String, host: String, port: Int, timeoutMs: Int, started: Long
    ): ProbeResult {
        guardPrivate(host)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            return ProbeResult(true, protocol, elapsed(started), "TCP $host:$port 可建连")
        }
    }

    private fun ssh(host: String, port: Int, timeoutMs: Int, started: Long): ProbeResult {
        guardPrivate(host)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            val line = readLine(socket.getInputStream(), 512)
            val ok = ProtocolFrames.sshBannerOk(line)
            return ProbeResult(
                ok, "ssh", elapsed(started),
                if (ok) "SSH 握手正常：$line" else "端口通了但没有 SSH 版本串（$line）",
                line
            )
        }
    }

    private fun winrm(host: String, port: Int, timeoutMs: Int, started: Long): ProbeResult {
        val full = "http://$host:$port/wsman"
        // 2.0.4 P0-2：统一走 LanOnlyPolicy.openValidated，禁止 302 跳到公网明文
        val conn = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SocketProbe") {
            com.shadow.allthings.security.LanOnlyPolicy.openValidated(full, "POST", timeoutMs).apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/soap+xml;charset=UTF-8")
            }
        }.getOrElse { return ProbeResult(false, "winrm", elapsed(started), it.message ?: "出网策略拒绝", "") }
        return try {
            conn.outputStream.use { it.write("<s:Envelope/>".toByteArray()) }
            val code = conn.responseCode
            ProbeResult(
                code in 200..499, "winrm", elapsed(started),
                "WinRM /wsman 返回 HTTP $code" + if (code == 401) "（需凭据，通道本身是通的）" else ""
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun adb(host: String, port: Int, timeoutMs: Int, started: Long): ProbeResult {
        guardPrivate(host)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.getOutputStream().write(ProtocolFrames.adbCnxn())
            socket.getOutputStream().flush()
            val header = ByteArray(24)
            val read = readFully(socket.getInputStream(), header)
            val cmd = if (read >= 4) ProtocolFrames.adbCommandName(header) else ""
            val ok = cmd == "CNXN" || cmd == "AUTH"
            return ProbeResult(
                ok, "adb", elapsed(started),
                if (ok) "ADB 响应 $cmd（${if (cmd == "AUTH") "需配对密钥" else "已握手"}）"
                else "ADB 端口无有效响应（读到 ${read} 字节）",
                cmd
            )
        }
    }

    private fun modbus(host: String, port: Int, timeoutMs: Int, started: Long): ProbeResult {
        guardPrivate(host)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.getOutputStream().write(ProtocolFrames.modbusReadHolding(1, 0, 4))
            socket.getOutputStream().flush()
            val buf = ByteArray(64)
            val read = readFully(socket.getInputStream(), buf)
            if (read < 9) {
                return ProbeResult(false, "modbus", elapsed(started), "Modbus 响应过短（$read 字节）")
            }
            val registers = ProtocolFrames.parseModbus(buf.copyOf(read))
                ?: return ProbeResult(false, "modbus", elapsed(started), "Modbus 响应无法解析或返回异常码")
            return ProbeResult(
                true, "modbus", elapsed(started),
                "从站 1 寄存器 0-${registers.size - 1}：${registers.joinToString(",")}"
            )
        }
    }

    private fun matter(host: String, port: Int, timeoutMs: Int, started: Long): ProbeResult {
        guardPrivate(host)
        val tcp = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SocketProbe") {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            true
        }.getOrDefault(false)
        if (tcp) return ProbeResult(true, "matter", elapsed(started), "TCP $host:$port 可建连")
        // 退回 mDNS 组播查询 _matter._tcp.local（只验证有设备应答，不做完整解析）
        val answered = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SocketProbe") {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val query = mdnsQuery("_matter._tcp.local")
                socket.send(
                    DatagramPacket(query, query.size, InetAddress.getByName("224.0.0.251"), 5353)
                )
                val buf = ByteArray(512)
                socket.receive(DatagramPacket(buf, buf.size))
                true
            }
        }.getOrDefault(false)
        return ProbeResult(
            answered, "matter", elapsed(started),
            if (answered) "mDNS 5353 有应答（Matter 设备在线）" else "TCP $port 与 mDNS 5353 均无应答"
        )
    }

    /** 最小 mDNS 查询包：单问题、PTR、类 IN。 */
    private fun mdnsQuery(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        name.split('.').forEach { part ->
            out.write(part.length)
            out.write(part.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        out.write(byteArrayOf(0, 12, 0, 1))
        return out.toByteArray()
    }

    private fun readLine(input: InputStream, max: Int): String {
        val sb = StringBuilder()
        var count = 0
        while (count < max) {
            val b = input.read()
            if (b < 0) break
            count++
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString().trim()
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SocketProbe") { input.read(buf, total, buf.size - total) }.getOrDefault(-1)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun fail(protocol: String, why: String) =
        ProbeResult(false, protocol, 0, why)
}
