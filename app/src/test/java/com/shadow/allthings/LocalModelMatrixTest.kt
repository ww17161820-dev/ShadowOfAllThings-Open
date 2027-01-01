package com.shadow.allthings

import com.shadow.allthings.living.LivingIronLaw
import com.shadow.allthings.model.ModelGovernance
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** v5.6.14：Google Gemma 4 E2B 多模态大脑 + 2026 端侧工具矩阵验收——视觉语言大模型 + 离线 OCR + 语音 + 语义向量 + 目标检测。 */
class LocalModelMatrixTest {

    private fun root(): File = listOf(File("."), File("..")).first { File(it, "app/build.gradle.kts").isFile }

    @Test
    fun `官方成品权重逐项哈希锁对齐且铁律零违规`() {
        val root = root()
        val assets = File(root, "app/src/main/assets/models")
        val lock = JSONObject(File(assets, "shadow_models.lock.json").readText(Charsets.UTF_8))
        val models = lock.getJSONObject("models")
        val expected = setOf(
            "shadow-gemma4-e2b.gguf",
            "shadow-gemma4-mmproj.gguf",
            "shadow-ocrv5-det.onnx",
            "shadow-ocrv5-rec.onnx",
            "shadow-whisper-enc.onnx",
            "shadow-whisper-dec.onnx",
            "shadow-bge-zh.onnx",
            "shadow-yolo26n.onnx"
        )
        assertEquals(expected, models.keySet())
        for (name in expected) {
            val entry = models.getJSONObject(name)
            val file = File(assets, name)
            assertTrue("缺权重 $name", file.isFile)
            assertEquals("体积不符 $name", entry.getLong("bytes"), file.length())
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            assertEquals("哈希不符 $name", entry.getString("sha256"), md.digest().joinToString("") { "%02x".format(it) })
        }
        val violations = LivingIronLaw.weightViolations(assets)
        assertTrue("白名单模型铁律违规：$violations", violations.isEmpty())
        val scan = LivingIronLaw.scan(File(root, "app/src/main/java"), includeBuildScript = true)
        assertTrue("源码铁律违规：$scan", scan.isEmpty())
    }

    @Test
    fun `端侧多模态原生内核与 ONNX 运行时全部就位`() {
        val root = root()
        val abi = File(root, "app/src/main/jniLibs/arm64-v8a")
        val required = listOf(
            "libc++_shared.so", "libshadow_system_ro.so", "libshadow_vlm.so",
            "libllama.so", "libmtmd.so", "libggml.so", "libggml-base.so", "libggml-cpu.so",
            "libonnxruntime.so", "libonnxruntime4j_jni.so"
        )
        for (so in required) {
            val f = File(abi, so)
            assertTrue("缺原生库 $so", f.isFile && f.length() > 1000)
        }
        assertTrue(File(root, "app/libs/onnxruntime-android.jar").isFile)
        val gradle = File(root, "app/build.gradle.kts").readText()
        assertTrue(gradle.contains("libs/onnxruntime-android.jar"))
        assertTrue(gradle.contains("noCompress.addAll(listOf(\"gz\", \"pack\", \"gguf\", \"onnx\"))"))
        // 签名配方与 5.6.6 完全一致：无额外 v1 文件
        assertTrue(gradle.contains("storeFile = file(\"shadow-release.jks\")"))
        assertTrue(gradle.contains("keyAlias = \"shadow\""))
        assertTrue(!gradle.contains("isV1SigningEnabled") && !gradle.contains("v1SigningEnabled"))
    }

    @Test
    fun `模型矩阵登记齐全且视觉看屏链路真实接入`() {
        val ids = ModelGovernance.allowlist.map { it.id }.toSet()
        assertTrue(ids.containsAll(
            listOf("gemma4-e2b-multimodal", "gemma4-e2b-mmproj", "yolo26n-onnx",
                "pp-ocrv5-det", "pp-ocrv5-rec", "whisper-tiny-enc", "whisper-tiny-dec", "bge-small-zh")
        ))
        assertEquals("shadow-gemma4-e2b.gguf", ModelGovernance.qwen06b.fileName)
        assertEquals("shadow-gemma4-mmproj.gguf", ModelGovernance.smolVlm256m.fileName)
        assertEquals("shadow-yolo26n.onnx", ModelGovernance.visionYoloNano.fileName)
        val root = root()
        val vlm = File(root, "app/src/main/java/com/shadow/allthings/vision/VlmRuntime.kt").readText()
        assertTrue(vlm.contains("nativeDescribeImage"))
        assertTrue(vlm.contains("verifyAsset"))
        val onnx = File(root, "app/src/main/java/com/shadow/allthings/vision/OnnxModelRuntime.kt").readText()
        assertTrue(onnx.contains("OrtEnvironment.getEnvironment()"))
        assertTrue(onnx.contains("detectObjects"))
        val hub = File(root, "app/src/main/java/com/shadow/allthings/vision/VisionHub.kt").readText()
        assertTrue(hub.contains("describeScene"))
        assertTrue(hub.contains("detectObjects"))
        assertTrue(hub.contains("VlmRuntime.describe"))
    }
}
