package com.shadow.allthings

import com.shadow.allthings.a2a.A2aServer
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.core.Onboarding
import com.shadow.allthings.core.ReleaseChecker
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.BrowserCareerExtractor
import com.shadow.allthings.data.CareerRecall
import com.shadow.allthings.lab.OmniDisciplineLab
import com.shadow.allthings.mcp.McpServer
import com.shadow.allthings.runtime.BackupCenter
import com.shadow.allthings.runtime.ExecutionGateway
import com.shadow.allthings.runtime.TaskQueue
import com.shadow.allthings.runtime.TaskRegistry
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.skill.SkillBinder
import com.shadow.allthings.ui.Page
import com.shadow.allthings.ui.controllers.A11yOnboardingController
import com.shadow.allthings.ui.controllers.StatsController
import com.shadow.allthings.workflow.WorkflowStepRunner
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Socket

/**
 * v1.16.9-ultra 大满贯验收单测：
 * 全量统计/命名主权/34卡默认展开/无障碍自检/统一网关/任务队列租约幂等重试/
 * 职业同义词召回/技能参数变量/工作流600ms重试校验/学科可信度与高敏边界/
 * MCP SSE/A2A 有状态任务/本地加密备份/Release 检测/网页结构化反哺/新手指引/合规文档。
 */
class Ultra1169Test {

    @After
    fun cleanup() {
        CapabilityGuard.override("cross_device", null)
        McpServer.stop()
        TaskQueue.clearForTest()
        TaskRegistry.clearForTest()
        com.shadow.allthings.security.LocalApprovalBroker.resetForTest()
    }

    // ---------------- 1. 命名主权 / 导航 / 黑匣子清零 / 34卡默认展开 ----------------

    @Test
    fun `命名主权与五大导航标签严格锁定且全局无黑匣子字样`() {
        assertEquals(listOf("我的世界", "浏览器", "适配器", "知识库", "武器库"), Page.entries.map { it.label })
        val strings = locate("src/main/res/values/strings.xml").readText()
        assertTrue(strings.contains("<string name=\"app_name\">万物之影</string>"))
        assertTrue(strings.contains("实时执行日志"))
        val en = locate("src/main/res/values-en/strings.xml").readText()
        assertTrue(en.contains("Shadow of All Things"))

        val root = File(System.getProperty("user.dir") ?: ".").let { File(it, "app") }
        val base = if (File(root, "src/main/java").isDirectory) File(root, "src/main") else locate("src/main/AndroidManifest.xml").parentFile!!
        var offender: String? = null
        base.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.forEach { f ->
            if (f.readText().contains("黑匣子")) offender = f.absolutePath
        }
        assertNull("仍发现黑匣子字样：$offender", offender)
    }

