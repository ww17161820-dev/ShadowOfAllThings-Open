package com.shadow.allthings.core.expert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 专家中心语音/文本指令路由回归（v5.4.0-universal）。 */
class ExpertVoiceRouterTest {

    @Test
    fun openCenterCommands() {
        assertTrue(ExpertVoiceRouter.parse("打开专家中心") is ExpertVoiceCommand.OpenCenter)
        assertTrue(ExpertVoiceRouter.parse("进入万物专家中心") is ExpertVoiceCommand.OpenCenter)
    }

    @Test
    fun teamCommandPicksTeamByKeyword() {
        val eng = ExpertVoiceRouter.parse("让专家团帮我验收测试") as ExpertVoiceCommand.RunTeam
        assertEquals("team:engineering", eng.teamId)
        val sec = ExpertVoiceRouter.parse("让专家团做一次安全合规检查") as ExpertVoiceCommand.RunTeam
        assertEquals("team:security", sec.teamId)
        val plain = ExpertVoiceRouter.parse("让专家团帮我做方案") as ExpertVoiceCommand.RunTeam
        assertNull(plain.teamId)
    }

    @Test
    fun callExpertExtractsKeyword() {
        val cmd = ExpertVoiceRouter.parse("叫测试专家检查应用") as ExpertVoiceCommand.RunExpert
        assertTrue(cmd.expertKeyword.contains("测试"))
        assertEquals("叫测试专家检查应用", cmd.goal)
    }

    @Test
    fun searchExpertCommand() {
        val cmd = ExpertVoiceRouter.parse("搜索数据专家") as ExpertVoiceCommand.Search
        assertTrue(cmd.query.isNotBlank())
    }

    @Test
    fun unrelatedTextFallsBackToNormalChat() {
        assertNull(ExpertVoiceRouter.parse("今天天气怎么样"))
        assertNull(ExpertVoiceRouter.parse(""))
    }
}
