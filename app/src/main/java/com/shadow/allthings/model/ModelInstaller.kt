package com.shadow.allthings.model

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 外置权重安装器：流式下载 → 边写边算 SHA-256 → 校验通过才原子改名落地。
 *
 * 失败一律不落地：哈希不符直接删除半成品，绝不让“看起来存在”的坏权重进入推理链路。
 * 本类不依赖 Android Context，便于纯 JVM 单测覆盖。
 */
class ModelInstaller(
    private val root: File,
    private val client: OkHttpClient = defaultClient()
) {

    enum class State { NOT_INSTALLED, PARTIAL, READY }

    data class Outcome(
        val ok: Boolean,
        val code: String,
        val detail: String,
        val file: File? = null,
        val sha256: String = "",
        val bytes: Long = 0L
    )

    fun fileFor(spec: ModelSpec): File = File(root, spec.fileName)

    fun partFor(spec: ModelSpec): File = File(root, spec.fileName + ".part")

    fun state(spec: ModelSpec): State = when {
        fileFor(spec).isFile && fileFor(spec).length() > 0 -> State.READY
        partFor(spec).isFile -> State.PARTIAL
        else -> State.NOT_INSTALLED
    }

    fun installedBytes(spec: ModelSpec): Long =
        if (state(spec) == State.READY) fileFor(spec).length() else 0L

    /** 全文件 SHA-256（下载校验与事后复检共用）。 */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 下载并校验。 [url] 与 [pinnedSha256] 由调用方（设置页）提供，
     * 治理门禁先判定，未固定哈希直接拒绝，不会产生任何网络请求。
     */
    fun download(
        spec: ModelSpec,
        url: String,
        pinnedSha256: String,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): Outcome {
        val decision = ModelGovernance.authorizeDownload(spec.id, url, pinnedSha256)
        if (!decision.allowed) return Outcome(false, decision.code, decision.reason)
        root.mkdirs()
        val part = partFor(spec)
        if (part.isFile) part.delete()
        val request = Request.Builder().url(url).get().build()
        val response = try {
            client.newCall(request).execute()
        } catch (t: Throwable) {
            return Outcome(false, "NETWORK_ERROR", "下载失败：${t.message}")
        }
        response.use { resp ->
            if (!resp.isSuccessful) return Outcome(false, "HTTP_${resp.code}", "下载失败：HTTP ${resp.code}")
            val body = resp.body ?: return Outcome(false, "EMPTY_BODY", "下载失败：响应体为空")
            val total = body.contentLength()
            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            try {
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            written += read
                            onProgress(written, total)
                        }
                    }
                }
            } catch (t: Throwable) {
                part.delete()
                return Outcome(false, "WRITE_ERROR", "下载中断：${t.message}")
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(pinnedSha256, ignoreCase = true)) {
                part.delete()
                return Outcome(false, "HASH_MISMATCH", "SHA-256 不符，已删除半成品（实际 $actual）", sha256 = actual, bytes = written)
            }
            val target = fileFor(spec)
            if (target.isFile) target.delete()
            if (!part.renameTo(target)) {
                part.delete()
                return Outcome(false, "RENAME_FAILED", "校验通过但落地失败", bytes = written)
            }
            return Outcome(true, "OK", "已校验并落地 ${spec.displayName}", target, actual, written)
        }
    }

    /** 事后复检：权重文件是否仍与固定哈希一致。 */
    fun verify(spec: ModelSpec, pinnedSha256: String): Boolean {
        val file = fileFor(spec)
        if (!file.isFile || file.length() <= 0) return false
        if (!ModelGovernance.isSha256(pinnedSha256)) return false
        return sha256(file).equals(pinnedSha256, ignoreCase = true)
    }

    fun delete(spec: ModelSpec): Boolean {
        val a = fileFor(spec).delete()
        val b = partFor(spec).delete()
        return a || b
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
