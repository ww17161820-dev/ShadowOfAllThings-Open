pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// 批次 F：build-logic 约定插件（统一 compileSdk / minSdk / JVM17 / Compose 口径）
includeBuild("build-logic")

rootProject.name = "ShadowOfAllThings"
include(":app")
include(":core:designsystem")
include(":core:model")
include(":core:common")
include(":core:data")

// 批次 F4：feature 层单页面模块（单向依赖 core，禁依赖 app/其它 feature）
include(":feature:browser")
include(":feature:link")
include(":feature:knowledge")
include(":feature:subject")
include(":feature:arsenal")

// 批次 G：方法级 Macrobenchmark 与 Baseline Profile 采集（com.android.test，target :app）
include(":benchmark")
