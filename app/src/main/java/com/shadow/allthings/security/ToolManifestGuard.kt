package com.shadow.allthings.security

import com.shadow.allthings.omni.ApprovalLevel
import com.shadow.allthings.omni.CapabilityDescriptor
import com.shadow.allthings.omni.CapabilityDigest
import com.shadow.allthings.omni.CapabilityStatus

/**
 * v5.1 阶段 1：工具/技能/MCP 清单基线。
 *
 * 首次见到能力时登记基线；此后描述或约束 schema 变化，必须显式重新审批，
 * 禁止“摘要没变、描述被偷改”后静默重新信任。
 * 现阶段先做进程内基线，后续阶段再持久化到加密库。
 */
data class ToolManifestRecord(
    val capabilityId: String,
    val name: String,
    val version: String,
    val descriptionHash: String,
    val schemaHash: String,
    val digest: String,
    val approvedAt: Long
)

enum class ManifestChange(val label: String) {
    NONE("未变化"),
    NEW_BASELINE("首次登记基线"),
    DESCRIPTION_CHANGED("描述变更"),
    SCHEMA_CHANGED("约束变更"),
    DESCRIPTION_AND_SCHEMA_CHANGED("描述与约束同时变更"),
    UNREGISTERED("未注册能力")
}

data class ManifestCheck(
    val ok: Boolean,
    val change: ManifestChange,
    val requiresReapproval: Boolean,
    val record: ToolManifestRecord,
    val detail: String
)

/**
 * 阶段 6 扩展：一次明确审批的回执。
 * 回执与能力清单基线摘要绑定并带有效期；基线被改动或回执过期后立即失效，
 * 防止“审批一次后描述被偷换仍沿用旧批准”。
 */
data class ToolApprovalReceipt(
    val receiptId: String,
    val capabilityId: String,
    val digest: String,
    val approvalLevel: ApprovalLevel,
    val approvedBy: String,
    val reason: String,
    val approvedAt: Long,
    val validUntil: Long
) {
    fun valid(now: Long): Boolean = now <= validUntil

    fun summary(): String = buildString {
        append("审批回执 ").append(receiptId)
        append("｜").append(capabilityId)
        append("｜").append(approvalLevel.label)
        append("｜审批人=").append(approvedBy)
        append("｜摘要=").append(digest.take(12))
        append("｜有效至=").append(validUntil)
        if (reason.isNotBlank()) append("｜").append(reason.take(60))
    }
}

object ToolManifestGuard {

    private const val DEFAULT_VERSION = "1.0"
    private const val STORAGE_HEADER = "# shadow-tool-manifest-v1"
    private const val DEFAULT_RECEIPT_TTL_MS = 5 * 60_000L
    private const val MAX_RECEIPTS = 64
    private val lock = Any()
    private val baselines = LinkedHashMap<String, ToolManifestRecord>()
    private val pendingReapproval = LinkedHashMap<String, ToolManifestRecord>()
    private val receipts = ArrayDeque<ToolApprovalReceipt>()
    private var receiptSeq = 0L
    private var storageFile: java.io.File? = null

    /**
     * 绑定磁盘基线文件：跨版本启动时能发现工具描述/schema 被改动，
     * 而不是每次重启都重新“首次信任”。文件只存哈希与时间，不存工具参数。
     */
    fun attachStorage(file: java.io.File) {
        synchronized(lock) {
            storageFile = file
            val loaded = LinkedHashMap<String, ToolManifestRecord>()
            runCatching {
                if (file.isFile) {
                    file.readLines(Charsets.UTF_8).forEach { line ->
                        if (line.isBlank() || line.startsWith("#")) return@forEach
                        val p = line.split('\t')
                        if (p.size >= 6) {
                            val record = ToolManifestRecord(
                                capabilityId = p[0],
                                name = "",
                                version = p[1],
                                descriptionHash = p[2],
                                schemaHash = p[3],
                                digest = p[4],
                                approvedAt = p[5].toLongOrNull() ?: 0L
                            )
                            loaded[record.capabilityId] = record
                        }
                    }
                }
            }
            if (loaded.isNotEmpty()) baselines.putAll(loaded)
        }
    }

