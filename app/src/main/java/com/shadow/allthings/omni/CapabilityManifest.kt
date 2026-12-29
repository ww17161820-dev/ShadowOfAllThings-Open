package com.shadow.allthings.omni

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * v5.1 阶段 4：签名能力护照 / 插件清单。
 *
 * 清单声明身份、能力、约束、权限、版本与来源，正文哈希 + 本地 HMAC 签名防篡改；
 * 导入时逐项校验哈希、签名、有效期，并与当前 89 项能力协议目录核对，未知或被改动的能力一律标出。
 */
data class ManifestCapability(
    val capabilityId: String,
    val name: String,
    val version: String = "1",
    val layer: CapabilityLayer = CapabilityLayer.EXECUTION,
    val risk: CapabilityRisk = CapabilityRisk.MEDIUM,
    val approval: ApprovalLevel = ApprovalLevel.NOTIFY,
    val descriptorHash: String = "",
    val constraints: List<String> = emptyList()
) {
    fun canonicalText(): String = listOf(
        capabilityId, name, version, layer.name, risk.name, approval.name,
        descriptorHash, constraints.joinToString("|")
    ).joinToString("\n")

    /** 不含描述哈希的内容摘要，用于非工具类扩展能力的自校验。 */
    fun contentHash(): String = CapabilityDigest.sha256(
        listOf(
            capabilityId, name, version, layer.name, risk.name, approval.name,
            constraints.joinToString("|")
        ).joinToString("\n")
    )

    companion object {
        fun fromDescriptor(descriptor: CapabilityDescriptor, version: String = "1"): ManifestCapability =
            ManifestCapability(
                capabilityId = descriptor.id,
                name = descriptor.name,
                version = version,
                layer = descriptor.layer,
                risk = descriptor.risk,
                approval = descriptor.approval,
                descriptorHash = CapabilityDigest.sha256(descriptor.canonicalText()),
                constraints = (descriptor.preconditions + listOfNotNull(descriptor.rollback.takeIf { it.isNotBlank() }))
                    .distinct()
            )
    }
}

data class CapabilityManifest(
    val manifestId: String,
    val name: String,
    val version: String,
    val publisher: String,
    val source: CapabilitySource,
    val issuedAt: Long,
    val expiresAt: Long? = null,
    val capabilities: List<ManifestCapability> = emptyList(),
    val permissions: List<String> = emptyList(),
    val constraints: List<String> = emptyList(),
    val description: String = "",
    val bodyHash: String = "",
    val signature: String = ""
) {
    fun canonicalBody(): String {
        val lines = ArrayList<String>()
        lines.add("id=$manifestId")
        lines.add("name=$name")
        lines.add("version=$version")
        lines.add("publisher=$publisher")
        lines.add("source=${source.name}")
        lines.add("issuedAt=$issuedAt")
        lines.add("expiresAt=${expiresAt ?: ""}")
        lines.add("description=$description")
        lines.add("permissions=${permissions.joinToString(",")}")
        lines.add("constraints=${constraints.joinToString(",")}")
        capabilities.sortedBy { it.capabilityId }.forEach { c ->
            lines.add("capability=${c.canonicalText()}")
        }
        return lines.joinToString("\n")
    }

    fun isExpired(now: Long): Boolean = expiresAt != null && now > expiresAt

    fun summary(): String = buildString {
        append("能力护照 ").append(manifestId)
        append("｜").append(name).append(" v").append(version)
        append("｜能力 ").append(capabilities.size).append(" 项")
        append("｜权限 ").append(permissions.size).append(" 条")
        append("｜签名 ").append(if (signature.isBlank()) "无" else signature.take(12))
    }
}

data class ManifestVerification(
    val valid: Boolean,
    val reasons: List<String> = emptyList(),
    val expired: Boolean = false,
    val signatureOk: Boolean = false,
    val hashOk: Boolean = false,
    val unknownCapabilities: List<String> = emptyList(),
    val tamperedCapabilities: List<String> = emptyList(),
    val manifestId: String = ""
) {
    fun summary(): String = buildString {
        append("验签").append(if (valid) "通过" else "失败")
        if (manifestId.isNotBlank()) append("｜").append(manifestId)
        append("｜哈希=").append(if (hashOk) "一致" else "不一致")
        append("｜签名=").append(if (signatureOk) "有效" else "无效")
        if (expired) append("｜已过期")
        if (unknownCapabilities.isNotEmpty()) append("｜未知能力 ").append(unknownCapabilities.joinToString(","))
        if (tamperedCapabilities.isNotEmpty()) append("｜描述被改动 ").append(tamperedCapabilities.joinToString(","))
        if (reasons.isNotEmpty()) append("｜").append(reasons.joinToString("；"))
    }
}

