package com.shadow.allthings.data

/**
 * 只读镜像数据净化层（纯函数，JVM 单测覆盖）。
 *
 * 背景：1.22GB 镜像里的 103 万行文本来自多源开源语料（维基/问答/技能库），
 * 逐行机器扫描发现四类脏格式：HTML 标签与实体残留、标点连打、占位符与模板残留、
 * 损坏字符与乱码。镜像本身只读不可改，这里在读取/展示/召回三处统一净化：
 *  - [cleanText]：仅剥真实 HTML/Wiki 标签、解码实体、压平标点连打、清理控制符；
 *  - [isBroken]：损坏字符/乱码/控制符超阈值的行判废，召回阶段剔除，宁少勿错；
 *  - [hasPlaceholder]：模板占位符检测，命中行在展示时降权处理。
 *
 * 铁律：<port>、<key>、<device>、<T>、<groupId> 等技术占位符、泛型与 XML 配置
 * 标签不是 HTML 标签，绝不能删；代码/脚本文本的行首缩进与行内对齐空格必须保留，
 * 否则 Python/Shell/Markdown 代码块会被洗成不可执行。与物理镜像清洗脚本
 * scripts/clean_mirror_inplace.py 使用同一套规则。
 */
object DataSanitizer {

    private val tagNames = listOf(
        "a", "abbr", "address", "area", "article", "aside", "audio", "b", "base", "bdi",
        "bdo", "blockquote", "body", "br", "button", "canvas", "caption", "center", "cite",
        "code", "col", "colgroup", "data", "datalist", "dd", "del", "details", "dfn",
        "dialog", "div", "dl", "dt", "em", "embed", "fieldset", "figcaption", "figure",
        "font", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "head", "header",
        "hgroup", "hr", "html", "i", "iframe", "img", "input", "ins", "kbd", "label",
        "legend", "li", "link", "main", "map", "mark", "menu", "meta", "meter", "nav",
        "noscript", "object", "ol", "optgroup", "option", "output", "p", "param", "picture",
        "pre", "progress", "q", "s", "samp", "script", "section", "select", "slot", "small",
        "source", "span", "strong", "style", "sub", "summary", "sup", "table", "tbody",
        "td", "template", "textarea", "tfoot", "th", "thead", "time", "title", "tr",
        "track", "u", "ul", "var", "video", "wbr",
        "ref", "references", "noinclude", "includeonly", "onlyinclude", "nowiki", "gallery",
        "math", "chem", "ce", "score", "syntaxhighlight", "templatestyles", "poem",
        "indicator", "mapframe", "maplink", "imagemap", "categorytree", "charinsert",
        "hiero", "timeline", "inputbox", "pages", "pagebreak"
    ).sortedByDescending { it.length }.joinToString("|")

    private val htmlTag = Regex(
        "<(?:!--[\\s\\S]*?--|!DOCTYPE[^>]*|/?(?:$tagNames)(?:\\s[^<>]*)?/?)\\s*>",
        RegexOption.IGNORE_CASE
    )
    private val htmlEntity = Regex("&(?:nbsp|amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);")
    private val punctuationRun = Regex("([！!。？?，,～~、])\\1+")
    private val mojibake = Regex("[\\u00c0-\\u00ff\\u00a1-\\u00bf\\u2010-\\u2015\\u2020\\u2021\\u20ac\\u2022]{3,}")
    private val controlChar = Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]")
    private val inlineSpace = Regex("[ \\t]{2,}")
    private val placeholder = Regex(
        "\\{\\{?\\s*[\\w\\u4e00-\\u9fff]+\\s*\\}?\\}|TODO|FIXME|待补充|待補充|占位符"
    )

    private val entityMap = mapOf(
        "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'"
    )

    /**
     * 展示/检索前的文本净化：仅剥真实标签、解码实体、压平标点连打。
     * [preserveCode] 为 true 时（脚本、Markdown 正文）保留行内对齐空格。
     */
    fun cleanText(raw: String, preserveCode: Boolean = false): String {
        if (raw.isEmpty()) return raw
        var s = htmlTag.replace(raw, " ")
        s = htmlEntity.replace(s) { m ->
            val name = m.value.removePrefix("&").removeSuffix(";")
            entityMap[name.lowercase()] ?: if (name.startsWith("#x", true)) {
                name.drop(2).toIntOrNull(16)?.let { code -> codeToChar(code) } ?: " "
            } else {
                name.removePrefix("#").toIntOrNull()?.let { code -> codeToChar(code) } ?: " "
            }
        }
        s = punctuationRun.replace(s) { it.groupValues[1] }
        s = controlChar.replace(s, "")
        // 逐条修复：剔除损坏字符与乱码碎片，而不是把整行数据丢掉
        s = stripMojibake(s).replace("\uFFFD", "")
        return tidyWhitespace(s, preserveCode)
    }

    /** 只清行尾空白与首尾空行；行首缩进一律保留，代码行内对齐空格不压缩。 */
    private fun tidyWhitespace(raw: String, preserveCode: Boolean): String {
        val lines = raw.split('\n')
        val out = ArrayList<String>(lines.size)
        for (line in lines) {
            var l = line.trimEnd(' ', '\t', '\r')
            if (!preserveCode) {
                var i = 0
                while (i < l.length && (l[i] == ' ' || l[i] == '\t')) i++
                l = l.substring(0, i) + inlineSpace.replace(l.substring(i), " ")
            }
            out.add(l)
        }
        return out.joinToString("\n").trim('\n')
    }

    private fun codeToChar(code: Int): String = try {
        if (code in 1..0x10FFFF && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else " "
    } catch (t: Throwable) {
        " "
    }

    /** 乱码串必须含拉丁1字母，避免把中文破折号「———」等正常标点误判为乱码。 */
    private fun garbageLength(raw: String): Int =
        raw.count { it == '\uFFFD' } + controlChar.findAll(raw).sumOf { it.value.length } +
            mojibake.findAll(raw).sumOf { run ->
                if (run.value.any { c -> c in '\u00c0'..'\u00ff' }) run.value.length else 0
            }

    private fun stripMojibake(raw: String): String = mojibake.replace(raw) { run ->
        if (run.value.any { c -> c in '\u00c0'..'\u00ff' }) "" else run.value
    }

    /**
     * 仅判定「完全无法辨认的纯乱码垃圾碎片」：乱码字符占比 > 30% 且绝对数 >= 4。
     * 其余带少量损坏字符的行一律由 [cleanText] 逐条修复保留，四大数据资产不减一条。
     */
    fun isPureGarbage(raw: String): Boolean {
        if (raw.isEmpty()) return false
        val bad = garbageLength(raw)
        return bad >= 4 && bad.toDouble() / raw.length > 0.3
    }

    fun hasPlaceholder(raw: String): Boolean = placeholder.containsMatchIn(raw)

    /** 召回降权：纯垃圾碎片剔除，脏模板行降权，修复后的正常行权重不变。 */
    fun qualityFactor(raw: String): Double = when {
        raw.isBlank() -> 0.0
        isPureGarbage(raw) -> 0.0
        hasPlaceholder(raw) -> 0.4
        else -> 1.0
    }
}
