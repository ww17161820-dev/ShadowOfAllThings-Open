package com.shadow.allthings.vision

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * 端侧多模态统一大脑（Google Gemma 4 E2B IT Q4_0 + mmproj Q8_0，2026 官方成品权重，llama.cpp mtmd 原生推理）。
 *
 * 文本对话与看图说话共用同一套 Gemma 4 权重，按官方轮次格式 <bos><|turn>user\n...<turn|>\n<|turn>model\n 推理。
 * 铁律：官方成品权重，零训练、零微调，SHA-256 逐项锁定；
 * 仅本机推理，绝不调用云端大模型 API；任何失败如实返回错误，绝不编造视觉描述。
 */
object VlmRuntime {

    const val MODEL_NAME = "shadow-gemma4-e2b.gguf"
    const val MMPROJ_NAME = "shadow-gemma4-mmproj.gguf"
    private const val MODEL_ASSET = "models/$MODEL_NAME"
    private const val MMPROJ_ASSET = "models/$MMPROJ_NAME"
    private const val LOCK_ASSET = "models/shadow_models.lock.json"
    private const val MAX_EDGE = 512

    private val loadResult: Result<Unit> by lazy {
        runCatching {
            System.loadLibrary("c++_shared")
            System.loadLibrary("shadow_vlm")
        }
    }

    val available: Boolean get() = loadResult.isSuccess

    val status: String
        get() = if (available) runCatching { nativeProbe() }.getOrDefault("PROBE_FAIL")
        else "LOAD_FAIL|${loadResult.exceptionOrNull()?.message.orEmpty()}"

    private external fun nativeProbe(): String
    private external fun nativeDescribeImage(
        modelPath: String,
        mmprojPath: String,
        pixels: IntArray,
        width: Int,
        height: Int,
        prompt: String,
        maxTokens: Int
    ): String

    private external fun nativeRelease()

    /** 从锁文件读取指定官方权重的 SHA-256 与体积，缺失即拒绝加载。 */
    fun lockedSpec(context: Context, assetName: String): Pair<String, Long>? = runCatching {
        val text = context.assets.open(LOCK_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = org.json.JSONObject(text)
        val entry = root.optJSONObject("models")?.optJSONObject(assetName) ?: return null
        val sha = entry.optString("sha256", "")
        val bytes = entry.optLong("bytes", -1L)
        if (sha.length != 64 || bytes <= 0) return null
        sha to bytes
    }.getOrNull()

    /** 校验 assets 内权重与锁文件完全一致（不复制，直接校验资产流）；兼容传文件名或 models/ 前缀。 */
    fun verifyAsset(context: Context, assetName: String): Boolean {
        val name = assetName.substringAfterLast('/')
        val spec = lockedSpec(context, name) ?: return false
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            context.assets.open("models/$name").use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    total += n
                }
            }
            total == spec.second && md.digest().joinToString("") { "%02x".format(it) }.equals(spec.first, true)
        }.getOrDefault(false)
    }

    private fun materialize(context: Context, assetName: String): File? {
        val spec = lockedSpec(context, assetName) ?: return null
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        val target = File(dir, assetName)
        if (target.isFile && target.length() == spec.second && sha256(target).equals(spec.first, true)) {
            return target
        }
        val temp = File(dir, "${assetName}.part")
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            context.assets.open(assetName).use { input ->
                FileOutputStream(temp).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        total += n
                    }
                }
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (total != spec.second || !actual.equals(spec.first, true)) {
                temp.delete()
                return null
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                return null
            }
            target
        }.getOrElse {
            temp.delete()
            null
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 准备权重：优先用已按哈希装配到私有目录的 Gemma 4 权重，其次校验 assets 后落盘。 */
    fun prepare(context: Context): Pair<File, File>? {
        if (!available) return null
        val modelSpec = lockedSpec(context, MODEL_NAME) ?: return null
        val mmSpec = lockedSpec(context, MMPROJ_NAME) ?: return null
        val dir = File(context.filesDir, "models")
        val model = File(dir, MODEL_NAME)
        val mmproj = File(dir, MMPROJ_NAME)
        if (model.isFile && model.length() == modelSpec.second && sha256(model).equals(modelSpec.first, true) &&
            mmproj.isFile && mmproj.length() == mmSpec.second && sha256(mmproj).equals(mmSpec.first, true)) {
            return model to mmproj
        }
        if (!verifyAsset(context, MODEL_NAME) || !verifyAsset(context, MMPROJ_NAME)) return null
        val m = materialize(context, MODEL_NAME) ?: return null
        val p = materialize(context, MMPROJ_NAME) ?: return null
        return m to p
    }

    /**
     * 真·端侧看图说话：返回 "OK|描述" 或 "ERR|原因"。
     * 图像先缩放到 Gemma 4 视觉编码器可接受的尺寸，绝不上传、绝不编造。
     */
    fun describe(context: Context, bitmap: Bitmap, prompt: String = "用中文简洁描述这张手机屏幕的内容：", maxTokens: Int = 96): String {
        if (!available) return "ERR|VLM_NATIVE_UNAVAILABLE"
        val paths = prepare(context) ?: return "ERR|VLM_WEIGHT_HASH_MISMATCH"
        val scale = minOf(1f, MAX_EDGE.toFloat() / maxOf(bitmap.width, bitmap.height).toFloat())
        val w = maxOf(1, (bitmap.width * scale).toInt())
        val h = maxOf(1, (bitmap.height * scale).toInt())
        val scaled = if (w == bitmap.width && h == bitmap.height) bitmap
        else Bitmap.createScaledBitmap(bitmap, w, h, true)
        return try {
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            nativeDescribeImage(paths.first.absolutePath, paths.second.absolutePath, pixels, w, h, prompt, maxTokens)
        } catch (t: Throwable) {
            "ERR|${t.javaClass.simpleName}:${t.message.orEmpty()}"
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    fun release() {
        if (available) runCatching { nativeRelease() }
    }
}
