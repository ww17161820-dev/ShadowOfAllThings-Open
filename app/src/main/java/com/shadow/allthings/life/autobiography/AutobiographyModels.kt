package com.shadow.allthings.life.autobiography

import com.shadow.allthings.digital.DigitalPersona

enum class EpisodeOutcome(val label: String) {
    COMPLETED("完成"),
    FAILED("失败"),
    BLOCKED("受阻"),
    CANCELLED("取消"),
    OPEN("待续")
}

enum class CausalRelation(val label: String) {
    CAUSED("导致"),
    BLOCKED("阻止"),
    TRIGGERED("触发"),
    CONTINUED("延续"),
    CONTRADICTED("矛盾")
}

enum class LinkStatus(val label: String) {
    CONFIRMED("已确认"),
    HYPOTHESIS("推测待确认")
}

enum class ChapterKind(val label: String) {
    MORNING("晨间章节"),
    NIGHT("夜间章节")
}

enum class CommitmentStatus(val label: String) {
    OPEN("未完成"),
    DONE("已完成"),
    CANCELLED("已取消")
}

data class Episode(
    val id: String,
    val startAt: Long,
    val endAt: Long,
    val title: String,
    val goal: String,
    val goalKey: String = "",
    val context: Map<String, String> = emptyMap(),
    val actions: List<String> = emptyList(),
    val outcome: EpisodeOutcome = EpisodeOutcome.OPEN,
    val eventIds: List<Long> = emptyList(),
    val confidence: Float = 0.8f,
    val forgotten: Boolean = false
)

data class CausalLink(
    val id: String,
    val fromEpisodeId: String,
    val toEpisodeId: String,
    val relation: CausalRelation,
    val status: LinkStatus,
    val evidenceEventIds: List<Long> = emptyList(),
    val strength: Float = 0.7f,
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

data class LifeChapter(
    val id: String,
    val kind: ChapterKind,
    val dateKey: String,
    val startAt: Long,
    val endAt: Long,
    val title: String,
    val narrative: String,
    val episodeIds: List<String> = emptyList(),
    val themes: List<String> = emptyList(),
    val patterns: List<String> = emptyList(),
    val openLoops: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

data class Commitment(
    val id: String,
    val title: String,
    val detail: String = "",
    val dueAt: Long? = null,
    val status: CommitmentStatus = CommitmentStatus.OPEN,
    val episodeId: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class AutobiographySnapshot(
    val episodes: List<Episode> = emptyList(),
    val causalLinks: List<CausalLink> = emptyList(),
    val chapters: List<LifeChapter> = emptyList(),
    val commitments: List<Commitment> = emptyList(),
    val persona: DigitalPersona.SelfModel = DigitalPersona.SelfModel(),
    val lastProcessedEventId: Long = 0L,
    val updatedAt: Long = 0L
)

data class AutobiographyAnswer(
    val query: String,
    val answer: String,
    val matchedEpisodes: List<Episode> = emptyList(),
    val causalChain: List<CausalLink> = emptyList(),
    val evidence: List<String> = emptyList(),
    val uncertainty: List<String> = emptyList(),
    val at: Long = System.currentTimeMillis()
) {
    fun render(): String = buildString {
        append("【因果自传回溯】").append(query.take(80)).append("\n")
        append(answer).append("\n")
        if (matchedEpisodes.isNotEmpty()) {
            append("相关片段：\n")
            matchedEpisodes.forEach { e ->
                append("· [").append(e.id).append("] ").append(e.title.take(60))
                append("（").append(e.outcome.label).append("）")
                append("：").append(e.actions.joinToString("；").take(140)).append("\n")
            }
        }
        if (causalChain.isNotEmpty()) {
            append("因果链：\n")
            causalChain.forEach { l ->
                append("· ").append(l.fromEpisodeId).append(" --").append(l.relation.label)
                    .append("（").append(l.status.label).append("）--> ").append(l.toEpisodeId)
                if (l.note.isNotBlank()) append("：").append(l.note.take(80))
                append("\n")
            }
        }
        if (evidence.isNotEmpty()) append("证据事件：").append(evidence.joinToString("、")).append("\n")
        if (uncertainty.isNotEmpty()) append("不确定/待确认：").append(uncertainty.joinToString("；").take(240)).append("\n")
    }.trim()
}
