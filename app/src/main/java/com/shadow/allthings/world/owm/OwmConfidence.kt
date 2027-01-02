package com.shadow.allthings.world.owm

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 一次预测的裁决：给不给答案、有多大把握、为什么。 */
data class ConfidenceDecision(
    val confidence: Double,
    val abstained: Boolean,
    val reason: String
)

/**
 * 置信度与校准（四道闸门的第 ④ 关，能承认"不知道"）。
 *
 *  · Beta(1,1) 平滑：小样本不会因为 1 次成功就变成 100%；
 *  · 分箱校准：把历史预测与真实结果按 10 箱统计，修正过度自信；
 *  · 门限与最小样本数可热改（[threshold]/[minSamples]），并随 [save] 落盘。
 */
class OwmConfidence(private val store: File? = null, bins: Int = 10) {

    @Volatile var threshold: Double = 0.55
    @Volatile var minSamples: Int = 3

    private val binCount = bins.coerceIn(2, 20)
    private val counts = IntArray(binCount)
    private val hits = IntArray(binCount)

    init {
        store?.takeIf { it.isFile }?.let { f ->
            runCatching { f.readText() }.getOrNull()?.let { loadJson(it) }
        }
    }

    /** Beta 平滑后的原始分：0 次统计 = 0.5，样本越多越贴近真实成功率。 */
    fun score(success: Int, failure: Int): Double {
        val s = success.coerceAtLeast(0)
        val f = failure.coerceAtLeast(0)
        return (s + 1.0) / (s + f + 2.0)
    }

    /** 把原始分校准（分箱命中率 + 向原始分收缩），没有足够样本时保持原始分。 */
    fun calibrate(raw: Double): Double {
        val r = raw.coerceIn(0.0, 1.0)
        val b = (r * binCount).toInt().coerceIn(0, binCount - 1)
        val c = counts[b]
        val prior = 2.0
        return ((hits[b] + r * prior) / (c + prior)).coerceIn(0.0, 1.0)
    }

    /** 样本不足或校准后置信度低于门限 → 弃权（承认不知道）。 */
    fun decide(success: Int, failure: Int): ConfidenceDecision {
        val n = success.coerceAtLeast(0) + failure.coerceAtLeast(0)
        val cal = calibrate(score(success, failure))
        if (n < minSamples) return ConfidenceDecision(cal, true, "样本不足($n<$minSamples)")
        if (cal < threshold) return ConfidenceDecision(cal, true, "置信度 ${"%.2f".format(cal)} 低于门限 ${"%.2f".format(threshold)}")
        return ConfidenceDecision(cal, false, "命中 $n 次统计")
    }

    /** 记录一次"预测 vs 真实"，供分箱校准使用。 */
    @Synchronized
    fun observe(raw: Double, correct: Boolean) {
        val r = raw.coerceIn(0.0, 1.0)
        val b = (r * binCount).toInt().coerceIn(0, binCount - 1)
        counts[b]++
        if (correct) hits[b]++
    }

    fun samples(): Int = counts.sum()

    @Synchronized
    fun reset() {
        counts.fill(0)
        hits.fill(0)
    }

    fun export(): String = JSONObject().apply {
        put("threshold", threshold)
        put("minSamples", minSamples)
        put("counts", JSONArray(counts.toList()))
        put("hits", JSONArray(hits.toList()))
    }.toString()

    /** 动态加载校准表：非法/缺字段一律拒绝，返回 false 且不改状态。 */
    @Synchronized
    fun loadJson(json: String): Boolean = runCatching {
        val o = JSONObject(json)
        val c = o.optJSONArray("counts") ?: return false
        val h = o.optJSONArray("hits") ?: return false
        if (c.length() != binCount || h.length() != binCount) return false
        val t = o.optDouble("threshold", threshold)
        val m = o.optInt("minSamples", minSamples)
        if (t.isNaN() || t < 0.0 || t > 1.0 || m < 0) return false
        for (i in 0 until binCount) {
            counts[i] = c.optInt(i, 0).coerceAtLeast(0)
            hits[i] = h.optInt(i, 0).coerceAtLeast(0)
        }
        threshold = t
        minSamples = m
        true
    }.getOrDefault(false)

    @Synchronized
    fun load(): Boolean {
        val f = store ?: return false
        if (!f.isFile) return false
        val text = runCatching { f.readText() }.getOrNull() ?: return false
        return loadJson(text)
    }

    @Synchronized
    fun save(): Boolean {
        val f = store ?: return false
        return runCatching {
            f.absoluteFile.parentFile?.mkdirs()
            f.writeText(export())
            true
        }.getOrDefault(false)
    }
}
