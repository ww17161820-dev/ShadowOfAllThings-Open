package com.shadow.allthings.omni

/**
 * v5.1 阶段 6：分级审批策略。
 *
 * 把 AUTO / NOTIFY / CONFIRM / PREVIEW_CONFIRM / BLOCK 五档从“标签”细化成
 * 可执行裁决：边界外、未注册、清单篡改、显式阻断一律阻断；高危、特权、不可逆、
 * 跨来源调用逐级抬升；PREVIEW_CONFIRM 必须先展示预览再由人明确确认。
 * 纯本地确定性规则，不依赖任何外部模型。
 */
enum class ApprovalOutcome(val label: String) {
    ALLOWED("自动放行"),
    NOTIFIED("放行并通知"),
    NEEDS_CONFIRM("需确认"),
    NEEDS_PREVIEW_CONFIRM("需预览后确认"),
    BLOCKED("阻断")
}

data class ApprovalRequest(
    val capabilityId: String,
    val name: String = "",
    val risk: CapabilityRisk = CapabilityRisk.LOW,
    val approval: ApprovalLevel = ApprovalLevel.AUTO,
    val source: CapabilitySource = CapabilitySource.LOCAL,
    val trust: TrustLevel = TrustLevel.LOCAL_TRUSTED,
    val caller: String = CapabilityInvocation.CALLER_LOCAL,
    val privileged: Boolean = false,
    val reversible: Boolean = true,
    val boundaryExcluded: Boolean = false,
    val unknown: Boolean = false,
    val manifestOk: Boolean = true,
    val manifestDetail: String = "",
    val highRiskLabel: String = "",
    val confirmed: Boolean = false,
    val previewShown: Boolean = false,
    val rollback: String = "",
    val argumentHint: String = "",
    val localFreedom: Boolean = false,
    val now: Long = 0L,
    val sessionId: String = ""
) {
    companion object {
        fun from(
            descriptor: CapabilityDescriptor,
            invocation: CapabilityInvocation,
            highRiskLabel: String = "",
            manifestOk: Boolean = true,
            manifestDetail: String = "",
            localFreedom: Boolean = false,
            previewShown: Boolean = false
        ): ApprovalRequest = ApprovalRequest(
            capabilityId = descriptor.id,
            name = descriptor.name,
            risk = descriptor.risk,
            approval = descriptor.approval,
            source = invocation.source,
            trust = descriptor.trust,
            caller = invocation.caller,
            privileged = descriptor.privileged,
            reversible = descriptor.reversible,
            boundaryExcluded = descriptor.isBoundaryExcluded,
            unknown = descriptor.isUnknown,
            manifestOk = manifestOk,
            manifestDetail = manifestDetail,
            highRiskLabel = highRiskLabel,
            confirmed = invocation.confirmed,
            previewShown = previewShown,
            rollback = descriptor.rollback,
            argumentHint = invocation.argumentHint,
            localFreedom = localFreedom,
            now = invocation.now
        )
    }
}

data class ApprovalDecision(
    val outcome: ApprovalOutcome,
    val effectiveLevel: ApprovalLevel,
    val requiresConfirm: Boolean,
    val requiresPreview: Boolean,
    val reason: String,
    val preview: String = ""
) {
    val allowed: Boolean get() = outcome == ApprovalOutcome.ALLOWED || outcome == ApprovalOutcome.NOTIFIED
    val notify: Boolean get() = outcome == ApprovalOutcome.NOTIFIED
    val needsApproval: Boolean
        get() = outcome == ApprovalOutcome.NEEDS_CONFIRM ||
            outcome == ApprovalOutcome.NEEDS_PREVIEW_CONFIRM ||
            outcome == ApprovalOutcome.BLOCKED
    val legacyLocal: Boolean get() = reason.contains("最高自由度")

    fun summary(): String = buildString {
        append(outcome.label).append("｜级别=").append(effectiveLevel.label)
        append("｜").append(reason)
        if (preview.isNotBlank()) append("｜").append(preview.take(120))
    }
}

data class ApprovalStats(
    val total: Int,
    val allowed: Int,
    val notified: Int,
    val needsConfirm: Int,
    val needsPreview: Int,
    val blocked: Int,
    val legacyLocal: Int
) {
    fun summary(): String = buildString {
        append("裁决 ").append(total).append(" 次")
        append("｜自动 ").append(allowed)
        append("｜通知 ").append(notified)
        append("｜待确认 ").append(needsConfirm)
        append("｜待预览确认 ").append(needsPreview)
        append("｜阻断 ").append(blocked)
        if (legacyLocal > 0) append("｜本机高自由度 ").append(legacyLocal)
    }
}

object ApprovalPolicy {

    const val VERSION = "v5.1-approval-1"

    private val lock = Any()
    private var total = 0
    private var allowed = 0
    private var notified = 0
    private var needsConfirm = 0
    private var needsPreview = 0
    private var blocked = 0
    private var legacyLocal = 0
    private var lastDecision: ApprovalDecision? = null

