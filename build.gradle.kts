plugins {
    id("com.android.application") version "8.9.2" apply false
    id("com.android.test") version "8.9.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.10" apply false
    id("org.jetbrains.kotlin.jvm") version "2.1.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.10" apply false
    id("com.chaquo.python") version "17.2.0" apply false
    // 批次 F3：依赖注入 Hilt + KSP（版本与 Kotlin 2.1.10 对齐）
    id("com.google.devtools.ksp") version "2.1.10-1.0.31" apply false
    id("com.google.dagger.hilt.android") version "2.56.2" apply false
}