    fun detachStorageForTest() {
        synchronized(lock) {
            storageFile = null
        }
    }

    fun recordOf(
        descriptor: CapabilityDescriptor,
        version: String = DEFAULT_VERSION,
        now: Long = System.currentTimeMillis()
    ): ToolManifestRecord {
        val descriptionText = listOf(
            descriptor.id, descriptor.name, descriptor.domain, descriptor.description,
            descriptor.tags.joinToString(","), descriptor.layer.name
        ).joinToString("\n")
        val schemaText = listOf(
            descriptor.status.name, descriptor.source.name, descriptor.trust.name, descriptor.risk.name,
            descriptor.approval.name, descriptor.idempotent.toString(), descriptor.reversible.toString(),
            descriptor.privileged.toString(), descriptor.timeoutMs.toString(),
            descriptor.maxAttempts.toString(), descriptor.verifier.name, descriptor.rollback,
            descriptor.preconditions.joinToString("|"), descriptor.postconditions.joinToString("|")
        ).joinToString("\n")
        val descriptionHash = CapabilityDigest.sha256(descriptionText)
        val schemaHash = CapabilityDigest.sha256(schemaText)
        val digest = CapabilityDigest.sha256(
            listOf(descriptor.id, version, descriptionHash, schemaHash).joinToString("|")
        )
        return ToolManifestRecord(
            capabilityId = descriptor.id,
            name = descriptor.name,
            version = version,
            descriptionHash = descriptionHash,
            schemaHash = schemaHash,
            digest = digest,
            approvedAt = now
        )
    }

    /**
     * 检查能力是否与已批准基线一致。首次出现会登记基线；
     * 未注册或描述/约束变化一律要求重新审批。
     */
    fun check(
        descriptor: CapabilityDescriptor,
        version: String = DEFAULT_VERSION,
        now: Long = System.currentTimeMillis()
    ): ManifestCheck {
        if (descriptor.status == CapabilityStatus.UNKNOWN) {
            val record = recordOf(descriptor, version, now)
            return ManifestCheck(
                ok = false,
                change = ManifestChange.UNREGISTERED,
                requiresReapproval = true,
                record = record,
                detail = "未注册能力 ${descriptor.id}，默认拒绝"
            )
        }
        val current = recordOf(descriptor, version, now)
        synchronized(lock) {
            val baseline = baselines[descriptor.id]
            if (baseline == null) {
                baselines[descriptor.id] = current
                persistLocked()
                return ManifestCheck(
                    ok = true,
                    change = ManifestChange.NEW_BASELINE,
                    requiresReapproval = false,
                    record = current,
                    detail = "首次登记能力清单基线"
                )
            }
            val descriptionChanged = baseline.descriptionHash != current.descriptionHash
            val schemaChanged = baseline.schemaHash != current.schemaHash
            val versionChanged = baseline.version != current.version
            val changed = descriptionChanged || schemaChanged || versionChanged
            if (!changed) {
                pendingReapproval.remove(descriptor.id)
                return ManifestCheck(true, ManifestChange.NONE, false, baseline, "清单与基线一致")
            }
            val change = when {
                descriptionChanged && schemaChanged -> ManifestChange.DESCRIPTION_AND_SCHEMA_CHANGED
                descriptionChanged -> ManifestChange.DESCRIPTION_CHANGED
                else -> ManifestChange.SCHEMA_CHANGED
            }
            pendingReapproval[descriptor.id] = current
            return ManifestCheck(
                ok = false,
                change = change,
                requiresReapproval = true,
                record = current,
                detail = "${change.label}，旧摘要 ${baseline.digest.take(12)}…，新摘要 ${current.digest.take(12)}…，需重新审批"
            )
        }
    }

