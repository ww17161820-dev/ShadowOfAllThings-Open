package com.shadow.allthings.digital

import com.shadow.allthings.life.MemoryLayer

/** 生理节律相位：由电量、温度、充电、网络等身体读数统一推导。 */
enum class RhythmPhase(val label: String) {
    MORNING_REFLECTION("晨间反思"),
    NIGHT_REFLECTION("夜间反思"),
    CHARGING("充电回血"),
    POWER_SAVE("省电疲惫"),
    THERMAL_THROTTLE("高温降载"),
    NORMAL("平稳待机")
}

/**
 * 一次生命节律读数：驱动 DigitalLifeCore 动画快慢、首页生命舱文案与一句话心声。
 * 纯数据，不依赖 Android 类型，可直接 JVM 单测。
 */
data class RhythmReading(
    val phase: RhythmPhase,
    val label: String,
    val voiceLine: String,
    val fatigue: Boolean,
    val throttleLoad: Boolean,
    val reflectionDue: Boolean,
    val reflectionBrief: String,
    val pulsePeriodMs: Int,
    val at: Long
) {
    fun summary(): String = buildString {
        append(label)
        append(" · ").append(voiceLine)
        if (reflectionBrief.isNotBlank()) append(" · ").append(reflectionBrief)
    }
}

/**
 * 数字生命生理节律引擎：
 *  - 低电量（≤15% 且未充电）→ 省电疲惫态，降低刷新频率；
 *  - 高温（thermalStatus ≥ 4）→ 自动降载，优先保命与关键任务；
 *  - 充电瞬间按本地时段触发晨间/夜间记忆反思与简报；
 *  - 其余时间平稳待机。全部规则确定性、可测、离线。
 */
object LifeRhythm {

    fun derive(
        body: BodySnapshot,
        hourOfDay: Int,
        previousCharging: Boolean = false,
        now: Long = System.currentTimeMillis(),
        recentMemories: List<String> = emptyList(),
        memoryCounts: Map<MemoryLayer, Int> = emptyMap()
    ): RhythmReading {
        val hour = ((hourOfDay % 24) + 24) % 24
        val chargingStarted = body.charging && !previousCharging
        val thermal = body.thermalStatus >= 4
        val lowBattery = body.batteryPercent <= 15 && !body.charging
        val fatigue = thermal || lowBattery || (body.availableMemMb in 1..220)

        // 1) 高温优先降载
        if (thermal) {
            return RhythmReading(
                phase = RhythmPhase.THERMAL_THROTTLE,
                label = RhythmPhase.THERMAL_THROTTLE.label,
                voiceLine = "机身温度偏高，我先降载降温，只保留关键任务。",
                fatigue = true,
                throttleLoad = true,
                reflectionDue = false,
                reflectionBrief = "",
                pulsePeriodMs = 4200,
                at = now
            )
        }

        // 2) 低电量且未充电 → 省电疲惫态
        if (lowBattery) {
            return RhythmReading(
                phase = RhythmPhase.POWER_SAVE,
                label = RhythmPhase.POWER_SAVE.label,
                voiceLine = "电量只剩 ${body.batteryPercent}%，我进入省电疲惫态，少看少说。",
                fatigue = true,
                throttleLoad = true,
                reflectionDue = false,
                reflectionBrief = "",
                pulsePeriodMs = 5200,
                at = now
            )
        }

        // 3) 充电时触发晨间/夜间反思与简报（进入充电瞬间产生反思，充电中保持回血态）
        if (body.charging) {
            val phase = when {
                chargingStarted && hour in 5..10 -> RhythmPhase.MORNING_REFLECTION
                chargingStarted && (hour >= 21 || hour < 5) -> RhythmPhase.NIGHT_REFLECTION
                hour in 5..10 -> RhythmPhase.MORNING_REFLECTION
                hour >= 21 || hour < 5 -> RhythmPhase.NIGHT_REFLECTION
                else -> RhythmPhase.CHARGING
            }
            val brief = when (phase) {
                RhythmPhase.MORNING_REFLECTION -> morningBrief(body, recentMemories, memoryCounts)
                RhythmPhase.NIGHT_REFLECTION -> nightBrief(body, recentMemories, memoryCounts)
                else -> "充电中（${body.batteryPercent}%）：能量回补，保持轻量待命。"
            }
            val voice = when (phase) {
                RhythmPhase.MORNING_REFLECTION -> "早上好，充电时我整理完记忆，先给你今天的第一份简报。"
                RhythmPhase.NIGHT_REFLECTION -> "夜里充电了，我把今天的记忆归档，做一次反思再休息。"
                else -> "正在充电 ${body.batteryPercent}%，身体回血中。"
            }
            return RhythmReading(
                phase = phase,
                label = phase.label,
                voiceLine = voice,
                fatigue = fatigue,
                throttleLoad = false,
                reflectionDue = chargingStarted && (phase == RhythmPhase.MORNING_REFLECTION || phase == RhythmPhase.NIGHT_REFLECTION),
                reflectionBrief = brief,
                pulsePeriodMs = 3000,
                at = now
            )
        }

        // 4) 平稳待机
        val voice = when {
            !body.online -> "当前离线，本地记忆与技能仍可用，我先守住本机。"
            body.availableMemMb in 1..220 -> "可用内存偏紧，我正在收敛后台任务。"
            else -> "平稳待机中，电量 ${body.batteryPercent}%，随时听你说话。"
        }
        return RhythmReading(
            phase = RhythmPhase.NORMAL,
            label = RhythmPhase.NORMAL.label,
            voiceLine = voice,
            fatigue = fatigue,
            throttleLoad = false,
            reflectionDue = false,
            reflectionBrief = "",
            pulsePeriodMs = if (body.fatigued) 4600 else 3800,
            at = now
        )
    }

    private fun morningBrief(
        body: BodySnapshot,
        recentMemories: List<String>,
        counts: Map<MemoryLayer, Int>
    ): String {
        val total = counts.values.sum()
        val memoryLine = when {
            recentMemories.isNotEmpty() -> "最近记忆：" + recentMemories.takeLast(3).joinToString("；") { it.take(24) }
            total > 0 -> "已沉淀 $total 条记忆（工作 ${counts[MemoryLayer.WORKING] ?: 0} / 情景 ${counts[MemoryLayer.EPISODIC] ?: 0} / 语义 ${counts[MemoryLayer.SEMANTIC] ?: 0}）"
            else -> "暂无新的记忆条目，先记下今天最值得记住的一件事。"
        }
        return "晨间反思：电量 ${body.batteryPercent}%、充电中、" +
            (if (body.online) "在线" else "离线") + "。$memoryLine。今天先定三件最重要的事。"
    }

    private fun nightBrief(
        body: BodySnapshot,
        recentMemories: List<String>,
        counts: Map<MemoryLayer, Int>
    ): String {
        val total = counts.values.sum()
        val memoryLine = when {
            recentMemories.isNotEmpty() -> "今日回顾：" + recentMemories.takeLast(3).joinToString("；") { it.take(24) }
            total > 0 -> "今日共沉淀 $total 条记忆（情景 ${counts[MemoryLayer.EPISODIC] ?: 0} / 语义 ${counts[MemoryLayer.SEMANTIC] ?: 0}）"
            else -> "今天没有新增记忆，明天想继续哪件事？"
        }
        return "夜间反思：电量 ${body.batteryPercent}%、充电中，身体在回血。$memoryLine。把未完成与担心写进明日清单，安心休息。"
    }
}
