package com.shadow.allthings.data

/**
 * 中英混排的轻量分词与打分。纯 Kotlin、无 Android 依赖，便于单元测试。
 * 中文采用单字 + 双字组合，英文/数字按词切分，兼顾召回与精度。
 */
object TextTokens {

    private val asciiWord = Regex("[a-z0-9_+#.]+")
    private val cjk = Regex("[\\u4e00-\\u9fff]")

    fun tokenize(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val lower = text.lowercase()
        val out = LinkedHashSet<String>()
        asciiWord.findAll(lower).forEach { m ->
            val w = m.value.trim('.')
            if (w.length >= 2) out.add(w)
        }
        val chars = lower.filter { cjk.matches(it.toString()) }
        for (i in chars.indices) {
            out.add(chars[i].toString())
            if (i + 1 < chars.length) out.add(chars.substring(i, i + 2))
        }
        return out.toList()
    }

    fun score(query: String, title: String, tags: List<String>, content: String): Double {
        val q = tokenize(query)
        if (q.isEmpty()) return 0.0
        val titleTokens = tokenize(title).toSet()
        val tagTokens = tokenize(tags.joinToString(" ")).toSet()
        val contentTokens = tokenize(content).toHashSet()
        var hit = 0.0
        for (t in q) {
            when {
                titleTokens.contains(t) -> hit += 4.0
                tagTokens.contains(t) -> hit += 3.0
                contentTokens.contains(t) -> hit += 1.0
            }
        }
        if (title.contains(query, ignoreCase = true)) hit += 8.0
        // 长度归一，避免长文占尽便宜
        val norm = 1.0 + content.length / 4000.0
        return hit / norm
    }

    /** 技能卡召回的相似度，0.0 ~ 1.0。 */
    fun similarity(a: String, b: String): Double {
        val ta = tokenize(a).toSet()
        val tb = tokenize(b).toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val inter = ta.count { tb.contains(it) }.toDouble()
        val union = (ta.size + tb.size - inter).coerceAtLeast(1.0)
        return inter / union
    }
}
