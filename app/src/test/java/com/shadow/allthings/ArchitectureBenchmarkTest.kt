package com.shadow.allthings

import com.shadow.allthings.automation.RelativeSwipe
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.omni.IntentDomain
import com.shadow.allthings.omni.LexiconIntentResolver
import com.shadow.allthings.omni.UserRequest
import com.shadow.allthings.omni.ShadowToolCallBus
import com.shadow.allthings.runtime.AgentLoopSentinel
import com.shadow.allthings.runtime.GateReason
import com.shadow.allthings.runtime.ModelMemoryGovernor
import com.shadow.allthings.vision.Gemma4OneTapInstaller
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest

/**
 * 六大全球顶级开源架构对标升级的真实逻辑回归：
 * Operit + PocketPal AI（端侧模型加载与 8GB 内存调度）、
 * Open-AutoGLM + Mika + ApkClaw（通用跨应用执行链与 4 轮防死循环）、
 * BetterGI + MAA + PaddleOCR（屏幕相对手势 / 类人轨迹 / 局部识别）、
 * Termux + Operit（本地终端真跑）、Seal + Now in Android（纯黑 5 页懒加载）。
 */
class ArchitectureBenchmarkTest {

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir"))
        for (i in 0 until 5) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile ?: return File(".")
        }
        return File(".")
    }

    @Test
    fun `滑动手势完全屏幕相对化且无写死像素坐标或固定游戏名`() {
        val a = RelativeSwipe.resolve(0, -1, 1080, 2400)
        val b = RelativeSwipe.resolve(0, -1, 1440, 3200)
        assertEquals(540f, a.x1, 0.01f)
        assertEquals(1728f, a.y1, 0.01f)
        assertEquals(1728f - 720f, a.y2, 0.01f)
        assertEquals(720f, b.x1, 0.01f)
        assertEquals(0f, a.x2 - a.x1, 0.01f)
        assertTrue(a.y2 < a.y1)

        val left = RelativeSwipe.fromStep(ActionStep(ActionType.SWIPE, value = "-1,0"), 1080, 2400)
        val right = RelativeSwipe.fromStep(ActionStep(ActionType.SWIPE, value = "1,0"), 1080, 2400)
        assertTrue(left.x2 < left.x1)
        assertTrue(right.x2 > right.x1)
        assertEquals(left.y1, right.y1, 0.01f)

        val src = File(repoRoot(), "app/src/main/java/com/shadow/allthings")
        val watched = listOf(
            "data/SeedSkills.kt",
            "automation/ToolRegistry.kt",
            "omni/ShadowOrchestrator.kt"
        )
        watched.forEach { rel ->
            val text = TestSources.resolve("app/src/main/java/com/shadow/allthings/$rel").readText(Charsets.UTF_8)
            assertFalse("$rel 仍有写死的滑动起点坐标", Regex("ActionStep\\(ActionType\\.SWIPE,\\s*x\\s*=").containsMatchIn(text))
            assertFalse("$rel 仍有写死的像素位移向量", Regex("value\\s*=\\s*\"-?[0-9]{3,},-?[0-9]{3,}\"").containsMatchIn(text))
            assertFalse("$rel 仍有写死的固定游戏名", Regex("王者荣耀|和平精英|原神|崩坏|英雄联盟|PUBG|Minecraft").containsMatchIn(text))
        }
        // 规则意图识别必须是通用游戏语义，不能靠游戏专名触发
        val resolver = LexiconIntentResolver()
        assertEquals(IntentDomain.GAME, resolver.resolve(UserRequest(text = "游戏里自动放技能")).domain)
    }

    @Test
    fun `8GB 内存管家在沉浸前台告急时降载并在对话请求时秒级唤醒`() {
        val heavy = ModelMemoryGovernor.MemoryState(
            availMem = 300L * 1024 * 1024,
            totalMem = 8L * 1024 * 1024 * 1024,
            threshold = 900L * 1024 * 1024,
            lowMemory = true,
            trimLevel = ModelMemoryGovernor.TRIM_RUNNING_CRITICAL,
            foregroundImmersive = true
        )
        assertTrue(heavy.critical)
        assertEquals(ModelMemoryGovernor.Action.Shed, ModelMemoryGovernor.decide(heavy, true, false))
        assertEquals(ModelMemoryGovernor.Action.Wake, ModelMemoryGovernor.decide(heavy, false, true))
        assertEquals(32, ModelMemoryGovernor.lightTokenBudget(heavy))

        val normal = ModelMemoryGovernor.MemoryState(
            availMem = 4L * 1024 * 1024 * 1024,
            totalMem = 8L * 1024 * 1024 * 1024,
            threshold = 900L * 1024 * 1024,
            lowMemory = false,
            trimLevel = 0,
            foregroundImmersive = true
        )
        assertEquals(ModelMemoryGovernor.Action.KeepLight, ModelMemoryGovernor.decide(normal, true, false))
        assertEquals(64, ModelMemoryGovernor.lightTokenBudget(normal))
    }

    @Test
    fun `4 轮同屏同动作指纹防死循环与人工接管门禁真实生效`() {
        val sentinel = AgentLoopSentinel(window = 4, maxSteps = 100)
        repeat(3) {
            val g = sentinel.gate("screen-A", "tap(下一步)")
            assertTrue(g.allowed)
            sentinel.commit("screen-A", "tap(下一步)")
        }
        val stuck = sentinel.gate("screen-A", "tap(下一步)")
        assertFalse(stuck.allowed)
        assertEquals(GateReason.LOOP_STUCK, stuck.reason)
        assertTrue(stuck.hint.contains("强制") || stuck.hint.contains("禁止重复"))
        assertEquals(1, sentinel.routeChanges())

        sentinel.onUserTakeover()
        assertEquals(GateReason.USER_TAKEOVER, sentinel.gate("screen-B", "tap(确定)").reason)
        sentinel.resume()
        assertTrue(sentinel.gate("screen-B", "tap(确定)").allowed)
        assertTrue(sentinel.verify().isEmpty())
    }

    @Test
    fun `ToolCall 总线将真知识库与专家团及官方 SOP 注册为标准工具`() {
        val arr = JSONArray(ShadowToolCallBus.toolsJson())
        val names = (0 until arr.length()).map { arr.getJSONObject(it).getJSONObject("function").getString("name") }
        assertEquals(
            setOf(
                "shadow_kb_search", "shadow_expert_dispatch", "shadow_authority_sop",
                "shadow_local_terminal", "shadow_gguf_scan", "shadow_ui_tap_text"
            ), names.toSet()
        )
        val byName = arr.length().let { n ->
            (0 until n).associate { i ->
                val fn = arr.getJSONObject(i).getJSONObject("function")
                fn.getString("name") to fn.getString("description")
            }
        }
        assertTrue(byName.getValue("shadow_kb_search").contains("593,775"))
        assertTrue(byName.getValue("shadow_expert_dispatch").contains("24,584"))
        assertTrue(byName.getValue("shadow_authority_sop").contains("O*NET"))
        assertTrue(byName.getValue("shadow_local_terminal").contains("真跑"))
    }

    @Test
    fun `签名铁律与数据底座在架构重排后零回退`() {
        val gradle = File(repoRoot(), "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradle.contains("isV1SigningEnabled = false"))
        assertTrue(gradle.contains("isV2SigningEnabled = true"))
        assertTrue(gradle.contains("enableV3Signing = true"))

        val manifest = File(repoRoot(), "app/src/main/assets/system_mirror_manifest.json").readText(Charsets.UTF_8)
        assertTrue(manifest.contains("1282859008"))
        assertTrue(manifest.contains("593775"))
        val gold = File(repoRoot(), "app/src/main/assets/knowledge/gold_manifest.json").readText(Charsets.UTF_8)
        assertTrue(gold.contains("593775"))
        assertTrue(gold.contains("420000"))

        val pagesDir = File(repoRoot(), "app/src/main/java/com/shadow/allthings/ui/pages")
        val pages = if (pagesDir.isDirectory) pagesDir.listFiles { f -> f.extension == "kt" } ?: emptyArray() else emptyArray()
        // 批次 F4：五页全部迁入 :feature:*，app/ui/pages 目录已清空
        assertEquals(0, pages.size)
        assertTrue(
            File(repoRoot(), "feature/browser/src/main/java/com/shadow/feature/browser/BrowserScreen.kt")
                .readText().contains("LazyRow")
        )
        assertTrue(
            File(repoRoot(), "feature/link/src/main/java/com/shadow/feature/link/LinkScreen.kt")
                .readText().contains("LazyColumn")
        )
        assertTrue(
            File(repoRoot(), "feature/knowledge/src/main/java/com/shadow/feature/knowledge/KnowledgeScreen.kt")
                .readText().contains("LazyColumn")
        )
        assertTrue(
            File(repoRoot(), "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt")
                .readText().contains("LazyColumn")
        )
        assertTrue(
            File(repoRoot(), "feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt")
                .readText().contains("LazyColumn")
        )
    }

    @Test
    fun `Gemma4 权重下载遵循 PocketPal 断点续传并做完整 SHA256 硬校验`() {
        val payload = "shadow-gemma4-resumable-weight-payload-1234567890".toByteArray(Charsets.UTF_8)
        val sha = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }
        val seenRange = mutableListOf<String>()
        val server = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            // 两次请求：第一次带 Range 续传，第二次无 Range 全量（坏哈希校验用）
            repeat(2) {
                server.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val headers = mutableListOf<String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        headers += line
                    }
                    val range = headers.firstOrNull { it.startsWith("Range:", true) }
                        ?.substringAfter(":")?.trim()
                    if (range != null) seenRange += range
                    val body = if (range != null) {
                        val start = range.removePrefix("bytes=").substringBefore("-").toInt()
                        payload.copyOfRange(start, payload.size)
                    } else payload
                    val status = if (range != null) "206 Partial Content" else "200 OK"
                    val head = "HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.ISO_8859_1)
                    sock.getOutputStream().use { out ->
                        out.write(head)
                        out.write(body)
                        out.flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val dir = createTempDir("shadow-resume")
        try {
            val url = "http://127.0.0.1:${server.localPort}/weight"
            val target = File(dir, "gemma4.bin")
            target.writeBytes(payload.copyOfRange(0, 12))
            val progress = mutableListOf<String>()
            Gemma4OneTapInstaller.download(url, target, sha) { progress += it }
            assertEquals(payload.size.toLong(), target.length())
            assertTrue(target.readBytes().contentEquals(payload))
            assertEquals(listOf("bytes=12-"), seenRange)
            assertTrue(progress.any { it.contains("断点续传") })

            // 错误哈希必须删除坏包，绝不交给原生 mmap 加载
            val bad = File(dir, "bad.bin")
            val rejected = runCatching { Gemma4OneTapInstaller.download(url, bad, "0".repeat(64)) {} }
            assertTrue(rejected.isFailure)
            assertTrue(rejected.exceptionOrNull()?.message.orEmpty().contains("哈希不匹配"))
            assertFalse(bad.exists())
        } finally {
            server.close()
            thread.join(2000)
            dir.deleteRecursively()
        }
    }
}
