plugins {
    `kotlin-dsl`
}

group = "com.shadow.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // 仅编译期依赖：约定插件只消费 AGP / Kotlin 的 DSL 类型，不把它们打进插件包
    compileOnly("com.android.tools.build:gradle:8.9.2")
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:2.1.10")
}

gradlePlugin {
    plugins {
        register("shadowAndroidApplication") {
            id = "shadow.android.application"
            implementationClass = "ShadowAndroidApplicationPlugin"
        }
        register("shadowAndroidLibrary") {
            id = "shadow.android.library"
            implementationClass = "ShadowAndroidLibraryPlugin"
        }
        register("shadowAndroidLibraryNoCompose") {
            id = "shadow.android.library.nocompose"
            implementationClass = "ShadowAndroidLibraryNoComposePlugin"
        }
        register("shadowJvmLibrary") {
            id = "shadow.jvm.library"
            implementationClass = "ShadowJvmLibraryPlugin"
        }
    }
}
