plugins {
    // 批次 F4：知识库特性模块（单页面 UI + 自有 UiState/Actions 契约），只允许依赖 core:*
    id("shadow.android.library")
}

android {
    namespace = "com.shadow.feature.knowledge"
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // feature -> core 单向依赖：设计系统 / 纯 Kotlin 工具 / 领域模型
    implementation(project(":core:designsystem"))
    implementation(project(":core:common"))
    implementation(project(":core:model"))
}
