package com.shadow.allthings.life.autobiography

import com.shadow.allthings.digital.DigitalPersona
import com.shadow.allthings.digital.LifeRhythm
import com.shadow.allthings.digital.RhythmPhase
import com.shadow.allthings.digital.RhythmReading
import com.shadow.allthings.living.LifeEvent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * 4.3.0 因果自传引擎（P2）：事件切分 → Episode → 因果边（已确认/推测）→ 晨昏章节 → 因果回溯问答。
 * 铁律：
 *  - 从 LivingSoulStore 现有时间线增量构建，旧事件零删除；
 *  - 没有证据的因果边只能是 HYPOTHESIS，严禁包装成已确认事实；
 *  - 敏感信息在进入 Episode/章节/问答前脱敏；
 *  - 纯本地、0 模型、0 云。
 */
class AutobiographyEngine(
    val store: AutobiographyStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zone: ZoneId = ZoneId.systemDefault()
) {
    init {
        val snap = store.snapshot()
        if (snap.persona != DigitalPersona.SelfModel()) {
            runCatching { DigitalPersona.setSelfModel(snap.persona) }
        }
    }

    // ---------- 构建与事件切分 ----------

    /**
     * 从灵魂时间线增量构建自传：只处理 id > lastProcessedEventId 的新事件，重复调用幂等。
     * 返回新生成的 Episode 数量。
     */
    fun bootstrapFromEvents(events: List<LifeEvent>, now: Long = clock()): Int {
        val snap = store.snapshot()
        val fresh = events.filter { it.id > snap.lastProcessedEventId }.sortedBy { it.id }
        if (fresh.isEmpty()) return 0
        val newEpisodes = segmentEvents(fresh)
        val allEpisodes = snap.episodes + newEpisodes
        val newLinks = inferLinks(allEpisodes, snap.causalLinks, newEpisodes, now)
        val maxId = fresh.maxOf { it.id }
        store.mutate { s ->
            s.copy(
                episodes = s.episodes + newEpisodes,
                causalLinks = (s.causalLinks + newLinks).distinctBy { it.id },
                lastProcessedEventId = maxOf(s.lastProcessedEventId, maxId),
                updatedAt = now
            )
        }
        return newEpisodes.size
    }

    private fun segmentEvents(events: List<LifeEvent>): List<Episode> {
        // 同一自然日、相同 kind、间隔 ≤ 10 分钟的连续事件合并为一个片段；跨 kind/跨日切分
        val groups = ArrayList<MutableList<LifeEvent>>()
        var current = ArrayList<LifeEvent>()
        for (e in events) {
            val prev = current.lastOrNull()
            val sameDay = prev != null && localDate(prev.at) == localDate(e.at)
            val close = prev != null && e.at - prev.at <= 10 * 60_000L
            val sameKind = prev != null && prev.kind == e.kind
            if (prev == null || (sameDay && close && sameKind)) {
                current.add(e)
            } else {
                groups.add(current)
                current = ArrayList<LifeEvent>().apply { add(e) }
            }
        }
        if (current.isNotEmpty()) groups.add(current)
        return groups.mapIndexed { idx, group -> episodeOf(group, idx) }
    }

    private fun episodeOf(events: List<LifeEvent>, index: Int): Episode {
        val first = events.first()
        val last = events.last()
        val summaries = events.map { SensitiveTextFilter.redact(it.summary).take(160) }
        val payload = LinkedHashMap<String, String>()
        events.forEach { e -> e.payload.forEach { (k, v) -> if (k !in payload) payload[k] = v } }
        val rawGoal = payload["goal"].orEmpty().ifBlank { first.summary }
        val goal = SensitiveTextFilter.redact(rawGoal).take(160)
        val goalKey = payload["goalKey"].orEmpty().ifBlank { normalizeGoal(goal) }
        val outcome = inferOutcome(events)
        val context = SensitiveTextFilter.redactContext(payload)
        val id = "ep-${localDate(first.at)}-${first.id}-$index"
        return Episode(
            id = id,
            startAt = first.at,
            endAt = last.at,
            title = SensitiveTextFilter.redact(first.summary).take(60).ifBlank { "未命名片段" },
            goal = goal,
            goalKey = goalKey,
            context = context,
            actions = summaries,
            outcome = outcome,
            eventIds = events.map { it.id },
            confidence = events.count { it.verified }.let { verified ->
                if (verified > 0) (0.75f + verified * 0.05f).coerceAtMost(0.95f) else 0.7f
            }
        )
    }

    private fun inferOutcome(events: List<LifeEvent>): EpisodeOutcome {
        val text = events.joinToString(" ") { it.summary + " " + it.payload.values.joinToString(" ") }
        val payloadOutcome = events.firstNotNullOfOrNull { e ->
            e.payload["outcome"]?.takeIf { it.isNotBlank() }
        }
        if (payloadOutcome != null) {
            val parsed = runCatching { EpisodeOutcome.valueOf(payloadOutcome.uppercase(Locale.ROOT)) }.getOrNull()
            if (parsed != null) return parsed
        }
        if (events.any { it.payload["ok"] == "false" }) return EpisodeOutcome.FAILED
        if (text.contains("取消") || text.contains("放弃")) return EpisodeOutcome.CANCELLED
        if (text.contains("失败") || text.contains("卡住") || text.contains("中断") || text.contains("没做完")) {
            return if (text.contains("受阻") || text.contains("卡住")) EpisodeOutcome.BLOCKED else EpisodeOutcome.FAILED
        }
        if (text.contains("完成") || text.contains("成功") || events.any { it.payload["ok"] == "true" }) return EpisodeOutcome.COMPLETED
        return EpisodeOutcome.OPEN
    }

    private fun inferLinks(
        allEpisodes: List<Episode>,
        existingLinks: List<CausalLink>,
        newEpisodes: List<Episode>,
        now: Long
    ): List<CausalLink> {
        val out = ArrayList<CausalLink>()
        val existingIds = existingLinks.map { it.id }.toMutableSet()
        val byEventId = allEpisodes.flatMap { ep -> ep.eventIds.map { it to ep } }.toMap()
        val sorted = allEpisodes.sortedBy { it.startAt }
        for (ep in newEpisodes) {
            // 1) 事件 payload 显式声明 causeEventId -> 已确认因果边
            var explicitCauseAdded = false
            val causeEventId = ep.context["causeEventId"]?.toLongOrNull()
            if (causeEventId != null) {
                val from = byEventId[causeEventId]
                if (from != null && from.id != ep.id) {
                    val relation = runCatching {
                        CausalRelation.valueOf((ep.context["causeRelation"] ?: "BLOCKED").uppercase(Locale.ROOT))
                    }.getOrDefault(CausalRelation.BLOCKED)
                    val link = CausalLink(
                        id = "link-${from.id}-${ep.id}-${relation.name}",
                        fromEpisodeId = from.id,
                        toEpisodeId = ep.id,
                        relation = relation,
                        status = LinkStatus.CONFIRMED,
                        evidenceEventIds = listOf(causeEventId),
                        strength = 0.9f,
                        note = "事件回执/上下文明确给出因果关联（causeEventId=$causeEventId）",
                        createdAt = now
                    )
                    if (existingIds.add(link.id)) out.add(link)
                    explicitCauseAdded = true
                }
            }
            // 2) 相同 goalKey 跨日延续：没有直接证据只能是 HYPOTHESIS
            if (!explicitCauseAdded) {
                val prev = sorted.lastOrNull {
                    it.id != ep.id && it.startAt < ep.startAt && it.goalKey.isNotBlank() && it.goalKey == ep.goalKey &&
                        localDate(it.startAt) != localDate(ep.startAt)
                }
                if (prev != null) {
                    val link = CausalLink(
                        id = "link-${prev.id}-${ep.id}-CONTINUED",
                        fromEpisodeId = prev.id,
                        toEpisodeId = ep.id,
                        relation = CausalRelation.CONTINUED,
                        status = LinkStatus.HYPOTHESIS,
                        evidenceEventIds = (prev.eventIds + ep.eventIds).take(3),
                        strength = 0.5f,
                        note = "同一目标跨日延续（仅时间与主题相关，推测待确认，需用户确认后才算事实）",
                        createdAt = now
                    )
                    if (existingIds.add(link.id)) out.add(link)
                }
            }
        }
        return out
    }

    // ---------- 显式记录 / 纠错 / 遗忘 ----------

    fun recordEpisode(episode: Episode): Episode {
        val safe = episode.copy(
            title = SensitiveTextFilter.redact(episode.title),
            goal = SensitiveTextFilter.redact(episode.goal),
            actions = episode.actions.map { SensitiveTextFilter.redact(it) },
            context = SensitiveTextFilter.redactContext(episode.context)
        )
        store.upsertEpisode(safe)
        return safe
    }

    fun link(
        fromEpisodeId: String,
        toEpisodeId: String,
        relation: CausalRelation,
        status: LinkStatus = LinkStatus.HYPOTHESIS,
        evidenceEventIds: List<Long> = emptyList(),
        note: String = "",
        now: Long = clock()
    ): CausalLink? {
        val snap = store.snapshot()
        if (snap.episodes.none { it.id == fromEpisodeId } || snap.episodes.none { it.id == toEpisodeId }) return null
        // 严禁编造事实：没有证据的边自动降级为推测
        val effective = if (status == LinkStatus.CONFIRMED && evidenceEventIds.isEmpty()) LinkStatus.HYPOTHESIS else status
        val safeNote = if (status == LinkStatus.CONFIRMED && evidenceEventIds.isEmpty()) {
            "证据不足，已自动降级为推测待确认" + if (note.isBlank()) "" else "；$note"
        } else SensitiveTextFilter.redact(note)
        val link = CausalLink(
            id = "link-$fromEpisodeId-$toEpisodeId-${relation.name}",
            fromEpisodeId = fromEpisodeId,
            toEpisodeId = toEpisodeId,
            relation = relation,
            status = effective,
            evidenceEventIds = evidenceEventIds,
            strength = if (effective == LinkStatus.CONFIRMED) 0.9f else 0.5f,
            note = safeNote,
            createdAt = now
        )
        store.upsertLink(link)
        return link
    }

    fun confirmLink(linkId: String, note: String = "", now: Long = clock()): CausalLink? {
        val old = store.snapshot().causalLinks.firstOrNull { it.id == linkId } ?: return null
        val updated = old.copy(
            status = LinkStatus.CONFIRMED,
            strength = 0.9f,
            note = note.ifBlank { old.note + "（用户确认）" },
            createdAt = now
        )
        store.upsertLink(updated)
        return updated
    }

    fun correctLink(linkId: String, status: LinkStatus? = null, note: String = ""): CausalLink? {
        val old = store.snapshot().causalLinks.firstOrNull { it.id == linkId } ?: return null
        val updated = old.copy(
            status = status ?: old.status,
            note = SensitiveTextFilter.redact(note.ifBlank { old.note }),
            createdAt = clock()
        )
        store.upsertLink(updated)
        if (note.isNotBlank()) {
            syncPersona { DigitalPersona.markCorrection("因果边 ${old.fromEpisodeId}->${old.toEpisodeId}", updated.status.label, note) }
        }
        return updated
    }

    fun forgetEpisode(episodeId: String): Boolean {
        val old = store.snapshot().episodes.firstOrNull { it.id == episodeId } ?: return false
        store.upsertEpisode(old.copy(forgotten = true, title = "[已遗忘]", goal = "[已遗忘]", actions = emptyList(), context = emptyMap()))
        syncPersona { DigitalPersona.forgetSelfItem(old.title) }
        evolvePersonality()
        return true
    }

    fun correctEpisodeTitle(episodeId: String, correctedTitle: String): Episode? {
        val old = store.snapshot().episodes.firstOrNull { it.id == episodeId } ?: return null
        val safe = SensitiveTextFilter.redact(correctedTitle.trim()).take(80)
        val updated = old.copy(title = safe, goal = safe)
        store.upsertEpisode(updated)
        syncPersona { DigitalPersona.markCorrection(old.title, safe, "自传纠错") }
        evolvePersonality()
        return updated
    }

    fun episodes(includeForgotten: Boolean = false): List<Episode> {
        val list = store.snapshot().episodes
        return if (includeForgotten) list else list.filterNot { it.forgotten }
    }

    fun links(): List<CausalLink> = store.snapshot().causalLinks

    fun addCommitment(title: String, detail: String = "", dueAt: Long? = null, episodeId: String = "", now: Long = clock()): Commitment {
        val safeTitle = SensitiveTextFilter.redact(title.trim()).take(100)
        val commitment = Commitment(
            id = "commit-${now}-${safeTitle.hashCode().toString(16)}",
            title = safeTitle,
            detail = SensitiveTextFilter.redact(detail).take(300),
            dueAt = dueAt,
            status = CommitmentStatus.OPEN,
            episodeId = episodeId,
            createdAt = now,
            updatedAt = now
        )
        store.upsertCommitment(commitment)
        syncPersona { it.copy(commitments = (it.commitments + safeTitle).distinct().takeLast(20)) }
        evolvePersonality(now)
        return commitment
    }

    fun updateCommitment(id: String, status: CommitmentStatus, now: Long = clock()): Commitment? {
        val old = store.snapshot().commitments.firstOrNull { it.id == id } ?: return null
        val updated = old.copy(status = status, updatedAt = now)
        store.upsertCommitment(updated)
        syncPersona { it.copy(commitments = it.commitments - old.title) }
        evolvePersonality(now)
        return updated
    }

    // ---------- 晨昏章节反思 ----------

    fun reflectFromRhythm(reading: RhythmReading?, now: Long = clock()): LifeChapter? {
        if (reading == null || !reading.reflectionDue) return null
        val kind = when (reading.phase) {
            RhythmPhase.MORNING_REFLECTION -> ChapterKind.MORNING
            RhythmPhase.NIGHT_REFLECTION -> ChapterKind.NIGHT
            else -> return null
        }
        return reflect(kind, now)
    }

    /** 生成/幂等更新晨间或夜间章节；默认晨间回顾昨日、夜间回顾当日。 */
    fun reflect(kind: ChapterKind, now: Long = clock()): LifeChapter {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val targetDate = if (kind == ChapterKind.MORNING) today.minusDays(1) else today
        val snap = store.snapshot()
        val eps = snap.episodes.filter { !it.forgotten && localDate(it.startAt) == targetDate }.sortedBy { it.startAt }
        val epIds = eps.map { it.id }.toSet()
        val relatedLinks = snap.causalLinks.filter {
            (it.fromEpisodeId in epIds || it.toEpisodeId in epIds)
        }.filter { link ->
            val from = snap.episodes.firstOrNull { it.id == link.fromEpisodeId }
            val to = snap.episodes.firstOrNull { it.id == link.toEpisodeId }
            from?.forgotten != true && to?.forgotten != true
        }
        val openCommitments = snap.commitments.filter { it.status == CommitmentStatus.OPEN }
        val openLoops = buildList {
            openCommitments.forEach { add("未完成承诺：${it.title}") }
            eps.filter { it.outcome == EpisodeOutcome.FAILED || it.outcome == EpisodeOutcome.BLOCKED || it.outcome == EpisodeOutcome.OPEN }
                .forEach { e -> add("未闭环：${e.title.take(50)}（${e.outcome.label}）") }
        }.distinct().take(6)
        val patterns = buildList {
            val blocked = eps.count { it.outcome == EpisodeOutcome.BLOCKED || it.outcome == EpisodeOutcome.FAILED }
            if (blocked > 0) add("受阻/失败片段 $blocked 个")
            val continued = relatedLinks.filter { it.relation == CausalRelation.CONTINUED }
            if (continued.isNotEmpty()) add("跨日延续 ${continued.size} 条")
            val confirmed = relatedLinks.count { it.status == LinkStatus.CONFIRMED }
            val hypothesis = relatedLinks.count { it.status == LinkStatus.HYPOTHESIS }
            if (confirmed > 0) add("已确认因果 $confirmed 条")
            if (hypothesis > 0) add("推测待确认 $hypothesis 条")
        }.distinct()
        val themes = eps.map { it.title.take(24) }.distinct().take(5)
        val narrative = buildString {
            append(kind.label).append(" · ").append(targetDate).append("：")
            if (eps.isEmpty()) {
                append("没有记录到新的事件片段，保持观察。")
            } else {
                append("共 ").append(eps.size).append(" 个片段。")
                eps.take(5).forEach { e ->
                    append("〔").append(e.title.take(50)).append("（").append(e.outcome.label).append("）〕")
                }
            }
            if (relatedLinks.isNotEmpty()) {
                append(" 因果链：")
                relatedLinks.take(4).forEach { l ->
                    val from = snap.episodes.firstOrNull { it.id == l.fromEpisodeId }?.title?.take(26) ?: l.fromEpisodeId
                    val to = snap.episodes.firstOrNull { it.id == l.toEpisodeId }?.title?.take(26) ?: l.toEpisodeId
                    append("「").append(from).append("」--").append(l.relation.label)
                        .append("（").append(l.status.label).append("）-->「").append(to).append("」")
                }
            }
            if (openLoops.isNotEmpty()) append(" 待处理：").append(openLoops.take(3).joinToString("；"))
        }.let { SensitiveTextFilter.redact(it) }

        val start = targetDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = targetDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        val chapter = LifeChapter(
            id = "chapter-$targetDate-${kind.name.lowercase(Locale.ROOT)}",
            kind = kind,
            dateKey = targetDate.toString(),
            startAt = start,
            endAt = end,
            title = "${kind.label} · $targetDate",
            narrative = narrative,
            episodeIds = eps.map { it.id },
            themes = themes,
            patterns = patterns,
            openLoops = openLoops,
            createdAt = now
        )
        store.mutate { s ->
            s.copy(
                chapters = s.chapters.filterNot { it.id == chapter.id } + chapter,
                persona = s.persona.copy(
                    patterns = (s.persona.patterns + patterns).distinct().takeLast(12),
                    commitments = openCommitments.map { it.title }.distinct().take(12),
                    narrative = narrative.take(400)
                ),
                updatedAt = now
            )
        }
        syncPersona { DigitalPersona.SelfModel(
            preferences = it.preferences,
            patterns = (it.patterns + patterns).distinct().takeLast(12),
            commitments = openCommitments.map { c -> c.title }.distinct().take(12),
            corrections = it.corrections,
            forgotten = it.forgotten,
            narrative = narrative.take(400),
            communicationTraits = it.communicationTraits,
            workflowHabits = it.workflowHabits,
            longTermCommitments = it.longTermCommitments,
            version = it.version
        ) }
        evolvePersonality(now)
        return chapter
    }

    fun chapters(): List<LifeChapter> = store.snapshot().chapters.sortedBy { it.createdAt }

    fun latestChapter(): LifeChapter? = chapters().lastOrNull()

    fun chapterFor(date: LocalDate, kind: ChapterKind): LifeChapter? =
        store.snapshot().chapters.firstOrNull { it.dateKey == date.toString() && it.kind == kind }

    // ---------- 因果回溯问答 ----------

    fun ask(query: String, now: Long = clock()): AutobiographyAnswer {
        val q = query.trim()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val targetDates: Set<LocalDate>? = when {
            q.contains("前天") -> setOf(today.minusDays(2))
            q.contains("昨天") || q.contains("昨日") -> setOf(today.minusDays(1))
            q.contains("今天") || q.contains("今日") -> setOf(today)
            q.contains("明天") || q.contains("明日") -> setOf(today.plusDays(1))
            q.contains("本周") || q.contains("这周") || q.contains("最近七天") -> (-6L..0L).map { today.plusDays(it) }.toSet()
            else -> null
        }
        val snap = store.snapshot()
        val visible = snap.episodes.filterNot { it.forgotten }
        val dateFiltered = if (targetDates == null) visible else visible.filter { localDate(it.startAt) in targetDates }
        val stop = setOf("为什么", "前天", "昨天", "今天", "明天", "任务", "卡住", "失败", "没做完", "那个", "这个", "怎么", "如何", "原因", "什么", "的", "了", "吗", "呢", "是", "我")
        val tokens = Regex("[A-Za-z0-9\\u4e00-\\u9fff]{2,}").findAll(q).map { it.value }
            .filter { it !in stop && it.length >= 2 }.toList()
        val wantsProblem = q.contains("卡住") || q.contains("失败") || q.contains("没做完") || q.contains("为什么") || q.contains("受阻")
        val matched = dateFiltered.map { ep ->
            var score = 0
            val haystack = (ep.title + " " + ep.goal + " " + ep.actions.joinToString(" ")).lowercase(Locale.ROOT)
            tokens.forEach { tok -> if (haystack.contains(tok.lowercase(Locale.ROOT))) score += 2 }
            if (q.contains("任务") && haystack.contains("任务")) score += 1
            if (wantsProblem && (ep.outcome == EpisodeOutcome.FAILED || ep.outcome == EpisodeOutcome.BLOCKED)) score += 2
            ep to score
        }.filter { (ep, score) ->
            score > 0 || (targetDates != null && tokens.isEmpty())
        }.sortedByDescending { it.second }
            .map { it.first }
            .ifEmpty { if (targetDates != null) dateFiltered.sortedByDescending { it.startAt }.take(1) else emptyList() }
            .take(3)

        if (matched.isEmpty()) {
            return AutobiographyAnswer(
                query = q,
                answer = "没有找到与该时间/主题匹配的自传片段；我不会编造不存在的经历。",
                at = now
            )
        }

        // 沿因果边双向 BFS 回溯：incoming 用于找原因，outgoing 用于看后续影响
        val allLinks = snap.causalLinks.filter { l ->
            val from = snap.episodes.firstOrNull { it.id == l.fromEpisodeId }
            val to = snap.episodes.firstOrNull { it.id == l.toEpisodeId }
            from?.forgotten != true && to?.forgotten != true
        }
        val chain = ArrayList<CausalLink>()
        val visitedEp = matched.map { it.id }.toMutableSet()
        val queue = ArrayDeque(matched.map { it.id })
        while (queue.isNotEmpty() && chain.size < 10) {
            val id = queue.removeFirst()
            val touching = allLinks.filter { it.fromEpisodeId == id || it.toEpisodeId == id }
            for (l in touching) {
                if (chain.none { it.id == l.id }) {
                    chain.add(l)
                    val other = if (l.fromEpisodeId == id) l.toEpisodeId else l.fromEpisodeId
                    if (visitedEp.add(other)) queue.add(other)
                }
            }
        }
        val uncertainty = ArrayList<String>()
        chain.filter { it.status == LinkStatus.HYPOTHESIS }.forEach { l ->
            uncertainty.add("${l.fromEpisodeId} -> ${l.toEpisodeId} 仅是推测（${l.relation.label}），待用户确认")
        }
        matched.forEach { e ->
            if (e.eventIds.isEmpty()) uncertainty.add("片段 ${e.id} 缺少原始事件证据")
        }
        val confirmedCauses = chain.filter { it.status == LinkStatus.CONFIRMED && it.toEpisodeId in visitedEp }
        val evidence = chain.flatMap { it.evidenceEventIds }.distinct()
        val answer = buildString {
            append("找到 ").append(matched.size).append(" 个相关片段（")
            append(matched.joinToString("；") { "${it.title}（${it.outcome.label}）" })
            append("）。")
            if (confirmedCauses.isNotEmpty()) {
                append("已确认因果链：")
                confirmedCauses.take(4).forEach { l ->
                    append("${l.fromEpisodeId} --${l.relation.label}--> ${l.toEpisodeId}；")
                }
            } else if (chain.isNotEmpty()) {
                append("目前只有推测关系，没有已确认因果证据：")
                chain.take(4).forEach { l ->
                    append("${l.fromEpisodeId} --${l.relation.label}（${l.status.label}）--> ${l.toEpisodeId}；")
                }
            } else {
                append("没有找到跨片段因果边，只能确认这些片段本身的结果，不能断言原因。")
            }
            if (uncertainty.isNotEmpty()) append("存在 ${uncertainty.size} 项待确认推测，已单列。")
        }.let { SensitiveTextFilter.redact(it) }

        return AutobiographyAnswer(
            query = q,
            answer = answer,
            matchedEpisodes = matched,
            causalChain = chain,
            evidence = evidence.map { it.toString() },
            uncertainty = uncertainty,
            at = now
        )
    }

    // ---------- DigitalPersona 自我模型 ----------

    fun selfModel(): DigitalPersona.SelfModel = DigitalPersona.selfModel()

    fun editSelfModel(
        preferences: List<String>? = null,
        patterns: List<String>? = null,
        commitments: List<String>? = null,
        narrative: String? = null
    ): DigitalPersona.SelfModel {
        val next = DigitalPersona.editSelfModel(preferences, patterns, commitments, narrative)
        persistPersona(next)
        return next
    }

    fun markCorrection(original: String, corrected: String, note: String = ""): DigitalPersona.SelfModel {
        val next = DigitalPersona.markCorrection(original, corrected, note)
        persistPersona(next)
        evolvePersonality()
        return DigitalPersona.selfModel()
    }

    fun forgetSelfItem(item: String): DigitalPersona.SelfModel {
        val next = DigitalPersona.forgetSelfItem(item)
        persistPersona(next)
        evolvePersonality()
        return DigitalPersona.selfModel()
    }

    /** 4.5.0 性格倾向演化：从跨日章节/Episode/承诺/纠错确定性沉淀，可解释、可纠错、可遗忘。 */
    fun evolvePersonality(now: Long = clock()): DigitalPersona.SelfModel {
        val snap = store.snapshot()
        val next = PersonalityEvolver.evolve(
            base = snap.persona,
            episodes = snap.episodes,
            chapters = snap.chapters,
            commitments = snap.commitments,
            now = now
        )
        DigitalPersona.setSelfModel(next)
        store.mutate { it.copy(persona = next, updatedAt = now) }
        return next
    }

    fun personaSummary(): String = PersonalityEvolver.personaSummary(DigitalPersona.selfModel())

    private fun persistPersona(model: DigitalPersona.SelfModel) {
        store.mutate { it.copy(persona = model, updatedAt = clock()) }
    }

    private fun syncPersona(transform: (DigitalPersona.SelfModel) -> DigitalPersona.SelfModel) {
        val next = transform(DigitalPersona.selfModel())
        DigitalPersona.setSelfModel(next)
        persistPersona(next)
    }

    // ---------- 工具 ----------

    private fun localDate(at: Long): LocalDate =
        Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

    private fun normalizeGoal(goal: String): String =
        goal.replace(Regex("[\\s，。！？、,.!?；;：:]+"), "").take(20).lowercase(Locale.ROOT)
}

/** 供外部/单测使用的生命周期钩子：充电触发晨昏反思。 */
object AutobiographyReflector {
    fun onRhythm(engine: AutobiographyEngine?, reading: RhythmReading?, now: Long = System.currentTimeMillis()): LifeChapter? {
        if (engine == null) return null
        return engine.reflectFromRhythm(reading, now)
    }

    fun onChargingStarted(engine: AutobiographyEngine?, reading: RhythmReading?, now: Long = System.currentTimeMillis()): LifeChapter? {
        if (reading == null) return null
        val kind = when (reading.phase) {
            RhythmPhase.MORNING_REFLECTION -> ChapterKind.MORNING
            RhythmPhase.NIGHT_REFLECTION -> ChapterKind.NIGHT
            else -> null
        } ?: return null
        return engine?.reflect(kind, now)
    }
}
