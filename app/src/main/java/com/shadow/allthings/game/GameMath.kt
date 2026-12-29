package com.shadow.allthings.game

/**
 * 游戏底层数值 / 帧判定 / 抽卡期望的纯函数实现。
 *
 * 对应知识库【游戏策略】里的六大核心系统之 ①②③：
 *  ① 战斗帧判定：帧 → 毫秒换算与连招窗口；
 *  ② 数值乘区：伤害公式与等效生命；
 *  ③ 抽卡期望：几何分布期望与硬保底最坏情况。
 * 纯函数，便于单测与跨端复用；不依赖 Android。
 */
object GameMath {

    /** 帧数换算成毫秒：60fps 下 1 帧 ≈ 16.67ms。 */
    fun frameToMs(frames: Int, fps: Int): Double =
        if (fps <= 0 || frames <= 0) 0.0 else frames * 1000.0 / fps

    /** 连招窗口（毫秒）：判定帧窗口 + 容错帧。 */
    fun comboWindowMs(fps: Int, activeFrames: Int, toleranceFrames: Int = 2): Double =
        frameToMs(activeFrames.coerceAtLeast(1) + toleranceFrames.coerceAtLeast(0), fps)

    /**
     * 通用伤害：基础 × 技能倍率 × 攻击乘区 × 增伤乘区 × 暴击区 × (1-减伤) × 易伤区。
     * 同乘区内相加、乘区之间相乘；减伤按 防御/(防御+K) 计算。
     */
    fun damage(
        base: Double,
        skillMultiplier: Double,
        atkBonus: Double,
        dmgBonus: Double,
        critRate: Double,
        critDamage: Double,
        defense: Double,
        defenseK: Double = 1000.0,
        vulnerability: Double = 0.0
    ): Double {
        if (base <= 0.0 || skillMultiplier <= 0.0) return 0.0
        val mitigation = mitigation(defense, defenseK)
        val crit = 1.0 + critRate.coerceIn(0.0, 1.0) * critDamage.coerceAtLeast(0.0)
        return (base * skillMultiplier * (1.0 + atkBonus.coerceAtLeast(-0.9)) *
            (1.0 + dmgBonus.coerceAtLeast(-0.9)) * crit * (1.0 - mitigation) *
            (1.0 + vulnerability.coerceAtLeast(-0.9))).coerceAtLeast(0.0)
    }

    /** 防御减伤比例，上限 95%，避免出现 0 伤害。 */
    fun mitigation(defense: Double, defenseK: Double = 1000.0): Double {
        if (defense <= 0.0) return 0.0
        val k = if (defenseK <= 0.0) 1000.0 else defenseK
        return (defense / (defense + k)).coerceIn(0.0, 0.95)
    }

    /** 等效生命：HP / (1-减伤)，用于比较生存配装。 */
    fun effectiveHp(hp: Double, defense: Double, defenseK: Double = 1000.0): Double {
        if (hp <= 0.0) return 0.0
        return hp / (1.0 - mitigation(defense, defenseK))
    }

    /** 单抽命中概率 p 的几何分布期望抽数 = 1/p。 */
    fun gachaExpectedPulls(p: Double): Double =
        if (p <= 0.0) Double.POSITIVE_INFINITY else 1.0 / p

    /** 期望支出 = 期望抽数 × 单抽成本。 */
    fun gachaExpectedCost(p: Double, costPerPull: Double): Double {
        val pulls = gachaExpectedPulls(p)
        return if (pulls.isInfinite()) Double.POSITIVE_INFINITY else pulls * costPerPull.coerceAtLeast(0.0)
    }

    /** 硬保底最坏情况抽数。 */
    fun gachaWorstCasePulls(hardPity: Int): Int = hardPity.coerceAtLeast(1)
}
