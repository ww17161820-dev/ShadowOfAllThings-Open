package com.shadow.allthings

import com.shadow.allthings.autonomy.AutonomousLoopEngine
import com.shadow.allthings.autonomy.AutonomyStateHolder
import com.shadow.allthings.autonomy.LoopCandidate
import com.shadow.allthings.autonomy.LoopTickStatus
import com.shadow.allthings.digital.AutonomyLevel
import com.shadow.allthings.digital.BodySnapshot
import com.shadow.allthings.digital.DigitalPersona
import com.shadow.allthings.digital.RhythmPhase
import com.shadow.allthings.digital.RhythmReading
import com.shadow.allthings.life.autobiography.AutobiographyEngine
import com.shadow.allthings.life.autobiography.AutobiographyStore
import com.shadow.allthings.life.autobiography.ChapterKind
import com.shadow.allthings.life.autobiography.Episode
import com.shadow.allthings.life.autobiography.EpisodeOutcome
import com.shadow.allthings.living.DoctorCouncilEngine
import com.shadow.allthings.living.argument.ArgumentEngine
import com.shadow.allthings.living.argument.ArgumentSchema
import com.shadow.allthings.ui.holo.HoloMotionPolicyResolver
import com.shadow.allthings.widget.LifeWidgetProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * v4.5.0-wanbo-apex 终极臻享收官版验收：
 *  - 性格倾向演化（沟通偏好 / 工作流习惯 / 长期承诺，可解释可遗忘）；
 *  - 受控长期自主循环（L3/L4、急停、低电/高温跳过、连续失败熔断）；
 *  - 开放式论证图式（类比迁移 / 帕累托权衡 / 反事实推演）；
 *  - 全息动效策略（息屏/后台/低电/高温降级）；
 *  - 桌面小组件与 30/70 首页、自适应机甲图标、版本与数据不变量。
 */
class WanboApex40500Test {

    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(d: LocalDate, h: Int): Long =
        LocalDateTime.of(d.year, d.monthValue, d.dayOfMonth, h, 0).atZone(zone).toInstant().toEpochMilli()

    // ==================== 性格倾向演化 ====================

