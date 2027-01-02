package com.shadow.allthings.migrate

import android.content.ContentValues
import android.graphics.Bitmap
import android.util.Log
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.shadow.allthings.core.ShadowRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 灵魂迁徙：把技能卡、错题本、沙箱工具、工作流与设置打成一个加密包，跨设备离线搬迁。
 *
 * 关键点：密钥必须由"用户口令"派生（PBKDF2），不能用本机 Keystore 密钥——
 * Keystore 密钥离开这台手机就解不开，违背"跨设备迁徙"的目的。
 * 云端 API Key 等敏感凭证一律不进包。
 */
object SoulMigrator {

    private const val TAG = "SoulMigrator"
    private const val MAGIC = "SHADOW_SOUL1"   // 12 字节
    private const val ITERATIONS = 20_000
    private const val SALT_LEN = 16
    private const val IV_LEN = 12

    data class Summary(
        var skills: Int = 0, var mistakes: Int = 0,
        var tools: Int = 0, var workflows: Int = 0
    )

    // ------------------------------------------------------------ 加密封装

    /** PBKDF2 派生密钥 + AES/GCM 加密。格式：MAGIC + salt(16) + iv(12) + 密文。 */
    fun seal(plain: String, passphrase: String): ByteArray {
        require(passphrase.length >= 6) { "迁徙口令至少 6 位" }
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(128, iv))
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return MAGIC.toByteArray() + salt + iv + body
    }

    /** 解包：口令错误或包被篡改都会抛异常，绝不返回半吊子数据。 */
    fun open(bytes: ByteArray, passphrase: String): String {
        val magic = MAGIC.toByteArray()
        require(bytes.size > magic.size + SALT_LEN + IV_LEN) { "包太小，不是合法的灵魂包" }
        require(bytes.copyOfRange(0, magic.size).contentEquals(magic)) { "包魔数不符，不是影子意识灵魂包" }
        val salt = bytes.copyOfRange(magic.size, magic.size + SALT_LEN)
        val iv = bytes.copyOfRange(magic.size + SALT_LEN, magic.size + SALT_LEN + IV_LEN)
        val body = bytes.copyOfRange(magic.size + SALT_LEN + IV_LEN, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
        return SecretKeySpec(key.encoded, "AES")
    }

    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------ 打包 / 解包

    /** 收集当前设备的灵魂数据（不含任何云端密钥）。 */
    fun exportJson(runtime: ShadowRuntime): String {
        val root = JSONObject()
        root.put("app", "com.shadow.allthings")
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())

        val skills = JSONArray()
        runtime.memory.skills().forEach {
            skills.put(JSONObject()
                .put("name", it.name).put("goal", it.goal)
                .put("keywords", it.keywords.joinToString(","))
                .put("steps", it.steps).put("success", it.successCount)
                .put("fail", it.failCount).put("avg", it.avgMs))
        }
        root.put("skills", skills)

        val mistakes = JSONArray()
        runtime.memory.mistakes().forEach {
            mistakes.put(JSONObject().put("goal", it.goal).put("reason", it.reason)
                .put("steps", it.steps).put("hits", it.hits))
        }
        root.put("mistakes", mistakes)

        val tools = JSONArray()
        runtime.memory.tools().forEach {
            tools.put(JSONObject().put("name", it.name).put("runtime", it.runtime)
                .put("code", it.code).put("description", it.description))
        }
        root.put("tools", tools)

        val flows = JSONArray()
        runtime.workflows.all().forEach {
            flows.put(JSONObject().put("name", it.name)
                .put("trigger", it.trigger).put("steps", it.steps))
        }
        root.put("workflows", flows)

        val settings = runtime.settings
        root.put("settings", JSONObject()
            .put("voiceEnabled", settings.voiceEnabled)
            .put("speechRate", settings.speechRate.toDouble())
            .put("swarmEnabled", settings.swarmEnabled)
            .put("autoSkillLearn", settings.autoSkillLearn))
        return root.toString()
    }

    /** 解包并写入本机库。逐条插入，重复名称的技能卡会保留两份（各自战绩不同）。 */
    fun restore(json: String, runtime: ShadowRuntime): Summary {
        val root = JSONObject(json)
        require(root.optString("app") == "com.shadow.allthings") { "这不是影子意识的灵魂包" }
        val db = runtime.db
        val now = System.currentTimeMillis()
        val summary = Summary()

        fun ContentValues.putNullable(key: String, value: String?) = put(key, value ?: "")

        root.optJSONArray("skills")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val values = ContentValues().apply {
                    putNullable("name", o.optString("name"))
                    putNullable("goal", o.optString("goal"))
                    putNullable("keywords", o.optString("keywords"))
                    putNullable("steps", o.optString("steps"))
                    put("success_count", o.optInt("success"))
                    put("fail_count", o.optInt("fail"))
                    put("avg_ms", o.optLong("avg"))
                    put("created_at", now)
                    put("last_used", now)
                }
                db.insert("skills", values)
                summary.skills++
            }
        }
        root.optJSONArray("mistakes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                db.insert("mistakes", ContentValues().apply {
                    putNullable("goal", o.optString("goal"))
                    putNullable("reason", o.optString("reason"))
                    putNullable("steps", o.optString("steps"))
                    put("hits", o.optInt("hits", 1))
                    put("created_at", now)
                })
                summary.mistakes++
            }
        }
        root.optJSONArray("tools")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                db.insert("tools", ContentValues().apply {
                    putNullable("name", o.optString("name"))
                    putNullable("runtime", o.optString("runtime"))
                    putNullable("code", o.optString("code"))
                    putNullable("description", o.optString("description"))
                })
                summary.tools++
            }
        }
        root.optJSONArray("workflows")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                db.insert("workflows", ContentValues().apply {
                    putNullable("name", o.optString("name"))
                    putNullable("trigger", o.optString("trigger"))
                    putNullable("steps", o.optString("steps"))
                    put("enabled", 1)
                    put("last_run", 0L)
                })
                summary.workflows++
            }
        }
        root.optJSONObject("settings")?.let { s ->
            val settings = runtime.settings
            if (s.has("voiceEnabled")) settings.voiceEnabled = s.optBoolean("voiceEnabled")
            if (s.has("speechRate")) settings.speechRate = s.optDouble("speechRate").toFloat()
            if (s.has("swarmEnabled")) settings.swarmEnabled = s.optBoolean("swarmEnabled")
            if (s.has("autoSkillLearn")) settings.autoSkillLearn = s.optBoolean("autoSkillLearn")
        }
        Log.i(TAG, "灵魂迁入完成 $summary")
        return summary
    }

    // ------------------------------------------------------------ 二维码

    /**
     * 二维码只承载"包摘要 + 口令提示 + 条数"，用于另一台设备核对包没被换掉。
     * 整个加密包通常几十 KB~几 MB，塞不进二维码，绝不假装能扫一下就搬完。
     */
    fun qrBitmap(content: String, size: Int = 512): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bitmap.setPixel(x, y, if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            }
        }
        return bitmap
    }
}
