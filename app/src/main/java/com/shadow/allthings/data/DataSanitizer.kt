package com.shadow.allthings.data

/**
 * 只读镜像数据净化层（纯函数，JVM 单测覆盖）。
 *
 * 背景：1.22GB 镜像里的 103 万行文本来自多源开源语料（维基/问答/技能库），
 * 逐行机器扫描发现四类脏格式：HTML 标签与实体残留（约 4,900 行）、
 * 标点连打（！！！！/。。。。，约 2,200 行）、占位符与模板残留（约 7,100 行）、
 * 损坏字符与乱码（25 行）。镜像本身只读不可改，这里在读取/展示/召回三处统一净化：
 *  - [cleanText]：剥 HTML 标签、解码常见实体、压平标点连打、清理控制符；
 *  - [isBroken]：损坏字符/乱码/控制符超阈值的行判废，召回阶段剔除，宁少勿错；
 *  - [hasPlaceholder]：模板占位符检测，命中行在展示时降权处理。
 */
object DataSanitizer {

    private val htmlTag = Regex("<(?:!--[\\s\\S]*?--|!DOCTYPE[^>]*|/?[a-zA-Z][a-zA-Z0-9]*(\\s[^<>]*)?/?)\\s*>", RegexOption.IGNORE_CASE)
    private val htmlEntity = Regex("&(?:nbsp|amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);")
    private val punctuationRun = Regex("([！!。？?，,～~、])\\1+")
    private val mojibake = Regex("[\\u00c0-\\u00ff\\u00a1-\\u00bf\\u2010-\\u2015\\u2020\\u2021\\u20ac\\u2022]{3,}")
    private val controlChar = Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]")
    private val placeholder = Regex(
        "\\{\\{?\\s*[\\w\\u4e00-\\u9fff]+\\s*\\}?\\}|TODO|FIXME|待补充|待補充|占位符"
    )

    private val entityMap = mapOf(
        "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'"
    )

    /** 展示/检索前的文本净化：剥标签、解码实体、压平标点连打。 */
    fun cleanText(raw: String): String {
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
        // 标签剥离后留下的连续空白压平，保持换行结构
        s = Regex("[ \\t]{2,}").replace(s, " ")
        s = Regex(" *\\n *").replace(s, "\n")
        return s.trim()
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
