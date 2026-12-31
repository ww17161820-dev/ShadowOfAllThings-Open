package com.shadow.allthings.data

import java.net.ConnectException
import java.net.SocketTimeoutException

/**
 * 联网重试分类：对标 MobileClaw `RetryPolicy`（Ktor 跨端点故障转移策略）。
 *
 * 边界写死，不凭感觉重试：
 * - 可重试：429 / 408 / 502 / 503 / 504，以及因果链里的 SocketTimeoutException / ConnectException；
 * - 不重试：400 / 401 / 403 / 413（逻辑错，重试只会烧额度）、500 / 501（语义不明，重试易成环）。
 * 纯数据策略，不碰网络，可在 JVM 直接单测。
 */
data class RetryPolicy(
    val maxAttempts: Int = 3,
    val baseDelayMs: Long = 120L
) {
    /** 是否值得再试一次；[attemptIndex] 从 0 起，0 表示第一次失败后是否重试。 */
    fun shouldRetry(httpCode: Int?, throwable: Throwable?, attemptIndex: Int): Boolean {
        if (attemptIndex >= maxAttempts - 1) return false
        if (httpCode != null) return httpCode in RETRYABLE_HTTP_CODES
        if (throwable != null) {
            var t: Throwable? = throwable
            while (t != null) {
                if (t is SocketTimeoutException || t is ConnectException) return true
                t = t.cause
            }
        }
        return false
    }

    /** 线性退避：第 1 次失败等 baseDelayMs，第 2 次等 2 倍，避免瞬时打爆对端。 */
    fun delayMs(attemptIndex: Int): Long = baseDelayMs * (attemptIndex + 1).coerceAtLeast(1)

    companion object {
        val RETRYABLE_HTTP_CODES: Set<Int> = setOf(429, 408, 502, 503, 504)
    }
}
