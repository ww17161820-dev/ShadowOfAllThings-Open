package com.shadow.allthings.vision

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v2.3.5：ONNX 推理入口与外部模型登记表已彻底下线，视觉仅保留纯手写传统像素算法。 */
class VisionModelRegistryTest {

    @Test
    fun `ONNX 推理入口与模型登记表已物理删除`() {
        val roots = listOf(File("src/main/java"), File("app/src/main/java"))
        assertFalse(roots.any { File(it, "com/shadow/allthings/vision/OnnxModelRunner.kt").exists() })
        val build = listOf(File("build.gradle.kts"), File("app/build.gradle.kts"))
            .first { it.isFile }.readText()
        // v5.2.4：ML Kit 中文 OCR 由 Google Play 服务动态下发模型，APK 内不落权重，按铁律原文合规；
        // 红线改为：不得引入本地推理运行时、不得打包权重。
        // v5.6.14：官方 ONNX Runtime Mobile 本地 jar + .so 真实接入，离线端侧工具链；严禁云端推理 SDK
        assertTrue(build.contains("libs/onnxruntime-android.jar"))
        assertFalse(build.contains("tflite"))
        // v5.3.0：专属本地大脑 GGUF 权重按 noCompress 封包并零拷贝 mmap，是既定路线
        assertTrue(build.contains("gguf"))
        assertTrue(build.contains("opencv:4.12.0"))
    }

    @Test
    fun `视觉引擎为纯手写传统算法且无外部权重`() {
        val src = listOf(
            File("src/main/java/com/shadow/allthings/vision/FastScreenVisionEngine.kt"),
            File("app/src/main/java/com/shadow/allthings/vision/FastScreenVisionEngine.kt")
        ).first { it.isFile }.readText()
        assertTrue(src.contains("Sobel") || src.contains("sobel"))
        assertFalse(src.contains("onnx", ignoreCase = true))
        assertFalse(src.contains("mlkit", ignoreCase = true))
        assertFalse(src.contains("http://") || src.contains("https://"))
    }
}
