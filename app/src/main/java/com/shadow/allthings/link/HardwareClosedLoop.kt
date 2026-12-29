package com.shadow.allthings.link

/** 硬件闭环状态机：连接 → 写入 → 回读校验 → 超时重试 → 断连重连。 */
enum class LoopState(val label: String) {
    IDLE("空闲"),
    CONNECTING("连接中"),
    READY("就绪"),
    WRITING("写入中"),
    VERIFYING("回读校验"),
    RETRYING("重试中"),
    RECONNECTING("断连重连"),
    FAILED("失败"),
    CLOSED("已关闭")
}

data class LoopEvent(
    val at: Long,
    val state: LoopState,
    val note: String
)

/** 一次闭环写入的计划：期望回读与自定义校验函数。 */
data class ClosedLoopPlan(
    val payload: String,
    val expectReadback: String? = null,
    val verify: ((sent: String, readback: String) -> Boolean)? = null
)

/** 物理/协议端口抽象：Android 桥与纯 JVM 测试共用同一状态机。 */
interface HardwareIoPort {
    val id: String
    val kind: String
    fun connect(now: Long): Boolean
    fun write(payload: String, timeoutMs: Long, now: Long): Boolean
    fun read(timeoutMs: Long, now: Long): String?
    fun reconnect(now: Long): Boolean
    fun disconnect(now: Long)
}

data class LoopPolicy(
    val maxRetries: Int = 2,
    val timeoutMs: Long = 1500L,
    val verifyReadback: Boolean = true,
    val reconnectOnFailure: Boolean = true
)

data class ClosedLoopResult(
    val ok: Boolean,
    val state: LoopState,
    val attempts: Int,
    val reconnectCount: Int,
    val sent: String,
    val readback: String?,
    val verified: Boolean,
    val timedOut: Boolean,
    val events: List<LoopEvent>,
    val note: String
)

/**
 * 硬件闭环执行器：所有硬件写操作统一走
 * 「确保连接 → 写入 → 写后回读校验 → 不匹配/超时重试 → 断连重连」状态机，
 * 任何一步失败都如实报告，绝不假装写入成功。
 */
