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
        // 3.4 GB Gemma 4 权重受 GitHub 单文件 2 GiB 限制，按分卷随 Release 发布、
        // 由设置页 Gemma4OneTapInstaller 一键下载校验装配；云端 CI 检出的源码树不含这两个大文件。
        val releaseSplit = setOf("shadow-gemma4-e2b.gguf", "shadow-gemma4-mmproj.gguf")
        for (name in expected) {
            val entry = models.getJSONObject(name)
            assertTrue("锁条目缺哈希 $name", entry.getString("sha256").length == 64)
            assertTrue("锁条目缺体积 $name", entry.getLong("bytes") > 0)
            val file = File(assets, name)
            if (!file.isFile) {
                assertTrue("分卷权重 $name 必须有应用内一键装配入口", name in releaseSplit)
                continue
            }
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
        val installer = File(root, "app/src/main/java/com/shadow/allthings/vision/Gemma4OneTapInstaller.kt")
        assertTrue("缺少 Gemma 4 一键装配器", installer.isFile)
        assertTrue("一键装配器必须含分卷哈希校验", installer.readText().contains("6330ba2fd2e41dfbb56d95e338beb860c8ec16507052cb4e60efe3d9d284643b"))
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
