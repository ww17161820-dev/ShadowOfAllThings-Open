package com.shadow.allthings.speech

import android.content.Context
import java.io.File

/**
 * 内置中文声学字典：汉字→拼音、常用中文短语→拼音、音节→常用汉字。
 * 全部随 APK 内置在 assets/speech 目录下的 TSV 字典中，端侧直接加载，装好即用。
 */
object NativeChineseLexicon {

    data class Token(val pinyin: List<String>, val pauseMs: Int = 0)

    @Volatile
    private var loaded = false

    @Volatile
    private var charPinyin: Map<Char, String> = emptyMap()

    @Volatile
    private var phrasePinyin: Map<String, List<String>> = emptyMap()

    @Volatile
    private var syllableCommon: Map<String, String> = emptyMap()

    @Volatile
    private var fuzzyPhraseIndex: Map<String, String> = emptyMap()

    private val phraseLengths = intArrayOf(6, 5, 4, 3, 2)

    @Synchronized
    fun ensureLoaded(context: Context? = null): Boolean {
        if (loaded) return charPinyin.isNotEmpty()
        val chars = LinkedHashMap<Char, String>()
        val phrases = LinkedHashMap<String, List<String>>()
        val syllables = LinkedHashMap<String, String>()
        fun read(name: String): String? {
            if (context != null) {
                runCatching {
                    context.assets.open("speech/$name").bufferedReader(Charsets.UTF_8).use { return it.readText() }
                }.onFailure { /* 回退工作目录 */ }
            }
            for (p in listOf(
                "src/main/assets/speech/$name",
                "app/src/main/assets/speech/$name",
                "../app/src/main/assets/speech/$name"
            )) {
                val f = File(p)
                if (f.isFile) return f.readText(Charsets.UTF_8)
            }
            return runCatching {
                javaClass.classLoader?.getResourceAsStream("speech/$name")?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
        }
        read("pinyin_chars.tsv")?.lineSequence()?.forEach { line ->
            val parts = line.trim().split('\t')
            if (parts.size >= 2 && parts[0].length == 1) {
                chars[parts[0][0]] = parts[1].lowercase()
            }
        }
        read("zh_phonetic_dict.tsv")?.lineSequence()?.forEach { line ->
            val parts = line.trim().split('\t')
            if (parts.size >= 2 && parts[0].isNotBlank()) {
                val syl = parts[1].split(' ').filter { it.isNotBlank() }
                if (syl.isNotEmpty()) phrases[parts[0]] = syl
            }
        }
        read("syllable_common.tsv")?.lineSequence()?.forEach { line ->
            val parts = line.trim().split('\t')
            if (parts.size >= 2 && parts[0].isNotBlank()) syllables[parts[0].lowercase()] = parts[1]
        }
        charPinyin = chars
        phrasePinyin = phrases
        syllableCommon = syllables
        val fuzzy = LinkedHashMap<String, String>()
        for ((text, syls) in phrases) {
            if (syls.size < 2) continue
            val key = fuzzyKey(syls)
            // 同音模糊键冲突时保留覆盖面更广的短语
            if (!fuzzy.containsKey(key) || text.length > fuzzy[key]!!.length) fuzzy[key] = text
        }
        fuzzyPhraseIndex = fuzzy
        loaded = true
        return chars.isNotEmpty()
    }

    /** 声母/韵母易混归一，用于口语听写后的同音纠错（zh/z、ch/c、sh/s、前后鼻音等）。 */
    fun normalizeSyllable(pinyin: String): String =
        baseSyllable(pinyin)
            .replace("zh", "z")
            .replace("ch", "c")
            .replace("sh", "s")
            .replace("iang", "ian")
            .replace("ang", "an")
            .replace("eng", "en")
            .replace("ing", "in")

    private fun fuzzyKey(syllables: List<String>): String =
        syllables.joinToString(" ") { normalizeSyllable(it) }

    /**
     * 把端侧音节解码结果还原为通顺中文：
     * 优先按内置短语库做同音模糊最长匹配，找不到时再回到音节常用字。
     */
    fun composeFromPinyin(syllables: List<String>, context: Context? = null): String {
        ensureLoaded(context)
        if (syllables.isEmpty()) return ""
        val common = syllableCommon
        val sb = StringBuilder()
        var i = 0
        while (i < syllables.size) {
            var matched = false
            val maxLen = minOf(6, syllables.size - i)
            for (len in maxLen downTo 2) {
                val slice = syllables.subList(i, i + len)
                val hit = fuzzyPhraseIndex[fuzzyKey(slice)]
                if (!hit.isNullOrBlank()) {
                    sb.append(hit)
                    i += len
                    matched = true
                    break
                }
            }
            if (matched) continue
            val base = baseSyllable(syllables[i])
            sb.append(common[base]?.firstOrNull() ?: common[normalizeSyllable(base)]?.firstOrNull() ?: "")
            i++
        }
        return sb.toString()
    }

    fun charMap(): Map<Char, String> {
        ensureLoaded()
        return charPinyin
    }

    fun phraseMap(): Map<String, List<String>> {
        ensureLoaded()
        return phrasePinyin
    }

    fun syllableCommonMap(): Map<String, String> {
        ensureLoaded()
        return syllableCommon
    }

    /** 把中文/数字/标点转为端侧可合成的音节序列；标点给出真实停顿毫秒。 */
    fun segment(text: String, context: Context? = null): List<Token> {
        ensureLoaded(context)
        val tokens = ArrayList<Token>(text.length + 4)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isWhitespace()) {
                i++
                continue
            }
            if (ch in "，,、；;：") {
                tokens.add(Token(emptyList(), 170))
                i++
                continue
            }
            if (ch in "。.!！?？") {
                tokens.add(Token(emptyList(), 300))
                i++
                continue
            }
            if (ch == '\n') {
                tokens.add(Token(emptyList(), 320))
                i++
                continue
            }
            var matchedPhrase = false
            if (ch in '\u4e00'..'\u9fff') {
                for (len in phraseLengths) {
                    if (i + len <= text.length) {
                        val sub = text.substring(i, i + len)
                        val py = phrasePinyin[sub]
                        if (py != null) {
                            tokens.add(Token(py))
                            i += len
                            matchedPhrase = true
                            break
                        }
                    }
                }
            }
            if (matchedPhrase) continue
            val py = charPinyin[ch]
            if (py != null) {
                tokens.add(Token(listOf(py)))
                i++
                continue
            }
            val digit = when (ch) {
                '0', '零' -> "ling2"
                '1', '一' -> "yi1"
                '2', '二' -> "er4"
                '3', '三' -> "san1"
                '4', '四' -> "si4"
                '5', '五' -> "wu3"
                '6', '六' -> "liu4"
                '7', '七' -> "qi1"
                '8', '八' -> "ba1"
                '9', '九' -> "jiu3"
                '.' -> "dian3"
                '%' -> "bai3fen1"
                else -> null
            }
            if (digit != null) {
                tokens.add(Token(digit.split(' ')))
                i++
                continue
            }
            val letter = letterPinyin(ch)
            if (letter != null) tokens.add(Token(letter))
            i++
        }
        return tokens
    }

    private fun letterPinyin(ch: Char): List<String>? = when (ch.lowercaseChar()) {
        'a' -> listOf("ei1"); 'b' -> listOf("bi4"); 'c' -> listOf("xi1"); 'd' -> listOf("di4")
        'e' -> listOf("yi4"); 'f' -> listOf("ai2", "fu1"); 'g' -> listOf("ji4")
        'h' -> listOf("ai2", "qi2"); 'i' -> listOf("ai4"); 'j' -> listOf("jie4")
        'k' -> listOf("kai1"); 'l' -> listOf("ai2", "er2"); 'm' -> listOf("ai2", "mu3")
        'n' -> listOf("en1"); 'o' -> listOf("ou1"); 'p' -> listOf("pi1"); 'q' -> listOf("qiu1")
        'r' -> listOf("a2", "er2"); 's' -> listOf("ai2", "si1"); 't' -> listOf("ti4")
        'u' -> listOf("you1"); 'v' -> listOf("wei1"); 'w' -> listOf("da2", "bu4", "liu2")
        'x' -> listOf("ai2", "ke4", "si1"); 'y' -> listOf("wai4"); 'z' -> listOf("zei2")
        else -> null
    }

    fun baseSyllable(pinyin: String): String =
        pinyin.lowercase().replace(Regex("[1-5]$"), "").replace('ü', 'v')

    /** 所有基础音节（无声调），用于构建声学频谱字典。 */
    fun allBaseSyllables(context: Context? = null): List<String> {
        ensureLoaded(context)
        val set = LinkedHashSet<String>()
        syllableCommon.keys.forEach { set.add(it) }
        charPinyin.values.forEach { set.add(baseSyllable(it)) }
        phrasePinyin.values.flatten().forEach { set.add(baseSyllable(it)) }
        return set.filter { it.isNotBlank() }.sorted()
    }
}
