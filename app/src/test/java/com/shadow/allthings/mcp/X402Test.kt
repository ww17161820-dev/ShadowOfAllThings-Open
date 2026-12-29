package com.shadow.allthings.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * x402 / AP2 报价与收据校验的硬约束：
 * 没钱包 = 未结算；缺凭据 = 待支付；nonce/金额/地址/过期/签名任何一项不符都必须拒绝。
 */
class X402Test {

    private val wallet = "0xShadowWallet0001"

    private fun quote(price: String = "0.002") =
        X402.quote(price, wallet, "mcp://8787/tools", ttlMs = 300_000L, now = 1_000_000L)

    private fun receiptJson(
        nonce: String,
        amount: String,
        payTo: String,
        signature: String = "0xsig"
    ): String {
        val body = JSONObject()
            .put("nonce", nonce)
            .put("amount", amount)
            .put("payTo", payTo)
            .put("payer", "0xPayer")
            .put("signature", signature)
            .toString()
        return Base64.getEncoder().encodeToString(body.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun `没配置钱包一律判为未结算`() {
        val noWallet = X402.quote("0.002", "", "mcp://8787/tools", now = 1_000_000L)
        val verdict = X402.verify(X402.receipt(noWallet, "0xPayer", "0xsig"), noWallet, now = 1_000_001L)
        assertFalse(verdict.settled)
        assertTrue(verdict.pending)
        assertTrue(verdict.reason.contains("未配置收款钱包"))
    }

    @Test
    fun `缺少支付凭据是待支付而不是成交`() {
        val verdict = X402.verify(null, quote(), now = 1_000_001L)
        assertFalse(verdict.settled)
        assertTrue(verdict.pending)
        assertTrue(verdict.reason.contains(X402.HEADER))
    }

    @Test
    fun `合法收据通过结构校验`() {
        val q = quote()
        val verdict = X402.verify(X402.receipt(q, "0xPayer", "0xsig"), q, now = 1_000_001L)
        assertTrue(verdict.settled)
        assertTrue(verdict.reason.contains("未做链上核验"))
    }

    @Test
    fun `nonce 不匹配必须拒绝`() {
        val q = quote()
        val other = quote()
        val verdict = X402.verify(X402.receipt(other, "0xPayer", "0xsig"), q, now = 1_000_001L)
        assertFalse(verdict.settled)
        assertTrue(verdict.reason.contains("nonce"))
    }

    @Test
    fun `金额低于报价必须拒绝`() {
        val q = quote("0.01")
        val receipt = receiptJson(q.nonce, "0.001", q.payTo)
        val verdict = X402.verify(receipt, q, now = 1_000_001L)
        assertFalse(verdict.settled)
        assertTrue(verdict.reason.contains("低于报价"))
    }

    @Test
    fun `收款地址不一致必须拒绝`() {
        val q = quote()
        val verdict = X402.verify(receiptJson(q.nonce, q.amount, "0xOther"), q, now = 1_000_001L)
        assertFalse(verdict.settled)
        assertTrue(verdict.reason.contains("收款地址"))
    }

    @Test
    fun `过期报价必须拒绝`() {
        val q = quote()
        val verdict = X402.verify(X402.receipt(q, "0xPayer", "0xsig"), q, now = q.expiresAt + 1)
        assertFalse(verdict.settled)
        assertTrue(verdict.reason.contains("过期"))
    }

    @Test
    fun `缺少签名必须拒绝`() {
        val q = quote()
        val verdict = X402.verify(receiptJson(q.nonce, q.amount, q.payTo, signature = ""), q, now = 1_000_001L)
        assertFalse(verdict.settled)
        assertTrue(verdict.reason.contains("签名"))
    }

    @Test
    fun `不是 Base64 JSON 的凭据必须拒绝`() {
        val verdict = X402.verify("not-a-receipt", quote(), now = 1_000_001L)
        assertFalse(verdict.settled)
        assertTrue(verdict.reason.contains("无法解析"))
    }

    @Test
    fun `402 报价体同时包含 x402 与 AP2 字段`() {
        val body = JSONObject(X402.challenge(quote()))
        assertEquals(1, body.getInt("x402Version"))
        val accept = body.getJSONArray("accepts").getJSONObject(0)
        assertEquals("exact", accept.getString("scheme"))
        assertEquals("0.002", accept.getString("maxAmountRequired"))
        assertEquals("ap2.offer", body.getJSONObject("ap2").getString("@type"))
    }

    @Test
    fun `金额会被规范化`() {
        assertEquals("0.002", X402.normalizeAmount(" 0.0020 "))
        assertEquals("1", X402.normalizeAmount("1.000"))
    }
}
