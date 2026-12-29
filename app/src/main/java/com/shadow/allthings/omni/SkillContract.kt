package com.shadow.allthings.omni

import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.DexEntry
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.living.SkillDraft
import com.shadow.allthings.security.SkillScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class SkillContractStatus(val label: String) {
    DRAFT("草稿"),
    ADMITTED("已准入"),
    ACTIVE("生效中"),
    DEGRADED("已降级"),
    BLOCKED("已阻断")
}

/**
 * 技能契约：技能进入执行与发布前的统一声明。
 * 冻结目标、输入输出、前置/后置条件、权限、副作用、风险、审批、超时、回滚、验证与证据要求。
 */
data class SkillContract(
    val contractId: String,
    val skillId: String,
    val name: String,
    val version: String = "1",
    val goal: String,
    val keywords: List<String> = emptyList(),
    val inputs: List<String> = emptyList(),
    val outputs: List<String> = emptyList(),
    val preconditions: List<String> = emptyList(),
    val postconditions: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val sideEffects: List<String> = emptyList(),
    val risk: CapabilityRisk = CapabilityRisk.LOW,
    val approval: ApprovalLevel = ApprovalLevel.NOTIFY,
    val timeoutMs: Int = 30_000,
    val maxAttempts: Int = 2,
    val idempotent: Boolean = false,
    val reversible: Boolean = true,
    val rollbackPlan: String = "失败时回到原界面并通知用户",
    val verification: VerificationMode = VerificationMode.READBACK,
    val evidenceRequired: Boolean = true,
    val source: CapabilitySource = CapabilitySource.LOCAL,
    val trust: TrustLevel = TrustLevel.LOCAL_TRUSTED,
    val status: SkillContractStatus = SkillContractStatus.DRAFT,
    val degradeReason: String = "",
    val createdAt: Long = 0L,
    val signature: String = ""
) {
    val requiresApproval: Boolean get() = approval.weight >= ApprovalLevel.CONFIRM.weight

    /** 契约条款正文（不含运行状态与签名），用于内容哈希与本地 HMAC 签名。 */
    fun canonicalText(): String = listOf(
        contractId, skillId, name, version, goal,
        keywords.joinToString(","),
        inputs.joinToString(","),
        outputs.joinToString(","),
        preconditions.joinToString("|"),
        postconditions.joinToString("|"),
        permissions.joinToString(","),
        sideEffects.joinToString("|"),
        risk.name, approval.name,
        timeoutMs.toString(), maxAttempts.toString(),
        idempotent.toString(), reversible.toString(),
        rollbackPlan, verification.name, evidenceRequired.toString(),
        source.name, trust.name, createdAt.toString()
    ).joinToString("\n")

    fun contentHash(): String = CapabilityDigest.sha256(canonicalText())

    fun summary(): String = buildString {
        append("技能契约 ").append(contractId)
        append("｜").append(name).append(" v").append(version)
        append("｜状态=").append(status.label)
        append("｜风险=").append(risk.label)
        append("｜审批=").append(approval.label)
        append("｜验证=").append(verification.label)
        append("｜权限 ").append(permissions.size).append(" 项")
        append("｜签名=").append(if (signature.isBlank()) "无" else signature.take(12))
        if (degradeReason.isNotBlank()) append("｜降级原因=").append(degradeReason.take(80))
    }
}

data class SkillContractValidation(
    val valid: Boolean,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val risk: CapabilityRisk = CapabilityRisk.LOW,
    val requiresApproval: Boolean = false
) {
    fun summary(): String = buildString {
        append(if (valid) "契约校验通过" else "契约校验失败")
        append("｜错误 ").append(errors.size).append(" 项")
        if (warnings.isNotEmpty()) append("｜提示 ").append(warnings.size).append(" 项")
        if (errors.isNotEmpty()) append("｜").append(errors.take(3).joinToString("；"))
    }
}

data class ContractAdmission(
    val admitted: Boolean,
    val contract: SkillContract?,
    val validation: SkillContractValidation,
    val reason: String
) {
    fun summary(): String = (if (admitted) "准入通过" else "准入拒绝") + "｜" + reason
}

