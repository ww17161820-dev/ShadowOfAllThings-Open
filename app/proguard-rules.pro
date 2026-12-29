# ===== 万物之影 R8 规则（防误删）=====

# 应用入口与系统组件（Manifest 已引用，显式保留双保险）
-keep class com.shadow.allthings.core.ShadowApp { *; }
-keep class com.shadow.allthings.ui.MainActivity { *; }
-keep class com.shadow.allthings.automation.ShadowAccessibilityService { *; }
-keep class com.shadow.allthings.workflow.ShadowForegroundService { *; }
-keep class com.shadow.allthings.vision.ScreenCaptureService { *; }
-keep class com.shadow.allthings.workflow.AlarmReceiver { *; }
-keep class com.shadow.allthings.workflow.BootReceiver { *; }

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
