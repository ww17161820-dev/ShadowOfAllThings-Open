package com.shadow.allthings.living

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v3.0.1 真实局域网灵魂同步：
 * - UDP 广播发现同一局域网内开启同步的节点；
 * - TCP 交换端到端加密增量（AES-GCM），双向合并收敛；
 * - 仅局域网直连，不经云端，不假装同步成功；口令不一致/端口不可达都返回明确失败。
 */
class SoulLanSync(
    val node: SoulSyncNode,
    private val passphraseProvider: () -> String,
    val syncPort: Int = 45873,
    val discoveryPort: Int = 45874,
    private val bindAddress: String = "0.0.0.0"
) {
    private val running = AtomicBoolean(false)
    private val peers = CopyOnWriteArrayList<String>()
    private var server: ServerSocket? = null
    private var discovery: DatagramSocket? = null
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "shadow-soul-lan").apply { isDaemon = true }
    }
    @Volatile private var actualPort: Int = 0
    @Volatile private var lastStatus: String = "未开启"
    @Volatile private var lastMerge: MergeResult? = null

    fun isRunning(): Boolean = running.get()
    fun boundPort(): Int = actualPort
    fun status(): String = lastStatus
    fun discoveredPeers(): List<String> = peers.toList()

    @Synchronized
    fun start(): Result<String> {
        if (running.get()) return Result.success("局域网灵魂同步已在运行（端口 $actualPort）")
        val pass = passphraseProvider().trim()
        if (pass.isBlank()) return Result.failure(IllegalArgumentException("配对口令为空，无法开启局域网同步"))
        return runCatching {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(bindAddress, syncPort))
            server = ss
            actualPort = ss.localPort
            running.set(true)
            lastStatus = "局域网同步已开启 · TCP $actualPort · 等待配对设备"
            executor.execute { acceptLoop(ss) }
            runCatching { startDiscovery() }
            "局域网同步已开启（TCP $actualPort，发现端口 $discoveryPort）"
        }.onFailure {
            running.set(false)
            lastStatus = "开启失败：${it.message}"
            runCatching { server?.close() }
            server = null
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        runCatching { discovery?.close() }
        server = null
        discovery = null
        peers.clear()
        lastStatus = "已关闭"
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            val socket = runCatching { ss.accept() }.getOrNull() ?: continue
            executor.execute { handleClient(socket) }
        }
    }

    private fun handleClient(socket: Socket) {
        runCatching {
            socket.soTimeout = 12_000
            val pass = passphraseProvider().trim()
            if (pass.isBlank()) return@runCatching
            DataInputStream(BufferedInputStream(socket.getInputStream())).use { input ->
                val len = input.readInt()
                if (len !in 1..MAX_ENVELOPE) return@runCatching
                val blob = ByteArray(len)
                input.readFully(blob)
                val merged = node.applyEncrypted(blob, pass)
                lastMerge = merged
                val out = node.encodeDelta(pass)
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                output.writeInt(out.size)
                output.write(out)
                output.flush()
                lastStatus = "已与局域网节点完成加密合并（应用 ${merged.applied} 条）"
            }
        }
        runCatching { socket.close() }
    }

    /** 直接与指定局域网主机/端口交换加密增量；成功返回本端应用结果。 */
    fun syncWith(host: String, port: Int, passphrase: String = passphraseProvider()): Result<MergeResult> {
        val pass = passphrase.trim()
        if (pass.isBlank()) return Result.failure(IllegalArgumentException("配对口令不能为空"))
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host.trim(), port), 3000)
                socket.soTimeout = 12_000
                val outbound = node.encodeDelta(pass)
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                output.writeInt(outbound.size)
                output.write(outbound)
                output.flush()
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                val len = input.readInt()
                require(len in 1..MAX_ENVELOPE) { "对端响应长度非法：$len" }
                val blob = ByteArray(len)
                input.readFully(blob)
                val merged = node.applyEncrypted(blob, pass)
                lastMerge = merged
                lastStatus = "已与 $host:$port 完成加密同步（应用 ${merged.applied} 条）"
                merged
            }
        }.onFailure { lastStatus = "同步失败：${it.message}" }
    }

    /** 局域网 UDP 广播发现；返回发现的 "deviceId@host:port" 列表。 */
    fun discoverPeers(timeoutMs: Long = 1800L): List<String> {
        val found = LinkedHashSet<String>()
        val ds = DatagramSocket()
        runCatching {
            ds.broadcast = true
            ds.soTimeout = 250
            val payload = "SHADOW_SOUL_DISCOVER|${node.deviceId}|$actualPort".toByteArray(Charsets.UTF_8)
            val targets = listOf(
                InetAddress.getByName("255.255.255.255"),
                InetAddress.getByName("127.0.0.1")
            )
            for (addr in targets) {
                runCatching { ds.send(DatagramPacket(payload, payload.size, addr, discoveryPort)) }
            }
            val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(300L, 10_000L)
            while (System.currentTimeMillis() < deadline) {
                val buf = ByteArray(256)
                val pkt = DatagramPacket(buf, buf.size)
                runCatching { ds.receive(pkt) }.getOrNull()?.let {
                    val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    val parts = text.split('|')
                    if (parts.size >= 4 && parts[0] == "SHADOW_SOUL_HERE" && parts[1] != node.deviceId) {
                        val host = pkt.address.hostAddress.orEmpty()
                        val port = parts[3].toIntOrNull() ?: actualPort
                        val line = "${parts[1]}@$host:$port"
                        found.add(line)
                        if (!peers.contains(line)) peers.add(line)
                    }
                }
            }
        }
        runCatching { ds.close() }
        return found.toList()
    }

    private fun startDiscovery() {
        val ds = DatagramSocket(null)
        ds.reuseAddress = true
        runCatching { ds.broadcast = true }
        ds.bind(InetSocketAddress(discoveryPort))
        discovery = ds
        executor.execute {
            val buf = ByteArray(512)
            while (running.get() && !ds.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                val ok = runCatching { ds.receive(pkt) }.isSuccess
                if (!ok) continue
                val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                val parts = text.split('|')
                if (parts.size >= 2 && parts[0] == "SHADOW_SOUL_DISCOVER" && parts[1] != node.deviceId) {
                    val host = pkt.address.hostAddress.orEmpty()
                    val line = "${parts[1]}@$host:$actualPort"
                    if (!peers.contains(line)) peers.add(line)
                    val reply = "SHADOW_SOUL_HERE|${node.deviceId}|${actualPort}|${actualPort}".toByteArray(Charsets.UTF_8)
                    runCatching { ds.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port)) }
                }
            }
        }
    }

    companion object {
        private const val MAX_ENVELOPE = 8 * 1024 * 1024
    }
}

