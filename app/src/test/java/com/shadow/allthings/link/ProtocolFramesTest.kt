package com.shadow.allthings.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 协议帧：字节必须精确，错一个字节对端就会当垃圾丢掉。 */
class ProtocolFramesTest {

    @Test
    fun `Modbus 读保持寄存器组帧精确`() {
        val frame = ProtocolFrames.modbusReadHolding(unitId = 1, start = 0, count = 4, txId = 1)
        assertArrayEquals(
            byteArrayOf(0, 1, 0, 0, 0, 6, 1, 3, 0, 0, 0, 4),
            frame
        )
    }

    @Test
    fun `Modbus 响应解析成寄存器值`() {
        val resp = ByteArray(13).also {
            it[5] = 7; it[6] = 1; it[7] = 3; it[8] = 4
            it[9] = 0; it[10] = 100; it[11] = 1; it[12] = 44
        }
        assertArrayEquals(intArrayOf(100, 300), ProtocolFrames.parseModbus(resp))
    }

    @Test
    fun `Modbus 异常帧与短帧返回空`() {
        assertNull(ProtocolFrames.parseModbus(ByteArray(4)))
        val exception = ByteArray(11).also { it[7] = (3 or 0x80).toByte(); it[8] = 2 }
        assertNull(ProtocolFrames.parseModbus(exception))
    }

    @Test
    fun `ADB CNXN 头可被识别`() {
        val packet = ProtocolFrames.adbCnxn("host::features=shell_v2")
        assertEquals(0x43, packet[0].toInt() and 0xFF) // 'C'
        assertEquals(0x4E, packet[1].toInt() and 0xFF) // 'N'
        assertEquals("CNXN", ProtocolFrames.adbCommandName(packet))
    }

    @Test
    fun `SSH 版本串判定`() {
        assertTrue(ProtocolFrames.sshBannerOk("SSH-2.0-OpenSSH_9.6"))
        assertTrue(ProtocolFrames.sshBannerOk("SSH-1.99-dropbear"))
        assertFalse(ProtocolFrames.sshBannerOk("HTTP/1.1 400 Bad Request"))
        assertFalse(ProtocolFrames.sshBannerOk(""))
    }
}