    @Test
    fun personality_evolves_communication_habits_and_commitments_with_evidence() {
        DigitalPersona.resetSelfModelForTest()
        val file = File.createTempFile("apex_persona_", ".json")
        try {
            val store = AutobiographyStore(file)
            val day = LocalDate.of(2026, 12, 20)
            val now = at(day, 10)
            val engine = AutobiographyEngine(store, clock = { now }, zone = zone)
            val e1 = engine.recordEpisode(
                Episode(
                    id = "ep-apex-1", startAt = at(day.minusDays(1), 9), endAt = at(day.minusDays(1), 10),
                    title = "季度报告整理失败", goal = "整理季度报告", goalKey = "quarterly-report",
                    actions = listOf("整理季度报告失败"), outcome = EpisodeOutcome.FAILED, eventIds = listOf(1L)
                )
            )
            val e2 = engine.recordEpisode(
                Episode(
                    id = "ep-apex-2", startAt = now, endAt = now + 1000,
                    title = "季度报告完成", goal = "整理季度报告", goalKey = "quarterly-report",
                    actions = listOf("继续整理季度报告并完成"), outcome = EpisodeOutcome.COMPLETED, eventIds = listOf(2L)
                )
            )
            assertNotNull(e2)
            // 夜间章节沉淀“受阻/失败”模式
            engine.reflect(ChapterKind.NIGHT, now = at(day, 23))
            // 用户纠错 + 长期承诺
            engine.markCorrection("回复太长", "以后先给结论、表达简洁直接")
            engine.addCommitment("周五前发布 v4.5.0 版本", now = now)
            val model = engine.evolvePersonality(now)

            assertTrue("沟通偏好未从纠错演化", model.communicationTraits.any { it.statement.contains("先给结论") })
            assertTrue("工作流习惯未从重复目标演化", model.workflowHabits.any { it.statement.contains("整理季度报告") || it.statement.contains("重试") })
            assertTrue("长期承诺未沉淀", model.longTermCommitments.any { it.statement.contains("周五前发布") })
            // 每条倾向必须有证据/置信度/时间
            (model.communicationTraits + model.workflowHabits + model.longTermCommitments).forEach { t ->
                assertTrue(t.id.isNotBlank() && t.statement.isNotBlank())
                assertTrue(t.confidence in 0f..1f)
                assertTrue(t.updatedAt > 0L)
            }
            assertTrue(engine.personaSummary().contains("长期承诺"))

            // 议会收敛中自然体现连续人格
            val council = DoctorCouncilEngine().convene(
                "请评估这个发布计划的风险",
                deep = true,
                maxSeats = 4,
                persona = model
            )
            assertTrue("议会收敛未体现人格连续性", council.convergence.contains("人格连续性"))
            assertTrue(council.convergence.contains("长期承诺") || council.convergence.contains("沟通偏好") || council.convergence.contains("工作流习惯"))

            // 持久化 + 遗忘优先（遗忘后不得重新生成）
            val reloaded = AutobiographyStore(file)
            assertTrue(reloaded.snapshot().persona.communicationTraits.isNotEmpty())
            assertTrue(reloaded.snapshot().persona.longTermCommitments.isNotEmpty())
            engine.forgetSelfItem("周五前发布 v4.5.0 版本")
            val afterForget = engine.evolvePersonality(now + 1000)
            assertTrue(afterForget.longTermCommitments.none { it.statement.contains("周五前发布 v4.5.0 版本") })
            assertTrue(afterForget.forgotten.any { it.contains("周五前发布") })
            // 空数据不编造
            val emptyFile = File.createTempFile("apex_persona_empty_", ".json")
            try {
                val emptyEngine = AutobiographyEngine(AutobiographyStore(emptyFile), clock = { now }, zone = zone)
                val emptyModel = emptyEngine.evolvePersonality(now)
                assertTrue(emptyModel.communicationTraits.isEmpty())
                assertTrue(emptyModel.workflowHabits.isEmpty())
                assertTrue(emptyModel.longTermCommitments.isEmpty())
            } finally {
                emptyFile.delete()
            }
        } finally {
            DigitalPersona.resetSelfModelForTest()
            file.delete()
        }
    }

    // ==================== 受控长期自主循环 ====================