    /** 用户或安全内核明确批准后，更新基线。 */
    fun approve(
        descriptor: CapabilityDescriptor,
        version: String = DEFAULT_VERSION,
        now: Long = System.currentTimeMillis()
    ): ToolManifestRecord {
        val record = recordOf(descriptor, version, now)
        synchronized(lock) {
            baselines[descriptor.id] = record
            pendingReapproval.remove(descriptor.id)
            persistLocked()
        }
        return record
    }

    /** 阶段 6：批准并签发与当前摘要绑定的限时审批回执。 */
    fun approveWithReceipt(
        descriptor: CapabilityDescriptor,
        approvalLevel: ApprovalLevel,
        approvedBy: String = "user",
        reason: String = "",
        validForMs: Long = DEFAULT_RECEIPT_TTL_MS,
        version: String = DEFAULT_VERSION,
        now: Long = System.currentTimeMillis()
    ): ToolApprovalReceipt {
        val record = approve(descriptor, version, now)
        val receipt: ToolApprovalReceipt
        synchronized(lock) {
            receiptSeq++
            receipt = ToolApprovalReceipt(
                receiptId = "appr-$now-$receiptSeq",
                capabilityId = descriptor.id,
                digest = record.digest,
                approvalLevel = approvalLevel,
                approvedBy = approvedBy.ifBlank { "user" },
                reason = reason.take(160),
                approvedAt = now,
                validUntil = now + validForMs.coerceAtLeast(1_000L)
            )
            receipts.addLast(receipt)
            while (receipts.size > MAX_RECEIPTS) receipts.removeFirst()
        }
        return receipt
    }

    /** 校验回执：未过期、与基线摘要一致；传入当前描述符时还要求描述符当前摘要仍一致。 */
    fun verifyReceipt(
        receipt: ToolApprovalReceipt,
        descriptor: CapabilityDescriptor? = null,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        if (!receipt.valid(now)) return false
        val baseline = baseline(receipt.capabilityId) ?: return false
        if (baseline.digest != receipt.digest) return false
        if (descriptor != null) {
            if (descriptor.id != receipt.capabilityId) return false
            val current = recordOf(descriptor, baseline.version, now)
            if (current.digest != receipt.digest) return false
        }
        return true
    }

    fun pendingReapprovals(): List<String> = synchronized(lock) { pendingReapproval.keys.toList() }

    fun receipts(limit: Int = 20): List<ToolApprovalReceipt> = synchronized(lock) {
        receipts.toList().takeLast(limit.coerceAtLeast(1))
    }

    fun lastReceipt(): ToolApprovalReceipt? = synchronized(lock) { receipts.lastOrNull() }

    fun baseline(capabilityId: String): ToolManifestRecord? =
        synchronized(lock) { baselines[capabilityId] }

    fun baselineCount(): Int = synchronized(lock) { baselines.size }

    fun summary(): String = synchronized(lock) {
        buildString {
            append("清单基线 ").append(baselines.size).append(" 项")
            if (pendingReapproval.isNotEmpty()) append("｜待重新审批 ").append(pendingReapproval.size).append(" 项")
            if (receipts.isNotEmpty()) append("｜审批回执 ").append(receipts.size).append(" 条")
        }
    }

    fun resetForTest() {
        synchronized(lock) {
            baselines.clear()
            pendingReapproval.clear()
            receipts.clear()
            receiptSeq = 0L
            storageFile = null
        }
    }

    private fun persistLocked() {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val text = buildString {
                appendLine(STORAGE_HEADER)
                for (record in baselines.values) {
                    append(record.capabilityId).append('\t')
                    append(record.version).append('\t')
                    append(record.descriptionHash).append('\t')
                    append(record.schemaHash).append('\t')
                    append(record.digest).append('\t')
                    append(record.approvedAt).append('\n')
                }
            }
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        }
    }
}
