package com.shadow.allthings.memory

import android.content.ContentValues
import com.shadow.allthings.data.ShadowDb

/** 记忆种类：偏好、联系人、高频指令、经验轨迹。全部落本地加密库。 */
enum class MemoryKind(val label: String) {
    PREFERENCE("偏好"),
    CONTACT("联系人"),
    COMMAND("常用指令"),
    EXPERIENCE("经验")
}

data class MemoryDraft(val kind: MemoryKind, val subject: String, val value: String)

data class MemoryItem(
    val id: Long = 0,
    val kind: MemoryKind,
    val subject: String,
    val value: String,
    val hits: Int = 1,
    val updatedAt: Long = 0
) {
    fun line(): String = when (kind) {
        MemoryKind.COMMAND -> "${kind.label}：$subject（${hits} 次）"
        MemoryKind.EXPERIENCE -> "${kind.label}：$subject → $value"
        else -> "${kind.label}：$value"
    }
}

/**
 * 记忆抽取器（纯函数，零 Android 依赖，可直接跑 JVM 单测）。
 *
 * 只抽「明确陈述」的事实，不做猜测：
 *  - 偏好：我喜欢/我习惯/我偏好/以后都…
 *  - 联系人：给张三发消息 / 联系李四 / 找王五
 *  - 高频指令：整句归一化后计数，达到阈值才升级成记忆
 */
object MemoryExtractor {

    private val PREFERENCE_RULES = listOf(
        Regex("我(?:喜欢|习惯|偏好|爱)([^，。！？；\\s]{1,16})"),
        Regex("以后(?:都|一律|默认)([^，。！？；\\s]{1,16})"),
        Regex("我(?:叫|是)([\\u4e00-\\u9fa5A-Za-z0-9]{2,10})(?:，|。|\\s|$)")
    )

    private val CONTACT_RULES = listOf(
        Regex("给([\\u4e00-\\u9fa5A-Za-z0-9]{1,12})(?:发消息|发微信|发短信|打电话|发邮件|发红包|转账)"),
        Regex("(?:联系|找|问问)([\\u4e00-\\u9fa5]{2,4})(?:一下|聊聊|问问)?")
    )

    /** 这些词不是人名/称呼，命中就丢弃，避免把「找设置」记成联系人。 */
    private val CONTACT_STOP = setOf(
        "我", "你", "他", "她", "它", "自己", "大家", "客服", "影子", "手机",
        "设置", "文件", "应用", "页面", "桌面", "蓝牙", "无线", "网络", "相册",
        "图片", "视频", "音乐", "通知", "权限", "电池", "存储", "输入法"
    )

    private val LEADING = Regex("^(请|帮我|麻烦|我想要|我要|我想|你)+")

    /** 从一句话里抽所有可记的事实；抽不到返回空表。 */
    fun extract(text: String): List<MemoryDraft> {
        val raw = text.trim()
        if (raw.length < 4) return emptyList()
        val out = ArrayList<MemoryDraft>(3)
        for (rule in PREFERENCE_RULES) {
            val m = rule.find(raw) ?: continue
            val value = m.groupValues.getOrNull(1)?.trim().orEmpty()
            if (value.length in 1..16) {
                out.add(MemoryDraft(MemoryKind.PREFERENCE, m.value.substringBefore(value).trim(), value))
            }
            break
        }
        for (rule in CONTACT_RULES) {
            val m = rule.find(raw) ?: continue
            var name = m.groupValues.getOrNull(1)?.trim().orEmpty()
            // 贪婪匹配会把「一下/聊聊/问问」吃进名字里，先剥掉再判停用词
            listOf("一下", "聊聊", "问问").forEach { name = name.removeSuffix(it) }
            if (name.length in 2..12 && name !in CONTACT_STOP && !CONTACT_STOP.any { name == it }) {
                out.add(MemoryDraft(MemoryKind.CONTACT, name, name))
            }
        }
        return out
    }

    /** 指令归一化：去前缀、去标点、压空白；太短或太长返回 null（不记噪声）。 */
    fun normalizeCommand(text: String): String? {
        var s = text.trim().replace(LEADING, "").trim()
        s = s.replace(Regex("[，。！？；：,.!?;:、\"'“”‘’（）()【】\\[\\]]"), "")
        s = s.replace(Regex("\\s+"), " ")
        if (s.length < 2 || s.length > 30) return null
        return s
    }

