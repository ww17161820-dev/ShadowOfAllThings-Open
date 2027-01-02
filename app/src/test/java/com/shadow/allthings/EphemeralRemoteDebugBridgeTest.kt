package com.shadow.allthings

import com.shadow.allthings.debug.DebugActivity
import com.shadow.allthings.debug.DebugGate
import com.shadow.allthings.debug.DebugRelayConfig
import com.shadow.allthings.debug.EphemeralRemoteDebugBridge
import com.shadow.allthings.debug.LiveRuntimeConfig
import com.shadow.allthings.debug.OrganStatus
import com.shadow.allthings.debug.PublicDebugRelayConfig
import com.shadow.allthings.debug.TunnelCrypto
import com.shadow.allthings.life.LifeMemoryStore
import com.shadow.allthings.living.LivingSoul
import com.shadow.allthings.living.LivingSoulStore
import com.shadow.allthings.living.SkillStatus
import com.shadow.allthings.living.WeaveResult
import com.shadow.allthings.living.WorldLivingOs
import com.shadow.allthings.research.CompositeSink
import com.shadow.allthings.research.LambdaResearchEngine
import com.shadow.allthings.research.LivingSoulSink
import com.shadow.allthings.research.ResearchSource
import com.shadow.allthings.research.WebResearchOrchestrator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * v3.1.1 验收：专属调试链接与一次性钥匙、超时自动作废、手动秒断、实时动作围观日志、
 * 手机当场热修复参数热生效、支付/隐私 403 物理拦截、技能卡重启恢复与全链路归魂。
 */
class EphemeralRemoteDebugBridgeTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "app/src/main/java").exists() && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun newBridge(
        clock: () -> Long,
        config: LiveRuntimeConfig,
        events: MutableList<String> = ArrayList()
    ): EphemeralRemoteDebugBridge = EphemeralRemoteDebugBridge(
        ttlMs = 60_000L,
        clock = clock,
        bindHost = "127.0.0.1",
        preferredPort = 0,
        config = config,
        organProvider = {
            listOf(
                OrganStatus("voice_ears", "语音耳朵", "监听中", "ASR 就绪", clock()),
                OrganStatus("brain", "对话大脑", "在线", "本地规则大脑", clock())
            )
        },
        logsProvider = { listOf("最近错误：无", "启动检查完成") },
        selfCheckProvider = { "真机全器官自检完成" },
        addressProvider = { "127.0.0.1" },
        onEvent = { kind, msg -> events.add("$kind:$msg") }
    )

    @Test
    fun generatesLinkAndOneTimeKeyWithSixtyMinuteDefaultCard() {
        var now = 1_000_000L
        val config = LiveRuntimeConfig(clock = { now })
        val bridge = newBridge({ now }, config)
        try {
            val card = bridge.start(now = now).getOrThrow()
            assertTrue(card.key.startsWith(EphemeralRemoteDebugBridge.KEY_PREFIX))
            val hex = card.key.removePrefix(EphemeralRemoteDebugBridge.KEY_PREFIX)
            assertEquals(64, hex.length)
            assertTrue(hex.all { it in "0123456789abcdef" })
            assertTrue(card.link.contains(card.sessionId))
            assertTrue(card.link.contains("http://127.0.0.1:"))
            assertEquals(60 * 60 * 1000L, EphemeralRemoteDebugBridge.DEFAULT_TTL_MS)
            assertEquals(60_000L, card.ttlMs)
            // 本测试显式用 60 秒 TTL，卡片内容与倒计时格式完整
            assertTrue(card.copyText(now).contains("通道链接：${card.link}"))
            assertTrue(card.copyText(now).contains("一次性钥匙：${card.key}"))
            assertTrue(card.copyText(now).contains("60 秒"))
            assertTrue(bridge.isActive(now))

            // 错误钥匙 401，正确钥匙可进入内部体检室
            val wrong = bridge.handleHttp("GET", "/debug?v=1&sid=${card.sessionId}", mapOf("X-Shadow-Debug-Key" to "shd_dbg_wrong"), now = now)
            assertEquals(401, wrong.code)
            val ok = bridge.handleHttp("GET", "/debug?v=1&sid=${card.sessionId}", mapOf("X-Shadow-Debug-Key" to card.key), now = now)
            assertEquals(200, ok.code)
            assertTrue(ok.body.contains("万物之影"))
            assertTrue(ok.body.contains("voice_ears"))
            assertTrue(ok.body.contains("brain"))
            assertTrue(bridge.auditLog().any { it.action == "status" && it.allowed })
        } finally {
            bridge.revoke(now = now)
        }
    }

    @Test
    fun realSocketServesHealthRoomAndActivityStream() {
        var now = 2_000_000L
        val config = LiveRuntimeConfig(clock = { now })
        val bridge = newBridge({ now }, config)
        try {
            val card = bridge.start(now = now).getOrThrow()
            val conn = (URL(card.link).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 2000
                setRequestProperty("X-Shadow-Debug-Key", card.key)
            }
            val code = conn.responseCode
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            assertEquals(200, code)
            assertTrue(body.contains("voice_ears"))
            // 实时动作流水条记录远端读取行为
            val feed = bridge.activity()
            assertTrue(feed.any { it.step.contains("全器官运行状态体检") })
            val snap = bridge.snapshot(now)
            assertTrue(snap.activity.isNotEmpty())
            assertTrue(snap.auditCount >= 1)
        } finally {
            bridge.revoke(now = now)
        }
    }

    @Test
    fun expiresAutomaticallyAndManualRevokeDestroysImmediately() {
        var now = 3_000_000L
        val config = LiveRuntimeConfig(clock = { now })
        val events = ArrayList<String>()
        val bridge = newBridge({ now }, config, events)
        val card = bridge.start(now = now).getOrThrow()
        now += 60_001L
        assertFalse(bridge.isActive(now))
        assertNull(bridge.card(now))
        val afterExpire = bridge.handleHttp("GET", "/debug?v=1&sid=${card.sessionId}", mapOf("X-Shadow-Debug-Key" to card.key), now = now)
        assertEquals(410, afterExpire.code)
        assertTrue(bridge.snapshot(now).key.isEmpty())
        assertTrue(bridge.auditLog().any { it.action == "channel_revoke" && it.reason.contains("超时") })
        assertTrue(events.any { it.startsWith("debug_channel_revoke") })

        // 手动秒断：立即销毁通道与钥匙；随后仍可重新生成
        now += 10_000L
        val card2 = bridge.start(now = now).getOrThrow()
        assertTrue(bridge.isActive(now))
        assertTrue(bridge.revoke("手动秒断测试", now = now))
        assertFalse(bridge.isActive(now))
        assertTrue(bridge.snapshot(now).key.isEmpty())
        assertEquals(410, bridge.handleHttp("GET", "/debug", mapOf("X-Shadow-Debug-Key" to card2.key), now = now).code)
        assertTrue(bridge.auditLog().any { it.action == "channel_revoke" && it.reason.contains("手动秒断") })
        assertTrue(bridge.start(now = now).isSuccess)
        bridge.revoke("test cleanup", now = now)
    }

    @Test
    fun hotfixAppliesRuntimeConfigZeroSecondAndPersistsToDisk() {
        var now = 4_000_000L
        val file = File.createTempFile("shadow_live_cfg_", ".properties")
        file.delete()
        try {
            val config = LiveRuntimeConfig(file, clock = { now })
            val bridge = newBridge({ now }, config)
            val seen = ArrayList<Float>()
            config.addListener { seen.add(it.ttsRate) }
            try {
                val card = bridge.start(now = now).getOrThrow()
                val headers = mapOf("X-Shadow-Debug-Key" to card.key)
                val patch = """
                    {"source":"cloud-tool","tts.rate":"1.25","tts.volume":"0.65","tts.engine":"native",
                     "asr.sensitivity":"1.4","asr.silenceMs":"360","voice.bargeInThreshold":"850",
                     "voice.bargeInFrames":"3","vision.fps":"12","a11y.tapOffsetX":"6",
                     "a11y.tapOffsetY":"-4","a11y.swipeOffsetY":"12","skill.maxSteps":"8",
                     "skill.strictVerify":"false","skill.autoLearn":"false","skill.retryCount":"2"}
                """.trimIndent()
                val resp = bridge.handleHttp("POST", "/v1/debug/hotfix", headers, patch, now = now)
                assertEquals(200, resp.code)
                val cfg = config.current()
                assertEquals(1.25f, cfg.ttsRate, 0.001f)
                assertEquals(0.65f, cfg.ttsVolume, 0.001f)
                assertEquals("native", cfg.ttsEngine)
                assertEquals(1.4f, cfg.asrSensitivity, 0.001f)
                assertEquals(360, cfg.asrSilenceMs)
                assertEquals(850.0, cfg.bargeInThreshold, 0.001)
                assertEquals(3, cfg.bargeInFrames)
                assertEquals(12, cfg.visionFps)
                assertEquals(6, cfg.a11yTapOffsetX)
                assertEquals(-4, cfg.a11yTapOffsetY)
                assertEquals(12, cfg.a11ySwipeOffsetY)
                assertEquals(8, cfg.skillMaxSteps)
                assertFalse(cfg.skillStrictVerify)
                assertFalse(cfg.skillAutoLearn)
                assertEquals(2, cfg.skillRetryCount)
                assertEquals(1L, cfg.revision)
                assertEquals("cloud-tool", cfg.updatedBy)
                // 监听者当场收到热更新（0 秒热生效），磁盘文件同步落盘
                assertEquals(listOf(1.25f), seen)
                assertTrue(file.isFile && file.length() > 0L)
                assertTrue(bridge.activity().any { it.step.contains("手机当场热修复调优") })
                assertTrue(bridge.auditLog().any { it.action == "hotfix_applied" && it.allowed })

                // 重新加载持久化文件仍是热更新后的值（重启不丢）
                val reloaded = LiveRuntimeConfig(file, clock = { now })
                assertEquals(1.25f, reloaded.current().ttsRate, 0.001f)
                assertEquals(8, reloaded.current().skillMaxSteps)

                // 非法值逐项拒绝，不会污染配置
                val bad = bridge.handleHttp(
                    "POST", "/v1/debug/hotfix", headers,
                    """{"tts.rate":"99","unknown.key":"x"}""", now = now
                )
                assertEquals(400, bad.code)
                assertEquals(1.25f, config.current().ttsRate, 0.001f)

                // 再下发一组合法补丁，revision 递增且立即生效
                val second = bridge.handleHttp(
                    "POST", "/v1/debug/hotfix", headers,
                    """{"skillRules":{"maxSteps":"4","retryCount":"1"},"visionFps":"20"}""",
                    now = now
                )
                assertEquals(200, second.code)
                assertEquals(4, config.current().skillMaxSteps)
                assertEquals(1, config.current().skillRetryCount)
                assertEquals(20, config.current().visionFps)
                assertEquals(2L, config.current().revision)
                assertEquals(2, seen.size)
            } finally {
                bridge.revoke(now = now)
            }
        } finally {
            file.delete()
            File(file.parentFile, "${file.name}.tmp").delete()
        }
    }

    @Test
    fun ironGatePhysicallyRejectsPaymentWith403Audit() {
        var now = 5_000_000L
        val config = LiveRuntimeConfig(clock = { now })
        val events = ArrayList<String>()
        val bridge = newBridge({ now }, config, events)
        try {
            val card = bridge.start(now = now).getOrThrow()
            val headers = mapOf("X-Shadow-Debug-Key" to card.key)
            val forbidden = listOf(
                Triple("POST", "/v1/debug/hotfix", """{"action":"转账付款","password":"123456"}"""),
                Triple("POST", "/v1/debug/control", """{"action":"input","text":"请输入支付密码"}"""),
                Triple("POST", "/v1/debug/control", """{"action":"tap","x":10,"y":20,"note":"银行卡"}"""),
                Triple("GET", "/v1/debug/organ?name=pay", "")
            )
            for ((method, target, body) in forbidden) {
                val resp = bridge.handleHttp(method, target, headers, body, now = now)
                assertEquals("应 403 物理拦截：$method $target", 403, resp.code)
                assertTrue(resp.body.contains("forbidden"))
            }
            // 支付写入审计日志（allowed=false）
            val denied = bridge.auditLog().filter { !it.allowed }
            assertTrue(denied.size >= forbidden.size)
            assertTrue(denied.any { it.reason.contains("支付") })
            assertTrue(bridge.activity().any { it.step.contains("物理拦截 403") })
            assertTrue(events.any { it.startsWith("debug_guard_blocked") })
            // 即使不带钥匙的禁止请求也必须先被 403 门禁拦截，而非泄露其它状态
            val unauthBlocked = bridge.handleHttp(
                "POST", "/v1/debug/control", emptyMap(),
                """{"action":"tap","text":"银行卡"}""", now = now
            )
            assertEquals(403, unauthBlocked.code)
            // 门禁规则可独立校验：正常聊天与应用内调试动作全部放行
            assertNotNull(DebugGate.check("POST", "/v1/debug/hotfix", "", """{"transfer":"1"}"""))
            assertNull(DebugGate.check("POST", "/v1/debug/control", "", """{"action":"click_text","text":"微信"}"""))
            assertNull(DebugGate.check("POST", "/v1/debug/control", "", """{"action":"input","text":"正常聊天您好"}"""))
            assertNull(DebugGate.check("POST", "/v1/debug/control", "", """{"action":"ask","text":"查知识库"}"""))
            assertNull(DebugGate.check("GET", "/v1/debug/status", "v=1&sid=abc", ""))
        } finally {
            bridge.revoke(now = now)
        }
    }

    @Test
    fun controlEndpointExecutesFullInAppTakeoverAndAudits() {
        var now = 5_500_000L
        val config = LiveRuntimeConfig(clock = { now })
        val events = ArrayList<String>()
        val seen = ArrayList<org.json.JSONObject>()
        val bridge = EphemeralRemoteDebugBridge(
            clock = { now },
            config = config,
            controlHandler = { req ->
                seen.add(req)
                val action = req.optString("action")
                when (action) {
                    "tap" -> org.json.JSONObject().put("ok", true).put("detail", "已点击 (120,240) 并验证界面变化").put("code", 200)
                    "ask" -> org.json.JSONObject().put("ok", true).put("detail", "对话大脑回复：已就绪").put("code", 200)
                    "screen" -> org.json.JSONObject().put("ok", true).put("detail", "读取屏幕成功：12 个节点").put("code", 200)
                    else -> org.json.JSONObject().put("ok", false).put("detail", "未知动作").put("code", 400)
                }
            },
            onEvent = { kind, msg -> events.add("$kind:$msg") }
        )
        try {
            val card = bridge.start(now = now).getOrThrow()
            val headers = mapOf("X-Shadow-Debug-Key" to card.key)
            val tap = bridge.handleHttp(
                "POST", "/v1/debug/control", headers,
                """{"action":"tap","x":120,"y":240}""", now = now
            )
            assertEquals(200, tap.code)
            assertTrue(tap.body.contains("已点击"))
            assertEquals("tap", seen.last().optString("action"))
            assertTrue(bridge.activity().any { it.organ == "接管" && it.step.contains("tap") })
            assertTrue(bridge.auditLog().any { it.action == "control:tap" && it.allowed })
            assertTrue(events.any { it.startsWith("debug_control") })

            val ask = bridge.handleHttp(
                "POST", "/v1/debug/control", headers,
                """{"action":"ask","text":"查看语音耳朵状态"}""", now = now
            )
            assertEquals(200, ask.code)
            assertTrue(ask.body.contains("对话大脑回复"))
            assertTrue(bridge.activity().any { it.step.contains("ask") })

            val blocked = bridge.handleHttp(
                "POST", "/v1/debug/control", headers,
                """{"action":"tap","x":1,"y":2,"note":"支付"}""", now = now
            )
            assertEquals(403, blocked.code)
            assertEquals(2, seen.size)

            val badJson = bridge.handleHttp("POST", "/v1/debug/control", headers, "not-json", now = now)
            assertEquals(400, badJson.code)
            val badAction = bridge.handleHttp("POST", "/v1/debug/control", headers, """{"action":"unknown"}""", now = now)
            assertEquals(400, badAction.code)
        } finally {
            bridge.revoke(now = now)
        }
    }

    @Test
    fun relayTunnelModeMarksCardAsEncryptedReverseTunnelWhenRelayReachable() {
        var now = 6_000_000L
        val relayServer = java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        val relayThread = Thread {
            runCatching {
                val s = relayServer.accept()
                s.use { sock ->
                    val inp = java.io.DataInputStream(sock.getInputStream())
                    val out = java.io.DataOutputStream(sock.getOutputStream())
                    assertEquals("SHADOW_DBG_RELAY_V1", inp.readUTF())
                    inp.readUTF()
                    inp.readUTF()
                    out.writeUTF("OK")
                    out.flush()
                    Thread.sleep(300)
                }
            }
        }.apply { isDaemon = true; start() }
        val config = LiveRuntimeConfig(clock = { now })
        val bridge = newBridge({ now }, config)
        try {
            val card = bridge.start(
                relay = DebugRelayConfig("127.0.0.1", relayServer.localPort, "https://relay.example.test"),
                now = now
            ).getOrThrow()
            assertTrue(card.mode.contains("加密反向隧道"))
            assertTrue(card.link.startsWith("https://relay.example.test/debug/"))
            assertTrue(card.link.contains(card.sessionId))
        } finally {
            bridge.revoke(now = now)
            runCatching { relayServer.close() }
            relayThread.join(500)
        }
    }

    @Test
    fun publicRelayTunnelGeneratesPublicLinkAndExecutesEncryptedEndToEndRequest() {
        var now = 7_000_000L
        val config = LiveRuntimeConfig(clock = { now })
        val bridge = newBridge({ now }, config)
        val queuedBlob = AtomicReference<String>("")
        val responseLatch = CountDownLatch(1)
        val responseBlob = AtomicReference<String>("")
        val closed = AtomicBoolean(false)
        val fakeRelay = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val relayRunning = AtomicBoolean(true)
        fun readLine(inp: BufferedInputStream): String? {
            val sb = StringBuilder()
            var last = -1
            while (true) {
                val b = inp.read()
                if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                if (b == '\n'.code) {
                    if (last == '\r'.code) sb.setLength(sb.length - 1)
                    return sb.toString()
                }
                if (sb.length > 8192) return null
                sb.append(b.toChar())
                last = b
            }
        }
        fun handleFakeRelay(sock: java.net.Socket) {
            sock.use { s ->
                val inp = BufferedInputStream(s.getInputStream())
                val out = BufferedOutputStream(s.getOutputStream())
                val requestLine = readLine(inp) ?: return@use
                val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
                var contentLength = 0
                while (true) {
                    val h = readLine(inp) ?: break
                    if (h.isEmpty()) break
                    if (h.lowercase().startsWith("content-length:")) {
                        contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                }
                val body = if (contentLength > 0) {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = inp.read(buf, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    String(buf, 0, read, Charsets.UTF_8)
                } else ""
                val json = runCatching { org.json.JSONObject(body) }.getOrNull() ?: org.json.JSONObject()
                var code = 200
                val resp = when (path) {
                    "/relay/v2/register" -> if (json.optString("sid").isNotBlank() && json.optString("token").isNotBlank()) {
                        """{"ok":true}"""
                    } else {
                        code = 400; """{"ok":false}"""
                    }
                    "/relay/v2/poll" -> {
                        val blob = queuedBlob.getAndSet("")
                        if (blob.isBlank()) """{"ok":true,"req":null}"""
                        else """{"ok":true,"req":{"id":"req-1","blob":${org.json.JSONObject.quote(blob)}}}"""
                    }
                    "/relay/v2/respond" -> {
                        if (json.optString("id") == "req-1") {
                            responseBlob.set(json.optString("blob"))
                            responseLatch.countDown()
                        }
                        """{"ok":true}"""
                    }
                    "/relay/v2/close" -> { closed.set(true); """{"ok":true}""" }
                    else -> { code = 404; """{"ok":false}""" }
                }
                val bytes = resp.toByteArray(Charsets.UTF_8)
                val head = "HTTP/1.1 $code OK\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.US_ASCII))
                out.write(bytes)
                out.flush()
            }
        }
        val relayThread = Thread {
            while (relayRunning.get() && !fakeRelay.isClosed) {
                val sock = runCatching { fakeRelay.accept() }.getOrNull() ?: continue
                runCatching { handleFakeRelay(sock) }
            }
        }.apply { isDaemon = true; start() }
        try {
            val base = "http://127.0.0.1:${fakeRelay.localPort}"
            val card = bridge.start(
                publicRelay = PublicDebugRelayConfig(base),
                now = now
            ).getOrThrow()
            assertTrue(card.mode.contains("公网"))
            assertTrue(card.mode.contains("AES-256-GCM"))
            assertTrue(card.link.startsWith("$base/debug/${card.sessionId}?lt="))
            assertTrue(card.key.startsWith(EphemeralRemoteDebugBridge.KEY_PREFIX))

            // 模拟云端工具向中继提交端到端加密请求（中继只见到密文 blob）
            val envelope = org.json.JSONObject()
                .put("method", "GET")
                .put("target", "/v1/debug/status?sid=${card.sessionId}")
                .put("headers", org.json.JSONObject().put("X-Shadow-Debug-Key", card.key))
                .put("body", "")
                .toString()
                .toByteArray(Charsets.UTF_8)
            queuedBlob.set(Base64.getEncoder().encodeToString(TunnelCrypto.encrypt(envelope, card.key)))
            assertTrue("手机应经公网轮询取回请求并回传密文响应", responseLatch.await(6, TimeUnit.SECONDS))
            val plainResp = String(
                TunnelCrypto.decrypt(Base64.getDecoder().decode(responseBlob.get()), card.key),
                Charsets.UTF_8
            )
            val respJson = org.json.JSONObject(plainResp)
            assertEquals(200, respJson.getInt("code"))
            val body = respJson.getString("body")
            assertTrue(body.contains("万物之影"))
            assertTrue(body.contains("voice_ears"))
            assertTrue(body.contains("brain"))
            assertTrue(bridge.activity().any { it.step.contains("全器官运行状态体检") })
            assertTrue(bridge.auditLog().any { it.action == "status" && it.allowed })
            assertTrue(bridge.revoke("公网隧道测试结束", now = now))
            val closeDeadline = System.currentTimeMillis() + 2000
            while (!closed.get() && System.currentTimeMillis() < closeDeadline) Thread.sleep(20)
            assertTrue("吊销后应通知中继关闭会话", closed.get())
        } finally {
            runCatching { bridge.revoke(now = now) }
            relayRunning.set(false)
            runCatching { fakeRelay.close() }
            relayThread.join(500)
        }
    }

    @Test
    fun selfMadeSkillCardsRestoreAcrossRestartWithValidSignature() {
        val file = File.createTempFile("shadow_skill_restart_", ".bin")
        file.delete()
        try {
            val store = LivingSoulStore(file, async = false)
            val os = WorldLivingOs(soul = LivingSoul(memory = LifeMemoryStore()))
            assertEquals(0, os.attachSkillPersistence(store, now = 10L))
            val result = os.weaveSkill(
                name = "整理报告",
                capabilities = listOf("open_app", "tap_text"),
                description = "打开文档并点按整理",
                approve = true,
                approver = "主人",
                now = 20L
            )
            assertTrue(result is WeaveResult.Approved)
            val card = (result as WeaveResult.Approved).draft
            assertTrue(card.active)
            assertTrue(store.loadSkills().any { it.id == card.id && it.active })
            store.close()

            // 模拟杀进程重启：新灵魂 + 新 WorldLivingOs 从同一仓库恢复已审批签名技能
            val store2 = LivingSoulStore(file, async = true)
            val rebornOs = WorldLivingOs(soul = LivingSoul(memory = LifeMemoryStore()))
            val restored = rebornOs.attachSkillPersistence(store2, now = 30L)
            assertEquals(1, restored)
            assertTrue(rebornOs.weaver.active().any { it.name == "整理报告" })
            val restoredCard = rebornOs.weaver.active().first()
            assertTrue(rebornOs.weaver.verifySignature(restoredCard))
            assertTrue(rebornOs.soul.events().any { it.kind == "skill_restore" })

            // 篡改后的技能卡重启后签名校验失败，必须自动回滚，绝不带病执行
            store2.saveSkills(listOf(restoredCard.copy(name = "被篡改的技能")))
            val store3 = LivingSoulStore(file, async = false)
            val tamperedOs = WorldLivingOs(soul = LivingSoul(memory = LifeMemoryStore()))
            val restored3 = tamperedOs.attachSkillPersistence(store3, now = 40L)
            assertEquals(1, restored3)
            assertTrue(tamperedOs.weaver.active().isEmpty())
            assertEquals(SkillStatus.ROLLED_BACK, tamperedOs.weaver.all().first().status)
            store2.close()
            store3.close()
        } finally {
            file.delete()
            File(file.parentFile, "${file.name}.skills").delete()
            File(file.parentFile, "${file.name}.skills.tmp").delete()
        }
    }

    @Test
    fun webResearchAndAutomationStepsReturnToLivingSoulTimeline() {
        val soul = LivingSoul(memory = LifeMemoryStore())
        val steps = ArrayList<String>()
        val engine = LambdaResearchEngine("fake-engine") { _, _ ->
            listOf(
                ResearchSource(
                    title = "纯原生研究资料",
                    url = "https://example.org/native",
                    snippet = "纯原生算法可以在本地完成抽取式摘要与来源核验。",
                    engine = "fake-engine"
                )
            )
        }
        val orchestrator = WebResearchOrchestrator(
            engines = listOf(engine),
            sink = CompositeSink(listOf(LivingSoulSink { soul })),
            onStep = { msg ->
                steps.add(msg)
                soul.record(com.shadow.allthings.living.WorldOrgan.BRAIN, "web_research", msg, source = "web")
            }
        )
        val finding = runBlocking { orchestrator.research("纯原生", limit = 3) }
        assertTrue(finding.hasEvidence)
        assertTrue(steps.any { it.contains("开始联网研究") })
        assertTrue(steps.any { it.contains("研究完成") })
        assertTrue(soul.events().any { it.kind == "web_research" && it.summary.contains("网页研究沉淀") })

        // 全链路归魂接线检查：自动化动作链 / 工作流 / 网页研究 / 调试通道均接入同一灵魂与落盘
        val root = repoRoot()
        val mainJava = File(root, "app/src/main/java")
        val app = File(mainJava, "com/shadow/allthings/core/ShadowApp.kt").readText() +
            File(mainJava, "com/shadow/allthings/core/ShadowRuntime.kt").readText()
        val chain = File(mainJava, "com/shadow/allthings/automation/ActionChainExecutor.kt").readText()
        val workflow = File(mainJava, "com/shadow/allthings/workflow/WorkflowEngine.kt").readText()
        val vm = File(mainJava, "com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        // 批次 F4：SubjectScreen 已迁入 :feature:subject，世界活体面板由 app 侧 SubjectRoute 注入
        val subject = File(mainJava, "com/shadow/allthings/ui/SubjectRoute.kt").readText()
        val functionCenter = File(mainJava, "com/shadow/allthings/ui/components/FunctionCenterPanel.kt").readText()
        val panel = File(mainJava, "com/shadow/allthings/ui/components/DebugBridgePanel.kt").readText()
        assertTrue(app.contains("EphemeralRemoteDebugBridge"))
        assertTrue(app.contains("LiveRuntimeConfig"))
        assertTrue(app.contains("attachSkillPersistence"))
        assertTrue(app.contains("LivingSoulSink"))
        assertTrue(chain.contains("onEvent"))
        assertTrue(workflow.contains("onEvent"))
        assertTrue(vm.contains("generateDebugChannel"))
        assertTrue(vm.contains("copyDebugCard"))
        assertTrue(vm.contains("revokeDebugChannel"))
        assertTrue(subject.contains("WorldLivingPanel"))
        assertTrue(functionCenter.contains("真机远程调试密钥"))
        assertTrue(panel.contains("调试中"))
        assertTrue(panel.contains("实时动作流水条"))
        assertTrue(panel.contains("立即吊销并断开"))
        assertTrue(panel.contains("复制全部"))
    }
}
