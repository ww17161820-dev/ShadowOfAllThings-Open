package com.shadow.allthings.training

import com.shadow.allthings.diagnostics.TraceLog

/** 示范样本：用户亲口给出的「这样问 → 应这样答」。 */
data class Demonstration(
    val input: String,
    val expected: String,
    val tags: List<String> = emptyList(),
    val at: Long = System.currentTimeMillis()
)

/** A/B 偏好：同一问题下用户更喜欢哪个回答。 */
data class PreferenceChoice(
    val prompt: String,
    val optionA: String,
    val optionB: String,
    val winner: Char,
    val at: Long = System.currentTimeMillis()
) {
    val chosen: String get() = if (winner.uppercaseChar() == 'A') optionA else optionB
    val rejected: String get() = if (winner.uppercaseChar() == 'A') optionB else optionA
}

/** 课程条目：按难度渐进注入的规则。 */
data class CurriculumItem(
    val id: String,
    val topic: String,
    val difficulty: Int,
    val prompt: String,
    val expected: String
)

data class EvalCase(val prompt: String, val expected: String)

data class EvalGateResult(
    val passed: Boolean,
    val score: Double,
    val passedCount: Int,
    val total: Int,
    val details: List<String>,
    val at: Long = System.currentTimeMillis()
) {
    fun render(): String =
        "评测门：${if (passed) "通过" else "未通过"}｜$passedCount/$total（${(score * 100).toInt()}%）" +
            if (details.isEmpty()) "" else "｜" + details.take(3).joinToString("；")
}

/** 无权重训练：全部是显式规则、短语偏好与版本快照，没有任何神经网络权重。 */
data class TrainingRule(
    val id: String,
    val pattern: String,
    val response: String,
    val source: String,
    val weight: Double = 1.0,
    val at: Long = System.currentTimeMillis()
)

data class TrainingPolicy(
    val version: Int = 0,
    val rules: List<TrainingRule> = emptyList(),
    val preferences: List<PreferenceChoice> = emptyList(),
    val positivePhrases: Map<String, Double> = emptyMap(),
    val negativePhrases: Map<String, Double> = emptyMap()
) {
    fun summary(): String =
        "训练版本 v$version：规则 ${rules.size} 条｜偏好 ${preferences.size} 对｜正向短语 ${positivePhrases.size} 个｜负向短语 ${negativePhrases.size} 个"
}

data class TrainingVersion(
    val version: Int,
    val policy: TrainingPolicy,
    val gate: EvalGateResult,
    val note: String,
    val createdAt: Long
)

data class TrainingLoopResult(
    val committed: Boolean,
    val version: TrainingVersion,
    val gate: EvalGateResult,
    val rolledBack: Boolean,
    val summary: String
)

/**
 * v5.0.0 P4 · 无权重训练闭环：
 * 示范（Demo）→ A/B 偏好（DPO 思想的纯规则版）→ 课程（难度递进）→ 评测门 → 版本快照/回滚。
 *
 * 不训练任何神经网络、不保存模型权重；学习结果全部是可读规则、短语偏好和可回滚版本，
 * 评测不达门阈值时不晋升并明确回滚，绝不假装已学会。
 */
