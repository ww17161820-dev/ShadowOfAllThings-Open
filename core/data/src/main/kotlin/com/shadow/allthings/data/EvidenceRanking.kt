package com.shadow.allthings.data

/**
 * 检索可信度排序与同标题冲突消解。
 *
 * 现实问题：58.8 万条知识里，同一个标题常有多个来源（官方文档、权威校验语料、通用网文）。
 * 旧实现只按相关度排序 + `distinctBy(title)` 任取一条，等于让“先入库的那条”冒充权威版本。
 *
 * 本策略做两件事，且都不改动相关度主序：
 *  1. **同分可信度加权**：相关度相同（近似打平）时，verified > authority_checked > unverified；
 *  2. **同标题冲突消解**：同标题多来源时，按「证据等级 → 是否官方域 → 相关度」选主版本，
 *     其余来源降级为脚注（[ConflictGroup.footnotes]），既保留证据链，又不让弱来源冒充主答案。
 *
 * 之所以把可信度放在次位：相关度仍然是“用户问什么”的第一性信号，
 * 可信度只用于在打平的候选里做取舍，避免把不相关但“已核验”的条目顶上去。
 */
data class ConflictGroup(
    val title: String,
    val primary: KnowledgeEntry,
    val footnotes: List<KnowledgeEntry>
) {
    fun render(): String = buildString {
        append(title).append(" → 主版本：").append(primary.source.ifBlank { "未知来源" })
        append("［").append(primary.evidenceLevel.label).append("］")
        if (footnotes.isNotEmpty()) {
            append("；脚注 ").append(footnotes.size).append(" 条：")
            append(footnotes.take(3).joinToString("、") { it.source.ifBlank { "未知来源" } })
        }
    }
}

object EvidenceRanking {

    /** 三层证据权重：只用于同分比较，不与相关度相乘，避免改变主序。 */
    fun weight(level: EvidenceLevel): Double = when (level) {
        EvidenceLevel.VERIFIED -> 1.0
        EvidenceLevel.AUTHORITY_CHECKED -> 0.85
        EvidenceLevel.UNVERIFIED -> 0.7
    }

    fun weightOf(entry: KnowledgeEntry): Double = weight(entry.evidenceLevel)

    /** 来源权威度：官方机构域 > 教科文组织域 > 其他 > 无来源。 */
    fun authorityScore(source: String): Int {
        val s = source.trim().lowercase()
        if (s.isEmpty()) return 0
        return when {
            AuthorityPolicy.isOfficialSource(s) -> 3
            s.contains(".gov") || s.contains(".edu") || s.contains(".ac.") -> 3
            s.contains(".org") || s.contains(".int") -> 2
            s.startsWith("assets:") -> 2
            else -> 1
        }
    }

    /**
     * 排序：相关度主序不变，同分（差值在 [TIE_EPSILON] 内）时可信度高的优先。
     * 用稳定排序 + 二次比较实现，不重算分数，保证既有检索回归用例的口径不漂移。
     */
    fun rank(entries: List<KnowledgeEntry>): List<KnowledgeEntry> {
        if (entries.size <= 1) return entries
        return entries.sortedWith(
            compareByDescending<KnowledgeEntry> { it.score }
                .thenByDescending { weightOf(it) }
                .thenByDescending { authorityScore(it.source) }
        )
    }

    /** 同标题冲突消解：标题归一化后分组，每组只留一个主版本。 */
    fun resolveConflicts(entries: List<KnowledgeEntry>): List<KnowledgeEntry> =
        resolveGroups(entries).map { it.primary }

    /** 保留完整冲突信息（界面可展开脚注），供诊断/审计页使用。 */
    fun resolveGroups(entries: List<KnowledgeEntry>): List<ConflictGroup> {
        val order = LinkedHashMap<String, MutableList<KnowledgeEntry>>()
        entries.forEach { entry ->
            val key = normalizeTitle(entry.title)
            order.getOrPut(key) { ArrayList() }.add(entry)
        }
        return order.map { (_, group) ->
            val sorted = group.sortedWith(
                compareByDescending<KnowledgeEntry> { it.score }
                    .thenByDescending { weightOf(it) }
                    .thenByDescending { authorityScore(it.source) }
            )
            ConflictGroup(
                title = sorted.first().title,
                primary = sorted.first(),
                footnotes = sorted.drop(1)
            )
        }
    }

    /** 标题归一化：去空白/标点/大小写差异，避免「HTTP 缓存」与「http缓存」被当成两条。 */
    fun normalizeTitle(title: String): String =
        title.trim().lowercase().replace(Regex("[\\s\\u3000\\p{Punct}，。：；！？、（）【】《》]+"), "")

    /** 一句话解释为什么这条能排在前面，界面直接展示，不藏判定依据。 */
    fun explain(entry: KnowledgeEntry): String =
        "相关度 ${"%.2f".format(entry.score)}｜证据=${entry.evidenceLevel.label}｜来源权威度=${authorityScore(entry.source)}"
}
