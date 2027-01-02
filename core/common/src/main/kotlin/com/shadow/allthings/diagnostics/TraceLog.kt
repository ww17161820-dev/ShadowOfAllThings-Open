package com.shadow.allthings.diagnostics

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 最近操作轨迹的环形缓冲：只保留最近 240 条，写盘前统一脱敏。
 * 不记录任何密钥、令牌、邮箱、手机号。
 */
object TraceLog {

    private const val LIMIT = 240
    private const val MAX_DETAIL = 300

    private val entries = ArrayDeque<String>(LIMIT)
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun add(category: String, detail: String) {
        val line = "${timeFormat.format(Date())} [${category}] ${redact(detail).take(MAX_DETAIL)}"
        synchronized(lock) {
            if (entries.size >= LIMIT) entries.removeFirst()
            entries.addLast(line)
        }
    }

    fun dump(): List<String> = synchronized(lock) { entries.toList() }

    fun clear() = synchronized(lock) { entries.clear() }

    /** 脱敏：密钥/令牌/Bearer/邮箱/手机号/长十六进制串。 */
    fun redact(raw: String): String {
        var text = raw
        text = text.replace(
            Regex("(?i)(token|secret|password|passwd|api[_-]?key|authorization)\\s*[:=]\\s*\\S+"),
            "$1=***"
        )
        text = text.replace(Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+"), "Bearer ***")
        text = text.replace(Regex("sk-[A-Za-z0-9_-]{10,}"), "sk-***")
        text = text.replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "***@***")
        text = text.replace(Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)"), "1**********")
        text = text.replace(Regex("\\b[0-9a-fA-F]{32,}\\b"), "***")
        return text
    }
}
