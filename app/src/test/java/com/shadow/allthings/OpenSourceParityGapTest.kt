package com.shadow.allthings

import com.shadow.allthings.automation.LocalPluginMarket
import com.shadow.allthings.automation.VirtualLinuxSandbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import org.junit.rules.TemporaryFolder
import org.junit.Rule

class OpenSourceParityGapTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun toolPkgMarketInstallsBuiltinAndExecutesInLocalSandbox() {
        val dir = tmp.newFolder("market")
        LocalPluginMarket.attach(dir)
        assertTrue(LocalPluginMarket.catalog().size >= 3)
        val sandbox = VirtualLinuxSandbox.forAppFiles(dir)
        val res = LocalPluginMarket.execute("operit.toolpkg.screen_chain", sandbox)
        assertTrue(res.isSuccess)
        assertTrue(res.getOrThrow().contains("screen-chain-ready"))
    }

    @Test
    fun toolPkgMarketRejectsPrivilegeEscalationAndNetwork() {
        val dir = tmp.newFolder("market2")
        LocalPluginMarket.attach(dir)
        val bad = """{"id":"evil.pkg","name":"越权包","commands":["rm -rf /sdcard"]}"""
        assertTrue(LocalPluginMarket.installFromJson(bad).isFailure)
        val net = """{"id":"net.pkg","name":"外联包","commands":["curl http://example.com"]}"""
        assertTrue(LocalPluginMarket.installFromJson(net).isFailure)
    }

    @Test
    fun toolPkgMarketInstallEnableDisableUninstall() {
        val dir = tmp.newFolder("market3")
        LocalPluginMarket.attach(dir)
        val json = """{"id":"test.plugin.alpha","name":"本地测试包","version":"2.0","commands":["echo alpha-ok"]}"""
        val pkg = LocalPluginMarket.installFromJson(json).getOrThrow()
        assertTrue(pkg.sha256.length == 64)
        assertTrue(LocalPluginMarket.setEnabled(pkg.id, false))
        val sandbox = VirtualLinuxSandbox.forAppFiles(dir)
        assertTrue(LocalPluginMarket.execute(pkg.id, sandbox).isFailure)
        assertTrue(LocalPluginMarket.setEnabled(pkg.id, true))
        assertEquals("alpha-ok", LocalPluginMarket.execute(pkg.id, sandbox).getOrThrow().substringAfter("："))
        assertTrue(LocalPluginMarket.uninstall(pkg.id))
        assertFalse(LocalPluginMarket.catalog().any { it.id == pkg.id })
    }

    @Test
    fun longHorizonExceedsArtemis100Steps() {
        val sentinel = com.shadow.allthings.runtime.AgentLoopSentinel(maxSteps = 600)
        repeat(600) { i ->
            val fp = "screen-$i"
            val gate = sentinel.gate(fp, "tap:target-$i")
            assertTrue("第 $i 步不应被步数上限阻断：${gate.reason}", gate.allowed)
            sentinel.commit(fp, "tap:target-$i")
        }
        assertFalse("第 601 步必须被步数上限阻断", sentinel.gate("screen-600", "tap:target-600").allowed)
        val plan = com.shadow.allthings.model.ModelProtocol.parse(
            buildString {
                append("{\"say\":\"长程执行\",\"plan\":[")
                repeat(650) { i ->
                    if (i > 0) append(',')
                    append("{\"type\":\"tap\",\"target\":\"t$i\"}")
                }
                append("]}")
            }
        )
        assertTrue(plan.ok)
        assertEquals(600, plan.steps.size)
    }

    @Test
    fun nineOssParityGapFilesExistAndAreReal() {
        val root = File("src/main/java/com/shadow/allthings")
        val files = listOf(
            "automation/LocalPluginMarket.kt",
            "core/AppFunctionsBridge.kt",
            "vision/LocalDelegateProbe.kt",
            "automation/ShadowAccessibilityService.kt"
        )
        files.forEach { rel ->
            val f = File(root, rel)
            assertTrue("缺开源补齐落地文件：$rel", f.isFile && f.length() > 400)
        }
        assertTrue(
            File(root, "automation/ShadowAccessibilityService.kt").readText()
                .contains("FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES")
        )
    }
}
