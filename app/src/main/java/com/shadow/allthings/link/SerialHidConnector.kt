package com.shadow.allthings.link

import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** CH9329 物理 HID 串口协议编码（键盘 0x02 / 鼠标 0x05，校验=前序字节累加低 8 位）。 */
object Ch9329Protocol {
    const val HEADER0 = 0x57
    const val HEADER1 = 0xAB
    const val ADDR = 0x00
    const val CMD_KEYBOARD = 0x02
    const val CMD_MOUSE = 0x05

    fun frame(cmd: Int, data: ByteArray, addr: Int = ADDR): ByteArray {
        val out = ByteArray(5 + data.size)
        out[0] = HEADER0.toByte()
        out[1] = HEADER1.toByte()
        out[2] = (addr and 0xFF).toByte()
        out[3] = (cmd and 0xFF).toByte()
        out[4] = (data.size and 0xFF).toByte()
        System.arraycopy(data, 0, out, 5, data.size)
        var sum = 0
        for (b in out) sum = (sum + (b.toInt() and 0xFF)) and 0xFF
        return out + byteArrayOf(sum.toByte())
    }

    /** 键盘按键帧：8 字节 Boot Keyboard 报告。 */
    fun keyboardReport(modifier: Int, keycode: Int): ByteArray =
        byteArrayOf((modifier and 0xFF).toByte(), 0, (keycode and 0xFF).toByte(), 0, 0, 0, 0, 0)

    fun releaseFrame(addr: Int = ADDR): ByteArray = frame(CMD_KEYBOARD, ByteArray(8), addr)

    /** 逐字符生成「按下 + 释放」帧；不支持字符跳过，返回真实帧数。 */
    fun encodeKeyboardText(text: String, addr: Int = ADDR): List<ByteArray> {
        val frames = ArrayList<ByteArray>()
        for (ch in text) {
            val mapped = asciiToHid(ch) ?: continue
            frames.add(frame(CMD_KEYBOARD, keyboardReport(mapped.first, mapped.second), addr))
            frames.add(releaseFrame(addr))
        }
        return frames
    }

    /** 鼠标相对移动帧：data=[0x01, buttons, dx, dy, wheel]。 */
    fun encodeMouse(dx: Int, dy: Int, buttons: Int = 0, addr: Int = ADDR): ByteArray {
        val data = byteArrayOf(
            0x01,
            (buttons and 0x07).toByte(),
            dx.coerceIn(-127, 127).toByte(),
            dy.coerceIn(-127, 127).toByte(),
            0
        )
        return frame(CMD_MOUSE, data, addr)
    }

    fun checksum(frame: ByteArray): Int {
        if (frame.size < 6) return -1
        var sum = 0
        for (i in 0 until frame.size - 1) sum = (sum + (frame[i].toInt() and 0xFF)) and 0xFF
        return sum
    }

    fun verify(frame: ByteArray): Boolean {
        if (frame.size < 6) return false
        if ((frame[0].toInt() and 0xFF) != HEADER0 || (frame[1].toInt() and 0xFF) != HEADER1) return false
        val len = frame[4].toInt() and 0xFF
        if (frame.size != 5 + len + 1) return false
        return (frame[frame.size - 1].toInt() and 0xFF) == checksum(frame)
    }

    fun asciiToHid(ch: Char): Pair<Int, Int>? = when (ch) {
        in 'a'..'z' -> 0 to (0x04 + (ch - 'a'))
        in 'A'..'Z' -> 0x02 to (0x04 + (ch - 'A'))
        in '1'..'9' -> 0 to (0x1E + (ch - '1'))
        '0' -> 0 to 0x27
        ' ' -> 0 to 0x2C
        '\n' -> 0 to 0x28
        '\t' -> 0 to 0x2B
        '-' -> 0 to 0x2D
        '=' -> 0 to 0x2E
        '[' -> 0 to 0x2F
        ']' -> 0 to 0x30
        '\\' -> 0 to 0x31
        ';' -> 0 to 0x33
        '\'' -> 0 to 0x34
        '`' -> 0 to 0x35
        ',' -> 0 to 0x36
        '.' -> 0 to 0x37
        '/' -> 0 to 0x38
        '!' -> 0x02 to 0x1E
        '@' -> 0x02 to 0x1F
        '#' -> 0x02 to 0x20
        '$' -> 0x02 to 0x21
        '%' -> 0x02 to 0x22
        '^' -> 0x02 to 0x23
        '&' -> 0x02 to 0x24
        '*' -> 0x02 to 0x25
        '(' -> 0x02 to 0x26
        ')' -> 0x02 to 0x27
        '_' -> 0x02 to 0x2D
        '+' -> 0x02 to 0x2E
        ':' -> 0x02 to 0x33
        '"' -> 0x02 to 0x34
        '?' -> 0x02 to 0x38
        '~' -> 0x02 to 0x35
        '<' -> 0x02 to 0x36
        '>' -> 0x02 to 0x37
        '|' -> 0x02 to 0x31
        else -> null
    }
}

