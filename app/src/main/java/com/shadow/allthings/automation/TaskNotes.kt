package com.shadow.allthings.automation

/**
 * 任务记事本（对齐 Mobile-Agent-v3.5 的 Notetaker）：把屏幕上读到的验证码、订单号、
 * 金额等中间结果记下来，下一步输入框里的占位符 {验证码} / {订单号} / {金额}
 * 会自动替换成真实值，避免"跨页面复制粘贴"这类最容易断链的环节。
 *
 * 纯内存 + 纯 Kotlin，可在 JVM 单测里直接验证；每次新任务由调用方 clear()。
 */
object TaskNotes {

    private val store = LinkedHashMap<String, String>()

    private val codeRe = Regex(
        "(?:验证码|校验码|动态码|短信码|code)[^0-9]{0,8}(\\d{4,8})",
        RegexOption.IGNORE_CASE
    )
    private val orderRe = Regex(
        "(?:订单号|订单编号|单号|运单号|流水号|交易号)[^0-9A-Za-z]{0,8}([0-9A-Za-z]{6,24})"
    )
    private val priceRe = Regex(
        "(?:¥|￥|合计|应付|实付|总价|金额)\\s*([0-9]+(?:\\.[0-9]{1,2})?)"
    )

    fun clear() = store.clear()

    fun get(key: String): String? = store[key]

    fun all(): Map<String, String> = LinkedHashMap(store)

    fun size(): Int = store.size

    /** 读一段屏幕文字，抽取可复用的中间结果；返回本次新增/更新的条数。 */
    fun observe(text: String): Int {
        if (text.isBlank()) return 0
        var hit = 0
        codeRe.find(text)?.groupValues?.getOrNull(1)?.let {
            if (put("验证码", it)) hit++
        }
        orderRe.find(text)?.groupValues?.getOrNull(1)?.let {
            if (put("订单号", it)) hit++
        }
        priceRe.find(text)?.groupValues?.getOrNull(1)?.let {
            if (put("金额", it)) hit++
        }
        return hit
    }

    private fun put(key: String, value: String): Boolean {
        if (value.isBlank()) return false
        if (store[key] == value) return false
        store[key] = value
        return true
    }

    /** 把 {验证码} / {订单号} / {金额} 占位符替换成已记录的真实值；缺值则原样保留。 */
    fun resolve(template: String): String {
        if (template.isBlank()) return template
        var out = template
        store.forEach { (k, v) -> out = out.replace("{$k}", v) }
        return out
    }

    /** 供提示词/日志展示：只暴露键与是否有值，不回显验证码等敏感内容。 */
    fun summary(): String =
        if (store.isEmpty()) "暂无任务笔记"
        else store.keys.joinToString("、") { "$it=已记录" }
}
