package com.shadow.allthings.world.owm

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType

/**
 * 世界大脑 L4：把 OWM 接到真实动作链上（不是只给单测用）。
 *
 *  · [labelOf]：动作步骤 → 稳定的动作标签（同类型 + 同目标 → 同标签，跨次可复用）；
 *  · [beginStep]：步前抓一屏，作为状态迁移的 from 状态；
 *  · [advisory]：步前用过去经验提醒（曾被反思否决 / 做对过但已退回待重验），只提示不阻断；
 *  · [finishStep]：步后抓一屏并回写 OWM（成功永久记住、失败累计反思、Beta 校准），
 *    返回本次步前 OWM 是否"有把握"。
 *
 * 全部调用 runCatching 兜底：世界大脑出任何问题都不能拖垮真实动作执行。
 */
class OwmActionBridge(
    private val brain: OwmWorldBrain,
    private val snapshotProvider: () -> ScreenSnapshot?,
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    /** 一次步骤观察的回执。 */
    data class StepRecord(
        val action: String,
        val ok: Boolean,
        /** 步前 OWM 是否"有把握"（未弃权）。 */
        val predicted: Boolean,
        val from: String,
        val to: String
    )

    /** 动作步骤 → 稳定动作标签；不改变界面的步骤（WAIT/CHAT/SCRIPT 等）返回 null，不记。 */
    fun labelOf(step: ActionStep): String? {
        val t = step.target.trim().take(24)
        return when (step.type) {
            ActionType.TAP_TEXT, ActionType.TAP_VISION_TEXT -> if (t.isEmpty()) "tap_text" else "tap_text:$t"
            ActionType.TAP_ID -> if (t.isEmpty()) "tap_id" else "tap_id:$t"
            ActionType.TAP_DESC -> if (t.isEmpty()) "tap_desc" else "tap_desc:$t"
            ActionType.TAP_TEMPLATE -> if (t.isEmpty()) "tap_template" else "tap_template:$t"
            ActionType.TAP_POINT -> "tap_xy:${step.x},${step.y}"
            ActionType.SWIPE -> "swipe"
            ActionType.SCROLL_FORWARD -> "scroll"
            ActionType.BACK -> "back"
            ActionType.HOME -> "home"
            ActionType.OPEN_APP -> if (t.isEmpty()) "open_app" else "open_app:$t"
            ActionType.OPEN_URL -> "open_url"
            ActionType.INPUT_TEXT -> if (t.isEmpty()) "input" else "input:$t"
            else -> null
        }
    }

    /** 步前：抓 from 屏；该步骤不记或屏不可读时返回 null。 */
    fun beginStep(step: ActionStep): ScreenSnapshot? {
        if (labelOf(step) == null) return null
        return runCatching { snapshotProvider() }.getOrNull()?.takeIf {
            it.packageName.isNotBlank() && it.fingerprint.isNotBlank()
        }
    }

    /**
     * 步前提醒：过去在这类界面上做过同样动作且被反思否决 / 成功过但最近连续失败（stale）。
     * 只返回提示文本，不改控制流——最终走不走仍由动作链与用户决定。
     */
    fun advisory(from: ScreenSnapshot?, step: ActionStep): String? {
        val action = labelOf(step) ?: return null
        val snap = from?.takeIf { it.packageName.isNotBlank() && it.fingerprint.isNotBlank() } ?: return null
        return runCatching {
            val sig = brain.lexicon.classify(snap.elements).hash
            val refused = brain.reflection.advise(snap.packageName, sig, action)
            if (refused != null) {
                val suffix = if (refused.note.isBlank()) "，按经验该换路" else "（${refused.note.take(60)}）"
                return@runCatching "世界大脑提醒：$action 在这类界面已失败 ${refused.hits} 次$suffix"
            }
            val edge = brain.table.edge(snap.packageName, snap.fingerprint, sig, action)
            if (edge != null && edge.stale) {
                return@runCatching "世界大脑提醒：$action 在此界面做对过但最近连续失败，已退回“不知道”，本次重新验证"
            }
            null
        }.getOrNull()
    }

    /** 步后：抓 to 屏交给 OWM 观察（成功/失败都要学），返回回执；任一环节不可用返回 null。 */
    fun finishStep(from: ScreenSnapshot?, step: ActionStep, ok: Boolean, note: String = ""): StepRecord? =
        record(from, step, ok, note) { runCatching { snapshotProvider() }.getOrNull() }

    /**
     * 步后回写（已知目标状态指纹时直接给，不再额外抓屏）：
     * 无障碍统一入口用 `ActionResult.fingerprintAfter` 调这里，避免每个动作多抓一屏。
     */
    fun finishStep(
        from: ScreenSnapshot?,
        step: ActionStep,
        ok: Boolean,
        toPackage: String,
        toFingerprint: String,
        note: String = ""
    ): StepRecord? {
        if (toPackage.isBlank() || toFingerprint.isBlank()) return null
        val to = ScreenSnapshot(toPackage, emptyList(), toFingerprint)
        return record(from, step, ok, note) { to }
    }

    private fun record(
        from: ScreenSnapshot?,
        step: ActionStep,
        ok: Boolean,
        note: String,
        toProvider: () -> ScreenSnapshot?
    ): StepRecord? {
        val action = labelOf(step) ?: return null
        val f = from ?: return null
        if (f.packageName.isBlank() || f.fingerprint.isBlank()) return null
        val to = toProvider() ?: return null
        if (to.packageName.isBlank() || to.fingerprint.isBlank()) return null
        return runCatching {
            val prediction = brain.predict(f, action, now())
            brain.observe(f, action, to, ok, now(), note)
            StepRecord(action, ok, !prediction.abstained, f.fingerprint, to.fingerprint)
        }.getOrNull()
    }
}
