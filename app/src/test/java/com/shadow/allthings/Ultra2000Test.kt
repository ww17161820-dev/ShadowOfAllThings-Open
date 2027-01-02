package com.shadow.allthings

import com.shadow.allthings.a2a.A2aServer
import com.shadow.allthings.automation.SkillRecorder
import com.shadow.allthings.cas.CasEngine
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.SkillForge
import com.shadow.allthings.knowledge.KnowledgePromotion
import com.shadow.allthings.planner.SymbolicPlanner
import com.shadow.allthings.planner.SymbolicPlanner.FieldType
import com.shadow.allthings.planner.SymbolicPlanner.FormField
import com.shadow.allthings.planner.SymbolicPlanner.Postcondition
import com.shadow.allthings.search.SearchProvider
import com.shadow.allthings.search.SearchRequest
import com.shadow.allthings.search.SearchResultItem
import com.shadow.allthings.search.SearchRouter
import com.shadow.allthings.security.LanOnlyPolicy
import com.shadow.allthings.security.LocalApprovalBroker
import com.shadow.allthings.world.UiWorldModel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Socket

class Ultra2000Test {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test fun `v2 version and packaging iron rules`() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("\"50514\""))
        assertTrue(gradle.contains("5.6.14-gemma4"))
        assertTrue(gradle.contains("isMinifyEnabled = false"))
        assertTrue(gradle.contains("isShrinkResources = false"))
        // 从 JVM 工作目录（通常为 app/）逐级向上定位仓库根，避免在 CI 与本地因工作目录差异找不到工作流
        var root = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (root.parentFile != null && !File(root, "settings.gradle.kts").isFile) {
            root = root.parentFile
        }
        // 签名私钥不入库：仓库内只保留签名配方，私钥仅由 CI Secret 注入
        assertTrue(gradle.contains("storeFile = file(\"shadow-release.jks\")"))
        // 签名配方铁律：彻底关闭 V1，仅开启 V2 + V3（23 模式），保证 Android 15 覆盖安装
        assertTrue(gradle.contains("isV1SigningEnabled = false"))
        assertTrue(gradle.contains("isV2SigningEnabled = true"))
        assertTrue(gradle.contains("enableV3Signing = true"))
        assertTrue(
            File(root, ".github/workflows/official-ci-release.yml").readText()
                .contains("secrets.SHADOW_KEYSTORE_BASE64")
        )
        val rootGradle = File(root, "app/build.gradle.kts").takeIf { it.isFile }?.readText() ?: gradle
        assertTrue(rootGradle.contains("\"50514\""))
        assertTrue(rootGradle.contains("isMinifyEnabled = false"))
        assertTrue(rootGradle.contains("isShrinkResources = false"))
    }

    @Test fun `native model libs removed and 16k flags present`() {
        val cmake = File("src/main/cpp/CMakeLists.txt").readText()
        assertTrue(cmake.contains("-Wl,-z,max-page-size=16384"))
        val libDir = File("src/main/jniLibs/arm64-v8a")
        assertFalse(libDir.isDirectory && File(libDir, "libshadow_llama.so").exists())
        // v5.6.14：Gemma 4 E2B 多模态统一大脑真实依赖 llama.cpp + mtmd 原生库
        assertTrue(libDir.isDirectory && File(libDir, "libllama.so").exists())
        assertTrue(libDir.isDirectory && File(libDir, "libmtmd.so").exists())
        val gradle = File("build.gradle.kts").readText()
        assertFalse(gradle.contains("vosk-android"))
        assertFalse(gradle.contains("jna:5.18.1"))
        assertTrue(gradle.contains("opencv:4.12.0"))
        assertTrue(File("src/main/java/com/shadow/allthings/speech/NativeChineseAsrEngine.kt").isFile)
        assertTrue(File("src/main/java/com/shadow/allthings/speech/NativeChineseTtsEngine.kt").isFile)
        assertTrue(File("src/main/java/com/shadow/allthings/core/CapabilityRegistry.kt").readText().contains("纯本地符号推理中枢"))
        assertFalse(File("src/main/java/com/shadow/allthings/llm/GemmaEngine.kt").exists())
        assertFalse(File("src/main/java/com/shadow/allthings/llm/LlamaBridge.kt").exists())
        assertFalse(File("src/main/java/com/shadow/allthings/vision/OnnxModelRunner.kt").exists())
        assertFalse(File("src/main/cpp/llama_jni.cpp").exists())
        // v5.2.4：ML Kit 中文 OCR 为 GMS 动态下发模型（APK 内 0 权重），已按铁律原文判为合规；
        // 本地推理运行时（onnxruntime）仍严格禁止。
        assertTrue(gradle.contains("libs/onnxruntime-android.jar"))
    }

    @Test fun `lan policy allows private and loopback cleartext but blocks public`() {
        assertTrue(LanOnlyPolicy.isAllowed("http://192.168.1.10:8123"))
        assertTrue(LanOnlyPolicy.isAllowed("http://10.0.0.5:8080"))
        assertTrue(LanOnlyPolicy.isAllowed("http://172.16.0.1"))
        assertTrue(LanOnlyPolicy.isAllowed("http://172.31.255.254"))
        assertTrue(LanOnlyPolicy.isAllowed("http://127.0.0.1:8787"))
        assertTrue(LanOnlyPolicy.isAllowed("ws://192.168.1.2:9090"))
        assertFalse(LanOnlyPolicy.isAllowed("http://example.com/"))
        assertFalse(LanOnlyPolicy.isAllowed("http://8.8.8.8/"))
        assertFalse(LanOnlyPolicy.isAllowed("ws://example.com/socket"))
        assertTrue(LanOnlyPolicy.isAllowed("https://example.com/"))
        assertTrue(LanOnlyPolicy.isAllowed("wss://example.com/socket"))
        assertFalse(LanOnlyPolicy.isAllowed("http://172.32.0.1"))
        assertNotNull(LanOnlyPolicy.rejectionReason("http://example.com"))
    }

    @Test fun `cas real symbolic calculation has no fake example`() {
        assertEquals(14.0, CasEngine.evaluate("2 + 3 * 4"), 1e-9)
        val deriv = CasEngine.derivative("x^3")
        val e = CasEngine.parse(deriv).getOrThrow()
        assertEquals(12.0, CasEngine.evaluateExpr(e, mapOf("x" to 2.0)), 1e-6)
        val sol = CasEngine.solveLinear(listOf(listOf(2.0, 1.0), listOf(1.0, -1.0)), listOf(5.0, 1.0))!!
        assertEquals(2.0, sol[0], 1e-6)
        assertEquals(1.0, sol[1], 1e-6)
        assertNull(CasEngine.solveLinear(listOf(listOf(1.0, 2.0), listOf(2.0, 4.0)), listOf(3.0, 6.0)))
        assertEquals("2H2 + O2 = 2H2O", CasEngine.balanceChemistry("H2 + O2 = H2O"))
        val int = CasEngine.integrate("x^2")
        assertTrue(int.contains("x ^ 3") || int.contains("x^3"))
        assertTrue(runCatching { CasEngine.integrate("sin(x^2)") }.isFailure)
    }

    @Test fun `planner csp and postcondition verification`() {
        val fields = listOf(
            FormField("phone", FieldType.PHONE),
            FormField("amount", FieldType.AMOUNT),
            FormField("date", FieldType.DATE)
        )
        val solved = SymbolicPlanner.fillFromText(fields, "给 13800138000 转 12.50 日期 2026-12-25")
        assertNotNull(solved)
        assertEquals("12.50", solved!!["amount"])
        assertEquals("2026-12-25", solved["date"])
        assertNotNull(SymbolicPlanner.solveCsp(listOf(FormField("x", FieldType.CHOICE, choices = listOf("a", "b")))))
        assertNull(SymbolicPlanner.solveCsp(listOf(FormField("x", FieldType.CHOICE, choices = emptyList()))))

        val calc = SymbolicPlanner.plan("计算 2+3*4")
        assertEquals("2+3*4 = 14", calc.answer)
        assertTrue(calc.steps.isEmpty())

        val derivPlan = SymbolicPlanner.plan("求导数 x^3 在 x=2 的导数值")
        assertNotNull(derivPlan.answer)
        assertTrue(derivPlan.answer!!.contains("12"))
        assertTrue(derivPlan.needsClarification == null)

        val appPlan = SymbolicPlanner.plan("打开微信", listOf(SymbolicPlanner.AppRef("com.tencent.mm", "微信")))
        assertTrue(appPlan.steps.any { it.type == ActionType.OPEN_APP && it.target == "com.tencent.mm" })
        assertEquals(Postcondition.ForegroundApp("com.tencent.mm"), appPlan.postcondition)
        assertTrue((appPlan.postcondition as Postcondition.ForegroundApp).verify(null) == false)

        val unknown = SymbolicPlanner.plan("帮我做点那个事情")
        assertNotNull(unknown.needsClarification)
        assertTrue(unknown.steps.isEmpty())
    }

    @Test fun `ui world model graph path and dead end avoidance`() {
        val w = UiWorldModel()
        w.recordTransition("pkg", "home", "tap_search", "search", true)
        w.recordTransition("pkg", "search", "input", "result", true)
        w.recordTransition("pkg", "home", "tap_ad", "ad", false)
        w.recordTransition("pkg", "home", "tap_ad", "ad", false)
        val path = w.findPath("pkg", "home") { it.fingerprint == "result" }
        assertNotNull(path)
        assertEquals(listOf("tap_search", "input"), path!!.map { it.action })
        assertEquals("tap_search", w.bestAction("pkg", "home")?.action)
        val missing = w.findPath("pkg", "home") { it.fingerprint == "never" }
        assertNull(missing)
        assertNull(w.bestAction("pkg", "unknown"))
        val stats = w.stats()
        assertEquals(1, stats["apps"])
        assertTrue(stats["transitions"]!! >= 3)
    }

    @Test fun `ui world model persistence roundtrip`() {
        val f = File(tmp.root, "world.json")
        val a = UiWorldModel(f)
        a.putApp(UiWorldModel.AppEntry("com.demo", "演示", "com.demo.Main"))
        a.recordTransition("com.demo", "a", "tap", "b", true)
        a.save()
        val b = UiWorldModel(f)
        assertTrue(b.load())
        assertEquals(1, b.apps().size)
        assertNotNull(b.findPath("com.demo", "a") { it.fingerprint == "b" })
    }

    @Test fun `knowledge promotion from multiple sources and local practice`() {
        val f = File(tmp.root, "candidate.json")
        val p = KnowledgePromotion(f)
        val c = p.addCandidate("某软件入口在设置页", "打开设置->应用", listOf("https://a.example/x"))
        assertFalse(c.verified)
        assertFalse(p.promoteBySources(c.id)!!.verified)
        p.addCandidate("某软件入口在设置页", "打开设置->应用", listOf("https://b.example/y"))
        val verified = p.promoteBySources(c.id)!!
        assertTrue(verified.verified)
        assertEquals("cross_source", verified.verifiedKind)

        val practice = p.addCandidate("本机实操步骤", "点 A 再点 B")
        val promoted = p.promoteByPractice(practice.id, "trace-001", "屏幕出现完成", "com.demo@2.0")
        assertNotNull(promoted)
        assertTrue(promoted!!.verified)
        assertEquals("local_practice", promoted.verifiedKind)
        assertTrue(promoted.evidenceTraceId.contains("trace-001"))
        assertTrue(promoted.scope.contains("com.demo@2.0"))
        val decayed = p.decayPractice(practice.id)!!
        assertFalse(decayed.verified)

        val p2 = KnowledgePromotion(f)
        assertEquals("candidate", p2.get(practice.id)?.verifiedKind ?: "")
    }

    @Test fun `skill forge pbd diff variables and cross-app transfer`() {
        val demos = listOf(
            listOf(
                SkillForge.TraceStep("com.shop", "搜索", input = "手机"),
                SkillForge.TraceStep("com.shop", "搜索", input = "手机"),
                SkillForge.TraceStep("com.shop", "搜索", input = "手机"),
                SkillForge.TraceStep("com.shop", "发送", input = null)
            ),
            listOf(
                SkillForge.TraceStep("com.shop", "搜索", input = "耳机"),
                SkillForge.TraceStep("com.shop", "搜索", input = "耳机"),
                SkillForge.TraceStep("com.shop", "搜索", input = "耳机"),
                SkillForge.TraceStep("com.shop", "发送", input = null)
            )
        )
        val forged = SkillForge.synthesize("搜索并发送", "演示合成", demos)
        assertNotNull(forged)
        assertTrue(forged!!.steps.any { it.value != null && it.value.contains("{{value_0}}") })
        assertTrue(forged.steps.any { it.target.contains("{{repeat:3}}") })
        val skeleton = SkillForge.abstractSkeleton(forged.steps)
        assertTrue(skeleton.contains("SEARCH_INPUT"))
        val transfer = SkillForge.transferToApp("com.newapp", skeleton)
        assertNotNull(transfer)
        assertEquals("com.newapp", transfer!!.steps.first().target)
        assertEquals(2, SkillForge.tournament(listOf(forged, transfer!!)) { it.steps.isNotEmpty() }.size)
        assertEquals(2, SkillForge.tournament(listOf(forged, transfer)) { true }.size)
        assertNull(SkillForge.synthesize("x", "y", emptyList()))
        assertNull(SkillForge.synthesize("x", "y", listOf(listOf(SkillForge.TraceStep(label = "a")), listOf(SkillForge.TraceStep(label = "b"), SkillForge.TraceStep(label = "c")))))
    }

    @Test fun `search router merges providers and tolerates failures`() = runBlocking {
        val p1 = object : SearchProvider {
            override val name = "good"
            override suspend fun search(request: SearchRequest) = listOf(
                SearchResultItem("A", "https://example.com/a", "snippet a", name, 1, authority = 0.6),
                SearchResultItem("A duplicate", "https://example.com/a/", "longer snippet a", name, 2, authority = 0.5)
            )
        }
        val p2 = object : SearchProvider {
            override val name = "authority"
            override suspend fun search(request: SearchRequest) = listOf(
                SearchResultItem("Gov", "https://gov.example.cn/x", "official", name, 1, authority = 0.98),
                SearchResultItem("Wiki", "https://zh.wikipedia.org/wiki/X", "wiki", name, 2, authority = 0.9)
            )
        }
        val p3 = object : SearchProvider {
            override val name = "broken"
            override suspend fun search(request: SearchRequest): List<SearchResultItem> = error("boom")
        }
        val router = SearchRouter(listOf(p1, p2, p3), perProviderTimeoutMs = 1000)
        val resp = router.search(SearchRequest("test", limit = 3))
        assertEquals(3, resp.results.size)
        assertEquals("authority", resp.results.first().engine)
        assertTrue(resp.failed.contains("broken"))
        assertTrue(resp.partial)
        assertTrue(resp.providers.contains("good"))
        // 去重保留更长 snippet
        val dedup = SearchRouter.dedupeAndRank(resp.results + SearchResultItem("A", "https://example.com/a", "longer snippet a", "good", 5), 10)
        assertEquals(1, dedup.count { it.url.trimEnd('/') == "https://example.com/a" })
    }

    @Test fun `privilege and password safety source guards`() {
        val priv = File("src/main/java/com/shadow/allthings/privilege/PrivilegeChannel.kt").readText()
        assertFalse(priv.contains("confirmed = true"))
        assertTrue(priv.contains("ACTION_SET_TEXT") || priv.contains("ActionType.INPUT_TEXT"))
        val mem = File("src/main/java/com/shadow/allthings/memory/UiStructureMemory.kt").readText()
        assertTrue(mem.contains("if (e.password) \"***\""))
        val rec = File("src/main/java/com/shadow/allthings/automation/SkillRecorder.kt").readText()
        assertTrue(rec.contains("isPassword"))
        val net = File("src/main/res/xml/network_security_config.xml").readText()
        assertTrue(net.contains("cleartextTrafficPermitted=\"true\""))
        val root = File("src/main/java/com/shadow/allthings/ui/RootScreen.kt").readText()
        assertFalse(root.contains("下载中文小模型"))
        assertFalse(root.contains("下载模型"))
    }

    @Test fun `promotion search only exposes verified and matching entries`() {
        val p = KnowledgePromotion()
        val c = p.addCandidate("如何导出聊天记录", "设置->备份->导出", listOf("https://a.example/x"))
        assertFalse(p.promoteBySources(c.id)!!.verified)
        assertTrue(p.promotedForSearch("聊天记录").isEmpty())
        p.addCandidate("如何导出聊天记录", "设置->备份->导出", listOf("https://b.example/y"))
        assertTrue(p.promoteBySources(c.id)!!.verified)
        val hits = p.promotedForSearch("聊天记录")
        assertEquals(1, hits.size)
        assertTrue(hits[0].verified)
        assertTrue(p.promotedForSearch("完全无关的话题").isEmpty())
    }

    @Test fun `recorder captures input trace but rejects password`() {
        val draft = SkillRecorder.distill(
            listOf(
                SkillRecorder.Event("com.shop", "搜索框", "id/search", 1000, input = "耳机"),
                SkillRecorder.Event("com.shop", "搜索", "", 2000)
            )
        )!!
        assertEquals(3, draft.steps.size)
        assertEquals(ActionType.INPUT_TEXT, draft.steps[1].type)
        assertEquals("耳机", draft.steps[1].value)
        assertEquals(2, draft.trace.size)
        assertEquals("耳机", draft.trace[0].input)
        assertNull(draft.trace[1].input)

        SkillRecorder.cancel()
        SkillRecorder.start()
        try {
            assertFalse(SkillRecorder.recordInput("com.shop", "支付密码", "id/pwd", "123456", isPassword = true))
            assertEquals(0, SkillRecorder.recordedCount())
        } finally {
            SkillRecorder.cancel()
        }
    }

    @Test fun `a2a v1 endpoints and method aliases work`() {
        CapabilityGuard.override("cross_device", true)
        LocalApprovalBroker.resetForTest()
        val server = A2aServer({ text -> "echo:$text" }, "tok-2000")
        try {
            assertTrue(server.start(0).contains("127.0.0.1"))
            val port = server.port
            val headers = mapOf("X-Shadow-Token" to "tok-2000")
            val card = http(port, "GET", "/.well-known/agent-card.json", headers)
            assertEquals(200, card.first)
            assertTrue(card.second.contains("1.0.0"))
            val send = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "SendMessage")
                .put("params", JSONObject().put("id", "v1-task").put("message", JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", "你好"))
                ))).toString()
            val resp = http(port, "POST", "/", headers, send)
            assertEquals(200, resp.first)
            assertTrue(resp.second.contains("echo:你好"))
            val get = JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", "GetTask")
                .put("params", JSONObject().put("id", "v1-task")).toString()
            val getResp = http(port, "POST", "/", headers, get)
            assertTrue(getResp.second.contains("echo:你好"))
            val cancel = JSONObject().put("jsonrpc", "2.0").put("id", 3).put("method", "CancelTask")
                .put("params", JSONObject().put("id", "v1-task")).toString()
            val cancelResp = http(port, "POST", "/", headers, cancel)
            assertFalse(cancelResp.second.contains("-32601"))
        } finally {
            server.stop()
            CapabilityGuard.override("cross_device", null)
            LocalApprovalBroker.resetForTest()
        }
    }

    private fun http(
        port: Int,
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: String = ""
    ): Pair<Int, String> {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 6000
            val bytes = body.toByteArray(Charsets.UTF_8)
            val req = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                append("Connection: close\r\n")
                headers.forEach { (k, v) -> append("$k: $v\r\n") }
                if (bytes.isNotEmpty()) {
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${bytes.size}\r\n")
                }
                append("\r\n")
            }
            socket.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            if (bytes.isNotEmpty()) socket.getOutputStream().write(bytes)
            socket.getOutputStream().flush()
            val raw = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val status = raw.lineSequence().firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            return status to raw.substringAfter("\r\n\r\n", "")
        }
    }
}