    @Test
    fun `35张能力卡默认收起并在全部功能面板展开`() {
        assertEquals(35, com.shadow.allthings.core.CapabilityRegistry.all.size)
        val vm = locate("src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        assertTrue(vm.contains("var capabilityDeckExpanded by mutableStateOf(false)"))
        assertTrue(vm.contains("capabilityDeckExpanded = false"))
        // 批次 F4：SubjectScreen 已迁入 :feature:subject，功能中心面板由 app 侧 SubjectRoute 注入
        val subject = locate("src/main/java/com/shadow/allthings/ui/SubjectRoute.kt").readText() +
            locate("feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText()
        val panel = locate("src/main/java/com/shadow/allthings/ui/components/FunctionCenterPanel.kt").readText()
        assertTrue(subject.contains("FunctionCenterPanel("))
        assertTrue(panel.contains("CapabilityDeck(vm)"))
        assertTrue(panel.contains("vm.capabilityDeckExpanded = true"))
        assertTrue(subject.contains("if (ui.isEmpty) return@LaunchedEffect"))
        val deck = locate("src/main/java/com/shadow/allthings/ui/components/CapabilityDeck.kt").readText()
        assertTrue(deck.contains("立即测试"))
        assertTrue(deck.contains("contentDescription"))
        assertTrue(deck.contains("能力卡"))
    }

    // ---------------- 2. 全量统计与升级缓存刷新 ----------------

    @Test
    fun `主界面统计不再用硬编码基线兜底`() {
        val merged = StatsController.merge(knowledge = 0, chatbook = 0, skills = 0, careers = 0, disciplines = 0, capabilities = 0)
        assertEquals(0, merged.knowledge)
        assertEquals(0, merged.chatbook)
        assertEquals(0, merged.skills)
        assertEquals(0, merged.careers)
        assertEquals(0, merged.disciplines)
        assertEquals(0, merged.capabilities)
        val bigger = StatsController.merge(knowledge = 600_000, chatbook = 430_000, skills = 10_000, careers = 15_000)
        assertEquals(600_000, bigger.knowledge)
        assertEquals(430_000, bigger.chatbook)
        assertEquals(10_000, bigger.skills)
        assertEquals(15_000, bigger.careers)
        val note = StatsController.formatNote(bigger, "检测到覆盖升级 11608 → 11609", "校验异常")
        assertTrue(note.contains("全量统计"))
        assertTrue(note.contains("600000"))
        assertTrue(note.contains("检测到覆盖升级"))
        assertTrue(note.contains("镜像校验异常"))

        val maintain = locate("src/main/java/com/shadow/allthings/core/UpgradeMaintenance.kt").readText()
        assertTrue(maintain.contains("stats_"))
        assertTrue(maintain.contains("cache_"))
        assertTrue(maintain.contains("mirror_cache_"))
        assertTrue(maintain.contains("SystemMirror.invalidateCache()"))
        assertFalse(maintain.contains("DELETE FROM"))
        assertFalse(maintain.contains("clearMemory"))
        val app = locate("src/main/java/com/shadow/allthings/core/ShadowApp.kt").readText() +
            locate("src/main/java/com/shadow/allthings/core/ShadowRuntime.kt").readText()
        assertTrue(app.contains("UpgradeMaintenance.maybeRun"))
        val vm = locate("src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        assertTrue(vm.contains("StatsController.merge"))
        assertTrue(vm.contains("StatsController.formatNote"))
    }

    // ---------------- 3. 无障碍授权返回自检 + 新手 3 步指引 ----------------

    @Test
    fun `无障碍授权返回自动变绿并自检写日志且新手三步指引存在`() {
        val tNone = A11yOnboardingController.onResume(false, false) { "x" }
        assertFalse(tNone.becameReady)
        assertNull(tNone.selfCheckLine)

        val tSame = A11yOnboardingController.onResume(true, true) { "x" }
        assertFalse(tSame.becameReady)

        var calls = 0
        val t = A11yOnboardingController.onResume(false, true) {
            calls++
            "无障碍节点树可读"
        }
        assertTrue(t.becameReady)
        assertEquals(1, calls)
        assertTrue(t.selfCheckLine!!.contains("无障碍自检"))
        assertTrue(t.selfCheckLine!!.contains("无障碍节点树可读"))
        assertTrue(A11yOnboardingController.shouldShowGuide(false))
        assertFalse(A11yOnboardingController.shouldShowGuide(true))
        assertEquals(3, Onboarding.steps.size)
        assertEquals(3, A11yOnboardingController.steps().size)
        assertTrue(Onboarding.stepText(0).contains("开启无障碍"))
        assertTrue(Onboarding.stepText(2).contains("说人话"))
        val panel = locate("src/main/java/com/shadow/allthings/ui/components/PermissionCenterPanel.kt").readText()
        assertTrue(panel.contains("onboardingVisible"))
        assertTrue(panel.contains("Onboarding.title()"))
        val vm = locate("src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        assertTrue(vm.contains("A11yOnboardingController.onResume"))
        assertTrue(vm.contains("onboardingDone"))
    }

    // ---------------- 4. 统一执行网关与 ActionChain verified ----------------

    @Test
    fun `统一执行网关只拦三类高危且远程confirm无效`() {
        val green = ExecutionGateway.decide(
            ExecutionGateway.Request(ExecutionGateway.Source.LOCAL, "open", "打开设置")
        )
        assertTrue(green.allowed)
        assertFalse(green.needsLocalConfirm)

        val localRisk = ExecutionGateway.decide(
            ExecutionGateway.Request(ExecutionGateway.Source.ACTION_CHAIN, "tap", "帮我转账 500 元")
        )
        assertFalse(localRisk.allowed)
        assertTrue(localRisk.needsLocalConfirm)
        assertEquals(HighRiskKind.FUNDS_TRANSFER, localRisk.risk)

        val confirmed = ExecutionGateway.decide(
            ExecutionGateway.Request(ExecutionGateway.Source.WORKFLOW, "run", "清空数据库", localConfirmed = true)
        )
        assertTrue(confirmed.allowed)

        val remoteGreen = ExecutionGateway.decide(
            ExecutionGateway.Request(ExecutionGateway.Source.MCP, "call", "扫描局域网")
        )
        assertTrue(remoteGreen.allowed)

        val remoteSpoof = ExecutionGateway.decide(
            ExecutionGateway.Request(
                ExecutionGateway.Source.A2A, "send", "未签名强行接入底层",
                remoteConfirmed = true
            )
        )
        assertFalse(remoteSpoof.allowed)
        assertTrue(remoteSpoof.needsLocalConfirm)
        assertTrue(remoteSpoof.reason.contains("confirm=true 无效"))

        runBlocking {
            val denied = ExecutionGateway.gate(
                ExecutionGateway.Request(ExecutionGateway.Source.MCP, "call", "转账 10 元")
            ) { _, _ -> false }
            assertFalse(denied.allowed)
            val approved = ExecutionGateway.gate(
                ExecutionGateway.Request(ExecutionGateway.Source.MCP, "call", "转账 10 元")
            ) { _, _ -> true }
            assertTrue(approved.allowed)
            var executed = false
            val out = ExecutionGateway.dispatch(
                req = ExecutionGateway.Request(ExecutionGateway.Source.LOCAL, "open", "打开设置"),
                localApprover = { _, _ -> false },
                executor = { executed = true; "ok-1169" }
            )
            assertTrue(out.allowed && out.ok && executed)
            assertEquals("ok-1169", out.detail)
        }

        val chain = locate("src/main/java/com/shadow/allthings/automation/ActionChainExecutor.kt").readText()
        assertTrue(chain.contains("ExecutionGateway.decide"))
        assertTrue(chain.contains("ActionResult(verified"))
        assertTrue(chain.contains("不报成功"))
    }

    // ---------------- 5. TaskQueue 租约 / 幂等 / 重试 / TaskRegistry 回执 ----------------

    @Test
    fun `任务队列幂等租约过期重试与回执全路径`() {
        TaskQueue.clearForTest()
        TaskRegistry.clearForTest()
        val first = TaskQueue.enqueue("sync", "payload-1", "idem-1", maxRetries = 1, now = 1000)
        val dup = TaskQueue.enqueue("sync", "payload-2", "idem-1", maxRetries = 1, now = 1001)
        assertEquals(first, dup)
        assertEquals(1, TaskQueue.all().size)

        val lease1 = TaskQueue.lease(now = 2000, leaseMs = 100)
        assertNotNull(lease1)
        assertEquals(first, lease1!!.id)
        assertEquals(TaskQueue.State.LEASED, lease1.state)
        assertEquals(1, lease1.attempts)
        // 租约未过期时不能被重复领取
        assertNull(TaskQueue.lease(now = 2050, leaseMs = 100))
        // 租约过期后可被重新领取（防崩溃卡死）
        val lease2 = TaskQueue.lease(now = 2200, leaseMs = 100)
        assertNotNull(lease2)
        assertEquals(2, lease2!!.attempts)
        val dead = TaskQueue.complete(first, ok = false, detail = "boom", now = 2300)
        assertEquals(TaskQueue.State.DEAD, dead?.state)

        // 重试成功路径
        val second = TaskQueue.enqueue("sync", "payload-3", "idem-2", maxRetries = 2, now = 3000)
        val l = TaskQueue.lease(now = 3100, leaseMs = 100)!!
        assertEquals(second, l.id)
        val retryPending = TaskQueue.complete(second, ok = false, detail = "first fail", now = 3200)
        assertEquals(TaskQueue.State.PENDING, retryPending?.state)
        val l2 = TaskQueue.lease(now = 3300, leaseMs = 100)!!
        assertEquals(2, l2.attempts)
        val done = TaskQueue.complete(second, ok = true, detail = "success", now = 3400)
        assertEquals(TaskQueue.State.DONE, done?.state)
        assertEquals("DONE", TaskRegistry.get(l2.receiptId)?.state)
        assertTrue(TaskRegistry.get(l2.receiptId)?.detail?.contains("success") == true)
        assertEquals(0, TaskQueue.pendingCount())
    }

    // ---------------- 6. 职业卡同义词分词召回 ----------------

    @Test
    fun `职业卡月度复盘同义词召回与零命中智能推荐`() {
        val expanded = CareerRecall.expand("月度复盘")
        assertTrue(expanded.contains("月度总结"))
        assertTrue(expanded.contains("经营复盘"))
        assertTrue(expanded.contains("复盘"))
        assertTrue(CareerRecall.tokens("月度复盘").isNotEmpty())
        assertTrue(CareerRecall.tokens("KA客户").contains("ka"))
        assertTrue(CareerRecall.suggest("月度复盘").isNotEmpty())
        val line = CareerRecall.suggestionLine("月度复盘")
        assertTrue(line != null && line.startsWith("你是不是想找：") && line.endsWith("？"))
        val scoreHigh = CareerRecall.score(
            "月度复盘", "月度总结专员", "互联网", "运营", listOf("月度总结", "复盘"), "经营复盘"
        )
        val scoreLow = CareerRecall.score("月度复盘", "仓库搬运", "物流", "搬运工", listOf("装卸"))
        assertTrue(scoreHigh > scoreLow)
        val repo = locate("src/main/java/com/shadow/allthings/data/CareerCardRepository.kt").readText()
        assertTrue(repo.contains("CareerRecall.expand"))
        assertTrue(repo.contains("fun recall("))
        assertTrue(repo.contains("suggestionLine"))
        val arsenal = locate("feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt").readText()
        assertTrue(arsenal.contains("careerSuggestion"))
    }

    // ---------------- 7. 技能参数 {{query}} 与工作流 600ms 超时/重试/校验 ----------------

    @Test
    fun `技能变量支持query动态参数且兼容默认值`() {
        val steps = listOf(
            ActionStep(ActionType.INPUT_TEXT, value = "{{query}}"),
            ActionStep(ActionType.OPEN_APP, target = "{{app=设置}}"),
            ActionStep(ActionType.INPUT_TEXT, value = "{{text=默认内容}}")
        )
        assertTrue(SkillBinder.hasParams(steps))
        val rendered = SkillBinder.render(steps, "搜索量子计算")
        assertEquals("搜索量子计算", rendered[0].value)
        assertEquals("设置", rendered[1].target)
        assertEquals("默认内容", rendered[2].value)
        val withVars = SkillBinder.render(steps, "随便", mapOf("query" to "月度复盘", "text" to "自定义"))
        assertEquals("月度复盘", withVars[0].value)
        assertEquals("自定义", withVars[2].value)
        val binder = locate("src/main/java/com/shadow/allthings/skill/SkillBinder.kt").readText()
        assertTrue(binder.contains("\"query\""))
        val engine = locate("src/main/java/com/shadow/allthings/workflow/WorkflowEngine.kt").readText()
        assertTrue(engine.contains("STEP_TIMEOUT_MS"))
        assertTrue(engine.contains("失败后等待 600ms 重试成功"))
        assertTrue(engine.contains("ActionType.WAIT"))
    }

    @Test
    fun `工作流步骤串联600ms超时重试与页面校验`() {
        assertEquals(600L, WorkflowStepRunner.STEP_TIMEOUT_MS)
        runBlocking {
            var calls = 0
            val ok = WorkflowStepRunner.run(
                steps = listOf(WorkflowStepRunner.Step("串联步骤", retry = 1, requirePageVerify = true)),
                execute = { _, attempt ->
                    calls = attempt
                    if (attempt == 1) WorkflowStepRunner.StepResult(false, "首次失败")
                    else WorkflowStepRunner.StepResult(true, "重试成功")
                },
                verifyPage = { true }
            )
            assertTrue(ok.ok)
            assertEquals(2, calls)
            assertTrue(ok.log.any { it.contains("重试成功") })

            val verifyFail = WorkflowStepRunner.run(
                steps = listOf(WorkflowStepRunner.Step("页面校验", retry = 1, requirePageVerify = true)),
                execute = { _, _ -> WorkflowStepRunner.StepResult(true, "动作完成") },
                verifyPage = { false }
            )
            assertFalse(verifyFail.ok)
            assertTrue(verifyFail.log.any { it.contains("页面校验未通过") })

            val started = System.currentTimeMillis()
            val timeout = WorkflowStepRunner.run(
                steps = listOf(WorkflowStepRunner.Step("超时等待", retry = 0, requirePageVerify = true, waitBeforeMs = 5_000)),
                execute = { _, _ -> WorkflowStepRunner.StepResult(true, "动作完成") },
                verifyPage = { delay(1_500); true }
            )
            val elapsed = System.currentTimeMillis() - started
            assertFalse(timeout.ok)
            assertTrue("等待应被 600ms 上限截断，实际 ${elapsed}ms", elapsed in 500..2_500)
        }
    }

    // ---------------- 8. 24 门学科可信度标签 + 高敏边界 ----------------

    @Test
    fun `24门学科均带可信度标签且医学法律金融有清晰边界`() {
        assertEquals(24, OmniDisciplineLab.engines.size)
        assertEquals(OmniDisciplineLab.TRUST_SANDBOX, OmniDisciplineLab.trustLabel("math_symbolic", true, "QuickJS"))
        assertEquals(OmniDisciplineLab.TRUST_RULE, OmniDisciplineLab.trustLabel("law_contract", true, "Rhino-JS"))
        assertEquals(OmniDisciplineLab.TRUST_FALLBACK, OmniDisciplineLab.trustLabel("math_symbolic", false, "error"))
        assertEquals(4, OmniDisciplineLab.highSensitivityEngines().size)
        listOf("medical_health", "law_contract", "econ_finance", "business_finance").forEach { id ->
            val b = OmniDisciplineLab.highSensitivityBoundary(id)
            assertTrue("$id 缺少能力边界", b != null && b.contains("能力边界"))
        }
        assertNull(OmniDisciplineLab.highSensitivityBoundary("math_symbolic"))

        val math = OmniDisciplineLab.solve("求导数 x^3 在 x=2 的导数值", "math_symbolic", probe = true)
        assertTrue(math.ok)
        assertEquals(OmniDisciplineLab.TRUST_SANDBOX, math.trust)
        assertTrue(math.output.contains("可信度：${OmniDisciplineLab.TRUST_SANDBOX}"))

        val law = OmniDisciplineLab.solve(
            "合同 违约金 10000 实际损失 3000 概不退款 最终解释权 诉讼时效 3 年", "law_contract", probe = true
        )
        assertTrue(law.ok)
        assertEquals(OmniDisciplineLab.TRUST_RULE, law.trust)
        assertTrue(law.output.contains("能力边界"))

        val med = OmniDisciplineLab.solve("血压 150 90 血糖 7.8 心率 110 服用阿司匹林 华法林", "medical_health", probe = true)
        assertTrue(med.ok)
        assertTrue(med.output.contains("能力边界"))

        val fin = OmniDisciplineLab.solve("复利 本金 10000 年利率 0.05 年数 10", "econ_finance", probe = true)
        assertTrue(fin.ok)
        assertTrue(fin.output.contains("能力边界"))
        // v2.3.5 最高铁律：外部云端网页 AI 已彻底下线，全部本地闭环
        assertFalse(java.io.File("src/main/java/com/shadow/allthings/core/CloudAiWebRunner.kt").exists())
        assertFalse(java.io.File("src/main/java/com/shadow/allthings/llm/CloudSlot.kt").exists())
    }

    // ---------------- 9. MCP HTTP SSE ----------------

    @Test
    fun `MCP支持HTTP_SSE流式事件推送且鉴权生效`() {
        CapabilityGuard.override("cross_device", true)
        assertTrue(McpServer.start(0, "sse-token-1169").isSuccess)
        val port = McpServer.port
        // 无 Token 访问 SSE：401
        assertEquals(401, http(port, "GET", "/mcp/sse").first)

        Socket("127.0.0.1", port).use { sse ->
            sse.soTimeout = 6000
            val out = sse.getOutputStream()
            out.write(
                ("GET /mcp/sse HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer sse-token-1169\r\nAccept: text/event-stream\r\n\r\n")
                    .toByteArray(Charsets.UTF_8)
            )
            out.flush()
            val reader = BufferedReader(InputStreamReader(sse.getInputStream(), Charsets.UTF_8))
            val head = ArrayList<String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                head.add(line)
            }
            assertTrue(head.first().contains("200"))
            assertTrue(head.any { it.contains("text/event-stream") })
            val readyLines = ArrayList<String>()
            var sawReady = false
            repeat(3) {
                val line = reader.readLine() ?: return@repeat
                readyLines.add(line)
                if (line.startsWith("event: ready")) sawReady = true
            }
            assertTrue("SSE 未收到 ready 事件：$readyLines", sawReady)
            assertTrue(readyLines.any { it.contains("\"transport\":\"http-sse\"") })

            // 触发一次 RPC，SSE 应实时收到 message 事件
            val body = JSONObject().put("jsonrpc", "2.0").put("id", 7).put("method", "ping").toString()
            val post = http(
                port, "POST", "/mcp",
                mapOf("Authorization" to "Bearer sse-token-1169", "Content-Type" to "application/json"),
                body
            )
            assertEquals(200, post.first)
            var sawMessage = false
            var dataLine = ""
            val deadline = System.currentTimeMillis() + 4000
            while (System.currentTimeMillis() < deadline && !(sawMessage && dataLine.isNotEmpty())) {
                val line = reader.readLine() ?: break
                if (line.startsWith("event: message")) sawMessage = true
                if (line.startsWith("data: ")) dataLine = line
            }
            assertTrue("SSE 未收到 message 事件", sawMessage)
            assertTrue(dataLine.contains("\"id\":7"))
        }
        val mcpSource = locate("src/main/java/com/shadow/allthings/mcp/McpServer.kt").readText()
        assertTrue(mcpSource.contains("/mcp/sse"))
        assertTrue(mcpSource.contains("text/event-stream"))
        assertTrue(mcpSource.contains("event: "))
    }

    // ---------------- 10. A2A 有状态任务生命周期 ----------------

    @Test
    fun `A2A支持任务进度查询与取消的完整生命周期`() {
        CapabilityGuard.override("cross_device", true)
        val server = A2aServer({ text ->
            if (text == "slow") {
                Thread.sleep(350)
                "slow-done"
            } else "echo:$text"
        }, "a2a-secret-1169")
        try {
            assertTrue(server.start(0).contains("127.0.0.1"))
            val port = server.port
            val headers = mapOf("Content-Type" to "application/json", "X-Shadow-Token" to "a2a-secret-1169")

            // 异步任务：立即返回 working
            val asyncSend = JSONObject().put("jsonrpc", "2.0").put("id", 1)
                .put("method", "tasks/send")
                .put("params", JSONObject().put("id", "task-async-1169").put("text", "slow").put("async", true))
                .toString()
            val sendResp = http(port, "POST", "/", headers, asyncSend)
            assertEquals(200, sendResp.first)
            assertTrue(sendResp.second.contains("\"state\":\"working\""))

            // tasks/get 进度查询
            val getWorking = JSONObject().put("jsonrpc", "2.0").put("id", 2)
                .put("method", "tasks/get")
                .put("params", JSONObject().put("id", "task-async-1169"))
                .toString()
            val working = http(port, "POST", "/", headers, getWorking)
            assertTrue(working.second.contains("\"state\":\"working\""))

            // tasks/cancel 取消
            val cancel = JSONObject().put("jsonrpc", "2.0").put("id", 3)
                .put("method", "tasks/cancel")
                .put("params", JSONObject().put("id", "task-async-1169"))
                .toString()
            val canceled = http(port, "POST", "/", headers, cancel)
            assertTrue(canceled.second.contains("\"state\":\"canceled\""))

            // 取消后不会被后台线程覆盖回 completed
            Thread.sleep(550)
            val after = http(port, "POST", "/", headers, getWorking)
            assertTrue(after.second.contains("\"state\":\"canceled\""))
            assertFalse(after.second.contains("slow-done"))

            // 同步任务 + 已完成不可取消
            val syncSend = JSONObject().put("jsonrpc", "2.0").put("id", 4)
                .put("method", "tasks/send")
                .put("params", JSONObject().put("id", "task-sync-1169").put("text", "hi"))
                .toString()
            val syncResp = http(port, "POST", "/", headers, syncSend)
            assertTrue(syncResp.second.contains("echo:hi"))
            assertTrue(syncResp.second.contains("\"state\":\"completed\""))
            val getSync = JSONObject().put("jsonrpc", "2.0").put("id", 5)
                .put("method", "tasks/get")
                .put("params", JSONObject().put("id", "task-sync-1169"))
                .toString()
            assertTrue(http(port, "POST", "/", headers, getSync).second.contains("\"progress\":100"))
            val cancelDone = JSONObject().put("jsonrpc", "2.0").put("id", 6)
                .put("method", "tasks/cancel")
                .put("params", JSONObject().put("id", "task-sync-1169"))
                .toString()
            val cancelResp = http(port, "POST", "/", headers, cancelDone)
            assertTrue(cancelResp.second.contains("-32002"))

            // 不存在的任务
            val missing = JSONObject().put("jsonrpc", "2.0").put("id", 7)
                .put("method", "tasks/get")
                .put("params", JSONObject().put("id", "nope"))
                .toString()
            assertTrue(http(port, "POST", "/", headers, missing).second.contains("-32001"))
        } finally {
            server.stop()
        }
        val src = locate("src/main/java/com/shadow/allthings/a2a/A2aServer.kt").readText()
        assertTrue(src.contains("\"tasks/get\""))
        assertTrue(src.contains("\"tasks/cancel\""))
        assertTrue(src.contains("stateTransitionHistory\", true"))
    }

    // ---------------- 11. 本地加密备份 / Release 检测 / 网页反哺 / 工具单一入口 ----------------

    @Test
    fun `本地加密备份导出导入与篡改拒绝`() {
        val payload = """{"chats":[{"content":"你好"}],"versionCode":11609}"""
        val token = BackupCenter.export(payload, "shadow-pass-1169", createdAt = 1_700_000_000_000L)
        assertTrue(token.contains("shadow-backup"))
        assertTrue(token.contains("shadow-backup") && !token.contains("你好"))
        assertEquals(payload, BackupCenter.import(token, "shadow-pass-1169"))
        assertNull(BackupCenter.import(token, "wrong-pass"))
        val tampered = token.replace("\"version\":1", "\"version\":9")
        assertNull(BackupCenter.import(tampered, "shadow-pass-1169"))
        val h = BackupCenter.header(token)
        assertEquals(1, h?.version)
        assertEquals(1_700_000_000_000L, h?.createdAt)

        val backupController = locate("src/main/java/com/shadow/allthings/ui/controllers/BackupController.kt").readText()
        assertTrue(backupController.contains("exportEncrypted"))
        assertTrue(backupController.contains("restoreFromEncrypted"))
        val root = locate("src/main/java/com/shadow/allthings/ui/RootScreen.kt").readText()
        assertTrue(root.contains("备份口令"))
        assertTrue(root.contains("导入并恢复"))
    }

    @Test
    fun `Release版本检测解析与版本比较及降级提示`() {
        val json = """
            {"tag_name":"v1.17.0-ultra","name":"v1.17.0","html_url":"https://github.com/x/y/releases/tag/v1.17.0-ultra",
             "published_at":"2027-01-01T00:00:00Z","prerelease":false,"body":"notes",
             "assets":[{"name":"Shadow-1.17.0-arm64.apk","size":123456,"digest":"sha256:abc","browser_download_url":"https://x/a.apk"}]}
        """.trimIndent()
        val rel = ReleaseChecker.parseRelease(json)
        assertNotNull(rel)
        assertEquals("v1.17.0-ultra", rel!!.tag)
        assertEquals(1, rel.assets.size)
        assertEquals(123456L, rel.assets[0].size)
        assertEquals("sha256:abc", rel.assets[0].digest)
        assertTrue(ReleaseChecker.isNewer("v1.17.0-ultra", "1.16.9-ultra"))
        assertFalse(ReleaseChecker.isNewer("v1.16.9-ultra", "1.16.9-ultra"))
        assertFalse(ReleaseChecker.isNewer("v1.16.8-ultra", "1.16.9-ultra"))
        assertTrue(ReleaseChecker.compare("1.17.0", "1.16.9") > 0)
        val ev = ReleaseChecker.evaluate(rel, "1.16.9-ultra")
        assertTrue(ev.hasUpdate)
        assertTrue(ev.summary.contains("发现新版本"))
        assertTrue(ev.summary.contains("sha256:abc"))
        val same = ReleaseChecker.evaluate(rel, "1.17.0-ultra")
        assertFalse(same.hasUpdate)
        assertTrue(same.summary.contains("已是最新版本"))
        val controller = locate("src/main/java/com/shadow/allthings/ui/controllers/UpdateController.kt").readText()
        assertTrue(controller.contains("ReleaseChecker"))
        assertTrue(controller.contains("不影响本地使用"))
    }

    @Test
    fun `浏览器提纯结构化反哺职业卡与工具单一入口`() {
        val text = "本文介绍运营团队如何做月度复盘：先汇总本月拉新与促活数据，再分析转化率与留存，" +
            "最后输出经营复盘报告并安排下月活动计划。运营专员需要协同产品、市场和客服团队，持续优化私域运营流程。"
        val ex = BrowserCareerExtractor.extract("月度复盘实操指南", text, "https://example.com/review")
        assertEquals("月度复盘实操指南", ex.title)
        assertTrue(ex.summary.isNotBlank())
        assertEquals("市场/运营", ex.industry)
        assertTrue(ex.keywords.isNotEmpty())
        assertTrue(ex.sop.lines().isNotEmpty())
        val card = BrowserCareerExtractor.toCareerCard(ex, "https://example.com/review")
        assertEquals("web_ingest", card.kind)
        assertEquals(ex.title, card.name)
        assertEquals("https://example.com/review", card.source)
        val vm = locate("src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        assertTrue(vm.contains("BrowserCareerExtractor.extract"))
        assertTrue(vm.contains("职业卡索引新增"))
        assertTrue(vm.contains("新增 \$cardSaved 条"))
        assertTrue(vm.contains("提纯结构化反哺职业卡"))
        // 工具沉淀单一入口：saveTool 委托 runAndSaveTool（先沙箱跑通再落库）
        // 批次 E 第三步：工具沉淀实现已迁入 ArsenalPageController，ViewModel 只保留转发
        val ctrl = locate("src/main/java/com/shadow/allthings/ui/controllers/ArsenalPageController.kt").readText()
        val saveIdx = ctrl.indexOf("fun saveTool(")
        val saveBody = ctrl.substring(saveIdx, ctrl.indexOf("fun runAndSaveTool", saveIdx))
        assertTrue(saveBody.contains("runAndSaveTool("))
        assertTrue(vm.contains("fun saveTool(") && vm.contains("fun runAndSaveTool("))
    }

    @Test
    fun `合规文档与签名密钥环境变量到位`() {
        val license = locate("DATA_LICENSE.md").readText()
        assertTrue(license.contains("数据来源"))
        assertTrue(license.contains("开源许可证"))
        assertTrue(license.contains("Apache-2.0"))
        assertTrue(license.contains("MPL-2.0"))
        assertTrue(license.contains("合规"))
        val gradle = locate("app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionCode = 50508"))
        assertTrue(gradle.contains("versionName = \"5.6.10-keyfix\""))
        assertTrue(gradle.contains("isMinifyEnabled = true"))
        assertTrue(gradle.contains("isShrinkResources = true"))
        assertTrue(gradle.contains("SHADOW_STORE_PASSWORD"))
        assertFalse(gradle.contains("storePassword = \"shadow_of_all_things\""))
        assertFalse(gradle.contains("keyPassword = \"shadow_of_all_things\""))
        val controllers = locate("src/main/java/com/shadow/allthings/ui/controllers/StatsController.kt")
        assertTrue(controllers.isFile)
        assertTrue(locate("src/main/java/com/shadow/allthings/ui/controllers/BackupController.kt").isFile)
        assertTrue(locate("src/main/java/com/shadow/allthings/ui/controllers/UpdateController.kt").isFile)
        assertTrue(locate("src/main/java/com/shadow/allthings/ui/controllers/A11yOnboardingController.kt").isFile)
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
                    if (!headers.keys.any { it.equals("Content-Type", true) }) {
                        append("Content-Type: application/json\r\n")
                    }
                    append("Content-Length: ${bytes.size}\r\n")
                }
                append("\r\n")
            }
            socket.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            if (bytes.isNotEmpty()) socket.getOutputStream().write(bytes)
            socket.getOutputStream().flush()
            val raw = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val status = raw.lineSequence().firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            val bodyPart = raw.substringAfter("\r\n\r\n", "")
            return status to bodyPart
        }
    }
}
