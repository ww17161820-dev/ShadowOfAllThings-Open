package com.shadow.allthings.omni

import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * v5.1 阶段 4：本地确定性能力发现。
 *
 * 把 89 项原生工具、运行期注册条目与外部库（技能 / 职业卡 / 知识 / 工作流）统一成候选列表，
 * 只使用词法切分、同义词扩展、BM25 风格加权与同域/同标签邻居扩展，不依赖任何外部推理服务。
 */
enum class DiscoveryKind(val label: String) {
    TOOL("工具"),
    SKILL("技能"),
    CAREER("职业卡"),
    KNOWLEDGE("知识"),
    WORKFLOW("工作流"),
    CAPABILITY("能力")
}

data class DiscoveryEntry(
    val id: String,
    val kind: DiscoveryKind = DiscoveryKind.CAPABILITY,
    val name: String,
    val summary: String = "",
    val domain: String = "",
    val tags: List<String> = emptyList(),
    val layer: CapabilityLayer = CapabilityLayer.COGNITION,
    val source: CapabilitySource = CapabilitySource.LOCAL,
    val trust: TrustLevel = TrustLevel.LOCAL_TRUSTED,
    val risk: CapabilityRisk = CapabilityRisk.LOW,
    val approval: ApprovalLevel = ApprovalLevel.AUTO,
    val status: CapabilityStatus = CapabilityStatus.READY,
    val capabilityId: String = id,
    val description: String = summary,
    val scoreHint: Double = 0.0
) {
    val requiresApproval: Boolean get() = approval.weight >= ApprovalLevel.CONFIRM.weight
}

data class CapabilityCandidate(
    val entry: DiscoveryEntry,
    val score: Double,
    val reasons: List<String>
) {
    val requiresApproval: Boolean get() = entry.requiresApproval

    fun summary(): String = buildString {
        append(entry.kind.label).append("·").append(entry.name)
        append(" [").append(String.format(Locale.US, "%.2f", score)).append("]")
        append("｜来源=").append(entry.source.label)
        append("｜风险=").append(entry.risk.label)
        append(if (requiresApproval) "｜需审批=" + entry.approval.label else "｜免审批")
    }
}

data class DiscoveryResult(
    val query: String,
    val candidates: List<CapabilityCandidate>,
    val expandedTerms: List<String>,
    val providerHits: Int = 0,
    val elapsedMs: Long = 0L
) {
    val best: CapabilityCandidate? get() = candidates.firstOrNull()

    fun summary(): String =
        if (candidates.isEmpty()) "未发现匹配能力"
        else "发现 ${candidates.size} 项候选，首选 ${candidates.first().summary()}"

    fun render(): String = candidates.joinToString("\n") { c ->
        c.summary() + "｜" + c.reasons.joinToString("；")
    }
}

data class DiscoveryStats(
    val totalEntries: Int,
    val tools: Int,
    val custom: Int,
    val providers: Int,
    val byKind: Map<DiscoveryKind, Int>
) {
    fun summary(): String = buildString {
        append("能力发现索引 ").append(totalEntries).append(" 项")
        append("（工具 ").append(tools).append(" / 注册 ").append(custom).append("）")
        append("｜提供者 ").append(providers).append(" 个")
    }
}

object CapabilityDiscovery {

    private data class DiscoveryProvider(
        val name: String,
        val search: (String, Int) -> List<DiscoveryEntry>
    )

    private data class Scored(
        val entry: DiscoveryEntry,
        val score: Double,
        val reasons: List<String>,
        val neighbor: Boolean
    )

    private const val MAX_TERMS = 24

    private val CJK_RUN = Regex("[\\u4e00-\\u9fff]+")
    private val LATIN = Regex("[a-z0-9][a-z0-9_+.#-]{1,24}")
    private val STOP = setOf(
        "的", "了", "和", "与", "在", "把", "请", "帮我", "一下", "这个", "那个",
        "the", "and", "for", "with", "you", "your", "this", "that", "use", "using"
    )

