package com.shadow.allthings.graph

import com.shadow.allthings.data.CareerCard
import com.shadow.allthings.data.DexEntry
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.lab.FirstLevelDiscipline

/** 五层知识资产：学科 / 职业卡 / 技能 / 七大知识库 / 对话百科。 */
enum class CausalLayer(val label: String) {
    DISCIPLINE("学科"),
    CAREER("职业卡"),
    SKILL("技能"),
    KNOWLEDGE("知识库"),
    ENCYCLOPEDIA("对话百科")
}

data class CausalRecord(
    val layer: CausalLayer,
    val title: String,
    val tags: List<String>,
    val content: String,
    val source: String = ""
)

data class CausalNode(
    val id: String,
    val label: String,
    val layer: CausalLayer,
    val summary: String = "",
    val hits: Int = 0
)

data class CausalEdge(
    val from: String,
    val to: String,
    val layer: CausalLayer,
    val weight: Double,
    val relation: String,
    val source: String = ""
)

data class CausalIndexStats(
    val layerCounts: Map<CausalLayer, Int>,
    val nodeCount: Int,
    val edgeCount: Int,
    val compiledRecords: Int
) {
    fun render(): String =
        "分层因果索引：" + CausalLayer.entries.joinToString(" / ") { l ->
            "${l.label} ${layerCounts[l] ?: 0}"
        } + "｜节点 $nodeCount 条，因果边 $edgeCount 条，已编译记录 $compiledRecords 条"
}

data class CausalSubgraph(
    val query: String,
    val nodes: List<CausalNode>,
    val edges: List<CausalEdge>,
    val paths: List<List<String>>,
    val summary: String
) {
    val isEmpty: Boolean get() = nodes.isEmpty()

    /** 供议会/推理链直接引用的可读子图。 */
    fun render(): String = buildString {
        append("【分层因果子图】").append(query.take(60)).append('\n')
        append(summary).append('\n')
        nodes.take(8).forEach { n ->
            append("· [").append(n.layer.label).append("] ").append(n.label)
            if (n.summary.isNotBlank()) append("：").append(n.summary.take(80))
            append('\n')
        }
        edges.take(10).forEach { e ->
            append("  ").append(e.from).append(" --").append(e.relation).append("(")
                .append(String.format("%.2f", e.weight)).append(")--> ").append(e.to).append('\n')
        }
        paths.filter { it.size >= 2 }.take(3).forEach { p ->
            append("  多跳路径：").append(p.joinToString(" → ")).append('\n')
        }
    }.trim()
}

/**
 * 全库分层因果索引（v5.0.0 P2）：
 *  - 把 588k 知识、42 万对话百科、9,581 技能、14,640 职业卡、118 学科按需编译为「标题 / 关键词 / 因果三元组」；
 *  - 全量不常驻内存：启动只编译 118 学科，其余层按查询懒加载并限量编译；
 *  - 查询时只取相关节点的 2 跳子图，供博士议会与多跳推理引用，不编造不存在的因果。
 */
class CausalKnowledgeGraph(private val maxNodes: Int = 40_000, private val maxEdges: Int = 80_000) {

    private val lock = Any()
    private val nodeMap = LinkedHashMap<String, CausalNode>()
    private val edgeList = ArrayList<CausalEdge>()
    private val edgeKeys = HashSet<String>()
    private val layerCounts = LinkedHashMap<CausalLayer, Int>()
    private val termIndex = HashMap<String, MutableSet<String>>()
    private var compiledRecords = 0

    data class RawTriple(val from: String, val to: String, val relation: String, val weight: Double)

    private val becausePattern = Regex("因为(.{2,22}?)(?:所以|因此|因而)(.{2,26})")
    private val causePattern = Regex("(.{2,22}?)(?:导致|引起|造成|使得|促使)(.{2,26})")
    private val arrowPattern = Regex("(.{2,22}?)(?:->|→|=>)(.{2,26})")
    private val ifThenPattern = Regex("如果(.{2,22}?)(?:那么|就|则|会)(.{2,26})")

    @Synchronized
    fun compile(records: Sequence<CausalRecord>): Int {
        var added = 0
        records.forEach { rec -> added += compileOne(rec) }
        return added
    }

    @Synchronized
    fun compile(records: List<CausalRecord>): Int = compile(records.asSequence())

