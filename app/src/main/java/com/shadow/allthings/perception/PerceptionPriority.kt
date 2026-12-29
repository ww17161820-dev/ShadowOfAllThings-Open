package com.shadow.allthings.perception

/**
 * 感知优先级（固定顺序，不许倒置）：
 *   无障碍节点 → 界面结构记忆 → 识屏 OCR → 模板匹配
 *
 * 纯 Kotlin，可在 JVM 单测里验证「谁先命中谁作数」与「后级不再采用」。
 * 每一级都会写进 trace，界面与日志能如实看到这一帧到底靠哪一级看见的。
 */
enum class PerceptionSource(val label: String, val trust: Int) {
    ACCESSIBILITY("无障碍节点", 100),
    STRUCTURE_MEMORY("界面结构记忆", 80),
    OCR("识屏 OCR", 60),
    TEMPLATE("模板匹配", 40)
}

/** 感知到的可操作目标（屏幕原生像素包围盒）。 */
data class PerceptionNode(
    val text: String,
    val source: PerceptionSource,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float = 1f,
    val clickable: Boolean = false
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun sameAs(other: PerceptionNode): Boolean =
        text.trim() == other.text.trim() &&
            kotlin.math.abs(centerX - other.centerX) <= 24 &&
            kotlin.math.abs(centerY - other.centerY) <= 24
}

data class PerceptionOutcome(
    val nodes: List<PerceptionNode>,
    val source: PerceptionSource?,
    val trace: List<String>
) {
    val empty: Boolean get() = nodes.isEmpty()

    fun find(query: String): PerceptionNode? {
        val q = query.trim()
        if (q.isEmpty()) return null
        return nodes.firstOrNull { it.text.trim() == q }
            ?: nodes.firstOrNull { it.text.contains(q) }
            ?: nodes.firstOrNull { q.contains(it.text.trim()) && it.text.trim().length >= 2 }
    }

    /** 「点击第 N 个区域」：按阅读顺序（先上后下、先左后右）取第 N 个，1 起计。 */
    fun ordinal(index: Int): PerceptionNode? = PerceptionPriority.inReadingOrder(nodes).getOrNull(index - 1)

    fun summary(): String {
        if (nodes.isEmpty()) {
            return "本轮感知为空（" + trace.joinToString("；") + "）"
        }
        val head = nodes.take(5).joinToString("｜") { "${it.text.take(12)}@(${it.centerX},${it.centerY})" }
        return "${source?.label ?: "未知来源"} · ${nodes.size} 项 · 前五：$head"
    }
}

object PerceptionPriority {

    /** 固定优先级，改动顺序即改变感知语义，必须同步更新本文件与单测。 */
    val order: List<PerceptionSource> = listOf(
        PerceptionSource.ACCESSIBILITY,
        PerceptionSource.STRUCTURE_MEMORY,
        PerceptionSource.OCR,
        PerceptionSource.TEMPLATE
    )

    val readingOrder: Comparator<PerceptionNode> =
        compareBy({ it.top / 24 }, { it.left })

    /**
     * 按优先级逐级取值：命中一级即返回，后级不再采用（也就不必再付 OCR/模板的算力）。
     * lookup 抛异常按「该级没有结果」处理，并在 trace 里写明，绝不静默吞掉。
     */
    fun fuse(lookup: (PerceptionSource) -> List<PerceptionNode>): PerceptionOutcome {
        val trace = ArrayList<String>()
        for (source in order) {
            val nodes = runCatching { lookup(source) }.getOrElse {
                trace.add("${source.label}：异常（${it.javaClass.simpleName}）")
                emptyList()
            }
            val visible = nodes.filter { it.text.isNotBlank() }
            trace.add("${source.label}：${visible.size} 项")
            if (visible.isEmpty()) continue
            trace.add("命中 ${source.label}（可信度 ${source.trust}），后级不再采用")
            return PerceptionOutcome(visible.sortedWith(readingOrder), source, trace)
        }
        trace.add("四级全部无结果：如实返回空，不编造控件")
        return PerceptionOutcome(emptyList(), null, trace)
    }

    /** 已有各级结果时的离线融合（供单测与缓存复用）。 */
    fun fuseAll(bySource: Map<PerceptionSource, List<PerceptionNode>>): PerceptionOutcome =
        fuse { bySource[it].orEmpty() }

    fun inReadingOrder(nodes: List<PerceptionNode>): List<PerceptionNode> = nodes.sortedWith(readingOrder)
}
