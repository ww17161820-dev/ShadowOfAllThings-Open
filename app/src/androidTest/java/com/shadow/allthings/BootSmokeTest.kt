package com.shadow.allthings

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.diagnostics.ErrorCenter
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.security.LocalApprovalBroker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * v1.16.8-ultra 真机冒烟测试骨架（androidTest，需模拟器/真机执行）：
 * 只验证安装后的基础启动面、开关持久化、错误收敛与外部确认代理。
 */
@RunWith(AndroidJUnit4::class)
class BootSmokeTest {

    private fun context(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun appContextAndCapabilityRegistryReady() {
        val ctx = context()
        assertEquals("com.shadow.allthings", ctx.packageName)
        assertTrue(CapabilityRegistry.all.size >= 34)
        CapabilityGuard.attach(ctx)
        CapabilityGuard.override("cross_device", true)
        assertTrue(CapabilityGuard.isOn("cross_device"))
        CapabilityGuard.override("cross_device", false)
        assertFalse(CapabilityGuard.isOn("cross_device"))
        CapabilityGuard.override("cross_device", null)
    }

    @Test
    fun onlyThreeHighRiskCategoriesNeedConfirm() {
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("帮我转账 100 元"))
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("清空数据库"))
        assertEquals(HighRiskKind.UNSIGNED_LOWLEVEL, HighRiskPolicy.classify("未签名强行接入底层"))
        assertTrue(HighRiskPolicy.classify("打开设置") == null)
        assertTrue(HighRiskPolicy.classify("截屏") == null)
    }

    @Test
    fun errorCenterCapturesSwallowedFailure() {
        ErrorCenter.clearForTest()
        val value = ErrorCenter.runCatching("androidTest") { error("smoke") }.getOrDefault(-1)
        assertEquals(-1, value)
        val latest = ErrorCenter.latest(1)
        assertTrue(latest.isNotEmpty())
        assertEquals("androidTest", latest.first().category)
    }

    @Test
    fun localApprovalBrokerRequiresLocalApproval() {
        LocalApprovalBroker.resetForTest()
        runBlocking {
            LocalApprovalBroker.timeoutMs = 2000
            launch {
                delay(150)
                val pending = LocalApprovalBroker.pending.value
                assertNotNull(pending)
                LocalApprovalBroker.approve(pending!!.id)
            }
            val approved = LocalApprovalBroker.request("androidTest", HighRiskKind.FUNDS_TRANSFER, "远程转账")
            assertTrue(approved)
        }
        LocalApprovalBroker.resetForTest()
    }
}
