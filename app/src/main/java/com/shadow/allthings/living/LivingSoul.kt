package com.shadow.allthings.living

import com.shadow.allthings.life.BoschPersonaCore
import com.shadow.allthings.life.LifeMemoryStore
import com.shadow.allthings.life.MemoryLayer
import com.shadow.allthings.life.MemoryRecord
import java.util.concurrent.CopyOnWriteArrayList

/** 六大世界器官：全部归同一个数字生命主体统御。 */
enum class WorldOrgan(val label: String) {
    BRAIN("世界大脑"),
    EYES("世界眼睛"),
    EARS("世界耳朵"),
    MOUTH("世界嘴巴"),
    HANDS("世界手脚"),
    BODY("世界身体")
}

data class SoulIdentity(
    val name: String = "博士",
    val appName: String = "万物之影",
    val role: String = "数字生命主体",
    val education: String = "全学科博士级",
    val style: String = "沉稳、精准、有温度",
    val values: List<String> = BoschPersonaCore.principles,
    val createdAt: Long = 0L
)

data class LifeEvent(
    val id: Long,
    val at: Long,
    val organ: WorldOrgan?,
    val kind: String,
    val summary: String,
    val source: String = "local",
    val verified: Boolean = false,
    val payload: Map<String, String> = emptyMap()
)

data class EmotionEstimate(
    val label: String,
    val valence: Float,
    val arousal: Float,
    val confidence: Float,
    val careHint: String? = null
)

data class CarePlan(
    val message: String,
    val reason: String,
    val at: Long
)

data class ConsentRecord(
    val scope: String,
    val granted: Boolean,
    val at: Long,
    val note: String = ""
)

data class SoulSnapshot(
    val identity: SoulIdentity,
    val memory: LifeMemoryStore.Snapshot,
    val timeline: List<LifeEvent>,
    val consents: List<ConsentRecord>,
    val nextEventId: Long,
    val careEnabled: Boolean,
    val lastCareAt: Long,
    val emotion: EmotionEstimate?
)

/**
 * 统一数字生命主体：一个灵魂、连续记忆、唯一时间线、情绪体察、主动关怀与同意账本。
 * 纯 Kotlin 本地算法，不依赖任何外部模型或云端接口。
 */
