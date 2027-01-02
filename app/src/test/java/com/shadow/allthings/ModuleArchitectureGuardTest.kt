package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 F：工程骨架守卫（对照 Now in Android 官方结构）。
 * 冻结三件事：约定插件统一口径、core 模块单向依赖、源码物理归属不回流。
 */
class ModuleArchitectureGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    @Test
    fun `build-logic 约定插件必须存在并被 app 使用`() {
        val settings = read("settings.gradle.kts")
        assertTrue("settings 必须纳管 build-logic", settings.contains("includeBuild(\"build-logic\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须走约定插件 shadow.android.application", app.contains("id(\"shadow.android.application\")"))
        assertFalse("app 不得再手写 compileSdk（口径归约定插件）", app.contains("compileSdk = 35"))
        assertFalse("app 不得再手写 minSdk（口径归约定插件）", app.contains("minSdk = 26"))
        val convention = read("build-logic/convention/src/main/kotlin/ShadowBuildConfig.kt")
        assertTrue("约定插件必须钉死 compileSdk 35", convention.contains("COMPILE_SDK = 35"))
        assertTrue("约定插件必须钉死 minSdk 26", convention.contains("MIN_SDK = 26"))
    }

    @Test
    fun `core 模块单向依赖且源码不得回流 app`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :core:designsystem", settings.contains("include(\":core:designsystem\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :core:designsystem", app.contains("implementation(project(\":core:designsystem\"))"))
        val core = read("core/designsystem/build.gradle.kts")
        assertTrue("core 模块必须走 shadow.android.library", core.contains("id(\"shadow.android.library\")"))
        assertFalse("core 不得反向依赖 app", core.contains("project(\":app\")"))
        val root = repoRoot()
        assertTrue(
            "Theme.kt 必须物理位于 core:designsystem",
            File(root, "core/designsystem/src/main/java/com/shadow/allthings/ui/theme/Theme.kt").isFile
        )
        assertTrue(
            "Common.kt 必须物理位于 core:designsystem",
            File(root, "core/designsystem/src/main/java/com/shadow/allthings/ui/components/Common.kt").isFile
        )
        assertFalse(
            "Theme.kt 不得回流 app 模块",
            File(root, "app/src/main/java/com/shadow/allthings/ui/theme/Theme.kt").exists()
        )
        assertFalse(
            "Common.kt 不得回流 app 模块",
            File(root, "app/src/main/java/com/shadow/allthings/ui/components/Common.kt").exists()
        )
    }

    @Test
    fun `Hilt 依赖注入已接入且 AppGraph 只留单一出口`() {
        val root = repoRoot()
        val app = read("app/build.gradle.kts")
        assertTrue("必须应用 Hilt 插件", app.contains("id(\"com.google.dagger.hilt.android\")"))
        assertTrue("必须应用 KSP 插件", app.contains("id(\"com.google.devtools.ksp\")"))
        assertTrue("必须引入 hilt-android", app.contains("implementation(\"com.google.dagger:hilt-android:"))
        assertTrue("必须用 KSP 跑 hilt 编译器", app.contains("ksp(\"com.google.dagger:hilt-android-compiler:"))
        val shadowApp = read("app/src/main/java/com/shadow/allthings/core/ShadowApp.kt")
        assertTrue("ShadowApp 必须标注 @HiltAndroidApp", shadowApp.contains("@HiltAndroidApp"))
        val di = read("app/src/main/java/com/shadow/allthings/core/ShadowDiModule.kt")
        assertTrue("必须有 SingletonComponent 注入模块", di.contains("@InstallIn(SingletonComponent::class)"))
        assertFalse("ShadowDiModule 不得再暴露 AppGraph 单例", di.contains("fun provideAppGraph"))
        val rt = read("app/src/main/java/com/shadow/allthings/core/ShadowRuntime.kt")
        assertTrue("UI 层依赖必须由 ShadowRuntime 构造注入提供", rt.contains("@Singleton") && rt.contains("@Inject constructor"))
        // 新模块不得再直接 new AppGraph 字段：只允许通过注入或既有过渡桥访问
        val coreModule = read("core/designsystem/build.gradle.kts")
        assertFalse("core:designsystem 不得引入 Hilt（表现层保持纯函数式）", coreModule.contains("hilt"))
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue("ShadowViewModel 必须标注 @HiltViewModel", vm.contains("@HiltViewModel"))
        assertTrue("ShadowViewModel 必须构造注入 @Inject constructor", vm.contains("@Inject constructor(") && vm.contains("appRuntime: ShadowRuntime"))
        val activity = read("app/src/main/java/com/shadow/allthings/ui/MainActivity.kt")
        assertTrue("MainActivity 必须标注 @AndroidEntryPoint", activity.contains("@AndroidEntryPoint"))
        val proguard = read("app/proguard-rules.pro")
        assertTrue("混淆规则必须保留 Hilt 生成类", proguard.contains("-keep class dagger.hilt.**"))
        assertTrue("混淆规则必须保留 Hilt ViewModel 无参/注入构造", proguard.contains("@dagger.hilt.android.lifecycle.HiltViewModel"))
    }

    @Test
    fun `core model 必须是纯 Kotlin 模块且零 Android 依赖`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :core:model", settings.contains("include(\":core:model\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :core:model", app.contains("implementation(project(\":core:model\"))"))
        val model = read("core/model/build.gradle.kts")
        assertTrue("model 模块必须走 shadow.jvm.library", model.contains("id(\"shadow.jvm.library\")"))
        assertFalse("model 模块不得是 Android 模块", model.contains("shadow.android.library"))
        val root = repoRoot()
        for (f in listOf("Models.kt", "OecdTaxonomy.kt", "RetryPolicy.kt", "TextTokens.kt", "AuthorityPolicy.kt")) {
            assertTrue(
                "$f 必须物理位于 core:model",
                File(root, "core/model/src/main/kotlin/com/shadow/allthings/data/$f").isFile
            )
            assertFalse(
                "$f 不得回流 app 模块",
                File(root, "app/src/main/java/com/shadow/allthings/data/$f").exists()
            )
        }
    }

    @Test
    fun `core common 必须是纯 Kotlin 工具模块且不回流 app`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :core:common", settings.contains("include(\":core:common\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :core:common", app.contains("implementation(project(\":core:common\"))"))
        val common = read("core/common/build.gradle.kts")
        assertTrue("common 模块必须走 shadow.jvm.library", common.contains("id(\"shadow.jvm.library\")"))
        assertFalse("common 模块不得是 Android 模块", common.contains("shadow.android.library"))
        assertFalse("common 模块不得引入 Hilt", common.contains("hilt"))
        val root = repoRoot()
        for (f in listOf(
            "dialog/SpeechFixups.kt", "runtime/SessionTurnCoordinator.kt",
            "core/EphemeralScratchpad.kt", "speech/VoicePlaybackState.kt", "vision/HumanTouch.kt",
            "core/Onboarding.kt", "diagnostics/TraceLog.kt", "game/HidMapper.kt",
            // 批次 F4：从 app 下沉的公共类（数据层与多处共用）
            "core/CapabilityGate.kt", "core/HeavyWork.kt", "core/StoragePolicy.kt",
            "diagnostics/ErrorCenter.kt", "automation/ActionCodec.kt", "automation/RelativeSwipe.kt",
            "security/SkillScanner.kt", "security/LanOnlyPolicy.kt",
            // 批次 F4：浏览器正文提纯与浏览器 AI 会话桥（纯 Kotlin，为 :feature:browser 解耦做准备）
            "web/Readability.kt", "core/BrowserAiSession.kt",
            // 批次 F4：连接域共享类型与命令模板（纯 Kotlin，为 :feature:link 解耦做准备）
            "link/HaEntity.kt", "link/ProbeResult.kt", "link/RemoteCommandTemplates.kt",
            // 批次 F4：数字生命任务模型（纯 Kotlin 数据类，为 :feature:subject 解耦做准备）
            "digital/DigitalLifeState.kt"
        )) {
            assertTrue(
                "$f 必须物理位于 core:common",
                File(root, "core/common/src/main/kotlin/com/shadow/allthings/$f").isFile
            )
            assertFalse(
                "$f 不得回流 app 模块",
                File(root, "app/src/main/java/com/shadow/allthings/$f").exists()
            )
        }
    }

    @Test
    fun `core data 是独立数据层模块且不得回流 app`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :core:data", settings.contains("include(\":core:data\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :core:data", app.contains("implementation(project(\":core:data\"))"))
        val data = read("core/data/build.gradle.kts")
        assertTrue("data 模块必须走 shadow.android.library.nocompose", data.contains("id(\"shadow.android.library.nocompose\")"))
        assertFalse("data 模块不得反向依赖 app", data.contains("project(\":app\")"))
        assertFalse("data 模块不得依赖 feature", data.contains("project(\":feature:"))
        val root = repoRoot()
        for (f in listOf("ShadowDb.kt", "SkillDex.kt", "KnowledgeRepository.kt", "SystemMirror.kt", "DbVault.kt", "DataEnv.kt")) {
            assertTrue(
                "$f 必须物理位于 core:data",
                File(root, "core/data/src/main/kotlin/com/shadow/allthings/data/$f").isFile
            )
            assertFalse(
                "$f 不得回流 app 模块",
                File(root, "app/src/main/java/com/shadow/allthings/data/$f").exists()
            )
        }
    }

    @Test
    fun `feature browser 是独立单页模块且只依赖 core`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :feature:browser", settings.contains("include(\":feature:browser\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :feature:browser", app.contains("implementation(project(\":feature:browser\"))"))
        val fb = read("feature/browser/build.gradle.kts")
        assertTrue("feature 模块必须走 shadow.android.library", fb.contains("id(\"shadow.android.library\")"))
        assertFalse("feature 模块不得依赖 app", fb.contains("project(\":app\")"))
        assertFalse("feature 模块不得依赖其它 feature", fb.contains("project(\":feature:"))
        assertTrue("feature 模块必须依赖设计系统", fb.contains("project(\":core:designsystem\")"))
        val root = repoRoot()
        val fd = "feature/browser/src/main/java/com/shadow/feature/browser"
        for (f in listOf("BrowserScreen.kt", "BrowserUiState.kt", "BrowserActions.kt")) {
            assertTrue("$f 必须物理位于 :feature:browser", File(root, "$fd/$f").isFile)
        }
        assertFalse("BrowserScreen 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/pages/BrowserScreen.kt").exists())
        assertFalse("BrowserUiState 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/state/BrowserUiState.kt").exists())
    }

    @Test
    fun `feature link 是独立单页模块且只依赖 core`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :feature:link", settings.contains("include(\":feature:link\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :feature:link", app.contains("implementation(project(\":feature:link\"))"))
        val fl = read("feature/link/build.gradle.kts")
        assertTrue("feature 模块必须走 shadow.android.library", fl.contains("id(\"shadow.android.library\")"))
        assertFalse("feature 模块不得依赖 app", fl.contains("project(\":app\")"))
        assertFalse("feature 模块不得依赖其它 feature", fl.contains("project(\":feature:"))
        assertTrue("feature 模块必须依赖设计系统", fl.contains("project(\":core:designsystem\")"))
        val root = repoRoot()
        val fd = "feature/link/src/main/java/com/shadow/feature/link"
        for (f in listOf("LinkScreen.kt", "LinkUiState.kt", "LinkActions.kt")) {
            assertTrue("$f 必须物理位于 :feature:link", File(root, "$fd/$f").isFile)
        }
        assertFalse("LinkScreen 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/pages/LinkScreen.kt").exists())
        assertFalse("LinkUiState 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/state/LinkUiState.kt").exists())
        assertTrue("app 侧必须提供路由壳", File(root, "app/src/main/java/com/shadow/allthings/ui/LinkRoute.kt").isFile)
    }

    @Test
    fun `feature knowledge 是独立单页模块且只依赖 core`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :feature:knowledge", settings.contains("include(\":feature:knowledge\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :feature:knowledge", app.contains("implementation(project(\":feature:knowledge\"))"))
        val fk = read("feature/knowledge/build.gradle.kts")
        assertTrue("feature 模块必须走 shadow.android.library", fk.contains("id(\"shadow.android.library\")"))
        assertFalse("feature 模块不得依赖 app", fk.contains("project(\":app\")"))
        assertFalse("feature 模块不得依赖其它 feature", fk.contains("project(\":feature:"))
        assertTrue("feature 模块必须依赖设计系统", fk.contains("project(\":core:designsystem\")"))
        val root = repoRoot()
        val fd = "feature/knowledge/src/main/java/com/shadow/feature/knowledge"
        for (f in listOf("KnowledgeScreen.kt", "KnowledgeUiState.kt", "KnowledgeActions.kt")) {
            assertTrue("$f 必须物理位于 :feature:knowledge", File(root, "$fd/$f").isFile)
        }
        assertFalse("KnowledgeScreen 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/pages/KnowledgeScreen.kt").exists())
        assertFalse("KnowledgeUiState 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/state/KnowledgeUiState.kt").exists())
        assertTrue("app 侧必须提供路由壳", File(root, "app/src/main/java/com/shadow/allthings/ui/KnowledgeRoute.kt").isFile)
    }

    @Test
    fun `feature subject 是独立单页模块且只依赖 core`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :feature:subject", settings.contains("include(\":feature:subject\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :feature:subject", app.contains("implementation(project(\":feature:subject\"))"))
        val fs = read("feature/subject/build.gradle.kts")
        assertTrue("feature 模块必须走 shadow.android.library", fs.contains("id(\"shadow.android.library\")"))
        assertFalse("feature 模块不得依赖 app", fs.contains("project(\":app\")"))
        assertFalse("feature 模块不得依赖其它 feature", fs.contains("project(\":feature:"))
        assertTrue("feature 模块必须依赖设计系统", fs.contains("project(\":core:designsystem\")"))
        val root = repoRoot()
        val fd = "feature/subject/src/main/java/com/shadow/feature/subject"
        for (f in listOf("SubjectScreen.kt", "SubjectUiState.kt", "SubjectActions.kt")) {
            assertTrue("$f 必须物理位于 :feature:subject", File(root, "$fd/$f").isFile)
        }
        assertFalse("SubjectScreen 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/pages/SubjectScreen.kt").exists())
        assertFalse("SubjectUiState 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/state/SubjectUiState.kt").exists())
        assertTrue("app 侧必须提供路由壳", File(root, "app/src/main/java/com/shadow/allthings/ui/SubjectRoute.kt").isFile)
    }

    @Test
    fun `feature arsenal 是独立单页模块且只依赖 core`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :feature:arsenal", settings.contains("include(\":feature:arsenal\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :feature:arsenal", app.contains("implementation(project(\":feature:arsenal\"))"))
        val fa = read("feature/arsenal/build.gradle.kts")
        assertTrue("feature 模块必须走 shadow.android.library", fa.contains("id(\"shadow.android.library\")"))
        assertFalse("feature 模块不得依赖 app", fa.contains("project(\":app\")"))
        assertFalse("feature 模块不得依赖其它 feature", fa.contains("project(\":feature:"))
        assertTrue("feature 模块必须依赖设计系统", fa.contains("project(\":core:designsystem\")"))
        val root = repoRoot()
        val fd = "feature/arsenal/src/main/java/com/shadow/feature/arsenal"
        for (f in listOf("ArsenalScreen.kt", "ArsenalUiState.kt", "ArsenalActions.kt")) {
            assertTrue("$f 必须物理位于 :feature:arsenal", File(root, "$fd/$f").isFile)
        }
        assertFalse("ArsenalScreen 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/pages/ArsenalScreen.kt").exists())
        assertFalse("ArsenalUiState 不得回流 app", File(root, "app/src/main/java/com/shadow/allthings/ui/state/ArsenalUiState.kt").exists())
        assertTrue("app 侧必须提供路由壳", File(root, "app/src/main/java/com/shadow/allthings/ui/ArsenalRoute.kt").isFile)
    }

    @Test
    fun `模块依赖方向校验脚本已接入总门禁`() {
        val script = read("scripts/check_module_graph.py")
        assertTrue("校验脚本必须冻结 core 不得反向依赖 app/feature", script.contains("不得反向依赖"))
        assertTrue("校验脚本必须冻结 feature 不得互依", script.contains("不得依赖其它 feature"))
        assertTrue("校验脚本必须冻结 core:model 零依赖", script.contains(":core:model 必须零模块依赖"))
        assertTrue("校验脚本必须做环检测", script.contains("模块依赖成环"))
        assertTrue("校验脚本必须冻结 core:data 依赖白名单", script.contains(":core:data 只允许依赖"))
        val gate = read("scripts/release_gate.sh")
        assertTrue("总门禁必须调用模块方向校验", gate.contains("python3 scripts/check_module_graph.py"))
    }
}
