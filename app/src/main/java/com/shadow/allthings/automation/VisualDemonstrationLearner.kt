package com.shadow.allthings.automation

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * “看一遍就会”手势示教录制与泛化学习器（VisualDemonstrationLearner）。
 *
 * 录制：全屏透明浮层捕获真实触控轨迹（DOWN/MOVE/UP），同时记录操作前后的界面控件特征；
 * 蒸馏：自动把轨迹判为点按 / 长按 / 滑动，优先用文字、描述、viewId 作为泛化锚点，
 *       仅在无锚点时退回归一化坐标；相似界面/控件特征范围内可自动回放，不承诺跨任意 App 通吃。
 */
object VisualDemonstrationLearner {

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left).coerceAtLeast(1)
        val height: Int get() = (bottom - top).coerceAtLeast(1)
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= right && y >= top && y <= bottom
    }

    data class Feature(
        val text: String = "",
        val desc: String = "",
        val viewId: String = "",
        val className: String = "",
        val bounds: Box? = null
    ) {
        val anchor: String
            get() = text.trim().ifBlank { desc.trim() }.ifBlank { viewId.substringAfterLast('/') }
        val clickable: Boolean get() = anchor.isNotBlank()
    }

    data class Snapshot(
        val packageName: String,
        val fingerprint: String,
        val features: List<Feature>
    ) {
        companion object {
            fun fromScreen(s: ScreenSnapshot): Snapshot = Snapshot(
                s.packageName,
                s.fingerprint,
                s.elements.map {
                    Feature(
                        it.text, it.desc, it.viewId, it.className,
                        Box(it.left, it.top, it.right, it.bottom)
                    )
                }
            )
        }
    }

    data class TouchEvent(val action: Int, val x: Float, val y: Float, val atMs: Long)

    enum class GestureKind { TAP, LONG_PRESS, SWIPE }

    data class DemoStep(
        val index: Int,
        val kind: GestureKind,
        val points: List<TouchEvent>,
        val beforeSig: String,
        val afterSig: String,
        val startFeature: Feature?,
        val endFeature: Feature?,
        val normalizedStartX: Float,
        val normalizedStartY: Float,
        val normalizedEndX: Float,
        val normalizedEndY: Float,
        val durationMs: Long
    ) {
        val startX: Float get() = points.first().x
        val startY: Float get() = points.first().y
        val endX: Float get() = points.last().x
        val endY: Float get() = points.last().y
    }

    data class SkillCard(
        val name: String,
        val packageName: String,
        val screenWidth: Int,
        val screenHeight: Int,
        val steps: List<DemoStep>,
        val anchors: List<String>,
        val generalized: Boolean,
        val json: String
    )

    data class ReplayAction(
        val kind: GestureKind,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long,
        val anchorUsed: String?,
        val identityResolved: Boolean,
        val confidence: Float,
        val label: String
    )

    class Recorder {
        private var packageName = ""
        private var screenW = 1080
        private var screenH = 1920
        private var started = false
        private val current = ArrayList<TouchEvent>()
        private val pending = LinkedHashMap<Int, Pair<DemoStep, Long>>()
        private var lastSnapshots = ArrayDeque<Snapshot>()
        private var seq = 0

        val isRecording: Boolean get() = started

        fun start(pkg: String, width: Int = 1080, height: Int = 1920) {
            packageName = pkg
            screenW = width.coerceAtLeast(1)
            screenH = height.coerceAtLeast(1)
            current.clear()
            pending.clear()
            lastSnapshots.clear()
            seq = 0
            started = true
        }

        fun updatePackage(pkg: String) {
            if (started && pkg.isNotBlank() && pkg != "com.shadow.allthings") packageName = pkg
        }

        fun cancel() {
            started = false
            current.clear()
            pending.clear()
            lastSnapshots.clear()
        }

        fun onUiSnapshot(snapshot: Snapshot) {
            if (!started) return
            lastSnapshots.addLast(snapshot)
            while (lastSnapshots.size > 4) lastSnapshots.removeFirst()
        }

        /** 浮层收到真实触摸事件时调用；在 UP 时形成一个完整手势点集。 */
        fun onTouchEvent(action: Int, x: Float, y: Float, atMs: Long) {
            if (!started) return
            current.add(TouchEvent(action, x, y, atMs))
            if (action == ACTION_UP || action == ACTION_CANCEL) {
                // 等待调用方调用 finishGesture 绑定前后界面快照
            }
        }

        fun currentGesturePoints(): List<TouchEvent> = current.toList()

        /** 在 UP 后调用：用最近快照作为操作前界面，生成一边待补 after 的步骤。 */
        fun finishGesture(before: Snapshot? = lastSnapshots.lastOrNull()): Int? {
            if (!started || current.isEmpty()) return null
            val pts = current.toList()
            current.clear()
            val step = buildStep(seq, pts, before, null, screenW, screenH)
            seq++
            pending[step.index] = step to (before?.fingerprint?.hashCode()?.toLong() ?: 0L)
            return step.index
        }

        /** 回放完成后调用：把操作后的界面快照补到对应步骤。 */
        fun attachAfter(stepId: Int, after: Snapshot?) {
            val entry = pending[stepId] ?: return
            val old = entry.first
            val startFeature = old.startFeature
            val endFeature = findContaining(after, old.endX, old.endY) ?: old.endFeature
            pending[stepId] = old.copy(
                afterSig = after?.fingerprint.orEmpty(),
                endFeature = endFeature
            ) to entry.second
        }

        fun stepCount(): Int = pending.size

        fun stop(name: String = ""): SkillCard? {
            if (!started) return null
            started = false
            val steps = pending.values.sortedBy { it.first.index }.map { it.first }
            pending.clear()
            current.clear()
            if (steps.isEmpty()) return null
            val anchors = LinkedHashSet<String>()
            for (s in steps) {
                s.startFeature?.anchor?.takeIf { it.isNotBlank() }?.let { anchors.add(it) }
                s.endFeature?.anchor?.takeIf { it.isNotBlank() }?.let { anchors.add(it) }
            }
            val generalized = steps.any { it.startFeature?.anchor?.isNotBlank() == true }
            val cardName = name.ifBlank {
                "示教技能 " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date())
            }
            val card = SkillCard(
                name = cardName,
                packageName = packageName,
                screenWidth = screenW,
                screenHeight = screenH,
                steps = steps,
                anchors = anchors.toList(),
                generalized = generalized,
                json = ""
            )
            return card.copy(json = toJson(card))
        }

        internal fun allSteps(): List<DemoStep> = pending.values.sortedBy { it.first.index }.map { it.first }
    }

    fun buildStep(
        index: Int,
        points: List<TouchEvent>,
        before: Snapshot?,
        after: Snapshot?,
        screenW: Int,
        screenH: Int
    ): DemoStep {
        val first = points.first()
        val last = points.last()
        val kind = classifyGesture(points)
        val startFeature = findContaining(before, first.x, first.y)
        val endFeature = findContaining(after, last.x, last.y) ?: findContaining(before, last.x, last.y)
        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        return DemoStep(
            index = index,
            kind = kind,
            points = points,
            beforeSig = before?.fingerprint.orEmpty(),
            afterSig = after?.fingerprint.orEmpty(),
            startFeature = startFeature,
            endFeature = endFeature,
            normalizedStartX = (first.x / w).coerceIn(0f, 1f),
            normalizedStartY = (first.y / h).coerceIn(0f, 1f),
            normalizedEndX = (last.x / w).coerceIn(0f, 1f),
            normalizedEndY = (last.y / h).coerceIn(0f, 1f),
            durationMs = (last.atMs - first.atMs).coerceAtLeast(0L)
        )
    }

    fun classifyGesture(points: List<TouchEvent>): GestureKind {
        if (points.size <= 1) return GestureKind.TAP
        val first = points.first()
        val last = points.last()
        val dx = last.x - first.x
        val dy = last.y - first.y
        val dist = sqrt(dx * dx + dy * dy)
        val duration = (last.atMs - first.atMs).coerceAtLeast(0L)
        return when {
            dist < 28f && duration >= 500L -> GestureKind.LONG_PRESS
            dist >= 28f -> GestureKind.SWIPE
            else -> GestureKind.TAP
        }
    }

    private fun findContaining(snapshot: Snapshot?, x: Float, y: Float): Feature? {
        if (snapshot == null) return null
        val containing = snapshot.features.filter { it.bounds?.contains(x, y) == true && it.anchor.isNotBlank() }
        // 选面积最小且可点击的容器，避免点到整页根布局
        return containing.minByOrNull { (it.bounds?.width ?: Int.MAX_VALUE).toLong() * (it.bounds?.height ?: Int.MAX_VALUE) }
            ?: snapshot.features.minByOrNull { f ->
                val b = f.bounds ?: return@minByOrNull Long.MAX_VALUE
                val dx = b.centerX - x
                val dy = b.centerY - y
                (dx * dx + dy * dy).toLong()
            }?.takeIf { f ->
                val b = f.bounds ?: return@takeIf false
                val dx = b.centerX - x
                val dy = b.centerY - y
                sqrt((dx * dx + dy * dy).toDouble()) < 90.0 && f.anchor.isNotBlank()
            }
    }

    /**
     * 回放规划：在当前界面优先按锚点文字/描述/viewId 重新定位；找不到才回退归一化坐标。
     * 泛化仅对相似界面/控件特征有效；置信度如实标注。
     */
    fun planReplay(card: SkillCard, current: Snapshot?, width: Int, height: Int): List<ReplayAction> {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        return card.steps.map { step ->
            val startHit = resolveFeature(step.startFeature, current)
            val endHit = resolveFeature(step.endFeature, current)
            val sx = startHit?.bounds?.centerX?.toFloat() ?: (step.normalizedStartX * w)
            val sy = startHit?.bounds?.centerY?.toFloat() ?: (step.normalizedStartY * h)
            val ex = if (step.kind == GestureKind.SWIPE) {
                endHit?.bounds?.centerX?.toFloat() ?: (step.normalizedEndX * w)
            } else sx
            val ey = if (step.kind == GestureKind.SWIPE) {
                endHit?.bounds?.centerY?.toFloat() ?: (step.normalizedEndY * h)
            } else sy
            val kind = if (step.kind == GestureKind.SWIPE && abs(sx - ex) < 24f && abs(sy - ey) < 24f) {
                GestureKind.TAP
            } else step.kind
            val resolved = startHit != null
            val anchor = step.startFeature?.anchor?.takeIf { it.isNotBlank() }
            ReplayAction(
                kind = kind,
                startX = sx,
                startY = sy,
                endX = ex,
                endY = ey,
                durationMs = when (kind) {
                    GestureKind.LONG_PRESS -> max(550L, step.durationMs)
                    GestureKind.SWIPE -> max(120L, step.durationMs.coerceAtMost(1800L))
                    GestureKind.TAP -> 60L
                },
                anchorUsed = anchor,
                identityResolved = resolved,
                confidence = if (resolved) 0.95f else 0.5f,
                label = when {
                    resolved -> "${kind.name} · 锚点「$anchor」"
                    anchor != null -> "${kind.name} · 锚点未找到，坐标兜底"
                    else -> "${kind.name} · 无锚点，坐标兜底"
                }
            )
        }
    }

    private fun resolveFeature(target: Feature?, current: Snapshot?): Feature? {
        if (target == null || current == null) return null
        val anchor = target.anchor
        if (anchor.isBlank()) return null
        val exact = current.features.firstOrNull {
            it.anchor.equals(anchor, ignoreCase = true) &&
                it.className.equals(target.className, ignoreCase = true)
        }
        if (exact != null) return exact
        return current.features.firstOrNull { it.anchor.equals(anchor, ignoreCase = true) }
            ?: current.features.firstOrNull { it.anchor.contains(anchor, ignoreCase = true) && anchor.length >= 2 }
            ?: target.viewId.takeIf { it.isNotBlank() }?.let { vid ->
                current.features.firstOrNull { it.viewId == vid }
            }
    }

    /** 极简 JSON 输出（技能卡可导入既有技能库） */
    fun toJson(card: SkillCard): String {
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"name\":\"").append(esc(card.name)).append("\",")
        sb.append("\"packageName\":\"").append(esc(card.packageName)).append("\",")
        sb.append("\"screenWidth\":").append(card.screenWidth).append(",")
        sb.append("\"screenHeight\":").append(card.screenHeight).append(",")
        sb.append("\"generalized\":").append(card.generalized).append(",")
        sb.append("\"anchors\":[").append(card.anchors.joinToString(",") { "\"${esc(it)}\"" }).append("],")
        sb.append("\"steps\":[")
        sb.append(card.steps.joinToString(",") { s ->
            "{\"index\":${s.index},\"kind\":\"${s.kind.name}\",\"durationMs\":${s.durationMs}," +
                "\"start\":[${"%.4f".format(s.normalizedStartX)},${"%.4f".format(s.normalizedStartY)}]," +
                "\"end\":[${"%.4f".format(s.normalizedEndX)},${"%.4f".format(s.normalizedEndY)}]," +
                "\"anchor\":\"${esc(s.startFeature?.anchor.orEmpty())}\"," +
                "\"before\":\"${esc(s.beforeSig)}\",\"after\":\"${esc(s.afterSig)}\"}"
        })
        sb.append("]}")
        return sb.toString()
    }

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").take(120)

    const val ACTION_DOWN = 0
    const val ACTION_UP = 1
    const val ACTION_MOVE = 2
    const val ACTION_CANCEL = 3
}
