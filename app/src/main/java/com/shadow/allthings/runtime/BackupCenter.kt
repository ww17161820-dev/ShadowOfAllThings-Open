package com.shadow.allthings.runtime

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 本地加密备份中心（纯本地文件，零服务器费用、零云端依赖）。
 *
 * 格式：JSON 信封（version / createdAt / salt / iv / data / sha256）；
 * 密钥由用户口令经 PBKDF2-HMAC-SHA256（12 万次）派生，AES-256-GCM 认证加密；
 * 导入时先校验 SHA-256 与 GCM tag，口令错误或文件被篡改一律拒绝。
 */
object BackupCenter {

    const val FORMAT_VERSION = 1
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    data class Header(val version: Int, val createdAt: Long, val bytes: Int)

    fun export(payload: String, passphrase: String, createdAt: Long = System.currentTimeMillis()): String {
        require(passphrase.isNotBlank()) { "备份口令不能为空" }
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        val cipherText = cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        return JSONObject()
            .put("format", "shadow-backup")
            .put("version", FORMAT_VERSION)
            .put("createdAt", createdAt)
            .put("salt", b64.encodeToString(salt))
            .put("iv", b64.encodeToString(iv))
            .put("data", b64.encodeToString(cipherText))
            .put("sha256", sha256(payload.toByteArray(Charsets.UTF_8)))
            .toString()
    }

    /** 导入成功返回原始 JSON 载荷；口令错误、格式不符或篡改返回 null。 */
    fun import(token: String, passphrase: String): String? {
        if (passphrase.isBlank()) return null
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BackupCenter") {
            val obj = JSONObject(token)
            if (obj.optString("format") != "shadow-backup") return null
            if (obj.optInt("version", -1) != FORMAT_VERSION) return null
            val decoder = Base64.getDecoder()
            val salt = decoder.decode(obj.getString("salt"))
            val iv = decoder.decode(obj.getString("iv"))
            val data = decoder.decode(obj.getString("data"))
            val key = deriveKey(passphrase, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            val plain = cipher.doFinal(data)
            val expect = obj.optString("sha256")
            if (expect.isNotBlank() && !expect.equals(sha256(plain), ignoreCase = true)) return null
            String(plain, Charsets.UTF_8)
        }.getOrNull()
    }

    fun header(token: String): Header? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BackupCenter") {
        val obj = JSONObject(token)
        if (obj.optString("format") != "shadow-backup") return null
        Header(
            version = obj.optInt("version", -1),
            createdAt = obj.optLong("createdAt", 0L),
            bytes = obj.optString("data").length
        )
    }.getOrNull()

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val raw = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(raw, "AES")
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
