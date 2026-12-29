package com.shadow.allthings.perception

import com.shadow.allthings.vision.VisionBlock

/**
 * OCR 版面分析：把一堆散落的文字块还原成「行 → 段 → 区域」三级结构，
 * 从而支持「点击第 N 个区域」这类人类说法，而不是只能按原文匹配。
 *
 * 纯几何算法（无 Android 依赖），JVM 单测可逐条验证。
 * 诚实边界：只做版面归并，不猜测语义；文字本身仍以 OCR 引擎输出为准。
 */
data class LayoutLine(
    val blocks: List<VisionBlock>,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val text: String get() = blocks.sortedBy { it.left }.joinToString(" ") { it.text.trim() }.trim()
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

data class LayoutRegion(
    val index: Int,
    val lines: List<LayoutLine>,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val text: String get() = lines.joinToString("\n") { it.text }.trim()
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val lineCount: Int get() = lines.size
}

object OcrLayout {

    /** 行归并：中心线纵向重叠超过一半即视为同一行。 */
    fun lines(blocks: List<VisionBlock>): List<LayoutLine> {
        if (blocks.isEmpty()) return emptyList()
        val sorted = blocks.filter { it.right > it.left && it.bottom > it.top }.sortedBy { it.centerY }
        val groups = ArrayList<MutableList<VisionBlock>>()
        for (block in sorted) {
            val target = groups.firstOrNull { g ->
                val top = g.minOf { it.top }
                val bottom = g.maxOf { it.bottom }
                val overlap = kotlin.math.min(bottom, block.bottom) - kotlin.math.max(top, block.top)
                val minHeight = kotlin.math.min(bottom - top, block.height).coerceAtLeast(1)
                overlap > minHeight / 2
            }
            if (target != null) target.add(block) else groups.add(mutableListOf(block))
        }
        return groups.map { g ->
            LayoutLine(
                blocks = g.sortedBy { it.left },
                left = g.minOf { it.left },
                top = g.minOf { it.top },
                right = g.maxOf { it.right },
                bottom = g.maxOf { it.bottom }
            )
        }.sortedWith(compareBy({ it.top }, { it.left }))
    }

    /**
     * 段归并：行距小于行高 0.85 倍、且水平区间有交叠的行合成一段（标题、正文、按钮各自成段）。
     * 段落数超过 [maxRegions] 时，反复合并纵向最近的两段，直到数量达标。
     */
    fun regions(blocks: List<VisionBlock>, maxRegions: Int = 12): List<LayoutRegion> {
        val lineList = lines(blocks)
        if (lineList.isEmpty()) return emptyList()
        val paragraphs = ArrayList<MutableList<LayoutLine>>()
        for (line in lineList) {
            val prev = paragraphs.lastOrNull()
            val lastLine = prev?.lastOrNull()
            val joinable = prev != null && lastLine != null &&
                line.top - lastLine.bottom <= (lastLine.height * 0.85f).toInt() + 4 &&
                horizontalOverlap(lastLine, line)
            if (joinable) prev!!.add(line) else paragraphs.add(mutableListOf(line))
        }
        val merged = paragraphs.map { it.toMutableList() }.toMutableList()
        val limit = maxRegions.coerceAtLeast(1)
        while (merged.size > limit) {
            var bestIndex = 0
            var bestGap = Int.MAX_VALUE
            for (i in 0 until merged.size - 1) {
                val gap = merged[i + 1].first().top - merged[i].last().bottom
                if (gap < bestGap) {
                    bestGap = gap
                    bestIndex = i
                }
            }
            merged[bestIndex].addAll(merged.removeAt(bestIndex + 1))
        }
        return merged.mapIndexed { index, linesOfRegion ->
            LayoutRegion(
                index = index + 1,
                lines = linesOfRegion.toList(),
                left = linesOfRegion.minOf { it.left },
                top = linesOfRegion.minOf { it.top },
                right = linesOfRegion.maxOf { it.right },
                bottom = linesOfRegion.maxOf { it.bottom }
            )
        }
    }

    fun pick(regions: List<LayoutRegion>, ordinal: Int): LayoutRegion? =
        regions.getOrNull(ordinal - 1)

    /** 供界面/日志展示：每段一行，带坐标与首行摘要。 */
    fun describe(regions: List<LayoutRegion>): String {
        if (regions.isEmpty()) return "版面分析：无文本区域"
        return regions.joinToString("\n") { r ->
            "区域${r.index}（${r.lineCount}行）@(${r.centerX},${r.centerY})：${r.text.replace("\n", " ").take(28)}"
        }
    }

    private fun horizontalOverlap(a: LayoutLine, b: LayoutLine): Boolean {
        val overlap = kotlin.math.min(a.right, b.right) - kotlin.math.max(a.left, b.left)
        val minWidth = kotlin.math.min(a.right - a.left, b.right - b.left).coerceAtLeast(1)
        return overlap > minWidth / 3
    }
}