    private fun compileOne(rec: CausalRecord): Int {
        val title = rec.title.trim().take(80)
        if (title.isEmpty()) return 0
        layerCounts[rec.layer] = (layerCounts[rec.layer] ?: 0) + 1
        compiledRecords++
        val titleId = addNode(CausalNode(id = idOf(rec.layer, title), label = title, layer = rec.layer, summary = rec.content.replace('\n', ' ').take(120)))
        // 标题与关键词/标签建立弱关联，查询命中任一关键词即可拉起该节点
        var added = 0
        rec.tags.map { it.trim() }.filter { it.length in 2..24 }.distinct().take(4).forEach { tag ->
            val tagId = idOf(rec.layer, tag)
            addNode(CausalNode(id = tagId, label = tag, layer = rec.layer))
            if (addEdge(tagId, titleId, rec.layer, 0.55, "关联", rec.source)) added++
        }
        // 从正文抽取确定性因果三元组（只认显式因果连接词，不猜）
        val text = rec.content.replace(Regex("\\s+"), " ").take(1800)
        extractTriples(text).take(6).forEach { t ->
            val fromId = addNode(CausalNode(id = idOf(rec.layer, t.from), label = t.from, layer = rec.layer, summary = title))
            val toId = addNode(CausalNode(id = idOf(rec.layer, t.to), label = t.to, layer = rec.layer, summary = title))
            if (addEdge(fromId, toId, rec.layer, t.weight, t.relation, rec.source.ifBlank { title })) added++
            // 同时把因果双方挂到来源标题上，保证子图能回溯到知识条目
            if (addEdge(titleId, fromId, rec.layer, 0.35, "出处", rec.source)) added++
        }
        return added
    }

    private fun idOf(layer: CausalLayer, label: String): String =
        "${layer.name.lowercase()}:${label.lowercase().replace(Regex("\\s+"), " ").take(60)}"

    private fun addNode(node: CausalNode): String {
        val existing = nodeMap[node.id]
        if (existing != null) {
            val merged = existing.copy(
                summary = existing.summary.ifBlank { node.summary },
                hits = existing.hits + 1
            )
            nodeMap[node.id] = merged
        } else {
            if (nodeMap.size >= maxNodes) return node.id
            nodeMap[node.id] = node
        }
        indexTerms(node.id, node.label)
        return node.id
    }

    private fun indexTerms(nodeId: String, label: String) {
        val norm = label.lowercase().trim()
        if (norm.isEmpty()) return
        termIndex.getOrPut(norm) { LinkedHashSet() }.add(nodeId)
        // 中文 2-gram 索引，便于「量子纠缠」命中「量子通信」这类近邻
        val compact = norm.replace(Regex("[\\s\\u3000]+"), "")
        if (compact.length > 2 && compact.length <= 24) {
            for (i in 0 until compact.length - 1) {
                termIndex.getOrPut(compact.substring(i, i + 2)) { LinkedHashSet() }.add(nodeId)
            }
        }
    }

    private fun addEdge(from: String, to: String, layer: CausalLayer, weight: Double, relation: String, source: String): Boolean {
        if (from == to) return false
        if (edgeList.size >= maxEdges) return false
        val key = "$from|$relation|$to"
        if (!edgeKeys.add(key)) return false
        edgeList.add(CausalEdge(from, to, layer, weight.coerceIn(0.0, 1.0), relation, source))
        return true
    }

    fun extractTriples(text: String): List<RawTriple> {
        val out = ArrayList<RawTriple>()
        fun add(m: MatchResult, relation: String, weight: Double) {
            val from = m.groupValues[1].trim().trim('，', ',', '。', '.', '的', '：', ':')
            val to = m.groupValues[2].trim().trim('，', ',', '。', '.', '：', ':')
            if (from.length in 2..24 && to.length in 2..28 && from != to) {
                out.add(RawTriple(from, to, relation, weight))
            }
        }
        // 按句/分句切分后再匹配，避免贪婪分组把下一句吞进宾语
        val segments = text.split(Regex("[。；;！!？?\\n]+")).map { it.trim() }.filter { it.length >= 5 }.take(24)
        for (segment in segments) {
            if (out.size >= 12) break
            becausePattern.findAll(segment).take(2).forEach { add(it, "因果", 0.9) }
            causePattern.findAll(segment).take(2).forEach { add(it, "导致", 0.85) }
            arrowPattern.findAll(segment).take(2).forEach { add(it, "推演", 0.8) }
            ifThenPattern.findAll(segment).take(2).forEach { add(it, "条件", 0.75) }
        }
        return out.distinctBy { it.from + "|" + it.to }
    }

