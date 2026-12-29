package com.shadow.allthings.automation

import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType

/**
 * 演示造卡（ShowUI 意图蒸馏的落地版）：
 * 用户正常操作一遍，这里把无障碍点击事件收成动作链。
 *
 * 剔废规则（都是真规则，有单测）：
 *  - 本应用自己的点击不算（造卡的人在操作别的 App）
 *  - 同一目标 600ms 内的连点只留一次（抖动/重复回调）
 *  - 没有文字也没有描述的节点丢弃（没有锚点就不可复用）
 *  - 死坐标不写进卡里：优先用文字锚点 TAP_TEXT，其次描述锚点 TAP_DESC
 */
object SkillRecorder {

    data class Event(
        val pkg: String,
        val label: String,
        val viewId: String,
        val at: Long,
        /** 输入文本事件（非空表示该步是 INPUT_TEXT）；密码输入永远不进事件流。 */
        val input: String? = null
    )

    data class Draft(
        val packageName: String,
        val steps: List<ActionStep>,
        val anchors: List<String>,
        val rawEvents: Int,
        val dropped: Int,
        /** v2.0 PBD 轨迹：按实际操作顺序记录，供 SkillForge 多次演示 Diff 合成。 */
        val trace: List<com.shadow.allthings.data.SkillForge.TraceStep> = emptyList()
    )

    private const val SELF = "com.shadow.allthings"
    private const val DEDUPE_MS = 600L
    private const val MAX_STEPS = 40

    @Volatile
    var active: Boolean = false
        private set

    private val buffer = ArrayList<Event>()

    fun start() {
        buffer.clear()
        active = true
    }

    fun cancel() {
        active = false
        buffer.clear()
    }

    /** 无障碍服务收到点击时调用；返回是否被收录（供界面显示"已录 N 步"）。 */
    @Synchronized
    fun record(pkg: String?, label: String?, viewId: String?, isPassword: Boolean = false): Boolean {
        if (!active) return false
        val p = pkg?.trim().orEmpty()
        val text = label?.trim().orEmpty()
        if (p.isBlank() || p == SELF) return false
        if (text.isBlank()) return false
        // 密码/银行卡密码等敏感节点静默丢弃，绝不把明文录进技能卡
        if (isPassword) return false
        val event = Event(p, text.take(40), viewId.orEmpty(), System.currentTimeMillis())
        if (buffer.size < 400) buffer.add(event)
        return true
    }

    /** 无障碍服务收到文本变更时调用：密码输入框直接拒绝；连续输入折叠为一次。 */
    @Synchronized
    fun recordInput(pkg: String?, label: String?, viewId: String?, input: String?, isPassword: Boolean = false): Boolean {
        if (!active) return false
        if (isPassword) return false
        val p = pkg?.trim().orEmpty()
        val text = input?.trim().orEmpty()
        val anchor = label?.trim().orEmpty().ifBlank { viewId?.trim().orEmpty() }
        if (p.isBlank() || p == SELF || text.isBlank() || anchor.isBlank()) return false
        val now = System.currentTimeMillis()
        val last = buffer.lastOrNull()
        if (last != null && last.input != null && last.pkg == p && last.label == anchor && now - last.at < 3000) {
            // 连续打字合并成一条最终输入，避免每次按键都产生一步
            buffer[buffer.size - 1] = last.copy(input = text.take(80), at = now)
            return true
        }
        if (buffer.size < 400) buffer.add(Event(p, anchor.take(40), viewId.orEmpty(), now, input = text.take(80)))
        return true
    }

    fun recordedCount(): Int = synchronized(this) { buffer.size }

    /** 结束录制并蒸馏成动作链；没有有效点击时返回 null。 */
    @Synchronized
    fun stop(): Draft? {
        active = false
        val draft = distill(buffer.toList())
        buffer.clear()
        return draft
    }

    /** 纯函数，便于单测。 */
    fun distill(events: List<Event>): Draft? {
        if (events.isEmpty()) return null
        val kept = ArrayList<Event>()
        var dropped = 0
        for (e in events) {
            if (e.pkg == SELF || e.label.isBlank()) {
                dropped++
                continue
            }
            val last = kept.lastOrNull()
            // 文本输入事件不与点击合并：同一锚点先点后输是合法两步
            if (last != null && last.label == e.label && e.at - last.at < DEDUPE_MS &&
                last.input == null && e.input == null
            ) {
                dropped++
                continue
            }
            kept.add(e)
            if (kept.size >= MAX_STEPS) break
        }
        if (kept.isEmpty()) return null

        val pkg = kept.first().pkg
        val steps = ArrayList<ActionStep>()
        // 先打开目标 App，再用文字/描述锚点逐步点击或输入
        steps.add(ActionStep(ActionType.OPEN_APP, target = pkg))
        for (e in kept) {
            if (e.input != null) {
                steps.add(ActionStep(ActionType.INPUT_TEXT, target = e.label, value = e.input))
            } else {
                steps.add(ActionStep(ActionType.TAP_TEXT, target = e.label))
            }
        }
        val anchors = kept.map { it.label }.distinct()
        val trace = kept.map {
            com.shadow.allthings.data.SkillForge.TraceStep(it.pkg, it.label, it.viewId, it.input)
        }
        return Draft(pkg, steps, anchors, events.size, dropped, trace)
    }
}
