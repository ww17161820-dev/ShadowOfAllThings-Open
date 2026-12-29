package com.shadow.allthings.mcp

import org.json.JSONObject
import java.math.BigDecimal
import java.security.SecureRandom
import java.util.Base64

/**
 * x402 / AP2 报价协商与收据校验（纯逻辑，可单测）。
 *
 * 真实边界，写清楚不糊弄：
 *  - 本类只负责 **HTTP 402 报价协商**（challenge）与 **收据结构校验**（nonce 绑定、
 *    金额不低于报价、收款地址一致、未过期、签名存在）；
 *  - 不做链上核验：没有配置钱包 / RPC 时一律判为「未结算」，绝不把"收据格式对"
 *    说成"钱已到账"；
 *  - 不托管资金、不代签名、不生成任何交易。
 *
 * 收据格式（X-PAYMENT 头，Base64(JSON)）：
 *   { "nonce": "...", "amount": "0.002", "payTo": "0x...", "payer": "0x...", "signature": "..." }
 */
object X402 {

    const val HEADER = "X-PAYMENT"
    const val NETWORK = "eip155:8453"

    data class Quote(
        val amount: String,
        val currency: String,
        val payTo: String,
        val nonce: String,
        val expiresAt: Long,
        val resource: String,
        val network: String = NETWORK
    )

    data class Verdict(
        val settled: Boolean,
        val reason: String,
        /** true 表示"还没结算，需要付款"，用于区分"拒绝"与"待支付"。 */
        val pending: Boolean = false
    )

    fun newNonce(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(12)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun quote(
        price: String,
        wallet: String,
        resource: String,
        ttlMs: Long = 5 * 60 * 1000L,
        now: Long = System.currentTimeMillis()
    ): Quote = Quote(
        amount = normalizeAmount(price),
        currency = "USDC",
        payTo = wallet.trim(),
        nonce = newNonce(),
        expiresAt = now + ttlMs.coerceIn(30_000L, 60 * 60 * 1000L),
        resource = resource
    )

    /** 402 响应体：同时给出 x402 accepts 与 AP2 报价字段。 */
    fun challenge(quote: Quote): String = JSONObject()
        .put("x402Version", 1)
        .put(
            "accepts", org.json.JSONArray().put(
                JSONObject()
                    .put("scheme", "exact")
                    .put("network", quote.network)
                    .put("maxAmountRequired", quote.amount)
                    .put("asset", quote.currency)
                    .put("payTo", quote.payTo)
                    .put("resource", quote.resource)
                    .put("nonce", quote.nonce)
                    .put("expiresAt", quote.expiresAt)
            )
        )
        .put(
            "ap2", JSONObject()
                .put("@type", "ap2.offer")
                .put("amount", quote.amount)
                .put("currency", quote.currency)
                .put("merchant", quote.payTo)
                .put("resource", quote.resource)
                .put("nonce", quote.nonce)
        )
        .toString()

    /** 生成一张待签收据（仅用于自测/对端联调，不涉及真实转账）。 */
    fun receipt(quote: Quote, payer: String, signature: String): String =
        Base64.getEncoder().encodeToString(
            JSONObject()
                .put("nonce", quote.nonce)
                .put("amount", quote.amount)
                .put("payTo", quote.payTo)
                .put("payer", payer)
                .put("signature", signature)
                .toString()
                .toByteArray(Charsets.UTF_8)
        )

    /**
     * 校验收据。只有在「配置了收款钱包 + 收据结构与报价完全绑定 + 未过期」时才判 settled，
     * 并在 reason 里明确写出"未做链上核验"，避免把格式校验当成到账。
     */
    fun verify(header: String?, quote: Quote, now: Long = System.currentTimeMillis()): Verdict {
        if (quote.payTo.isBlank()) {
            return Verdict(false, "未配置收款钱包：本次调用按「未结算」处理，不伪装成交", pending = true)
        }
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) {
            return Verdict(false, "缺少 $HEADER 支付凭据：请按 402 报价完成支付后重试", pending = true)
        }
        val json = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("X402") {
            JSONObject(String(Base64.getDecoder().decode(raw), Charsets.UTF_8))
        }.getOrNull() ?: return Verdict(false, "支付凭据无法解析（不是合法 Base64 JSON）")

        if (now > quote.expiresAt) return Verdict(false, "报价已过期，请重新获取 402 报价", pending = true)

        val nonce = json.optString("nonce")
        if (nonce != quote.nonce) return Verdict(false, "凭据 nonce 与本次报价不匹配")

        val payTo = json.optString("payTo")
        if (!payTo.equals(quote.payTo, ignoreCase = true)) {
            return Verdict(false, "收款地址不一致：凭据付给 $payTo，报价要求 ${quote.payTo}")
        }

        val amount = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("X402") { BigDecimal(json.optString("amount")) }.getOrNull()
            ?: return Verdict(false, "凭据金额无法解析")
        val floor = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("X402") { BigDecimal(quote.amount) }.getOrElse { BigDecimal.ZERO }
        if (amount < floor) return Verdict(false, "凭据金额 ${amount.toPlainString()} 低于报价 ${quote.amount}")

        val signature = json.optString("signature")
        if (signature.isBlank()) return Verdict(false, "凭据缺少签名，拒绝对待")

        return Verdict(
            true,
            "收据校验通过：nonce 绑定 / 金额 ${amount.toPlainString()} / 收款地址一致；" +
                "未做链上核验（本机无链节点）"
        )
    }

    /** 金额规范化：去掉多余空白，保留十进制。 */
    fun normalizeAmount(input: String): String {
        val value = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("X402") { BigDecimal(input.trim()) }.getOrNull() ?: BigDecimal("0.002")
        return value.stripTrailingZeros().toPlainString()
    }
}