/** ESP32-S3 物理 HID 串口行协议：文本与鼠标移动均以 \n 结尾，设备回 OK/ACK。 */
object Esp32S3HidProtocol {
    fun encodeText(text: String): ByteArray = "HID:TEXT:$text\n".toByteArray(Charsets.UTF_8)

    fun encodeMouse(dx: Int, dy: Int, buttons: Int = 0): ByteArray =
        "HID:MOUSE:${dx.coerceIn(-127, 127)},${dy.coerceIn(-127, 127)},${buttons and 0x07}\n"
            .toByteArray(Charsets.UTF_8)

    fun encodeKey(keycode: Int, modifier: Int = 0): ByteArray =
        "HID:KEY:$modifier,$keycode\n".toByteArray(Charsets.UTF_8)

    fun isAck(text: String): Boolean {
        val t = text.trim()
        return t.equals("OK", true) || t.startsWith("ACK", true) || t.startsWith("DONE", true)
    }
}

/** 串口底层传输抽象：TCP 网关、USB CDC、蓝牙 SPP 都实现同一接口。 */
interface SerialHidTransport {
    fun connect(): Boolean
    fun write(bytes: ByteArray): Boolean
    fun read(timeoutMs: Long): ByteArray?
    fun close()
}

/** 通过 TCP 连接串口网关（如 ESP32-S3 / CH9329 的 WiFi/以太网串口透传）。 */
class TcpSerialTransport(
    private val host: String,
    private val port: Int,
    private val connectTimeoutMs: Int = 1500
) : SerialHidTransport {
    private var socket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null

    override fun connect(): Boolean {
        close()
        return runCatching {
            val s = Socket()
            s.connect(InetSocketAddress(host.trim(), port), connectTimeoutMs)
            s.soTimeout = connectTimeoutMs
            socket = s
            input = s.getInputStream()
            output = s.getOutputStream()
            true
        }.getOrDefault(false)
    }

    override fun write(bytes: ByteArray): Boolean {
        val out = output ?: return false
        return runCatching {
            out.write(bytes)
            out.flush()
            true
        }.getOrDefault(false)
    }

    override fun read(timeoutMs: Long): ByteArray? {
        val s = socket ?: return null
        val inp = input ?: return null
        return runCatching {
            s.soTimeout = timeoutMs.coerceIn(50L, 10_000L).toInt()
            val buf = ByteArray(512)
            val n = inp.read(buf)
            if (n <= 0) null else buf.copyOf(n)
        }.getOrNull()
    }

    override fun close() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        input = null
        output = null
        socket = null
    }
}

enum class SerialHidProtocol(val label: String) { CH9329("CH9329"), ESP32_S3("ESP32-S3") }

/**
 * CH9329 / ESP32-S3 物理 HID 串口连接器：真实编码并写入串口，再回读设备应答；
 * 断连重连、超时重试与回读校验由 [HardwareClosedLoop] 统一驱动。
 */
class SerialHidConnector(
    private val transport: SerialHidTransport,
    val protocol: SerialHidProtocol = SerialHidProtocol.CH9329,
    private val address: Int = Ch9329Protocol.ADDR
) : HardwareIoPort {
    override val id: String = "serial_hid:${protocol.name.lowercase()}"
    override val kind: String = "serial_hid"

    @Volatile
    var connected: Boolean = false
        private set

    override fun connect(now: Long): Boolean {
        connected = runCatching { transport.connect() }.getOrDefault(false)
        return connected
    }

    override fun write(payload: String, timeoutMs: Long, now: Long): Boolean {
        val bytes = when (protocol) {
            SerialHidProtocol.CH9329 -> {
                val frames = Ch9329Protocol.encodeKeyboardText(payload, address)
                if (frames.isEmpty()) return false
                frames.fold(ByteArray(0)) { acc, f -> acc + f }
            }
            SerialHidProtocol.ESP32_S3 -> Esp32S3HidProtocol.encodeText(payload)
        }
        return runCatching { transport.write(bytes) }.getOrDefault(false)
    }

    fun writeMouse(dx: Int, dy: Int, buttons: Int = 0): Boolean {
        val bytes = when (protocol) {
            SerialHidProtocol.CH9329 -> Ch9329Protocol.encodeMouse(dx, dy, buttons, address)
            SerialHidProtocol.ESP32_S3 -> Esp32S3HidProtocol.encodeMouse(dx, dy, buttons)
        }
        return runCatching { transport.write(bytes) }.getOrDefault(false)
    }

    override fun read(timeoutMs: Long, now: Long): String? {
        val bytes = runCatching { transport.read(timeoutMs) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val printable = bytes.count { (it.toInt() and 0xFF) in 32..126 || it == '\n'.code.toByte() || it == '\r'.code.toByte() }
        return if (printable >= bytes.size * 0.8) String(bytes, Charsets.UTF_8).trim()
        else bytes.joinToString(" ") { "%02X".format(it) }
    }

    override fun reconnect(now: Long): Boolean {
        runCatching { transport.close() }
        connected = false
        return connect(now)
    }

    override fun disconnect(now: Long) {
        runCatching { transport.close() }
        connected = false
    }

    fun status(): String = "${protocol.label} 串口 HID：${if (connected) "已连接" else "未连接"}"
}