class HardwareClosedLoop(
    private val port: HardwareIoPort,
    private val policy: LoopPolicy = LoopPolicy(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onEvent: ((LoopEvent) -> Unit)? = null
) {
    @Volatile
    var state: LoopState = LoopState.IDLE
        private set

    private val events = ArrayList<LoopEvent>()

    @Synchronized
    fun execute(plan: ClosedLoopPlan): ClosedLoopResult {
        events.clear()
        var attempts = 0
        var reconnectCount = 0
        var timedOut = false
        var lastReadback: String? = null
        var lastState = LoopState.IDLE

        fun transition(next: LoopState, note: String) {
            state = next
            lastState = next
            val ev = LoopEvent(clock(), next, note)
            events.add(ev)
            runCatching { onEvent?.invoke(ev) }
        }

        // 1) 确保连接（未连接先连接，已失败先重连）
        if (state == LoopState.IDLE || state == LoopState.CLOSED || state == LoopState.FAILED) {
            transition(LoopState.CONNECTING, "连接 ${port.kind}:${port.id}")
            val connected = runCatching { port.connect(clock()) }.getOrDefault(false)
            if (!connected) {
                transition(LoopState.FAILED, "连接失败：${port.kind}:${port.id}")
                return ClosedLoopResult(
                    ok = false, state = LoopState.FAILED, attempts = 0, reconnectCount = 0,
                    sent = plan.payload, readback = null, verified = false, timedOut = false,
                    events = events.toList(), note = "连接失败：${port.kind}:${port.id} 不可达或未授权"
                )
            }
            transition(LoopState.READY, "连接成功")
        }

        val maxAttempts = policy.maxRetries.coerceAtLeast(0) + 1
        while (attempts < maxAttempts) {
            attempts++
            transition(LoopState.WRITING, "第 $attempts 次写入（${plan.payload.length} 字符）")
            val written = runCatching { port.write(plan.payload, policy.timeoutMs, clock()) }.getOrDefault(false)
            if (!written) {
                timedOut = true
                lastReadback = null
                if (attempts < maxAttempts) {
                    if (policy.reconnectOnFailure) {
                        transition(LoopState.RECONNECTING, "写入失败/超时，执行断连重连后重试")
                        val reconnected = runCatching { port.reconnect(clock()) }.getOrDefault(false)
                        reconnectCount++
                        if (!reconnected) {
                            transition(LoopState.FAILED, "重连失败")
                            return ClosedLoopResult(
                                false, LoopState.FAILED, attempts, reconnectCount, plan.payload,
                                null, false, true, events.toList(),
                                "写入超时且断连重连失败（第 $attempts 次）"
                            )
                        }
                        transition(LoopState.READY, "重连成功，准备重试")
                    } else {
                        transition(LoopState.RETRYING, "写入超时，直接重试")
                    }
                    continue
                }
                transition(LoopState.FAILED, "写入超时，重试次数耗尽")
                return ClosedLoopResult(
                    false, LoopState.FAILED, attempts, reconnectCount, plan.payload,
                    null, false, true, events.toList(),
                    "写入超时：已尝试 $attempts 次，均未得到设备确认"
                )
            }
            if (!policy.verifyReadback) {
                transition(LoopState.READY, "写入成功（未启用回读校验）")
                return ClosedLoopResult(
                    true, LoopState.READY, attempts, reconnectCount, plan.payload,
                    null, false, false, events.toList(),
                    "已写入 ${plan.payload.length} 字符（策略关闭回读校验）"
                )
            }

            // 2) 写后回读校验
            transition(LoopState.VERIFYING, "回读设备状态（超时 ${policy.timeoutMs}ms）")
            val readback = runCatching { port.read(policy.timeoutMs, clock()) }.getOrNull()
            lastReadback = readback
            if (readback == null) {
                timedOut = true
                if (attempts < maxAttempts) {
                    if (policy.reconnectOnFailure) {
                        transition(LoopState.RECONNECTING, "回读超时，执行断连重连后重试")
                        val reconnected = runCatching { port.reconnect(clock()) }.getOrDefault(false)
                        reconnectCount++
                        if (!reconnected) {
                            transition(LoopState.FAILED, "重连失败")
                            return ClosedLoopResult(
                                false, LoopState.FAILED, attempts, reconnectCount, plan.payload,
                                null, false, true, events.toList(),
                                "回读超时且断连重连失败（第 $attempts 次）"
                            )
                        }
                        transition(LoopState.READY, "重连成功，准备重试")
                    } else {
                        transition(LoopState.RETRYING, "回读超时，直接重试")
                    }
                    continue
                }
                transition(LoopState.FAILED, "回读超时，重试次数耗尽")
                return ClosedLoopResult(
                    false, LoopState.FAILED, attempts, reconnectCount, plan.payload,
                    null, false, true, events.toList(),
                    "写入后回读超时：已尝试 $attempts 次，无法确认设备状态"
                )
            }
            val verified = verifyReadback(plan, readback)
            if (verified) {
                transition(LoopState.READY, "回读校验通过：${readback.take(80)}")
                return ClosedLoopResult(
                    true, LoopState.READY, attempts, reconnectCount, plan.payload,
                    readback, true, false, events.toList(),
                    "写入并回读校验通过（第 $attempts 次，重连 $reconnectCount 次）"
                )
            }
            // 3) 回读不一致：重试（必要时重连）
            if (attempts < maxAttempts) {
                val msg = "回读不一致：${readback.take(60)}"
                if (policy.reconnectOnFailure) {
                    transition(LoopState.RECONNECTING, "$msg，断连重连后重试")
                    val reconnected = runCatching { port.reconnect(clock()) }.getOrDefault(false)
                    reconnectCount++
                    if (!reconnected) {
                        transition(LoopState.FAILED, "重连失败")
                        return ClosedLoopResult(
                            false, LoopState.FAILED, attempts, reconnectCount, plan.payload,
                            readback, false, false, events.toList(),
                            "$msg 且断连重连失败"
                        )
                    }
                    transition(LoopState.READY, "重连成功，准备重试")
                } else {
                    transition(LoopState.RETRYING, "$msg，直接重试")
                }
                continue
            }
            transition(LoopState.FAILED, "回读不一致，重试次数耗尽")
            return ClosedLoopResult(
                false, LoopState.FAILED, attempts, reconnectCount, plan.payload,
                readback, false, false, events.toList(),
                "写入后回读不一致：期望「${plan.expectReadback ?: "匹配写入内容"}」，实际「${readback.take(60)}」"
            )
        }

        return ClosedLoopResult(
            false, lastState, attempts, reconnectCount, plan.payload, lastReadback,
            false, timedOut, events.toList(), "闭环执行未完成"
        )
    }

    /** 断连并释放底层资源。 */
    @Synchronized
    fun close() {
        runCatching { port.disconnect(clock()) }
        state = LoopState.CLOSED
    }

    fun events(): List<LoopEvent> = synchronized(this) { events.toList() }

    private fun verifyReadback(plan: ClosedLoopPlan, readback: String): Boolean {
        plan.verify?.let { return it(plan.payload, readback) }
        val expected = plan.expectReadback?.trim().orEmpty()
        val rb = readback.trim()
        if (expected.isNotEmpty()) {
            return rb.contains(expected, ignoreCase = true) || expected.contains(rb, ignoreCase = true)
        }
        val sent = plan.payload.trim()
        if (sent.isEmpty()) return rb.isNotEmpty()
        return rb.contains(sent, ignoreCase = true) ||
            rb.equals("OK", ignoreCase = true) ||
            rb.startsWith("OK", ignoreCase = true) ||
            rb.startsWith("ACK", ignoreCase = true) ||
            rb.contains("DONE", ignoreCase = true)
    }
}
