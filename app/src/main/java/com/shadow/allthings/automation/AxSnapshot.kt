package com.shadow.allthings.automation

/** 语义快照中的一个编号引用：动作后可用同一 ref 回读校验。 */
data class AxRef(
    val ref: Int,
    val role: String,
    val label: String,
    val value: String = "",
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val password: Boolean = false,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val safeLabel: String get() = if (password) "••••••" else label
}

/**
 * 紧凑语义快照（AX Snapshot + ref）：
 * 把当前界面压成 `#1[按钮] 登录` 这样的编号清单，供模型/规则引用与动作后回执校验；
 * 密码框强制打码，FLAG_SECURE/敏感页直接跳过采集，绝不输出敏感内容。
 */
data class AxSnapshot(
    val packageName: String,
    val refs: List<AxRef>,
    val fingerprint: String,
    val secure: Boolean = false,
    val capturedAt: Long = System.currentTimeMillis(),
    val note: String = ""
) {
    val size: Int get() = refs.size

    fun resolve(ref: Int): AxRef? = refs.firstOrNull { it.ref == ref }

    /** 紧凑文本：`[包名] #1[按钮] 登录 · #2[输入框] 搜索`。 */
    fun render(max: Int = 40): String {
        if (secure) return "[安全窗口] ${packageName.ifBlank { "敏感页面" }}：已跳过语义快照（FLAG_SECURE/支付密码页）"
        val body = refs.take(max).joinToString("\n") { r ->
            "#${r.ref}[${r.role}] ${r.safeLabel.ifBlank { "（无文字）" }}"
        }
        return if (body.isBlank()) "[$packageName] 暂无可交互语义元素" else "[$packageName]\n$body"
    }

    fun contains(text: String): Boolean {
        if (text.isBlank()) return false
        return refs.any { it.label.contains(text, true) || it.value.contains(text, true) }
    }
}

object AxSnapshotBuilder {

    fun roleOf(el: UiElement): String = when {
        el.password -> "密码框"
        el.editable -> "输入框"
        el.clickable -> "按钮"
        el.desc.isNotBlank() -> "图标"
        else -> "文本"
    }

    fun build(
        snapshot: ScreenSnapshot,
        max: Int = 40,
        secure: Boolean = false,
        capturedAt: Long = snapshot.capturedAt
    ): AxSnapshot = build(snapshot.packageName, snapshot.elements, snapshot.fingerprint, max, secure, capturedAt)

    fun build(
        packageName: String,
        elements: List<UiElement>,
        fingerprint: String = ScreenFingerprint.of(packageName, elements),
        max: Int = 40,
        secure: Boolean = false,
        capturedAt: Long = System.currentTimeMillis()
    ): AxSnapshot {
        if (secure) {
            return AxSnapshot(
                packageName = packageName,
                refs = emptyList(),
                fingerprint = fingerprint,
                secure = true,
                capturedAt = capturedAt,
                note = "检测到防截屏/支付/密码页（FLAG_SECURE），已跳过语义快照与自动操作"
            )
        }
        val picked = ArrayList<AxRef>(max.coerceAtLeast(1))
        val seen = HashSet<String>()
        val sorted = elements.asSequence()
            .filter { it.enabled }
            .filter { el -> el.label.isNotBlank() || el.password || (el.clickable && (el.desc.isNotBlank() || el.viewId.isNotBlank())) }
            .filter { it.right > it.left && it.bottom > it.top }
            .sortedWith(compareBy({ it.top / 12 }, { it.left }))
        for (el in sorted) {
            if (picked.size >= max) break
            val masked = el.password
            val rawLabel = if (masked) "••••••" else el.label.ifBlank { "无文字控件" }
            val rawValue = if (masked) "••••••" else el.text
            val key = "${roleOf(el)}|$rawLabel|${el.left / 24},${el.top / 24}"
            if (!seen.add(key)) continue
            picked.add(
                AxRef(
                    ref = picked.size + 1,
                    role = roleOf(el),
                    label = rawLabel.take(80),
                    value = rawValue.take(120),
                    clickable = el.clickable,
                    editable = el.editable,
                    password = masked,
                    left = el.left,
                    top = el.top,
                    right = el.right,
                    bottom = el.bottom
                )
            )
        }
        return AxSnapshot(
            packageName = packageName,
            refs = picked,
            fingerprint = fingerprint,
            secure = false,
            capturedAt = capturedAt,
            note = "AX 快照 ${picked.size} 个引用"
        )
    }
}

/** 事件驱动智能节流决策：只在界面真正变化时采集，低电/高温自动延长间隔省电。 */
data class AxThrottleDecision(
    val capture: Boolean,
    val intervalMs: Long,
    val reason: String
)

object AxEventThrottle {
    const val MIN_INTERVAL_MS = 250L
    const val DEFAULT_INTERVAL_MS = 800L
    const val BURST_INTERVAL_MS = 1600L
    const val ENERGY_SAVE_INTERVAL_MS = 2500L

    private val RELEVANT_EVENTS = setOf(
        "window_state", "window_content", "window_changed", "type_window_state_changed", "type_window_content_changed"
    )

    fun intervalFor(batteryPercent: Int, charging: Boolean, thermalStatus: Int, burstCount: Int): Long {
        if (thermalStatus >= 4) return ENERGY_SAVE_INTERVAL_MS
        if (batteryPercent <= 15 && !charging) return ENERGY_SAVE_INTERVAL_MS
        if (burstCount >= 8) return BURST_INTERVAL_MS
        return DEFAULT_INTERVAL_MS
    }

