package com.shadow.allthings.game

import com.shadow.allthings.automation.GestureTrack
import com.shadow.allthings.automation.HumanGesture
import com.shadow.allthings.automation.HumanGestureEngine
import com.shadow.allthings.automation.MultiPointerArbiter
import com.shadow.allthings.automation.TouchChannel
import com.shadow.allthings.automation.TouchPoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * v5.2 P4：30ms 游戏视觉反射快通道。
 *
 * 从「看到画面」到「手指按下」拆成四段计时：截图 / 检测 / 决策 / 下发。
 * 任何一段超预算都会被记成 overBudget，并触发「降级保帧」策略——
 * 宁可少放一个技能，也不让 3D 场景掉帧或指令迟到半秒。
 */
data class ReflexTiming(
    val captureMs: Int,
    val detectMs: Int,
    val decideMs: Int,
    val dispatchMs: Int
) {
    val totalMs: Int get() = captureMs + detectMs + decideMs + dispatchMs

    fun summary(): String = "截屏 ${captureMs}ms｜检测 ${detectMs}ms｜决策 ${decideMs}ms｜下发 ${dispatchMs}ms｜合计 ${totalMs}ms"
}

data class ReflexStats(
    val samples: Int,
    val p50Ms: Int,
    val p95Ms: Int,
    val worstMs: Int,
    val overBudget: Long,
    val budgetMs: Long,
    val degraded: Boolean
) {
    val overBudgetRate: Double get() = if (samples <= 0) 0.0 else overBudget.toDouble() / samples

    fun summary(): String =
        "反射快通道：采样 $samples｜p50 ${p50Ms}ms｜p95 ${p95Ms}ms｜最差 ${worstMs}ms" +
            "｜预算 ${budgetMs}ms｜超时率 ${(overBudgetRate * 100).toInt()}%" +
            if (degraded) "｜已降级保帧" else ""
}