    /** 查询相关子图：命中节点 2 跳扩展，最多 maxNodes 个节点 / maxEdges 条边。 */
    fun subgraph(query: String, maxNodes: Int = 12, maxEdges: Int = 18): CausalSubgraph {
        val q = query.trim()
        if (q.isEmpty()) return CausalSubgraph(q, emptyList(), emptyList(), emptyList(), "空查询")
        val (nodesSnapshot, edgesSnapshot) = synchronized(lock) {
            nodeMap.values.toList() to edgeList.toList()
        }
        if (nodesSnapshot.isEmpty()) {
            return CausalSubgraph(q, emptyList(), emptyList(), emptyList(), "因果索引尚未编译")
        }
        val scores = HashMap<String, Double>()
        val qLower = q.lowercase()
        val qCompact = qLower.replace(Regex("[\\s\\u3000]+"), "")
        val tokens = LinkedHashSet<String>()
        qLower.split(Regex("[\\s，。！？、；：,.!?;:]+")).filter { it.length >= 2 }.take(8).forEach { tokens.add(it) }
        if (qCompact.length in 2..48) {
            for (i in 0 until qCompact.length - 1) tokens.add(qCompact.substring(i, i + 2))
        }
        // 1) 直接命中：标签包含查询词或查询包含标签
        for (n in nodesSnapshot) {
            val label = n.label.lowercase()
            var s = 0.0
            if (qLower.contains(label) && label.length >= 2) s += 2.0 + label.length * 0.1
            if (label.contains(qLower) && qLower.length >= 2) s += 1.4
            for (t in tokens) {
                if (t.length >= 2 && label.contains(t)) s += 0.45
            }
            if (s > 0) scores[n.id] = s
        }
        // 2) 2-gram 倒排补充
        val candidates = LinkedHashSet<String>()
        tokens.forEach { t ->
            termIndex[t]?.take(6)?.forEach { candidates.add(it) }
        }
        candidates.forEach { id ->
            val n = nodeMap[id] ?: return@forEach
            val sim = com.shadow.allthings.core.SemanticRouter.ngramSimilarity(q, n.label)
            if (sim > 0.25) scores[id] = (scores[id] ?: 0.0) + sim
        }
        if (scores.isEmpty()) {
            return CausalSubgraph(q, emptyList(), emptyList(), emptyList(), "未命中相关因果节点（索引节点 ${nodesSnapshot.size}）")
        }
        val seeds = scores.entries.sortedByDescending { it.value }.take(5).map { it.key }
        // 3) 双向 BFS 扩展 2 跳
        val selected = LinkedHashSet<String>()
        val selectedEdges = LinkedHashSet<CausalEdge>()
        var frontier = seeds
        selected.addAll(seeds)
        repeat(2) {
            val next = ArrayList<String>()
            for (id in frontier) {
                for (e in edgesSnapshot) {
                    if (e.from == id || e.to == id) {
                        val other = if (e.from == id) e.to else e.from
                        if (selectedEdges.size < maxEdges) selectedEdges.add(e)
                        if (other !in selected && selected.size < maxNodes) {
                            selected.add(other)
                            next.add(other)
                        }
                    }
                    if (selectedEdges.size >= maxEdges) break
                }
                if (selected.size >= maxNodes) break
            }
            frontier = next
            if (frontier.isEmpty()) return@repeat
        }
        val nodeById = nodesSnapshot.associateBy { it.id }
        val nodes = selected.mapNotNull { nodeById[it] }
            .sortedByDescending { scores[it.id] ?: 0.0 }
        val paths = multiHop(q, maxHops = 3, maxPaths = 3, snapshot = nodesSnapshot to edgesSnapshot)
        val summary = "命中 ${nodes.size} 个节点 / ${selectedEdges.size} 条边（种子 ${seeds.size} 个，2 跳扩展）"
        return CausalSubgraph(q, nodes, selectedEdges.toList(), paths, summary)
    }

