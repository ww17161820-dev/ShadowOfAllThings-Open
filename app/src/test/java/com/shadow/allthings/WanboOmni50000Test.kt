package com.shadow.allthings

import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.codegen.CodeExecutor
import com.shadow.allthings.codegen.CodeRunOutcome
import com.shadow.allthings.codegen.LocalCodeSmith
import com.shadow.allthings.core.FourStageQuest
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.diagnostics.DeviceAcceptanceProbes
import com.shadow.allthings.graph.CausalGraphCompiler
import com.shadow.allthings.graph.CausalKnowledgeGraph
import com.shadow.allthings.graph.CausalLayer
import com.shadow.allthings.graph.CausalRecord
import com.shadow.allthings.living.ContextAssembler
import com.shadow.allthings.living.ContextSection
import com.shadow.allthings.living.DoctorCouncilEngine
import com.shadow.allthings.living.DoctorLifeKernel
import com.shadow.allthings.living.LivingIronLaw
import com.shadow.allthings.living.WorldLivingOs
import com.shadow.allthings.omni.OmniOrganism
import com.shadow.allthings.research.LambdaResearchEngine
import com.shadow.allthings.research.ResearchSource
import com.shadow.allthings.research.WebResearchOrchestrator
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.training.CurriculumItem
import com.shadow.allthings.training.EvalCase
import com.shadow.allthings.training.WeightlessTrainingLoop
import com.shadow.allthings.voice.DeepDiscourseEngine
import com.shadow.allthings.voice.DiscourseIntent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * v5.5.0-minimal 终极验收：
 *  P0 DoctorLifeKernel + ContextAssembler 预算装配；
 *  P1 DeepDiscourseEngine 统一话语状态；
 *  P2 全库分层因果索引子图接入议会；
 *  P2.5 多源对比矩阵 / 冲突检测 / 研究计划确认 / 来源时间徽标；
 *  P3 LocalCodeSmith 自然语言 → DAG → 配方脚本 → 沙箱校验 → 回读自愈；
 *  P4 无权重训练闭环（示范 / A-B 偏好 / 课程 / 评测门 / 版本回滚）；
 *  P5 35 卡 / 89 工具 / 10 验收链路 / 自治记忆状态接入全息与小组件，数据零减少与 0 模型铁律。
 */
class WanboOmni50000Test {

    // ==================== P0 统一生命内核 + 上下文预算 ====================

    @Test
    fun p0_context_assembler_respects_budget_and_priority() {
        val assembler = ContextAssembler(120)
        val out = assembler.assemble(
            "测试",
            listOf(
                ContextSection("高优", "A".repeat(80), priority = 10),
                ContextSection("中优", "B".repeat(80), priority = 5),
                ContextSection("低优", "C".repeat(80), priority = 1)
            )
        )
        assertTrue(out.usedChars <= 120)
        assertTrue(out.sections.any { it.name == "高优" })
        assertTrue(out.dropped.contains("低优") || out.dropped.contains("中优"))
        assertTrue(out.summary().contains("上下文"))
    }

    @Test
    fun p0_kernel_connects_world_hub_discourse_gate_trace_and_dag() {
        val world = WorldLivingOs()
        val kernel = DoctorLifeKernel(
            worldProvider = { world },
            memoryProvider = { listOf("用户偏好：先给结论") },
            causalProvider = { null }
        )
        val turn = kernel.begin(
            "先查知识库然后给我结论；同时记录到时间线",
            source = "test",
            history = listOf("上一轮：查知识库"),
            busy = false,
            now = 1_800_000_000_000L
        )
        assertNotNull(turn.discourse)
        assertTrue(turn.context.usedChars <= kernel.assembler().budget())
        assertTrue(turn.context.sections.any { it.name == "当前话语" })
        assertTrue(turn.discourse.canonicalText.isNotBlank())
        assertTrue(turn.gate.allowed)
        assertNotNull("复合目标应自动拆出 DAG", turn.dag)
        assertTrue(turn.dag!!.nodes.size >= 2)
        assertEquals(GlobalUiStateHub.current.revision, turn.hubRevision)
        assertTrue(turn.summary().contains("生命内核回合"))

        kernel.finish(turn, "已完成测试答复", ok = true, now = 1_800_000_000_100L)
        assertTrue(world.soul.events().any { it.kind == "kernel_turn" })
        assertTrue(kernel.snapshot().contains("DoctorLifeKernel 在线"))
        kernel.discourse.reset()
    }

