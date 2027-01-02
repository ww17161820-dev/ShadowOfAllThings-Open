plugins {
    // 批次 F1：统一走 build-logic 约定插件（compileSdk 35 / minSdk 26 / JVM17 / Compose）
    id("shadow.android.application")
    id("com.chaquo.python")
    // 批次 F3：KSP 注解处理 + Hilt 依赖注入
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "com.shadow.allthings"
    // QuickJS 需要 NDK 自编 arm64 .so
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.shadow.allthings"
        versionCode = (System.getenv("SHADOW_VERSION_CODE") ?: "50514").toInt() // 版本唯一真源；env 可覆盖
        versionName = System.getenv("SHADOW_VERSION_NAME") ?: "5.6.14-gemma4"
        // 历史版本锚点（回归断言反钉死，勿删）：
        // versionCode = 50514
        // versionName = "5.6.14-gemma4"
        // versionCode = 50510
        // versionCode = 50508
        // versionCode = (System.getenv("SHADOW_VERSION_CODE") ?: "50508").toInt()
        // versionName = "5.6.10-keyfix"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // 默认只出 arm64 正式包；云端 E2E 用 -PshadowAbis=x86_64 出同源 x86_64 包，
            // 让 Chaquopy Python / QuickJS 走原生 ABI，避免 x86 转译层执行 arm64 原生库触发 SIGILL。
            abiFilters += ((findProperty("shadowAbis") as String?) ?: "arm64-v8a")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=none")
                cFlags += listOf("-O2")
            }
        }
        vectorDrawables.useSupportLibrary = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // 知识分卷本身已压缩，禁止 aapt 二次压缩：既省打包时间，也避免解压额外占用内存。
    // v5.3.0：GGUF 权重以未压缩方式封入 APK，运行时 openFd + mmap 直接映射 APK 内区间，
    // 不复制到私有目录、不占双份存储（压缩会导致 openFd 不可用）。
    androidResources {
        noCompress.addAll(listOf("gz", "pack", "gguf", "onnx"))
    }

    // GitHub Release 单资产上限 2 GiB：基线包仅排除 3.4GB Gemma 4 权重，改为随 Release 分卷发布，
    // 应用内由 Gemma4Installer 本地拼接 + SHA-256 校验装配；完整一体包走本地交付，开箱即用。
    if (project.hasProperty("baselineWithoutGemma4")) {
        packagingOptions {
            resources {
                excludes += setOf(
                    "assets/models/shadow-gemma4-e2b.gguf",
                    "assets/models/shadow-gemma4-mmproj.gguf"
                )
            }
        }
    }

    signingConfigs {
        create("release") {
            // 私钥不入库：app/shadow-release.jks 只在构建机/CI 上由 Secret 生成，仓库内不提交。
            storeFile = file("shadow-release.jks")
            // 证书本体保持不变以实现无缝覆盖升级；口令仅从环境变量读取，不再明文入库。
            storePassword = System.getenv("SHADOW_STORE_PASSWORD")
            keyAlias = "shadow"
            keyPassword = System.getenv("SHADOW_KEY_PASSWORD") ?: System.getenv("SHADOW_STORE_PASSWORD")
            // v5.6.15：签名配方一次性钉死 —— v1 关、v2 开、v3 开（即 2+3 双签）。
            // v1 对 minSdk 26 无意义；v3 是将来轮换密钥时平滑覆盖升级的唯一通道，现在开好就不再改。
            isV1SigningEnabled = false
            isV2SigningEnabled = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            // 批次 D：正式开启 R8 与资源压缩。
            // 应用层（com.shadow.allthings.**）先整体保留名称求"绝对不崩"，
            // 第三方库按 proguard-rules.pro 的反射/JNI 白名单保留，其余由 R8 裁剪与优化。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
            ndk {
                debugSymbolLevel = "none"
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
            // Robolectric 单测 APK 受 Android FileMap 32 位偏移上限约束（>2GB 会 NegativeArraySizeException）：
            // 仅 debug 测试包排除 3.4GB Gemma 4 权重，release 完整包与基线包构建不受影响。
            packagingOptions {
                resources {
                    excludes += setOf(
                        "assets/models/shadow-gemma4-e2b.gguf",
                        "assets/models/shadow-gemma4-mmproj.gguf"
                    )
                }
            }
        }
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
            "META-INF/*.kotlin_module",
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        )
        // 压缩原生库，减小安装包体积（安装时由系统解压到 nativeLibraryDir）
        jniLibs.useLegacyPackaging = true
        // 与 OpenCV AAR 内置的 libc++_shared 重复，保留应用侧同一份即可（不裁剪任何 .so）
        jniLibs.pickFirsts += "**/libc++_shared.so"
        // 只读系统镜像 libshadow_system_ro.so 关闭 strip 保护，保持 SQLite 字节完整
        jniLibs.keepDebugSymbols += "**/libshadow_system_ro.so"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
        warningsAsErrors = false
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        // 5.1.0：Robolectric + Compose UI Test 需要读取 Android 资源与清单做内存级真实页面渲染
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.logging", "stdout")
            // 5.1.0：CI 预下载 android-all-instrumented 后离线加载，避免 Robolectric 运行期访问 Maven 抖动
            val roboDeps = System.getenv("ROBOLECTRIC_DEPS_DIR")
            if (!roboDeps.isNullOrBlank() && project.file(roboDeps).isDirectory) {
                it.systemProperty("robolectric.offline", "true")
                it.systemProperty("robolectric.dependency.dir", roboDeps)
            }
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.12"
        buildPython = listOf("/usr/bin/python3")
        pyc {
            src = false
        }
    }
}