data class SkillContractStats(
    val total: Int,
    val admitted: Int,
    val active: Int,
    val degraded: Int,
    val blocked: Int,
    val valid: Int
) {
    fun summary(): String =
        "技能契约 $total 份（有效 $valid / 已准入 $admitted / 生效 $active / 降级 $degraded / 阻断 $blocked）"
}

/**
 * v5.1 阶段 5：技能契约登记与准入。
 *
 * 从已有技能卡（AutomationMemoryRepository）、编织器技能（SkillWeaver）与技能库条目（SkillDex）
 * 派生契约；准入时执行结构、安全红线、权限审批一致性与本地签名校验，并可选落盘。
 */
object SkillContracts {

    const val DEFAULT_SECRET = "shadow-skill-contract-local-v1"

    private const val MAX_CONTRACTS = 500

    private val lock = Any()
    private val contracts = LinkedHashMap<String, SkillContract>()
    private var storageFile: File? = null

    private val dangerousTerms = listOf(
        "转账", "付款", "汇款", "清空数据库", "删库", "删除全部", "绕过安全", "静默外发",
        "未签名", "transfer_money", "delete_database", "drop table", "silent_upload"
    )
    private val highRiskTerms = listOf(
        "删除", "卸载", "格式化", "清空", "强行停止", "shell", "命令行", "root",
        "转账", "付款", "汇款", "红包", "注销"
    )
    private val criticalTerms = listOf("转账", "付款", "汇款", "清空数据库", "格式化")
    private val privilegedMarkers = listOf("shell", "root", "privilege", "终端", "提权")

    fun resetForTest() {
        synchronized(lock) {
            contracts.clear()
            storageFile = null
        }
    }

    fun detachStorageForTest() {
        synchronized(lock) { storageFile = null }
    }

    fun attachStorage(file: File) {
        synchronized(lock) {
            storageFile = file
            if (!file.isFile) return
            runCatching {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                val loaded = LinkedHashMap<String, SkillContract>()
                for (i in 0 until arr.length()) {
                    val c = decode(arr.optJSONObject(i) ?: continue) ?: continue
                    loaded[c.contractId] = c
                }
                if (loaded.isNotEmpty()) {
                    contracts.clear()
                    contracts.putAll(loaded)
                }
            }
        }
    }

    fun get(id: String): SkillContract? = synchronized(lock) {
        contracts[id] ?: contracts.values.firstOrNull { it.skillId == id }
    }

    fun all(): List<SkillContract> = synchronized(lock) { contracts.values.toList() }

    // ------------------------------------------------------------------ 签名与校验

    fun sign(contract: SkillContract, secret: String = DEFAULT_SECRET): SkillContract =
        contract.copy(signature = hmacSha256(contract.canonicalText(), secret))

    fun verifySignature(contract: SkillContract, secret: String = DEFAULT_SECRET): Boolean =
        contract.signature.isNotBlank() &&
            contract.signature.equals(hmacSha256(contract.canonicalText(), secret), ignoreCase = true)

