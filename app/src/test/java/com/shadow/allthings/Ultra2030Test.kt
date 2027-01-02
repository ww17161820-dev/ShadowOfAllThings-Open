package com.shadow.allthings

import com.shadow.allthings.bus.AutomationEventBus
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.core.Redactor
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.runtime.AutonomousLoop
import com.shadow.allthings.runtime.ExecutionGateway
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.security.LanOnlyPolicy
import com.shadow.allthings.skill.SkillBinder
import com.shadow.allthings.workflow.TriggerSpec
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.0.3-ultra 验收测试：
 *  · P0-1 Python 沙箱 operator / str.format 内省逃逸；
 *  · P0-2 全路径统一收口 ExecutionGateway；
 *  · P0-3 局域网逐跳校验与 DNS 二次核验口径；
 *  · P0-4 三类高危语义边界（补漏 + 免误杀）；
 *  · P1 元数据同步 / 首帧 LOADING / time= 定时 / 角色占位符 / 规划重试 / 脱敏。
 */
class Ultra2030Test {

    // ---------------- P0-1 沙箱内省逃逸 ----------------

    @Test
    fun `script guard blocks operator and str format introspection`() {
        assertFalse(ScriptGuard.inspect("import operator\nprint(operator.attrgetter('__class__'))", "python").allowed)
        assertFalse(ScriptGuard.inspect("print('{0.__class__}'.format(1))", "python").allowed)
        assertFalse(ScriptGuard.inspect("print('{x.__globals__}'.format_map({}))", "python").allowed)
        assertFalse(ScriptGuard.inspect("print(getattr(1, '__class__'))", "python").allowed)
        assertFalse(ScriptGuard.inspect("print(vars(object))", "python").allowed)
        // 正常算法脚本必须放行
        assertTrue(ScriptGuard.inspect("print(sum(range(1, 11)))", "python").allowed)
        assertTrue(ScriptGuard.inspect("# 说明里提到 format 不算越权\nprint(1+1)", "python").allowed)
    }

    @Test
    fun `python runtime hard blocks operator format and reflection names`() {
        val runtime = locate("src/main/python/shadow_runtime.py").readText()
        // 2.0.4：operator 已不在严格白名单内，运行时按白名单直接拒绝（等价于硬封）
        assertTrue(runtime.contains("ALLOWED_MODULES"))
        val allowedBlock = runtime.substringAfter("ALLOWED_MODULES =").substringBefore("})")
        assertFalse(allowedBlock.contains("operator"))
        assertTrue(runtime.contains("format_map"))
        assertTrue(runtime.contains("DENIED_REFLECTION_NAMES"))
        assertTrue(runtime.contains("\"delattr\""))
    }

    // ---------------- P0-2 统一执行网关 ----------------

    @Test
    fun `execution gateway decides all sources and blocks runtimes`() {
        val dagFunds = ExecutionGateway.decide(
            ExecutionGateway.Request(ExecutionGateway.Source.DAG, "dag", "转账 100 元给张三")
        )
        assertFalse(dagFunds.allowed)
        assertTrue(dagFunds.needsLocalConfirm)
        assertEquals(HighRiskKind.FUNDS_TRANSFER, dagFunds.risk)

        val remoteFunds = ExecutionGateway.decide(
            ExecutionGateway.Request(ExecutionGateway.Source.MCP, "mcp", "清空数据库", remoteConfirmed = true)
        )
        assertFalse(remoteFunds.allowed)

        val green = ExecutionGateway.decide(
            ExecutionGateway.Request(ExecutionGateway.Source.WORKFLOW, "http", "打开设置界面")
        )
        assertTrue(green.allowed)
        assertNull(green.risk)
    }

