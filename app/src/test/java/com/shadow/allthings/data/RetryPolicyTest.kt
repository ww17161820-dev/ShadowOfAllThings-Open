package com.shadow.allthings.data

import java.net.ConnectException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对标 MobileClaw RetryPolicy：只对瞬时故障退避重试，4xx 逻辑错与 500 立即失败。 */
class RetryPolicyTest {

    private val policy = RetryPolicy(maxAttempts = 3, baseDelayMs = 100L)

    @Test
    fun `瞬时状态码允许重试且受上限约束`() {
        listOf(429, 408, 502, 503, 504).forEach {
            assertTrue("HTTP $it 应可重试", policy.shouldRetry(it, null, 0))
            assertTrue("HTTP $it 第二次失败仍可重试", policy.shouldRetry(it, null, 1))
            assertFalse("达到上限不得再试", policy.shouldRetry(it, null, 2))
        }
    }

    @Test
    fun `逻辑错误与语义不明状态码不重试`() {
        listOf(400, 401, 403, 413, 500, 501).forEach {
            assertFalse("HTTP $it 不应重试", policy.shouldRetry(it, null, 0))
        }
    }

    @Test
    fun `超时与连接异常沿因果链识别`() {
        val wrapped = RuntimeException("io", IllegalStateException(SocketTimeoutException("timeout")))
        assertTrue(policy.shouldRetry(null, wrapped, 0))
        assertTrue(policy.shouldRetry(null, ConnectException("refused"), 1))
        assertFalse(policy.shouldRetry(null, IllegalArgumentException("bad"), 0))
    }

    @Test
    fun `线性退避与默认上限`() {
        assertEquals(100L, policy.delayMs(0))
        assertEquals(200L, policy.delayMs(1))
        val def = RetryPolicy()
        assertTrue(def.maxAttempts in 2..4)
        assertFalse(def.shouldRetry(503, null, def.maxAttempts - 1))
    }
}