data class ManifestStats(
    val stored: Int,
    val valid: Int,
    val expired: Int,
    val invalid: Int
) {
    fun summary(): String = "能力护照 $stored 份（有效 $valid / 过期 $expired / 无效 $invalid）"
}

object CapabilityManifests {

    const val FORMAT_VERSION = "shadow-capability-manifest-v1"
    const val DEFAULT_SECRET = "shadow-capability-passport-local-v1"

    private const val FIELD_SEP = "\u001F"
    private const val LIST_SEP = "\u001E"
    private const val RECORD_SEP = "===="
    private const val MAX_STORED = 32

    private val lock = Any()
    private val stored = LinkedHashMap<String, CapabilityManifest>()
    private var storageFile: File? = null

    fun attachStorage(file: File) {
        synchronized(lock) {
            storageFile = file
            stored.clear()
            if (file.isFile) {
                val text = runCatching { file.readText() }.getOrDefault("")
                val blocks = ArrayList<String>()
                val buf = StringBuilder()
                text.lineSequence().forEach { line ->
                    if (line.trim() == RECORD_SEP) {
                        if (buf.isNotBlank()) blocks.add(buf.toString())
                        buf.setLength(0)
                    } else {
                        buf.append(line).append('\n')
                    }
                }
                if (buf.isNotBlank()) blocks.add(buf.toString())
                blocks.forEach { block ->
                    val parsed = importText(block)
                    if (parsed != null) stored[parsed.manifestId] = parsed
                }
            }
        }
    }

    fun detachStorageForTest() {
        synchronized(lock) {
            storageFile = null
            stored.clear()
        }
    }

    fun resetForTest() {
        synchronized(lock) {
            stored.clear()
            storageFile = null
        }
    }

    fun storedCount(): Int = synchronized(lock) { stored.size }

    fun load(id: String): CapabilityManifest? = synchronized(lock) { stored[id] }

    fun all(): List<CapabilityManifest> = synchronized(lock) { stored.values.toList() }

    /** 生成本地能力护照：默认覆盖 89 项能力协议，附风险/审批约束并签名。 */
    fun issueLocal(
        now: Long = System.currentTimeMillis(),
        ttlMillis: Long? = null,
        capabilityIds: List<String>? = null,
        name: String = "万物之影本地能力护照",
        publisher: String = "com.shadow.allthings",
        version: String = "1.0",
        secret: String = DEFAULT_SECRET
    ): CapabilityManifest {
        val descriptors = if (capabilityIds == null) {
            ToolProtocolCatalog.all
        } else {
            capabilityIds.mapNotNull { ToolProtocolCatalog.findByCapabilityId(it) }
        }
        val capabilities = descriptors.map { ManifestCapability.fromDescriptor(it) }
        val permissions = descriptors.filter { it.privileged }.map { "privileged:${it.id}" } +
            descriptors.filter { it.requiresApproval }.map { "approval:${it.approval.name.lowercase()}:${it.id}" }
        val constraints = listOf(
            "仅本机确定性执行",
            "高风险动作需明确确认",
            "能力清单变更需重新审批"
        )
        val manifestId = "passport-" + CapabilityDigest.sha256(
            "$name|$version|$now|${capabilities.joinToString(",") { it.capabilityId }}"
        ).take(16)
        val base = CapabilityManifest(
            manifestId = manifestId,
            name = name,
            version = version,
            publisher = publisher,
            source = CapabilitySource.LOCAL,
            issuedAt = now,
            expiresAt = ttlMillis?.let { now + it },
            capabilities = capabilities,
            permissions = permissions.distinct(),
            constraints = constraints,
            description = "本机能力护照：声明当前 89 项能力协议的身份、约束与审批边界。"
        )
        return sign(base, secret)
    }

    fun sign(manifest: CapabilityManifest, secret: String = DEFAULT_SECRET): CapabilityManifest {
        val hash = CapabilityDigest.sha256(manifest.canonicalBody())
        return manifest.copy(bodyHash = hash, signature = hmacSha256(hash, secret))
    }

