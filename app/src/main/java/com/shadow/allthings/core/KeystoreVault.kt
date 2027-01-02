package com.shadow.allthings.core

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.util.Base64

/**
 * 主密钥保险箱：数据库口令等机密材料由 Android Keystore 内的 AES-GCM 密钥包裹，
 * 明文只存在于内存中，落盘内容永远是密文。
 */
class KeystoreVault(context: Context) : com.shadow.allthings.data.DbVault {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("shadow_vault", Context.MODE_PRIVATE)

    /** 本次会话内的临时口令：仅在 Keystore 完全不可用时使用，明文绝不落盘。 */
    @Volatile
    private var sessionFallback: String? = null

    /** 最近一次自愈说明（供自我体检报告展示）。 */
    @Volatile
    var lastRecovery: String = ""
        private set

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun masterKey(): SecretKey {
        val ks = keyStore()
        if (ks.containsAlias(ALIAS)) {
            return (ks.getEntry(ALIAS, null) as KeyStore.SecretKeyEntry).secretKey
        }
        val generator = KeyGenerator.getInstance("AES", KEYSTORE)
        generator.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        val key = generator.generateKey()
        if (ks.containsAlias(ALIAS)) return key
        return (keyStore().getEntry(ALIAS, null) as KeyStore.SecretKeyEntry).secretKey
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(1 + iv.size + body.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(body, 0, packed, 1 + iv.size, body.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    fun decrypt(token: String): String {
        val packed = Base64.decode(token, Base64.NO_WRAP)
        val ivSize = packed[0].toInt()
        val iv = packed.copyOfRange(1, 1 + ivSize)
        val body = packed.copyOfRange(1 + ivSize, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    /** 数据库口令：首次启动随机生成 32 字节，之后只从 Keystore 解封。 */
    @Synchronized
    override fun dbPassphrase(): String {
        val stored = prefs.getString(KEY_DB_PASS, null)
        if (stored != null) {
            val decoded = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KeystoreVault") { decrypt(stored) }
                .onFailure {
                    // P1-4：系统升级 / 锁屏凭据变更导致 Keystore 旧密钥失效时，
                    // 绝不崩溃退出：记录自愈事件并重建全新口令，由 ShadowDb 备份异常库后重建。
                    lastRecovery = "Keystore 旧密钥失效（$it），已重建数据库口令"
                    Log.w(TAG, "数据库口令解封失败，触发免疫自愈重建", it)
                }.getOrNull()
            if (decoded != null) return decoded
        }
        sessionFallback?.let { return it }
        val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val fresh = Base64.encodeToString(random, Base64.NO_WRAP)
        val wrapped = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KeystoreVault") { encrypt(fresh) }
            .onFailure { Log.e(TAG, "数据库口令封装失败，本次会话内退化为内存口令（不落盘明文）", it) }
            .getOrNull()
        if (wrapped != null) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KeystoreVault") {
                prefs.edit().putString(KEY_DB_PASS, wrapped).apply()
            }
        } else {
            // Keystore 完全不可用时，仅本次会话内复用同一口令，确保本会话能一致读写；
            // 明文绝不落盘，下次启动由 ShadowDb 免疫自愈重建。
            sessionFallback = fresh
            lastRecovery = "Android Keystore 不可用，已启用会话内临时口令（明文不落盘）"
        }
        return fresh
    }

    /** 清空并重建数据库口令（免疫自愈用）。 */
    @Synchronized
    override fun resetDbPassphrase() {
        sessionFallback = null
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KeystoreVault") {
            prefs.edit().remove(KEY_DB_PASS).apply()
            runCatching { keyStore().deleteEntry(ALIAS) }
        }
    }

    fun putSecret(name: String, value: String) {
        prefs.edit().putString("secret_$name", encrypt(value)).apply()
    }

    fun getSecret(name: String): String? {
        val token = prefs.getString("secret_$name", null) ?: return null
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KeystoreVault") { decrypt(token) }.getOrNull()
    }

    companion object {
        private const val TAG = "ShadowVault"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "shadow_master_key_v1"
        private const val KEY_DB_PASS = "db_passphrase_v1"
    }
}
