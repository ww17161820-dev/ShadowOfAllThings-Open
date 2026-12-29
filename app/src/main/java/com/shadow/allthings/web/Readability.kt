package com.shadow.allthings.web

/**
 * 网页正文提纯（Trafilatura 思路的纯 Kotlin 轻量实现）：
 * 去掉脚本/样式/导航/页脚/广告容器，只留高密度段落。
 *
 * 不是完整 Readability 算法：没有 DOM 树，靠块级标签切段 + 长句密度筛选。
 * 对资讯/攻略/文档类页面效果好；对纯 JS 渲染的页面需要先拿到渲染后的 HTML。
 */
object Readability {

    data class Article(val title: String, val text: String, val chars: Int, val ratio: Double)

    private val junkBlocks = listOf(
        "script", "style", "noscript", "svg", "iframe", "nav", "footer", "header",
        "aside", "form", "button", "select", "canvas", "template"
    )

    private val blockTags = listOf(
        "p", "div", "br", "li", "h1", "h2", "h3", "h4", "section", "article", "tr", "blockquote", "pre"
    )

    fun extract(html: String): Article {
        if (html.isBlank()) return Article("", "", 0, 0.0)
        var work = html
        // 注释与整块垃圾容器（含嵌套容器的内容一并丢弃）
        work = work.replace(Regex("(?s)<!--.*?-->"), " ")

        // 2.1.1 P2-32：标题先取出，再移除 <title> 标签块，避免标题混进正文
        val titleFromTag = Regex("(?si)<title[^>]*>(.*?)</title>").find(work)?.groupValues?.get(1)
            ?.let { clean(it) }
            ?.takeIf { it.isNotBlank() }
        val title = titleFromTag
            ?: Regex("(?si)<meta[^>]+property=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)")
                .find(work)?.groupValues?.get(1)?.let { clean(it) }
            ?: ""
        work = work.replace(Regex("(?si)<title[^>]*>.*?</title>"), " ")

        for (tag in junkBlocks) {
            work = work.replace(Regex("(?si)<$tag\\b[^>]*>.*?</$tag>"), " ")
            // 未闭合的 <script>/<style>：从该处截断到文本末尾，防止 JS/CSS 源码泄漏成正文
            // （必须先于「摘掉孤立开标签」执行，否则脚本正文会残留成普通文本）
            work = work.replace(Regex("(?si)<$tag\\b.*$"), " ")
            work = work.replace(Regex("(?si)<$tag\\b[^>]*/?>"), " ")
        }

        for (tag in blockTags) {
            work = work.replace(Regex("(?i)</?$tag\\b[^>]*>"), "\n")
        }
        val plain = clean(work)

        val lines = plain.split('\n')
            .map { it.trim() }
            .filter { it.length >= 24 }
            .distinct()

        val text = lines.joinToString("\n\n")
        val total = plain.length.coerceAtLeast(1)
        return Article(title.ifBlank { "（无标题）" }, text, text.length, text.length.toDouble() / total)
    }

    /** WebView.evaluateJavascript 回传的是 JSON 字符串字面量，这里还原成原文。 */
    fun fromJsString(raw: String): String {
        var s = raw.trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length - 1)
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    'b', 'f' -> { i += 2 }
                    'u' -> {
                        val hex = s.substring(i + 2, minOf(i + 6, s.length))
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Readability") { sb.append(hex.toInt(16).toChar()) }
                        i += 6
                    }
                    '"', '\\', '/' -> { sb.append(n); i += 2 }
                    else -> { sb.append(n); i += 2 }
                }
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }

    /** 命名实体表（单遍解码用；未知实体按空格处理）。 */
    private val namedEntities = mapOf(
        "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"",
        "apos" to "'", "ldquo" to "“", "rdquo" to "”", "mdash" to "—", "ndash" to "–"
    )

    private val entityPattern = Regex("""&(?:#x([0-9a-fA-F]{1,6})|#(\d{1,7})|([a-zA-Z]{2,8}));""")
    /** 真实 HTML 标签：< 后必须紧跟字母或 / 或 !，因此 "1 < 2 and 3 > 2" 的不等号不会被吃掉。 */
    private val tagPattern = Regex("""<[a-zA-Z/!][^>]*>""")

    private fun clean(src: String): String {
        // 先剥标签，再单遍解码实体：这样 &amp;lt; 只会变成 "&lt;" 字面量，不会被二次解码成 "<"
        val stripped = src.replace(tagPattern, " ")
        val decoded = entityPattern.replace(stripped) { m ->
            val hex = m.groupValues[1]
            val dec = m.groupValues[2]
            val name = m.groupValues[3]
            when {
                hex.isNotEmpty() -> codePoint(hex, 16) ?: " "
                dec.isNotEmpty() -> codePoint(dec, 10) ?: " "
                else -> namedEntities[name.lowercase()] ?: " "
            }
        }
        return decoded
            .replace(Regex("[ \\t\\u00a0]+"), " ")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun codePoint(raw: String, radix: Int): String? {
        val cp = raw.toIntOrNull(radix) ?: return null
        if (cp <= 0 || cp > 0x10FFFF) return null
        return String(Character.toChars(cp))
    }
}
