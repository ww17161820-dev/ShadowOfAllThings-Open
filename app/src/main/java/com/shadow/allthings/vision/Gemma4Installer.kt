package com.shadow.allthings.vision

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * Gemma 4 E2B 旗舰多模态大脑装配器（纯本地、零网络、SHA-256 逐字节校验）。
 *
 * GitHub Release 单资产不得超过 2 GiB，因此 3.4 GB 的 Gemma 4 权重随 Release 分卷发布；
 * 用户拿到分卷后在本机一次拼接、校验、落地到 filesDir/models，之后全程离线推理，
 * 与 APK 内封装置权重走同一套 llama.cpp + mtmd 内核，不接任何云端大模型 API。
 */
object Gemma4Installer {

    /** 将若干分卷（或单个完整权重）按顺序拼接并校验哈希后装配为主脑权重。 */
    fun installBrain(context: Context, parts: List<File>, onProgress: (String) -> Unit = {}): Result<File> {
        return assemble(context, VlmRuntime.MODEL_NAME, parts, onProgress)
    }

    /** 装配视觉投影权重。 */
    fun installMmproj(context: Context, source: File, onProgress: (String) -> Unit = {}): Result<File> {
        return assemble(context, VlmRuntime.MMPROJ_NAME, listOf(source), onProgress)
    }

    /** 当前是否已装配完整且哈希匹配的 Gemma 4 大脑与投影。 */
    fun ready(context: Context): Boolean {
        val spec = VlmRuntime.lockedSpec(context, VlmRuntime.MODEL_NAME) ?: return false
        val mmSpec = VlmRuntime.lockedSpec(context, VlmRuntime.MMPROJ_NAME) ?: return false
        val dir = File(context.filesDir, "models")
        val model = File(dir, VlmRuntime.MODEL_NAME)
        val mmproj = File(dir, VlmRuntime.MMPROJ_NAME)
        return model.isFile && model.length() == spec.second && sha256(model).equals(spec.first, true) &&
            mmproj.isFile && mmproj.length() == mmSpec.second && sha256(mmproj).equals(mmSpec.first, true)
    }

    fun status(context: Context): String {
        val spec = VlmRuntime.lockedSpec(context, VlmRuntime.MODEL_NAME) ?: return "锁文件缺失"
        val file = File(File(context.filesDir, "models"), VlmRuntime.MODEL_NAME)
        return when {
            !file.isFile -> "未装配（需 Gemma 4 E2B 权重分卷）"
            file.length() != spec.second -> "装配不完整：${file.length()} / ${spec.second}"
            sha256(file).equals(spec.first, true) -> "Gemma 4 E2B 已装配且 SHA-256 校验通过"
            else -> "哈希不匹配，拒绝加载"
        }
    }

    private fun assemble(
        context: Context,
        targetName: String,
        parts: List<File>,
        onProgress: (String) -> Unit
    ): Result<File> {
        val spec = VlmRuntime.lockedSpec(context, targetName)
            ?: return Result.failure(IllegalStateException("WEIGHT_LOCK_MISSING:$targetName"))
        if (parts.isEmpty() || parts.any { !it.isFile }) {
            return Result.failure(IllegalStateException("PART_FILE_MISSING"))
        }
        val total = parts.sumOf { it.length() }
        if (total != spec.second) {
            return Result.failure(IllegalStateException("SIZE_MISMATCH:$total!=${spec.second}"))
        }
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        val target = File(dir, targetName)
        val tmp = File(dir, "$targetName.part")
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            var written = 0L
            val buf = ByteArray(1024 * 1024)
            tmp.outputStream().use { out ->
                for (part in parts) {
                    part.inputStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                            written += n
                            if (written % (64L * 1024 * 1024) < buf.size) {
                                onProgress("$targetName ${written * 100 / total}%")
                            }
                        }
                    }
                }
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (written != spec.second || !actual.equals(spec.first, true)) {
                tmp.delete()
                throw IllegalStateException("WEIGHT_HASH_MISMATCH:$targetName")
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("WEIGHT_MATERIALIZE_FAILED:$targetName")
            }
            onProgress("$targetName 装配完成")
            target
        }.onFailure { tmp.delete() }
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
