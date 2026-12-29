package com.shadow.allthings.life.autobiography

import com.shadow.allthings.digital.DigitalPersona
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * 4.3.0 本地因果自传存储：
 * 逻辑四表 episodes / causal_links / chapters / commitments，原子快照落盘（纯 Kotlin，JVM 可测）。
 * 旧事件不删除；遗忘采用软标记，仅阻止进入自传检索与叙事。
 */
class AutobiographyStore(
    private val file: File,
    private val async: Boolean = false
) {
    companion object {
        val TABLE_NAMES: List<String> = listOf("episodes", "causal_links", "chapters", "commitments")
    }

    private val lock = Any()
    private var snapshotState: AutobiographySnapshot = AutobiographySnapshot()
    @Volatile private var loaded = false
    @Volatile private var lastSavedAt = 0L
    @Volatile private var lastError: String? = null

    init {
        load()
    }

    fun load(): AutobiographySnapshot {
        synchronized(lock) {
            if (!file.isFile) {
                loaded = true
                snapshotState = AutobiographySnapshot()
                return snapshotState
            }
            val decoded = runCatching { AutobiographyCodec.decode(file.readText(Charsets.UTF_8)) }
                .onFailure { lastError = it.message }
                .getOrNull()
            if (decoded != null) snapshotState = decoded
            loaded = true
            return snapshotState
        }
    }

    fun snapshot(): AutobiographySnapshot = synchronized(lock) { snapshotState }

    fun lastSavedAt(): Long = lastSavedAt
    fun lastError(): String? = lastError
    fun path(): String = file.absolutePath

    fun save(next: AutobiographySnapshot = snapshotState): Boolean = synchronized(lock) {
        return try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(AutobiographyCodec.encode(next).toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            snapshotState = next
            lastSavedAt = System.currentTimeMillis()
            lastError = null
            true
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    fun mutate(transform: (AutobiographySnapshot) -> AutobiographySnapshot): AutobiographySnapshot {
        synchronized(lock) {
            val next = transform(snapshotState)
            save(next)
            return next
        }
    }

    fun upsertEpisode(episode: Episode): AutobiographySnapshot = mutate { s ->
        s.copy(episodes = s.episodes.filterNot { it.id == episode.id } + episode, updatedAt = System.currentTimeMillis())
    }

    fun upsertLink(link: CausalLink): AutobiographySnapshot = mutate { s ->
        s.copy(causalLinks = s.causalLinks.filterNot { it.id == link.id } + link, updatedAt = System.currentTimeMillis())
    }

    fun upsertChapter(chapter: LifeChapter): AutobiographySnapshot = mutate { s ->
        s.copy(chapters = s.chapters.filterNot { it.id == chapter.id } + chapter, updatedAt = System.currentTimeMillis())
    }

    fun upsertCommitment(commitment: Commitment): AutobiographySnapshot = mutate { s ->
        s.copy(commitments = s.commitments.filterNot { it.id == commitment.id } + commitment, updatedAt = System.currentTimeMillis())
    }

    fun counts(): Map<String, Int> {
        val s = snapshot()
        return linkedMapOf(
            "episodes" to s.episodes.size,
            "causal_links" to s.causalLinks.size,
            "chapters" to s.chapters.size,
            "commitments" to s.commitments.size
        )
    }
}

/** 无外部 JSON 依赖风险：使用 Android 自带 / 单测 testImplementation 提供的 org.json。 */
object AutobiographyCodec {

    fun encode(s: AutobiographySnapshot): String {
        val root = JSONObject()
        root.put("version", 1)
        root.put("lastProcessedEventId", s.lastProcessedEventId)
        root.put("updatedAt", s.updatedAt)
        root.put("episodes", JSONArray().apply { s.episodes.forEach { put(encodeEpisode(it)) } })
        root.put("causal_links", JSONArray().apply { s.causalLinks.forEach { put(encodeLink(it)) } })
        root.put("chapters", JSONArray().apply { s.chapters.forEach { put(encodeChapter(it)) } })
        root.put("commitments", JSONArray().apply { s.commitments.forEach { put(encodeCommitment(it)) } })
        root.put("persona", JSONObject().apply {
            put("preferences", JSONArray(s.persona.preferences))
            put("patterns", JSONArray(s.persona.patterns))
            put("commitments", JSONArray(s.persona.commitments))
            put("corrections", JSONArray(s.persona.corrections))
            put("forgotten", JSONArray(s.persona.forgotten))
            put("narrative", s.persona.narrative)
            put("communicationTraits", JSONArray().apply { s.persona.communicationTraits.forEach { put(encodeTrait(it)) } })
            put("workflowHabits", JSONArray().apply { s.persona.workflowHabits.forEach { put(encodeTrait(it)) } })
            put("longTermCommitments", JSONArray().apply { s.persona.longTermCommitments.forEach { put(encodeTrait(it)) } })
            put("version", s.persona.version)
        })
        return root.toString()
    }

    fun decode(raw: String): AutobiographySnapshot {
        if (raw.isBlank()) return AutobiographySnapshot()
        val root = JSONObject(raw)
        val episodes = root.optJSONArray("episodes")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { decodeEpisode(it) } }
        }.orEmpty()
        val links = root.optJSONArray("causal_links")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { decodeLink(it) } }
        }.orEmpty()
        val chapters = root.optJSONArray("chapters")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { decodeChapter(it) } }
        }.orEmpty()
        val commitments = root.optJSONArray("commitments")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { decodeCommitment(it) } }
        }.orEmpty()
        val personaObj = root.optJSONObject("persona")
        val persona = if (personaObj == null) DigitalPersona.SelfModel() else DigitalPersona.SelfModel(
            preferences = stringList(personaObj.optJSONArray("preferences")),
            patterns = stringList(personaObj.optJSONArray("patterns")),
            commitments = stringList(personaObj.optJSONArray("commitments")),
            corrections = stringList(personaObj.optJSONArray("corrections")),
            forgotten = stringList(personaObj.optJSONArray("forgotten")),
            narrative = personaObj.optString("narrative", ""),
            communicationTraits = traitList(personaObj.optJSONArray("communicationTraits")),
            workflowHabits = traitList(personaObj.optJSONArray("workflowHabits")),
            longTermCommitments = traitList(personaObj.optJSONArray("longTermCommitments")),
            version = personaObj.optInt("version", 1)
        )
        return AutobiographySnapshot(
            episodes = episodes,
            causalLinks = links,
            chapters = chapters,
            commitments = commitments,
            persona = persona,
            lastProcessedEventId = root.optLong("lastProcessedEventId", 0L),
            updatedAt = root.optLong("updatedAt", 0L)
        )
    }

    private fun encodeEpisode(e: Episode): JSONObject = JSONObject().apply {
        put("id", e.id); put("startAt", e.startAt); put("endAt", e.endAt)
        put("title", e.title); put("goal", e.goal); put("goalKey", e.goalKey)
        put("context", JSONObject().apply { e.context.forEach { (k, v) -> put(k, v) } })
        put("actions", JSONArray(e.actions))
        put("outcome", e.outcome.name); put("eventIds", JSONArray(e.eventIds))
        put("confidence", e.confidence.toDouble()); put("forgotten", e.forgotten)
    }

    private fun decodeEpisode(o: JSONObject): Episode = Episode(
        id = o.optString("id"),
        startAt = o.optLong("startAt"),
        endAt = o.optLong("endAt", o.optLong("startAt")),
        title = o.optString("title"),
        goal = o.optString("goal"),
        goalKey = o.optString("goalKey"),
        context = o.optJSONObject("context")?.let { ctx ->
            ctx.keys().asSequence().associateWith { k -> ctx.optString(k) }
        }.orEmpty(),
        actions = stringList(o.optJSONArray("actions")),
        outcome = runCatching { EpisodeOutcome.valueOf(o.optString("outcome", "OPEN")) }.getOrDefault(EpisodeOutcome.OPEN),
        eventIds = longList(o.optJSONArray("eventIds")),
        confidence = o.optDouble("confidence", 0.8).toFloat(),
        forgotten = o.optBoolean("forgotten", false)
    )

    private fun encodeLink(l: CausalLink): JSONObject = JSONObject().apply {
        put("id", l.id); put("fromEpisodeId", l.fromEpisodeId); put("toEpisodeId", l.toEpisodeId)
        put("relation", l.relation.name); put("status", l.status.name)
        put("evidenceEventIds", JSONArray(l.evidenceEventIds))
        put("strength", l.strength.toDouble()); put("note", l.note); put("createdAt", l.createdAt)
    }

    private fun decodeLink(o: JSONObject): CausalLink = CausalLink(
        id = o.optString("id"),
        fromEpisodeId = o.optString("fromEpisodeId"),
        toEpisodeId = o.optString("toEpisodeId"),
        relation = runCatching { CausalRelation.valueOf(o.optString("relation", "TRIGGERED")) }.getOrDefault(CausalRelation.TRIGGERED),
        status = runCatching { LinkStatus.valueOf(o.optString("status", "HYPOTHESIS")) }.getOrDefault(LinkStatus.HYPOTHESIS),
        evidenceEventIds = longList(o.optJSONArray("evidenceEventIds")),
        strength = o.optDouble("strength", 0.7).toFloat(),
        note = o.optString("note"),
        createdAt = o.optLong("createdAt")
    )

    private fun encodeChapter(c: LifeChapter): JSONObject = JSONObject().apply {
        put("id", c.id); put("kind", c.kind.name); put("dateKey", c.dateKey)
        put("startAt", c.startAt); put("endAt", c.endAt); put("title", c.title); put("narrative", c.narrative)
        put("episodeIds", JSONArray(c.episodeIds)); put("themes", JSONArray(c.themes))
        put("patterns", JSONArray(c.patterns)); put("openLoops", JSONArray(c.openLoops)); put("createdAt", c.createdAt)
    }

    private fun decodeChapter(o: JSONObject): LifeChapter = LifeChapter(
        id = o.optString("id"),
        kind = runCatching { ChapterKind.valueOf(o.optString("kind", "NIGHT")) }.getOrDefault(ChapterKind.NIGHT),
        dateKey = o.optString("dateKey"),
        startAt = o.optLong("startAt"), endAt = o.optLong("endAt"),
        title = o.optString("title"), narrative = o.optString("narrative"),
        episodeIds = stringList(o.optJSONArray("episodeIds")),
        themes = stringList(o.optJSONArray("themes")),
        patterns = stringList(o.optJSONArray("patterns")),
        openLoops = stringList(o.optJSONArray("openLoops")),
        createdAt = o.optLong("createdAt")
    )

    private fun encodeCommitment(c: Commitment): JSONObject = JSONObject().apply {
        put("id", c.id); put("title", c.title); put("detail", c.detail)
        if (c.dueAt != null) put("dueAt", c.dueAt)
        put("status", c.status.name); put("episodeId", c.episodeId)
        put("createdAt", c.createdAt); put("updatedAt", c.updatedAt)
    }

    private fun decodeCommitment(o: JSONObject): Commitment = Commitment(
        id = o.optString("id"),
        title = o.optString("title"),
        detail = o.optString("detail"),
        dueAt = if (o.has("dueAt")) o.optLong("dueAt") else null,
        status = runCatching { CommitmentStatus.valueOf(o.optString("status", "OPEN")) }.getOrDefault(CommitmentStatus.OPEN),
        episodeId = o.optString("episodeId"),
        createdAt = o.optLong("createdAt"), updatedAt = o.optLong("updatedAt")
    )

    private fun encodeTrait(t: com.shadow.allthings.digital.PersonaTrait): JSONObject = JSONObject().apply {
        put("id", t.id); put("statement", t.statement); put("confidence", t.confidence.toDouble())
        put("sourceEpisodeIds", JSONArray(t.sourceEpisodeIds)); put("updatedAt", t.updatedAt); put("userConfirmed", t.userConfirmed)
    }

    private fun traitList(arr: JSONArray?): List<com.shadow.allthings.digital.PersonaTrait> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            com.shadow.allthings.digital.PersonaTrait(
                id = o.optString("id"),
                statement = o.optString("statement"),
                confidence = o.optDouble("confidence", 0.6).toFloat(),
                sourceEpisodeIds = stringList(o.optJSONArray("sourceEpisodeIds")),
                updatedAt = o.optLong("updatedAt", 0L),
                userConfirmed = o.optBoolean("userConfirmed", false)
            )
        }
    }

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
    }

    private fun longList(arr: JSONArray?): List<Long> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { i -> arr.optLong(i) }
    }
}
