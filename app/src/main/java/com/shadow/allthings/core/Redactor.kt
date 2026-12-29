package com.shadow.allthings.core

/**
 * 四阶求知/云端 AI 前的严格脱敏：手机号、身份证、银行卡、邮箱、密码/验证码、住址。
 */
object Redactor {

    /**
     * 2.1.1 P1-5：手机号全变体。
     * 支持 +86 / 0086 / 86 / (+86) 前缀，以及 - / 空格 / . 分隔的写法。
     */
    private val phone = Regex(
        "(?<!\\d)(?:(?:\\+?86|0086|\\(\\+86\\))[-\\s]?)?1[3-9]\\d(?:[-\\s.]?\\d{4}){2}(?!\\d)"
    )
    /** 10 位北美号段（必须带分隔符，避免误伤普通 10 位数字）。 */
    private val naPhone = Regex("(?<!\\d)(?:\\+?1[-\\s.])?\\(?\\d{3}\\)?[-\\s.]\\d{3}[-\\s.]\\d{4}(?!\\d)")
    private val idCard = Regex("(?<!\\d)[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[0-9Xx](?!\\d)")
    /** 15 位旧版身份证（无校验位），必须在银行卡之前处理。 */
    private val idCard15 = Regex("(?<!\\d)[1-9]\\d{5}(?:\\d{2})(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}(?!\\d)")
    /** 银行卡：支持空格 / 短横 / 点号分组（6222.0212.3456.7890）。 */
    private val bankCard = Regex("(?<!\\d)(?:\\d[ -.]?){16,19}(?!\\d)")
    private val email = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    /** P1：云端 API Key / GitHub Token / Bearer 令牌。 */
    private val apiKey = Regex("\\b(?:sk|ghp|gho|ghu|ghs|ghr|xox[abprs])[-_][A-Za-z0-9_-]{10,}\\b")
    /** 2.0.3：AWS Access Key ID 与 Anthropic sk-ant- 密钥（必须在通用 apiKey 之前处理）。 */
    private val awsKey = Regex("\\b(?:AKIA|ASIA|AGPA|AIDA|AROA)[0-9A-Z]{16}\\b")
    private val anthropicKey = Regex("\\bsk-ant-[A-Za-z0-9_-]{10,}\\b")
    private val bearer = Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]{8,}")
    /** P1：车牌号（含新能源 6 位与港澳学警尾字）。 */
    private val plate = Regex(
        "[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼]" +
            "[A-HJ-NP-Z][A-HJ-NP-Z0-9]{4,5}[A-HJ-NP-Z0-9挂学警港澳]"
    )
    /** P1：微信号 / QQ 号。 */
    private val wechat = Regex("(?i)(微信|weixin|wechat|vx|wx)\\s*(号|id)?\\s*[:：=]?\\s*[A-Za-z][-_A-Za-z0-9]{5,19}")
    private val qq = Regex("(?i)(qq|扣扣)\\s*(号)?\\s*[:：=]?\\s*[1-9]\\d{4,11}")
    private val secret = Regex("(?i)(密码|口令|验证码|校验码|password|passwd|otp|token)\\s*[:：=]?\\s*[A-Za-z0-9!@#$%^&*._-]{4,24}")
    private val code6 = Regex("(?<!\\d)\\d{6}(?!\\d)")
    private val address = Regex("(?i)(?:住在|地址|住址|收货地址)\\s*[:：]?\\s*[^\\n，。,;；]{4,50}")

    fun redact(input: String): String {
        if (input.isBlank()) return input
        // P1-5：先做 NFKC 归一化，把全角数字/符号/空格转半角，再做模式匹配
        val nfkc = java.text.Normalizer.normalize(input, java.text.Normalizer.Form.NFKC)
        var s = nfkc
        s = s.replace(awsKey) { "[AWS密钥]" }
        s = s.replace(anthropicKey) { "[密钥]" }
        s = s.replace(apiKey) { "[密钥]" }
        s = s.replace(bearer) { "Bearer [令牌]" }
        s = s.replace(secret) { m -> "${m.groupValues[1]}：[已脱敏]" }
        s = s.replace(idCard) { "[身份证]" }
        s = s.replace(idCard15) { "[身份证]" }
        s = s.replace(bankCard) { m ->
            val digits = m.value.filter { it.isDigit() }
            if (digits.length in 16..19) "[银行卡]" else m.value
        }
        s = s.replace(phone) { "[手机号]" }
        s = s.replace(naPhone) { "[手机号]" }
        s = s.replace(plate) { "[车牌]" }
        s = s.replace(email) { "[邮箱]" }
        s = s.replace(wechat) { "[微信号]" }
        s = s.replace(qq) { "[QQ号]" }
        s = s.replace(address) { m -> m.groupValues[0].substringBefore(":").substringBefore("：") + "：[已脱敏]" }
        // 独立 6 位数字仅在含验证码语境下脱敏，避免误伤普通数据
        if (s.contains("验证码") || s.contains("校验码") || s.contains("取件码")) {
            s = s.replace(code6) { "[验证码]" }
        }
        // 没有任何敏感内容时原样返回（NFKC 只用于匹配，不改写用户原话）
        return if (s == nfkc) input else s
    }

    fun containsSensitive(input: String): Boolean = redact(input) != input
}
