# ===== 批次 D：R8 正式启用后的补充白名单 =====

# 应用层整体保留：脚本（Rhino/QuickJS/Python 资源）与反射按类名字符串触达应用类，
# 体积占比极小（dex 约 64MB / 整包 1.16GB），先求零崩溃，后续再逐步放开应用层混淆。
-keep class com.shadow.allthings.** { *; }
-dontwarn com.shadow.allthings.**

# ONNX Runtime Mobile：JNI 符号与 Java 封装类名固定
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# WorkManager 以反射方式按类名实例化 Worker 子类
-keep class * extends androidx.work.Worker { <init>(...); }
-keep class * extends androidx.work.CoroutineWorker { <init>(...); }
-keep class * extends androidx.work.ListenableWorker { <init>(...); }

# 原生运行时：类名/方法名直接参与 Java_... JNI 符号查找
-keep class com.shadow.allthings.dialog.NativeBrainRuntime { *; }
-keep class com.shadow.allthings.vision.VlmRuntime { *; }
-keep class com.shadow.allthings.script.QuickJsBridge { *; }

# Paho MQTT：内部使用反射读取回调注解
-keep class org.eclipse.paho.client.mqttv3.** { *; }
-dontwarn org.eclipse.paho.client.mqttv3.**

# Kotlin 协程调试与延续类（R8 优化时保留协程状态机语义）
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
-dontwarn kotlinx.coroutines.debug.**

# ===== 万物之影 R8 规则（防误删）=====

# 应用入口与系统组件（Manifest 已引用，显式保留双保险）
-keep class com.shadow.allthings.core.ShadowApp { *; }
-keep class com.shadow.allthings.ui.MainActivity { *; }
-keep class com.shadow.allthings.automation.ShadowAccessibilityService { *; }
-keep class com.shadow.allthings.workflow.ShadowForegroundService { *; }
-keep class com.shadow.allthings.vision.ScreenCaptureService { *; }
-keep class com.shadow.allthings.workflow.AlarmReceiver { *; }
-keep class com.shadow.allthings.workflow.BootReceiver { *; }

# Hilt / Dagger 生成类：组件、模块、注入器由注解处理器生成，R8 不得裁剪或重命名
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends dagger.hilt.internal.GeneratedComponent { *; }
-keepclassmembers class * extends dagger.hilt.internal.GeneratedComponent { *; }
-keepnames @dagger.hilt.android.lifecycle.HiltViewModel class * extends androidx.lifecycle.ViewModel
-keepclassmembers @dagger.hilt.android.lifecycle.HiltViewModel class * {
    @javax.inject.Inject <init>(...);
}
-keep class * extends dagger.hilt.android.internal.managers.ComponentSupplier { *; }
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations

# SQLCipher：JNI 回调与数据库实现全部动态加载
-keep class net.zetetic.database.** { *; }
-dontwarn net.zetetic.database.**

# Chaquopy：Python 运行时与反射桥接
-keep class com.chaquo.python.** { *; }
-keep class com.chaquo.python.android.** { *; }
-dontwarn com.chaquo.python.**

# Rhino：JS 引擎内部存在反射与动态类生成
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**

# AndroidX Biometric 兼容
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**

# Vosk 离线语音：JNI + JNA 反射绑定
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-dontwarn org.vosk.**
-dontwarn com.sun.jna.**
-dontwarn java.awt.**

# ML Kit 本地 OCR：内部使用反射加载识别器
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# OkHttp / Okio（WebSocket 订阅 Home Assistant）
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**

# llama.cpp JNI：类名/方法名参与 JNI 符号查找，不能混淆
-keep class com.shadow.allthings.llm.LlamaBridge { *; }
-keepclasseswithmembernames class * { native <methods>; }

# OpenCV Java 绑定
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**

# 数据结构：保留字段，保障后续序列化兼容
-keepclassmembers class com.shadow.allthings.data.** {
    <fields>;
}

# 保留注解/签名/行号，便于排障与反混淆
-keepattributes *Annotation*, InnerClasses, Signature, SourceFile, LineNumberTable
-dontwarn kotlinx.coroutines.**

# 保留枚举 valueOf/values（脚本与 JSON 编解码使用）
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Shizuku / libsu：Shizuku.newProcess 通过反射调用，必须保留类与方法名
-keep class rikka.shizuku.** { *; }
-keep class dev.rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn dev.rikka.shizuku.**
-keep class com.topjohnwu.superuser.** { *; }
-dontwarn com.topjohnwu.superuser.**
