package com.shadow.allthings.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * 图标模板库：从相册/文件导入，或从当前截图裁剪，保存为 PNG 供 OpenCV 匹配。
 */
class TemplateStore(private val context: Context) {

    data class Template(val name: String, val file: File, val addedAt: Long) {
        val sizeBytes: Long get() = file.length()
    }

    private val dir: File get() = File(context.filesDir, "templates").apply { mkdirs() }

    fun list(): List<Template> = dir.listFiles { f ->
        f.isFile && f.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp")
    }?.map { Template(it.nameWithoutExtension, it, it.lastModified()) }
        ?.sortedByDescending { it.addedAt }
        .orEmpty()

    fun bitmap(name: String): Bitmap? {
        val file = list().firstOrNull { it.name == name }?.file ?: return null
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateStore") { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    fun import(uri: Uri, name: String? = null): Result<Template> = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateStore") {
        val display = name?.takeIf { it.isNotBlank() } ?: queryDisplayName(uri) ?: "图标模板"
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it)
        } ?: error("无法读取所选图片")
        save(bitmap, display)
    }

    fun save(bitmap: Bitmap, name: String): Template {
        val safe = sanitize(name)
        val file = File(dir, "$safe.png")
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return Template(safe, file, System.currentTimeMillis())
    }

    fun cropFromScreen(screen: Bitmap, left: Int, top: Int, width: Int, height: Int, name: String): Result<Template> =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateStore") {
            val l = left.coerceIn(0, screen.width - 1)
            val t = top.coerceIn(0, screen.height - 1)
            val w = width.coerceAtMost(screen.width - l)
            val h = height.coerceAtMost(screen.height - t)
            require(w > 4 && h > 4) { "裁剪区域太小" }
            save(Bitmap.createBitmap(screen, l, t, w, h), name)
        }

    fun delete(name: String) {
        list().firstOrNull { it.name == name }?.file?.delete()
    }

    private fun sanitize(raw: String): String {
        val base = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .take(40)
            .ifBlank { "template" }
        var candidate = base
        var index = 1
        while (File(dir, "$candidate.png").exists()) {
            candidate = "${base}_${index++}"
        }
        return candidate
    }

    private fun queryDisplayName(uri: Uri): String? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("TemplateStore") {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) {
                cursor.getString(column)?.substringBeforeLast('.')
            } else null
        }
    }.getOrNull()
}
