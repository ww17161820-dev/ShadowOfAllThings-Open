import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * 约定插件：所有 Android 应用模块（当前只有 :app）的唯一配置入口。
 * 目的：compileSdk / minSdk / JVM17 / Compose 这些全局口径只写一遍，
 * 新模块统一 apply 插件即可，不再每个 build.gradle.kts 抄一份。
 */
class ShadowAndroidApplicationPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        with(project) {
            pluginManager.apply("com.android.application")
            pluginManager.apply("org.jetbrains.kotlin.android")
            pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

            extensions.configure(ApplicationExtension::class.java) {
                compileSdk = ShadowBuildConfig.COMPILE_SDK
                defaultConfig {
                    minSdk = ShadowBuildConfig.MIN_SDK
                    targetSdk = ShadowBuildConfig.COMPILE_SDK
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
                buildFeatures {
                    compose = true
                    buildConfig = true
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