    /** 会话级「仅本次允许」授权表：对标 MobileClaw PermissionManager 的 allow once，会话结束即失效。 */
    private val onceGrants = HashMap<String, MutableSet<String>>()

    fun grantOnce(sessionId: String, capabilityId: String) {
        if (sessionId.isBlank() || capabilityId.isBlank()) return
        synchronized(lock) { onceGrants.getOrPut(sessionId) { HashSet() } += capabilityId }
    }

    fun hasOnceGrant(sessionId: String, capabilityId: String): Boolean = synchronized(lock) {
        onceGrants[sessionId]?.contains(capabilityId) == true
    }

    fun clearSession(sessionId: String) = synchronized(lock) { onceGrants.remove(sessionId) }
    fun onceGrantCount(): Int = synchronized(lock) { onceGrants.values.sumOf { it.size } }

    /** 计算某请求实际需要的最高审批级别，不产生副作用。 */
    fun effectiveLevel(req: ApprovalRequest): ApprovalLevel {
        if (req.boundaryExcluded || req.unknown || req.approval == ApprovalLevel.BLOCK || !req.manifestOk) {
            return ApprovalLevel.BLOCK
        }
        val riskFloor = when (req.risk) {
            CapabilityRisk.LOW -> ApprovalLevel.AUTO
            CapabilityRisk.MEDIUM -> ApprovalLevel.NOTIFY
            CapabilityRisk.HIGH -> ApprovalLevel.CONFIRM
            CapabilityRisk.CRITICAL -> ApprovalLevel.PREVIEW_CONFIRM
        }
        var level = if (levelWeight(req.approval) >= levelWeight(riskFloor)) req.approval else riskFloor
        val remote = isRemote(req)
        if (req.privileged && levelWeight(level) < levelWeight(ApprovalLevel.CONFIRM)) {
            level = ApprovalLevel.CONFIRM
        }
        if (!req.reversible && levelWeight(level) < levelWeight(ApprovalLevel.CONFIRM)) {
            level = ApprovalLevel.CONFIRM
        }
        if (req.highRiskLabel.isNotBlank() && levelWeight(level) < levelWeight(ApprovalLevel.CONFIRM)) {
            level = ApprovalLevel.CONFIRM
        }
        val untrusted = req.trust == TrustLevel.UNTRUSTED_WEB || req.trust == TrustLevel.UNTRUSTED_TOOL
        if (remote && req.risk.weight >= CapabilityRisk.MEDIUM.weight &&
            levelWeight(level) < levelWeight(ApprovalLevel.CONFIRM)
        ) {
            level = ApprovalLevel.CONFIRM
        }
        if (untrusted && req.risk.weight >= CapabilityRisk.MEDIUM.weight &&
            levelWeight(level) < levelWeight(ApprovalLevel.CONFIRM)
        ) {
            level = ApprovalLevel.CONFIRM
        }
        return level
    }

    fun decide(req: ApprovalRequest): ApprovalDecision {
        val decision = compute(req)
        synchronized(lock) {
            total++
            when (decision.outcome) {
                ApprovalOutcome.ALLOWED -> allowed++
                ApprovalOutcome.NOTIFIED -> notified++
                ApprovalOutcome.NEEDS_CONFIRM -> needsConfirm++
                ApprovalOutcome.NEEDS_PREVIEW_CONFIRM -> needsPreview++
                ApprovalOutcome.BLOCKED -> blocked++
            }
            if (decision.legacyLocal) legacyLocal++
            lastDecision = decision
        }
        return decision
    }

    /** 纯评估入口：不写统计/不落审计，供批量金标与离线推演复用同一套裁决规则。 */
    fun evaluate(req: ApprovalRequest): ApprovalDecision = compute(req)

    fun preview(req: ApprovalRequest): String = previewText(req, effectiveLevel(req))

    fun previewText(req: ApprovalRequest, level: ApprovalLevel = effectiveLevel(req)): String = buildString {
        append("预览：").append(req.name.ifBlank { req.capabilityId })
        append("｜风险=").append(req.risk.label)
        append("｜审批=").append(level.label)
        append("｜来源=").append(req.source.label)
        append("｜可信=").append(req.trust.label)
        append("｜可逆=").append(if (req.reversible) "是" else "否")
        if (req.privileged) append("｜特权")
        if (req.highRiskLabel.isNotBlank()) append("｜高危=").append(req.highRiskLabel)
        if (req.argumentHint.isNotBlank()) append("｜参数=").append(req.argumentHint.take(80))
        append("｜回滚=").append(req.rollback.ifBlank { "无" }.take(60))
    }

    fun stats(): ApprovalStats = synchronized(lock) {
        ApprovalStats(total, allowed, notified, needsConfirm, needsPreview, blocked, legacyLocal)
    }

    fun last(): ApprovalDecision? = synchronized(lock) { lastDecision }

