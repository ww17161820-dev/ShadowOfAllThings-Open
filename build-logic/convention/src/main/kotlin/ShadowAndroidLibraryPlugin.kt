import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * 约定插件：core:* / feature:* 的宿主功能库模块（含 Compose 表现层，如 :core:designsystem）。
 * 与 app 模块共享 compileSdk / minSdk / JVM17 / Compose 口径，
 * 保证 feature → core 单向依赖时不出现 SDK 版本错配。
 */
class ShadowAndroidLibraryPlugin : Plugin<Project> {
    override fun apply(project: Project) = ShadowAndroidLibraryConvention.apply(project, compose = true)
}

/**
 * 约定插件：无 Compose 的 Android 库模块（批次 F4，如 :core:data 数据层）。
 * 其余口径（compileSdk / minSdk / JVM17）与 [ShadowAndroidLibraryPlugin] 完全一致，
 * 只是不应用 Compose 编译器插件——纯数据/工具模块不应被迫引入 Compose Runtime。
 */
class ShadowAndroidLibraryNoComposePlugin : Plugin<Project> {
    override fun apply(project: Project) = ShadowAndroidLibraryConvention.apply(project, compose = false)
}

internal object ShadowAndroidLibraryConvention {
    fun apply(project: Project, compose: Boolean) {
        with(project) {
            pluginManager.apply("com.android.library")
            pluginManager.apply("org.jetbrains.kotlin.android")
            if (compose) pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

            extensions.configure(LibraryExtension::class.java) {
                compileSdk = ShadowBuildConfig.COMPILE_SDK
                defaultConfig {
                    minSdk = ShadowBuildConfig.MIN_SDK
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
                buildFeatures {
                    this.compose = compose
                }
            }

            tasks.withType(KotlinCompile::class.java).configureEach {
                compilerOptions {
                    jvmTarget.set(JvmTarget.JVM_17)
                    freeCompilerArgs.add("-Xjvm-default=all")
                }
            }
        }
    }
}
