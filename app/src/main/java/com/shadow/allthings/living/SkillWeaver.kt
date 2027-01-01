package com.shadow.allthings.living

import java.security.MessageDigest

enum class CapabilityRisk { SAFE, CONFIRM, BLOCKED }

data class AtomicCapability(
    val id: String,
    val label: String,
    val risk: CapabilityRisk = CapabilityRisk.SAFE
)

data class SkillStep(
    val capabilityId: String,
    val params: Map<String, String> = emptyMap()
)

enum class SkillStatus { PENDING_APPROVAL, APPROVED, REJECTED, ROLLED_BACK }

data class SkillDraft(
    val id: String,
    val name: String,
    val description: String,
    val steps: List<SkillStep>,
    val status: SkillStatus = SkillStatus.PENDING_APPROVAL,
    val signature: String = "",
    val createdAt: Long = 0L,
    val approvedAt: Long? = null,
    val rejection: String = ""
) {
    val active: Boolean get() = status == SkillStatus.APPROVED && signature.isNotBlank()
}

sealed class WeaveResult {
    data class Pending(val draft: SkillDraft) : WeaveResult()
    data class Approved(val draft: SkillDraft) : WeaveResult()
    data class Executed(val draft: SkillDraft, val message: String) : WeaveResult()
    data class Rejected(val reason: String) : WeaveResult()
    data class Failed(val reason: String) : WeaveResult()
}

/**
 * 受控声明式技能编织器：不是任意代码生成器。
 * 只允许组合白名单原子能力，经静态策略检查 → 离线自测 → 用户审批 → 签名技能卡 → 可回滚。
 */