    /** 口语别名到规范词组的确定性映射，只做本地字符串扩展。 */
    private val SYNONYMS: Map<String, List<String>> = linkedMapOf(
        "截图" to listOf("截屏", "屏幕", "screencap"),
        "截屏" to listOf("截图", "屏幕", "screencap"),
        "识别" to listOf("ocr", "取字", "文字识别", "读屏"),
        "ocr" to listOf("识别", "文字识别", "读屏"),
        "点击" to listOf("点按", "tap", "单击"),
        "点按" to listOf("点击", "tap"),
        "输入" to listOf("键入", "打字", "input"),
        "搜索" to listOf("检索", "查找", "查询", "search"),
        "查找" to listOf("搜索", "检索", "查询"),
        "知识库" to listOf("百科", "知识", "kb"),
        "技能" to listOf("技能卡", "skill", "dex"),
        "职业" to listOf("职业卡", "岗位", "行业", "sop"),
        "工作流" to listOf("自动化", "流程", "workflow"),
        "命令行" to listOf("shell", "终端", "特权", "命令"),
        "终端" to listOf("shell", "命令行", "特权"),
        "shell" to listOf("命令行", "终端", "特权"),
        "消息" to listOf("通知", "发送", "mqtt"),
        "硬件" to listOf("usb", "ble", "蓝牙", "mqtt", "串口", "传感器"),
        "微信" to listOf("wechat", "weixin"),
        "内存" to listOf("memory", "水位", "资源"),
        "网络" to listOf("network", "局域网", "设备"),
        "时间" to listOf("datetime", "当前时间", "时钟"),
        "计算" to listOf("表达式", "求值")
    )

    private val toolEntries: List<DiscoveryEntry> by lazy {
        ToolProtocolCatalog.all.map { d ->
            DiscoveryEntry(
                id = d.id,
                kind = DiscoveryKind.TOOL,
                name = d.name,
                summary = d.description,
                domain = d.domain,
                tags = d.tags,
                layer = d.layer,
                source = d.source,
                trust = d.trust,
                risk = d.risk,
                approval = d.approval,
                status = d.status,
                capabilityId = d.id,
                description = d.description
            )
        }
    }

    private val custom = CopyOnWriteArrayList<DiscoveryEntry>()
    private val providers = CopyOnWriteArrayList<DiscoveryProvider>()

    val tools: List<DiscoveryEntry> get() = toolEntries

    /** 注册额外能力条目（技能/职业卡/知识/工作流均可），同 id 覆盖。 */
    fun registerEntries(entries: List<DiscoveryEntry>) {
        entries.forEach { e ->
            if (e.id.isBlank() || e.name.isBlank()) return@forEach
            custom.removeAll { it.id == e.id }
            custom.add(e)
        }
    }

    fun attachProvider(name: String, search: (String, Int) -> List<DiscoveryEntry>) {
        if (name.isBlank()) return
        providers.removeAll { it.name == name }
        providers.add(DiscoveryProvider(name, search))
    }

    fun detachProviders() {
        providers.clear()
    }

    fun resetForTest() {
        custom.clear()
        providers.clear()
    }

    /** 本地无外部库的快速检索：供生命内核与路由规划在主线程安全调用。 */
    fun searchLocal(
        query: String,
        limit: Int = 6,
        kinds: Set<DiscoveryKind> = emptySet(),
        layers: Set<CapabilityLayer> = emptySet(),
        excludeUnsafe: Boolean = false
    ): DiscoveryResult = search(
        query = query,
        limit = limit,
        kinds = kinds,
        layers = layers,
        excludeUnsafe = excludeUnsafe,
        includeProviders = false
    )

    fun findBestLocal(query: String, limit: Int = 3): CapabilityCandidate? =
        searchLocal(query, limit).best