    /** 从查询命中的种子出发，列出最多 maxHops 跳的有向因果路径。 */
    fun multiHop(
        query: String,
        maxHops: Int = 3,
        maxPaths: Int = 5,
        snapshot: Pair<List<CausalNode>, List<CausalEdge>>? = null
    ): List<List<String>> {
        val (nodesSnapshot, edgesSnapshot) = snapshot ?: synchronized(lock) {
            nodeMap.values.toList() to edgeList.toList()
        }
        val qLower = query.lowercase()
        val seeds = nodesSnapshot.filter { n ->
            val l = n.label.lowercase()
            l.length >= 2 && (qLower.contains(l) || l.contains(qLower))
        }.sortedByDescending { it.label.length }.take(4)
        if (seeds.isEmpty()) return emptyList()
        val paths = ArrayList<List<String>>()
        val nodeById = nodesSnapshot.associateBy { it.id }
        fun dfs(cur: String, path: List<String>, visited: Set<String>, hops: Int) {
            if (paths.size >= maxPaths) return
            if (hops > 0 && path.size >= 2) paths.add(path.map { nodeById[it]?.label ?: it })
            if (hops >= maxHops) return
            edgesSnapshot.filter { it.from == cur && it.relation != "出处" && it.relation != "关联" }
                .sortedByDescending { it.weight }
                .forEach { e ->
                    if (e.to !in visited) {
                        dfs(e.to, path + e.to, visited + e.to, hops + 1)
                    }
                }
        }
        seeds.forEach { seed ->
            if (paths.size < maxPaths) dfs(seed.id, listOf(seed.id), setOf(seed.id), 0)
        }
        return paths.distinct()
    }

    fun stats(): CausalIndexStats = synchronized(lock) {
        CausalIndexStats(
            layerCounts = CausalLayer.entries.associateWith { layerCounts[it] ?: 0 },
            nodeCount = nodeMap.size,
            edgeCount = edgeList.size,
            compiledRecords = compiledRecords
        )
    }

    fun nodeCount(): Int = synchronized(lock) { nodeMap.size }

    fun clearForTest() = synchronized(lock) {
        nodeMap.clear(); edgeList.clear(); edgeKeys.clear(); layerCounts.clear(); termIndex.clear(); compiledRecords = 0
    }
}

/** 把仓库已有五层资产转成因果记录（纯转换，不额外存储副本）。 */
object CausalGraphCompiler {

    fun fromDisciplines(items: List<FirstLevelDiscipline>): List<CausalRecord> = items.map { d ->
        val formulas = d.formulas.take(3).joinToString("；") { "${it.name}${if (it.expr.isNotBlank()) "(${it.expr})" else ""}" }
        CausalRecord(
            layer = CausalLayer.DISCIPLINE,
            title = d.name,
            tags = listOf(d.category) + d.keywords.take(6),
            content = listOf(d.definition, d.axioms.take(2).joinToString("；"), formulas).filter { it.isNotBlank() }.joinToString("。"),
            source = "assets:disciplines/${d.code}"
        )
    }

    fun fromCareers(items: List<CareerCard>): List<CausalRecord> = items.map { c ->
        CausalRecord(
            layer = CausalLayer.CAREER,
            title = c.name,
            tags = listOf(c.industry, c.position).filter { it.isNotBlank() } + c.keywords.take(4),
            content = listOf(c.goal, c.sop).filter { it.isNotBlank() }.joinToString("。"),
            source = "career:${c.name}"
        )
    }

    fun fromSkills(items: List<DexEntry>): List<CausalRecord> = items.filterNot { it.blocked }.map { e ->
        CausalRecord(
            layer = CausalLayer.SKILL,
            title = e.name,
            tags = listOf(e.cat).filter { it.isNotBlank() } + e.hits.take(4),
            content = (e.desc + "。" + e.body.take(1200)).trim(),
            source = "skill:${e.src}"
        )
    }

    fun fromKnowledge(items: List<KnowledgeEntry>, encyclopedia: Boolean = false): List<CausalRecord> = items.map { e ->
        CausalRecord(
            layer = if (encyclopedia) CausalLayer.ENCYCLOPEDIA else CausalLayer.KNOWLEDGE,
            title = e.title,
            tags = (e.tags + e.subTags).take(6),
            content = e.content.take(2000),
            source = e.source.ifBlank { "kb" }
        )
    }
}
