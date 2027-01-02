package com.shadow.allthings.link

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.shadow.allthings.core.CapabilityGuard
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ShareDevice(val name: String, val host: String, val port: Int, val fingerprint: String)

data class TransferPlan(
    val fileName: String,
    val totalBytes: Long,
    val chunkSize: Int,
    val chunkCount: Int,
    val token: String,
    val sha256: String
)

/**
 * 全能跨设备互联 · 局域网秒传：
 * 真实 TCP Socket 文件秒传 + 剪贴板互传（令牌鉴权、SHA-256 校验、路径穿越防护）。
 */
class LanQuickShare {

    fun createPlan(
        fileName: String,
        totalBytes: Long,
        sha256: String,
        chunkSize: Int = 1024 * 1024,
        token: String = "shadow-" + kotlin.math.abs(fileName.hashCode())
    ): TransferPlan {
        val size = chunkSize.coerceIn(4096, 8 * 1024 * 1024)
        val count = if (totalBytes <= 0) 0 else ((totalBytes + size - 1) / size).toInt()
        return TransferPlan(fileName, totalBytes, size, count, token, sha256)
    }

    fun chunkRange(plan: TransferPlan, index: Int): IntRange? {
        if (index !in 0 until plan.chunkCount) return null
        val start = index.toLong() * plan.chunkSize
        val end = (start + plan.chunkSize - 1).coerceAtMost(plan.totalBytes - 1)
        return start.toInt()..end.toInt()
    }

    fun verifyToken(plan: TransferPlan, token: String): Boolean = plan.token == token

