package com.shadow.allthings.perception

import kotlin.math.max

data class OcrRegion(
    val text: String,
    val confidence: Float,
    val bounds: String = "",
    val source: String = ""
)

data class OcrReviewItem(
    val id: String,
    val text: String,
    val confidence: Float,
    val reasons: List<String>,
    val source: String = "ocr",
    val at: Long = 0L,
    val resolved: Boolean = false,
    val correctedText: String = "",
    val resolvedAt: Long = 0L
)

data class OcrAssessment(
    val text: String,
    val regions: List<OcrRegion>,
    val averageConfidence: Float,
    val lowConfidenceRegions: List<OcrRegion>,
    val keyFieldIssues: List<String>,
    val reviewItems: List<OcrReviewItem>,
    val needsReview: Boolean,
    val verified: Boolean,
    val at: Long = 0L
) {
    fun summary(): String = buildString {
        append("OCR ").append(regions.size).append(" 区域，平均置信 ")
        append("%.2f".format(averageConfidence))
        append("，").append(if (verified) "已通过" else if (needsReview) "待复核" else "未验证")
        if (keyFieldIssues.isNotEmpty()) append("，关键字段问题：").append(keyFieldIssues.joinToString("；"))
    }
}

/**
 * v5.1 阶段 3：本地 OCR/文档识别可靠性层（纯规则，不引入模型权重）。
 *
 * 不把低置信识别结果当成事实：区域级置信度、二遍一致性、关键字段高置信要求、
 * 低置信区域进入复核队列，关键动作前必须人工确认。
 */
object OcrReliability {

    const val DEFAULT_THRESHOLD = 0.72f

    /** 涉钱/身份/验证等关键字段：即使高于普通阈值，也要求更高置信或人工确认。 */
    const val KEY_FIELD_THRESHOLD = 0.90f

    private val criticalKeywords = listOf(
        "金额", "转账", "收款", "付款", "余额", "验证码", "密码", "账号",
        "卡号", "身份证", "日期", "地址", "电话", "药名", "剂量", "处方"
    )

    fun assess(
        regions: List<OcrRegion>,
        expectedKeyFields: List<String> = emptyList(),
        threshold: Float = DEFAULT_THRESHOLD,
        now: Long = System.currentTimeMillis()
    ): OcrAssessment {
        val avg = if (regions.isEmpty()) 0f else regions.map { it.confidence.coerceIn(0f, 1f) }.average().toFloat()
        val low = regions.filter { it.confidence < threshold || it.text.isBlank() }
        val issues = ArrayList<String>()
        val items = ArrayList<OcrReviewItem>()

        expectedKeyFields.filter { it.isNotBlank() }.forEach { field ->
            val hits = regions.filter { it.text.contains(field) }
            if (hits.isEmpty()) {
                issues.add("关键字段缺失：$field")
            } else if (hits.any { it.confidence < KEY_FIELD_THRESHOLD }) {
                issues.add("关键字段置信不足：$field")
            }
        }

        regions.forEachIndexed { idx, region ->
            val critical = criticalKeywords.filter { region.text.contains(it) }
            val reasons = ArrayList<String>()
            if (region.confidence < threshold) reasons.add("区域置信度低于阈值（%.2f < %.2f）".format(region.confidence, threshold))
            if (region.text.isBlank()) reasons.add("区域识别为空")
            if (critical.isNotEmpty() && region.confidence < KEY_FIELD_THRESHOLD) {
                reasons.add("关键字段需高置信：${critical.joinToString("、")}")
                val issue = "关键字段低置信：${critical.joinToString("、")}（%.2f）".format(region.confidence)
                if (issue !in issues) issues.add(issue)
            }
            if (reasons.isNotEmpty()) {
                items.add(
                    OcrReviewItem(
                        id = "ocr-${now}-${idx}-${region.text.hashCode()}",
                        text = region.text,
                        confidence = region.confidence,
                        reasons = reasons,
                        source = region.source.ifBlank { "ocr" },
                        at = now
                    )
                )
            }
        }

        val needsReview = low.isNotEmpty() || issues.isNotEmpty() || items.isNotEmpty()
        val text = regions.joinToString("") { it.text }
        return OcrAssessment(
            text = text,
            regions = regions,
            averageConfidence = avg,
            lowConfidenceRegions = low,
            keyFieldIssues = issues,
            reviewItems = items,
            needsReview = needsReview,
            verified = regions.isNotEmpty() && !needsReview && avg >= threshold,
            at = now
        )
    }

    fun assessAndEnqueue(
        regions: List<OcrRegion>,
        expectedKeyFields: List<String> = emptyList(),
        threshold: Float = DEFAULT_THRESHOLD,
        now: Long = System.currentTimeMillis()
    ): OcrAssessment {
        val assessment = assess(regions, expectedKeyFields, threshold, now)
        if (assessment.reviewItems.isNotEmpty()) OcrReviewQueue.enqueue(assessment.reviewItems)
        return assessment
    }

    /** 两遍识别一致性：0..1；差异越大越需要复核。 */
    fun twoPassConsistency(first: String, second: String): Float {
        val a = first.filterNot { it.isWhitespace() }
        val b = second.filterNot { it.isWhitespace() }
        if (a.isEmpty() && b.isEmpty()) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val dist = levenshtein(a, b)
        return (1f - dist.toFloat() / max(a.length, b.length)).coerceIn(0f, 1f)
    }

    fun consistencyNote(first: String, second: String, threshold: Float = 0.82f): String {
        val score = twoPassConsistency(first, second)
        return if (score >= threshold) {
            "两遍识别一致（%.2f）".format(score)
        } else {
            "两遍识别差异较大（%.2f），需复核".format(score)
        }
    }

    private fun levenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        var prev = IntArray(n + 1) { it }
        var cur = IntArray(n + 1)
        for (i in 1..m) {
            cur[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(
                    cur[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[n]
    }
}

/** OCR 复核队列：低置信区域不会直接流入动作，等待人工确认或纠正。 */
object OcrReviewQueue {

    private val lock = Any()
    private val items = LinkedHashMap<String, OcrReviewItem>()

    fun enqueue(newItems: List<OcrReviewItem>): List<OcrReviewItem> {
        synchronized(lock) {
            newItems.forEach { items[it.id] = it }
            while (items.size > 500) {
                val first = items.keys.firstOrNull() ?: break
                items.remove(first)
            }
            return items.values.toList()
        }
    }

    fun pending(): List<OcrReviewItem> = synchronized(lock) {
        items.values.filter { !it.resolved }
    }

    fun resolve(id: String, correctedText: String = "", now: Long = System.currentTimeMillis()): OcrReviewItem? {
        synchronized(lock) {
            val old = items[id] ?: return null
            val updated = old.copy(
                resolved = true,
                correctedText = correctedText,
                resolvedAt = now
            )
            items[id] = updated
            return updated
        }
    }

    fun summary(): String = synchronized(lock) {
        val pending = items.values.count { !it.resolved }
        "OCR 复核队列 ${items.size} 条｜待复核 $pending｜已处理 ${items.size - pending}"
    }

    fun resetForTest() {
        synchronized(lock) { items.clear() }
    }
}