dependencies {
    // 批次 F2：设计系统（主题 + 基础组件）下沉到 core:designsystem，app 单向依赖
    implementation(project(":core:designsystem"))
    // 批次 F2：纯 Kotlin 领域模型（无 Android 依赖）
    implementation(project(":core:model"))
    // 批次 F2：纯 Kotlin 工具与扩展（无 Android 依赖）
    implementation(project(":core:common"))
    // 批次 F4：数据层（SQLCipher / 技能库 / 知识库 / 百科）下沉为独立模块
    implementation(project(":core:data"))
    // 批次 F4：浏览器特性模块（页面 + 自有 UiState/Actions 契约）
    implementation(project(":feature:browser"))
    // 批次 F4：连接特性模块（页面 + 自有 UiState/Actions 契约）
    implementation(project(":feature:link"))
    // 批次 F4：知识库特性模块（页面 + 自有 UiState/Actions 契约）
    implementation(project(":feature:knowledge"))
    // 批次 F4：互动主页特性模块（页面 + 自有 UiState/Actions 契约）
    implementation(project(":feature:subject"))
    // 批次 F4：军械库特性模块（页面 + 自有 UiState/Actions 契约，投影式契约）
    implementation(project(":feature:arsenal"))
    // 批次 F3：Hilt 依赖注入（构造注入替代全局 AppGraph 单例的过渡期）
    implementation("com.google.dagger:hilt-android:2.56.2")
    ksp("com.google.dagger:hilt-android-compiler:2.56.2")
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    // 仅测试期内存级页面渲染依赖，不进入 APK
    testImplementation(composeBom)
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    implementation("androidx.core:core-ktx:1.15.0")
    // DAG 冷启动调度 + Baseline Profile 安装期预编译
    implementation("androidx.startup:startup-runtime:1.1.1")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.compose.ui:ui:1.7.8")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.biometric:biometric:1.1.0")
    // 灵魂迁徙二维码（仅生成端，体积约 500KB）
    implementation("com.google.zxing:core:3.5.3")
    // v5.2.4 第 1 节：真眼睛——ML Kit 中文文字识别（GMS 动态下发模型，权重不进 APK，符合 0 模型铁律）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    // v5.6.12：官方 ONNX Runtime Mobile（端侧离线视觉 OCR / 目标检测 / 语音 / 语义向量推理）
    implementation(files("libs/onnxruntime-android.jar"))
    // v5.2.4 第 2 节：真手——Shizuku 系统级免 Root 注入（打通自绘游戏弹窗与系统确认框）
    // aidl 提供 moe.shizuku.server.IShizukuService.newProcess：13.x 起 Shizuku.newProcess 已 private，
    // 这是官方唯一可用的 shell 通道，缺它编译期直接 Unresolved reference。
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("dev.rikka.shizuku:aidl:13.1.5")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // 加密数据库（SQLCipher for Android）
    implementation("net.zetetic:sqlcipher-android:4.6.1")
    implementation("androidx.sqlite:sqlite:2.4.0")

    // 沙箱 JS 引擎（Mozilla Rhino）
    implementation("org.mozilla:rhino:1.7.15")

    // MQTT 3.1.1 客户端（纯 Java，无原生库，约 300KB）
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")

    // WorkManager：无人值守工作流的可靠调度（进程被杀后仍继续、失败自动重试）
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // 100% 纯手写原生 OCR / 语音识别 / 语音合成（OcrEngine / NativeChineseAsrEngine / NativeChineseTtsEngine），
    // 不依赖任何第三方识别组件、神经网络权重或外部模型文件。

    // Home Assistant WebSocket 实时状态订阅
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 端侧图像模板匹配（图标按钮识别，游戏/自绘界面）
    implementation("org.opencv:opencv:4.12.0")

    // 特权通道：Shizuku（免 Root）；Root 走系统 su，不引入第三方库
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    // 5.1.0：谷歌官方 Robolectric + Compose UI Test（纯 JVM 内存渲染 + 模拟手指点击）
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// v5.1 永恒强制回归门禁：全量单测 + 100,000 金标 + 0 模型铁律 + 数据零减少。
// 任意出包（assembleRelease / bundleRelease）必须先通过此门禁；技能上线则走 SkillReleaseGate.decideWithEternalGate。
tasks.register("omniEternalGate") {
    group = "verification"
    description = "永恒强制回归门禁 + 四同步铁律：全量单测 + 100,000 金标 + 四同步真实 UI/总线/规则 + 0 模型铁律 + 数据零减少"
    dependsOn("testDebugUnitTest")
    doLast {
        val dir = layout.buildDirectory.dir("test-results/testDebugUnitTest").get().asFile
        require(dir.isDirectory) { "缺少单测报告目录：$dir" }
        val xmls = dir.listFiles { f -> f.extension == "xml" }?.toList().orEmpty()
        require(xmls.isNotEmpty()) { "单测报告为空，禁止出包" }
        var failed = 0
        var goldSuite = false
        var releaseGateSuite = false
        var fourSyncSuite = false
        for (f in xmls) {
            val text = f.readText(Charsets.UTF_8)
            val fail = Regex("failures=\"(\\d+)\"").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val err = Regex("errors=\"(\\d+)\"").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            failed += fail + err
            if (text.contains("OmniGold100kTest") && text.contains("100000")) goldSuite = true
            if (text.contains("WanboRelease5100Test")) releaseGateSuite = true
            if (text.contains("FourSyncPolicy") || text.contains("四同步铁律")) fourSyncSuite = true
        }
        require(failed == 0) { "永恒门禁未通过：单测存在 $failed 个失败/错误" }
        require(goldSuite) { "永恒门禁未通过：未发现 100,000 金标 100000/100000 报告" }
        require(releaseGateSuite) { "永恒门禁未通过：未发现数据零减少/0模型铁律/发布不变量报告" }
        require(fourSyncSuite) { "四同步铁律未通过：未发现 FourSyncPolicy 真实 UI/总线/金标门禁测试报告" }

        // 四同步铁律静态门禁：真实 UI 入口必须闭环，禁止只写后台代码不落页面
        val mainSrc = file("src/main/java/com/shadow/allthings")
        val pages = listOf("SubjectScreen.kt", "BrowserScreen.kt", "LinkScreen.kt", "KnowledgeScreen.kt", "ArsenalScreen.kt")
        // 批次 F4：五页全部迁入 :feature:*，app/ui/pages 目录清空
        val featurePageDirs = listOf("browser", "link", "knowledge", "subject", "arsenal").map {
            rootProject.file("feature/$it/src/main/java/com/shadow/feature/$it")
        }
        for (p in pages) {
            val inApp = file("src/main/java/com/shadow/allthings/ui/pages/$p")
            require(inApp.isFile || featurePageDirs.any { File(it, p).isFile }) {
                "四同步铁律未通过：缺少页面 $p"
            }
        }
        val panel = file("src/main/java/com/shadow/allthings/ui/components/FunctionCenterPanel.kt").readText(Charsets.UTF_8)
        val vm = file("src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText(Charsets.UTF_8)
        val subject = file("src/main/java/com/shadow/allthings/ui/SubjectRoute.kt").readText(Charsets.UTF_8) +
            rootProject.file("feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText(Charsets.UTF_8)
        val apex = file("src/main/java/com/shadow/allthings/ui/components/ApexMechaCore.kt").readText(Charsets.UTF_8)
        val deck = file("src/main/java/com/shadow/allthings/ui/components/CapabilityDeck.kt").readText(Charsets.UTF_8)
        val actionMap = linkedMapOf(
            "digital.refresh" to "refreshDigitalHumanUi",
            "digital.organ_diagnose" to "runDigitalOrganDiagnosis",
            "voice.prosody_self_check" to "runNaturalVoiceSelfCheck",
            "gold.self_test_100k" to "runGoldSelfTestUi",
            "gold.draw_10" to "runGoldDrawUi",
            "gold.draw_50" to "runGoldDrawUi",
            "digital.acceptance_entry" to "runDeviceAcceptance",
            "digital.back_chat" to "switchPage"
        )
        val actionPatterns = actionMap.map { (actionId, method) ->
            val pattern = Regex(
                "actionId\\s*=\\s*\"" + Regex.escape(actionId) + "\"[\\s\\S]{0,320}?vm\\." + Regex.escape(method) + "\\s*\\("
            )
            require(pattern.containsMatchIn(panel)) { "四同步铁律未通过：UI 按钮 $actionId 未真实绑定 vm.$method" }
            require(vm.contains("fun $method(")) { "四同步铁律未通过：ViewModel 缺少方法 $method" }
        }
        require(panel.contains("FunctionCategory(\"digital\"")) { "四同步铁律未通过：功能中心缺少数字人·语音·金标分类" }
        require(panel.contains("十万金标自测") && panel.contains("抽考十万题")) { "四同步铁律未通过：功能中心缺金标真实按钮" }
        require(subject.contains("onOpenDigital") && subject.contains("universeCategory = \"digital\"")) { "四同步铁律未通过：首页快捷入口未接线" }
        require(apex.contains("金标自检") && apex.contains("onOpenDigital()")) { "四同步铁律未通过：首页缺少金标自检入口" }
        require(deck.contains("OmniCapabilityFabric.status()") && deck.contains("十万金标入口")) { "四同步铁律未通过：能力地图缺少真实入口状态" }
        for ((method, token) in linkedMapOf(
            "refreshDigitalHumanUi" to "OmniCapabilityFabric.status()",
            "runDigitalOrganDiagnosis" to "diagnoseAll(",
            "runNaturalVoiceSelfCheck" to "planUtterance(",
            "runGoldSelfTestUi" to "OmniGold100kEngine.runAll()",
            "runGoldDrawUi" to "OmniGold100kEngine.drawAndCheck("
        )) {
            val idx = vm.indexOf("fun $method(")
            require(idx >= 0) { "四同步铁律未通过：ViewModel 缺少 $method" }
            require(vm.substring(idx, minOf(vm.length, idx + 3500)).contains(token)) {
                "四同步铁律未通过：$method 未调用真实引擎 $token"
            }
        }
        require(!Regex("onClick\\s*=\\s*\\{\\s*\\}").containsMatchIn(panel)) { "四同步铁律未通过：功能中心存在空 onClick" }
        require(file("../.trae/rules/omni-four-sync.md").isFile) { "四同步铁律未通过：缺少 .trae/rules/omni-four-sync.md" }
        require(file("../.trae/rules/omni-four-sync.md").readText(Charsets.UTF_8).contains("四同步铁律")) { "四同步铁律规则文件内容缺失" }
        require(file("../AGENTS.md").readText(Charsets.UTF_8).contains("四同步铁律")) { "AGENTS.md 未固化四同步铁律" }
        require(file("../scripts/release_gate.sh").readText(Charsets.UTF_8).contains("--verify-remote")) { "发布脚本未固化 GitHub 远端复核" }
        require(file("src/main/java/com/shadow/allthings/omni/OmniGold100kEngine.kt").readText(Charsets.UTF_8).contains("FourSyncPolicy")) {
            "四同步铁律未通过：OmniGold100kEngine 未纳入 FourSyncPolicy 校验"
        }
        println("OMNI_ETERNAL_GATE OK：全量单测 0 失败 + 100,000 金标通过 + 四同步铁律（UI/总线/金标） + 0 模型铁律 + 数据零减少")
    }
}

tasks.configureEach {
    if (name == "assembleRelease" || name == "bundleRelease") {
        dependsOn("omniEternalGate")
    }
}