    // ==================== P1 统一话语状态 ====================

    @Test
    fun p1_discourse_unifies_reference_emotion_slot_and_cancel() {
        val engine = DeepDiscourseEngine()
        // 多轮上下文补全 + 追问
        val follow = engine.analyze(
            "那它呢",
            source = "chat",
            history = listOf("计算 1+1", "计算 2+2"),
            busy = false,
            now = 1_800_000_000_000L
        )
        assertEquals(DiscourseIntent.FOLLOW_UP, follow.intent)
        assertTrue("应接回上一轮主题", follow.contextualText.contains("计算 2+2"))
        assertTrue(follow.prosody.styledText.isNotBlank())

        // 情绪识别
        val urgent = engine.analyze("急死了快停", source = "chat", busy = false, now = 1_800_000_000_100L)
        assertEquals("焦急", urgent.emotion.label)
        assertTrue(urgent.emotion.intensity >= 0.6f)
        assertNotNull(DeepDiscourseEngine.empathyPrefix(urgent.emotion))

        // 槽位：填写 / 取消 / 90 秒超时
        val slotEngine = DeepDiscourseEngine(session = "slot-test")
        slotEngine.bindPending("SCRIPT", "code", "请补充代码？") { it.length >= 3 }
        val filled = slotEngine.analyze("print(1)", history = emptyList(), now = System.currentTimeMillis())
        assertTrue(filled.pendingSlotFilled)
        assertEquals("print(1)", filled.canonicalText)

        slotEngine.bindPending("SCRIPT", "code", "请补充代码？")
        val cancelled = slotEngine.analyze("取消", history = emptyList(), now = System.currentTimeMillis())
        assertEquals(DiscourseIntent.CANCEL, cancelled.intent)
        assertEquals(null, cancelled.pendingSlotQuestion)

        slotEngine.bindPending("SCRIPT", "code", "请补充代码？")
        val expired = slotEngine.analyze(
            "无关回答",
            history = emptyList(),
            now = System.currentTimeMillis() + com.shadow.allthings.runtime.ConversationKernel.PENDING_TTL_MS + 1000L
        )
        assertTrue("超过 90 秒必须判超时", expired.pendingSlotExpired)
        assertEquals(null, expired.pendingSlotQuestion)
    }

    // ==================== P2 全库分层因果图 ====================

    @Test
    fun p2_causal_graph_compiles_layers_and_builds_subgraph_for_council() {
        val graph = CausalKnowledgeGraph()
        val disciplines = com.shadow.allthings.lab.UniversalDisciplineEngine.disciplines
        graph.compile(CausalGraphCompiler.fromDisciplines(disciplines))
        assertEquals(118, graph.stats().layerCounts[CausalLayer.DISCIPLINE])

        // 五层资产：学科 / 职业卡 / 技能 / 知识库 / 对话百科
        val career = com.shadow.allthings.data.CareerCard(
            1, "preset", "护理", "医疗", "护士", "门诊", "照护患者",
            listOf("护理", "血压"), "先评估风险导致护理差错减少。", "", "", "test"
        )
        val skill = com.shadow.allthings.data.DexEntry(
            1, "二维码生成", "生成二维码", "工具", "android", "", "二维码导致跳转。", "ok", listOf("扫码")
        )
        val kb = com.shadow.allthings.data.KnowledgeEntry(
            id = 1,
            library = com.shadow.allthings.data.KnowledgeLibrary.entries.first(),
            title = "高血压",
            stage = com.shadow.allthings.data.KnowledgeStage.entries.first(),
            tags = listOf("健康", "血压"),
            content = "因为熬夜所以血压升高。血压升高导致风险增加。",
            subTags = listOf("慢病")
        )
        graph.compile(CausalGraphCompiler.fromCareers(listOf(career)))
        graph.compile(CausalGraphCompiler.fromSkills(listOf(skill)))
        graph.compile(CausalGraphCompiler.fromKnowledge(listOf(kb)))
        graph.compile(
            listOf(CausalRecord(CausalLayer.ENCYCLOPEDIA, "熬夜百科", listOf("睡眠"), "熬夜导致注意力下降。注意力下降导致出错增加。", "test"))
        )
        val stats = graph.stats()
        CausalLayer.entries.forEach { layer ->
            assertTrue("缺少分层 ${layer.label}", (stats.layerCounts[layer] ?: 0) > 0)
        }
        assertTrue(stats.render().contains("分层因果索引"))

        val sub = graph.subgraph("熬夜注意力下降", maxNodes = 12, maxEdges = 18)
        assertFalse(sub.isEmpty)
        assertTrue(sub.edges.isNotEmpty())
        assertTrue(sub.render().contains("分层因果子图"))
        val paths = graph.multiHop("熬夜", maxHops = 3)
        assertTrue("应能找到多跳因果路径", paths.any { it.size >= 2 })

        // 接入博士议会：议员证据与收敛体现分层因果子图
        val council = DoctorCouncilEngine(causalProvider = { q -> graph.subgraph(q) })
            .convene("熬夜导致注意力下降和出错增加，有什么风险和方案？", deep = true, maxSeats = 5)
        assertNotNull(council.causal)
        assertTrue(council.host.evidence.contains("分层因果子图"))
        assertTrue(council.convergence.contains("分层因果索引"))
        assertTrue(council.renderText().contains("分层因果子图"))
    }

