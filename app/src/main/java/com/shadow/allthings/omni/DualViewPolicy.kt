package com.shadow.allthings.omni

/**
 * v5.1 阶段 6：双视图策略。
 *
 * 同一次执行同时生成两套可见文本：
 *  - 用户视图：脱敏、可读，未验证绝不宣称成功，高风险/需确认明确标注；
 *  - 审计视图：保留动作、风险、审批、证据编号与完整结果摘要。
 * 两套视图都由同一事实派生，防止“对用户说一套、审计留另一套”，
 * 也防止以未经验证的“已完成”误导人。纯本地确定性规则。
 */
enum class DualViewMode(val label: String) {
    DUAL("双视图"),
    USER_ONLY("用户视图"),
    AUDIT_ONLY("审计视图")
}

data class DualViewEntry(
    val id: String,
    val at: Long,
    val action: String,
    val userText: String,
    val auditText: String,
    val verified: Boolean,
    val risk: CapabilityRisk,
    val approval: ApprovalLevel,
    val evidenceId: String,
    val redacted: Boolean,
    val violations: List<String> = emptyList()
) {
    val valid: Boolean get() = violations.isEmpty()

    fun render(mode: DualViewMode = DualViewMode.DUAL): String = when (mode) {
        DualViewMode.DUAL -> "【用户视图】$userText\n【审计视图】$auditText"
        DualViewMode.USER_ONLY -> userText
        DualViewMode.AUDIT_ONLY -> auditText
    }

    fun summary(): String = buildString {
        append("双视图 ").append(id)
        append("｜验证=").append(if (verified) "已验证" else "未验证")
        append("｜风险=").append(risk.label)
        append("｜审批=").append(approval.label)
        if (redacted) append("｜已脱敏")
        if (violations.isNotEmpty()) append("｜问题 ").append(violations.size).append(" 项")
    }
}

data class DualViewStats(
    val mode: DualViewMode,
    val entries: Int,
    val violations: Int,
    val redacted: Int,
    val lastId: String
) {
    fun summary(): String =
        "双视图：模式=${mode.label}｜记录 $entries 条｜脱敏 $redacted 条｜问题 $violations 条" +
            if (lastId.isNotBlank()) "｜最近 $lastId" else ""
}

object DualViewPolicy {

    private const val MAX_ENTRIES = 200
    private val successClaim = Regex(
        "(?<!未)(?<!没)(已完成|已成功|成功完成|已执行|已打开|已发送|已保存|已删除|已支付|全部完成)"
    )
    private val cardLike = Regex("(?<!\\d)(?:\\d{4}[\\s-]?){3}\\d{4}(?!\\d)")
    private val idLike = Regex("(?<!\\d)\\d{17}[\\dXx](?!\\d)")

    private val lock = Any()
    private var mode: DualViewMode = DualViewMode.DUAL
    private val entries = ArrayDeque<DualViewEntry>()
    private var seq = 0L
    private var violations = 0
    private var redactedCount = 0
    private var lastId = ""

    fun setMode(next: DualViewMode): DualViewMode = synchronized(lock) {
        mode = next
        next
    }

    fun mode(): DualViewMode = synchronized(lock) { mode }

    /** 脱敏用户视图：复用全链路轨迹脱敏，再补银行卡/身份证/中文口令模式。 */
    fun redactForUser(raw: String): Pair<String, Boolean> {
        var text = com.shadow.allthings.diagnostics.TraceLog.redact(raw)
        text = text.replace(
            Regex("(密码|口令|验证码|校验码|支付密码|取件码|otp)\\s*(?:是|为|:|：|=)?\\s*[A-Za-z0-9!@#$%^&*._-]{3,}", RegexOption.IGNORE_CASE),
            "$1=***"
        )
        text = idLike.replace(text, "***")
        text = cardLike.replace(text, "***")
        return text to (text != raw)
    }

