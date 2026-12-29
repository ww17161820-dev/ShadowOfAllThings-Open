package com.shadow.allthings.vision

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

/**
 * 可选 OCR 术语包导入与校验（纯文本词表，不含任何识别模型/权重）。
 *
 * 设计约束：
 *  - 资源包随用户自备，不塞进 APK；缺失时只影响近形字纠正，主流程照常；
 *  - 解压前做路径穿越、大小与扩展名白名单校验，拒绝把任意文件写进 App 私有目录；
 *  - 每个包必须有 manifest.json（name / version / kind），没有就拒绝导入并说明原因。
 */
object ResourcePackManager {

    private const val TAG = "ResourcePack"
    private const val MAX_BYTES = 16L * 1024 * 1024

    enum class Kind(val dir: String, val label: String) {
        OCR("ocr", "OCR 术语包")
    }

    data class Pack(
        val kind: Kind,
        val name: String,
        val version: String,
        val files: Int,
        val bytes: Long,
        val path: String,
        val note: String
    )

    private val ALLOWED_EXT = setOf(
        "json", "txt", "csv", "tsv", "md", "yaml", "yml"
    )

    fun root(context: Context): File = File(context.filesDir, "resources").apply { mkdirs() }

    fun kindDir(context: Context, kind: Kind): File =
        File(root(context), kind.dir).apply { mkdirs() }

    fun list(context: Context): List<Pack> =
        Kind.entries.flatMap { kind ->
            kindDir(context, kind).listFiles()
                ?.filter { it.isDirectory }
                ?.mapNotNull { dir -> readPack(kind, dir) }
                ?: emptyList()
        }

    private fun readPack(kind: Kind, dir: File): Pack? {
        val manifest = File(dir, "manifest.json")
        if (!manifest.isFile) return null
        val json = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ResourcePackManager") { JSONObject(manifest.readText()) }.getOrNull() ?: return null
        val files = dir.listFiles()?.count { it.isFile } ?: 0
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return Pack(
            kind = kind,
            name = json.optString("name").ifBlank { dir.name },
            version = json.optString("version").ifBlank { "未标注" },
            files = files,
            bytes = bytes,
            path = dir.absolutePath,
            note = json.optString("note")
        )
    }

    fun delete(context: Context, kind: Kind, name: String): Boolean {
        val dir = File(kindDir(context, kind), name)
        if (!dir.exists()) return false
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ResourcePackManager") { dir.deleteRecursively() }.getOrDefault(false)
    }

    /**
     * 导入资源包：zip（根目录或单层目录下有 manifest.json）。
     * 任何校验失败都返回失败原因，不落任何半成品文件。
     */
    fun importZip(context: Context, uri: Uri, kind: Kind): Result<Pack> = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ResourcePackManager") {
        val tempRoot = File(root(context), "incoming-${System.nanoTime()}").apply { mkdirs() }
        var total = 0L
        var entries = 0
        val scanned = mutableListOf<File>()
        try {
            context.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name.replace('\\', '/')
                        if (entry.isDirectory) {
                            zip.closeEntry()
                            continue
                        }
                        if (!safeEntry(name)) {
                            zip.closeEntry()
                            continue
                        }
                        total += entry.size.coerceAtLeast(0)
                        if (total > MAX_BYTES) error("资源包超过 ${MAX_BYTES / 1024 / 1024}MB 上限")
                        val target = File(tempRoot, name)
                        target.parentFile?.let { parent -> if (!parent.exists()) parent.mkdirs() }
                        target.outputStream().use { out -> zip.copyTo(out, 64 * 1024) }
                        scanned.add(target)
                        entries++
                        zip.closeEntry()
                    }
                }
            } ?: error("无法读取所选文件")
        } catch (t: Throwable) {
            tempRoot.deleteRecursively()
            throw t
        }
        if (entries == 0) {
            tempRoot.deleteRecursively()
            error("压缩包里没有可用文件（只允许 json/txt/csv/md 等纯文本术语文件）")
        }

        // manifest 允许在根目录或单层子目录
        val manifestFile = File(tempRoot, "manifest.json").takeIf { it.isFile }
            ?: scanned.firstOrNull { it.name == "manifest.json" }
            ?: run { tempRoot.deleteRecursively(); error("缺少 manifest.json（需要 name/version/kind）") }
        val manifest = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ResourcePackManager") { JSONObject(manifestFile.readText()) }
            .getOrElse { tempRoot.deleteRecursively(); error("manifest.json 解析失败：${it.message}") }

        val declaredKind = manifest.optString("kind")
        if (declaredKind.isNotBlank() && !declaredKind.equals(kind.dir, true)) {
            tempRoot.deleteRecursively()
            error("包类型不匹配：manifest 声明 $declaredKind，当前导入位置是 ${kind.dir}")
        }
        val name = manifest.optString("name").ifBlank {
            manifestFile.parentFile?.name.orEmpty().ifBlank { "pack-${System.currentTimeMillis()}" }
        }.replace(Regex("[^A-Za-z0-9_\\-\\u4e00-\\u9fff]"), "-").take(40)
        if (name.isBlank()) {
            tempRoot.deleteRecursively()
            error("manifest 里的 name 无效")
        }

        val payloadRoot = manifestFile.parentFile ?: tempRoot
        val targetDir = File(kindDir(context, kind), name)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ResourcePackManager") { targetDir.deleteRecursively() }
        if (!payloadRoot.renameTo(targetDir)) {
            // 跨分区/已存在时退回逐文件复制
            payloadRoot.copyRecursively(targetDir, overwrite = true)
            payloadRoot.deleteRecursively()
        }
        tempRoot.deleteRecursively()

        readPack(kind, targetDir) ?: run {
            targetDir.deleteRecursively()
            error("导入后校验失败：manifest 不可读")
        }
    }.onFailure {
        Log.w(TAG, "资源包导入失败", it)
    }

    private fun safeEntry(name: String): Boolean {
        if (name.isBlank()) return false
        if (name.startsWith("/") || name.contains("..")) return false
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in ALLOWED_EXT
    }

    /** OCR 术语表：所有 OCR 资源包里的 txt/csv/md 每行一个术语。 */
    fun ocrTerms(context: Context): List<String> {
        val terms = LinkedHashSet<String>()
        val dir = kindDir(context, Kind.OCR)
        dir.listFiles()?.filter { it.isDirectory }?.forEach { pack ->
            pack.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in setOf("txt", "csv", "md", "tsv") }
                .forEach { file ->
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ResourcePackManager") {
                        file.useLines { lines ->
                            lines.take(4000).forEach { line ->
                                val term = line.substringBefore(',').trim()
                                if (term.length in 2..24 && !term.startsWith("#")) terms.add(term)
                            }
                        }
                    }
                }
        }
        return terms.take(8000)
    }

    /** 资源包总览：给设置页一行摘要。 */
    fun summary(context: Context): String {
        val packs = list(context)
        if (packs.isEmpty()) return "未导入任何可选资源包（缺失只影响附属能力，主流程不受影响）"
        return packs.joinToString("；") {
            "${it.kind.label}·${it.name} v${it.version}（${it.files} 文件 / ${it.bytes / 1024}KB）"
        }
    }
}
