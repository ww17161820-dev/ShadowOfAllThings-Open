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
}
