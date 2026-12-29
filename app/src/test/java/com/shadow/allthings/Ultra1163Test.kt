package com.shadow.allthings

import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.core.EphemeralScratchpad
import com.shadow.allthings.core.FourStageQuest
import com.shadow.allthings.core.Redactor
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.skill.CrossDeviceSkillAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.16.3-ultra 新增：脱敏、用完即焚、能力卡注册完整性、七家云端通道与远程适配。 */
class Ultra1163Test {

    @Test fun `Redactor脱敏手机号身份证邮箱密码与地址`() {
        val raw = "电话 13800138000，身份证 110105199003071234，邮箱 test@example.com，" +
            "密码：abc12345，地址：北京市朝阳区某路1号"
        val safe = Redactor.redact(raw)
        assertFalse(safe.contains("13800138000"))
        assertFalse(safe.contains("110105199003071234"))
        assertFalse(safe.contains("test@example.com"))
        assertFalse(safe.contains("abc12345"))
        assertFalse(safe.contains("北京市朝阳区某路1号"))
        assertTrue(safe.contains("[手机号]"))
        assertTrue(safe.contains("[身份证]"))
        assertTrue(safe.contains("[邮箱]"))
        assertTrue(Redactor.containsSensitive(raw))
    }

    @Test fun `Redactor普通求知问题原样保留`() {
        val q = "为什么天空是蓝色的？请解释瑞利散射与大气层的关系"
        assertEquals(q, Redactor.redact(q))
        assertFalse(Redactor.containsSensitive(q))
    }

    @Test fun `Redactor验证码语境脱敏六位数字`() {
        val safe = Redactor.redact("您的验证码是 482913，请勿泄露")
        assertFalse(safe.contains("482913"))
        assertTrue(safe.contains("[验证码]") || safe.contains("[已脱敏]"))
    }

    @Test fun `用完即焚临时区会话结束即销毁`() {
        EphemeralScratchpad.destroySession()
        EphemeralScratchpad.add("user", "今天天气怎么样")
        EphemeralScratchpad.add("shadow", "今天晴转多云")
        assertEquals(2, EphemeralScratchpad.size())
        val before = EphemeralScratchpad.destroyedCount
        EphemeralScratchpad.destroySession()
        assertEquals(0, EphemeralScratchpad.size())
        assertTrue(EphemeralScratchpad.destroyedCount >= before + 2)
    }

    @Test fun `能力卡共35张且ID唯一`() {
        val ids = CapabilityRegistry.all.map { it.id }
        assertEquals(35, ids.size)
        assertEquals(35, ids.toSet().size)
        assertTrue(ids.containsAll(
            listOf(
                "a11y_screen", "vision_ocr", "voice_dialog", "ro_mirror", "skill_exec",
                "assistant_hub", "builtin_browser", "web_skills", "career_sop", "workflow_auto",
                "device_link", "script_sandbox", "local_llm", "icon_fingerprint", "optical_flow",
                "roi_tracker", "bezier_gesture", "ime_inject", "bluetooth_hid", "causal_sandbox",
                "cross_app_memory", "notification_brain", "desktop_adapter", "skill_tournament",
                "cross_device", "sensor_whisper"
            )
        ))
    }

    @Test fun `能力卡开关默认按注册表默认值生效`() {
        CapabilityGuard.override("__probe_switch__", null)
        assertTrue(CapabilityGuard.on("__probe_switch__", true))
        assertFalse(CapabilityGuard.on("__probe_switch__", false))
        CapabilityGuard.override("__probe_switch__", false)
        assertFalse(CapabilityGuard.isOn("__probe_switch__"))
        CapabilityGuard.override("__probe_switch__", true)
        assertTrue(CapabilityGuard.isOn("__probe_switch__"))
        CapabilityGuard.override("__probe_switch__", null)
        assertTrue(CapabilityGuard.isOn("__probe_switch__"))
    }

    @Test fun `四阶求知外部云端网页AI通道已下线`() {
        val cloudFiles = listOf(
            java.io.File("src/main/java/com/shadow/allthings/core/CloudAiWebRunner.kt"),
            java.io.File("src/main/java/com/shadow/allthings/llm/CloudSlot.kt"),
            java.io.File("app/src/main/java/com/shadow/allthings/core/CloudAiWebRunner.kt"),
            java.io.File("app/src/main/java/com/shadow/allthings/llm/CloudSlot.kt")
        )
        assertTrue(cloudFiles.none { it.exists() })
        val src = java.io.File("src/main/java/com/shadow/allthings/core/FourStageQuest.kt").readText()
        assertFalse(src.contains("CloudAiWebRunner"))
        assertFalse(src.contains("cloudProviders"))
    }

    @Test fun `四阶求知摘要卡片提取真实DOM片段`() {
        val html = "<div class=\"IZ6rdc\">量子计算利用量子比特的叠加与纠缠进行并行计算。</div>" +
            "<div class=\"VwiC3b\">普通结果片段不应优先。</div>"
        val card = FourStageQuest.extractAiSummaryCard(html)
        assertTrue(card.contains("量子比特"))
        assertEquals(4, FourStageQuest().planOnly("编译原理学习路线").size)
    }

    @Test fun `高危确认严格只覆盖三类`() {
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("扫码付款给商家"))
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("删除全部数据"))
        assertEquals(HighRiskKind.UNSIGNED_LOWLEVEL, HighRiskPolicy.classify("未签名强行接入底层"))
        assertTrue(HighRiskKind.entries.size == 3)
        assertFalse(HighRiskPolicy.requiresConfirm("打开浏览器搜索资料"))
        assertFalse(HighRiskPolicy.requiresConfirm("发消息给张三今晚吃饭"))
    }

    @Test fun `跨端适配把远程动作如实序列化`() {
        val actions = CrossDeviceSkillAdapter.adapt(listOf(
            ActionStep(ActionType.TAP_TEXT, target = "提交"),
            ActionStep(ActionType.INPUT_TEXT, target = "备注", value = "hello"),
            ActionStep(ActionType.SCRIPT, value = "print(1)")
        ))
        assertEquals(listOf("CLICK_TEXT", "TYPE_TEXT", "SHELL_PYTHON"), actions.map { it.kind })
        val lines = CrossDeviceSkillAdapter.toJsonLines(actions)
        assertTrue(lines.contains("SHELL_PYTHON"))
        assertNotNull(actions.firstOrNull { it.kind == "TYPE_TEXT" })
    }
}