    // ==================== P2.5 多源对比研究 ====================

    @Test
    fun p2_5_research_adds_matrix_conflicts_plan_and_time_badges() = runBlocking {
        val engine = LambdaResearchEngine("A") { _, _ ->
            listOf(
                ResearchSource(
                    "实验记录", "https://example.com/2025/03/exp",
                    "高温试验显示温度上限是 100℃。该材料可以用于电池。",
                    "A", publishedAt = 1_741_000_000_000L
                ),
                ResearchSource(
                    "对照报告", "https://example.com/report",
                    "对照试验显示温度上限是 80℃。该材料不能用于电池。",
                    "B", timeLabel = "2026-01-02"
                )
            )
        }
        val orchestrator = WebResearchOrchestrator(listOf(engine), perEngineTimeoutMs = 500)

        val pending = orchestrator.researchWithPlan("电池材料温度上限", confirmedPlan = false, learn = false)
        assertTrue(pending.offline)
        assertNotNull(pending.plan)
        assertFalse(pending.plan!!.confirmed)
        assertTrue(pending.summary.contains("待确认"))
        assertTrue(pending.plan!!.steps.size == 4)

        val finding = orchestrator.researchWithPlan("电池材料温度上限", confirmedPlan = true, learn = false)
        assertFalse(finding.offline)
        assertNotNull(finding.comparison)
        val matrix = finding.comparison!!
        assertEquals(2, matrix.columns.size)
        assertTrue(matrix.rows.any { it.dimension == "来源时间" })
        assertTrue(matrix.rows.size >= 2)
        assertTrue("应检测同单位数值冲突", finding.conflicts.any { it.topic.contains("数值") })
        assertTrue("应检测极性冲突", finding.conflicts.any { it.topic.contains("极性") })
        assertEquals(2, finding.sourceBadges.size)
        assertTrue(finding.sourceBadges[1].contains("2026-01-02"))
        val text = finding.render()
        assertTrue(text.contains("多源对比矩阵"))
        assertTrue(text.contains("冲突"))
        assertTrue(text.contains("来源时间"))
    }

