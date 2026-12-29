package com.shadow.allthings.runtime

import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy

/**
 * 统一执行网关：工作流、DAG、动作链、MCP、A2A 与本地对话全部经此收口。
 *
 * 铁律：本机操作仅【转账资金 / 清空数据库 / 未签名强行接入底层】3 类需要本机确认；
 * 其余 100% 开放式绿灯。外部来源（MCP/A2A）传入的 confirm=true 一律无效，
 * 高危动作必须回到本机由用户指纹/密码确认。
 */
/**
 * 2.0.5：业务层幂等锁（Idempotency-Key）。
 *
 * 事件风暴 / 定时抖动 / 重试叠加时，同一任务可能在一秒内被触发上百次。
 * 这里用「任务键 + 1 秒滑动窗口」保证同键只真实执行一次，其余全部合并丢弃，
 * 既不会重复转账，也不会把动作链跑两遍。
 *
 * 2.1.1（P2-23）加固：
 *  · 只有**执行成功**（ok=true）才写入成功时间戳；被拒绝 / 抛异常 / ok=false 一律撤销占用，
 *    用户随后本机批准重试或失败重试都能真实执行；
 *  · 超 4096 上限时用 LinkedHashMap 按插入顺序逐条淘汰最旧项（不再整体 clear 造成集体饿死）；
 *  · 幂等键采用长度前缀编码（`长度#内容` 拼接），彻底消除分隔符碰撞。
 */
object IdempotencyGuard {

    const val WINDOW_MS = 1000L
    const val MAX_KEYS = 4096
    private val lastAt = java.util.LinkedHashMap<String, Long>(64, 0.75f, false)

    /** 长度前缀编码：["a|b", "c"] 与 ["a", "b|c"] 不会再拼成同一个键。 */
    fun key(vararg parts: String): String = buildString {
        parts.forEach { append(it.length).append('#').append(it) }
    }

    /** true = 本窗口内首次，拿到执行权；false = 1 秒内重复，应合并丢弃。 */
    fun tryAcquire(key: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(lastAt) {
        val prev = lastAt[key]
        if (prev != null && now - prev < WINDOW_MS) return false
        lastAt[key] = now
        if (lastAt.size > MAX_KEYS) {
            val it = lastAt.keys.iterator()
            while (it.hasNext() && lastAt.size > MAX_KEYS) {
                it.next()
                it.remove()
            }
        }
        return true
    }

    /** 执行真正成功：把占用时间戳刷新为成功时刻。 */
    fun markSuccess(key: String, now: Long = System.currentTimeMillis()) = synchronized(lastAt) {
        lastAt[key] = now
    }

    /** 被拒绝 / 抛异常 / ok=false：撤销占用，让重试可以真实执行。 */
    fun release(key: String) = synchronized(lastAt) {
        lastAt.remove(key)
    }

    fun sizeForTest(): Int = synchronized(lastAt) { lastAt.size }

    fun resetForTest() = synchronized(lastAt) { lastAt.clear() }
}

object ExecutionGateway {

    enum class Source { LOCAL, WORKFLOW, DAG, ACTION_CHAIN, MCP, A2A }

    data class Request(
        val source: Source,
        val action: String,
        val text: String,
        val localConfirmed: Boolean = false,
        val remoteConfirmed: Boolean = false
    )

    data class Decision(
        val allowed: Boolean,
        val needsLocalConfirm: Boolean,
        val risk: HighRiskKind?,
        val reason: String
    )

    data class Outcome(
        val allowed: Boolean,
        val ok: Boolean,
        val detail: String,
        val risk: HighRiskKind?
    )

    fun isRemote(source: Source): Boolean = source == Source.MCP || source == Source.A2A

    /** 纯判定：不弹窗、不执行，供 UI/协议层与单测统一复用。 */
    fun decide(req: Request): Decision {
        val risk = HighRiskPolicy.classify(req.text) ?: return Decision(
            allowed = true,
            needsLocalConfirm = false,
            risk = null,
            reason = "本机绿灯放行（仅 3 类高危需确认）"
        )
        val remote = isRemote(req.source)
        if (req.localConfirmed) {
            return Decision(true, false, risk, "本机已确认：${risk.label}")
        }
        return when {
            remote && req.remoteConfirmed -> Decision(
                false, true, risk,
                "外部远程 confirm=true 无效：${risk.label} 必须回本机指纹/密码确认"
            )
            remote -> Decision(
                false, true, risk,
                "外部调用高危动作：${risk.label} 必须回本机指纹/密码确认"
            )
            else -> Decision(
                false, true, risk,
                "需要确认：${risk.label}（高危操作必须先经过本机确认）"
            )
        }
    }

    /** 带本机确认回调的门禁：绿灯直接放行；高危才调用 [localApprover]。 */
    suspend fun gate(
        req: Request,
        localApprover: suspend (HighRiskKind, String) -> Boolean
    ): Decision {
        val d = decide(req)
        if (d.allowed || !d.needsLocalConfirm) return d
        val risk = d.risk ?: return d
        val approved = localApprover(risk, req.text)
        return if (approved) {
            Decision(true, false, risk, "本机确认通过：${risk.label}")
        } else {
            Decision(false, true, risk, "本机未确认：${risk.label}")
        }
    }

    /** 本机批准后真实执行次数（P1-2 回归断言用）。 */
    private val approvedRunsCounter = java.util.concurrent.atomic.AtomicLong(0)

    fun approvedRuns(): Long = approvedRunsCounter.get()

    fun resetForTest() {
        IdempotencyGuard.resetForTest()
        approvedRunsCounter.set(0)
    }

    /** 统一派发：先过门禁，再执行；执行异常收敛为可读失败，不击穿调用方。 */
    suspend fun dispatch(
        req: Request,
        localApprover: suspend (HighRiskKind, String) -> Boolean,
        executor: suspend () -> String
    ): Outcome {
        // 2.0.5：业务层幂等锁——1 秒内重复触发同一任务只真实执行一次
        val idemKey = IdempotencyGuard.key(
            "dispatch", req.source.name, req.action, req.text.trim(), req.localConfirmed.toString()
        )
        if (!IdempotencyGuard.tryAcquire(idemKey)) {
            return Outcome(true, true, "幂等锁：1 秒内重复请求已合并，未重复执行", null)
        }
        val decision = gate(req, localApprover)
        if (!decision.allowed) {
            // P1-2：被拒绝绝不留下成功缓存，用户批准后重试必须真实执行
            IdempotencyGuard.release(idemKey)
            return Outcome(false, false, decision.reason, decision.risk)
        }
        approvedRunsCounter.incrementAndGet()
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ExecutionGateway") { executor() }
        return if (result.isSuccess) {
            val detail = result.getOrDefault("ok")
            if (detail.trim().startsWith("ok=false", ignoreCase = true)) {
                // 执行器明确返回失败：撤销占用，允许失败重试真实执行
                IdempotencyGuard.release(idemKey)
                Outcome(true, false, detail, decision.risk)
            } else {
                IdempotencyGuard.markSuccess(idemKey)
                Outcome(true, true, detail, decision.risk)
            }
        } else {
            IdempotencyGuard.release(idemKey)
            Outcome(true, false, "执行异常：${result.exceptionOrNull()?.message ?: "未知错误"}", decision.risk)
        }
    }
}
