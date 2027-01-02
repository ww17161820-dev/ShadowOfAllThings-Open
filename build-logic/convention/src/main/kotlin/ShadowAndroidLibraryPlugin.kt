import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * 约定插件：core:* / feature:* 库模块的统一配置入口。
 * 与 app 模块共享 compileSdk / minSdk / JVM17 / Compose 口径，
 * 保证 feature → core 单向依赖时不出现 SDK 版本错配。
 */
class ShadowAndroidLibraryPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        with(project) {
            pluginManager.apply("com.android.library")
            pluginManager.apply("org.jetbrains.kotlin.android")
            pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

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
                    compose = true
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