    fun summary(): String = synchronized(lock) {
        val base = ApprovalStats(total, allowed, notified, needsConfirm, needsPreview, blocked, legacyLocal)
        "分级审批($VERSION)：" + base.summary() +
            (lastDecision?.let { "｜最近=" + it.outcome.label } ?: "")
    }

    fun resetForTest() {
        synchronized(lock) {
            total = 0
            allowed = 0
            notified = 0
            needsConfirm = 0
            needsPreview = 0
            blocked = 0
            legacyLocal = 0
            lastDecision = null
            onceGrants.clear()
        }
    }

    private fun compute(req: ApprovalRequest): ApprovalDecision {
        if (req.boundaryExcluded) {
            return blocked(req, "能力属于 0 模型边界外，阻断：${req.capabilityId}")
        }
        if (req.unknown) {
            return blocked(req, "能力未注册，阻断：${req.capabilityId}")
        }
        if (req.approval == ApprovalLevel.BLOCK) {
            return blocked(req, "能力清单标记为阻断：${req.capabilityId}")
        }
        if (!req.manifestOk) {
            return blocked(
                req,
                "能力清单与基线不一致，阻断：${req.manifestDetail.ifBlank { req.capabilityId }}"
            )
        }
        val level = effectiveLevel(req)
        val preview = previewText(req, level)
        val remote = isRemote(req)
        val legacyCandidate = req.localFreedom && !remote &&
            req.caller != CapabilityInvocation.CALLER_SYSTEM &&
            req.risk != CapabilityRisk.CRITICAL

        // 本机旧链路最高自由度：协议标记需确认但本机未确认时仍放行并如实提示
        if (legacyCandidate && !req.confirmed && levelWeight(level) >= levelWeight(ApprovalLevel.CONFIRM)) {
            return ApprovalDecision(
                outcome = ApprovalOutcome.ALLOWED,
                effectiveLevel = level,
                requiresConfirm = false,
                requiresPreview = false,
                reason = "本机最高自由度放行；协议标记风险=${req.risk.label}，建议审批=${level.label}",
                preview = preview
            )
        }

        return when (level) {
            ApprovalLevel.AUTO -> ApprovalDecision(
                ApprovalOutcome.ALLOWED, level, false, false, "自动放行（低风险）", preview
            )
            ApprovalLevel.NOTIFY -> ApprovalDecision(
                ApprovalOutcome.NOTIFIED, level, false, false,
                "放行并通知（${req.risk.label}风险，${req.source.label}）", preview
            )
            ApprovalLevel.CONFIRM -> {
                val once = req.sessionId.isNotBlank() && hasOnceGrant(req.sessionId, req.capabilityId)
                if (req.confirmed || once) {
                    ApprovalDecision(ApprovalOutcome.ALLOWED, level, false, false,
                        if (once) "会话级仅本次允许，放行" else "已确认放行", preview)
                } else {
                    val extra = when {
                        req.highRiskLabel.isNotBlank() -> "，高危=${req.highRiskLabel}"
                        req.privileged -> "，特权能力"
                        !req.reversible -> "，不可逆操作"
                        isRemote(req) -> "，外部来源不可替代本机确认"
                        else -> ""
                    }
                    ApprovalDecision(
                        ApprovalOutcome.NEEDS_CONFIRM, level, true, false,
                        "能力风险=${req.risk.label}，需要${level.label}$extra", preview
                    )
                }
            }
            ApprovalLevel.PREVIEW_CONFIRM -> {
                val baseReason = if (req.highRiskLabel.isNotBlank()) {
                    "高危=${req.highRiskLabel}，"
                } else {
                    ""
                }
                when {
                    req.confirmed && req.previewShown -> ApprovalDecision(
                        ApprovalOutcome.ALLOWED, level, false, false,
                        "已预览并明确确认放行", preview
                    )
                    req.confirmed && !req.previewShown -> ApprovalDecision(
                        ApprovalOutcome.NEEDS_PREVIEW_CONFIRM, level, true, true,
                        "${baseReason}需要先展示预览，再由人明确确认（${level.label}）", preview
                    )
                    else -> ApprovalDecision(
                        ApprovalOutcome.NEEDS_PREVIEW_CONFIRM, level, true, true,
                        "${baseReason}能力风险=${req.risk.label}，需要${level.label}", preview
                    )
                }
            }
            ApprovalLevel.BLOCK -> blocked(req, "分级审批阻断：${req.capabilityId}")
        }
    }

    private fun blocked(req: ApprovalRequest, reason: String): ApprovalDecision =
        ApprovalDecision(
            outcome = ApprovalOutcome.BLOCKED,
            effectiveLevel = ApprovalLevel.BLOCK,
            requiresConfirm = false,
            requiresPreview = false,
            reason = reason,
            preview = ""
        )

    private fun isRemote(req: ApprovalRequest): Boolean =
        req.source == CapabilitySource.MCP || req.source == CapabilitySource.A2A ||
            req.caller == CapabilityInvocation.CALLER_MCP || req.caller == CapabilityInvocation.CALLER_A2A

    private fun levelWeight(level: ApprovalLevel): Int = level.weight
}