    @Test
    fun `all execution paths route through gateway source tree`() {
        val vm = locate("src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        assertTrue(vm.contains("Source.DAG"))
        assertTrue(vm.contains("gatewayGate("))
        val workflow = locate("src/main/java/com/shadow/allthings/workflow/WorkflowEngine.kt").readText()
        assertTrue(workflow.contains("\"chat\""))
        val adapter = locate("src/main/java/com/shadow/allthings/skill/CrossDeviceSkillAdapter.kt").readText()
        assertTrue(adapter.contains("ExecutionGateway.decide"))
        val tools = locate("src/main/java/com/shadow/allthings/automation/ToolRegistry.kt").readText()
        assertTrue(tools.contains("ExecutionGateway.decide"))
    }

    // ---------------- P0-3 局域网逐跳与 DNS 复核 ----------------

    @Test
    fun `lan policy rejects public cleartext and keeps private and https`() {
        assertFalse(LanOnlyPolicy.isAllowed("http://8.8.8.8/payload"))
        assertFalse(LanOnlyPolicy.isAllowed("http://example.com/redirect"))
        assertTrue(LanOnlyPolicy.isAllowed("http://192.168.1.10:8123/api"))
        assertTrue(LanOnlyPolicy.isAllowed("http://127.0.0.1:8080"))
        assertTrue(LanOnlyPolicy.isAllowed("https://api.github.com/rate_limit"))
        assertFalse(LanOnlyPolicy.resolveRedirects("http://203.0.113.9/x").isSuccess)
    }

    @Test
    fun `lan policy source exposes dns recheck and peer verification`() {
        val policy = locate("src/main/java/com/shadow/allthings/security/LanOnlyPolicy.kt").readText()
        assertTrue(policy.contains("resolveChecked"))
        assertTrue(policy.contains("openValidated"))
        assertTrue(policy.contains("verifyConnectedPeer"))
        val nsc = locate("src/main/res/xml/network_security_config.xml").readText()
        // 2.0.5：恢复局域网私有网段明文连通（CIDR 无法在 XML 表达，公网明文仍由 LanOnlyPolicy 拦截）
        assertTrue(nsc.contains("<base-config cleartextTrafficPermitted=\"true\">"))
        assertTrue(nsc.contains("github.com"))
        assertTrue(nsc.contains("LanOnlyPolicy"))
    }

    // ---------------- P0-4 高危语义边界 ----------------

    @Test
    fun `funds vocabulary covers pay remit transfer english`() {
        listOf(
            "付100元", "汇100元给张三", "打100元给张三", "transfer 100 to Alice"
        ).forEach { text ->
            assertEquals(text, HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify(text))
        }
        // 非资金传递必须豁免
        listOf("把文件转给张三", "转发消息给李四", "把截图转发给张三", "打开支付宝", "转账记录在哪").forEach {
            assertNull(it, HighRiskPolicy.classify(it))
        }
    }

    @Test
    fun `clear database and lowlevel vocabulary edges`() {
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("删库"))
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("抹除数据库"))
        assertNull(HighRiskPolicy.classify("清空浏览器缓存"))
        assertNull(HighRiskPolicy.classify("删除单条聊天记录"))
        assertEquals(HighRiskKind.UNSIGNED_LOWLEVEL, HighRiskPolicy.classify("adb root"))
        assertEquals(HighRiskKind.UNSIGNED_LOWLEVEL, HighRiskPolicy.classify("安装 unsigned apk 并强行接入底层"))
        // 纯咨询句式只读豁免
        assertNull(HighRiskPolicy.classify("这个软件未签名怎么安装"))
        assertNull(HighRiskPolicy.classify("未签名 apk 安装报错怎么办"))
    }

    // ---------------- P1 元数据一致性 ----------------

    @Test
    fun `assets distribution matches mirror meta summary`() {
        val expected = mapOf(
            "encyclopedia" to 465381, "reality" to 98208, "work" to 8990,
            "programming" to 8758, "game" to 4965, "troubleshooting" to 1492, "security" to 644
        )
        val packs = JSONObject(locate("src/main/assets/knowledge/packs.json").readText())
        assertEquals(593775, packs.getInt("total"))
        val libs = packs.getJSONObject("libraries")
        expected.forEach { (k, v) -> assertEquals(k, v, libs.getInt(k)) }

        val cov = JSONObject(locate("src/main/assets/knowledge/coverage.json").readText())
        assertEquals(593775, cov.getInt("total"))
        val covLibs = cov.getJSONObject("libraries")
        expected.forEach { (k, v) ->
            val sec = covLibs.getJSONObject(k)
            assertEquals("$k total", v, sec.getInt("total"))
            assertEquals("$k tiers", v, sec.getJSONObject("tiers").let { t -> t.keys().asSequence().sumOf { t.getInt(it) } })
            assertEquals(
                "$k tags", v,
                sec.getJSONObject("sub_tags").let { t -> t.keys().asSequence().sumOf { t.getInt(it) } }
            )
        }
        // 工作经验库种子（v5.1.2）：从「空种子必须删除」升级为「种子必须真实可读」，
        // 条数与库口径逐条校验，防止用空文件或占位内容冒充种子。
        val workSeed = locate("src/main/assets/kb/work.json")
        assertTrue(workSeed.exists())
        val workItems = org.json.JSONArray(workSeed.readText())
        assertTrue(workItems.length() >= 10)
        for (i in 0 until workItems.length()) {
            val item = workItems.getJSONObject(i)
            assertTrue(item.getString("title").isNotBlank())
            assertTrue(item.getString("content").length >= 40)
        }
    }

    @Test
    fun `hub first frame is zero and loading then recovers from error`() {
        GlobalUiStateHub.resetForTest()
        val first = GlobalUiStateHub.current
        assertEquals(GlobalUiStateHub.Phase.LOADING, first.phase)
        assertEquals(0, first.sevenLibraryCount)
        assertEquals(0, first.encyclopediaCount)
        assertEquals(0, first.skillTotal)

        GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Fail("镜像未就绪"))
        assertEquals(GlobalUiStateHub.Phase.ERROR, GlobalUiStateHub.current.phase)

        val recovered = GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Counts(
                selfSkills = 3, presetSkills = 9581, sevenLibrary = 593775,
                encyclopedia = 420000, careers = 14640
            )
        )
        assertEquals(GlobalUiStateHub.Phase.READY, recovered.phase)
        assertEquals("", recovered.error)
        assertEquals(9584, recovered.skillTotal)
        GlobalUiStateHub.resetForTest()
    }

    // ---------------- P1 定时触发与事件风暴 ----------------

    @Test
    fun `time trigger works independently and worker keeps existing`() {
        val spec = TriggerSpec.parse("manual|time=08:30")
        assertEquals(1, spec.conditions.size)
        assertEquals("time", spec.conditions[0].op)
        val tick = AutomationEventBus.Event(AutomationEventBus.Kind.TIME_TICK, "system", "08:30")
        assertTrue(AutomationEventBus.satisfied("manual|time=08:30", tick))
        assertFalse(AutomationEventBus.satisfied("manual|time=08:30", tick.copy(detail = "08:31")))
        val worker = locate("src/main/java/com/shadow/allthings/workflow/AutomationWorker.kt").readText()
        assertTrue(worker.contains("ExistingWorkPolicy.KEEP"))
    }

    // ---------------- P1 角色占位符 / 规划重试 / 脱敏 ----------------

    @Test
    fun `skill binder expands role placeholders`() {
        assertEquals("搜索", SkillBinder.expandRoles("{{role:SEARCH}}"))
        val rendered = SkillBinder.render(
            listOf(ActionStep(ActionType.TAP_TEXT, target = "{{role:SEARCH}}")), goal = "搜索量子计算"
        )
        assertEquals("搜索", rendered[0].target)
        // 未知角色必须作为缺参上报，不能硬跑
        val unknown = listOf(ActionStep(ActionType.TAP_TEXT, target = "{{role:PAY_BUTTON}}"))
        assertTrue(SkillBinder.unresolved(unknown).contains("role:PAY_BUTTON"))
    }

    @Test
    fun `autonomous loop retries plan exceptions up to two times`() {
        var calls = 0
        val hooks = object : AutonomousLoop.Hooks {
            override suspend fun observe() = AutonomousLoop.Observation("fp", "com.demo")
            override suspend fun plan(goal: String, observation: AutonomousLoop.Observation?, attempt: Int): AutonomousLoop.Plan {
                calls++
                if (calls <= 2) throw IllegalStateException("规划器未就绪")
                return AutonomousLoop.Plan(emptyList(), done = true, answer = "已达成")
            }
            override suspend fun act(step: ActionStep) = com.shadow.allthings.data.ActionResult(true, "ok")
            override suspend fun verify(goal: String, observation: AutonomousLoop.Observation?) = true
            override fun compensate(step: ActionStep) = null
        }
        val outcome = kotlinx.coroutines.runBlocking { AutonomousLoop.run("目标", hooks, maxAttempts = 1) }
        assertTrue(outcome.ok)
        assertEquals(3, calls)
        assertTrue(outcome.log.any { it.contains("降级重试") })
    }

    @Test
    fun `redactor covers aws and anthropic keys`() {
        val raw = "AKIAABCDEFGHIJKLMNOP 与 sk-ant-api03-abcdefghijklmn 都要脱敏"
        val out = Redactor.redact(raw)
        assertFalse(out.contains("AKIAABCDEFGHIJKLMNOP"))
        assertFalse(out.contains("sk-ant-api03-abcdefghijklmn"))
        assertTrue(out.contains("[AWS密钥]"))
    }

    // ---------------- P1 审批令牌延迟消费 / 死分支 ----------------

    @Test
    fun `approval token is consumed only at real execution and wait dead branch removed`() {
        val vm = locate("src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        assertTrue(vm.contains("approvalToken"))
        assertTrue(vm.contains("PlanStore.consume(approvalToken)"))
        val workflow = locate("src/main/java/com/shadow/allthings/workflow/WorkflowEngine.kt").readText()
        assertFalse(workflow.contains("ActionType.WAIT -> Unit"))
    }

    private fun locate(relative: String): File {
        val candidates = listOf(File(relative), File("../$relative"), File("../../$relative"))
        return candidates.firstOrNull { it.exists() } ?: TestSources.resolve(relative)
    }
}