    fun verify(
        manifest: CapabilityManifest,
        now: Long = System.currentTimeMillis(),
        secret: String = DEFAULT_SECRET,
        verifyCatalog: Boolean = true
    ): ManifestVerification {
        val reasons = ArrayList<String>()
        val expectedHash = CapabilityDigest.sha256(manifest.canonicalBody())
        val hashOk = manifest.bodyHash.isNotBlank() && manifest.bodyHash.equals(expectedHash, ignoreCase = true)
        if (!hashOk) reasons.add("正文哈希不匹配（内容可能被篡改）")
        val expectedSig = hmacSha256(expectedHash, secret)
        val signatureOk = manifest.signature.isNotBlank() && manifest.signature.equals(expectedSig, ignoreCase = true)
        if (!signatureOk) reasons.add("签名校验失败")
        val expired = manifest.isExpired(now)
        if (expired) reasons.add("能力护照已过期")
        val unknown = ArrayList<String>()
        val tampered = ArrayList<String>()
        manifest.capabilities.forEach { cap ->
            if (cap.descriptorHash.isBlank()) {
                reasons.add("能力缺少描述哈希：${cap.capabilityId}")
                return@forEach
            }
            if (verifyCatalog && cap.capabilityId.startsWith("tool:")) {
                val descriptor = ToolProtocolCatalog.findByCapabilityId(cap.capabilityId)
                if (descriptor == null) {
                    unknown.add(cap.capabilityId)
                    reasons.add("未知能力：${cap.capabilityId}")
                } else {
                    val expected = CapabilityDigest.sha256(descriptor.canonicalText())
                    if (!cap.descriptorHash.equals(expected, ignoreCase = true) ||
                        descriptor.name != cap.name ||
                        descriptor.risk != cap.risk ||
                        descriptor.approval != cap.approval
                    ) {
                        tampered.add(cap.capabilityId)
                        reasons.add("能力描述与当前协议不一致：${cap.capabilityId}")
                    }
                }
            } else if (!cap.descriptorHash.equals(cap.contentHash(), ignoreCase = true)) {
                tampered.add(cap.capabilityId)
                reasons.add("扩展能力内容哈希不一致：${cap.capabilityId}")
            }
        }
        val valid = reasons.isEmpty()
        return ManifestVerification(
            valid = valid,
            reasons = reasons,
            expired = expired,
            signatureOk = signatureOk,
            hashOk = hashOk,
            unknownCapabilities = unknown,
            tamperedCapabilities = tampered,
            manifestId = manifest.manifestId
        )
    }

    /** 导出为稳定文本格式，便于二维码、文件、跨设备传输与人工核对。 */
    fun exportText(manifest: CapabilityManifest): String = buildString {
        append("# ").append(FORMAT_VERSION).append('\n')
        append("manifestId=").append(enc(manifest.manifestId)).append('\n')
        append("name=").append(enc(manifest.name)).append('\n')
        append("version=").append(enc(manifest.version)).append('\n')
        append("publisher=").append(enc(manifest.publisher)).append('\n')
        append("source=").append(manifest.source.name).append('\n')
        append("issuedAt=").append(manifest.issuedAt).append('\n')
        append("expiresAt=").append(manifest.expiresAt?.toString().orEmpty()).append('\n')
        append("description=").append(enc(manifest.description)).append('\n')
        append("permissions=").append(encList(manifest.permissions)).append('\n')
        append("constraints=").append(encList(manifest.constraints)).append('\n')
        manifest.capabilities.sortedBy { it.capabilityId }.forEach { c ->
            append("capability=").append(encCap(c)).append('\n')
        }
        append("bodyHash=").append(manifest.bodyHash).append('\n')
        append("signature=").append(manifest.signature).append('\n')
    }