class ReflexFastPath(
    val budgetMs: Long = DEFAULT_BUDGET_MS,
    private val capacity: Int = 120,
    private val degradeStreak: Int = 3
) {

    private val lock = Any()
    private val samples = IntArray(capacity.coerceAtLeast(16))
    private var count = 0
    private var cursor = 0
    private var worst = 0
    private var overBudget = 0L
    private var streak = 0
    private var recoveryStreak = 0

    @Volatile
    var degraded: Boolean = false
        private set

    /** 记录一次反射链路耗时；返回是否在 30ms 预算内。 */
    fun record(timing: ReflexTiming): Boolean {
        val total = timing.totalMs.coerceAtLeast(0)
        synchronized(lock) {
            samples[cursor] = total
            cursor = (cursor + 1) % samples.size
            if (count < samples.size) count++
            worst = max(worst, total)
            if (total > budgetMs) {
                overBudget++
                streak++
                recoveryStreak = 0
                if (streak >= degradeStreak) degraded = true
            } else {
                streak = 0
                // 恢复必须连续三帧跑到预算一半以内，避免在临界值上反复横跳
                if (total <= budgetMs / 2) recoveryStreak++ else recoveryStreak = 0
                if (degraded && recoveryStreak >= degradeStreak) {
                    degraded = false
                    recoveryStreak = 0
                }
            }
        }
        return total <= budgetMs
    }

    fun snapshot(): ReflexStats = synchronized(lock) {
        val copy = samples.copyOf(count).also { it.sort() }
        ReflexStats(
            samples = copy.size,
            p50Ms = percentile(copy, 0.5),
            p95Ms = percentile(copy, 0.95),
            worstMs = worst,
            overBudget = overBudget,
            budgetMs = budgetMs,
            degraded = degraded
        )
    }

    fun reset() {
        synchronized(lock) {
            samples.fill(0)
            count = 0
            cursor = 0
            worst = 0
            overBudget = 0
            streak = 0
            recoveryStreak = 0
            degraded = false
        }
    }

    private fun percentile(sorted: IntArray, p: Double): Int {
        if (sorted.isEmpty()) return 0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    companion object {
        /** 硬指标：视觉反射全程 < 30ms。 */
        const val DEFAULT_BUDGET_MS = 30L
    }
}

/** 游戏布局：摇杆圆心与半径、视角区、开火键、技能槽。 */
data class GameLayout(
    val stickCenter: TouchPoint,
    val stickRadius: Float,
    val lookAnchor: TouchPoint,
    val fireButton: TouchPoint,
    val skillSlots: List<TouchPoint> = emptyList()
)

/** 一帧输入意图。dx/dy 为 -1..1 标准化量。 */
data class GameCommand(
    val stickDx: Float = 0f,
    val stickDy: Float = 0f,
    val lookDx: Float = 0f,
    val lookDy: Float = 0f,
    val fire: Boolean = false,
    val skills: List<Int> = emptyList()
) {
    val moving: Boolean get() = abs(stickDx) > 0.02f || abs(stickDy) > 0.02f
    val looking: Boolean get() = abs(lookDx) > 0.02f || abs(lookDy) > 0.02f
}

/** 组装好的反射帧：多指轨迹 + 真实通道 + 预算截止时间。 */
data class ReflexBundle(
    val gesture: HumanGesture,
    val channels: List<TouchChannel>,
    val deadlineMs: Long,
    val composedMs: Long
) {
    val pointerIds: List<Int> get() = gesture.pointerIds

    fun summary(): String =
        "反射帧：${channels.joinToString("+") { it.label }}｜${gesture.tracks.size} 指" +
            "｜组装 ${composedMs}ms｜截止 ${deadlineMs}ms"
}

/**
 * 游戏反射通道：把一帧指令组装成多指并发手势。
 *
 * 并发保证：左摇杆（0）、右视角（1）、开火（2）、技能（3/4）各自固定指位，
 * 因此三者可以在同一帧里同时按下，不存在「开火时摇杆抬起」的冲突。
 */
class GameReflexChannel(
    private val engine: HumanGestureEngine = HumanGestureEngine(),
    private val arbiter: MultiPointerArbiter = MultiPointerArbiter(),
    private val budgetMs: Long = ReflexFastPath.DEFAULT_BUDGET_MS
) {

    fun compose(
        command: GameCommand,
        layout: GameLayout,
        nowMs: Long,
        seed: Long = 0x5EED_2026_0001L
    ): ReflexBundle {
        val startedNs = System.nanoTime()
        val tracks = ArrayList<GestureTrack>()
        val channels = ArrayList<TouchChannel>()

        if (command.moving) {
            val pointerId = arbiter.acquire(TouchChannel.LEFT_STICK, nowMs)?.pointerId
                ?: TouchChannel.LEFT_STICK.pointerId
            val radius = layout.stickRadius.coerceAtLeast(24f)
            val dx = command.stickDx.coerceIn(-1f, 1f) * radius
            val dy = command.stickDy.coerceIn(-1f, 1f) * radius
            val gesture = engine.swipe(
                fromX = layout.stickCenter.x,
                fromY = layout.stickCenter.y,
                toX = layout.stickCenter.x + dx,
                toY = layout.stickCenter.y + dy,
                durationMs = STICK_FRAME_MS,
                seed = seed,
                pointerId = pointerId
            )
            tracks.add(gesture.tracks.first())
            channels.add(TouchChannel.LEFT_STICK)
        } else {
            arbiter.release(TouchChannel.LEFT_STICK)
        }

        if (command.looking) {
            val pointerId = arbiter.acquire(TouchChannel.RIGHT_LOOK, nowMs)?.pointerId
                ?: TouchChannel.RIGHT_LOOK.pointerId
            val anchor = layout.lookAnchor
            val gesture = engine.swipe(
                fromX = anchor.x,
                fromY = anchor.y,
                toX = anchor.x + command.lookDx.coerceIn(-1f, 1f) * LOOK_GAIN_PX,
                toY = anchor.y + command.lookDy.coerceIn(-1f, 1f) * LOOK_GAIN_PX,
                durationMs = LOOK_FRAME_MS,
                seed = seed + 31L,
                pointerId = pointerId
            )
            tracks.add(gesture.tracks.first())
            channels.add(TouchChannel.RIGHT_LOOK)
        } else {
            arbiter.release(TouchChannel.RIGHT_LOOK)
        }

        if (command.fire) {
            val pointerId = arbiter.acquire(TouchChannel.FIRE, nowMs)?.pointerId
                ?: TouchChannel.FIRE.pointerId
            val gesture = engine.tap(
                x = layout.fireButton.x,
                y = layout.fireButton.y,
                startMs = 0L,
                holdMs = 58L,
                seed = seed + 67L,
                pointerId = pointerId
            )
            tracks.add(gesture.tracks.first())
            channels.add(TouchChannel.FIRE)
        } else {
            arbiter.release(TouchChannel.FIRE)
        }

        command.skills.take(2).forEachIndexed { index, slot ->
            val point = layout.skillSlots.getOrNull(slot) ?: return@forEachIndexed
            val channel = if (index == 0) TouchChannel.SKILL_A else TouchChannel.SKILL_B
            val pointerId = arbiter.acquire(channel, nowMs)?.pointerId ?: channel.pointerId
            val gesture = engine.tap(
                x = point.x,
                y = point.y,
                startMs = 0L,
                holdMs = 56L,
                seed = seed + 113L * (index + 1),
                pointerId = pointerId
            )
            tracks.add(gesture.tracks.first())
            channels.add(channel)
        }

        val duration = tracks.maxOfOrNull { it.durationMs } ?: 0L
        val gesture = HumanGesture(
            kind = com.shadow.allthings.automation.GestureKind.DRAG,
            tracks = tracks,
            durationMs = duration,
            seed = seed
        )
        val composedMs = (System.nanoTime() - startedNs) / 1_000_000L
        return ReflexBundle(
            gesture = gesture,
            channels = channels,
            deadlineMs = nowMs + budgetMs,
            composedMs = composedMs
        )
    }

    /** 只按一次开火：最短链路，用于 30ms 内的纯反射。 */
    fun fireOnly(layout: GameLayout, nowMs: Long, seed: Long = 0x5EED_2026_0002L): ReflexBundle =
        compose(GameCommand(fire = true), layout, nowMs, seed)

    fun arbiterSnapshot(now: Long = System.currentTimeMillis()) = arbiter.snapshot(now)

    /** 摇杆位移到达率：真实生效距离 / 请求距离，用于确认没有「假推杆」。 */
    fun stickReach(command: GameCommand, layout: GameLayout): Float {
        val requested = hypot(command.stickDx.toDouble(), command.stickDy.toDouble()) * layout.stickRadius
        if (requested < 0.001) return 1f
        val clamped = minOf(1.0, hypot(command.stickDx.toDouble(), command.stickDy.toDouble())) * layout.stickRadius
        return (clamped / requested).toFloat().coerceIn(0f, 1f)
    }

    private companion object {
        const val STICK_FRAME_MS = 96L
        const val LOOK_FRAME_MS = 72L
        const val LOOK_GAIN_PX = 46f
    }
}