    fun validate(
        contract: SkillContract,
        checkSignature: Boolean = false,
        secret: String = DEFAULT_SECRET
    ): SkillContractValidation {
        val errors = ArrayList<String>()
        val warnings = ArrayList<String>()
        if (contract.contractId.isBlank()) errors.add("缺少契约标识")
        if (contract.skillId.isBlank()) errors.add("缺少技能标识")
        if (contract.name.isBlank()) errors.add("缺少技能名称")
        if (contract.version.isBlank()) errors.add("缺少版本号")
        if (contract.goal.isBlank()) errors.add("缺少目标描述")
        if (contract.timeoutMs <= 0 || contract.timeoutMs > 600_000) errors.add("超时时间越界（1..600000ms）")
        if (contract.maxAttempts !in 1..5) errors.add("最大尝试次数越界（1..5）")
        if (contract.verification == VerificationMode.NONE) errors.add("缺少验证方式（verification）")
        if (contract.postconditions.isEmpty()) warnings.add("未声明后置条件")
        if (!contract.reversible && contract.rollbackPlan.isBlank()) errors.add("不可逆技能必须提供回滚方案")
        if (!contract.reversible && contract.rollbackPlan.isNotBlank()) warnings.add("不可逆技能：执行前需明确确认")
        if (contract.risk == CapabilityRisk.CRITICAL &&
            contract.approval.weight < ApprovalLevel.PREVIEW_CONFIRM.weight
        ) errors.add("极高风险技能必须预览后确认或阻断")
        if (contract.risk == CapabilityRisk.HIGH &&
            contract.approval.weight < ApprovalLevel.CONFIRM.weight
        ) errors.add("高风险技能必须要求确认")
        val privileged = contract.permissions.any { p -> privilegedMarkers.any { p.contains(it, ignoreCase = true) } }
        if (privileged && contract.approval.weight < ApprovalLevel.CONFIRM.weight) {
            errors.add("含特权权限的技能必须要求确认")
        }
        if (contract.risk.weight >= CapabilityRisk.HIGH.weight && !contract.evidenceRequired) {
            errors.add("高风险技能必须要求证据")
        }
        if (contract.inputs.isEmpty()) warnings.add("未声明输入参数")
        if (contract.outputs.isEmpty()) warnings.add("未声明输出结果")
        val body = contract.canonicalText()
        val lower = body.lowercase()
        dangerousTerms.firstOrNull { lower.contains(it) }?.let { errors.add("触碰安全红线：$it") }
        val scan = SkillScanner.scan(body)
        when (scan.risk) {
            SkillScanner.Risk.BLOCK -> errors.add("安全扫描拦截：${scan.hits.joinToString("、")}")
            SkillScanner.Risk.WARN -> warnings.add("安全扫描提示：${scan.hits.joinToString("、")}")
            else -> {}
        }
        if (checkSignature) {
            when {
                contract.signature.isBlank() -> errors.add("缺少契约签名")
                !verifySignature(contract, secret) -> errors.add("契约签名校验失败（条款可能被篡改）")
            }
        }
        return SkillContractValidation(
            valid = errors.isEmpty(),
            errors = errors,
            warnings = warnings,
            risk = contract.risk,
            requiresApproval = contract.requiresApproval
        )
    }

    // ------------------------------------------------------------------ 准入与治理

    fun admit(
        contract: SkillContract,
        now: Long = System.currentTimeMillis(),
        secret: String = DEFAULT_SECRET
    ): ContractAdmission {
        val normalized = contract.copy(
            createdAt = if (contract.createdAt > 0L) contract.createdAt else now,
            signature = ""
        )
        val validation = validate(normalized, checkSignature = false, secret = secret)
        if (!validation.valid) {
            val blocked = normalized.copy(
                status = SkillContractStatus.BLOCKED,
                degradeReason = validation.errors.joinToString("；")
            )
            store(blocked)
            return ContractAdmission(false, blocked, validation, validation.errors.joinToString("；"))
        }
        val signed = sign(
            normalized.copy(status = SkillContractStatus.ADMITTED, degradeReason = ""),
            secret
        )
        store(signed)
        return ContractAdmission(true, signed, validation, "契约结构与安全校验通过")
    }

    fun admitCard(card: SkillCard, now: Long = System.currentTimeMillis()): ContractAdmission =
        admit(fromSkillCard(card, now), now)

    fun admitWeaved(draft: SkillDraft, now: Long = System.currentTimeMillis()): ContractAdmission =
        admit(fromWeaved(draft, now), now)

    fun admitDex(entry: DexEntry, now: Long = System.currentTimeMillis()): ContractAdmission =
        admit(fromDexEntry(entry, now), now)

    fun activate(contractId: String): SkillContract? = synchronized(lock) {
        val c = get(contractId) ?: return null
        if (c.status != SkillContractStatus.ADMITTED && c.status != SkillContractStatus.ACTIVE) return c
        if (!validate(c, checkSignature = true).valid) return c
        val active = c.copy(status = SkillContractStatus.ACTIVE)
        contracts[active.contractId] = active
        persistLocked()
        active
    }

