package com.shadow.allthings.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 批次 G：交互帧时间与内存实测（FrameTimingMetric / MemoryUsageMetric，仅真机/模拟器采集）。
 * 覆盖清单要求的五类交互：输入、发送、翻页、滚动、内存。
 */
@RunWith(AndroidJUnit4::class)
class InteractionBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    private fun MacrobenchmarkScope.startSubject() {
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.text("发送")), 5_000)
    }

    private fun MacrobenchmarkScope.clickPage(label: String) {
        device.findObject(By.descContains("底部导航：$label"))?.click()
        device.waitForIdle()
    }

    @Test
    fun inputTyping() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        iterations = 5,
        setupBlock = { startSubject() }
    ) {
        val field = device.findObject(By.clazz("android.widget.EditText"))
            ?: error("未找到输入框 EditText")
        field.click()
        device.executeShellCommand("input text perf_budget_probe")
        device.waitForIdle()
        device.pressBack()
        device.waitForIdle()
    }

    @Test
    fun sendMessage() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        iterations = 5,
        setupBlock = {
            startSubject()
            val field = device.findObject(By.clazz("android.widget.EditText"))
            field?.click()
            device.executeShellCommand("input text perf_probe")
            device.waitForIdle()
        }
    ) {
        val send = device.findObject(By.text("发送")) ?: error("未找到发送按钮")
        send.click()
        device.waitForIdle()
    }

    @Test
    fun pageSwitch() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        iterations = 5,
        setupBlock = { startSubject() }
    ) {
        clickPage("知识库")
        clickPage("武器库")
        clickPage("浏览器")
        clickPage("适配器")
        clickPage("我的世界")
    }

    @Test
    fun scrollList() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        iterations = 5,
        setupBlock = { startSubject() }
    ) {
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(3) {
            device.swipe(w / 2, (h * 0.70).toInt(), w / 2, (h * 0.25).toInt(), 24)
            device.waitForIdle()
        }
    }

    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun memoryUsage() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
        compilationMode = CompilationMode.Partial(),
        iterations = 5,
        setupBlock = { startSubject() }
    ) {
        repeat(2) {
            clickPage("知识库")
            clickPage("武器库")
            clickPage("我的世界")
        }
    }
}