    @Test
    fun autonomous_loop_respects_level_kill_switch_body_and_circuit_breaker() = runBlocking {
        AutonomyStateHolder.resetForTest()
        try {
            val now = 1_800_000_000_000L
            var executions = 0
            val candidates = listOf(
                LoopCandidate(action = "review_open_commitments", domain = "self", risk = 0.05, whitelisted = true)
            )
            val engine = AutonomousLoopEngine(
                clock = { now },
                bodyProvider = { BodySnapshot(batteryPercent = 80, charging = false, thermalStatus = 0) },
                candidateProvider = { candidates },
                executor = { executions++; "✅ 回顾未闭环承诺 1 项" }
            )
            // 默认/低等级不执行
            assertEquals(LoopTickStatus.SKIPPED_DISABLED, engine.tick(now).status)
            AutonomyStateHolder.setLevel(AutonomyLevel.L2)
            assertFalse(AutonomyStateHolder.setLongTermEnabled(true))
            assertEquals(LoopTickStatus.SKIPPED_DISABLED, engine.tick(now).status)
            assertEquals(0, executions)

            // L3 + 显式开启 -> 执行低风险白名单动作
            AutonomyStateHolder.setLevel(AutonomyLevel.L3)
            assertTrue(AutonomyStateHolder.setLongTermEnabled(true))
            val ok = engine.tick(now)
            assertEquals(LoopTickStatus.EXECUTED, ok.status)
            assertEquals(1, executions)
            assertTrue(ok.executed.first().contains("review_open_commitments"))

            // 一键急停：立即阻断
            AutonomyStateHolder.toggleKillSwitch()
            val paused = engine.tick(now)
            assertEquals(LoopTickStatus.SKIPPED_KILL_SWITCH, paused.status)
            assertTrue(paused.paused)
            assertEquals(1, executions)
            AutonomyStateHolder.toggleKillSwitch()

            // 低电量 / 高温跳过
            val lowBattery = AutonomousLoopEngine(
                clock = { now },
                bodyProvider = { BodySnapshot(batteryPercent = 10, charging = false, thermalStatus = 0) },
                candidateProvider = { candidates },
                executor = { executions++; "✅ 不应执行" }
            )
            assertEquals(LoopTickStatus.SKIPPED_BODY, lowBattery.tick(now).status)
            assertEquals(1, executions)
            val hot = AutonomousLoopEngine(
                clock = { now },
                bodyProvider = { BodySnapshot(batteryPercent = 80, charging = true, thermalStatus = 5) },
                candidateProvider = { candidates },
                executor = { executions++; "✅ 不应执行" }
            )
            assertEquals(LoopTickStatus.SKIPPED_BODY, hot.tick(now).status)
            assertEquals(1, executions)

            // 高风险动作仍需人工确认，不自动执行
            val risky = AutonomousLoopEngine(
                clock = { now },
                bodyProvider = { BodySnapshot(batteryPercent = 80) },
                candidateProvider = {
                    listOf(LoopCandidate(action = "wire_transfer_money", domain = "finance", risk = 0.95, reversible = false, whitelisted = false))
                },
                executor = { executions++; "✅ 不应执行" }
            )
            val riskyResult = risky.tick(now)
            assertEquals(LoopTickStatus.IDLE, riskyResult.status)
            assertTrue(riskyResult.skipped.isNotEmpty())
            assertEquals(1, executions)

            // 连续失败 3 次 -> 自动熔断；熔断后不再执行
            AutonomyStateHolder.resetForTest()
            AutonomyStateHolder.setLevel(AutonomyLevel.L4)
            AutonomyStateHolder.setLongTermEnabled(true)
            var failExecutions = 0
            val failing = AutonomousLoopEngine(
                clock = { now },
                bodyProvider = { BodySnapshot(batteryPercent = 80) },
                candidateProvider = { candidates },
                executor = { failExecutions++; "❌ 模拟执行失败" }
            )
            val r1 = failing.tick(now)
            assertEquals(LoopTickStatus.EXECUTED, r1.status)
            val r2 = failing.tick(now)
            assertEquals(LoopTickStatus.EXECUTED, r2.status)
            val r3 = failing.tick(now)
            assertEquals(LoopTickStatus.FUSED, r3.status)
            assertTrue(r3.circuitOpen)
            assertEquals(3, failExecutions)
            val r4 = failing.tick(now)
            assertEquals(LoopTickStatus.FUSED, r4.status)
            assertEquals(3, failExecutions)
            // 显式复位后恢复
            failing.resetFuse()
            AutonomyStateHolder.setLongTermEnabled(true)
            val r5 = failing.tick(now)
            assertEquals(LoopTickStatus.EXECUTED, r5.status)
            assertEquals(4, failExecutions)
        } finally {
            AutonomyStateHolder.resetForTest()
            DigitalPersona.resetSelfModelForTest()
        }
    }

    // ==================== 开放式论证图式 ====================

    @Test
    fun open_argument_schemas_analogy_pareto_counterfactual_are_generated() {
        val query = "请用类比说明这个问题，同时权衡成本与效率，并假设如果条件改变会发生什么？"
        val detected = ArgumentEngine.detectSchemas(query)
        assertTrue(detected.contains(ArgumentSchema.ANALOGY_TRANSFER))
        assertTrue(detected.contains(ArgumentSchema.PARETO_TRADEOFF))
        assertTrue(detected.contains(ArgumentSchema.COUNTERFACTUAL))

        val briefing = DoctorCouncilEngine().convene(query, deep = true, maxSeats = 5)
        val graph = briefing.argumentGraph
        assertNotNull(graph)
        requireNotNull(graph)
        assertTrue(graph.schemas().containsAll(listOf(
            ArgumentSchema.ANALOGY_TRANSFER,
            ArgumentSchema.PARETO_TRADEOFF,
            ArgumentSchema.COUNTERFACTUAL
        )))
        listOf(
            ArgumentSchema.ANALOGY_TRANSFER,
            ArgumentSchema.PARETO_TRADEOFF,
            ArgumentSchema.COUNTERFACTUAL
        ).forEach { schema ->
            val claims = graph.claimsOfSchema(schema)
            assertTrue("缺少 ${schema.label} claim", claims.isNotEmpty())
            claims.forEach { c ->
                assertTrue(c.warrant.isNotBlank())
                assertTrue(c.falsifier.isNotBlank())
                assertTrue(c.assumptions.isNotEmpty())
                assertTrue(c.unknown.isNotEmpty())
                assertTrue(c.counterexamples.isNotEmpty())
                assertTrue(c.evidence.isNotEmpty())
            }
        }
        val text = briefing.renderArgumentsText()
        assertTrue(text.contains("类比迁移"))
        assertTrue(text.contains("多目标帕累托权衡"))
        assertTrue(text.contains("反事实推演"))
        // 无图式触发时保持原有结构
        val plain = DoctorCouncilEngine().convene("请评估这个方案的主要风险", deep = true, maxSeats = 4)
        assertNotNull(plain.argumentGraph)
        assertTrue(plain.argumentGraph!!.schemas().isEmpty())
    }

