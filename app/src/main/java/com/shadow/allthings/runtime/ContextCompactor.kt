package com.shadow.allthings.runtime

/**
 * 上下文压缩：ApkClaw `compressHistoryForSend`（旧观察折成占位符，只留最新屏树）
 * + ARTEMIS Flash/Pro 共享历史（截图折成视觉摘要、旧步骤分块可召回）。
 *
 * 目的：1B 端侧模型上下文极贵，不能把整段轨迹每轮重塞；压缩只在纯 Kotlin 层做，
 * 不丢弃原始轨迹——轨迹仍完整保存在 FTS5 海马体里供召回。
 */
data class ContextTurn(val role: String, val content: String, val observation: Boolean = false)

object ContextCompactor {

    const val OBSERVATION_PLACEHOLDER = "[历史观察已折叠，以最新屏树为准]"
    const val CHARS_PER_TOKEN = 3

    /** 折叠历史观察，只保留最近 [keepLatest] 条屏树；首次折叠处留一个占位符，避免语义断裂。 */
    fun compactObservations(turns: List<ContextTurn>, keepLatest: Int = 1): List<ContextTurn> {
        if (keepLatest < 0 || turns.isEmpty()) return turns
        val keep = turns.mapIndexedNotNull { i, t -> if (t.observation) i else null }
            .takeLast(keepLatest).toSet()
        var folded = false
        return turns.mapIndexedNotNull { i, t ->
            when {
                i in keep -> t
                t.observation -> if (folded) null else {
                    folded = true
                    ContextTurn(t.role, OBSERVATION_PLACEHOLDER, true)
                }
                else -> t
            }
        }
    }

    /** 旧步骤按块聚成可召回摘要，而不是把每一步原文塞进提示。 */
    fun chunkHistory(steps: List<String>, chunkSize: Int = 6): List<String> {
        if (chunkSize <= 0 || steps.isEmpty()) return emptyList()
        return steps.chunked(chunkSize).mapIndexed { i, block ->
            val from = i * chunkSize + 1
            val to = from + block.size - 1
            "第${from}-${to}步摘要：" + block.joinToString("；") { it.take(60) }.take(240)
        }
    }

    private val okField = Regex("\"(?:isSuccess|success)\"\\s*:\\s*true")
    private val dataField = Regex("\"data\"\\s*:\\s*\"([^\"]*)\"")
    private val errField = Regex("\"error\"\\s*:\\s*\"([^\"]*)\"")

    /**
     * 对标 ApkClaw `summarizeToolResult`：工具结果压成一行「✓/✗ + 摘要」，
     * 保留成败语义，不再把整段 JSON 每轮重塞给 1B 模型。纯 Kotlin，不依赖 org.json。
     */
    fun summarizeToolResult(text: String, maxLen: Int = 80): String {
        val t = text.trim()
        val structured = okField.containsMatchIn(t) || errField.containsMatchIn(t)
        if (!structured && t.length <= maxLen) return t
        val success = okField.containsMatchIn(t)
        val payload = if (success) {
            dataField.find(t)?.groupValues?.get(1) ?: "ok"
        } else {
            errField.find(t)?.groupValues?.get(1) ?: if (t.startsWith("{")) "failed" else t
        }
        return ((if (success) "✓ " else "✗ ") + payload.replace('\n', ' ')).take(maxLen + 2)
    }

    /**
     * 对标 ApkClaw `compressHistoryForSend` 的分级压缩：最近 [keepRecentRounds] 轮
     * （以 assistant 回合为界）原样保留，更早回合的观察换占位符、工具输出压一行摘要，
     * assistant 的思考/动作文本一律保留。
     */
    fun compactRounds(turns: List<ContextTurn>, keepRecentRounds: Int = 3): List<ContextTurn> {
        if (keepRecentRounds < 0 || turns.isEmpty()) return turns
        val assistantIdx = turns.indices.filter { turns[it].role == "assistant" }
        if (assistantIdx.size <= keepRecentRounds) return turns
        val protectFrom = assistantIdx[assistantIdx.size - keepRecentRounds]
        return turns.mapIndexed { i, t ->
            when {
                i >= protectFrom || t.role == "assistant" -> t
                t.observation -> ContextTurn(t.role, OBSERVATION_PLACEHOLDER, true)
                else -> ContextTurn(t.role, summarizeToolResult(t.content), false)
            }
        }
    }

    /** 粗粒度 token 估算（中文 1 字≈1 token，ASCII 3 字≈1 token），只用于预算裁剪。 */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        val cjk = text.count { it.code in 0x4E00..0x9FFF }
        return cjk + (text.length - cjk + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN
    }

    /** 按预算从新到旧保留提示，保证首包不被历史挤爆。 */
    fun fitBudget(hints: List<String>, tokenBudget: Int): List<String> {
        if (tokenBudget <= 0) return emptyList()
        var used = 0
        val out = ArrayList<String>()
        for (h in hints.asReversed()) {
            val cost = estimateTokens(h)
            if (used + cost > tokenBudget) continue
            used += cost
            out += h
        }
        return out.asReversed()
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (OBSERVATION_PLACEHOLDER.isBlank()) issues += "缺少观察占位符"
        if (estimateTokens("中文abc") <= 0) issues += "token 估算异常"
        if (fitBudget(listOf("a"), 0).isNotEmpty()) issues += "零预算仍返回提示"
        return issues
    }
}
