package com.shadow.allthings.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 游戏数值/帧判定/抽卡期望必须是确定性纯函数。 */
class GameMathTest {

    @Test
    fun `帧换算毫秒`() {
        assertEquals(16.67, GameMath.frameToMs(1, 60), 0.01)
        assertEquals(0.0, GameMath.frameToMs(3, 0), 0.0001)
        assertEquals(100.0, GameMath.frameToMs(3, 30), 0.0001)
    }

    @Test
    fun `连招窗口含容错帧`() {
        // 3 帧判定 + 2 帧容错 = 5 帧 @60fps ≈ 83.3ms
        assertEquals(83.33, GameMath.comboWindowMs(60, 3, 2), 0.05)
    }

    @Test
    fun `伤害乘区相乘且减伤有上限`() {
        val plain = GameMath.damage(100.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        assertEquals(100.0, plain, 0.0001)
        val boosted = GameMath.damage(100.0, 2.0, 0.5, 0.2, 0.0, 1.0, 0.0)
        assertEquals(100.0 * 2 * 1.5 * 1.2, boosted, 0.0001)
        // 防御极高时减伤封顶 95%，仍有 5% 伤害
        val tanky = GameMath.damage(100.0, 1.0, 0.0, 0.0, 0.0, 1.0, 1_000_000_000.0)
        assertEquals(5.0, tanky, 0.01)
    }

    @Test
    fun `暴击区按期望计算`() {
        val d = GameMath.damage(100.0, 1.0, 0.0, 0.0, 0.5, 1.0, 0.0)
        assertEquals(150.0, d, 0.0001)
    }

    @Test
    fun `等效生命随防御提升`() {
        assertEquals(1000.0, GameMath.effectiveHp(1000.0, 0.0), 0.0001)
        assertTrue(GameMath.effectiveHp(1000.0, 1000.0) > 1900.0)
    }

    @Test
    fun `抽卡期望与硬保底`() {
        assertEquals(100.0, GameMath.gachaExpectedPulls(0.01), 0.0001)
        assertTrue(GameMath.gachaExpectedPulls(0.0).isInfinite())
        assertEquals(180, GameMath.gachaWorstCasePulls(180))
        assertEquals(1, GameMath.gachaWorstCasePulls(0))
        assertEquals(200.0, GameMath.gachaExpectedCost(0.01, 2.0), 0.0001)
    }
}
