package com.shadow.allthings.documents

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.shadow.allthings.vision.OcrEngine
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * 纯原生本地文档与长图直读器（NativeDocumentReader）。
 *
 * - TXT / CSV / JSON：纯 Kotlin 直接解析，不依赖任何第三方 Office/PDF 阅读器；
 * - PDF：系统内置 PdfRenderer 渲染页面 + 内置 OCR 分块直读；
 * - 相册长图：内置 OCR 分块直读，自动合并为带页码/分块的正文，交给博士大脑总结、问答与计算。
 */
object NativeDocumentReader {

    data class Chunk(val index: Int, val page: Int?, val text: String)
    data class DocumentResult(
        val kind: String,
        val title: String,
        val text: String,
        val chunks: List<Chunk>,
        val tables: List<List<List<String>>> = emptyList(),
        val metadata: Map<String, String> = emptyMap(),
        val summary: String = "",
        val ok: Boolean = true,
        val error: String = ""
    )

    private val TEXT_EXT = setOf("txt", "md", "log", "text", "csv", "tsv", "json", "xml", "html", "htm", "ini", "conf")
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "bmp")

    fun readBytes(name: String, bytes: ByteArray, mime: String = ""): DocumentResult {
        val ext = name.substringAfterLast('.', "").lowercase()
        val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrElse { "" }
        return when {
            ext == "json" || mime.contains("json") -> parseJson(name, text)
            ext == "csv" || ext == "tsv" || mime.contains("csv") -> parseCsv(name, text, delimiter = if (ext == "tsv") '\t' else ',')
            else -> parseText(name, text)
        }
    }

    fun readTextFile(name: String, text: String): DocumentResult {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "json" -> parseJson(name, text)
            "csv", "tsv" -> parseCsv(name, text, if (ext == "tsv") '\t' else ',')
            else -> parseText(name, text)
        }
    }

    fun parseText(name: String, text: String): DocumentResult {
        val clean = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (clean.isEmpty()) {
            return DocumentResult("txt", name, "", emptyList(), ok = false, error = "文本内容为空")
        }
        val chunks = chunk(clean)
        return DocumentResult(
            kind = "txt",
            title = name,
            text = clean,
            chunks = chunks,
            metadata = mapOf("chars" to clean.length.toString(), "lines" to clean.lines().size.toString()),
            summary = outline(clean, chunks.size, "文本")
        )
    }

    /** RFC4180 风格 CSV/TSV 解析：支持引号、转义引号、单元格内换行。 */
    fun parseCsv(name: String, text: String, delimiter: Char = ','): DocumentResult {
        val rows = ArrayList<List<String>>()
        val row = ArrayList<String>()
        val cell = StringBuilder()
        var inQuote = false
        var i = 0
        val src = text.replace("\r\n", "\n").replace('\r', '\n')
        while (i < src.length) {
            val c = src[i]
            if (inQuote) {
                if (c == '"') {
                    if (i + 1 < src.length && src[i + 1] == '"') {
                        cell.append('"'); i++
                    } else inQuote = false
                } else cell.append(c)
            } else {
                when (c) {
                    '"' -> inQuote = true
                    delimiter -> { row.add(cell.toString().trim()); cell.clear() }
                    '\n' -> {
                        row.add(cell.toString().trim()); cell.clear()
                        if (row.any { it.isNotEmpty() }) rows.add(row.toList())
                        row.clear()
                    }
                    else -> cell.append(c)
                }
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row.add(cell.toString().trim())
            if (row.any { it.isNotEmpty() }) rows.add(row.toList())
        }
        if (rows.isEmpty()) return DocumentResult("csv", name, "", emptyList(), ok = false, error = "CSV 没有有效行")
        val header = rows.first()
        val flat = buildString {
            rows.forEachIndexed { idx, r ->
                if (idx == 0) append("表头：").append(r.joinToString(" | ")).append("\n")
                else append("第${idx}行：").append(
                    r.mapIndexed { ci, v -> "${header.getOrElse(ci) { "列${ci + 1}" }}=$v" }.joinToString("；")
                ).append("\n")
            }
        }.trim()
        val chunks = chunk(flat)
        return DocumentResult(
            kind = "csv",
            title = name,
            text = flat,
            chunks = chunks,
            tables = listOf(rows),
            metadata = mapOf(
                "rows" to rows.size.toString(),
                "cols" to header.size.toString(),
                "header" to header.joinToString(",")
            ),
            summary = outline(flat, chunks.size, "表格") + "\n表头：${header.joinToString(" | ")}；共 ${rows.size - 1} 行数据"
        )
    }

    fun parseJson(name: String, text: String): DocumentResult {
        val clean = text.trim()
        if (clean.isEmpty()) return DocumentResult("json", name, "", emptyList(), ok = false, error = "JSON 为空")
        val flat = runCatching {
            val lines = ArrayList<String>()
            if (clean.startsWith("[")) flatten(JSONArray(clean), "$", lines, 0)
            else flatten(JSONObject(clean), "$", lines, 0)
            lines.joinToString("\n")
        }.getOrElse { e ->
            return DocumentResult("json", name, "", emptyList(), ok = false, error = "JSON 解析失败：${e.message}")
        }
        val chunks = chunk(flat)
        return DocumentResult(
            kind = "json",
            title = name,
            text = flat,
            chunks = chunks,
            metadata = mapOf("chars" to clean.length.toString()),
            summary = outline(flat, chunks.size, "JSON 数据")
        )
    }

    private fun flatten(obj: Any?, path: String, out: MutableList<String>, depth: Int) {
        if (depth > 12) { out.add("$path=…"); return }
        when (obj) {
            is JSONObject -> {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    flatten(obj.opt(k), "$path.$k", out, depth + 1)
                }
            }
            is JSONArray -> {
                for (i in 0 until obj.length()) flatten(obj.opt(i), "$path[$i]", out, depth + 1)
            }
            null -> out.add("$path=null")
            is String -> out.add("$path=$obj")
            else -> out.add("$path=$obj")
        }
    }

    fun chunk(text: String, maxChars: Int = 1200, overlap: Int = 120): List<Chunk> {
        val src = text.trim()
        if (src.isEmpty()) return emptyList()
        val size = maxChars.coerceAtLeast(200)
        val step = (size - overlap.coerceIn(0, size / 2)).coerceAtLeast(100)
        val out = ArrayList<Chunk>()
        var start = 0
        var idx = 0
        while (start < src.length) {
            var end = minOf(src.length, start + size)
            if (end < src.length) {
                val br = src.lastIndexOfAny(charArrayOf('\n', '。', '！', '？', '；', '.', '!'), end)
                if (br > start + size / 2) end = br + 1
            }
            out.add(Chunk(idx, null, src.substring(start, end).trim()))
            idx++
            if (end >= src.length) break
            start = (end - step).coerceAtLeast(start + 1)
        }
        return out
    }

    private fun outline(text: String, chunkCount: Int, kind: String): String {
        val lines = text.lines().filter { it.isNotBlank() }
        val headings = lines.filter { it.length <= 30 && (it.startsWith("#") || it.endsWith("：") || it.endsWith(":")) }.take(6)
        return buildString {
            append("【${kind}直读】共 ${text.length} 字 / ${lines.size} 行 / $chunkCount 个分块")
            if (headings.isNotEmpty()) append("\n要点行：").append(headings.joinToString("；"))
        }
    }

    suspend fun readUri(context: Context, uri: Uri): DocumentResult {
        val name = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "未命名文档"
        val mime = runCatching { context.contentResolver.getType(uri).orEmpty() }.getOrDefault("")
        val ext = name.substringAfterLast('.', "").lowercase()
        return try {
            when {
                mime == "application/pdf" || ext == "pdf" -> readPdf(context, uri, name)
                mime.startsWith("image/") || ext in IMAGE_EXT -> readImageUri(context, uri, name)
                else -> {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: return DocumentResult("unknown", name, "", emptyList(), ok = false, error = "无法打开文件")
                    if (bytes.size > 30 * 1024 * 1024) {
                        DocumentResult("unknown", name, "", emptyList(), ok = false, error = "文本文件超过 30MB，已拒绝直接读入")
                    } else {
                        readBytes(name, bytes, mime)
                    }
                }
            }
        } catch (t: Throwable) {
            DocumentResult("unknown", name, "", emptyList(), ok = false, error = "读取失败：${t.message}")
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private suspend fun readPdf(context: Context, uri: Uri, name: String): DocumentResult {
        var temp: File? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
            if (pfd == null) {
                temp = File(context.cacheDir, "native_pdf_${System.currentTimeMillis()}.pdf")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(temp).use { out -> input.copyTo(out) }
                } ?: return DocumentResult("pdf", name, "", emptyList(), ok = false, error = "无法打开 PDF")
                pfd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            renderer = PdfRenderer(pfd)
            val pageCount = renderer.pageCount
            if (pageCount == 0) return DocumentResult("pdf", name, "", emptyList(), ok = false, error = "PDF 没有页面")
            val all = StringBuilder()
            val chunks = ArrayList<Chunk>()
            for (p in 0 until pageCount) {
                val page = renderer.openPage(p)
                val scale = 2.0f
                val w = (page.width * scale).toInt().coerceIn(320, 1600)
                val h = (page.height * scale).toInt().coerceIn(320, 2400)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                val ocr = runCatching { OcrEngine.recognize(bmp).plainText() }.getOrNull().orEmpty()
                bmp.recycle()
                if (ocr.isNotBlank()) {
                    all.append("\n【第 ${p + 1} 页】\n").append(ocr)
                    chunk(ocr, 1000, 100).forEach { c ->
                        chunks.add(Chunk(chunks.size, p + 1, c.text))
                    }
                }
            }
            val text = all.toString().trim()
            if (text.isBlank()) {
                return DocumentResult("pdf", name, "", emptyList(), ok = false, error = "PDF 共 $pageCount 页，但未 OCR 出文字（可能是扫描空白或加密内容）")
            }
            return DocumentResult(
                kind = "pdf",
                title = name,
                text = text,
                chunks = chunks,
                metadata = mapOf("pages" to pageCount.toString(), "chars" to text.length.toString()),
                summary = outline(text, chunks.size, "PDF（$pageCount 页）")
            )
        } catch (t: Throwable) {
            return DocumentResult("pdf", name, "", emptyList(), ok = false, error = "PDF 读取失败：${t.message}")
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            runCatching { temp?.delete() }
        }
    }

    private suspend fun readImageUri(context: Context, uri: Uri, name: String): DocumentResult {
        val bmp = runCatching {
            context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return DocumentResult("image", name, "", emptyList(), ok = false, error = "无法解码图片")
        return readBitmap(bmp, name)
    }

    /** 长图/相册图片分块 OCR：超长图按 1400px 高度分段并保留 120px 重叠，避免接缝漏字。 */
    suspend fun readBitmap(bitmap: Bitmap, name: String = "图片"): DocumentResult {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return DocumentResult("image", name, "", emptyList(), ok = false, error = "图片为空")
        val maxTile = 1400
        val all = StringBuilder()
        val chunks = ArrayList<Chunk>()
        var y = 0
        var tile = 1
        while (y < h) {
            val tileH = minOf(maxTile, h - y)
            val sub = Bitmap.createBitmap(bitmap, 0, y, w, tileH)
            val text = runCatching { OcrEngine.recognize(sub).plainText() }.getOrNull().orEmpty()
            if (sub !== bitmap) sub.recycle()
            if (text.isNotBlank()) {
                all.append("\n【分块 $tile】\n").append(text)
                chunk(text, 1000, 100).forEach { c -> chunks.add(Chunk(chunks.size, tile, c.text)) }
            }
            if (y + tileH >= h) break
            y += maxTile - 120
            tile++
        }
        val text = all.toString().trim()
        if (text.isBlank()) return DocumentResult("image", name, "", emptyList(), ok = false, error = "图片未识别到文字")
        return DocumentResult(
            kind = "image",
            title = name,
            text = text,
            chunks = chunks,
            metadata = mapOf("width" to w.toString(), "height" to h.toString(), "tiles" to (tile).toString()),
            summary = outline(text, chunks.size, "长图 OCR")
        )
    }

    /** 供博士大脑直接使用的带上下文分块文本。 */
    fun buildBrainPrompt(result: DocumentResult, question: String = "", maxChars: Int = 6000): String {
        if (!result.ok) return "文档读取失败：${result.error}"
        val head = buildString {
            append("以下是本地直读文档《${result.title}》的内容（${result.summary}）。\n")
            if (question.isNotBlank()) append("请基于文档回答/处理：$question\n")
            else append("请提炼要点、给出结构化总结，并在需要时做数据计算。\n")
        }
        val body = result.text.take(maxChars)
        return head + "\n--- 文档正文 ---\n" + body
    }
}
