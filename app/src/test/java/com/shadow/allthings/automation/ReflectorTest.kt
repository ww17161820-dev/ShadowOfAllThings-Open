package com.shadow.allthings.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 失败回读自评：判定要确定，诊断要能指导下一步。 */
class ReflectorTest {

    @Test
    fun verdictFromDetail() {
        assertEquals(Reflector.Verdict.NO_ACCESSIBILITY, Reflector.verdictOf("无障碍服务未开启"))
        assertEquals(Reflector.Verdict.STILL_ON_SAME_PAGE, Reflector.verdictOf("假成功：界面没有任何变化"))
        assertEquals(Reflector.Verdict.TARGET_MISSING, Reflector.verdictOf("找不到按钮"))
        assertEquals(Reflector.Verdict.UNKNOWN, Reflector.verdictOf("超时"))
    }

    @Test
    fun diagnoseContainsGoalStepAndAdvice() {
        val text = Reflector.diagnose(
            goal = "打开微信发消息",
            stepLabel = "TAP_TEXT 搜索",
            detail = "假成功：界面没有任何变化",
            outline = "[1] 微信\n[2] 通讯录"
        )
        assertTrue(text.contains("界面没变"))
        assertTrue(text.contains("打开微信发消息"))
        assertTrue(text.contains("TAP_TEXT"))
        assertTrue(text.contains("视觉 OCR"))
        assertTrue(text.contains("[1] 微信"))
    }

    @Test
    fun environmentFailureNotRecordedAsSkillDefect() {
        assertFalse(Reflector.worthRecording(Reflector.Verdict.NO_ACCESSIBILITY))
        assertTrue(Reflector.worthRecording(Reflector.Verdict.TARGET_MISSING))
    }

    @Test
    fun emptyOutlineStillProducesDiagnosis() {
        val text = Reflector.diagnose("目标", "步骤", "找不到控件", "")
        assertTrue(text.contains("目标控件不存在"))
        assertFalse(text.contains("屏幕："))
    }
}
