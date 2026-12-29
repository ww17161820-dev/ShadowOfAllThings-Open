package com.shadow.allthings.life.autobiography

import com.shadow.allthings.digital.DigitalPersona
import com.shadow.allthings.digital.PersonaTrait
import java.util.Locale

/**
 * 4.5.0 性格倾向演化器（确定性、可解释、可纠错/遗忘）：
 *  - 从跨日章节、Episode、未闭环承诺、用户纠错中沉淀沟通偏好 / 工作流习惯 / 长期承诺；
 *  - 每条倾向带来源 Episode、置信度、更新时间；没有证据不生成；
 *  - 用户纠错与遗忘优先，禁止重新生成已遗忘内容。
 */
object PersonalityEvolver {

    fun evolve(
        base: DigitalPersona.SelfModel,
        episodes: List<Episode>,
        chapters: List<LifeChapter>,
        commitments: List<Commitment>,
        now: Long = System.currentTimeMillis()
    ): DigitalPersona.SelfModel {
        val visible = episodes.filterNot { it.forgotten }
        val visibleIds = visible.map { it.id }.toSet()
        val forgottenTerms = base.forgotten.map { it.trim() }.filter { it.isNotBlank() }
        fun allowed(text: String): Boolean = forgottenTerms.none { term ->
            term.isNotBlank() && (text.contains(term) || term.contains(text.take(12)))
        }

        val communication = ArrayList<PersonaTrait>()
        val workflow = ArrayList<PersonaTrait>()
        val longTerm = ArrayList<PersonaTrait>()

        // 1) 用户纠错 -> 沟通偏好（最高优先级证据）
        val corrections = base.corrections.map { it.trim() }.filter { it.isNotBlank() }.takeLast(6)
        val conciseCorrection = corrections.any { c ->
            listOf("简洁", "直接", "结论", "废话", "简短", "先给").any { c.contains(it) }
        }
        if (conciseCorrection && allowed("先给结论、表达简洁")) {
            communication.add(
                PersonaTrait(
                    id = "comm:concise",
                    statement = "沟通偏好：先给结论、表达简洁（来自用户纠错）",
                    confidence = 0.88f,
                    updatedAt = now,
                    userConfirmed = true
                )
            )
        }
        if (corrections.isNotEmpty() && allowed("按用户纠错调整表达")) {
            communication.add(
                PersonaTrait(
                    id = "comm:correction-aware",
                    statement = "沟通偏好：会按用户纠正调整表达方式，不重复已纠正错误",
                    confidence = 0.78f,
                    updatedAt = now,
                    userConfirmed = true
                )
            )
        }

        // 2) 跨日章节模式 -> 沟通偏好/工作流
        val hasContinuationChapter = chapters.any { ch -> ch.patterns.any { it.contains("跨日延续") } }
        val chapterEpisodeIds = chapters.flatMap { it.episodeIds }.filter { it in visibleIds }.distinct()
        if (hasContinuationChapter && allowed("先回顾未闭环事项")) {
            communication.add(
                PersonaTrait(
                    id = "comm:continuity",
                    statement = "沟通偏好：先回顾未闭环事项与承诺，再给新的建议",
                    confidence = 0.66f,
                    sourceEpisodeIds = chapterEpisodeIds.take(4),
                    updatedAt = now
                )
            )
        }
        val repeatedPattern = chapters.flatMap { it.patterns }.firstOrNull { it.contains("受阻") || it.contains("失败") }
        if (repeatedPattern != null && allowed("遇阻后先复盘")) {
            workflow.add(
                PersonaTrait(
                    id = "habit:review-after-block",
                    statement = "工作流习惯：遇阻/失败后先复盘原因与阻塞项，再继续推进",
                    confidence = 0.64f,
                    sourceEpisodeIds = chapterEpisodeIds.take(4),
                    updatedAt = now
                )
            )
        }

        // 3) 重复目标 / 跨日延续 -> 工作流习惯
        val byGoal = visible.filter { it.goalKey.isNotBlank() }.groupBy { it.goalKey }
        byGoal.entries.sortedByDescending { it.value.size }.take(3).forEach { (goalKey, eps) ->
            val distinctDays = eps.map { it.startAt / 86_400_000L }.distinct().size
            if (eps.size >= 2 || distinctDays >= 2) {
                val label = eps.first().goal.take(24).ifBlank { goalKey }
                val statement = "工作流习惯：围绕「$label」分步推进并回看未闭环进度"
                if (allowed(statement)) {
                    workflow.add(
                        PersonaTrait(
                            id = "habit:goal:${goalKey.hashCode().toString(16)}",
                            statement = statement,
                            confidence = if (distinctDays >= 2) 0.7f else 0.6f,
                            sourceEpisodeIds = eps.map { it.id }.take(5),
                            updatedAt = now
                        )
                    )
                }
            }
        }
        val retriedGoal = byGoal.values.any { eps ->
            eps.any { it.outcome == EpisodeOutcome.FAILED || it.outcome == EpisodeOutcome.BLOCKED } &&
                eps.any { it.outcome == EpisodeOutcome.COMPLETED }
        }
        if (retriedGoal && allowed("失败后重试并完成")) {
            workflow.add(
                PersonaTrait(
                    id = "habit:retry-until-done",
                    statement = "工作流习惯：失败或受阻后重试并推进到完成",
                    confidence = 0.72f,
                    sourceEpisodeIds = visible.filter { it.goalKey.isNotBlank() }.map { it.id }.take(5),
                    updatedAt = now
                )
            )
        }

        // 4) 长期承诺：来自未完成 Commitment，不凭空编造
        commitments.filter { it.status == CommitmentStatus.OPEN }.take(8).forEach { c ->
            val statement = "长期承诺：${c.title}"
            if (allowed(statement)) {
                longTerm.add(
                    PersonaTrait(
                        id = "commit:${c.id}",
                        statement = statement,
                        confidence = 0.9f,
                        sourceEpisodeIds = if (c.episodeId.isNotBlank()) listOf(c.episodeId) else emptyList(),
                        updatedAt = c.updatedAt,
                        userConfirmed = true
                    )
                )
            }
        }

        // 保留用户手动确认且未遗忘的倾向（按 id 合并）
        fun merge(generated: List<PersonaTrait>, old: List<PersonaTrait>): List<PersonaTrait> {
            val genIds = generated.map { it.id }.toSet()
            val kept = old.filter { it.userConfirmed && it.id !in genIds && allowed(it.statement) }
            return (generated + kept).distinctBy { it.id }.takeLast(12)
        }
        val next = base.copy(
            communicationTraits = merge(communication, base.communicationTraits),
            workflowHabits = merge(workflow, base.workflowHabits),
            longTermCommitments = merge(longTerm, base.longTermCommitments),
            version = base.version + 1
        )
        return next
    }

    /** 议会/对话可读的人格上下文摘要，只展示有证据的倾向。 */
    fun personaSummary(model: DigitalPersona.SelfModel): String {
        val items = buildList {
            model.communicationTraits.take(3).forEach { add("${it.statement}（置信度 ${(it.confidence * 100).toInt()}%）") }
            model.workflowHabits.take(3).forEach { add("${it.statement}（置信度 ${(it.confidence * 100).toInt()}%）") }
            model.longTermCommitments.take(4).forEach { add("${it.statement}（置信度 ${(it.confidence * 100).toInt()}%）") }
        }
        return items.distinct().joinToString("；")
    }
}
