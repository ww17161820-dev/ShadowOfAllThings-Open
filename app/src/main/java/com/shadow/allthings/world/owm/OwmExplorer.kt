package com.shadow.allthings.world.owm

import com.shadow.allthings.automation.ScreenSnapshot
import kotlin.math.ln
import kotlin.math.sqrt

/** 一次"下一步做什么"的决策：利用已知经验，还是探索没走过的路。 */
data class ExploreDecision(
    val action: String?,
    val mode: String,
    val confidence: Double,
    val reason: String,
    val novelty: Double = 0.0
)

/**
 * 主动探索策略（L3 的"好奇"）：不再被动等人喂路径。
 *
 *  · 候选动作来自"屏幕原语 → tap_<原语>"；
 *  · 没试过的动作给高探索分（novelty），试过的按 UCB 打分（均值 + 探索奖励）；
 *  · 表内预测稳定且与探索结论一致时转为 exploit（不再瞎试）。
 */
class OwmExplorer(private val lexicon: UiPrimitiveLexicon, private val exploreWeight: Double = 1.1) {

    /** 从一屏抽出可尝试的动作名，按屏幕顺序去重。 */
    fun candidates(snapshot: ScreenSnapshot, limit: Int = 8): List<String> {
        val sig = lexicon.classify(snapshot.elements, limit.coerceAtLeast(4))
        return sig.primitives.map { "tap_$it" }.distinct().take(limit.coerceAtLeast(1))
    }

    fun choose(
        snapshot: ScreenSnapshot,
        table: OwmStateTable,
        confidence: OwmConfidence,
        action: String? = null,
        exclude: Set<String> = emptySet(),
        now: Long = System.currentTimeMillis()
    ): ExploreDecision {
        val sig = lexicon.classify(snapshot.elements)
        val pkg = snapshot.packageName
        val fp = snapshot.fingerprint
        val pred = table.predict(pkg, fp, sig.hash, action, confidence, now)

        if (action != null) {
            if (!pred.abstained && action !in exclude) {
                return ExploreDecision(action, "exploit", pred.confidence, pred.reason)
            }
            val n = table.edge(pkg, fp, sig.hash, action)?.total ?: 0
            return ExploreDecision(
                action, "explore", 0.0,
                if (n == 0) "该动作在此状态没试过，探索一次" else "该动作成功率不足，再取一次证据",
                novelty = if (n == 0) 1.0 else 0.0
            )
        }

        val cands = candidates(snapshot).filter { it !in exclude }
        if (cands.isEmpty()) {
            return if (!pred.abstained && pred.action != null && pred.action !in exclude) {
                ExploreDecision(pred.action, "exploit", pred.confidence, "候选为空，沿用表内最稳动作")
            } else {
                ExploreDecision(null, "abstain", pred.confidence, "没有可尝试的动作，交还用户")
            }
        }

        // 表内已有把握且该动作没被排除 → 直接利用，不再按候选顺序另选（避免"明明会却判成探索"）
        if (!pred.abstained && pred.action != null && pred.action !in exclude) {
            val unseenCnt = candidates(snapshot).count { (table.edge(pkg, fp, sig.hash, it)?.total ?: 0) == 0 }
            val nov = if (candidates(snapshot).isEmpty()) 0.0 else unseenCnt.toDouble() / candidates(snapshot).size
            return ExploreDecision(pred.action, "exploit", pred.confidence, pred.reason, nov)
        }

        val visits = cands.sumOf { table.edge(pkg, fp, sig.hash, it)?.total ?: 0 }
        val scored = cands.map { act ->
            val e = table.edge(pkg, fp, sig.hash, act)
            val n = e?.total ?: 0
            val score = if (n == 0) {
                1.5
            } else {
                confidence.score(e!!.success, e.failure) +
                    exploreWeight * sqrt(ln(maxOf(1, visits).toDouble() + 1.0) / n.toDouble())
            }
            Triple(act, score, n)
        }.sortedByDescending { it.second }

        val (best, _, bestN) = scored.first()
        val unseen = cands.count { (table.edge(pkg, fp, sig.hash, it)?.total ?: 0) == 0 }
        val novelty = unseen.toDouble() / cands.size

        if (!pred.abstained && pred.action == best) {
            return ExploreDecision(best, "exploit", pred.confidence, pred.reason, novelty)
        }
        return ExploreDecision(
            best, "explore", 0.0,
            if (bestN == 0) "从未试过的动作，优先探索" else "样本不足或之前失败过，换这个动作试试",
            novelty
        )
    }
}