    fun importText(text: String): CapabilityManifest? {
        val raw = text.trim()
        if (raw.isEmpty() || raw.length > 1_500_000) return null
        var id = ""
        var name = ""
        var version = ""
        var publisher = ""
        var source = CapabilitySource.LOCAL
        var issuedAt = 0L
        var expiresAt: Long? = null
        var description = ""
        var permissions: List<String> = emptyList()
        var constraints: List<String> = emptyList()
        val capabilities = ArrayList<ManifestCapability>()
        var bodyHash = ""
        var signature = ""
        raw.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line == RECORD_SEP) return@forEach
            val idx = line.indexOf('=')
            if (idx <= 0) return@forEach
            val key = line.substring(0, idx).trim()
            val value = line.substring(idx + 1).trim()
            when (key) {
                "manifestId" -> id = dec(value)
                "name" -> name = dec(value)
                "version" -> version = dec(value)
                "publisher" -> publisher = dec(value)
                "source" -> source = runCatching { CapabilitySource.valueOf(value) }.getOrDefault(CapabilitySource.LOCAL)
                "issuedAt" -> issuedAt = value.toLongOrNull() ?: 0L
                "expiresAt" -> expiresAt = value.toLongOrNull()
                "description" -> description = dec(value)
                "permissions" -> permissions = decList(value)
                "constraints" -> constraints = decList(value)
                "capability" -> decCap(value)?.let { capabilities.add(it) }
                "bodyHash" -> bodyHash = value
                "signature" -> signature = value
            }
        }
        if (id.isBlank() || name.isBlank() || version.isBlank()) return null
        if (capabilities.size > 500) return null
        return CapabilityManifest(
            manifestId = id,
            name = name,
            version = version,
            publisher = publisher,
            source = source,
            issuedAt = issuedAt,
            expiresAt = expiresAt,
            capabilities = capabilities,
            permissions = permissions,
            constraints = constraints,
            description = description,
            bodyHash = bodyHash,
            signature = signature
        )
    }

    fun save(manifest: CapabilityManifest): Boolean {
        synchronized(lock) {
            stored[manifest.manifestId] = manifest
            while (stored.size > MAX_STORED) {
                val eldest = stored.keys.firstOrNull() ?: break
                stored.remove(eldest)
            }
            return persistLocked()
        }
    }

    fun ensureLocalPassport(now: Long = System.currentTimeMillis()): CapabilityManifest {
        synchronized(lock) {
            val catalogSize = ToolProtocolCatalog.all.size
            val existing = stored.values
                .filter { it.manifestId.startsWith("passport-") && it.capabilities.size == catalogSize }
                .maxByOrNull { it.issuedAt }
            if (existing != null && verify(existing, now).valid) return existing
            if (existing != null) stored.remove(existing.manifestId)
            val issued = issueLocal(now = now)
            stored[issued.manifestId] = issued
            persistLocked()
            return issued
        }
    }

    fun stats(now: Long = System.currentTimeMillis()): ManifestStats = synchronized(lock) {
        var valid = 0
        var expired = 0
        var invalid = 0
        stored.values.forEach { m ->
            val v = verify(m, now)
            if (v.valid) valid++ else invalid++
            if (v.expired) expired++
        }
        ManifestStats(stored.size, valid, expired, invalid)
    }

    fun summary(now: Long = System.currentTimeMillis()): String = stats(now).summary()

    private fun persistLocked(): Boolean {
        val file = storageFile ?: return true
        return runCatching {
            file.parentFile?.mkdirs()
            val text = stored.values.joinToString("\n$RECORD_SEP\n") { exportText(it) }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    private fun encCap(c: ManifestCapability): String = enc(
        listOf(
            c.capabilityId,
            c.name,
            c.version,
            c.layer.name,
            c.risk.name,
            c.approval.name,
            c.descriptorHash,
            c.constraints.joinToString(LIST_SEP)
        ).joinToString(FIELD_SEP)
    )

    private fun decCap(raw: String): ManifestCapability? {
        val s = dec(raw)
        val f = s.split(FIELD_SEP)
        if (f.size < 7) return null
        val capabilityId = f[0]
        val name = f[1]
        if (capabilityId.isBlank() || name.isBlank()) return null
        return ManifestCapability(
            capabilityId = capabilityId,
            name = name,
            version = f.getOrElse(2) { "1" },
            layer = runCatching { CapabilityLayer.valueOf(f[3]) }.getOrDefault(CapabilityLayer.EXECUTION),
            risk = runCatching { CapabilityRisk.valueOf(f[4]) }.getOrDefault(CapabilityRisk.MEDIUM),
            approval = runCatching { ApprovalLevel.valueOf(f[5]) }.getOrDefault(ApprovalLevel.NOTIFY),
            descriptorHash = f[6],
            constraints = f.getOrElse(7) { "" }.split(LIST_SEP).filter { it.isNotBlank() }
        )
    }

    private fun encList(list: List<String>): String = enc(list.joinToString(LIST_SEP))

    private fun decList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return dec(raw).split(LIST_SEP).filter { it.isNotBlank() }
    }

    private fun enc(text: String): String = URLEncoder.encode(text, "UTF-8")

    private fun dec(text: String): String = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)

    private fun hmacSha256(text: String, secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