    // ==================== 全息动效策略 / 视觉与小组件 ====================

    @Test
    fun holo_motion_policy_pauses_on_screen_off_background_low_battery_and_thermal() {
        val normal = HoloMotionPolicyResolver.resolve(true, true, 80, false, 0)
        assertTrue(normal.animate && normal.particleCount == 36 && normal.pulse)

        val screenOff = HoloMotionPolicyResolver.resolve(true, false, 80, false, 0)
        assertFalse(screenOff.animate)
        assertEquals(0, screenOff.particleCount)

        val background = HoloMotionPolicyResolver.resolve(false, true, 80, false, 0)
        assertFalse(background.animate)
        assertEquals(0, background.particleCount)

        val lowBattery = HoloMotionPolicyResolver.resolve(true, true, 12, false, 0)
        assertFalse(lowBattery.animate)
        assertFalse(lowBattery.pulse)

        val chargingLow = HoloMotionPolicyResolver.resolve(true, true, 12, true, 0)
        assertTrue(chargingLow.animate)

        val thermal = HoloMotionPolicyResolver.resolve(true, true, 80, true, 5)
        assertFalse(thermal.animate)
        assertFalse(thermal.pulse)
    }

    @Test
    fun widget_phase_and_voice_rendering_helpers_work_for_all_phases() {
        RhythmPhase.values().forEach { phase ->
            assertTrue(LifeWidgetProvider.phaseLabel(phase).isNotBlank())
        }
        val reading = RhythmReading(
            phase = RhythmPhase.MORNING_REFLECTION,
            label = "晨间反思",
            voiceLine = "充电中，正在回顾昨天",
            fatigue = false,
            throttleLoad = false,
            reflectionDue = true,
            reflectionBrief = "",
            pulsePeriodMs = 5000,
            at = 1L
        )
        val state = com.shadow.allthings.core.GlobalUiStateHub.State(
            phase = com.shadow.allthings.core.GlobalUiStateHub.Phase.READY,
            body = BodySnapshot(batteryPercent = 80, charging = true),
            rhythm = reading
        )
        assertEquals("晨间反思", LifeWidgetProvider.phaseText(state))
        assertEquals("充电中，正在回顾昨天", LifeWidgetProvider.voiceText(state))
        val noRhythm = state.copy(rhythm = null)
        assertEquals("生命待机", LifeWidgetProvider.phaseText(noRhythm))
        assertTrue(LifeWidgetProvider.voiceText(noRhythm).contains("点一下开会"))
    }

