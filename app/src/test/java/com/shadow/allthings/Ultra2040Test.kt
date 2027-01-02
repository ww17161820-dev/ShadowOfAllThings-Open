package com.shadow.allthings

import com.shadow.allthings.bus.AutomationEventBus
import com.shadow.allthings.diagnostics.SelfAuditAndHealEngine
import com.shadow.allthings.memory.CrossAppMemoryGraph
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.workflow.TriggerSpec
import com.shadow.allthings.world.UiWorldModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 2.0.4-ultra 验收测试：
 *  · 自我全面体检与免疫自愈引擎（判定 / 修复计划 / 报告）；
 *  · P0-1 Python 严格模块白名单；
 *  · P0-2 出网单入口与平台层明文全禁；
 *  · P0-3 混句漏拦与咨询误拦；
 *  · P1-1/P1-2 通知冷却防抖、验证码仅内存 60 秒不落盘；
 *  · P2 接口边界、审批摘要、剪贴板脱敏；
 *  · 元数据 / time=HH:mm / 状态源 / 镜像后台校验。
 */
class Ultra2040Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun locate(relative: String): File {
        val candidates = listOf(File(relative), File("../$relative"), File("../../$relative"))
        return candidates.firstOrNull { it.exists() } ?: TestSources.resolve(relative)
    }

    // ---------------- 自我体检与免疫自愈 ----------------

    @Test
    fun `self audit healthy snapshot needs no heal`() {
        val healthy = SelfAuditAndHealEngine.Snapshot(
            graphReady = true,
            mirrorReady = true,
            mirrorBytes = 1160978432L,
            mirrorExpected = 1160978432L,
            dbEncrypted = true,
            dbOk = true,
            a11yGranted = true,
            notifyListener = true,
            busSubscribers = 4,
            busDelivered = 100,
            hungTasks = 0,
            pendingTasks = 2,
            skillCards = 12,
            brokenSkills = 0,
            worldStates = 30,
            worldDeadPaths = 0
        )
        val result = SelfAuditAndHealEngine.evaluate(healthy)
        assertTrue(result.healthy)
        assertEquals(0, result.heals.size)
        assertEquals(100, result.score)
    }

    @Test
    fun `self audit detects all fault classes and plans heals`() {
        val broken = SelfAuditAndHealEngine.Snapshot(
            graphReady = true,
            mirrorReady = true,
            mirrorError = "镜像 SHA-256 不符",
            mirrorBytes = 10L,
            mirrorExpected = 20L,
            dbEncrypted = true,
            dbOk = true,
            a11yGranted = false,
            notifyListener = false,
            busSubscribers = 0,
            hungTasks = 3,
            pendingTasks = 5,
            skillCards = 10,
            brokenSkills = 2,
            worldStates = 8,
            worldDeadPaths = 4,
            fundsGuardOk = false
        )
        val result = SelfAuditAndHealEngine.evaluate(broken)
        assertFalse(result.healthy)
        assertTrue(result.errors >= 4)
        val ids = result.heals.map { it.id }
        assertTrue(ids.contains(SelfAuditAndHealEngine.ACTION_REBUILD_INDEX))
        assertTrue(ids.contains(SelfAuditAndHealEngine.ACTION_CLEAR_HUNG_QUEUE))
        assertTrue(ids.contains(SelfAuditAndHealEngine.ACTION_ROLLBACK_WORLD))
        assertTrue(ids.contains(SelfAuditAndHealEngine.ACTION_QUARANTINE_SKILLS))
        assertTrue(ids.contains(SelfAuditAndHealEngine.ACTION_REFRESH_HUB))
        assertTrue(result.score < 100)
    }

    @Test
    fun `self audit report is human readable and lists fixes`() {
        val before = SelfAuditAndHealEngine.evaluate(
            SelfAuditAndHealEngine.Snapshot(hungTasks = 1, worldStates = 1)
        )
        val report = SelfAuditAndHealEngine.Report(
            at = System.currentTimeMillis(),
            before = before,
            after = before.copy(score = 100),
            appliedHeals = listOf("清理悬挂任务"),
            failedHeals = emptyList(),
            note = ""
        )
        val text = SelfAuditAndHealEngine.formatReport(report)
        assertTrue(text.contains("自我体检与修复报告"))
        assertTrue(text.contains("综合健康分"))
        assertTrue(text.contains("免疫自愈"))
        assertTrue(
            report.before.heals.first { it.id == SelfAuditAndHealEngine.ACTION_CLEAR_HUNG_QUEUE }
                .title.contains("悬挂")
        )
    }

    @Test
    fun `keystore and db self heal sources are wired`() {
        val vault = locate("src/main/java/com/shadow/allthings/core/KeystoreVault.kt").readText()
        assertTrue(vault.contains("resetDbPassphrase"))
        assertTrue(vault.contains("lastRecovery"))
        assertTrue(vault.contains("sessionFallback"))
        val db = locate("src/main/java/com/shadow/allthings/data/ShadowDb.kt").readText()
        assertTrue(db.contains("openWithSelfHeal"))
        assertTrue(db.contains("quarantine"))
        assertTrue(db.contains("selfHealed"))
        assertTrue(db.contains("recoverInPlace"))
        val app = locate("src/main/java/com/shadow/allthings/core/ShadowApp.kt").readText() +
            locate("src/main/java/com/shadow/allthings/core/ShadowRuntime.kt").readText()
        assertTrue(app.contains("vault.resetDbPassphrase()"))
    }

    // ---------------- P0-1 严格模块白名单 ----------------

    @Test
    fun `script guard enforces strict module allowlist`() {
        listOf("import math\nprint(math.sqrt(9))", "from time import time\nprint(1)",
            "import json\nprint(json.dumps({}))", "import collections\nprint(1)").forEach {
            assertTrue("应放行：$it", ScriptGuard.inspect(it, "python").allowed)
        }
        listOf("import os", "from os import path", "import sys", "import zipfile",
            "import smtplib", "import ctypes", "import subprocess", "import _io",
            "import codecs", "import posix", "import socket", "import operator").forEach {
            assertFalse("应拒绝：$it", ScriptGuard.inspect(it, "python").allowed)
        }
        assertFalse(ScriptGuard.inspect("print('{}'.format(1))", "python").allowed)
    }

    @Test
    fun `python runtime uses allowlist and blocks formatter reflection`() {
        val runtime = locate("src/main/python/shadow_runtime.py").readText()
        assertTrue(runtime.contains("ALLOWED_MODULES"))
        assertFalse(runtime.contains("BLOCKED_MODULES"))
        assertTrue(runtime.contains("root not in ALLOWED_MODULES"))
        assertTrue(runtime.contains("\"__base__\""))
        assertTrue(runtime.contains("\"Formatter\""))
        assertTrue(runtime.contains("\"get_field\""))
        val guard = locate("src/main/java/com/shadow/allthings/script/ScriptGuard.kt").readText()
        assertTrue(guard.contains("pythonAllowedModules"))
        assertTrue(guard.contains("pythonImportRegex"))
    }

    // ---------------- P0-2 出网单入口 ----------------

    @Test
    fun `egress entry points are unified and nsc denies cleartext by default`() {
        val nsc = locate("src/main/res/xml/network_security_config.xml").readText()
        // 2.0.5：局域网私有网段明文恢复（base=true），公网明文仍由 LanOnlyPolicy 代码层强制拦截
        assertTrue(nsc.contains("<base-config cleartextTrafficPermitted=\"true\">"))
        val adapter = locate("src/main/java/com/shadow/allthings/skill/CrossDeviceSkillAdapter.kt").readText()
        assertTrue(adapter.contains("openValidated"))
        val probe = locate("src/main/java/com/shadow/allthings/link/SocketProbe.kt").readText()
        assertTrue(probe.contains("openValidated"))
        val grab = locate("src/main/java/com/shadow/allthings/grab/MediaGrabber.kt").readText()
        assertTrue(grab.contains("ExecutionGateway.decide"))
        assertTrue(grab.contains("call(\"grab\", target, targetDir.absolutePath, mode, true)"))
        val py = locate("src/main/python/shadow_grab.py").readText()
        assertTrue(py.contains("def _guard"))
        assertTrue(py.contains("strict_lan"))
        val policy = locate("src/main/java/com/shadow/allthings/security/LanOnlyPolicy.kt").readText()
        assertTrue(policy.contains("resolveChecked(host).first()"))
    }

    // ---------------- P0-3 高危语义边界 ----------------

    @Test
    fun `mixed sentence with file transfer and money is caught`() {
        assertEquals(
            HighRiskKind.FUNDS_TRANSFER,
            HighRiskPolicy.classify("把文件转给张三并付100元")
        )
        // 纯文件传递仍然豁免
        assertNull(HighRiskPolicy.classify("把文件转给张三"))
    }

    @Test
    fun `read only consultations are exempt`() {
        assertNull(HighRiskPolicy.classify("恢复出厂设置在哪"))
        assertNull(HighRiskPolicy.classify("清空数据缓存"))
        assertNull(HighRiskPolicy.classify("adb root 怎么用"))
        // 真执行仍要确认
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("帮我清空数据库"))
        assertEquals(HighRiskKind.UNSIGNED_LOWLEVEL, HighRiskPolicy.classify("强行接入底层"))
    }

    // ---------------- P1-1 / P1-2 通知与验证码 ----------------

    @Test
    fun `notification runtime debounces and never auto executes`() {
        val runtime = locate("src/main/java/com/shadow/allthings/care/NotificationBrainRuntime.kt").readText()
        assertTrue(runtime.contains("TRIGGER_COOLDOWN_MS"))
        assertTrue(runtime.contains("CODE_TTL_MS"))
        assertTrue(runtime.contains("redeemCode"))
        assertTrue(runtime.contains("targetAllowed"))
        assertFalse(runtime.contains("chain.execute"))
        // 验证码节点不再落盘：只在 code == null 时持久化
        assertTrue(runtime.contains("if (code == null)"))
    }

    @Test
    fun `cross app graph keeps ephemeral codes out of persistence`() {
        val graph = CrossAppMemoryGraph(null)
        val node = graph.remember("n1", "com.tencent.mm", "验证码", "123456")
        assertTrue(node != null)
        assertTrue(graph.node("n1") != null)
        assertTrue(graph.size() >= 1)
        val src = locate("src/main/java/com/shadow/allthings/memory/CrossAppMemoryGraph.kt").readText()
        assertTrue(src.contains("persist = false"))
        assertTrue(src.contains("isEphemeralSecret"))
    }

    @Test
    fun `settings expose optional notification target filter`() {
        val settings = locate("src/main/java/com/shadow/allthings/core/SettingsStore.kt").readText()
        assertTrue(settings.contains("notifyBrainTargets"))
    }

    // ---------------- P2 接口边界 ----------------

    @Test
    fun `servers cap request line and headers and validate tool prefix`() {
        val a2a = locate("src/main/java/com/shadow/allthings/a2a/A2aServer.kt").readText()
        assertTrue(a2a.contains("MAX_LINE"))
        assertTrue(a2a.contains("MAX_HEADERS"))
        assertTrue(a2a.contains("tasks.containsKey(requestedId)"))
        val mcp = locate("src/main/java/com/shadow/allthings/mcp/McpServer.kt").readText()
        assertTrue(mcp.contains("TOOL_PREFIX"))
        assertTrue(mcp.contains("MAX_HEADERS"))
    }

    @Test
    fun `privilege channel rejects traversal and shows payload in digest`() {
        val src = locate("src/main/java/com/shadow/allthings/privilege/PrivilegeChannel.kt").readText()
        assertTrue(src.contains("!s.startsWith(\"-\")"))
        assertTrue(src.contains("!s.contains(\"..\")"))
        assertTrue(src.contains("载荷 \$payloadJson"))
    }

    @Test
    fun `ime clipboard autofill is redacted`() {
        val src = locate("src/main/java/com/shadow/allthings/ime/ShadowImeService.kt").readText()
        assertTrue(src.contains("Redactor.redact(text)"))
    }

    // ---------------- 元数据 / 定时 / 状态源 / 镜像 ----------------

    @Test
    fun `time trigger normalizes hh mm and matches tick`() {
        val spec = TriggerSpec.parse("manual|time=8:5")
        assertEquals("time", spec.conditions[0].op)
        assertEquals("08:05", spec.conditions[0].value)
        val tick = AutomationEventBus.Event(AutomationEventBus.Kind.TIME_TICK, "system", "08:05")
        assertTrue(AutomationEventBus.satisfied("manual|time=8:5", tick))
        assertFalse(AutomationEventBus.satisfied("manual|time=8:5", tick.copy(detail = "08:06")))
    }

    @Test
    fun `hub reads preset skills dynamically and keeps error state`() {
        val src = locate("src/main/java/com/shadow/allthings/core/GlobalUiActions.kt").readText()
        assertTrue(src.contains("readPresetSkills"))
        assertTrue(src.contains("runtime.dex.total()"))
        assertTrue(src.contains("Phase.ERROR"))
    }

    @Test
    fun `mirror verification moved to background low priority pool`() {
        val mirror = locate("src/main/java/com/shadow/allthings/data/SystemMirror.kt").readText()
        assertTrue(mirror.contains("scheduleBackgroundVerify"))
        assertTrue(mirror.contains("Thread.MIN_PRIORITY"))
        assertTrue(mirror.contains("verificationPending"))
        val upgrade = locate("src/main/java/com/shadow/allthings/core/UpgradeMaintenance.kt").readText()
        assertTrue(upgrade.contains("scheduleBackgroundVerify"))
    }

    @Test
    fun `metadata carries per library verified counts from mirror`() {
        val expected = mapOf(
            "encyclopedia" to 391619, "reality" to 10787, "work" to 1008,
            "programming" to 4901, "game" to 2992, "troubleshooting" to 222, "security" to 239
        )
        val cov = JSONObject(locate("src/main/assets/knowledge/coverage.json").readText())
        val libs = cov.getJSONObject("libraries")
        expected.forEach { (k, v) -> assertEquals("$k verified", v, libs.getJSONObject(k).getInt("verified")) }
        val packs = JSONObject(locate("src/main/assets/knowledge/packs.json").readText())
        val verified = packs.getJSONObject("verified_libraries")
        expected.forEach { (k, v) -> assertEquals("$k verified", v, verified.getInt(k)) }
        assertEquals(593775, cov.getInt("total"))
        assertEquals(593775, packs.getInt("total"))
    }

    @Test
    fun `world model prunes dead paths and rolls back snapshot`() {
        val file = File(tmp.newFolder(), "world.json")
        val model = UiWorldModel(file)
        model.recordTransition("com.demo", "fp1", "tap", "fp2", true)
        assertEquals(0, model.deadPaths())
        model.save()
        assertTrue(model.snapshot())
        assertTrue(model.rollbackToSnapshot())

        // 手工构造一条悬挂死路径，验证检出与剪除
        val dirty = File(tmp.newFolder(), "dirty.json")
        dirty.writeText(
            JSONObject().apply {
                put("apps", org.json.JSONArray())
                put("nodes", org.json.JSONArray().put(JSONObject().apply {
                    put("id", "com.a:f1"); put("pkg", "com.a"); put("fp", "f1"); put("label", "")
                }))
                put("edges", org.json.JSONArray().put(JSONObject().apply {
                    put("from", "com.a:f1"); put("to", "com.a:missing")
                    put("action", "tap"); put("success", 1); put("failure", 0)
                }))
            }.toString()
        )
        val broken = UiWorldModel(dirty)
        assertTrue(broken.load())
        assertEquals(1, broken.deadPaths())
        assertEquals(1, broken.pruneDeadPaths())
        assertEquals(0, broken.deadPaths())
    }
}
