package com.shadow.allthings.omni

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class VerifyRequest(
    val descriptor: CapabilityDescriptor,
    val stepId: String,
    val observation: String,
    val expected: String = "",
    val hostConfirmed: Boolean = false,
    val evidence: List<CapabilityEvidence> = emptyList(),
    val now: Long = System.currentTimeMillis()
)

fun interface StepVerifier {
    fun verify(request: VerifyRequest): VerificationResult
}

/**
 * v5.1 阶段 2：步骤验证循环。
 *
 * 原则：没有主机证据就不能把“工具说成功”当成“真的成功”。
 * · NONE：明确标未验证；
 * · 失败标记：直接失败；
 * · hostConfirmed 或 host-verified 证据：才标已验证；
 * · 其他有输出但无主机证据：标未验证。
 * 具体能力可通过 register(mode, verifier) 注入更严格的主机校验器。
 */
object VerifyLoop {

    private val custom = ConcurrentHashMap<VerificationMode, StepVerifier>()
    private val invokeSeq = AtomicInteger(0)

    private val failureMarkers = listOf(
        "❌", "⛔", "🔐", "FAILED", "ERROR", "错误：", "失败：", "未成功", "拦截："
    )

    fun register(mode: VerificationMode, verifier: StepVerifier) {
        custom[mode] = verifier
    }

    fun unregisterForTest(mode: VerificationMode) {
        custom.remove(mode)
    }

    fun resetForTest() {
        custom.clear()
        invokeSeq.set(0)
    }

    fun verify(
        descriptor: CapabilityDescriptor,
        stepId: String,
        observation: String,
        expected: String = "",
        hostConfirmed: Boolean = false,
        evidence: List<CapabilityEvidence> = emptyList(),
        now: Long = System.currentTimeMillis()
    ): VerificationResult = verify(
        VerifyRequest(descriptor, stepId, observation, expected, hostConfirmed, evidence, now)
    )

    fun verify(request: VerifyRequest): VerificationResult {
        val verifier = custom[request.descriptor.verifier] ?: defaultVerifier(request.descriptor.verifier)
        val result = runCatching { verifier.verify(request) }.getOrElse { err ->
            VerificationResult(
                outcome = VerificationOutcome.FAILED,
                detail = "验证器异常：${err.message ?: err.javaClass.simpleName}",
                at = request.now
            )
        }
        val normalized = if (result.at == 0L) result.copy(at = request.now) else result
        invokeSeq.incrementAndGet()
        return normalized
    }

    fun invocations(): Int = invokeSeq.get()

    private fun defaultVerifier(mode: VerificationMode): StepVerifier = StepVerifier { req ->
        val text = req.observation.trim()
        when {
            mode == VerificationMode.NONE -> VerificationResult(
                outcome = VerificationOutcome.UNVERIFIED,
                detail = "能力未声明主机验证方式，无法审计完成声明",
                at = req.now
            )
            text.isEmpty() -> VerificationResult(
                outcome = VerificationOutcome.UNVERIFIED,
                detail = "无观察输出，无法验证",
                at = req.now
            )
            failureMarkers.any { text.contains(it) } -> VerificationResult(
                outcome = VerificationOutcome.FAILED,
                detail = "观察输出包含失败/拦截标记",
                evidenceIds = req.evidence.map { it.id },
                at = req.now
            )
            req.hostConfirmed || req.evidence.any { it.transformation == "host-verified" } -> VerificationResult(
                outcome = VerificationOutcome.VERIFIED,
                detail = "已由主机证据确认（${mode.label}）",
                evidenceIds = req.evidence.map { it.id },
                at = req.now
            )
            else -> VerificationResult(
                outcome = VerificationOutcome.UNVERIFIED,
                detail = "有输出但缺少主机侧验证证据（${mode.label}）",
                evidenceIds = req.evidence.map { it.id },
                at = req.now
            )
        }
    }
}
