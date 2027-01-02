package com.shadow.allthings.world.owm

import android.content.Context
import com.shadow.allthings.automation.ScreenSnapshot
import java.io.File

/**
 * 世界大脑门面（OWM：操作世界模型）：把「原语词典 + 状态表 + 置信校准 + 探索 + 反思」合成一个可挂载服务。
 *
 *  · 只做状态级推断：`(状态哈希, 原语签名, 动作) → 下一状态哈希`，不做像素级生成；
 *  · L1 在线学习：[observe] 每次真实动作回写状态表、校准置信度、记下成功/失败教训；
 *  · L2 结构更新：[updateLexicon] 热换词典（校验失败拒绝、旧版留 .bak 可回滚）；
 *  · L3 类生命行为：[act] 自己决定「利用还是探索」、[plan] 目标路径、[forget] 遗忘曲线、
 *    [reflection] 失败两次即避开、成功即撤销；
 *  · 没有把握时返回 `abstained=true`（承认不知道），不硬猜。
 */
class OwmWorldBrain(
    val lexicon: UiPrimitiveLexicon,
    val table: OwmStateTable,
    val confidence: OwmConfidence,
    val explorer: OwmExplorer = OwmExplorer(lexicon),
    val reflection: OwmReflectionStore = OwmReflectionStore(),
    /** 在线学到多少条就自动落盘一次（掉电/被杀也不丢"做对过的"经验）。 */
    private val autoSaveEvery: Int = 12,
    /** 原型记忆（跨界面抽象出的类级规则，对照 Soar chunking / ACT-R 产生式编译）。 */
    val prototypes: OwmPrototypeStore = OwmPrototypeStore()
) {

    private var pendingSaves: Int = 0

    init {
        syncKnowledge()
    }

    /** 知识（词典）换了版本 → 旧的实践结论退回"不知道"，等待按新知识重新验证。 */
    private fun syncKnowledge() {
        val cur = lexicon.sha()
        if (table.lexSha.isBlank()) {
            table.lexSha = cur
        } else if (table.lexSha != cur) {
            table.invalidateAllOnKnowledgeChange()
            table.lexSha = cur
            // 知识换版 → 界面类定义也变了，跨界面抽象出来的原型一并退回待重验
            prototypes.invalidateAll()
        }
    }

    /** 把一屏抽象成原语签名。 */
    fun signatureOf(snapshot: ScreenSnapshot): PrimitiveSignature = lexicon.classify(snapshot.elements)

    /**
     * 界面类：只看"这屏有哪些原语"（去重排序），不看具体文字、坐标和指纹。
     * 两个不同的设置页/列表页因此归为同一类，原型规则才能在没见过的界面上先出手。
     */
    fun screenClass(snapshot: ScreenSnapshot): String {
        val sig = lexicon.classify(snapshot.elements)
        if (sig.primitives.isEmpty()) return ""
        return sig.primitives.distinct().sorted().joinToString("+")
    }

    /** L1：观察一次真实动作（从 from 状态、执行 action、到达 to 状态），回写状态表并更新校准与教训。 */
    @Synchronized
    fun observe(
        from: ScreenSnapshot,
        action: String,
        to: ScreenSnapshot,
        ok: Boolean,
        now: Long = System.currentTimeMillis(),
        note: String = ""
    ): OwmPrediction? {
        if (from.packageName.isBlank() || to.packageName.isBlank() || action.isBlank()) return null
        val sig = lexicon.classify(from.elements)
        val prev = table.edge(from.packageName, from.fingerprint, sig.hash, action)
        val raw = confidence.score(prev?.success ?: 0, prev?.failure ?: 0)
        table.record(from.packageName, from.fingerprint, sig.hash, action, to.fingerprint, ok, now)
        confidence.observe(raw, ok)
        // 类级抽象：把这次「这类界面 + 动作 → 结果类」累计进原型记忆（跨界面都能用）
        val fromCls = if (sig.primitives.isEmpty()) "" else sig.primitives.distinct().sorted().joinToString("+")
        val toCls = screenClass(to)
        if (fromCls.isNotEmpty() && toCls.isNotEmpty()) {
            prototypes.observe(from.packageName, fromCls, action, toCls, from.fingerprint, ok, now)
        }
        // 应用自己的经验攒够一小批就自动落盘，进程被杀也不用重学
        pendingSaves++
        if (autoSaveEvery > 0 && pendingSaves >= autoSaveEvery) {
            pendingSaves = 0
            save()
        }
        if (ok) {
            reflection.forgive(from.packageName, sig.hash, action)
        } else {
            reflection.reflect(from.packageName, sig.hash, action, note, now)
        }
        return predict(from, action, now)
    }

    /** 预测下一步：不给 action 时在全部候选动作里挑最稳的一个。 */
    @Synchronized
    fun predict(
        snapshot: ScreenSnapshot,
        action: String? = null,
        now: Long = System.currentTimeMillis()
    ): OwmPrediction {
        val sig = lexicon.classify(snapshot.elements)
        val exact = table.predict(snapshot.packageName, snapshot.fingerprint, sig.hash, action, confidence, now)
        // 精确状态表没把握时，看原型记忆里"这类界面"有没有固化下来的做法（Soar chunking 式类级经验）
        val fallback = if (exact.abstained && sig.primitives.isNotEmpty()) {
            prototypes.predict(
                snapshot.packageName,
                sig.primitives.distinct().sorted().joinToString("+"),
                action, confidence, now
            )
        } else null
        val chosen = if (fallback != null) {
            exact.copy(
                action = fallback.action,
                target = fallback.target,
                confidence = fallback.confidence,
                abstained = false,
                reason = fallback.reason,
                samples = fallback.samples,
                alternatives = fallback.alternatives,
                generalized = true,
                toClass = fallback.toClass
            )
        } else exact
        return chosen.copy(composite = lexicon.matchComposites(sig).firstOrNull()?.id)
    }

    /** L3：自己决定下一步——先用经验（exploit），没经验就主动探索（explore），都不行就交还用户。 */
    @Synchronized
    fun act(
        snapshot: ScreenSnapshot,
        action: String? = null,
        now: Long = System.currentTimeMillis()
    ): ExploreDecision {
        val sig = lexicon.classify(snapshot.elements)
        val avoided = reflection.avoided(snapshot.packageName, sig.hash)
        val decision = explorer.choose(snapshot, table, confidence, action, avoided.keys, now)
        if (decision.action != null && decision.action in avoided) {
            return ExploreDecision(
                null, "abstain", 0.0,
                "动作 ${decision.action} 已被反思否决，交还用户"
            )
        }
        if (decision.action == null && avoided.isNotEmpty()) {
            val cands = explorer.candidates(snapshot)
            if (cands.isNotEmpty() && cands.all { it in avoided }) {
                return ExploreDecision(
                    null, "abstain", 0.0,
                    "候选动作都被反思否决（${cands.first()}），交还用户"
                )
            }
        }
        return decision
    }

    /** L3：目标规划——在已知状态表里找一条到目标状态的已知动作序列，没有就返回 null。 */
    @Synchronized
    fun plan(snapshot: ScreenSnapshot, targetFingerprint: String, maxHops: Int = 8): List<String>? =
        table.plan(snapshot.packageName, snapshot.fingerprint, targetFingerprint, maxHops)?.map { it.action }

    /** L3：按遗忘曲线清理（常用的留、偶发的忘），同时过期旧反思。 */
    @Synchronized
    fun forget(now: Long = System.currentTimeMillis(), floor: Double = 0.05): Int {
        val n = table.forget(now, floor)
        reflection.prune(now)
        prototypes.gc(now)
        return n
    }

    /** L2/L3：整份替换词典（校验通过才生效，旧版留 .bak；失败返回 false 且不改现状）。 */
    @Synchronized
    fun updateLexicon(json: String): Boolean {
        val ok = lexicon.update(json)
        if (ok) syncKnowledge()
        return ok
    }

    @Synchronized
    fun rollbackLexicon(): Boolean {
        val ok = lexicon.rollback()
        if (ok) syncKnowledge()
        return ok
    }

    @Synchronized
    fun resetLexicon(): Boolean {
        val ok = lexicon.reset()
        if (ok) syncKnowledge()
        return ok
    }

    /** 合并导入状态表（外部同步/恢复用），返回合并条数。 */
    @Synchronized
    fun mergeStateTable(json: String): Int = table.mergeJson(json)

    @Synchronized
    fun reload(): Boolean {
        val a = lexicon.reload()
        val b = table.load()
        val c = confidence.load()
        val d = reflection.load()
        val e = prototypes.load()
        syncKnowledge()
        return a || b || c || d || e
    }

    @Synchronized
    fun save() {
        pendingSaves = 0
        table.save()
        confidence.save()
        reflection.save()
        prototypes.save()
    }

    /** 一句话说清这个应用自己的大脑现在知道多少（生命舱/诊断展示，不造假数据）。 */
    @Synchronized
    fun summaryText(): String {
        val s = table.stats()
        val ps = prototypes.stats()
        return "世界大脑：已知 ${s["known"] ?: 0} 条 · 巩固 ${s["consolidated"] ?: 0} 条 · 待重验 ${s["stale"] ?: 0} 条" +
            " · 未知 ${s["unknown"] ?: 0} 条 · 原型规则 ${ps["ready"] ?: 0} 条" +
            " · 校准样本 ${confidence.samples()} · 反思 ${reflection.size()} 条 · 词典 v${lexicon.version}"
    }

    /** 最近学会的界面经验，一条一句（应用 · 动作 → 成功/失败次数）。 */
    @Synchronized
    fun recentKnown(limit: Int = 4): List<String> =
        table.recentKnown(limit).map { e ->
            "${e.pkg.substringAfterLast('.').ifBlank { e.pkg }} · ${e.action} → 成功 ${e.success} 次（失败 ${e.failure}）"
        }

    @Synchronized
    fun load() {
        table.load()
        confidence.load()
        reflection.load()
        prototypes.load()
        syncKnowledge()
    }

    @Synchronized
    fun stats(): Map<String, Any> = mapOf(
        "lexiconVersion" to lexicon.version,
        "lexiconSource" to lexicon.source,
        "primitives" to lexicon.list().size,
        "composites" to lexicon.composites().size,
        "entries" to table.size(),
        "states" to table.states(),
        "knownEdges" to (table.stats()["known"] ?: 0),
        "unknownEdges" to (table.stats()["unknown"] ?: 0),
        "staleEdges" to (table.stats()["stale"] ?: 0),
        "consolidatedEdges" to (table.stats()["consolidated"] ?: 0),
        "prototypeRules" to prototypes.size(),
        "prototypeReady" to (prototypes.stats()["ready"] ?: 0),
        "calibrationSamples" to confidence.samples(),
        "threshold" to confidence.threshold,
        "reflections" to reflection.size()
    )

    companion object {
        fun fromContext(ctx: Context): OwmWorldBrain {
            val dir = File(ctx.filesDir, "owm")
            val brain = OwmWorldBrain(
                UiPrimitiveLexicon(File(dir, "lexicon.json")),
                OwmStateTable(File(dir, "state_table.json")),
                OwmConfidence(File(dir, "confidence.json")),
                reflection = OwmReflectionStore(File(dir, "reflections.json")),
                prototypes = OwmPrototypeStore(File(dir, "prototypes.json"))
            )
            brain.load()
            return brain
        }
    }
}