    /** 检索用的粗粒度词元：中文二元切分 + 英文/数字整词。 */
    fun keywords(text: String): List<String> {
        val out = LinkedHashSet<String>()
        Regex("[A-Za-z0-9_]{2,}").findAll(text).forEach { out.add(it.value.lowercase()) }
        Regex("[\\u4e00-\\u9fa5]{2,}").findAll(text).forEach { m ->
            val s = m.value
            if (s.length == 2) out.add(s) else {
                for (i in 0 until s.length - 1) out.add(s.substring(i, i + 2))
            }
        }
        return out.toList().take(24)
    }

    /** 相关度：联系方式/偏好命中权重高，经验轨迹次之。 */
    fun score(query: Set<String>, item: MemoryItem): Int {
        if (query.isEmpty()) return 0
        val target = keywords(item.subject + " " + item.value).toSet()
        val overlap = query.count { it in target }
        if (overlap == 0) return 0
        val base = when (item.kind) {
            MemoryKind.CONTACT -> 10
            MemoryKind.PREFERENCE -> 7
            MemoryKind.COMMAND -> 4
            MemoryKind.EXPERIENCE -> 2
        }
        // 命中词数封顶 3：防止长经验条把短联系人挤下去
        return overlap.coerceAtMost(3) * base + item.hits.coerceAtMost(20)
    }
}

/**
 * 记忆流仓库：Mem0 式「抽取 → 去重累加 → 按需召回 → 注入」的本地实现。
 *
 * 边界（如实说）：
 *  - 只做规则抽取，不是语义理解；抽不到的宁可不记，不乱记；
 *  - 全部写本地加密库，没有任何上传路径；
 *  - 高频指令达到 3 次才对外当记忆用，避免一次性指令污染。
 */
class MemoryFlow(private val db: ShadowDb) {

    /** 观察一句用户输入：抽取事实 + 给指令计数。返回本次新学到的事实（可为空）。 */
    @Synchronized
    fun observe(text: String): List<MemoryDraft> {
        val drafts = MemoryExtractor.extract(text)
        drafts.forEach { upsert(it) }
        MemoryExtractor.normalizeCommand(text)?.let { cmd ->
            val hit = rowOf(MemoryKind.COMMAND, cmd)
            if (hit == null) {
                insert(MemoryItem(kind = MemoryKind.COMMAND, subject = cmd, value = "已用 1 次", hits = 1))
            } else {
                bump(hit.id, hit.hits + 1, "已用 ${hit.hits + 1} 次")
            }
        }
        return drafts
    }

    fun remember(kind: MemoryKind, subject: String, value: String) =
        upsert(MemoryDraft(kind, subject, value))

    /** 记录一次走通的经验轨迹，供下次同类任务优先复用。 */
    fun recordExperience(goal: String, labels: List<String>) {
        val sub = goal.trim().take(40)
        val path = labels.filter { it.isNotBlank() }.joinToString(" → ").take(200)
        if (sub.isBlank() || path.isBlank()) return
        upsert(MemoryDraft(MemoryKind.EXPERIENCE, sub, path))
    }

    /** 按查询召回最多 [limit] 条记忆；高频指令需 ≥3 次才出库。 */
    fun recall(query: String, limit: Int = 3): List<MemoryItem> {
        val tokens = MemoryExtractor.keywords(query).toSet()
        if (tokens.isEmpty()) return emptyList()
        val scored = all()
            .filter { it.kind != MemoryKind.COMMAND || it.hits >= 3 }
            .map { it to MemoryExtractor.score(tokens, it) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(limit)
        // 命中即计数，越常用的记忆排得越前
        scored.forEach { bump(it.first.id, it.first.hits + 1, it.first.value) }
        return scored.map { it.first }
    }

    /** 注入对话的一句话摘要；没有相关记忆返回空串。 */
    fun hint(query: String): String {
        val items = recall(query, 3)
        if (items.isEmpty()) return ""
        return "【记忆】" + items.joinToString("；") { it.line() }
    }

    /** 注入任务规划的偏好控件：返回经验里出现过的可点标签。 */
    fun preferredLabels(goal: String): Set<String> {
        val tokens = MemoryExtractor.keywords(goal).toSet()
        return all()
            .asSequence()
            .filter { it.kind == MemoryKind.EXPERIENCE }
            .filter { MemoryExtractor.score(tokens, it) > 0 }
            .flatMap { it.value.split(" → ").asSequence() }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(12)
            .toSet()
    }

    fun all(): List<MemoryItem> = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") {
        db.rows("SELECT id,kind,subject,value,hits,updated_at FROM memory ORDER BY hits DESC, updated_at DESC")
            .mapNotNull { r ->
                val kind = MemoryKind.entries.firstOrNull { it.name == r.str("kind") } ?: return@mapNotNull null
                MemoryItem(
                    id = r.long("id"),
                    kind = kind,
                    subject = r.str("subject"),
                    value = r.str("value"),
                    hits = r.int("hits", 1),
                    updatedAt = r.long("updated_at")
                )
            }
    }.getOrDefault(emptyList())