    fun search(
        query: String,
        limit: Int = 8,
        kinds: Set<DiscoveryKind> = emptySet(),
        layers: Set<CapabilityLayer> = emptySet(),
        excludeUnsafe: Boolean = false,
        includeProviders: Boolean = true
    ): DiscoveryResult {
        val started = System.nanoTime()
        val cap = limit.coerceIn(1, 30)
        val q = query.trim()
        val terms = expandTerms(q)
        val pool = (toolEntries + custom.toList()).filter { pass(it, kinds, layers, excludeUnsafe) }
        val providerEntries = ArrayList<Pair<DiscoveryEntry, String>>()
        var providerHits = 0
        if (q.isNotBlank() && includeProviders) {
            providers.forEach { p ->
                val hits = runCatching { p.search(q, cap * 2) }.getOrDefault(emptyList())
                providerHits += hits.size
                hits.forEach { e ->
                    if (pass(e, kinds, layers, excludeUnsafe)) providerEntries.add(e to p.name)
                }
            }
        }
        val scored = LinkedHashMap<String, Scored>()
        fun add(entry: DiscoveryEntry, bonus: Double, extraReasons: List<String>, neighbor: Boolean = false) {
            val (base, reasons) = scoreEntry(entry, q, terms)
            val score = base + bonus
            if (q.isNotBlank() && score <= 0.0) return
            val rs = LinkedHashSet<String>()
            rs.addAll(extraReasons)
            rs.addAll(reasons)
            val prev = scored[entry.id]
            if (prev == null || score > prev.score) {
                scored[entry.id] = Scored(entry, score, rs.toList(), neighbor)
            }
        }
        if (q.isBlank()) {
            pool.forEach { add(it, 0.0, listOf("空查询浏览")) }
        } else {
            pool.forEach { add(it, 0.0, emptyList()) }
            providerEntries.forEach { (e, name) ->
                val hint = e.scoreHint.coerceIn(0.0, 3.0)
                add(e, 6.0 + hint, listOf("${e.kind.label}库检索命中", "提供者=$name"))
            }
        }
        // 图上邻居扩展：只从得分最高的工具节点出发，沿「同域/同标签」路径扩散一层。
        if (q.isNotBlank()) {
            val anchor = scored.values
                .filter { it.entry.kind == DiscoveryKind.TOOL && it.score > 0.0 && !it.neighbor }
                .sortedWith(
                    compareByDescending<Scored> { it.score }
                        .thenBy { idOrder(it.entry) }
                        .thenBy { it.entry.id }
                )
                .firstOrNull()
            if (anchor != null) {
                var added = 0
                neighborsOfEntry(anchor.entry, pool).forEach { n ->
                    if (added >= 6 || scored.containsKey(n.id)) return@forEach
                    if (!pass(n, kinds, layers, excludeUnsafe)) return@forEach
                    val ns = round2(anchor.score * 0.12)
                    if (ns <= 0.0) return@forEach
                    val (_, baseReasons) = scoreEntry(n, q, terms)
                    val rs = LinkedHashSet<String>()
                    rs.add("图邻居：与「${anchor.entry.name}」同域或同标签")
                    rs.addAll(baseReasons)
                    scored[n.id] = Scored(n, ns, rs.toList(), true)
                    added++
                }
            }
        }
        val candidates = scored.values
            .filter { q.isBlank() || it.score > 0.0 }
            .sortedWith(
                compareByDescending<Scored> { it.score }
                    .thenBy { it.neighbor }
                    .thenBy { it.entry.kind.ordinal }
                    .thenBy { idOrder(it.entry) }
                    .thenBy { it.entry.id }
            )
            .take(cap)
            .map { s ->
                CapabilityCandidate(
                    entry = s.entry,
                    score = round2(s.score),
                    reasons = s.reasons + reasonFields(s.entry)
                )
            }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        return DiscoveryResult(q, candidates, terms, providerHits, elapsed)
    }

    /** 同域/同标签邻居，公开给路由规划与调试使用。 */
    fun neighborsOf(capabilityId: String): List<DiscoveryEntry> {
        val pool = toolEntries + custom.toList()
        val entry = pool.firstOrNull { it.id == capabilityId || it.capabilityId == capabilityId }
            ?: return emptyList()
        return neighborsOfEntry(entry, pool)
    }

    fun stats(): DiscoveryStats {
        val all = toolEntries + custom.toList()
        return DiscoveryStats(
            totalEntries = all.size,
            tools = toolEntries.size,
            custom = custom.size,
            providers = providers.size,
            byKind = all.groupingBy { it.kind }.eachCount()
        )
    }

    fun summary(): String = stats().summary()

    /** 切分拉丁词与中文二元组，作为确定性词法索引。 */
    fun tokens(text: String): List<String> {
        val lower = text.lowercase()
        val out = LinkedHashSet<String>()
        LATIN.findAll(lower).forEach { m ->
            val w = m.value.trim('.', '-', '_')
            if (w.length >= 2 && w !in STOP) out.add(w)
        }
        CJK_RUN.findAll(lower).forEach { m ->
            val run = m.value
            if (run.length == 1) {
                if (run !in STOP) out.add(run)
            } else if (run.length > 1) {
                for (i in 0 until run.length - 1) {
                    val bg = run.substring(i, i + 2)
                    if (bg !in STOP) out.add(bg)
                }
            }
        }
        return out.toList().take(MAX_TERMS)
    }

