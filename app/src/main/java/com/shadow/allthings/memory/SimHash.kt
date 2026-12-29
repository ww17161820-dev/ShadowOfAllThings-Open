package com.shadow.allthings.memory

/**
 * v5.2 P2：64 位 SimHash 指纹 + 汉明距离，用于永久知识库的「语义近重复」判重。
 *
 * 只用 JDK，不依赖分词模型：中文按「单字 + 相邻二字」出词，英文按单词，
 * 再按词频加权投票得到指纹。同一事实换个说法（增删虚词、调换语序）也能落到汉明 ≤3。
 */
object SimHash {

    /** 判重阈值：汉明距离 ≤3 视为同一事实。 */
    const val DUPLICATE_DISTANCE = 3

    fun fingerprint(text: String): Long {
        val tokens = tokenize(text)
        if (tokens.isEmpty()) return 0L
        val weights = HashMap<String, Int>()
        tokens.forEach { weights[it] = (weights[it] ?: 0) + 1 }
        val vector = IntArray(64)
        weights.forEach { (token, weight) ->
            var hash = fnv1a(token)
            for (bit in 0 until 64) {
                val on = (hash and 1L) == 1L
                vector[bit] += if (on) weight else -weight
                hash = hash ushr 1
            }
        }
        var fingerprint = 0L
        for (bit in 0 until 64) {
            if (vector[bit] > 0) fingerprint = fingerprint or (1L shl bit)
        }
        return fingerprint
    }

    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    fun isDuplicate(a: Long, b: Long): Boolean = distance(a, b) <= DUPLICATE_DISTANCE

    /** 归一化分词：中文单字 + 二字滑窗，英文/数字按词。 */
    fun tokenize(text: String): List<String> {
        val normalized = StringBuilder(text.length)
        text.lowercase().forEach { ch ->
            when {
                ch.isLetterOrDigit() -> normalized.append(ch)
                else -> normalized.append(' ')
            }
        }
        val tokens = ArrayList<String>()
        normalized.split(' ').filter { it.isNotBlank() }.forEach { chunk ->
            var i = 0
            while (i < chunk.length) {
                val c = chunk[i]
                if (c.code in 0x4E00..0x9FFF) {
                    tokens.add(c.toString())
                    if (i + 1 < chunk.length && chunk[i + 1].code in 0x4E00..0x9FFF) {
                        tokens.add(chunk.substring(i, i + 2))
                    }
                    i++
                } else {
                    var j = i
                    while (j < chunk.length && chunk[j].code !in 0x4E00..0x9FFF) j++
                    tokens.add(chunk.substring(i, j))
                    i = j
                }
            }
        }
        return tokens
    }

    private fun fnv1a(token: String): Long {
        var hash = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
        token.forEach { ch ->
            hash = hash xor ch.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash
    }
}
