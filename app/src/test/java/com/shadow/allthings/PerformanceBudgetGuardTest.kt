package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 G：性能数字门禁与 Baseline Profile 的结构守卫。
 *
 * 卡住三件事：
 *  1. `baseline-prof.txt` 必须是当前模块结构下真实存在的类/方法（不得残留 F4 迁移前的 AppGraph / ui.pages.*）；
 *  2. `:benchmark` 模块（Macrobenchmark + BaselineProfileRule）必须存在且覆盖清单要求的六类指标；
 *  3. 本地数字门禁 `PerformanceBudgetTest` 的阈值必须与实测报告 `docs/reports/perf-budget.md` 对得上。
 */
class PerformanceBudgetGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    @Test
    fun `Baseline Profile 必须对应当前模块结构且无失效条目`() {
        val prof = read("app/src/main/baseline-prof.txt")
        val lines = prof.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue("Baseline Profile 必须包含类级与方法级条目", lines.any { it.contains("->") })
        // 语法守卫：AGP 的 expandReleaseArtProfileWildcards 要求「类规则不得带 HSP 标志」，写错一次就会让 release 构建失败
        for (line in lines) {
            if (line.contains("->")) {
                assertTrue("方法规则格式非法：$line", line.matches(Regex("^[HSP]*L[^;]+;->.+$")))
            } else {
                assertTrue("类规则不得带 H/S/P 标志：$line", line.matches(Regex("^L[^;]+;$")))
            }
        }
        for (dead in listOf(
            "Lcom/shadow/allthings/core/AppGraph;",
            "Lcom/shadow/allthings/ui/pages/SubjectScreenKt;",
            "Lcom/shadow/allthings/ui/pages/ArsenalScreenKt;",
            "Lcom/shadow/allthings/ui/pages/LinkScreenKt;",
            "Lcom/shadow/allthings/ui/pages/KnowledgeScreenKt;",
            "Lcom/shadow/allthings/ui/pages/BrowserScreenKt;"
        )) {
            assertFalse("Baseline Profile 不得残留已删类：$dead", prof.contains(dead))
        }
        for (must in listOf(
            "Lcom/shadow/allthings/ui/MainActivity;",
            "Lcom/shadow/allthings/ui/MainActivity;->onCreate(Landroid/os/Bundle;)V",
            "Lcom/shadow/allthings/ui/ShadowViewModel;",
            "Lcom/shadow/allthings/ui/ShadowViewModel;-><init>(Landroid/app/Application;Lcom/shadow/allthings/core/ShadowRuntime;)V",
            "Lcom/shadow/feature/subject/SubjectScreenKt;",
            "Lcom/shadow/feature/arsenal/ArsenalScreenKt;",
            "Lcom/shadow/allthings/ui/controllers/SubjectPageController;",
            "Lcom/shadow/allthings/ui/controllers/ArsenalPageController;",
            "Lcom/shadow/allthings/ui/controllers/KnowledgePageController;",
            "Lcom/shadow/allthings/ui/controllers/LinkPageController;"
        )) {
            assertTrue("Baseline Profile 必须覆盖热路径：$must", prof.contains(must))
        }
    }

    @Test
    fun `Macrobenchmark 模块必须存在并覆盖冷启动输入发送翻页滚动内存六项`() {
        val settings = read("settings.gradle.kts")
        assertTrue("settings 必须注册 :benchmark", settings.contains("include(\":benchmark\")"))
        val gradle = read("benchmark/build.gradle.kts")
        assertTrue("benchmark 必须是 com.android.test 模块", gradle.contains("id(\"com.android.test\")"))
        assertTrue("benchmark 必须 target :app", gradle.contains("targetProjectPath = \":app\""))
        assertTrue("必须引 macrobenchmark junit4", gradle.contains("androidx.benchmark:benchmark-macro-junit4"))
        assertTrue("必须引 uiautomator", gradle.contains("androidx.test.uiautomator:uiautomator"))

        val gen = read("benchmark/src/main/java/com/shadow/allthings/benchmark/BaselineProfileGenerator.kt")
        assertTrue("必须有 BaselineProfileRule 采集器", gen.contains("BaselineProfileRule()") && gen.contains("baselineProfileRule.collect("))
        assertTrue("采集路径必须覆盖五个页面", listOf("浏览器", "适配器", "知识库", "武器库", "我的世界").all { gen.contains(it) })

        val startup = read("benchmark/src/main/java/com/shadow/allthings/benchmark/StartupBenchmark.kt")
        assertTrue("冷启动必须用 StartupTimingMetric", startup.contains("StartupTimingMetric()"))
        assertTrue("必须区分冷启动 COLD", startup.contains("StartupMode.COLD"))
        assertTrue("必须区分温启动 WARM", startup.contains("StartupMode.WARM"))

        val inter = read("benchmark/src/main/java/com/shadow/allthings/benchmark/InteractionBenchmark.kt")
        for (metric in listOf(
            "FrameTimingMetric()", "MemoryUsageMetric(MemoryUsageMetric.Mode.Max)"
        )) {
            assertTrue("交互基准必须用 $metric", inter.contains(metric))
        }
        for (case in listOf("fun inputTyping()", "fun sendMessage()", "fun pageSwitch()", "fun scrollList()", "fun memoryUsage()")) {
            assertTrue("交互基准必须覆盖 $case", inter.contains(case))
        }
    }

    @Test
    fun `设备侧采样工作流必须只在手动触发且能回收 Baseline Profile`() {
        val wf = read(".github/workflows/perf-sample.yml")
        assertTrue("采样工作流必须只允许 workflow_dispatch 触发", wf.contains("workflow_dispatch:"))
        assertFalse("采样工作流不得随 push 自动运行", wf.contains("\n  push:"))
        for (cls in listOf(
            "com.shadow.allthings.benchmark.BaselineProfileGenerator",
            "com.shadow.allthings.benchmark.StartupBenchmark",
            "com.shadow.allthings.benchmark.InteractionBenchmark"
        )) {
            assertTrue("采样工作流必须覆盖 $cls", wf.contains(cls))
        }
        assertTrue("采样工作流必须回收设备侧 Baseline Profile", wf.contains("Pull Baseline Profile") || wf.contains("baseline-files"))
        assertTrue("采样工作流必须上传采样产物", wf.contains("actions/upload-artifact"))

        val manifest = read("app/src/main/AndroidManifest.xml")
        assertTrue(
            "被测包必须声明 <profileable android:shell=\"true\">，否则 Macrobenchmark 无法编译/采集",
            manifest.contains("<profileable") && manifest.contains("android:shell=\"true\"")
        )
    }

    @Test
    fun `本地性能数字门禁必须与实测报告一致且阈值不低于实测`() {
        val test = read("app/src/test/java/com/shadow/allthings/PerformanceBudgetTest.kt")
        for (metric in listOf(
            "budgetRuntimeInit200Ms", "budgetVmInit20Ms", "budgetInput1000Ms",
            "budgetSendEntry200Ms", "budgetPageSwitch500Ms", "budgetProjection500Ms"
        )) {
            assertTrue("性能门禁必须包含预算项 $metric", test.contains(metric))
        }
        val report = read("docs/reports/perf-budget.md")
        assertTrue("必须存在实测报告", report.contains("实测") && report.contains("预算"))
        for (marker in listOf(
            "runtimeInit200", "vmInit20", "input1000", "sendEntry200", "pageSwitch500", "projection500"
        )) {
            assertTrue("报告必须记录 $marker 的实测数字", report.contains(marker))
        }
        // 阈值必须 ≥ 报告记录的实测值（不拍脑袋，也不能低于实测）
        val measured = Regex("PERF_BUDGET[^\\n]*").find(report)?.value.orEmpty()
        assertTrue("报告必须包含可校对的一行实测输出", measured.isNotEmpty())
        for ((name, budgetName) in listOf(
            "runtimeInit200" to "budgetRuntimeInit200Ms",
            "vmInit20" to "budgetVmInit20Ms",
            "input1000" to "budgetInput1000Ms",
            "sendEntry200" to "budgetSendEntry200Ms",
            "pageSwitch500" to "budgetPageSwitch500Ms",
            "projection500" to "budgetProjection500Ms"
        )) {
            val v = Regex("$name=([0-9.]+)").find(measured)?.groupValues?.get(1)?.toDoubleOrNull()
            val b = Regex("$budgetName\\s*=\\s*([0-9.]+)").find(test)?.groupValues?.get(1)?.toDoubleOrNull()
            assertTrue("报告缺少 $name 实测值", v != null)
            assertTrue("门禁缺少 $budgetName 阈值", b != null)
            assertTrue("$budgetName 阈值 $b 必须 ≥ 实测 $v", b!! >= v!!)
        }
    }
}
