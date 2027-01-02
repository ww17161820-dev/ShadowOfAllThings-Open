package com.shadow.allthings

import com.shadow.allthings.model.LocalGgufModel
import com.shadow.allthings.model.LocalGgufScanner
import com.shadow.allthings.omni.ShadowToolCallBus
import com.shadow.allthings.omni.ShadowToolDeps
import com.shadow.allthings.terminal.ShadowLocalTerminal
import com.shadow.allthings.universal.OperitNodeBridge
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** Operit 四大成熟模块精炼移植的真实逻辑回归（无占位、无假成功）。 */
class OperitPortModulesTest {

    @Test
    fun `本机 GGUF 扫描分级与 8GB 预算决策真实生效`() {
        val dir = createTempDir("shadow-gguf-scan")
        try {
            val main = File(dir, "shadow-gemma4-e2b.gguf").apply { writeBytes(ByteArray(1024)) }
            val proj = File(dir, "gemma4-e2b-mmproj.gguf").apply { writeBytes(ByteArray(512)) }
            val huge = File(dir, "oversized-70b.gguf")
            RandomAccessFile(huge, "rw").use { it.setLength(LocalGgufScanner.HEAVY_LIMIT_BYTES + 1024L) }
            File(dir, "notes.txt").writeText("ignore")

            val found = LocalGgufScanner.scan(listOf(dir))
            assertEquals(3, found.size)
            assertTrue(found.all { it.name.endsWith(".gguf") })

            val (lm, mm) = LocalGgufScanner.selectPair(found)
            assertEquals(main.absolutePath, lm?.path)
            assertEquals(proj.absolutePath, mm?.path)
            assertEquals(LocalGgufModel.Fit.FIT, lm?.fit)
            assertEquals(2048, lm?.contextLength)
            assertEquals(4, lm?.threads)
            assertTrue(lm?.useMmap == true)

            val okPlan = LocalGgufScanner.planLoad(lm!!, mm)
            assertTrue(okPlan.allowed)
            assertTrue(okPlan.reason.contains("8GB"))
            val hugeModel = found.first { it.name == huge.name }
            val rejectPlan = LocalGgufScanner.planLoad(hugeModel)
            assertFalse(rejectPlan.allowed)
            assertTrue(rejectPlan.reason.contains("拒绝加载"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `本地终端真跑 shell 并输出真实文件与哈希且拒绝高危命令`() = runBlocking {
        val dir = createTempDir("shadow-terminal-real")
        try {
            val rec = ShadowLocalTerminal.runShell(
                command = "printf 'shadow-real' > result.txt && cat result.txt",
                sessionName = "unit",
                workDir = dir,
                shellPath = "/bin/sh",
                artifactDir = dir
            )
            assertTrue("stdout=${rec.stdout} stderr=${rec.stderr}", rec.ok)
            assertTrue(rec.stdout.contains("shadow-real"))
            assertEquals("result.txt 必须真实落盘", "shadow-real", File(dir, "result.txt").readText())
            assertTrue(rec.artifacts.isNotEmpty())
            rec.artifacts.forEach { artifact ->
                val f = File(artifact.path)
                assertTrue(f.isFile)
                assertEquals(f.length(), artifact.bytes)
                assertEquals(64, artifact.sha256.length)
            }
            assertEquals(1, ShadowLocalTerminal.history("unit").size)

            val denied = ShadowLocalTerminal.runShell(
                command = "rm -rf /",
                sessionName = "unit",
                workDir = dir,
                shellPath = "/bin/sh"
            )
            assertFalse(denied.ok)
            assertTrue(denied.stderr.contains("高危"))
            assertNull(ShadowLocalTerminal.shellArgs("sudo reboot", "/bin/sh"))
            assertNotNull(ShadowLocalTerminal.shellArgs("echo ok > a.txt", "/bin/sh"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `屏幕节点 XML 解析与贝塞尔类人轨迹真实打通`() {
        val xml = """
            <hierarchy>
              <node class="android.widget.FrameLayout" package="com.android.vending" bounds="[0,0][1080,2400]">
                <node class="android.widget.TextView" text="应用商店" resource-id="com.android.vending:id/title"
                      bounds="[100,200][400,300]" clickable="true" visible="true" />
                <node class="android.widget.Button" text="安装" content-desc="安装按钮"
                      bounds="[300,900][780,1020]" clickable="true" visible="true" checked="false" />
                <node class="android.widget.TextView" text="密码" bounds="[0,0][0,0]" clickable="false" visible="false" />
              </node>
            </hierarchy>
        """.trimIndent()
        val nodes = OperitNodeBridge.parseXml(xml).getOrThrow()
        val install = OperitNodeBridge.find(nodes, "安装")
        assertNotNull(install)
        assertEquals("[300,900][780,1020]", install!!.bounds)
        assertEquals(540f to 960f, install.center())

        val summary = OperitNodeBridge.simplify(nodes)
        assertTrue(summary.contains("[可点击] 安装 @(540,960)"))
        assertFalse(summary.contains("密码"))

        val plan = OperitNodeBridge.tapPlan(install, displayInstance = "hidden-1", seed = 42L)
        assertNotNull(plan)
        assertEquals(540f, plan!!.targetX)
        assertEquals(960f, plan.targetY)
        assertEquals("hidden-1", plan.displayInstance)
        assertTrue(plan.points.size >= 10)
        assertEquals(plan.targetX, plan.points.last().x, 6f)
        assertEquals(plan.targetY, plan.points.last().y, 6f)
    }

    @Test
    fun `ToolCall 总线注册真实工具并逐项分发到知识专家与引擎`() = runBlocking {
        val schema = org.json.JSONArray(ShadowToolCallBus.toolsJson())
        assertEquals(6, schema.length())
        val names = (0 until schema.length()).map {
            schema.getJSONObject(it).getJSONObject("function").getString("name")
        }.toSet()
        assertTrue(names.containsAll(
            listOf("shadow_kb_search", "shadow_expert_dispatch", "shadow_authority_sop",
                "shadow_local_terminal", "shadow_gguf_scan", "shadow_ui_tap_text")
        ))

        val deps = ShadowToolDeps(
            kbSearch = { q, limit -> "593775 镜像命中 $q/$limit" },
            expertDispatch = { q, limit -> "24584 专家命中 $q/$limit" },
            authoritySop = { q, limit -> "官方 SOP 原文 $q/$limit" },
            localTerminal = { cmd -> "真实执行：$cmd" },
            ggufScan = { "1 个 gguf 可加载" },
            uiTapText = { "已点击 $it" }
        )
        val modelOutput = JSONObject().apply {
            put("tool_calls", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("id", "c1")
                    put("function", JSONObject().apply {
                        put("name", "shadow_kb_search")
                        put("arguments", "{\"query\":\"职业分类\",\"limit\":5}")
                    })
                })
                put(JSONObject().apply {
                    put("id", "c2")
                    put("type", "function")
                    put("function", JSONObject().apply {
                        put("name", "shadow_expert_dispatch")
                        put("arguments", JSONObject().put("query", "外科医生").put("limit", 3))
                    })
                })
                put(JSONObject().apply {
                    put("id", "c3")
                    put("function", JSONObject().apply {
                        put("name", "shadow_authority_sop")
                        put("arguments", "{\"query\":\"O*NET\"}")
                    })
                })
                put(JSONObject().apply {
                    put("id", "c4")
                    put("function", JSONObject().apply {
                        put("name", "shadow_local_terminal")
                        put("arguments", "{\"command\":\"echo ok\"}")
                    })
                })
                put(JSONObject().apply {
                    put("id", "c5")
                    put("function", JSONObject().apply {
                        put("name", "shadow_gguf_scan")
                        put("arguments", "{}")
                    })
                })
                put(JSONObject().apply {
                    put("id", "c6")
                    put("function", JSONObject().apply {
                        put("name", "shadow_ui_tap_text")
                        put("arguments", "{\"text\":\"安装\"}")
                    })
                })
            })
        }.toString()

        val results = ShadowToolCallBus.runTurn(modelOutput, deps)
        assertEquals(6, results.size)
        assertTrue(results.all { it.ok })
        assertTrue(results[0].content.contains("593775"))
        assertTrue(results[1].content.contains("24584"))
        assertTrue(results[2].content.contains("SOP"))
        assertTrue(results[3].content.contains("真实执行"))
        assertTrue(results[4].content.contains("gguf"))
        assertTrue(results[5].content.contains("安装"))
        assertEquals("tool", results[0].toMessageJson().getString("role"))

        val tagged = "<tool_call>{\"name\":\"shadow_kb_search\",\"arguments\":{\"query\":\"量子\"}}</tool_call>"
        assertEquals(1, ShadowToolCallBus.parse(tagged).size)
        assertEquals(0, ShadowToolCallBus.parse("普通对话无工具调用").size)
        assertEquals(593775, ShadowToolCallBus.KB_TOTAL)
        assertEquals(1013775, ShadowToolCallBus.DERIVED_TOTAL)
        assertEquals(24584, ShadowToolCallBus.EXPERT_TOTAL)
    }
}