    /** 查询词 + 同义词扩展，顺序稳定。 */
    fun expandTerms(query: String): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        out.add(q)
        out.addAll(tokens(q))
        val lower = q.lowercase()
        SYNONYMS.forEach { (key, vals) ->
            if (lower.contains(key)) {
                vals.forEach { v ->
                    if (v.isNotBlank()) {
                        out.add(v)
                        out.addAll(tokens(v))
                    }
                }
            }
        }
        return out.toList().take(MAX_TERMS)
    }

    private fun scoreEntry(
        entry: DiscoveryEntry,
        query: String,
        terms: List<String>
    ): Pair<Double, List<String>> {
        val q = query.trim().lowercase()
        if (q.isBlank()) return 1.0 to emptyList()
        val name = entry.name.lowercase()
        val domainTags = (entry.domain + " " + entry.tags.joinToString(" ")).lowercase()
        val desc = (entry.summary + " " + entry.description).lowercase()
        val reasons = LinkedHashSet<String>()
        var score = 0.0
        if (name == q) {
            score += 60.0
            reasons.add("名称完全匹配")
        } else if (name.contains(q)) {
            score += 42.0
            reasons.add("名称命中「$q」")
        } else if (q.length >= 2 && (domainTags.contains(q) || desc.contains(q))) {
            score += 16.0
            reasons.add("标签或描述命中短语")
        }
        val baseTokens = tokens(q)
        val expandedOnly = terms.flatMap { tokens(it) }.distinct().filter { it !in baseTokens }
        var hitBase = 0
        baseTokens.forEach { t ->
            when {
                name.contains(t) -> {
                    score += 11.0
                    hitBase++
                }
                domainTags.contains(t) -> {
                    score += 6.0
                    hitBase++
                }
                desc.contains(t) -> {
                    score += 2.5
                    hitBase++
                }
            }
        }
        if (hitBase > 0) reasons.add("词法命中 $hitBase 个查询词")
        var hitSyn = 0
        expandedOnly.forEach { t ->
            when {
                name.contains(t) -> {
                    score += 5.0
                    hitSyn++
                }
                domainTags.contains(t) -> {
                    score += 2.5
                    hitSyn++
                }
                desc.contains(t) -> {
                    score += 1.0
                    hitSyn++
                }
            }
        }
        if (hitSyn > 0) reasons.add("同义词或扩展命中 $hitSyn 项")
        // 短名称/短描述更聚焦，做轻量长度归一，避免长说明靠堆词刷分。
        val length = name.length + domainTags.length + desc.length
        val lenFactor = 1.0 - (length.coerceAtMost(480) / 2400.0)
        score *= (0.85 + 0.3 * lenFactor)
        return round2(score) to reasons.toList()
    }

    private fun neighborsOfEntry(entry: DiscoveryEntry, pool: List<DiscoveryEntry>): List<DiscoveryEntry> {
        val entryTags = (listOf(entry.domain) + entry.tags).filter { it.isNotBlank() }.toSet()
        if (entryTags.isEmpty()) return emptyList()
        return pool.asSequence()
            .filter { it.id != entry.id && it.kind == entry.kind }
            .map { other ->
                val otherTags = (listOf(other.domain) + other.tags).filter { it.isNotBlank() }.toSet()
                other to entryTags.count { it in otherTags }
            }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<DiscoveryEntry, Int>> { it.second }
                    .thenBy { idOrder(it.first) }
                    .thenBy { it.first.id }
            )
            .map { it.first }
            .take(8)
            .toList()
    }

    private fun pass(
        entry: DiscoveryEntry,
        kinds: Set<DiscoveryKind>,
        layers: Set<CapabilityLayer>,
        excludeUnsafe: Boolean
    ): Boolean {
        if (kinds.isNotEmpty() && entry.kind !in kinds) return false
        if (layers.isNotEmpty() && entry.layer !in layers) return false
        if (excludeUnsafe) {
            if (entry.status == CapabilityStatus.BOUNDARY_EXCLUDED) return false
            if (entry.status == CapabilityStatus.UNKNOWN) return false
            if (entry.risk == CapabilityRisk.CRITICAL) return false
            if (entry.approval == ApprovalLevel.BLOCK) return false
        }
        return true
    }

    private fun reasonFields(entry: DiscoveryEntry): List<String> = buildList {
        add("类型=${entry.kind.label}")
        add("来源=${entry.source.label}")
        add("信任=${entry.trust.label}")
        add("风险=${entry.risk.label}")
        add(if (entry.requiresApproval) "需审批=${entry.approval.label}" else "免审批")
        if (entry.status != CapabilityStatus.READY) add("状态=${entry.status.label}")
    }

    private fun idOrder(entry: DiscoveryEntry): Long =
        entry.id.substringAfterLast(':').toLongOrNull() ?: Long.MAX_VALUE

    private fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0
}