    fun degrade(id: String, reason: String): SkillContract? = synchronized(lock) {
        val c = contracts[id] ?: contracts.values.firstOrNull { it.skillId == id } ?: return null
        val degraded = c.copy(status = SkillContractStatus.DEGRADED, degradeReason = reason.take(200))
        contracts[degraded.contractId] = degraded
        persistLocked()
        degraded
    }

    fun stats(): SkillContractStats = synchronized(lock) {
        var admitted = 0
        var active = 0
        var degraded = 0
        var blocked = 0
        var valid = 0
        contracts.values.forEach { c ->
            if (validate(c, checkSignature = true).valid) valid++
            when (c.status) {
                SkillContractStatus.ADMITTED -> admitted++
                SkillContractStatus.ACTIVE -> active++
                SkillContractStatus.DEGRADED -> degraded++
                SkillContractStatus.BLOCKED -> blocked++
                else -> {}
            }
        }
        SkillContractStats(contracts.size, admitted, active, degraded, blocked, valid)
    }

    fun summary(): String = stats().summary()

    private fun store(contract: SkillContract) {
        synchronized(lock) {
            contracts[contract.contractId] = contract
            while (contracts.size > MAX_CONTRACTS) {
                val eldest = contracts.keys.firstOrNull() ?: break
                contracts.remove(eldest)
            }
            persistLocked()
        }
    }

    // ------------------------------------------------------------------ 从既有技能派生契约

    fun fromSkillCard(card: SkillCard, now: Long = System.currentTimeMillis()): SkillContract {
        val steps = runCatching { ActionCodec.decode(card.steps) }.getOrDefault(emptyList())
        val permissions = LinkedHashSet<String>()
        val sideEffects = LinkedHashSet<String>()
        var risk = CapabilityRisk.LOW
        var reversible = true
        steps.forEach { s ->
            when (s.type) {
                ActionType.OPEN_APP -> {
                    permissions.add("app.launch")
                    sideEffects.add("打开应用 ${s.target}".trim())
                }
                ActionType.TAP_TEXT, ActionType.TAP_ID, ActionType.TAP_DESC,
                ActionType.TAP_POINT, ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE -> {
                    permissions.add("ui.tap")
                    sideEffects.add("界面点击 ${s.target}".trim())
                }
                ActionType.INPUT_TEXT -> {
                    permissions.add("ui.input")
                    sideEffects.add("输入文本")
                }
                ActionType.SWIPE, ActionType.SCROLL_FORWARD -> permissions.add("ui.swipe")
                ActionType.OPEN_URL, ActionType.HTTP -> {
                    permissions.add("network")
                    if (risk.weight < CapabilityRisk.MEDIUM.weight) risk = CapabilityRisk.MEDIUM
                    sideEffects.add("网络访问 ${s.target.take(48)}".trim())
                }
                ActionType.SCRIPT -> {
                    permissions.add("script.execute")
                    risk = CapabilityRisk.HIGH
                    reversible = false
                    sideEffects.add("执行脚本")
                }
                ActionType.VISION_READ, ActionType.SCREENSHOT_CHECK -> permissions.add("screen.read")
                ActionType.CHAT -> permissions.add("chat")
                ActionType.NOTIFY -> permissions.add("notify")
                else -> {}
            }
        }
        if (permissions.isEmpty()) permissions.add("ui.observe")
        val text = (card.goal + " " + card.name + " " + steps.joinToString(" ") { "${it.target} ${it.value}" }).lowercase()
        if (criticalTerms.any { text.contains(it) }) {
            risk = CapabilityRisk.CRITICAL
            reversible = false
        } else if (highRiskTerms.any { text.contains(it) } && risk.weight < CapabilityRisk.HIGH.weight) {
            risk = CapabilityRisk.HIGH
        }
        val approval = when (risk) {
            CapabilityRisk.CRITICAL -> ApprovalLevel.PREVIEW_CONFIRM
            CapabilityRisk.HIGH -> ApprovalLevel.CONFIRM
            else -> ApprovalLevel.NOTIFY
        }
        return SkillContract(
            contractId = "contract:card:${card.id}",
            skillId = "skill-card:${card.id}",
            name = card.name.ifBlank { "未命名技能卡" },
            version = "1",
            goal = card.goal.ifBlank { card.name },
            keywords = card.keywords,
            inputs = emptyList(),
            outputs = listOf("步骤执行结果"),
            preconditions = listOf("无障碍或视觉通道就绪"),
            postconditions = listOf("全部步骤返回成功并通过回读校验"),
            permissions = permissions.toList(),
            sideEffects = sideEffects.toList(),
            risk = risk,
            approval = approval,
            timeoutMs = 30_000,
            maxAttempts = 2,
            idempotent = false,
            reversible = reversible,
            rollbackPlan = if (reversible) "逆序补偿并回到原界面" else "不可逆动作必须明确确认，失败时停止并通知用户",
            verification = VerificationMode.READBACK,
            evidenceRequired = true,
            source = CapabilitySource.LOCAL,
            trust = TrustLevel.LOCAL_TRUSTED,
            createdAt = now
        )
    }

