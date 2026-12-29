package com.shadow.allthings.life.autobiography

import java.util.Locale

/**
 * 自传隐私过滤：密码、验证码、支付、银行卡、身份证、私钥、助记词、Token 等一律在进入
 * Episode 标题/章节/摘要/检索前脱敏，绝不进入自传正文；纯本地运行。
 */
object SensitiveTextFilter {

    private val KEYWORDS = listOf(
        "支付密码", "银行卡号", "身份证号", "验证码", "密码", "银行卡", "卡号", "身份证",
        "私钥", "助记词", "支付", "转账", "汇款", "password", "passcode", "otp", "token", "bearer", "secret"
    )

    private val LONG_DIGITS = Regex("\\b\\d{12,19}\\b")

    fun containsSensitive(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        if (KEYWORDS.any { lower.contains(it) }) return true
        return LONG_DIGITS.containsMatchIn(text)
    }

    fun redact(text: String): String {
        if (text.isBlank()) return text
        var out = text
        for (kw in KEYWORDS) {
            val regex = Regex("(?i)(${Regex.escape(kw)})(\\s*(?:是|为|[:：=])?\\s*)([^\\s，。！？,;；\\n]{1,40})")
            out = regex.replace(out) { m ->
                val replacement = if (kw == "支付" || kw == "转账" || kw == "汇款") "[已脱敏交易]" else "[已脱敏]"
                "${m.groupValues[1]}${m.groupValues[2]}$replacement"
            }
        }
        out = LONG_DIGITS.replace(out, "[已脱敏号码]")
        return out
    }

    /** 对上下文 Map 做键值脱敏：只保留可安全进入自传的状态键。 */
    fun redactContext(context: Map<String, String>): Map<String, String> {
        val safeKeys = setOf(
            "battery", "batteryPercent", "network", "online", "phase", "app", "foreground",
            "reason", "blocked_by", "location", "source", "outcome", "causeEventId", "causeRelation", "goalKey", "goal"
        )
        return context.entries
            .filter { it.key.lowercase(Locale.ROOT) in safeKeys.map { k -> k.lowercase(Locale.ROOT) } }
            .associate { (k, v) ->
                val redacted = if (containsSensitive(v)) redact(v) else v
                k to redacted.take(160)
            }
    }
}