    /**
     * 纯组合：把动作结果生成一对一致的视图，不写入历史。
     * 未验证却出现成功宣称时强制改写为用户可感知的“未验证”，并记录问题。
     */
    fun compose(
        action: String,
        result: String,
        verified: Boolean,
        risk: CapabilityRisk = CapabilityRisk.LOW,
        approval: ApprovalLevel = ApprovalLevel.AUTO,
        evidenceId: String = "",
        at: Long = 0L,
        id: String = "dual-preview"
    ): Pair<DualViewEntry, Boolean> {
        val (sanitized, redacted) = redactForUser(result)
        val problems = ArrayList<String>()
        var userText = sanitized.trim().ifBlank { "（无结果文本）" }
        if (!verified && successClaim.containsMatchIn(userText)) {
            problems.add("未验证却宣称成功，已改写为用户视图的未验证状态")
            userText = "未验证：$userText（未取得回读证据，不代表已成功）"
        }
        if (risk.weight >= CapabilityRisk.HIGH.weight) {
            userText = "⚠ 高风险（${risk.label}）：$userText"
        }
        if (approval.weight >= ApprovalLevel.CONFIRM.weight) {
            userText = "$userText（审批级别：${approval.label}）"
        }
        if (redactForUser(userText).first != userText) {
            problems.add("用户视图仍含凭据信息，已二次脱敏")
            userText = redactForUser(userText).first
        }
        val evidence = evidenceId.ifBlank { "dual:$id" }
        val auditText = buildString {
            append("动作=").append(action.ifBlank { "未命名" })
            append("｜结果=").append(result.replace('\n', ' ').take(320))
            append("｜验证=").append(if (verified) "已验证" else "未验证")
            append("｜风险=").append(risk.label)
            append("｜审批=").append(approval.label)
            append("｜证据=").append(evidence)
            if (redacted) append("｜用户视图已脱敏")
        }
        val entry = DualViewEntry(
            id = id,
            at = at,
            action = action,
            userText = userText,
            auditText = auditText,
            verified = verified,
            risk = risk,
            approval = approval,
            evidenceId = evidence,
            redacted = redacted,
            violations = problems
        )
        return entry to (entry.auditText.isNotBlank())
    }

    /** 记录一次执行的双视图，返回带编号的条目并更新统计。 */
    fun record(
        action: String,
        result: String,
        verified: Boolean,
        risk: CapabilityRisk = CapabilityRisk.LOW,
        approval: ApprovalLevel = ApprovalLevel.AUTO,
        evidenceId: String = "",
        now: Long = System.currentTimeMillis()
    ): DualViewEntry {
        val id: String
        synchronized(lock) {
            seq++
            id = "dual-$now-$seq"
        }
        val (composed, _) = compose(
            action = action,
            result = result,
            verified = verified,
            risk = risk,
            approval = approval,
            evidenceId = evidenceId,
            at = now,
            id = id
        )
        val problems = composed.violations.toMutableList()
        if (composed.auditText.isBlank()) problems.add("审计视图缺失细节")
        if (composed.evidenceId.isBlank()) problems.add("缺少证据编号")
        val entry = composed.copy(violations = problems)
        synchronized(lock) {
            entries.addLast(entry)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
            if (entry.violations.isNotEmpty()) violations += entry.violations.size
            if (entry.redacted) redactedCount++
            lastId = entry.id
        }
        com.shadow.allthings.diagnostics.TraceLog.add(
            "dualview",
            "${entry.id} ${entry.action.take(60)} 验证=${entry.verified} 问题=${entry.violations.size}"
        )
        return entry
    }

    fun last(): DualViewEntry? = synchronized(lock) { entries.lastOrNull() }

    fun entries(limit: Int = 20): List<DualViewEntry> = synchronized(lock) {
        entries.toList().takeLast(limit.coerceAtLeast(1))
    }

    fun stats(): DualViewStats = synchronized(lock) {
        DualViewStats(mode, entries.size, violations, redactedCount, lastId)
    }

    fun summary(): String = synchronized(lock) {
        val s = DualViewStats(mode, entries.size, violations, redactedCount, lastId)
        s.summary()
    }

    fun renderLast(nowMode: DualViewMode? = null): String {
        val entry = last() ?: return "双视图暂无记录"
        return entry.render(nowMode ?: mode())
    }

    fun resetForTest() {
        synchronized(lock) {
            mode = DualViewMode.DUAL
            entries.clear()
            seq = 0L
            violations = 0
            redactedCount = 0
            lastId = ""
        }
    }
}