    @Test
    fun p2_5_four_stage_quest_plan_confirmation_and_source_time_badge() = runBlocking {
        val quest = FourStageQuest { url ->
            when {
                url.contains("action=query") -> """{"query":{"search":[{"title":"量子计算","snippet":"2025-06-01 量子计算利用量子比特"}]}}"""
                url.contains("/page/summary/") -> """{"extract":"量子计算是一种利用量子力学原理进行计算的技术。"}"""
                else -> null
            }
        }
        val pending = quest.run("量子计算", planConfirmed = false)
        assertFalse(pending.ok)
        assertEquals(4, pending.stages.size)
        assertTrue(pending.stages.all { !it.confirmed })
        assertTrue(pending.finalAnswer.contains("待确认"))

        assertTrue(quest.confirmResearchPlan("量子计算"))
        assertTrue(quest.isPlanConfirmed("量子计算"))
        val done = quest.run("量子计算", planConfirmed = true)
        assertTrue(done.ok)
        assertEquals(4, done.stages.size)
        assertTrue(done.stages.first().sourceTime.contains("2025-06-01"))
        assertTrue(done.stages.last().sourceTime.isNotBlank())
        assertEquals("来源时间 2024年7月8", quest.sourceTimeBadge("发布日期 2024 年 7 月 8 日", ""))
        assertTrue(quest.sourceTimeBadge("没有日期", "").contains("检索时点"))
    }

    // ==================== P3 LocalCodeSmith ====================

    @Test
    fun p3_codesmith_goal_to_dag_recipe_guard_and_sandbox() = runBlocking {
        val smith = LocalCodeSmith()
        val result = smith.smith("自造脚本：统计这段文本的词频 万物之影 万物皆可连")
        assertTrue(result.render(), result.ok)
        assertNotNull(result.recipe)
        val recipe = result.recipe!!
        assertEquals("python", recipe.runtime)
        assertEquals("wordcount", recipe.template)
        assertTrue(ScriptGuard.inspect(recipe.code, recipe.runtime).allowed)
        assertTrue(result.dag.nodes.any { it.id == "parse" })
        assertTrue(result.dag.nodes.any { it.id == "readback" })
        assertTrue(result.dagResult!!.ok)
        assertTrue(result.steps.any { it.nodeId == "validate" && it.ok })
        assertTrue(result.render().contains("LocalCodeSmith"))
    }

    @Test
    fun p3_codesmith_heals_after_sandbox_readback_failure() = runBlocking {
        val calls = AtomicInteger(0)
        val flaky = CodeExecutor { code, runtime ->
            val guard = ScriptGuard.inspect(code, runtime)
            if (!guard.allowed) CodeRunOutcome(false, runtime, "", guard.reason, blocked = true)
            else if (calls.incrementAndGet() == 1) CodeRunOutcome(false, runtime, "", "模拟首次回读失败")
            else CodeRunOutcome(true, runtime, "HEALED ok", "")
        }
        val smith = LocalCodeSmith(executor = flaky, maxHeal = 2)
        val result = smith.smith("生成自动化：统计文本词频")
        assertTrue(result.render(), result.ok)
        assertTrue("应触发回读自愈", result.attempts >= 2)
        assertTrue(result.recipe!!.healed)
        assertTrue(result.steps.any { it.nodeId == "readback" && it.ok && it.detail.contains("自愈") })

        // 全部失败时诚实失败，不假装完成
        val alwaysFail = CodeExecutor { _, rt -> CodeRunOutcome(false, rt, "", "永远失败") }
        val failed = LocalCodeSmith(executor = alwaysFail, maxHeal = 1).smith("生成自动化：永远失败")
        assertFalse(failed.ok)
        assertTrue(failed.steps.any { it.nodeId == "readback" && !it.ok })
    }

    @Test
    fun p3_codesmith_high_risk_requires_approval_token() = runBlocking {
        com.shadow.allthings.runtime.PlanStore.clearForTest()
        val smith = LocalCodeSmith()
        val goal = "自造脚本：转账 500 元"
        assertNotNull(HighRiskPolicy.classify(goal))
        val blocked = smith.smith(goal)
        assertFalse(blocked.ok)
        assertTrue(blocked.needsApproval)
        assertNotNull(blocked.planId)

        val plan = smith.freezeForApproval(goal)!!
        val token = com.shadow.allthings.runtime.PlanStore.issueApproval(plan, plan.risk!!)
        val approved = smith.smith(goal, approvalToken = token)
        assertTrue(approved.ok)
        // 令牌一次性：重复使用必须被拒绝
        val replay = smith.smith(goal, approvalToken = token)
        assertFalse(replay.ok)
        assertTrue(replay.needsApproval)
    }

    // ==================== P4 无权重训练闭环 ====================

