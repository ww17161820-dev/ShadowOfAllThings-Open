package com.shadow.allthings.link

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Modbus TCP 纯手写客户端（功能码 3/4 读寄存器、6 写单寄存器、16 写多寄存器）。
 * 零第三方依赖，使用标准 MBAP 头 + CRC16（用于报文自检与串口桥复用）。
 */
object ModbusCrc {
    /** Modbus RTU CRC16：多项式 0xA001，初始 0xFFFF，返回 16 位值。 */
    fun crc16(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }

    /** 把 CRC 低字节在前、高字节在后追加到帧尾。 */
    fun appendCrc(frame: ByteArray): ByteArray {
        val crc = crc16(frame)
        return frame + byteArrayOf((crc and 0xFF).toByte(), ((crc ushr 8) and 0xFF).toByte())
    }

    fun verify(frame: ByteArray): Boolean {
        if (frame.size < 4) return false
        val crc = crc16(frame, 0, frame.size - 2)
        val lo = frame[frame.size - 2].toInt() and 0xFF
        val hi = frame[frame.size - 1].toInt() and 0xFF
        return crc == (lo or (hi shl 8))
    }
}

data class ModbusReply(
    val unitId: Int,
    val function: Int,
    val registers: List<Int> = emptyList(),
    val raw: ByteArray
) {
    /** 从读取响应里按大端拼 16 位/32 位值。 */
    fun uint16(index: Int): Int = registers.getOrElse(index) { 0 } and 0xFFFF

    fun int16(index: Int): Int {
        val v = uint16(index)
        return if (v >= 0x8000) v - 0x10000 else v
    }

    fun uint32(index: Int): Long =
        (uint16(index).toLong() shl 16) or uint16(index + 1).toLong()
}

/**
 * 真实 TCP 连接与收发；调用方必须显式 connect，所有失败以异常或 null 回传，不伪造成功。
 */
