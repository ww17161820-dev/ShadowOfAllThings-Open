plugins {
    // 批次 F2：core 层只放可复用表现层（主题 + 基础组件），不依赖 app、不依赖业务
    id("shadow.android.library")
}

android {
    namespace = "com.shadow.designsystem"
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    api(composeBom)
    api("androidx.compose.ui:ui")
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.material3:material3")
    api("androidx.compose.runtime:runtime")
}
