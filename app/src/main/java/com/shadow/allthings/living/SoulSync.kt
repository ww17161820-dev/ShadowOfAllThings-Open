package com.shadow.allthings.living

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class SyncEntry(
    val key: String,
    val value: String,
    val lamport: Long,
    val deviceId: String,
    val deleted: Boolean = false,
    val at: Long = 0L
)

data class MergeResult(
    val applied: Int,
    val ignored: Int,
    val entries: List<SyncEntry>
)

/** 端到端加密：口令 + 随机盐 PBKDF2-HMAC-SHA256 派生 AES-256 密钥，AES-GCM 认证加密。 */
object SoulCipher {
    private const val ITERATIONS = 20_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12

    private fun derive(passphrase: String, salt: ByteArray): SecretKeySpec {
        require(passphrase.isNotEmpty()) { "配对口令不能为空" }
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(key, "AES")
    }

    fun encrypt(plain: ByteArray, passphrase: String): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { rnd.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, derive(passphrase, salt), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain)
        return salt + iv + ct
    }

    fun decrypt(blob: ByteArray, passphrase: String): ByteArray {
        require(blob.size > SALT_BYTES + IV_BYTES + 16) { "密文长度非法" }
        val salt = blob.copyOfRange(0, SALT_BYTES)
        val iv = blob.copyOfRange(SALT_BYTES, SALT_BYTES + IV_BYTES)
        val ct = blob.copyOfRange(SALT_BYTES + IV_BYTES, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, derive(passphrase, salt), GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }
}

/**
 * 跨设备不灭记忆同步节点（纯本地协议 + Loopback 可测）：
 * 加密增量导出、Lamport 时钟冲突收敛、删除墓碑。真实局域网传输由底层承载（mDNS/UDP/A2A）。
 */
class SoulSyncNode(
    val deviceId: String,
    val soul: LivingSoul? = null
) {
    private val entries = LinkedHashMap<String, SyncEntry>()
    private var lamport = 0L

    fun put(key: String, value: String, at: Long = System.currentTimeMillis()): SyncEntry {
        lamport += 1
        val e = SyncEntry(key, value, lamport, deviceId, false, at)
        entries[key] = e
        return e
    }

    fun delete(key: String, at: Long = System.currentTimeMillis()): SyncEntry? {
        val old = entries[key] ?: return null
        lamport = maxOf(lamport, old.lamport) + 1
        val e = SyncEntry(key, "", lamport, deviceId, true, at)
        entries[key] = e
        return e
    }

    fun value(key: String): String? = entries[key]?.takeIf { !it.deleted }?.value
    fun entries(): List<SyncEntry> = entries.values.toList()
    fun exportDelta(sinceLamport: Long = 0L): List<SyncEntry> = entries.values.filter { it.lamport > sinceLamport }

    fun merge(remote: List<SyncEntry>): MergeResult {
        var applied = 0
        var ignored = 0
        for (r in remote) {
            val cur = entries[r.key]
            val wins = cur == null ||
                r.lamport > cur.lamport ||
                (r.lamport == cur.lamport && r.deviceId > cur.deviceId)
            if (wins) {
                entries[r.key] = r
                lamport = maxOf(lamport, r.lamport)
                applied++
            } else {
                ignored++
            }
        }
        return MergeResult(applied, ignored, entries.values.toList())
    }

    fun encodeDelta(passphrase: String, sinceLamport: Long = 0L): ByteArray {
        val text = exportDelta(sinceLamport).joinToString("\n") { encodeEntry(it) }
        return SoulCipher.encrypt(text.toByteArray(Charsets.UTF_8), passphrase)
    }

    fun applyEncrypted(blob: ByteArray, passphrase: String): MergeResult {
        val text = String(SoulCipher.decrypt(blob, passphrase), Charsets.UTF_8)
        val list = text.split("\n").filter { it.isNotBlank() }.map { decodeEntry(it) }
        return merge(list)
    }

    /** 双端交换增量并收敛；返回（本端应用结果, 对端应用结果）。 */
    fun syncWith(peer: SoulSyncNode, passphrase: String): Pair<MergeResult, MergeResult> {
        val fromPeer = applyEncrypted(peer.encodeDelta(passphrase), passphrase)
        val toPeer = peer.applyEncrypted(encodeDelta(passphrase), passphrase)
        return fromPeer to toPeer
    }

    private fun encodeEntry(e: SyncEntry): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return listOf(
            enc.encodeToString(e.key.toByteArray(Charsets.UTF_8)),
            enc.encodeToString(e.value.toByteArray(Charsets.UTF_8)),
            e.lamport.toString(),
            enc.encodeToString(e.deviceId.toByteArray(Charsets.UTF_8)),
            if (e.deleted) "1" else "0",
            e.at.toString()
        ).joinToString("\t")
    }

    private fun decodeEntry(line: String): SyncEntry {
        val dec = Base64.getUrlDecoder()
        val p = line.split("\t")
        require(p.size == 6) { "同步条目格式非法" }
        return SyncEntry(
            key = String(dec.decode(p[0]), Charsets.UTF_8),
            value = String(dec.decode(p[1]), Charsets.UTF_8),
            lamport = p[2].toLong(),
            deviceId = String(dec.decode(p[3]), Charsets.UTF_8),
            deleted = p[4] == "1",
            at = p[5].toLong()
        )
    }
}
