plugins {
    // 批次 F2：纯 Kotlin 工具与扩展模块，零 Android 依赖（对照 Now in Android 的 core:common）
    id("shadow.jvm.library")
}

dependencies {
    // 批次 F4：ErrorCenter / HeavyWork 用协程；ActionCodec 用 core:model 的动作模型与 JSON 编解码
    api(project(":core:model"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.json:json:20240303")
    // 批次 F4：LanOnlyPolicy 局域网明文校验用 okhttp Dns/OkHttpClient
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