    fun fromWeaved(draft: SkillDraft, now: Long = System.currentTimeMillis()): SkillContract {
        val permissions = draft.steps.map { it.capabilityId }.filter { it.isNotBlank() }.distinct()
        val blocked = draft.steps.any { it.capabilityId.contains("transfer_money") || it.capabilityId.contains("delete_database") || it.capabilityId.contains("escalate") }
        val highRisk = blocked || permissions.any { it in setOf("sync_soul", "set_reminder", "open_url") } ||
            draft.name.contains("删") || draft.description.contains("删")
        val risk = if (blocked) CapabilityRisk.CRITICAL else if (highRisk) CapabilityRisk.HIGH else CapabilityRisk.LOW
        val approval = when (risk) {
            CapabilityRisk.CRITICAL -> ApprovalLevel.BLOCK
            CapabilityRisk.HIGH -> ApprovalLevel.CONFIRM
            else -> ApprovalLevel.NOTIFY
        }
        return SkillContract(
            contractId = "contract:weaved:${draft.id}",
            skillId = "skill-weaved:${draft.id}",
            name = draft.name,
            version = "1",
            goal = draft.description.ifBlank { draft.name },
            keywords = emptyList(),
            inputs = emptyList(),
            outputs = listOf("原子能力执行结果"),
            preconditions = listOf("技能状态为已审批且签名有效"),
            postconditions = listOf("全部白名单原子能力步骤执行成功"),
            permissions = permissions,
            sideEffects = permissions.map { "调用原子能力 $it" },
            risk = risk,
            approval = approval,
            timeoutMs = 30_000,
            maxAttempts = 2,
            idempotent = true,
            reversible = true,
            rollbackPlan = "回滚到上一步状态并通知用户",
            verification = VerificationMode.TEST,
            evidenceRequired = true,
            source = CapabilitySource.LOCAL,
            trust = TrustLevel.LOCAL_TRUSTED,
            createdAt = now
        )
    }

    fun fromDexEntry(entry: DexEntry, now: Long = System.currentTimeMillis()): SkillContract {
        val risk = when {
            entry.blocked -> CapabilityRisk.CRITICAL
            entry.warned -> CapabilityRisk.HIGH
            else -> CapabilityRisk.LOW
        }
        val approval = when {
            entry.blocked -> ApprovalLevel.BLOCK
            entry.warned -> ApprovalLevel.PREVIEW_CONFIRM
            else -> ApprovalLevel.NOTIFY
        }
        return SkillContract(
            contractId = "contract:dex:${entry.id}",
            skillId = "skill-dex:${entry.id}",
            name = entry.name,
            version = "1",
            goal = entry.desc.ifBlank { entry.name },
            keywords = (listOf(entry.cat, entry.src) + entry.hits).filter { it.isNotBlank() }.take(12),
            inputs = emptyList(),
            outputs = listOf("技能资料检索结果"),
            preconditions = listOf("技能正文经 SkillScanner 扫描"),
            postconditions = listOf("技能内容无高危指令"),
            permissions = listOf("skill.dex", "knowledge.read"),
            sideEffects = listOf("读取本地技能库资料"),
            risk = risk,
            approval = approval,
            timeoutMs = 10_000,
            maxAttempts = 1,
            idempotent = true,
            reversible = true,
            rollbackPlan = "只读操作，无需回滚",
            verification = VerificationMode.TEST,
            evidenceRequired = true,
            source = CapabilitySource.LOCAL,
            trust = TrustLevel.LOCAL_TRUSTED,
            createdAt = now
        )
    }