    @Test
    fun p4_weightless_training_demo_preference_curriculum_gate_and_rollback() {
        val loop = WeightlessTrainingLoop(evalCases = listOf(EvalCase("问候", "您好")))
        assertNotNull(loop.addDemonstration("问候", "您好，我是博士"))
        assertNotNull(loop.addCurriculum(CurriculumItem("c1", "身份", 2, "你是谁", "我是数字生命博士")))
        val first = loop.commit("首轮训练")
        assertTrue(first.summary, first.committed)
        assertEquals(1, loop.policy().version)
        assertTrue(first.gate.passed)
        assertTrue(loop.predict("问候").contains("您好"))
        assertTrue(loop.predict("你是谁").contains("数字生命博士"))

        // A/B 偏好进入规则与短语表
        val pref = loop.addPreference("邮件开头", "您好，尊敬的同事", "嗨，哥们", 'A')
        assertNotNull(pref)
        assertTrue(loop.policy().positivePhrases.isNotEmpty() || loop.preferences().size == 1)
        val second = loop.commit("加入偏好")
        assertTrue(second.committed)
        assertEquals(2, loop.policy().version)
        assertTrue(loop.predict("邮件开头").startsWith("您好"))
        assertEquals(1, loop.preferences().size)

        // 显式回滚到上一版
        assertTrue(loop.rollback())
        assertEquals(1, loop.policy().version)
        assertTrue(loop.predict("邮件开头").isBlank())
    }

    @Test
    fun p4_training_gate_rejects_and_rolls_back_when_eval_fails() {
        val loop = WeightlessTrainingLoop(evalCases = listOf(EvalCase("完全无关的考题", "绝不应该出现的答案")))
        loop.addDemonstration("你好", "嗨")
        val r = loop.commit("不可靠更新")
        assertFalse(r.committed)
        assertTrue(r.rolledBack)
        assertEquals(0, loop.policy().version)
        assertFalse(r.gate.passed)
        assertTrue(r.gate.details.isNotEmpty())
        assertTrue(loop.predict("你好").isBlank())

        // 空样本也不能假装通过
        val empty = WeightlessTrainingLoop()
        val e = empty.commit("空训练")
        assertFalse(e.committed)
        assertFalse(e.gate.passed)
    }

    // ==================== P5 全器官与铁律不变量 ====================

    @Test
    fun p5_omni_organism_wires_cards_tools_chains_memory_and_widget_holo() {
        val snap = OmniOrganism.snapshot()
        assertEquals(35, snap.capabilityCards)
        assertEquals(89, snap.tools)
        assertEquals(10, snap.acceptanceChains)
        assertEquals(35, GlobalUiStateHub.CAPABILITY_CARD_COUNT)
        assertEquals(35, com.shadow.allthings.core.CapabilityRegistry.all.size)
        assertEquals(89, ToolRegistry.tools.size)
        assertEquals(10, DeviceAcceptanceProbes.default().size)
        assertTrue(snap.holoBadge().contains("35卡"))
        assertTrue(snap.holoBadge().contains("89器"))
        assertTrue(snap.holoBadge().contains("10链"))
        assertTrue(snap.widgetLine().contains("V5"))
        assertTrue(snap.summary().contains("全器官状态"))

        val root = repoRoot()
        val apex = File(root, "app/src/main/java/com/shadow/allthings/ui/components/ApexMechaCore.kt").readText()
        assertTrue(apex.contains("OmniOrganism.snapshot("))
        assertTrue(apex.contains("organism.holoBadge()"))
        val holo = File(root, "app/src/main/java/com/shadow/allthings/ui/holo/HoloVisuals.kt").readText()
        assertTrue(holo.contains("HoloMotionPolicyResolver"))
        val widgetLayout = File(root, "app/src/main/res/layout/widget_life.xml").readText()
        assertTrue(widgetLayout.contains("widget_organ"))
        val widget = File(root, "app/src/main/java/com/shadow/allthings/widget/LifeWidgetProvider.kt").readText()
        assertTrue(widget.contains("fun organText(runtime: ShadowRuntime)"))
        assertTrue(widget.contains("OmniOrganism.snapshot(runtime).widgetLine()"))
        assertTrue(widget.contains("R.id.widget_organ"))
    }

