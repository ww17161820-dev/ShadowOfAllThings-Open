package com.shadow.allthings

import com.shadow.allthings.link.BleBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** BLE 里最容易被抄错的 UUID 处理：4 位短码必须补全成蓝牙基础 UUID。 */
class LinkBridgesTest {

    @Test
    fun uuidOf_expandsShortCode() {
        val uuid = BleBridge.uuidOf("2A37")
        assertEquals("00002a37-0000-1000-8000-00805f9b34fb", uuid.toString())
        assertEquals("2a37", BleBridge.short(uuid))
    }

    @Test
    fun uuidOf_keepsFullUuid() {
        val full = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
        assertEquals(UUID.fromString(full), BleBridge.uuidOf(" $full "))
        // 非基础 UUID 缩写不成立，原样返回
        assertEquals(full, BleBridge.short(UUID.fromString(full)))
    }

    @Test
    fun hexAndTextRenderBytes() {
        val bytes = byteArrayOf(0x01, 0xA5.toByte(), 0x41, 0x42)
        assertEquals("01 A5 41 42", BleBridge.hex(bytes))
        assertTrue(BleBridge.textOf(bytes).startsWith("··AB"))
    }
}
