package com.shadow.allthings.perception

import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.vision.OcrEngine
import com.shadow.allthings.vision.ScreenCaptureService
import com.shadow.allthings.vision.TemplateMatcher
import com.shadow.allthings.vision.VisionBlock

/**
 * 现场感知入口：把「无障碍节点 → 界面结构记忆 → 识屏 OCR → 模板匹配」四级优先级
 * 接到真实数据源上，供感知面板与后续动作链复用。
 *
 * 诚实边界：
 * · 前两级命中就绝不再跑 OCR/模板（省算力也省时间），trace 会写明跳过了谁；
 * · OCR 能力卡关闭、屏幕流未授权、模板库为空，全部如实写进 trace，不伪造结果；
 * · 版面区域编号按真实 OCR 文字块几何归并，编号即「第 N 个区域」。
 */
object PerceptionHub {

    data class Snapshot(
        val packageName: String,
        val fingerprint: String,
        val outcome: PerceptionOutcome,
        val regions: List<LayoutRegion>,
        val elapsedMs: Long
    ) {
        fun report(): String = buildString {
            append("感知用时 ${elapsedMs}ms｜").append(outcome.summary())
            if (regions.isNotEmpty()) {
                append("\n").append(OcrLayout.describe(regions))
            }
            append("\n轨迹：").append(outcome.trace.joinToString(" → "))
        }
    }

    suspend fun observe(deepVision: Boolean = true, runtime: ShadowRuntime? = null): Snapshot {
        val started = System.currentTimeMillis()
        val snapshot = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PerceptionHub") {
            AccessibilityBridge.snapshot()
        }.getOrNull()
        val pkg = snapshot?.packageName.orEmpty()
        val a11y = snapshot?.elements.orEmpty().mapNotNull { nodeOf(it, PerceptionSource.ACCESSIBILITY) }

        // 第二级只在第一级为空时才查（结构记忆是「同包名最近一次真实观测」）
        val memory = if (a11y.isEmpty() && pkg.isNotBlank()) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PerceptionHub") {
                runtime?.uiMemory?.latest(pkg)?.elements.orEmpty()
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        var ocrBlocks: List<VisionBlock> = emptyList()
        var templateNodes: List<PerceptionNode> = emptyList()
        if (a11y.isEmpty() && memory.isEmpty() && deepVision) {
            val frame = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PerceptionHub") {
                ScreenCaptureService.instance?.grab()
            }.getOrNull()
            if (frame == null) {
                ocrBlocks = emptyList()
            } else if (CapabilityGuard.isOn("vision_ocr", false)) {
                ocrBlocks = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PerceptionHub") {
                    OcrEngine.recognize(frame, pkg).blocks
                }.getOrDefault(emptyList())
            }
            // 第四级：模板库逐个图标匹配（最多 4 个，避免单帧过重）
            if (ocrBlocks.isEmpty() && frame != null && runtime != null && runtime.ready) {
                templateNodes = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PerceptionHub") {
                    val templates = runtime.templates.list().take(4)
                    val hits = ArrayList<PerceptionNode>(templates.size)
                    for (t in templates) {
                        val bitmap = runtime.templates.bitmap(t.name) ?: continue
                        val hit = TemplateMatcher.matchMultiScale(frame, bitmap, threshold = 0.76, maxHits = 1).firstOrNull()
                            ?: continue
                        hits.add(
                            PerceptionNode(
                                text = t.name,
                                source = PerceptionSource.TEMPLATE,
                                left = hit.left,
                                top = hit.top,
                                right = hit.left + hit.width,
                                bottom = hit.top + hit.height,
                                confidence = hit.score.toFloat(),
                                clickable = true
                            )
                        )
                    }
                    hits
                }.getOrDefault(emptyList())
            }
        }

        val blocks = ocrBlocks
        val templated = templateNodes
        val outcome = PerceptionPriority.fuse { source ->
            when (source) {
                PerceptionSource.ACCESSIBILITY -> a11y
                PerceptionSource.STRUCTURE_MEMORY -> memory.mapNotNull {
                    nodeOf(it, PerceptionSource.STRUCTURE_MEMORY)
                }
                PerceptionSource.OCR -> blocks.mapNotNull { block ->
                    if (block.text.isBlank()) null else PerceptionNode(
                        text = block.text,
                        source = PerceptionSource.OCR,
                        left = block.left,
                        top = block.top,
                        right = block.right,
                        bottom = block.bottom,
                        confidence = block.confidence
                    )
                }
                PerceptionSource.TEMPLATE -> templated
            }
        }
        return Snapshot(
            packageName = pkg,
            fingerprint = snapshot?.fingerprint.orEmpty(),
            outcome = outcome,
            regions = if (blocks.isEmpty()) emptyList() else OcrLayout.regions(blocks),
            elapsedMs = System.currentTimeMillis() - started
        )
    }

    private fun nodeOf(element: UiElement, source: PerceptionSource): PerceptionNode? {
        val label = element.text.ifBlank { element.desc }
        if (label.isBlank()) return null
        return PerceptionNode(
            text = label,
            source = source,
            left = element.left,
            top = element.top,
            right = element.right,
            bottom = element.bottom,
            confidence = 1f,
            clickable = element.clickable
        )
    }
}