    fun parseDiscovery(json: String): List<ShareDevice> = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") {
        val arr = org.json.JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val host = o.optString("host")
            if (host.isBlank()) return@mapNotNull null
            ShareDevice(
                name = o.optString("name", host),
                host = host,
                port = o.optInt("port", 8765),
                fingerprint = o.optString("fingerprint")
            )
        }
    }.getOrDefault(emptyList())

    fun discoveryJson(devices: List<ShareDevice>): String {
        val arr = org.json.JSONArray()
        devices.forEach { d ->
            arr.put(JSONObject().apply {
                put("name", d.name)
                put("host", d.host)
                put("port", d.port)
                put("fingerprint", d.fingerprint)
            })
        }
        return arr.toString()
    }

    // ------------------------------------------------------------ 真实 Socket 传输

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun sendClipboard(host: String, port: Int, text: String, token: String, timeoutMs: Int = 4000): Boolean =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") {
            val bytes = text.toByteArray(Charsets.UTF_8)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val out = socket.getOutputStream()
                out.write("SHADOW|$token|CLIP|${bytes.size}\n".toByteArray(Charsets.UTF_8))
                out.write(bytes)
                out.flush()
            }
            true
        }.getOrDefault(false)

    fun sendFile(host: String, port: Int, file: File, token: String, timeoutMs: Int = 6000): Boolean =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") {
            require(file.isFile) { "文件不存在" }
            val name = file.name.replace('\n', '_').replace('|', '_')
            val digest = sha256(file)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val out = socket.getOutputStream()
                out.write("SHADOW|$token|FILE|$name|${file.length()}|$digest\n".toByteArray(Charsets.UTF_8))
                file.inputStream().use { ins -> ins.copyTo(out, 64 * 1024) }
                out.flush()
            }
            true
        }.getOrDefault(false)

    /** 在 0.0.0.0:port 启动真实 Socket 接收服务。 */
    fun startServer(
        port: Int = 8765,
        token: String,
        saveDir: File,
        onClipboard: (String) -> Unit = {},
        onFile: (File) -> Unit = {},
        onLog: (String) -> Unit = {}
    ): ServerSocket {
        if (!CapabilityGuard.isOn("cross_device")) {
            throw IllegalStateException("跨设备互联能力卡已关闭（CapabilityGuard: cross_device）")
        }
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress("0.0.0.0", port))
        saveDir.mkdirs()
        thread(name = "shadow-lan-share", isDaemon = true) {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching { handleClient(client, token, saveDir, onClipboard, onFile, onLog) }
                        .onFailure { onLog("传输失败：${it.message ?: it.javaClass.simpleName}") }
                        .also { runCatching { client.close() } }
                }
            }
        }
        return ss
    }

    private fun handleClient(
        socket: Socket,
        token: String,
        saveDir: File,
        onClipboard: (String) -> Unit,
        onFile: (File) -> Unit,
        onLog: (String) -> Unit
    ) {
        socket.soTimeout = 8000
        val ins = socket.getInputStream()
        val line = readHeaderLine(ins) ?: return
        val parts = line.split('|')
        if (parts.size < 4 || parts[0] != "SHADOW" || parts[1] != token) {
            onLog("拒绝非法连接：令牌不匹配")
            return
        }
        when (parts[2]) {
            "CLIP" -> {
                val len = parts.getOrNull(3)?.toIntOrNull()?.coerceIn(0, 512 * 1024) ?: return
                val text = String(readExact(ins, len), Charsets.UTF_8)
                onClipboard(text)
                onLog("收到剪贴板 ${text.length} 字")
            }
            "FILE" -> {
                if (parts.size < 6) return
                val name = File(parts[3]).name.ifBlank { "received.bin" }
                val size = parts[4].toLongOrNull()?.coerceIn(0, 2L * 1024 * 1024 * 1024) ?: return
                val expectSha = parts[5]
                val target = File(saveDir, name)
                val md = MessageDigest.getInstance("SHA-256")
                FileOutputStream(target).use { out ->
                    var left = size
                    val buf = ByteArray(64 * 1024)
                    while (left > 0) {
                        val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        left -= n
                    }
                }
                val actual = md.digest().joinToString("") { "%02x".format(it) }
                if (actual == expectSha) {
                    onFile(target)
                    onLog("收到文件 $name（${size} 字节，SHA-256 校验通过）")
                } else {
                    target.delete()
                    onLog("文件 $name 校验失败，已丢弃")
                }
            }
        }
    }

    private fun readHeaderLine(ins: InputStream): String? {
        val buf = ArrayList<Byte>(128)
        while (buf.size < 1024) {
            val b = ins.read()
            if (b < 0) return null
            if (b == '\n'.code) return String(buf.toByteArray(), Charsets.UTF_8).trimEnd('\r')
            buf.add(b.toByte())
        }
        return null
    }

    private fun readExact(ins: InputStream, len: Int): ByteArray {
        val out = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = ins.read(out, off, len - off)
            if (n < 0) break
            off += n
        }
        return if (off == len) out else out.copyOf(off)
    }

    /** 立即测试：本地回环真实发文件 + 剪贴板，验证完整 Socket 链路。 */
    fun selfTest(context: Context? = null): Pair<Boolean, String> {
        val dir = context?.cacheDir?.let { File(it, "lan_share_probe") }
            ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp", "lan_share_probe")
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") { dir.mkdirs() }
        val token = "probe-" + System.nanoTime()
        val payload = "shadow-lan-test-${System.nanoTime()}"
        val src = File(dir, "probe_src.txt").apply { writeText(payload) }
        val save = File(dir, "recv").apply { mkdirs() }
        val latch = CountDownLatch(2)
        var gotClip = ""
        var gotFile: File? = null
        val ss = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") {
            startServer(0, token, save, { gotClip = it; latch.countDown() }, { gotFile = it; latch.countDown() })
        }.getOrNull() ?: return false to "Socket 服务启动失败"
        return try {
            val port = ss.localPort
            val okClip = sendClipboard("127.0.0.1", port, payload, token)
            val okFile = sendFile("127.0.0.1", port, src, token)
            val done = latch.await(4, TimeUnit.SECONDS)
            val fileOk = gotFile?.readText() == payload
            val ok = okClip && okFile && done && gotClip == payload && fileOk
            ok to if (ok) "回环 Socket 文件+剪贴板传输成功（端口 $port）"
            else "回环传输未完成（clip=$okClip file=$okFile done=$done）"
        } finally {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") { ss.close() }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") { src.delete() }
        }
    }
}

/** 主流程常驻入口：随 App 启动监听 8765 端口，关闭 cross_device 开关即停。 */
object LanQuickShareHub {
    @Volatile private var server: ServerSocket? = null
    @Volatile var token: String = ""
        private set
    @Volatile var lastLog: String = ""
        private set

    fun start(context: Context) {
        if (server != null || !CapabilityGuard.isOn("cross_device")) return
        token = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") {
            val s = com.shadow.allthings.core.runtimeFrom(context.applicationContext).settings
            s.deviceToken.ifBlank {
                java.security.SecureRandom().let { rnd ->
                    ByteArray(24).also { rnd.nextBytes(it) }
                        .joinToString("") { "%02x".format(it) }
                }
            }.also {
                if (s.deviceToken.isBlank()) s.deviceToken = it
            }
        }.getOrElse { "shadow-lan" }
        val saveDir = File(context.filesDir, "lan_share")
        val handler = Handler(Looper.getMainLooper())
        server = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") {
            LanQuickShare().startServer(
                port = 8765,
                token = token,
                saveDir = saveDir,
                onClipboard = { text ->
                    handler.post {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanQuickShare") {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("影子意识·局域网剪贴板", text))
                        }
                    }
                    lastLog = "已接收剪贴板"
                },
                onFile = { file -> lastLog = "已接收文件 ${file.name}" },
                onLog = { lastLog = it }
            )
        }.getOrNull()
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    fun isRunning(): Boolean = server?.isClosed == false
}
