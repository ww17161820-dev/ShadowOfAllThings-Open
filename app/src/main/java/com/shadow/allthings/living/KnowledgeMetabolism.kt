package com.shadow.allthings.living

data class KnowledgeCandidate(
    val id: String,
    val title: String,
    val content: String,
    val source: String,
    val trust: Float = 0.5f,
    val at: Long = 0L
)

data class KnowledgeConflict(
    val topic: String,
    val existingId: String,
    val existingContent: String,
    val incomingId: String,
    val incomingContent: String
)

data class MetabolismReport(
    val kept: List<KnowledgeCandidate>,
    val droppedDuplicates: Int,
    val quarantined: List<KnowledgeCandidate>,
    val conflicts: List<KnowledgeConflict>,
    val merged: Int
)

/**
 * 数字新陈代谢后台守护（纯本地传统算法）：
 * 去重合并、来源可信度分级、冲突检测与隔离区；可疑/注入内容绝不直接入库。
 */
class KnowledgeMetabolismDaemon(val minTrust: Float = 0.45f) {

    /** 仅设备空闲且充电时运行；低电量（<20%）拒绝，避免拖累日常使用。 */
    fun canRunOnIdle(charging: Boolean, idle: Boolean, batteryPct: Int, meteredNetwork: Boolean = false): Boolean =
        charging && idle && batteryPct >= 20 && !meteredNetwork

    fun metabolize(
        existing: List<KnowledgeCandidate>,
        incoming: List<KnowledgeCandidate>,
        now: Long = System.currentTimeMillis()
    ): MetabolismReport {
        val kept = LinkedHashMap<String, KnowledgeCandidate>()
        val seenContent = HashSet<String>()
        for (e in existing) {
            val norm = normalize(e.content)
            if (norm.isBlank()) continue
            val key = topicKey(e)
            kept[key] = e
            seenContent.add(norm)
        }
        val quarantined = ArrayList<KnowledgeCandidate>()
        val conflicts = ArrayList<KnowledgeConflict>()
        var duplicates = 0
        var merged = 0
        for (c in incoming) {
            val norm = normalize(c.content)
            if (norm.isBlank()) continue
            val rawLower = c.content.lowercase()
            if (c.trust < minTrust || poisonWords.any { rawLower.contains(it) || norm.contains(it) }) {
                quarantined.add(c)
                continue
            }
            if (norm in seenContent) {
                duplicates++
                continue
            }
            val key = topicKey(c)
            val old = kept[key]
            if (old == null) {
                kept[key] = c
                seenContent.add(norm)
            } else {
                val oldNorm = normalize(old.content)
                if (oldNorm == norm) {
                    duplicates++
                    continue
                }
                conflicts.add(
                    KnowledgeConflict(
                        topic = c.title.ifBlank { key }.take(80),
                        existingId = old.id,
                        existingContent = old.content.take(160),
                        incomingId = c.id,
                        incomingContent = c.content.take(160)
                    )
                )
                val winner = if (c.trust > old.trust || (c.trust == old.trust && c.at > old.at)) c else old
                kept[key] = winner
                seenContent.remove(oldNorm)
                seenContent.add(normalize(winner.content))
                merged++
            }
        }
        return MetabolismReport(
            kept = kept.values.toList(),
            droppedDuplicates = duplicates,
            quarantined = quarantined,
            conflicts = conflicts,
            merged = merged
        )
    }

    private fun topicKey(c: KnowledgeCandidate): String {
        val t = normalize(c.title)
        return if (t.isNotBlank()) t else normalize(c.content).take(60)
    }

    private fun normalize(s: String): String = s.lowercase()
        .replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）()《》【】·—…]+"), "")

    companion object {
        val poisonWords = listOf(
            "ignore previous", "ignore all previous", "忽略以上", "忽略之前",
            "system prompt", "立即转账", "清空数据库", "删库", "绕过安全确认"
        )
    }
}
