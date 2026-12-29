package com.shadow.allthings

import com.shadow.allthings.script.QuickJsBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QuickJS 桥的降级契约：JVM 上装载不了 arm64 原生库，
 * 此时必须报告 available=false、不抛异常——沙箱据此回退 Rhino，脚本永远不会因此跑不了。
 */
class QuickJsBridgeTest {

    @Test
    fun run_degradesGracefullyWithoutNativeLibrary() {
        val outcome = QuickJsBridge.run("1+1", 500)
        if (!QuickJsBridge.available) {
            assertFalse("没有原生库时不能声称执行成功", outcome.ok)
            assertFalse(outcome.available)
            assertTrue(outcome.error.isNotBlank())
        }
    }

    @Test
    fun version_neverThrows() {
        assertTrue(QuickJsBridge.version().isNotBlank())
    }
}
