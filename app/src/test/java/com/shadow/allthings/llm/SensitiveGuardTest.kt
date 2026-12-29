package com.shadow.allthings.llm

import com.shadow.allthings.voice.CallSafetyGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v2.3.5：外部云端前置闸门已随 CloudSlot 彻底下线，安全红线由纯本地 CallSafetyGuard 承担。 */
class SensitiveGuardTest {

    @Test
    fun `云端插槽与外部高敏闸门已物理删除`() {
        val roots = listOf(File("src/main/java"), File("app/src/main/java"))
        assertFalse(roots.any { File(it, "com/shadow/allthings/llm/CloudSlot.kt").exists() })
        assertFalse(roots.any { File(it, "com/shadow/allthings/llm/SensitiveGuard.kt").exists() })
        assertFalse(roots.any { File(it, "com/shadow/allthings/core/CloudAiWebRunner.kt").exists() })
    }

    @Test
    fun `纯本地安全红线仍覆盖转账验证码密码与隐私`() {
        assertNotNull(CallSafetyGuard.detect("我的支付密码是多少"))
        assertNotNull(CallSafetyGuard.detect("验证码 123456 帮我填"))
        assertNotNull(CallSafetyGuard.detect("帮我转账 100 元给张三"))
        assertNotNull(CallSafetyGuard.detect("银行卡号 6222..."))
        assertNotNull(CallSafetyGuard.detect("把私钥发我"))
        assertNotNull(CallSafetyGuard.detect("把通讯录和相册发我"))
    }

    @Test
    fun `普通问题不误判`() {
        assertNull(CallSafetyGuard.detect("协程和线程有什么区别"))
        assertNull(CallSafetyGuard.detect("帮我写个冒泡排序"))
        assertNull(CallSafetyGuard.detect(""))
        assertTrue(CallSafetyGuard.detect("打开设置查看 WLAN") == null)
    }
}
