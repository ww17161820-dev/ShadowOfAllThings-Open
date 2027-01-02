plugins {
    // 批次 F4：数据层（SQLCipher 数据库 / 技能库 / 知识库 / 百科）独立成模块，
    // 只依赖 core:model 与 core:common，不得反向依赖 app / feature。
    id("shadow.android.library.nocompose")
}

android {
    namespace = "com.shadow.data"
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation("net.zetetic:sqlcipher-android:4.6.1")
    implementation("androidx.sqlite:sqlite:2.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
