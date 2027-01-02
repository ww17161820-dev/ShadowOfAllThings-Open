package com.shadow.allthings.vision

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Gemma 4 E2B 多模态大脑「一键装配」入口（设置 → 大脑与记忆）。
 *
 * GitHub Release 单资产上限 2 GiB，3.4 GB 官方成品权重以两个分卷 + 视觉投影发布。
 * 本装配器把「下载 → 逐件 SHA-256 校验 → 按顺序拼接 → 与锁文件复核 → 清理中间文件」
 * 收成一次点击，避免用户手工拼接；下载仅获取官方成品权重，推理全程本机，绝不接云端大模型 API。
 */
object Gemma4OneTapInstaller {

    private const val RELEASE_BASE =
        "https://github.com/ww17161820-dev/ShadowOfAllThings-Open/releases/download/v5.6.14-gemma4/"
    private const val PART1 = "gemma4-e2b-part1.bin"
    private const val PART2 = "gemma4-e2b-part2.bin"
    private const val MMPROJ = "gemma4-e2b-mmproj.gguf"

    /** 与 SHA256SUMS-5.6.14-gemma4.txt 逐项一致；拼接后总哈希另由 shadow_brain.lock.json 复核。 */
    private val EXPECTED = mapOf(
        PART1 to "6330ba2fd2e41dfbb56d95e338beb860c8ec16507052cb4e60efe3d9d284643b",
        PART2 to "ec735dfbbf6b761caa0e1a7eecba5e9e8aa30d76bf73dce0ccc6b67709863634",
        MMPROJ to "042cc2561806cd3b5cb5efb25cab76911e3100c43cc09d854904f921924b1429"
    )

    fun status(context: Context): String {
        val brain = Gemma4Installer.status(context)
        val spec = VlmRuntime.lockedSpec(context, VlmRuntime.MMPROJ_NAME) ?: return "$brain｜投影锁文件缺失"
        val mm = File(File(context.filesDir, "models"), VlmRuntime.MMPROJ_NAME)
        val mmState = when {
            !mm.isFile -> "投影未装配"
            mm.length() != spec.second -> "投影装配不完整"
            sha256(mm).equals(spec.first, true) -> "视觉投影已装配"
            else -> "投影哈希不匹配"
        }
        return "$brain｜$mmState"
    }

    fun ready(context: Context): Boolean = Gemma4Installer.ready(context)

    /** 一键从 Release 下载三个官方权重文件、校验并装配；已装配则直接成功返回。 */
    fun installFromRelease(context: Context, onProgress: (String) -> Unit = {}): Result<Unit> {
        if (ready(context)) {
            onProgress("Gemma 4 大脑与视觉投影均已装配")
            return Result.success(Unit)
        }
        val dir = File(context.filesDir, "models/gemma4_download").apply { mkdirs() }
        return runCatching {
            for ((name, expected) in EXPECTED) {
                val target = File(dir, name)
                if (!(target.isFile && sha256(target).equals(expected, true))) {
                    onProgress("下载 $name …")
                    download(RELEASE_BASE + name, target, expected, onProgress)
                }
                onProgress("$name 校验通过")
            }
            val parts = listOf(File(dir, PART1), File(dir, PART2))
            Gemma4Installer.installBrain(context, parts, onProgress).getOrThrow()
            Gemma4Installer.installMmproj(context, File(dir, MMPROJ), onProgress).getOrThrow()
            dir.listFiles()?.forEach { it.delete() }
            onProgress("Gemma 4 多模态大脑装配完成，SHA-256 校验通过")
        }.onFailure { onProgress("装配失败：${it.message}") }
    }

    /** 从用户已下载的本地分卷（或完整 gguf + mmproj）装配，按文件名自动识别顺序。 */
    fun installFromLocal(context: Context, files: List<File>, onProgress: (String) -> Unit = {}): Result<Unit> {
        if (files.isEmpty()) return Result.failure(IllegalStateException("未选择文件"))
        val mm = files.firstOrNull { it.name.contains("mmproj", true) }
        val parts = files.filter { !it.name.contains("mmproj", true) }.sortedBy {
            when {
                it.name.contains("part1", true) -> 0
                it.name.contains("part2", true) -> 1
                else -> 2
            }
        }
        return runCatching {
            if (parts.isNotEmpty()) Gemma4Installer.installBrain(context, parts, onProgress).getOrThrow()
            if (mm != null) Gemma4Installer.installMmproj(context, mm, onProgress).getOrThrow()
            if (!ready(context)) {
                throw IllegalStateException("请同时选择 part1 + part2（或完整主脑 gguf）与 mmproj 视觉投影")
            }
            onProgress("Gemma 4 多模态大脑装配完成，SHA-256 校验通过")
        }.onFailure { onProgress("装配失败：${it.message}") }
    }

    /**
     * 断点续传下载（对标 PocketPal AI `DownloadEngine.attempt(offset)`）：
     * 3.4 GB 多模态权重在移动网络中断后不重头再来，服务端支持 Range(206) 时从已落盘偏移继续，
     * 最终仍对完整文件做 SHA-256 硬校验，杜绝半包/错包装配。
     */
    internal fun download(url: String, target: File, expectedSha: String, onProgress: (String) -> Unit) {
        val offset = if (target.isFile) target.length() else 0L
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            if (offset > 0L) setRequestProperty("Range", "bytes=$offset-")
        }
        val code = conn.responseCode
        val append = code == HttpURLConnection.HTTP_PARTIAL && offset > 0L
        if (code !in 200..299) {
            conn.disconnect()
            throw IllegalStateException("${target.name} 下载失败 HTTP $code")
        }
        val md = MessageDigest.getInstance("SHA-256")
        var total = if (append) {
            target.inputStream().use { digestStream(it, md) }
            onProgress("${target.name} 断点续传：已复用 ${offset / (1024 * 1024)} MB")
            offset
        } else {
            if (target.exists()) target.delete()
            0L
        }
        var lastReport = total - (total % (64L * 1024 * 1024))
        conn.inputStream.use { input ->
            FileOutputStream(target, append).use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    md.update(buf, 0, n)
                    total += n
                    if (total - lastReport >= 64L * 1024 * 1024) {
                        lastReport = total
                        onProgress("${target.name} 已下载 ${total / (1024 * 1024)} MB")
                    }
                }
            }
        }
        conn.disconnect()
        val actual = md.digest().joinToString("") { "%02x".format(it) }
        if (!actual.equals(expectedSha, true)) {
            target.delete()
            throw IllegalStateException("${target.name} 下载哈希不匹配，已拒绝装配")
        }
    }

    private fun digestStream(input: java.io.InputStream, md: MessageDigest): Long {
        val buf = ByteArray(256 * 1024)
        var count = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
            count += n
        }
        return count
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
}
