package com.shadow.allthings.link

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tailscale 网段判定与 rosbridge 帧构造/地址校验。 */
class LinkChannelTest {

    @Test
    fun `100_64_0_0_10 网段判定`() {
        assertTrue(TailscaleProbe.isTailscaleAddress("100.64.0.1"))
        assertTrue(TailscaleProbe.isTailscaleAddress("100.101.22.7"))
        assertTrue(TailscaleProbe.isTailscaleAddress("100.127.255.254"))
        assertFalse(TailscaleProbe.isTailscaleAddress("100.63.0.1"))
        assertFalse(TailscaleProbe.isTailscaleAddress("100.128.0.1"))
        assertFalse(TailscaleProbe.isTailscaleAddress("192.168.1.2"))
        assertFalse(TailscaleProbe.isTailscaleAddress("not-an-ip"))
    }

    @Test
    fun `rosbridge 地址校验`() {
        assertTrue(RosbridgeClient.isValidUrl("ws://192.168.1.20:9090"))
        assertTrue(RosbridgeClient.isValidUrl("wss://robot.local/rosbridge"))
        assertFalse(RosbridgeClient.isValidUrl("http://192.168.1.20:9090"))
        assertFalse(RosbridgeClient.isValidUrl("192.168.1.20:9090"))
    }

    @Test
    fun `publish 帧符合 rosbridge 协议`() {
        val frame = JSONObject(RosbridgeClient.publishFrame("/cmd_vel", JSONObject().put("linear", 1)))
        assertEquals("publish", frame.getString("op"))
        assertEquals("/cmd_vel", frame.getString("topic"))
        assertEquals(1, frame.getJSONObject("msg").getInt("linear"))
    }

    @Test
    fun `subscribe 帧带可选消息类型`() {
        val plain = JSONObject(RosbridgeClient.subscribeFrame("/shadow/heartbeat"))
        assertEquals("subscribe", plain.getString("op"))
        assertFalse(plain.has("type"))

        val typed = JSONObject(RosbridgeClient.subscribeFrame("/shadow/heartbeat", "std_msgs/String"))
        assertEquals("std_msgs/String", typed.getString("type"))
    }

    @Test
    fun `非法 JSON 消息返回 null 而不是空对象`() {
        assertNull(RosbridgeClient.parseMessage("{oops"))
        assertEquals("hi", RosbridgeClient.parseMessage("{\"data\":\"hi\"}")!!.getString("data"))
    }
}