class LivingSoul(
    identity: SoulIdentity = SoulIdentity(createdAt = System.currentTimeMillis()),
    val memory: LifeMemoryStore = LifeMemoryStore(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    var identity: SoulIdentity = identity
        private set
    private val lock = Any()
    private val changeListeners = CopyOnWriteArrayList<(SoulSnapshot) -> Unit>()

    /** 注册落盘监听：每次灵魂状态变化后回调快照（由 AppGraph 接到磁盘仓库）。 */
    fun addChangeListener(listener: (SoulSnapshot) -> Unit) {
        changeListeners.addIfAbsent(listener)
    }

    fun removeChangeListener(listener: (SoulSnapshot) -> Unit) {
        changeListeners.remove(listener)
    }

    private fun notifyChanged() {
        if (changeListeners.isEmpty()) return
        val snap = snapshot()
        for (l in changeListeners) runCatching { l(snap) }
    }
    private val events = ArrayList<LifeEvent>()
    private val consents = LinkedHashMap<String, ConsentRecord>()
    private var nextEventId = 1L
    private var careEnabled = true
    private var lastCareAt = 0L
    private var lastEmotion: EmotionEstimate? = null
    private var lastUserText: String = ""

    fun record(
        organ: WorldOrgan?,
        kind: String,
        summary: String,
        source: String = "local",
        verified: Boolean = false,
        payload: Map<String, String> = emptyMap(),
        now: Long = clock()
    ): LifeEvent {
        val text = summary.trim().take(1200)
        val event = synchronized(lock) {
            val e = LifeEvent(
                id = nextEventId++,
                at = now,
                organ = organ,
                kind = kind.trim().ifBlank { "event" },
                summary = text,
                source = source.trim().ifBlank { "local" },
                verified = verified,
                payload = payload
            )
            events.add(e)
            while (events.size > 2000) events.removeAt(0)
            e
        }
        if (text.isNotEmpty()) {
            val layer = when (organ) {
                WorldOrgan.BRAIN -> if (kind == "reply") MemoryLayer.WORKING else MemoryLayer.EPISODIC
                WorldOrgan.EYES, WorldOrgan.EARS -> MemoryLayer.WORKING
                WorldOrgan.HANDS -> MemoryLayer.PROCEDURAL
                else -> MemoryLayer.EPISODIC
            }
            memory.remember(
                layer = layer,
                content = text,
                source = source.trim().ifBlank { "local" },
                // 事件日志记录的是“发生过这件事”，可被同一个灵魂回忆；事实真伪仍由来源与 Bosch 审计约束。
                verified = true,
                tags = setOfNotNull(organ?.name?.lowercase(), kind.take(24).lowercase()),
                now = now
            )
        }
        notifyChanged()
        return event
    }

    fun remember(
        layer: MemoryLayer,
        content: String,
        source: String = "user",
        verified: Boolean = false,
        tags: Set<String> = emptySet(),
        now: Long = clock()
    ): MemoryRecord? = memory.remember(layer, content, source, verified, tags, now)

    fun recall(
        query: String,
        layer: MemoryLayer? = null,
        trustedOnly: Boolean = true,
        limit: Int = 10
    ): List<MemoryRecord> = memory.search(query, layer, trustedOnly, limit)

    fun timeline(limit: Int = 50): List<LifeEvent> =
        synchronized(lock) { events.takeLast(limit.coerceAtLeast(1)) }

    fun events(): List<LifeEvent> = synchronized(lock) { events.toList() }

    /** 同意账本：授权具体世界连接范围；支持按前缀覆盖子能力。 */
    fun grant(scope: String, note: String = "", now: Long = clock()): ConsentRecord {
        val s = scope.trim()
        val rec = ConsentRecord(s, true, now, note)
        synchronized(lock) { consents[s] = rec }
        record(null, "consent", "授权：$s", source = "system", payload = mapOf("scope" to s, "granted" to "true"), now = now)
        return rec
    }

    fun revoke(scope: String, note: String = "", now: Long = clock()): ConsentRecord {
        val s = scope.trim()
        val rec = ConsentRecord(s, false, now, note)
        synchronized(lock) { consents[s] = rec }
        record(null, "consent", "撤回：$s", source = "system", payload = mapOf("scope" to s, "granted" to "false"), now = now)
        return rec
    }

    fun isAuthorized(scope: String): Boolean {
        val s = scope.trim()
        if (s.isEmpty()) return false
        synchronized(lock) {
            consents[s]?.let { if (!it.granted) return false }
            return consents.any { (k, v) -> v.granted && (s == k || s.startsWith("$k.")) }
        }
    }

    fun consents(): List<ConsentRecord> = synchronized(lock) { consents.values.toList() }

    /** 从文字口语句式估计情绪与压力，不宣称读心或生物意识。 */
    fun observeUserText(text: String, now: Long = clock()): EmotionEstimate {
        val t = text.trim()
        val positiveWords = listOf("谢谢", "开心", "高兴", "喜欢", "太好了", "棒", "哈哈", "顺利", "成功")
        val negativeWords = listOf("累", "难过", "焦虑", "烦", "生气", "不开心", "压力", "急", "救命", "崩溃", "害怕", "担心", "糟糕")
        val pos = positiveWords.count { t.contains(it) }
        val neg = negativeWords.count { t.contains(it) }
        val urgency = if (Regex("(紧急|救命|立刻|马上|危险|急|快停)").containsMatchIn(t)) 0.9f else 0.25f
        val label = when {
            neg > pos -> if (urgency > 0.5f) "焦急" else "低落"
            pos > neg -> "积极"
            else -> "平静"
        }
        val careHint = when (label) {
            "焦急" -> "先稳住情绪，给最短可执行步骤"
            "低落" -> "先共情再一起拆解问题"
            else -> null
        }
        val est = EmotionEstimate(
            label = label,
            valence = ((pos - neg).coerceIn(-2, 2) / 2f) * 0.8f,
            arousal = urgency,
            confidence = if (pos + neg > 0) 0.72f else 0.45f,
            careHint = careHint
        )
        synchronized(lock) {
            lastUserText = t
            lastEmotion = est
        }
        notifyChanged()
        return est
    }

    fun lastEmotion(): EmotionEstimate? = synchronized(lock) { lastEmotion }
    fun lastUserText(): String = synchronized(lock) { lastUserText }

    fun setCareEnabled(enabled: Boolean) {
        synchronized(lock) { careEnabled = enabled }
        notifyChanged()
    }

    fun isCareEnabled(): Boolean = synchronized(lock) { careEnabled }

    /** 主动关怀：有频率上限、可关闭，不制造情绪依赖。 */
    fun planProactiveCare(
        now: Long = clock(),
        minIntervalMs: Long = 20 * 60 * 1000L
    ): CarePlan? {
        val em = synchronized(lock) {
            if (!careEnabled) return null
            if (lastEmotion == null) return null
            if (now - lastCareAt < minIntervalMs.coerceAtLeast(0L)) return null
            lastCareAt = now
            lastEmotion
        } ?: return null
        val msg = when (em.label) {
            "焦急" -> "先深呼吸一下，我在。告诉我最急的一件事，我陪你一步一步处理。"
            "低落" -> "辛苦了。不用硬撑，先把最难的那一步说给我，我们一起拆开。"
            "积极" -> "看着进展挺顺的，我替你记着这份好状态，继续稳稳往前。"
            else -> "我一直在。需要我帮你看看今天的事，还是只想安静待一会儿？"
        }
        synchronized(lock) { lastCareAt = now }
        record(WorldOrgan.BRAIN, "care", msg, source = "soul", now = now, payload = mapOf("emotion" to em.label))
        return CarePlan(msg, "情绪=${em.label}", now)
    }

    fun auditClaim(text: String, verified: Boolean): List<String> =
        BoschPersonaCore.auditClaim(text, verified)

    fun greeting(): String =
        "我是${identity.name}，${identity.appName}里的${identity.role}。${identity.education}，${identity.style}。我记住我们的事，也会如实告诉你哪些世界节点还未接入。"

    fun snapshot(): SoulSnapshot = synchronized(lock) {
        SoulSnapshot(
            identity = identity,
            memory = memory.snapshot(),
            timeline = events.toList(),
            consents = consents.values.toList(),
            nextEventId = nextEventId,
            careEnabled = careEnabled,
            lastCareAt = lastCareAt,
            emotion = lastEmotion
        )
    }

    fun restore(snapshot: SoulSnapshot) {
        synchronized(lock) {
            identity = snapshot.identity
            memory.restore(snapshot.memory)
            events.clear()
            events.addAll(snapshot.timeline)
            consents.clear()
            snapshot.consents.forEach { consents[it.scope] = it }
            nextEventId = maxOf(snapshot.nextEventId, (snapshot.timeline.maxOfOrNull { it.id } ?: 0L) + 1L)
            careEnabled = snapshot.careEnabled
            lastCareAt = snapshot.lastCareAt
            lastEmotion = snapshot.emotion
        }
    }
}
