package com.shadow.allthings

import android.Manifest
import android.app.Activity
import androidx.test.core.app.ApplicationProvider
import com.shadow.allthings.ui.MainActivity
import com.shadow.allthings.ui.ShadowViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 真机曾反复闪退：IllegalArgumentException: Can only use lower 16 bits for requestCode
 * （体检卡「一键修权限」→ 动态递增编号超 16 位）。
 * 这里锁死三件事：编号必须在低 16 位、安全罩永不抛异常、体检按钮链路必须把权限交出去。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PermissionRequestSafetyTest {

    @Test
    fun requestCodes_allStayInsideLower16Bits() {
        val codes = listOf(
            MainActivity.REQ_SCREEN_CAPTURE,
            MainActivity.REQ_AUDIO,
            MainActivity.REQ_BATCH,
            MainActivity.REQ_BLE,
            MainActivity.REQ_OVERLAY,
            MainActivity.REQ_HOME_ROLE,
            MainActivity.REQ_NOTIFICATION
        )
        codes.forEach { code ->
            assertTrue("requestCode=$code 必须落在低 16 位内", code in 0..0xFFFF)
        }
        assertEquals("批量权限必须固定低位 1001，不允许动态递增", 1001, MainActivity.REQ_BATCH)
    }

    @Test
    fun safeRequest_neverThrows_evenForOutOfRangeCode() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ok = MainActivity.requestPermissionsSafely(
            activity,
            MainActivity.REQ_BATCH,
            arrayOf(Manifest.permission.CAMERA)
        )
        assertTrue("固定低位编号必须正常发起", ok)
        // 人为喂一个超大编号：安全罩必须吞掉系统异常并平滑跳应用详情页，而不是闪退
        MainActivity.requestPermissionsSafely(
            activity,
            Int.MAX_VALUE,
            arrayOf(Manifest.permission.CAMERA)
        )
    }

    @Test
    fun anatomyPermissionButton_alwaysHandsPermissionsToActivity() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = ShadowViewModel(app, com.shadow.allthings.core.ShadowRuntime(app))
        var received: Array<String>? = null
        vm.requestPermissionBatch = { received = it }
        val count = vm.requestAllRuntimePermissionsOnce()
        assertTrue("权限申请数量不能为负", count >= 0)
        if (count > 0) {
            assertTrue("批量权限必须交给 Activity 发起，不能空转", !received.isNullOrEmpty())
        }
    }
}
