package com.shadow.allthings

import com.shadow.allthings.diagnostics.TraceLog
import com.shadow.allthings.game.GamePlanParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDiagnosticsTest {

    @Test
    fun `解析多场景挂机计划`() {
        val plan = GamePlanParser.parse(
            """
            场景=主界面
            关键词=开始,主线
            图标=start_btn
            动作=tap:开始游戏|wait:1200
            ---
            场景=战斗
            关键词=自动,攻击
            动作=img:attack_btn|wait:800
            """.trimIndent(),
            goalScene = "战斗",
            maxRounds = 30
        )
        assertEquals(2, plan.scenes.size)
        assertEquals("主界面", plan.scenes[0].name)
        assertEquals(listOf("开始", "主线"), plan.scenes[0].keywords)
        assertEquals(listOf("start_btn"), plan.scenes[0].templates)
        assertEquals(listOf("tap:开始游戏", "wait:1200"), plan.scenes[0].actions)
        assertEquals("战斗", plan.goalScene)
        assertEquals(30, plan.maxRounds)
    }

    @Test
    fun `空文本不产生场景`() {
        val plan = GamePlanParser.parse("", "", 10)
        assertTrue(plan.scenes.isEmpty())
    }

    @Test
    fun `诊断轨迹脱敏密钥与邮箱`() {
        val text = "api_key=sk-abcdefghijklmnop token: 1234567890abcdef user@example.com 13812345678"
        val masked = TraceLog.redact(text)
        assertTrue(masked.contains("***"))
        assertTrue(!masked.contains("sk-abcdefghijklmnop"))
        assertTrue(!masked.contains("user@example.com"))
        assertTrue(!masked.contains("13812345678"))
    }

    @Test
    fun `操作轨迹只保留最近上限`() {
        TraceLog.clear()
        repeat(400) { TraceLog.add("test", "第 $it 步") }
        assertEquals(240, TraceLog.dump().size)
        assertTrue(TraceLog.dump().last().contains("399"))
    }
}
