package com.shadow.allthings.security

import com.shadow.allthings.runtime.AuditFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** 外部（MCP / A2A）高危请求：必须回本机由用户指纹/密码确认。 */
data class RemoteApprovalRequest(
    val id: String,
    val source: String,
    val risk: HighRiskKind,
    val command: String,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * 远程调用本地确认代理：
 * - 同一时刻只挂起一个远程高危请求，重复请求直接拒绝；
 * - 只有本机 UI 经 SecureGate 验证后才能 approve；
 * - 超时/无人操作一律拒绝，绝不接受远程传入的 confirm=true。
 */
object LocalApprovalBroker {

    private val _pending = MutableStateFlow<RemoteApprovalRequest?>(null)
    val pending: StateFlow<RemoteApprovalRequest?> = _pending

    private val waiter = AtomicReference<CompletableDeferred<Boolean>?>(null)

    /** 默认等待用户本机确认的最长时间；可由测试调短。 */
    @Volatile
    var timeoutMs: Long = 30_000L

    suspend fun request(
        source: String,
        risk: HighRiskKind,
        command: String,
        timeoutMs: Long = this.timeoutMs
    ): Boolean {
        val request = RemoteApprovalRequest(
            id = UUID.randomUUID().toString(),
            source = source,
            risk = risk,
            command = command.take(500)
        )
        if (!_pending.compareAndSet(null, request)) {
            AuditFlow.record("remote_approval", "并发请求被拒绝", "${request.source} · ${request.risk.label}")
            return false
        }
        val deferred = CompletableDeferred<Boolean>()
        waiter.set(deferred)
        AuditFlow.record("remote_approval", "请求本机确认", "${request.source} · ${request.risk.label} · ${request.command.take(80)}")
        return try {
            val approved = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
            AuditFlow.record(
                "remote_approval",
                if (approved) "本机确认通过" else "本机拒绝或超时",
                "${request.source} · ${request.risk.label}"
            )
            approved
        } finally {
            waiter.set(null)
            _pending.compareAndSet(request, null)
        }
    }

    /** 本机 UI 在 SecureGate 验证成功后调用。 */
    fun approve(id: String): Boolean {
        val current = _pending.value ?: return false
        if (current.id != id) return false
        val ok = waiter.get()?.complete(true) == true
        if (ok) _pending.compareAndSet(current, null)
        return ok
    }

    /** 本机 UI 取消或拒绝时调用。 */
    fun deny(id: String): Boolean {
        val current = _pending.value ?: return false
        if (current.id != id) return false
        val ok = waiter.get()?.complete(false) == true
        if (ok) _pending.compareAndSet(current, null)
        return ok
    }

    /** 仅测试用：清理挂起状态并取消当前等待。 */
    fun resetForTest() {
        waiter.getAndSet(null)?.cancel()
        _pending.value = null
    }
}