class WeightlessTrainingLoop(
    evalCases: List<EvalCase> = emptyList(),
    private val gateThreshold: Double = 0.7,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val explicitEval = ArrayList(evalCases)
    private val demonstrations = ArrayList<Demonstration>()
    private val preferences = ArrayList<PreferenceChoice>()
    private val curricula = ArrayList<CurriculumItem>()
    private val positive = LinkedHashMap<String, Double>()
    private val negative = LinkedHashMap<String, Double>()
    private val ruleSeq = java.util.concurrent.atomic.AtomicInteger(0)
    private val history = ArrayList<TrainingVersion>()
    private var current = TrainingPolicy(version = 0)
    private var lastGate = EvalGateResult(true, 1.0, 0, 0, listOf("尚未提交训练版本"))
    private var lastNote = "初始版本"

    fun policy(): TrainingPolicy = synchronized(lock) { current }

    fun lastGate(): EvalGateResult = synchronized(lock) { lastGate }

    fun versions(): List<TrainingVersion> = synchronized(lock) { history.toList() + versionOf(current) }

    fun demonstrations(): List<Demonstration> = synchronized(lock) { demonstrations.toList() }

    fun preferences(): List<PreferenceChoice> = synchronized(lock) { preferences.toList() }

    fun curriculum(): List<CurriculumItem> = synchronized(lock) { curricula.toList() }

    fun addDemonstration(input: String, expected: String, tags: List<String> = emptyList()): TrainingRule? {
        val i = input.trim(); val e = expected.trim()
        if (i.isEmpty() || e.isEmpty()) return null
        synchronized(lock) {
            demonstrations.add(Demonstration(i, e, tags, clock()))
            return addRuleLocked(i, e, "demo", 1.0)
        }
    }

    fun addPreference(prompt: String, optionA: String, optionB: String, winner: Char): PreferenceChoice? {
        val p = prompt.trim(); val a = optionA.trim(); val b = optionB.trim()
        val w = winner.uppercaseChar()
        if (p.isEmpty() || a.isEmpty() || b.isEmpty() || (w != 'A' && w != 'B')) return null
        val choice = PreferenceChoice(p, a, b, w, clock())
        synchronized(lock) {
            preferences.add(choice)
            phraseKeys(choice.chosen).forEach { k ->
                positive[k] = (positive[k] ?: 0.0) + 0.5
            }
            phraseKeys(choice.rejected).forEach { k ->
                negative[k] = (negative[k] ?: 0.0) - 0.5
            }
            TraceLog.add("training", "A/B 偏好：${p.take(30)} → 优选 ${w}")
            return choice
        }
    }

    fun addCurriculum(item: CurriculumItem): TrainingRule? {
        if (item.prompt.isBlank() || item.expected.isBlank()) return null
        synchronized(lock) {
            curricula.add(item.copy(difficulty = item.difficulty.coerceIn(1, 5)))
            return addRuleLocked(item.prompt, item.expected, "curriculum:${item.topic}:d${item.difficulty}", 0.8 + item.difficulty * 0.05)
        }
    }

    private fun addRuleLocked(input: String, expected: String, source: String, weight: Double): TrainingRule {
        val rule = TrainingRule(
            id = "rule-${ruleSeq.incrementAndGet()}",
            pattern = input.trim(),
            response = expected.trim(),
            source = source,
            weight = weight,
            at = clock()
        )
        return rule
    }

    private fun phraseKeys(text: String): Set<String> {
        val norm = text.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）《》【】]+"), "")
        val out = LinkedHashSet<String>()
        if (norm.length in 2..16) out.add(norm)
        norm.split(Regex("[\\s，。！？、；：,.!?;:]+")).filter { it.length >= 2 }.take(8).forEach { out.add(it) }
        if (norm.length > 4) {
            for (i in 0 until minOf(norm.length - 1, 12)) out.add(norm.substring(i, i + 2))
        }
        return out.take(12).toSet()
    }

    private fun normalize(text: String): String =
        text.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）《》【】]+"), "")

    private fun grams(text: String): Set<String> {
        val n = normalize(text)
        if (n.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        for (i in 0 until n.length - 1) out.add(n.substring(i, i + 2))
        if (n.length <= 2) out.add(n)
        n.split(Regex("[\\s]+")).filter { it.length >= 2 }.forEach { out.add(it) }
        return out
    }

    private fun similarity(a: String, b: String): Double {
        val ga = grams(a); val gb = grams(b)
        if (ga.isEmpty() || gb.isEmpty()) return 0.0
        val inter = ga.count { it in gb }
        return (2.0 * inter / (ga.size + gb.size)).coerceIn(0.0, 1.0)
    }

    /** 按当前策略预测回答；纯规则检索 + 偏好短语加权，返回空表示没有足够依据。 */
    fun predict(prompt: String, policy: TrainingPolicy = current): String {
        val p = prompt.trim()
        if (p.isEmpty()) return ""
        val pNorm = normalize(p)
        // 1) 精确规则命中（示范/课程）
        policy.rules.firstOrNull { normalize(it.pattern) == pNorm }?.let { return it.response }
        // 2) 相似规则加权 + 偏好短语加权
        var best: TrainingRule? = null
        var bestScore = 0.0
        for (r in policy.rules) {
            val sim = similarity(p, r.pattern)
            if (sim < 0.35) continue
            val bonus = preferenceBonus(r.response, policy)
            val score = sim * r.weight + bonus
            if (score > bestScore) {
                bestScore = score
                best = r
            }
        }
        if (best != null) return best.response
        // 3) A/B 偏好对：同题或高度相似题直接选胜出项
        val pref = policy.preferences
            .filter { similarity(p, it.prompt) >= 0.5 || normalize(p).contains(normalize(it.prompt)) }
            .maxByOrNull { similarity(p, it.prompt) }
        if (pref != null) return pref.chosen
        // 4) 没有任何规则直接命中时，尝试仅凭偏好短语从候选里挑选不适用（无候选），诚实返回空
        return ""
    }

    private fun preferenceBonus(text: String, policy: TrainingPolicy): Double {
        val keys = phraseKeys(text)
        var bonus = 0.0
        keys.forEach { k ->
            bonus += (policy.positivePhrases[k] ?: 0.0) * 0.08
            bonus += (policy.negativePhrases[k] ?: 0.0) * 0.08
        }
        return bonus.coerceIn(-0.4, 0.4)
    }

    /** 评测门：显式评测题 + 已注入示范/课程回放，必须全部或达到阈值才允许晋升。 */
    fun evaluate(policy: TrainingPolicy = current): EvalGateResult {
        val cases = ArrayList<EvalCase>()
        cases.addAll(explicitEval)
        demonstrations.forEach { cases.add(EvalCase(it.input, it.expected)) }
        curricula.forEach { cases.add(EvalCase(it.prompt, it.expected)) }
        if (cases.isEmpty()) {
            return EvalGateResult(false, 0.0, 0, 0, listOf("没有任何可评测样本，不能通过评测门"), clock())
        }
        var passed = 0
        val details = ArrayList<String>()
        cases.distinctBy { normalize(it.prompt) + "|" + normalize(it.expected) }.forEach { c ->
            val got = predict(c.prompt, policy)
            val ok = got.isNotBlank() && (normalize(got).contains(normalize(c.expected)) || normalize(c.expected).contains(normalize(got)))
            if (ok) passed++ else if (details.size < 5) details.add("未过：${c.prompt.take(24)} → 期望「${c.expected.take(24)}」实际「${got.take(24)}」")
        }
        val total = cases.distinctBy { normalize(it.prompt) + "|" + normalize(it.expected) }.size
        val score = if (total == 0) 0.0 else passed.toDouble() / total
        return EvalGateResult(score >= gateThreshold, score, passed, total, details, clock())
    }

    private fun buildPolicyLocked(version: Int): TrainingPolicy {
        val rules = ArrayList<TrainingRule>()
        demonstrations.forEach { d ->
            rules.add(TrainingRule("rule-demo-${d.at}-${d.input.hashCode()}", d.input, d.expected, "demo", 1.2, d.at))
        }
        curricula.forEach { c ->
            rules.add(TrainingRule("rule-cur-${c.id}", c.prompt, c.expected, "curriculum:${c.topic}", 0.8 + c.difficulty * 0.05, clock()))
        }
        // 偏好本身也形成一条直接可复用的选择规则
        preferences.forEach { p ->
            rules.add(TrainingRule("rule-pref-${p.at}-${p.prompt.hashCode()}", p.prompt, p.chosen, "preference", 1.1, p.at))
        }
        return TrainingPolicy(
            version = version,
            rules = rules,
            preferences = preferences.toList(),
            positivePhrases = positive.toMap(),
            negativePhrases = negative.toMap()
        )
    }

    private fun versionOf(policy: TrainingPolicy): TrainingVersion =
        TrainingVersion(policy.version, policy, lastGate, lastNote, clock())

    /** 提交训练：构建候选策略 → 过评测门 → 通过则晋升并保留旧版本；不通过则保持旧版本并标记回滚。 */
    fun commit(note: String = ""): TrainingLoopResult {
        synchronized(lock) {
            val candidate = buildPolicyLocked(current.version + 1)
            val gate = evaluate(candidate)
            lastGate = gate
            TraceLog.add("training", "提交训练 v${candidate.version}：${gate.render()}")
            if (gate.passed) {
                if (current.version > 0) history.add(versionOf(current))
                else history.add(TrainingVersion(0, current, gate, lastNote, clock()))
                current = candidate
                lastNote = note.ifBlank { "训练提交" }
                val ver = versionOf(current)
                return TrainingLoopResult(
                    committed = true, version = ver, gate = gate, rolledBack = false,
                    summary = "已晋升 ${current.summary()}｜${gate.render()}"
                )
            } else {
                // 未过门：候选作废，明确回滚到上一版
                val kept = versionOf(current)
                lastGate = gate
                lastNote = "评测未过，保持 v${current.version}"
                return TrainingLoopResult(
                    committed = false, version = kept, gate = gate, rolledBack = true,
                    summary = "评测门未通过，已回滚并保持 v${current.version}｜${gate.render()}"
                )
            }
        }
    }

    /** 显式回滚到上一历史版本；无历史返回 false。 */
    fun rollback(): Boolean {
        synchronized(lock) {
            if (history.isEmpty()) return false
            val prev = history.removeAt(history.size - 1)
            current = prev.policy
            lastGate = prev.gate
            lastNote = "显式回滚到 v${prev.version}"
            TraceLog.add("training", "显式回滚 → v${prev.version}")
            return true
        }
    }

    /** 显式配置评测题（用于训练后追加门禁）。 */
    fun addEvalCase(prompt: String, expected: String) {
        if (prompt.isBlank() || expected.isBlank()) return
        synchronized(lock) { explicitEval.add(EvalCase(prompt.trim(), expected.trim())) }
    }

    fun clearForTest() = synchronized(lock) {
        explicitEval.clear(); demonstrations.clear(); preferences.clear(); curricula.clear()
        positive.clear(); negative.clear(); history.clear()
        current = TrainingPolicy(version = 0)
        lastGate = EvalGateResult(true, 1.0, 0, 0, emptyList())
        lastNote = "初始版本"
    }
}