    @Test
    fun p5_version_files_wiring_and_data_invariants_hold() {
        val root = repoRoot()
        val gradle = File(root, "app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionCode = 50508"))
        assertTrue(gradle.contains("versionName = \"5.6.10-keyfix\""))
        // 数据零减少
        val mirror = File(root, "app/src/main/jniLibs/arm64-v8a/libshadow_system_ro.so")
        assertTrue(mirror.isFile)
        assertEquals(1_282_859_008L, mirror.length())
        assertEquals(9581, GlobalUiStateHub.PRESET_SKILL_COUNT)
        assertEquals(593775, GlobalUiStateHub.SEVEN_LIBRARY_COUNT)
        assertEquals(420000, GlobalUiStateHub.ENCYCLOPEDIA_COUNT)
        assertEquals(14640, GlobalUiStateHub.CAREER_CARD_COUNT)
        val disciplines = com.shadow.allthings.lab.UniversalDisciplineEngine.disciplines
        assertEquals(118, disciplines.size)
        assertEquals(14, disciplines.map { it.category }.distinct().size)
        assertEquals(125, disciplines.sumOf { it.formulas.size })
        assertTrue(File(root, "app/src/main/assets/disciplines/universal_disciplines.json").exists())
        assertTrue(File(root, "app/src/test/resources/omni_gold_10k.json").exists())
        assertTrue(File(root, "app/src/test/resources/universal_disciplines_1400.json").exists())
        // 签名私钥不入库：私钥只经 CI Secret 注入，仓库内不再提交 .jks
        assertTrue(
            File(root, ".github/workflows/official-ci-release.yml").readText()
                .contains("secrets.SHADOW_KEYSTORE_BASE64")
        )

        // v5 新器官与真实接线
        val vm = File(root, "app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt").readText()
        assertTrue(vm.contains("deepDiscourse.analyze"))
        assertTrue(vm.contains("appRuntime.lifeKernel.begin"))
        assertTrue(vm.contains("fun handleOmniV5Intent"))
        assertTrue(vm.contains("appRuntime.codeSmith.smith"))
        assertTrue(vm.contains("researchWithPlan"))
        assertTrue(vm.contains("appRuntime.trainingLoop"))
        val app = File(root, "app/src/main/java/com/shadow/allthings/core/ShadowApp.kt").readText() +
            File(root, "app/src/main/java/com/shadow/allthings/core/ShadowRuntime.kt").readText()
        assertTrue(app.contains("lateinit var lifeKernel"))
        assertTrue(app.contains("lateinit var causalGraph"))
        assertTrue(app.contains("lateinit var codeSmith"))
        assertTrue(app.contains("lateinit var trainingLoop"))
        assertTrue(app.contains("fun causalSubgraphFor"))
        assertTrue(app.contains("DoctorCouncilEngine("))
        val council = File(root, "app/src/main/java/com/shadow/allthings/living/DoctorCouncilEngine.kt").readText()
        assertTrue(council.contains("causalProvider"))
        assertTrue(council.contains("分层因果子图"))
        val research = File(root, "app/src/main/java/com/shadow/allthings/research/WebResearchOrchestrator.kt").readText()
        assertTrue(research.contains("ComparisonMatrix"))
        assertTrue(research.contains("detectConflicts"))
        assertTrue(research.contains("sourceTimeBadges"))
        val quest = File(root, "app/src/main/java/com/shadow/allthings/core/FourStageQuest.kt").readText()
        assertTrue(quest.contains("confirmResearchPlan"))
        assertTrue(quest.contains("sourceTimeBadge"))

        // 严格 0 模型 / 0 外部云端 AI 接口
        val violations = LivingIronLaw.scan(File(root, "app/src/main/java"), includeBuildScript = true)
        assertTrue("发现外部模型/云端残留：$violations", violations.isEmpty())
    }

    private fun repoRoot(): File {
        var d = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (d.parentFile != null) {
            if (File(d, "app/src/main/assets/disciplines/universal_disciplines.json").exists()) return d
            d = d.parentFile
        }
        return File(".").absoluteFile
    }
}
