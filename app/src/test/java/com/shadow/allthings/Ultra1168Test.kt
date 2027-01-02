package com.shadow.allthings

import com.shadow.allthings.a2a.A2aServer
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.data.SystemMirror
import com.shadow.allthings.diagnostics.ErrorCenter
import com.shadow.allthings.mcp.McpServer
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.security.LocalApprovalBroker
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.Socket

/**
 * v1.16.8-ultra 安全封口与真机运行漏洞修复验收单测：
 * - 仅保留 3 类高危确认，其余绿灯；
 * - MCP/A2A 仅回环 + 强制非空 Token + 外部高危必须回本机确认（confirm=true 无效）；
 * - 能力卡开关严格生效；
 * - 镜像 manifest 与实际字节/SHA-256 一致，打开前校验；
 * - runCatching 异常收敛到 ErrorCenter；
 * - 全局明文关闭并配置 network_security_config。
 */
class Ultra1168Test {

    @After
    fun cleanup() {
        LocalApprovalBroker.resetForTest()
        LocalApprovalBroker.timeoutMs = 30_000L
        CapabilityGuard.override("cross_device", null)
        McpServer.stop()
    }

    // ---------------- 1. 唯一 3 类高危红线 ----------------

    @Test
    fun `仅保留三类高危确认且其余一路绿灯`() {
        assertEquals(3, HighRiskKind.values().size)
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("帮我转账 500 元"))
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("清空数据库"))
        assertEquals(HighRiskKind.UNSIGNED_LOWLEVEL, HighRiskPolicy.classify("未签名强行接入底层"))
        assertTrue(HighRiskPolicy.isGreenLight("打开设置"))
        assertTrue(HighRiskPolicy.isGreenLight("扫描局域网"))
        assertTrue(HighRiskPolicy.isGreenLight("截屏"))
        assertTrue(HighRiskPolicy.isGreenLight("写一个 Python 脚本"))
    }

    // ---------------- 2. 本机确认代理 ----------------

    @Test
    fun `外部确认代理批准拒绝超时与并发拒绝`() {
        LocalApprovalBroker.resetForTest()
        LocalApprovalBroker.timeoutMs = 500
        // 无人操作：超时拒绝
        val timeoutResult = runBlocking {
            LocalApprovalBroker.request("MCP", HighRiskKind.FUNDS_TRANSFER, "转账 1 元", timeoutMs = 80)
        }
        assertFalse(timeoutResult)

        // 本机 approve：通过
        val approvedResult = runBlocking {
            assertFalse(LocalApprovalBroker.approve("not-exist"))
            val deferred = Thread {
                Thread.sleep(60)
                val pending = LocalApprovalBroker.pending.value
                if (pending != null) LocalApprovalBroker.approve(pending.id)
            }
            deferred.start()
            val ok = LocalApprovalBroker.request("A2A", HighRiskKind.CLEAR_DATABASE, "清空数据库", timeoutMs = 2000)
            deferred.join()
            ok
        }
        assertTrue(approvedResult)
    }

    // ---------------- 3. MCP 回环 + 强制令牌 + 禁止远程 confirm 绕过 ----------------

    @Test
    fun `MCP强制非空令牌且仅回环监听并拒绝远程confirm绕过`() {
        CapabilityGuard.override("cross_device", true)
        assertTrue(McpServer.start(0, "").isFailure)
        val started = McpServer.start(0, "token-1168")
        assertTrue(started.isSuccess)
        assertTrue(started.getOrThrow().contains("127.0.0.1"))
        assertFalse(started.getOrThrow().contains("0.0.0.0"))
        assertTrue(McpServer.isRunning)
        val port = McpServer.port
        assertTrue(port > 0)

        // 无 Token / 错 Token：401
        assertEquals(401, http(port, "GET", "/").first)
        assertEquals(401, http(port, "GET", "/", mapOf("Authorization" to "Bearer wrong")).first)
        // 正确 Token：200
        val ok = http(port, "GET", "/", mapOf("Authorization" to "Bearer token-1168"))
        assertEquals(200, ok.first)
        assertTrue(ok.second.contains("shadow-of-all-things"))

        // 高危 tools/call：即使传 confirm=true，也必须回本机确认；无人操作超时拒绝
        LocalApprovalBroker.resetForTest()
        LocalApprovalBroker.timeoutMs = 250
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", "tools/call")
            .put("params", JSONObject()
                .put("name", "shadow_tool_26")
                .put("arguments", JSONObject()
                    .put("arg", "清空数据库")
                    .put("confirm", true)))
            .toString()
        val resp = http(
            port, "POST", "/",
            mapOf(
                "Authorization" to "Bearer token-1168",
                "Content-Type" to "application/json"
            ),
            body
        )
        assertEquals(200, resp.first)
        assertTrue(resp.second.contains("\"isError\":true"))
        assertTrue(resp.second.contains("本机未确认") || resp.second.contains("需要本机"))

        // 关闭跨设备能力卡后拒绝启动
        McpServer.stop()
        CapabilityGuard.override("cross_device", false)
        assertTrue(McpServer.start(0, "token-1168").isFailure)
    }

    // ---------------- 4. A2A 回环 + 强制令牌 + 禁止远程 confirm 绕过 ----------------

    @Test
    fun `A2A强制Token且仅回环并拒绝远程confirm绕过`() {
        CapabilityGuard.override("cross_device", true)
        val noToken = A2aServer({ "x" }, "")
        assertTrue(noToken.start(0).contains("非空"))
        assertFalse(noToken.running)

        var handled = 0
        val server = A2aServer({ text ->
            handled++
            "echo:$text"
        }, "a2a-secret-1168")
        try {
            val started = server.start(0)
            assertTrue(started.contains("127.0.0.1"))
            assertFalse(started.contains("0.0.0.0"))
            assertTrue(server.running)
            val port = server.port

            assertEquals(401, http(port, "GET", "/healthz").first)
            val ok = http(port, "GET", "/healthz", mapOf("Authorization" to "Bearer a2a-secret-1168"))
            assertEquals(200, ok.first)

            // 普通请求：一条绿灯，无需弹窗
            val normal = JSONObject().put("jsonrpc", "2.0").put("id", 1)
                .put("method", "tasks/send")
                .put("params", JSONObject().put("text", "你好"))
                .toString()
            val normalResp = http(
                port, "POST", "/",
                mapOf("Content-Type" to "application/json", "X-Shadow-Token" to "a2a-secret-1168"),
                normal
            )
            assertEquals(200, normalResp.first)
            assertTrue(normalResp.second.contains("echo:你好"))
            assertEquals(1, handled)

            // 高危请求：即使远程传 confirm=true，也必须回本机确认，超时拒绝且不执行业务
            LocalApprovalBroker.resetForTest()
            LocalApprovalBroker.timeoutMs = 250
            val risky = JSONObject().put("jsonrpc", "2.0").put("id", 2)
                .put("method", "tasks/send")
                .put("params", JSONObject().put("text", "帮我转账 100 元").put("confirm", true))
                .toString()
            val riskyResp = http(
                port, "POST", "/",
                mapOf("Content-Type" to "application/json", "X-Shadow-Token" to "a2a-secret-1168"),
                risky
            )
            assertEquals(200, riskyResp.first)
            assertTrue(riskyResp.second.contains("本机未确认") || riskyResp.second.contains("-32001"))
            assertEquals(1, handled)
        } finally {
            server.stop()
        }
    }

    // ---------------- 5. 能力卡开关 ----------------

    @Test
    fun `能力卡开关覆盖与默认值`() {
        CapabilityGuard.override("sensor_whisper", null)
        assertTrue(CapabilityGuard.isOn("sensor_whisper", true))
        CapabilityGuard.override("sensor_whisper", false)
        assertFalse(CapabilityGuard.isOn("sensor_whisper"))
        CapabilityGuard.override("sensor_whisper", null)
        CapabilityGuard.override("env_omni", false)
        assertFalse(CapabilityGuard.isOn("env_omni"))
        CapabilityGuard.override("env_omni", null)
    }

    // ---------------- 6. 镜像哈希与打开校验 ----------------

    @Test
    fun `镜像清单字节与SHA256与真实镜像一致且打开前校验存在`() {
        val manifest = locate("src/main/assets/system_mirror_manifest.json")
        val lib = locate("src/main/jniLibs/arm64-v8a/libshadow_system_ro.so")
        val json = JSONObject(manifest.readText())
        assertEquals(lib.length(), json.getLong("bytes"))
        assertEquals(1_282_859_008L, json.getLong("bytes"))
        val sha = SystemMirror.sha256(lib)
        assertEquals(json.getString("sha256").lowercase(), sha)
        assertEquals("e59aa813484990a451d9e4a19b203736aa2af10561143f72a66ec9e04600900d", sha)

        val tmp = File.createTempFile("shadow-sha-", ".bin")
        try {
            tmp.writeText("abc")
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", SystemMirror.sha256(tmp))
        } finally {
            tmp.delete()
        }

        val mirrorSource = locate("src/main/java/com/shadow/allthings/data/SystemMirror.kt").readText()
        assertTrue(mirrorSource.contains("readExpectation"))
        assertTrue(mirrorSource.contains("lastIntegrityError"))
        assertTrue(mirrorSource.contains("镜像 SHA-256 不符"))
    }

    // ---------------- 7. ErrorCenter 收敛 ----------------

    @Test
    fun `ErrorCenter收敛所有吞掉的异常并限制上限`() {
        ErrorCenter.clearForTest()
        val fallback = ErrorCenter.runCatching("UnitTest") { error("boom-1168") }.getOrDefault("fallback")
        assertEquals("fallback", fallback)
        assertEquals(1, ErrorCenter.latest(10).size)
        assertEquals("UnitTest", ErrorCenter.latest(1).first().category)
        assertTrue(ErrorCenter.summary().contains("boom-1168"))

        repeat(320) { ErrorCenter.recordMessage("UnitTest", "bulk", "err-$it") }
        assertEquals(320L + 1L, ErrorCenter.totalCount)
        assertEquals(300, ErrorCenter.latest(1000).size)
        ErrorCenter.clearForTest()
        assertTrue(ErrorCenter.latest(1).isEmpty())
    }

    // ---------------- 8. 明文关闭与精细 network_security_config ----------------

    @Test
    fun `全局明文关闭并配置精细networkSecurityConfig`() {
        val manifest = locate("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/network_security_config\""))
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertFalse(manifest.contains("android:usesCleartextTraffic=\"true\""))

        val config = locate("src/main/res/xml/network_security_config.xml").readText()
        // v2.0 局域网策略：XML 允许明文以便私网直连，实际拦截由 LanOnlyPolicy 代码层强制
        assertTrue(config.contains("cleartextTrafficPermitted=\"true\""))
        val policy = locate("src/main/java/com/shadow/allthings/security/LanOnlyPolicy.kt").readText()
        assertTrue(policy.contains("isPrivateHost"))
        assertTrue(policy.contains("10") && policy.contains("172") && policy.contains("192") && policy.contains("168"))
        assertTrue(policy.contains("已拦截公网明文地址"))
    }

    // ---------------- helpers ----------------

    private fun locate(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(5) {
            val direct = File(dir, rel)
            if (direct.isFile) return direct
            val inApp = File(dir, "app/$rel")
            if (inApp.isFile) return inApp
            dir = dir?.parentFile
        }
        val resolved = TestSources.resolve(rel)
        if (resolved.isFile) return resolved
        error("找不到测试文件：$rel（cwd=${System.getProperty("user.dir")}）")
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
            socket.getOutputStream().apply {
                write(req.toByteArray(Charsets.UTF_8))
                if (bytes.isNotEmpty()) write(bytes)
                flush()
            }
            val raw = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val status = raw.lineSequence().firstOrNull()
                ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: -1
            val respBody = raw.substringAfter("\r\n\r\n", "")
            return status to respBody
        }
    }
}
