package com.shadow.allthings.runtime

import com.shadow.allthings.vision.VisionBlock
import com.shadow.allthings.vision.VisionFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalExperienceLoopTest {

    private fun frame() = VisionFrame(
        width = 1000,
        height = 2000,
        blocks = listOf(
            VisionBlock("开始探索", 100, 200, 300, 260),
            VisionBlock("公屏：有人组队吗", 50, 900, 600, 950),
            VisionBlock("输入框", 100, 1700, 900, 1780),
        ),
        packageName = "任意应用",
    )

    @Test
    fun `通用看屏理解把像素换算为归一化语义锚点`() {
        val u = UniversalExperienceLoop.fromFrame(frame())
        assertEquals(3, u.anchors.size)
        assertTrue(u.anchors.all { it.nx in 0f..1f && it.ny in 0f..1f })
        assertEquals(0.2f, u.anchors[0].nx, 0.001f)
        assertEquals(0.115f, u.anchors[0].ny, 0.001f)
        assertNotNull(u.inputBox)
        assertEquals("输入框", u.inputBox?.label)
        assertTrue(u.chatMessages.any { it.contains("组队") })
    }

    @Test
    fun `三大安全底线才暂停其余全开放`() {
        assertEquals(
            setOf(UniversalExperienceLoop.Sensitive.Captcha),
            UniversalExperienceLoop.detectSensitive("请输入图形验证码"),
        )
        assertEquals(
            setOf(UniversalExperienceLoop.Sensitive.Face, UniversalExperienceLoop.Sensitive.Payment),
            UniversalExperienceLoop.detectSensitive("人脸识别后确认支付"),
        )
        assertTrue(UniversalExperienceLoop.detectSensitive("开始探索 背包 设置").isEmpty())
    }

    @Test
    fun `提示词带界面文字目标与经验不含固定脚本坐标`() {
        val u = UniversalExperienceLoop.fromFrame(frame())
        val p = UniversalExperienceLoop.buildPrompt(u, "学会这个新界面的玩法", listOf("上次点开始探索有效"))
        assertTrue(p.contains("学会这个新界面的玩法"))
        assertTrue(p.contains("开始探索"))
        assertTrue(p.contains("以往经验"))
        assertFalse(p.contains("dispatchGesture"))
        assertFalse(p.contains("(100, 200)"))
    }

    @Test
    fun `容错解析本地大脑输出`() {
        assertTrue(
            UniversalExperienceLoop.parseDecision("{\"action\":\"tap\",\"label\":\"开始探索\"}")
                is UniversalExperienceLoop.Decision.Tap,
        )
        assertTrue(
            UniversalExperienceLoop.parseDecision("毛刺 {\"say\":\"我来了\"} 尾巴")
                is UniversalExperienceLoop.Decision.Reply,
        )
        assertEquals("你好", (UniversalExperienceLoop.parseDecision("{\"action\":\"type\",\"text\":\"你好\"}") as UniversalExperienceLoop.Decision.Type).text)
        assertTrue(UniversalExperienceLoop.parseDecision("ERR|NATIVE_LIB_NOT_LOADED") is UniversalExperienceLoop.Decision.Wait)
    }

    @Test
    fun `现学现记生成可检索经验条目`() {
        val u = UniversalExperienceLoop.fromFrame(frame())
        val e = UniversalExperienceLoop.learn(u, "学会新界面", UniversalExperienceLoop.Decision.Tap("开始探索", 0.2f, 0.1f), "画面变化")
        assertTrue(e.contains("场景["))
        assertTrue(e.contains("开始探索"))
        assertTrue(e.contains("画面变化"))
    }
}