    fun decide(
        now: Long,
        lastCaptureAt: Long,
        batteryPercent: Int = 100,
        charging: Boolean = false,
        thermalStatus: Int = 0,
        burstCount: Int = 0,
        eventType: String = "window_state",
        force: Boolean = false
    ): AxThrottleDecision {
        val interval = intervalFor(batteryPercent, charging, thermalStatus, burstCount)
        val relevant = eventType.lowercase() in RELEVANT_EVENTS
        if (force) return AxThrottleDecision(true, interval, "强制采集")
        if (!relevant) return AxThrottleDecision(false, interval, "非界面事件，跳过采集（事件驱动）")
        val elapsed = (now - lastCaptureAt).coerceAtLeast(0L)
        if (lastCaptureAt > 0L && elapsed < interval) {
            return AxThrottleDecision(false, interval, "节流中：距上次 ${elapsed}ms < ${interval}ms")
        }
        val why = when (interval) {
            ENERGY_SAVE_INTERVAL_MS -> "低电/高温省电节流"
            BURST_INTERVAL_MS -> "事件风暴节流"
            else -> "正常事件驱动采集"
        }
        return AxThrottleDecision(true, interval, why)
    }
}

/** 动作后置状态回执：AX 回读为主，视觉 OCR 兜底；没有真实变化绝不报成功。 */
data class ActionReceipt(
    val action: String,
    val ref: Int? = null,
    val label: String = "",
    val beforeFingerprint: String = "",
    val afterFingerprint: String = "",
    val changed: Boolean = false,
    val expectedSeen: Boolean = false,
    val verified: Boolean = false,
    val visualFallbackTried: Boolean = false,
    val visualVerified: Boolean = false,
    val ok: Boolean = false,
    val note: String = "",
    val at: Long = System.currentTimeMillis()
) {
    fun render(): String = buildString {
        append(if (ok) "✅ " else "❌ ")
        append("动作回执[").append(action).append(if (ref != null) " #$ref" else "").append(if (label.isNotBlank()) " $label" else "").append("]：")
        append(if (ok) "已校验" else "未通过")
        if (changed) append(" · 界面已变化")
        if (expectedSeen) append(" · 期望文本已出现")
        if (visualFallbackTried) append(" · 已启用视觉兜底").append(if (visualVerified) "（通过）" else "（未通过）")
        if (!ok && note.isNotBlank()) append(" · ").append(note)
    }
}

object ActionReceiptVerifier {

    fun verify(
        action: String,
        ref: Int? = null,
        label: String = "",
        before: AxSnapshot?,
        after: AxSnapshot?,
        expect: String = "",
        beforeOcr: String? = null,
        afterOcr: String? = null,
        visualFallback: Boolean = true,
        now: Long = System.currentTimeMillis()
    ): ActionReceipt {
        if (after?.secure == true) {
            return ActionReceipt(
                action = action, ref = ref, label = label,
                beforeFingerprint = before?.fingerprint.orEmpty(),
                afterFingerprint = after.fingerprint,
                changed = true, verified = false, ok = false,
                note = "动作后进入防截屏/支付/密码页（FLAG_SECURE），已停止校验并交还人工",
                at = now
            )
        }
        val beforeFp = before?.fingerprint.orEmpty()
        val afterFp = after?.fingerprint.orEmpty()
        val changed = after != null && (beforeFp.isBlank() || beforeFp != afterFp)
        val expectedSeen = expect.isBlank() || (after?.contains(expect) == true)
        val axVerified = after != null && (if (expect.isNotBlank()) expectedSeen else changed)
        if (axVerified) {
            return ActionReceipt(
                action = action, ref = ref, label = label,
                beforeFingerprint = beforeFp, afterFingerprint = afterFp,
                changed = changed, expectedSeen = expectedSeen, verified = true,
                ok = true, note = if (expect.isNotBlank()) "AX 回读命中「$expect」" else "AX 指纹变化已确认",
                at = now
            )
        }
        // 视觉兜底：AX 无变化/缺失时用前后 OCR 文本比对
        if (visualFallback && (beforeOcr != null || afterOcr != null)) {
            val (visualOk, note) = fallback(beforeOcr, afterOcr, expect)
            return ActionReceipt(
                action = action, ref = ref, label = label,
                beforeFingerprint = beforeFp, afterFingerprint = afterFp,
                changed = changed, expectedSeen = expectedSeen, verified = false,
                visualFallbackTried = true, visualVerified = visualOk, ok = visualOk,
                note = note, at = now
            )
        }
        val reason = when {
            after == null -> "动作后无法读取界面状态"
            expect.isNotBlank() && !expectedSeen -> "未看到期望文本「$expect」"
            else -> "界面没有任何真实变化（疑似假成功）"
        }
        return ActionReceipt(
            action = action, ref = ref, label = label,
            beforeFingerprint = beforeFp, afterFingerprint = afterFp,
            changed = changed, expectedSeen = expectedSeen, verified = false, ok = false,
            note = reason, at = now
        )
    }

    /** 前后 OCR 兜底判定：期望文本出现在动作后画面即通过；无期望时需文本确实发生变化。 */
    fun fallback(beforeOcr: String?, afterOcr: String?, expect: String): Pair<Boolean, String> {
        val after = afterOcr.orEmpty()
        if (after.isBlank()) return false to "视觉兜底失败：动作后未识别到画面文字"
        if (expect.isNotBlank()) {
            return if (after.contains(expect, true)) true to "视觉兜底通过：画面出现「$expect」"
            else false to "视觉兜底未通过：画面未出现「$expect」"
        }
        val before = beforeOcr.orEmpty()
        return if (before != after) true to "视觉兜底通过：画面文字已变化"
        else false to "视觉兜底未通过：画面文字无变化（疑似假成功）"
    }
}