/** 把真实局域网同步实例接到 WorldMesh/WorldGraph。 */
class LanSoulPeerConnector(
    private val lan: SoulLanSync
) : WorldConnector {
    override val id: String = "peer.soul"
    override val name: String = "跨设备灵魂同步节点"
    override val kind: WorldNodeKind = WorldNodeKind.PEER
    override val accesses: Set<WorldAccess> = setOf(WorldAccess.SYNC, WorldAccess.OBSERVE)
    override val endpoint: String get() = if (lan.isRunning()) "lan://tcp:${lan.boundPort()}" else ""
    override fun probe(now: Long): WorldNodeStatus =
        if (lan.isRunning()) WorldNodeStatus.ONLINE else WorldNodeStatus.OFFLINE
    override fun detail(): String = if (lan.isRunning()) {
        "局域网同步开启 · 端口 ${lan.boundPort()} · 已发现 ${lan.discoveredPeers().size} 个节点"
    } else "局域网同步未开启（${lan.status()}）"

    override fun observe(now: Long): WorldResult {
        if (!lan.isRunning()) return WorldResult.Unavailable("局域网同步未开启")
        val peers = lan.discoveredPeers()
        return WorldResult.Ok(
            "本机 ${lan.node.deviceId} · 端口 ${lan.boundPort()} · 已发现 ${peers.size} 个局域网节点" +
                if (peers.isEmpty()) "" else "：${peers.joinToString("、")}",
            peers.joinToString(",")
        )
    }

    override fun invoke(action: String, params: Map<String, String>, now: Long): WorldResult {
        if (!lan.isRunning()) return WorldResult.Unavailable("请先开启局域网灵魂同步")
        return when (action) {
            "discover" -> {
                val peers = lan.discoverPeers()
                WorldResult.Ok("发现 ${peers.size} 个节点" + if (peers.isEmpty()) "" else "：${peers.joinToString("、")}", peers.joinToString(","))
            }
            "sync" -> {
                val host = params["host"].orEmpty().trim()
                val port = params["port"]?.toIntOrNull() ?: 0
                if (host.isBlank() || port !in 1..65535) return WorldResult.Failed("缺少合法的 host/port")
                val pass = params["passphrase"].orEmpty().ifBlank { params["code"].orEmpty() }
                lan.syncWith(host, port, pass).fold(
                    onSuccess = { r -> WorldResult.Ok("已与 $host:$port 加密同步，应用 ${r.applied} 条，忽略 ${r.ignored} 条", r.applied.toString()) },
                    onFailure = { WorldResult.Failed("同步失败：${it.message}") }
                )
            }
            else -> WorldResult.Unavailable("局域网同步节点未接入动作：$action")
        }
    }
}