    @Test
    fun apex_visual_layout_widget_and_icon_assets_are_present() {
        val root = repoRoot()
        // 批次 F4：SubjectScreen 已迁入 :feature:subject，app 组件由 SubjectRoute 注入，断言读两文件拼接
        val subject = File(root, "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText() +
            File(root, "app/src/main/java/com/shadow/allthings/ui/SubjectRoute.kt").readText()
        // 5.6.11：顶部 30% 只归外壳图纸与本体回合状态条，意识页一级只做对话，旧 3D 机甲头已移除
        assertTrue(subject.contains("var entryDrawer by remember"))
        assertFalse(subject.contains("weight(if (imeVisible) 0.12f else 0.30f)"))
        assertFalse(subject.contains("weight(0.70f)"))
        val frame = File(root, "app/src/main/java/com/shadow/allthings/ui/components/MinimalPageFrame.kt").readText()
        assertTrue(frame.contains("val bannerHeight = maxHeight * 0.3f"))
        assertTrue(frame.contains("R.drawable.shadow_consciousness"))
        assertTrue(frame.contains("vm.onConsciousnessTap()"))
        assertFalse(subject.contains("ApexHomeHeader"))
        assertTrue(subject.contains("ApexQuickPills"))
        assertTrue(subject.contains("CouncilRoundtableContent"))
        assertTrue(subject.contains("118 主科") || File(root, "app/src/main/java/com/shadow/allthings/ui/components/ApexMechaCore.kt").readText().contains("118 主科"))
        val rootScreen = File(root, "app/src/main/java/com/shadow/allthings/ui/RootScreen.kt").readText()
        assertTrue(rootScreen.contains("MinimalAppHost"))
        assertTrue(rootScreen.contains("bottomBar = { ShadowBottomBar(vm) }"))
        val holo = File(root, "app/src/main/java/com/shadow/allthings/ui/holo/HoloVisuals.kt").readText()
        assertTrue(holo.contains("MinimalBackground"))
        assertTrue(holo.contains("MinimalMotionPolicyResolver"))
        // 批次 F2：Theme 已下沉到 core:designsystem，按多模块路径定位
        val theme = listOf("app", "core/designsystem")
            .map { File(root, "$it/src/main/java/com/shadow/allthings/ui/theme/Theme.kt") }
            .first { it.isFile }.readText()
        assertTrue(theme.contains("ShadowVoid"))
        assertTrue(theme.contains("darkColorScheme"))
        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("LifeWidgetProvider"))
        assertTrue(manifest.contains("android.appwidget.action.APPWIDGET_UPDATE"))
        assertTrue(manifest.contains("@mipmap/ic_launcher_round"))
        assertTrue(File(root, "app/src/main/res/xml/life_widget_info.xml").exists())
        assertTrue(File(root, "app/src/main/res/layout/widget_life.xml").exists())
        assertTrue(File(root, "app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml").exists())
        val widgetLayout = File(root, "app/src/main/res/layout/widget_life.xml").readText()
        assertTrue(widgetLayout.contains("widget_phase_dot"))
        assertTrue(widgetLayout.contains("widget_voice"))
        val foreground = File(root, "app/src/main/res/drawable/ic_launcher_foreground.xml").readText()
        assertTrue(foreground.contains("#00F0FF"))
        // 极简图标（v5.2.5）：去掉机甲/人物/光晕图案，前景只保留单环，背景纯色
        assertTrue(!foreground.contains("肩甲") && !foreground.contains("胸甲") && !foreground.contains("头盔"))
        assertTrue(File(root, "app/src/main/res/drawable/ic_launcher_background.xml").readText().contains("#05070B"))
    }

    @Test
    fun version_and_data_invariants_for_450_apex() {
        val root = repoRoot()
        val gradle = File(root, "app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionCode = 50508"))
        assertTrue(gradle.contains("versionName = \"5.6.10-keyfix\""))
        val disciplines = com.shadow.allthings.lab.UniversalDisciplineEngine.disciplines
        assertEquals(118, disciplines.size)
        assertEquals(14, disciplines.map { it.category }.distinct().size)
        assertEquals(125, disciplines.sumOf { it.formulas.size })
        assertTrue(File(root, "app/src/main/assets/disciplines/universal_disciplines.json").exists())
        assertTrue(File(root, "app/src/test/resources/omni_gold_10k.json").exists())
        assertTrue(File(root, "app/src/test/resources/universal_disciplines_1400.json").exists())
        assertTrue(File(root, "app/src/main/java/com/shadow/allthings/life/autobiography/PersonalityEvolver.kt").exists())
        assertTrue(File(root, "app/src/main/java/com/shadow/allthings/autonomy/AutonomousLoopEngine.kt").exists())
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