class ModbusTcpClient(
    initialHost: String = "",
    initialPort: Int = 502,
    initialUnitId: Int = 1,
    private val timeoutMs: Int = 2000
) {
    var host: String = initialHost
        private set
    var port: Int = initialPort
        private set
    var unitId: Int = initialUnitId.coerceIn(1, 247)
        private set

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null
    private var transaction: Int = 0

    val isConnected: Boolean get() = socket?.let { it.isConnected && !it.isClosed } ?: false

    fun connect(host: String = this.host, port: Int = this.port, unitId: Int = this.unitId, timeoutMs: Int = this.timeoutMs): Boolean {
        close()
        this.host = host.trim()
        this.port = port.coerceIn(1, 65535)
        this.unitId = unitId.coerceIn(1, 247)
        return runCatching {
            val s = Socket()
            s.connect(InetSocketAddress(this.host, this.port), timeoutMs)
            s.soTimeout = timeoutMs
            socket = s
            input = DataInputStream(s.getInputStream())
            output = DataOutputStream(s.getOutputStream())
            true
        }.getOrDefault(false)
    }

    fun close() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        input = null
        output = null
        socket = null
    }

    fun reconnect(): Boolean = connect(host, port, unitId, timeoutMs)

    fun readHoldingRegisters(startAddress: Int, count: Int): ModbusReply? =
        readRegisters(3, startAddress, count)

    fun readInputRegisters(startAddress: Int, count: Int): ModbusReply? =
        readRegisters(4, startAddress, count)

    private fun readRegisters(function: Int, startAddress: Int, count: Int): ModbusReply? {
        if (count !in 1..125 || startAddress !in 0..65535) return null
        val pdu = byteArrayOf(
            function.toByte(),
            (startAddress ushr 8).toByte(), (startAddress and 0xFF).toByte(),
            (count ushr 8).toByte(), (count and 0xFF).toByte()
        )
        val reply = request(pdu) ?: return null
        if (reply.size < 3) return null
        val respFn = reply[0].toInt() and 0xFF
        if (respFn and 0x80 != 0) return null
        val byteCount = reply[1].toInt() and 0xFF
        if (byteCount != count * 2 || reply.size < 2 + byteCount) return null
        val regs = ArrayList<Int>(count)
        for (i in 0 until count) {
            val hi = reply[2 + i * 2].toInt() and 0xFF
            val lo = reply[3 + i * 2].toInt() and 0xFF
            regs.add((hi shl 8) or lo)
        }
        return ModbusReply(unitId, respFn, regs, reply)
    }

    fun writeSingleRegister(address: Int, value: Int): ModbusReply? {
        if (address !in 0..65535) return null
        val pdu = byteArrayOf(
            6, (address ushr 8).toByte(), (address and 0xFF).toByte(),
            (value ushr 8).toByte(), (value and 0xFF).toByte()
        )
        val reply = request(pdu) ?: return null
        if (reply.size < 5) return null
        val respFn = reply[0].toInt() and 0xFF
        if (respFn != 6) return null
        val reg = ((reply[3].toInt() and 0xFF) shl 8) or (reply[4].toInt() and 0xFF)
        return ModbusReply(unitId, respFn, listOf(reg), reply)
    }

    fun writeMultipleRegisters(startAddress: Int, values: List<Int>): ModbusReply? {
        if (values.isEmpty() || values.size > 123 || startAddress !in 0..65535) return null
        val count = values.size
        val body = ByteArray(6 + count * 2)
        body[0] = 16
        body[1] = (startAddress ushr 8).toByte()
        body[2] = (startAddress and 0xFF).toByte()
        body[3] = (count ushr 8).toByte()
        body[4] = (count and 0xFF).toByte()
        body[5] = (count * 2).toByte()
        values.forEachIndexed { i, v ->
            body[6 + i * 2] = (v ushr 8).toByte()
            body[7 + i * 2] = (v and 0xFF).toByte()
        }
        val reply = request(body) ?: return null
        if (reply.size < 5) return null
        val respFn = reply[0].toInt() and 0xFF
        if (respFn != 16) return null
        val reg = ((reply[3].toInt() and 0xFF) shl 8) or (reply[4].toInt() and 0xFF)
        return ModbusReply(unitId, respFn, listOf(reg), reply)
    }

    private fun request(pdu: ByteArray): ByteArray? {
        val out = output ?: return null
        val inp = input ?: return null
        return runCatching {
            val tx = ((++transaction) and 0xFFFF)
            val length = pdu.size + 1
            val frame = ByteArray(7 + pdu.size)
            frame[0] = (tx ushr 8).toByte()
            frame[1] = (tx and 0xFF).toByte()
            frame[2] = 0
            frame[3] = 0
            frame[4] = (length ushr 8).toByte()
            frame[5] = (length and 0xFF).toByte()
            frame[6] = unitId.toByte()
            System.arraycopy(pdu, 0, frame, 7, pdu.size)
            out.write(frame)
            out.flush()
            val header = ByteArray(7)
            inp.readFully(header)
            val respLen = ((header[4].toInt() and 0xFF) shl 8) or (header[5].toInt() and 0xFF)
            if (respLen < 2 || respLen > 260) return@runCatching null
            val body = ByteArray(respLen - 1)
            inp.readFully(body)
            body
        }.getOrNull()
    }

    companion object {
        /** 纯报文构造，便于单测与串口转 RTU 时复用。 */
        fun buildReadPdu(function: Int, startAddress: Int, count: Int): ByteArray = byteArrayOf(
            function.toByte(),
            (startAddress ushr 8).toByte(), (startAddress and 0xFF).toByte(),
            (count ushr 8).toByte(), (count and 0xFF).toByte()
        )

        fun buildRtuFrame(unitId: Int, pdu: ByteArray): ByteArray =
            ModbusCrc.appendCrc(byteArrayOf(unitId.toByte()) + pdu)
    }
}
