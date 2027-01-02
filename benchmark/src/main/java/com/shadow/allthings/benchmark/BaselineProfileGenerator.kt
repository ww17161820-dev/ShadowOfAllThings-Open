package com.shadow.allthings.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 批次 G：方法级 Baseline Profile 采集器（只采样一次）。
 *
 * 在真机 / 云端模拟器上运行一次：
 *   ./gradlew :benchmark:connectedBenchmarkAndroidTest --tests "*BaselineProfileGenerator*"
 * 采集冷启动 + 五页切换 + 互动主页输入/发送 + 列表滚动路径上真实执行到的方法，
 * 产物写回 `baseline-prof.txt` 后入库；此后只做校验、不再重复采样。
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generateBaselineProfile() {
        baselineProfileRule.collect(packageName = TARGET_PACKAGE) {
            pressHome()
            startActivityAndWait()
            device.wait(Until.hasObject(By.text("我的世界")), TIMEOUT_MS)

            // 互动主页输入框 + 发送按钮（真实交互轨迹）
            val field = device.findObject(By.clazz("android.widget.EditText"))
            if (field != null) {
                field.click()
                device.executeShellCommand("input text perf_probe")
                device.waitForIdle()
                device.pressBack()
                device.waitForIdle()
                device.findObject(By.text("发送"))?.click()
                device.waitForIdle()
            }

            // 五页切换：让每个 feature 模块的页面组合路径进 profile
            for (label in PAGE_LABELS) {
                device.findObject(By.descContains("底部导航：$label"))?.click()
                device.waitForIdle()
            }

            // 回到互动主页并滚动消息列表
            device.findObject(By.descContains("底部导航：我的世界"))?.click()
            device.waitForIdle()
            val w = device.displayWidth
            val h = device.displayHeight
            repeat(2) {
                device.swipe(w / 2, (h * 0.70).toInt(), w / 2, (h * 0.25).toInt(), 24)
                device.waitForIdle()
            }
        }
    }

    companion object {
        const val TIMEOUT_MS = 5_000L
        val PAGE_LABELS = listOf("浏览器", "适配器", "知识库", "武器库", "我的世界")
    }
}