    fun count(): Int = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") {
        db.rows("SELECT COUNT(*) AS c FROM memory").firstOrNull()?.int("c") ?: 0
    }.getOrDefault(0)

    fun clear() = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") { db.exec("DELETE FROM memory") }

    /** 按主键删除单条记忆，供 TTL 过期清扫使用。 */
    fun forgetById(id: Long): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") {
        db.exec("DELETE FROM memory WHERE id=?", arrayOf<Any?>(id))
        true
    }.getOrDefault(false)

    /** 按关键词遗忘：主题或值命中即删除，供统一遗忘控制面传播调用。 */
    fun forgetMatching(query: String): Int {
        val q = query.trim()
        if (q.isBlank()) return 0
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") {
            val rows = db.rows(
                "SELECT id FROM memory WHERE subject LIKE ? OR value LIKE ?",
                arrayOf("%$q%", "%$q%")
            )
            var n = 0
            rows.forEach { r -> if (forgetById(r.long("id"))) n++ }
            n
        }.getOrDefault(0)
    }

    private fun rowOf(kind: MemoryKind, subject: String): MemoryItem? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") {
        db.rows(
            "SELECT id,kind,subject,value,hits,updated_at FROM memory WHERE kind=? AND subject=? LIMIT 1",
            arrayOf(kind.name, subject)
        ).firstOrNull()?.let {
            MemoryItem(
                it.long("id"), kind, it.str("subject"), it.str("value"),
                it.int("hits", 1), it.long("updated_at")
            )
        }
    }.getOrNull()

    private fun upsert(draft: MemoryDraft) {
        val subject = draft.subject.trim()
        val value = draft.value.trim()
        if (subject.isBlank() || value.isBlank()) return
        val exist = rowOf(draft.kind, subject)
        if (exist == null) {
            insert(MemoryItem(kind = draft.kind, subject = subject, value = value, hits = 1))
        } else {
            bump(exist.id, exist.hits + 1, value)
        }
    }

    private fun insert(item: MemoryItem) {
        val now = System.currentTimeMillis()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") {
            db.insert(
                "memory",
                ContentValues().apply {
                    put("kind", item.kind.name)
                    put("subject", item.subject)
                    put("value", item.value)
                    put("hits", item.hits)
                    put("created_at", now)
                    put("updated_at", now)
                }
            )
        }
    }

    private fun bump(id: Long, hits: Int, value: String) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") {
            db.exec(
                "UPDATE memory SET hits=?, value=?, updated_at=? WHERE id=?",
                arrayOf<Any?>(hits, value, System.currentTimeMillis(), id)
            )
        }
    }
}

/**
 * 静态记忆桥：给无 Context 的执行器（自主探索、候选排序）提供恢复入口。
 * 未绑定或异常时一律返回空，绝不阻断执行。
 */
object MemoryBridge {

    @Volatile
    private var flow: MemoryFlow? = null

    fun bind(store: MemoryFlow?) {
        flow = store
    }

    fun hint(query: String): String =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") { flow?.hint(query).orEmpty() }.getOrDefault("")

    fun preferred(goal: String): Set<String> =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") { flow?.preferredLabels(goal) ?: emptySet() }.getOrDefault(emptySet())

    fun recordExperience(goal: String, labels: List<String>) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") { flow?.recordExperience(goal, labels) }
    }

    fun count(): Int = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") { flow?.count() ?: 0 }.getOrDefault(0)

    fun clear() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MemoryFlow") { flow?.clear() }
    }
}
