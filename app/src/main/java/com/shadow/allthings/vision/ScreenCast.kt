package com.shadow.allthings.vision

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * 隐形虚拟屏：把已经授权的 MediaProjection 画面，连续镜像进 ImageReader，
 * 再以 MJPEG 推到局域网 —— 手机本身不弹第二个窗口，屏幕上不露出任何"正在投屏"的界面元素。
 *
 * 与 scrcpy 的区别（必须说清）：
 * · scrcpy 靠 adb + shell 端 SurfaceControl，需要数据线或无线调试；
 * · 这里走系统公开的 MediaProjection，只需要用户点一次授权，但**只能看，不能反向注入触控**。
 *   要反向控制请用无障碍工具箱（tap / swipe / text），那条链路是另一套。
 */
object ScreenCast {

    private const val TAG = "ScreenCast"
    private const val BOUNDARY = "shadowframe"
    private const val MAX_CLIENTS = 3

    @Volatile
    private var running = false

    @Volatile
    var port: Int = 0
        private set

    /** 局域网配对码（6 位数字）：没有它连不上，防同网段陌生人偷看屏幕。 */
    @Volatile
    var pairCode: String = ""
        private set

    @Volatile
    private var latest: ByteArray? = null

    private var server: ServerSocket? = null
    private var producer: Thread? = null
    private var acceptor: Thread? = null
    private var clients = 0

    val isRunning: Boolean get() = running

    fun start(preferredPort: Int = 8777): String {
        if (running) return "虚拟屏直播已在 ${address()}"
        val service = ScreenCaptureService.instance
        if (service == null || !service.isActive()) {
            return "还没拿到投屏授权：先在首页点「看屏」并在系统弹窗里允许，再回来说「虚拟屏 开」"
        }
        val socket = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") {
            ServerSocket(preferredPort, 4, InetAddress.getByName("0.0.0.0"))
        }.recoverCatching {
            ServerSocket(0, 4, InetAddress.getByName("0.0.0.0"))
        }.getOrNull() ?: return "虚拟屏启动失败：端口不可用（可能被占用）"

        server = socket
        port = socket.localPort
        running = true
        pairCode = (1..6).map { (0..9).random() }.joinToString("")

        producer = Thread({
            while (running) {
                val bitmap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { runBlocking { service.grab() } }.getOrNull()
                if (bitmap == null) {
                    Thread.sleep(300)
                    continue
                }
                val half = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") {
                    Bitmap.createScaledBitmap(
                        bitmap,
                        (bitmap.width / 2).coerceAtLeast(2),
                        (bitmap.height / 2).coerceAtLeast(2),
                        true
                    )
                }.getOrDefault(bitmap)
                val baos = ByteArrayOutputStream(96 * 1024)
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { half.compress(Bitmap.CompressFormat.JPEG, 55, baos) }
                if (half !== bitmap) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { half.recycle() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { bitmap.recycle() }
                latest = baos.toByteArray()
                // v3.1.1 热更新：抓帧频率实时读取，默认 5fps，可远程调到 1..30fps 立即生效
                val fps = com.shadow.allthings.debug.LiveRuntimeConfig.current().visionFps.coerceIn(1, 30)
                Thread.sleep((1000L / fps).coerceAtLeast(33L))
            }
        }, "shadow-screencast-producer").apply { isDaemon = true; start() }

        acceptor = Thread({
            while (running) {
                val client = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { socket.accept() }.getOrNull() ?: break
                if (clients >= MAX_CLIENTS) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { client.close() }
                    continue
                }
                clients++
                Thread({
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { serve(client) }
                    clients--
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { client.close() }
                }, "shadow-screencast-client").apply { isDaemon = true; start() }
            }
        }, "shadow-screencast-acceptor").apply { isDaemon = true; start() }

        Log.i(TAG, "虚拟屏直播已开：$port")
        return "虚拟屏直播已开：${address()}（同一 WiFi 下用浏览器打开，需配对码 $pairCode）"
    }

    fun stop() {
        running = false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { server?.close() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { producer?.interrupt() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") { acceptor?.interrupt() }
        server = null
        producer = null
        acceptor = null
        latest = null
        port = 0
        pairCode = ""
    }

    fun address(): String =
        if (running) "http://${lanIp()}:$port/?k=$pairCode" else "未开启"

    /** 局域网 + 配对码双重鉴权：非私有地址或码不对一律拒绝。 */
    private fun authorized(client: Socket, query: String): Boolean {
        val remote = client.inetAddress ?: return false
        if (!remote.isSiteLocalAddress && !remote.isLoopbackAddress) return false
        val code = query.split('&')
            .map { it.split('=', limit = 2) }
            .firstOrNull { it.size == 2 && it[0] == "k" }
            ?.get(1)
            .orEmpty()
        return pairCode.isNotBlank() && code == pairCode
    }

    private fun serve(client: Socket) {
        client.soTimeout = 5000
        val input = BufferedInputStream(client.getInputStream())
        val requestLine = readLine(input) ?: return
        val rawPath = requestLine.split(' ').getOrNull(1).orEmpty()
        val path = rawPath.substringBefore('?')
        val query = rawPath.substringAfter('?', "")
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
        }
        val out = client.getOutputStream()
        if (!path.startsWith("/favicon") && !authorized(client, query)) {
            val body = "<html><body style='background:#000;color:#f66;font-family:sans-serif'>" +
                "<h3>需要配对码</h3><p>请在手机「虚拟屏」提示里读取 6 位配对码，" +
                "并访问 http://&lt;手机IP&gt;:$port/?k=配对码</p></body></html>"
            val bytes = body.toByteArray(Charsets.UTF_8)
            out.write(
                ("HTTP/1.1 401 Unauthorized\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
            )
            out.write(bytes)
            out.flush()
            return
        }
        when (path) {
            "/stream", "/mjpeg" -> stream(out)
            else -> {
                val html = """
                    <!DOCTYPE html><html><head><meta charset="utf-8">
                    <meta name="viewport" content="width=device-width,initial-scale=1">
                    <title>影子意识 · 隐形虚拟屏</title>
                    <style>html,body{margin:0;background:#000;color:#888;font-family:sans-serif}
                    img{width:100%;display:block}div{padding:6px 10px;font-size:12px}</style>
                    </head><body>
                    <div>影子意识 · 虚拟屏（MJPEG，5fps，仅供查看 · 已配对）</div>
                    <img src="/stream?k=$pairCode" alt="等待画面…">
                    </body></html>
                """.trimIndent()
                val bytes = html.toByteArray(Charsets.UTF_8)
                val head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.UTF_8))
                out.write(bytes)
                out.flush()
            }
        }
    }

    private fun stream(out: OutputStream) {
        val head = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.flush()
        while (running) {
            val frame = latest
            if (frame == null || frame.isEmpty()) {
                Thread.sleep(120)
                continue
            }
            val part = "--$BOUNDARY\r\nContent-Type: image/jpeg\r\n" +
                "Content-Length: ${frame.size}\r\n\r\n"
            out.write(part.toByteArray(Charsets.UTF_8))
            out.write(frame)
            out.write("\r\n".toByteArray(Charsets.UTF_8))
            out.flush()
            Thread.sleep(180)
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    /** 取本机局域网 IPv4，让同一 WiFi 下的电脑/平板能直接打开。 */
    fun lanIp(): String {
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCast") {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .flatMap { it.inetAddresses.asSequence() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress && !it.isLoopbackAddress }
                ?.hostAddress
        }.getOrNull() ?: "127.0.0.1"
    }
}
