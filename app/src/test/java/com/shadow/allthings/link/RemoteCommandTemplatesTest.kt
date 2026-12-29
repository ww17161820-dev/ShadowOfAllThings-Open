package com.shadow.allthings.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 万能连接适配器：模板渲染与三类高危判定必须确定。 */
class RemoteCommandTemplatesTest {

    @Test
    fun `七类协议模板齐全`() {
        val ids = RemoteCommandTemplates.all.map { it.id }.toSet()
        assertEquals(setOf("ssh", "powershell", "adb", "mqtt", "rosbridge", "modbus", "matter"), ids)
    }

    @Test
    fun `工业与智能家居模板可渲染默认端口`() {
        val modbus = RemoteCommandTemplates.render("modbus", "192.168.1.9", "1:03", 0, "0,10")
        assertTrue(modbus!!.contains("192.168.1.9:502"))
        val matter = RemoteCommandTemplates.render("matter", "home-iot", "MyWiFi", 0, "pass1234")
        assertTrue(matter!!.contains("MyWiFi"))
        assertTrue(matter.contains("pass1234"))
    }

    @Test
    fun `渲染填入主机端口与命令`() {
        val ssh = RemoteCommandTemplates.render("ssh", "10.0.0.5", "root", 2222, "uptime")
        assertEquals("ssh -p 2222 root@10.0.0.5 \"uptime\"", ssh)
        val mqtt = RemoteCommandTemplates.render("mqtt", "broker.local", "lamp", 1883, "{\"on\":true}")
        assertTrue(mqtt!!.contains("broker.local"))
        assertTrue(mqtt.contains("device/lamp/cmd"))
        assertNull(RemoteCommandTemplates.render("telnet", "x"))
    }

    @Test
    fun `只有转账清库与未签名接入需要确认`() {
        assertEquals(RiskLevel.NONE, RemoteCommandTemplates.requiresConfirm("adb shell dumpsys battery"))
        assertEquals(RiskLevel.TRANSFER, RemoteCommandTemplates.requiresConfirm("wallet transfer 10 usdc"))
        assertEquals(RiskLevel.WIPE, RemoteCommandTemplates.requiresConfirm("pm clear com.example.app"))
        assertEquals(RiskLevel.WIPE, RemoteCommandTemplates.requiresConfirm("DROP TABLE users"))
        assertEquals(RiskLevel.UNSIGNED, RemoteCommandTemplates.requiresConfirm("allow-unsigned install"))
        assertEquals(RiskLevel.NONE, RemoteCommandTemplates.requiresConfirm(""))
    }

    @Test
    fun `模板查找`() {
        assertNotNull(RemoteCommandTemplates.find("rosbridge"))
        assertNull(RemoteCommandTemplates.find("nope"))
    }
}
