package com.shadow.allthings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.ui.Page
import com.shadow.allthings.ui.ShadowViewModel
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 批次 G：本地性能数字门禁（JVM + Robolectric 实测，真实计时，非拍脑袋常量）。
 *
 * 覆盖：冷启动装配（ShadowRuntime / ViewModel 构造）、输入（onInputChange）、
 * 发送入口（send 同步返回）、翻页（switchPage）、滚动/投影（四页 UiState 读取）。
 * 阈值 = 2027-01-02 实测数字 × 3 以上余量（见 docs/reports/perf-budget.md），
 * 任何一项超过预算即让全量单测（以及 release_gate / omniEternalGate）变红，
 * 真机/模拟器帧时间与内存由 `:benchmark` 的 Macrobenchmark 同步采集。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PerformanceBudgetTest {

    private lateinit var app: Application
    private lateinit var runtime: ShadowRuntime
    private lateinit var vm: ShadowViewModel

    // ---- 预算（ms，总耗时）：实测基线见 docs/reports/perf-budget.md ----
    private val budgetRuntimeInit200Ms = 50.0
    private val budgetVmInit20Ms = 150.0
    private val budgetInput1000Ms = 50.0
    private val budgetSendEntry200Ms = 100.0
    private val budgetPageSwitch500Ms = 60.0
    private val budgetProjection500Ms = 100.0

    @Before
    fun setUp() {
        OmniCapabilityFabricReset.reset()
        GlobalUiStateHub.resetForTest()
        app = ApplicationProvider.getApplicationContext()
        runtime = ShadowRuntime(app)
        vm = ShadowViewModel(app, runtime)
    }

    private fun ms(block: () -> Unit): Double {
        val t0 = System.nanoTime()
        block()
        return (System.nanoTime() - t0) / 1e6
    }

    private fun measure(warmup: Int = 2, body: () -> Unit): Double {
        repeat(warmup) { body() }
        return ms(body)
    }

    @Test
    fun `本地性能数字门禁 六项指标全部在实测预算内`() {
        val runtimeInit = measure { repeat(200) { ShadowRuntime(app) } }
        val vmInit = measure { repeat(20) { ShadowViewModel(app, runtime) } }
        val input = measure {
            repeat(1000) { vm.onInputChange("性能门禁探针文本 $it") }
        }
        val sendEntry = measure {
            repeat(200) { vm.send("") }
        }
        val pageSwitch = measure {
            repeat(500) {
                vm.switchPage(Page.KNOWLEDGE)
                vm.switchPage(Page.SUBJECT)
            }
        }
        val projection = measure {
            repeat(500) {
                vm.subjectUiState
                vm.knowledgeUiState
                vm.linkUiState
                vm.arsenalUiState
            }
        }
        println(
            "PERF_BUDGET runtimeInit200=$runtimeInit vmInit20=$vmInit input1000=$input " +
                "sendEntry200=$sendEntry pageSwitch500=$pageSwitch projection500=$projection"
        )

        assertTrue("冷启动装配 200 次超预算：实测 ${"%.3f".format(runtimeInit)}ms > ${budgetRuntimeInit200Ms}ms", runtimeInit <= budgetRuntimeInit200Ms)
        assertTrue("ViewModel 装配 20 次超预算：实测 ${"%.3f".format(vmInit)}ms > ${budgetVmInit20Ms}ms", vmInit <= budgetVmInit20Ms)
        assertTrue("输入 1000 次超预算：实测 ${"%.3f".format(input)}ms > ${budgetInput1000Ms}ms", input <= budgetInput1000Ms)
        assertTrue("发送入口 200 次超预算：实测 ${"%.3f".format(sendEntry)}ms > ${budgetSendEntry200Ms}ms", sendEntry <= budgetSendEntry200Ms)
        assertTrue("翻页 500 对超预算：实测 ${"%.3f".format(pageSwitch)}ms > ${budgetPageSwitch500Ms}ms", pageSwitch <= budgetPageSwitch500Ms)
        assertTrue("UiState 投影 500 轮超预算：实测 ${"%.3f".format(projection)}ms > ${budgetProjection500Ms}ms", projection <= budgetProjection500Ms)
    }

    @Test
    fun `UiState 投影在未变化时复用同一实例 不重复分配`() {
        val s1 = vm.subjectUiState
        val s2 = vm.subjectUiState
        assertSame("subjectUiState 未变化时必须复用缓存实例", s1, s2)
        val k1 = vm.knowledgeUiState
        val k2 = vm.knowledgeUiState
        assertSame("knowledgeUiState 未变化时必须复用缓存实例", k1, k2)
        val a1 = vm.arsenalUiState
        val a2 = vm.arsenalUiState
        assertSame("arsenalUiState 未变化时必须复用缓存实例", a1, a2)
    }

    /** 探针用的能力总闸复位（与其它 Robolectric 用例一致，避免跨用例静态状态泄漏）。 */
    private object OmniCapabilityFabricReset {
        fun reset() {
            runCatching { com.shadow.allthings.omni.OmniCapabilityFabric.detachForTest() }
        }
    }
}
