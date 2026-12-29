package com.shadow.allthings

import com.shadow.allthings.chatbridge.RiskGuard
import com.shadow.allthings.voice.VoiceprintLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 万能助手新增能力的纯逻辑单测：代聊刹车、声纹特征、本地摘要。 */
class UniversalAssistantTest {

    @Test
    fun risk_guard_blocks_money_and_credentials() {
        assertNotNull(RiskGuard.check("帮我转账 500 元"))
        assertNotNull(RiskGuard.check("把验证码发我"))
        assertNotNull(RiskGuard.check("发个红包"))
        assertNull(RiskGuard.check("晚上一起吃饭吗"))
        assertNull(RiskGuard.check(""))
    }

    @Test
    fun risk_guard_suggestion_is_short_and_safe() {
        val reply = RiskGuard.suggest("在吗？")
        assertTrue(reply.isNotBlank())
        assertTrue(reply.length <= 30)
        assertNull(RiskGuard.check(reply))
    }

    @Test
    fun voiceprint_features_are_normalized_and_comparable() {
        val pcm = ShortArray(16000) { (Math.sin(it / 12.0) * 8000).toInt().toShort() }
        val a = VoiceprintLock.features(pcm)
        val b = VoiceprintLock.features(pcm.copyOf())
        assertEquals(16, a.size)
        assertEquals(1.0, VoiceprintLock.cosine(a, b), 0.0001)

        val quiet = ShortArray(16000)
        val c = VoiceprintLock.features(quiet)
        assertTrue(VoiceprintLock.cosine(a, c) < 0.95)
    }

    @Test
    fun external_generation_engines_are_offline_and_local_condense_works() {
        val roots = listOf(File("src/main/java"), File("app/src/main/java"))
        assertFalse(roots.any { File(it, "com/shadow/allthings/llm/GemmaEngine.kt").exists() })
        assertFalse(roots.any { File(it, "com/shadow/allthings/llm/LlamaBridge.kt").exists() })
        assertFalse(roots.any { File(it, "com/shadow/allthings/vision/OnnxModelRunner.kt").exists() })
        val condensed = com.shadow.allthings.core.FourStageQuest.heuristicCondense(
            "应用闪退。清理缓存可解决。请先重启设备，再检查存储空间。"
        )
        assertTrue(condensed.isNotBlank())
    }
}