class SkillWeaver(
    private val capabilities: List<AtomicCapability> = defaultCapabilities(),
    private val selfTest: (SkillDraft) -> Boolean = { draft ->
        draft.steps.isNotEmpty() && draft.steps.all { s -> capabilities.any { it.id == s.capabilityId } }
    },
    private val executor: ((SkillStep, String) -> Boolean)? = null,
    private var persister: ((List<SkillDraft>) -> Unit)? = null,
    initial: List<SkillDraft> = emptyList(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val skills = LinkedHashMap<String, SkillDraft>()
    private var seq = 0L

    init {
        initial.forEach { skills[it.id] = it }
        syncSeq()
    }

    /** 注入/更新落盘器：技能卡发生变化时回调完整列表。 */
    fun setPersister(persist: (List<SkillDraft>) -> Unit) {
        persister = persist
    }

    /** 从持久化恢复：已审批技能必须签名有效，否则降级为已回滚，绝不带着坏签名执行。 */
    fun restore(cards: List<SkillDraft>) {
        skills.clear()
        for (c in cards) {
            if (c.id.isBlank() || c.name.isBlank()) continue
            val fixed = if (c.status == SkillStatus.APPROVED && !verifySignature(c)) {
                c.copy(status = SkillStatus.ROLLED_BACK, rejection = "重启恢复签名校验失败，已自动回滚")
            } else c
            skills[fixed.id] = fixed
        }
        syncSeq()
    }

    private fun syncSeq() {
        var max = seq
        for (id in skills.keys) {
            val n = id.removePrefix("skill-").substringBefore('-').toLongOrNull()
            if (n != null && n > max) max = n
        }
        seq = max
    }

    fun capabilities(): List<AtomicCapability> = capabilities.toList()
    fun all(): List<SkillDraft> = skills.values.toList()
    fun active(): List<SkillDraft> = skills.values.filter { it.active }
    fun get(id: String): SkillDraft? = skills[id]

    fun define(name: String, steps: List<SkillStep>, description: String = ""): WeaveResult {
        val n = name.trim()
        if (n.isBlank()) return WeaveResult.Rejected("技能名称不能为空")
        if (steps.isEmpty()) return WeaveResult.Rejected("技能至少需要一步原子能力")
        val maxSteps = com.shadow.allthings.debug.LiveRuntimeConfig.current().skillMaxSteps.coerceIn(1, MAX_STEPS)
        if (steps.size > maxSteps) return WeaveResult.Rejected("技能步骤超过上限 $maxSteps")
        val flat = (n + " " + description + " " + steps.joinToString(" ") {
            it.capabilityId + " " + it.params.entries.joinToString(" ") { e -> "${e.key}=${e.value}" }
        }).lowercase()
        blockedWords.firstOrNull { flat.contains(it.lowercase()) }?.let {
            return WeaveResult.Rejected("触碰安全红线：$it")
        }
        for (s in steps) {
            val cap = capabilities.firstOrNull { it.id == s.capabilityId }
                ?: return WeaveResult.Rejected("未在白名单内的原子能力：${s.capabilityId}")
            if (cap.risk == CapabilityRisk.BLOCKED) {
                return WeaveResult.Rejected("原子能力已被安全策略禁止：${cap.id}")
            }
        }
        val now = clock()
        val id = "skill-${++seq}-$now"
        val draft = SkillDraft(id, n, description.trim(), steps, SkillStatus.PENDING_APPROVAL, "", now)
        val passed = runCatching { selfTest(draft) }.getOrDefault(false)
        if (!passed) return WeaveResult.Rejected("离线自测未通过，已拒绝注册")
        skills[id] = draft
        persister?.invoke(skills.values.toList())
        return WeaveResult.Pending(draft)
    }

    fun approve(id: String, approver: String, now: Long = clock()): WeaveResult {
        val d = skills[id] ?: return WeaveResult.Rejected("技能不存在")
        if (d.status != SkillStatus.PENDING_APPROVAL) return WeaveResult.Rejected("当前状态不可审批：${d.status}")
        if (approver.trim().isBlank()) return WeaveResult.Rejected("审批人不能为空")
        val sig = sign(d)
        val approved = d.copy(status = SkillStatus.APPROVED, signature = sig, approvedAt = now)
        skills[id] = approved
        persister?.invoke(skills.values.toList())
        return WeaveResult.Approved(approved)
    }

    fun reject(id: String, reason: String, now: Long = clock()): Boolean {
        val d = skills[id] ?: return false
        if (d.status != SkillStatus.PENDING_APPROVAL) return false
        skills[id] = d.copy(status = SkillStatus.REJECTED, rejection = reason)
        persister?.invoke(skills.values.toList())
        return true
    }

    fun rollback(id: String, now: Long = clock()): Boolean {
        val d = skills[id] ?: return false
        skills[id] = d.copy(status = SkillStatus.ROLLED_BACK, rejection = "用户回滚：$now")
        persister?.invoke(skills.values.toList())
        return true
    }

    fun verifySignature(card: SkillDraft): Boolean =
        card.signature.isNotBlank() && card.signature == sign(card)

    fun execute(id: String, input: String = ""): WeaveResult {
        val d = skills[id] ?: return WeaveResult.Rejected("技能不存在")
        if (!d.active) return WeaveResult.Rejected("技能未审批或已回滚，拒绝执行")
        val cfg = com.shadow.allthings.debug.LiveRuntimeConfig.current()
        if (cfg.skillStrictVerify && !verifySignature(d)) return WeaveResult.Rejected("技能卡签名校验失败，拒绝执行")
        val ex = executor ?: return WeaveResult.Rejected("未接入真实执行器，不假装执行完成")
        val retries = cfg.skillRetryCount.coerceIn(0, 3)
        for (step in d.steps) {
            var ok = false
            var attempt = 0
            while (attempt <= retries) {
                ok = runCatching { ex(step, input) }.getOrDefault(false)
                if (ok) break
                attempt++
            }
            if (!ok) return WeaveResult.Failed("步骤失败：${step.capabilityId}")
        }
        return WeaveResult.Executed(d, "已执行 ${d.steps.size} 步：${d.name}")
    }

    fun export(): List<SkillDraft> = skills.values.toList()

    private fun sign(d: SkillDraft): String {
        val canonical = buildString {
            append(d.id).append('|').append(d.name).append('|').append(d.description).append('|')
            d.steps.forEach { s ->
                append(s.capabilityId).append('[')
                s.params.toSortedMap().forEach { (k, v) -> append(k).append('=').append(v).append(';') }
                append(']')
            }
            append("|shadow-weaver-v1")
        }
        return sha256(canonical)
    }

    companion object {
        const val MAX_STEPS = 256

        val blockedWords = listOf(
            "转账", "付款", "支付", "汇款", "清空数据库", "删库", "删除全部", "提权",
            "未签名", "绕过安全", "静默外发", "transfer", "payment", "delete_database",
            "drop table", "escalate", "silent_upload"
        )

        fun defaultCapabilities(): List<AtomicCapability> = listOf(
            AtomicCapability("observe_screen", "读取当前屏幕界面快照"),
            AtomicCapability("open_app", "打开指定应用"),
            AtomicCapability("open_url", "用内置浏览器打开网页"),
            AtomicCapability("tap_text", "按控件文字点击"),
            AtomicCapability("type_text", "向输入框输入文本"),
            AtomicCapability("swipe", "拟人滑动"),
            AtomicCapability("query_knowledge", "查询本地知识库"),
            AtomicCapability("summarize_document", "总结本地文档或长图"),
            AtomicCapability("set_reminder", "设置提醒"),
            AtomicCapability("speak", "用世界嘴巴播报"),
            AtomicCapability("sync_soul", "同步数字生命记忆"),
            AtomicCapability("transfer_money", "转账付款", CapabilityRisk.BLOCKED),
            AtomicCapability("delete_database", "清空数据库", CapabilityRisk.BLOCKED),
            AtomicCapability("escalate_privilege", "提权或未签名底层", CapabilityRisk.BLOCKED)
        )

        fun sha256(text: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