    // ------------------------------------------------------------------ 持久化

    private fun persistLocked() {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            contracts.values.forEach { arr.put(encode(it)) }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    private fun encode(c: SkillContract): JSONObject = JSONObject().apply {
        put("contractId", c.contractId)
        put("skillId", c.skillId)
        put("name", c.name)
        put("version", c.version)
        put("goal", c.goal)
        put("keywords", JSONArray().apply { c.keywords.forEach { put(it) } })
        put("inputs", JSONArray().apply { c.inputs.forEach { put(it) } })
        put("outputs", JSONArray().apply { c.outputs.forEach { put(it) } })
        put("preconditions", JSONArray().apply { c.preconditions.forEach { put(it) } })
        put("postconditions", JSONArray().apply { c.postconditions.forEach { put(it) } })
        put("permissions", JSONArray().apply { c.permissions.forEach { put(it) } })
        put("sideEffects", JSONArray().apply { c.sideEffects.forEach { put(it) } })
        put("risk", c.risk.name)
        put("approval", c.approval.name)
        put("timeoutMs", c.timeoutMs)
        put("maxAttempts", c.maxAttempts)
        put("idempotent", c.idempotent)
        put("reversible", c.reversible)
        put("rollbackPlan", c.rollbackPlan)
        put("verification", c.verification.name)
        put("evidenceRequired", c.evidenceRequired)
        put("source", c.source.name)
        put("trust", c.trust.name)
        put("status", c.status.name)
        put("degradeReason", c.degradeReason)
        put("createdAt", c.createdAt)
        put("signature", c.signature)
    }

    private fun decode(o: JSONObject): SkillContract? {
        val contractId = o.optString("contractId").trim()
        val skillId = o.optString("skillId").trim()
        if (contractId.isBlank() || skillId.isBlank()) return null
        fun list(key: String): List<String> {
            val arr = o.optJSONArray(key) ?: return emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) out.add(arr.optString(i))
            return out
        }
        return SkillContract(
            contractId = contractId,
            skillId = skillId,
            name = o.optString("name"),
            version = o.optString("version", "1"),
            goal = o.optString("goal"),
            keywords = list("keywords"),
            inputs = list("inputs"),
            outputs = list("outputs"),
            preconditions = list("preconditions"),
            postconditions = list("postconditions"),
            permissions = list("permissions"),
            sideEffects = list("sideEffects"),
            risk = runCatching { CapabilityRisk.valueOf(o.optString("risk", "LOW")) }
                .getOrDefault(CapabilityRisk.LOW),
            approval = runCatching { ApprovalLevel.valueOf(o.optString("approval", "NOTIFY")) }
                .getOrDefault(ApprovalLevel.NOTIFY),
            timeoutMs = o.optInt("timeoutMs", 30_000),
            maxAttempts = o.optInt("maxAttempts", 2),
            idempotent = o.optBoolean("idempotent", false),
            reversible = o.optBoolean("reversible", true),
            rollbackPlan = o.optString("rollbackPlan"),
            verification = runCatching { VerificationMode.valueOf(o.optString("verification", "READBACK")) }
                .getOrDefault(VerificationMode.READBACK),
            evidenceRequired = o.optBoolean("evidenceRequired", true),
            source = runCatching { CapabilitySource.valueOf(o.optString("source", "LOCAL")) }
                .getOrDefault(CapabilitySource.LOCAL),
            trust = runCatching { TrustLevel.valueOf(o.optString("trust", "LOCAL_TRUSTED")) }
                .getOrDefault(TrustLevel.LOCAL_TRUSTED),
            status = runCatching { SkillContractStatus.valueOf(o.optString("status", "DRAFT")) }
                .getOrDefault(SkillContractStatus.DRAFT),
            degradeReason = o.optString("degradeReason"),
            createdAt = o.optLong("createdAt", 0L),
            signature = o.optString("signature")
        )
    }

    private fun hmacSha256(text: String, secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
