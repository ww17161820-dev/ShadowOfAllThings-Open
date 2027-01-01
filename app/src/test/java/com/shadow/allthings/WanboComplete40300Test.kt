package com.shadow.allthings

import com.shadow.allthings.diagnostics.AcceptanceResult
import com.shadow.allthings.diagnostics.AcceptanceStatus
import com.shadow.allthings.diagnostics.DeviceAcceptanceCenter
import com.shadow.allthings.diagnostics.DeviceAcceptanceProbe
import com.shadow.allthings.diagnostics.DeviceAcceptanceProbes
import com.shadow.allthings.diagnostics.ProbeOutcome
import com.shadow.allthings.digital.DigitalPersona
import com.shadow.allthings.digital.RhythmPhase
import com.shadow.allthings.digital.RhythmReading
import com.shadow.allthings.lab.UniversalDisciplineEngine
import com.shadow.allthings.life.autobiography.AutobiographyEngine
import com.shadow.allthings.life.autobiography.AutobiographyStore
import com.shadow.allthings.life.autobiography.CausalRelation
import com.shadow.allthings.life.autobiography.ChapterKind
import com.shadow.allthings.life.autobiography.Episode
import com.shadow.allthings.life.autobiography.EpisodeOutcome
import com.shadow.allthings.life.autobiography.LinkStatus
import com.shadow.allthings.life.autobiography.SensitiveTextFilter
import com.shadow.allthings.living.DisciplineSeatCatalog
import com.shadow.allthings.living.DoctorCouncilEngine
import com.shadow.allthings.living.LifeEvent
import com.shadow.allthings.living.WorldOrgan
import com.shadow.allthings.living.argument.ArgumentEdgeType
import com.shadow.allthings.living.argument.ArgumentEngine
import com.shadow.allthings.living.argument.ArgumentEdge
import com.shadow.allthings.living.argument.ArgumentGraph
import com.shadow.allthings.living.argument.Claim
import com.shadow.allthings.living.argument.ClaimType
import com.shadow.allthings.living.argument.CounterexampleKind
import com.shadow.allthings.living.argument.RuleFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * v4.3.0-wanbo-complete 终极满血收官版验收：
 * P0 设备验收中心 10 链路、P1 全学科主科席位 + 可组合论证图/反例/审计、
 * P2 因果自传 + 因果边区分 + 晨昏反思 + 隐私过滤 + DigitalPersona 自我模型。
 */
class WanboComplete40300Test {

    // ==================== 全学科主科 14 门类 / 118 一级学科 ====================

    @Test
    fun all_14_categories_118_disciplines_activated_as_seat_cards() {
        DisciplineSeatCatalog.resetForTest()
        val cards = DisciplineSeatCatalog.all()
        assertEquals(118, cards.size)
        assertEquals(14, cards.map { it.category }.distinct().size)
        assertEquals(14, DisciplineSeatCatalog.categories().size)
        assertEquals(125, DisciplineSeatCatalog.formulaIndex().size)

        val expectedCategories = setOf(
            "哲学", "经济学", "法学", "教育学", "文学", "历史学", "理学",
            "工学", "农学", "医学", "管理学", "艺术学", "军事学", "交叉学科"
        )
        assertEquals(expectedCategories, cards.map { it.category }.toSet())
        for (cat in expectedCategories) {
            assertTrue("门类 $cat 无主科占席", DisciplineSeatCatalog.byCategory(cat).isNotEmpty())
        }
        for (card in cards) {
            assertTrue("${card.name} 缺核心公理", card.axioms.isNotEmpty())
            assertTrue("${card.name} 缺公式库索引", card.formulaRefs.isNotEmpty())
            assertTrue("${card.name} 缺知识库权重", card.kbWeight > 0f)
            assertTrue("${card.name} 缺职业执业边界", card.careerBoundary.isNotBlank())
            assertEquals(card, DisciplineSeatCatalog.find(card.name))
        }
        // 门类检索 & 搜索
        assertTrue(DisciplineSeatCatalog.byCategory("理学").any { it.name == "数学" })
        assertTrue(DisciplineSeatCatalog.search("医学").isNotEmpty())
    }

    @Test
    fun all_118_seats_can_be_manually_summoned_and_categories_resolved() {
        val engine = DoctorCouncilEngine()
        val all = DisciplineSeatCatalog.all()
        assertEquals(118, all.size)
        // 全量 118 主科逐一开会验证：每个点名主科必须真实入席
        for (card in all) {
            val briefing = engine.convene(
                query = "请对这个问题给出该主科的视角",
                deep = true,
                maxSeats = 3,
                namedSeats = listOf(card.name)
            )
            assertTrue(
                "手动点名 ${card.name} 未入会：${briefing.seatsLine()}",
                briefing.seats.any { it.discipline == card.name }
            )
            assertNotNull(briefing.argumentGraph)
            assertTrue(briefing.seats.size in 3..7)
        }
        // 14 门类按门类召集
        for (cat in DisciplineSeatCatalog.categories()) {
            val resolved = engine.resolveNamedSeatCards(listOf(cat))
            assertTrue("门类 $cat 点名解析为空", resolved.isNotEmpty())
            assertTrue(resolved.all { it.category == cat })
        }
        // 手动点名多个议员强制入会，不被 maxSeats 淘汰
        val named = all.take(8).map { it.name }
        val multi = engine.convene("多学科联合", maxSeats = 3, namedSeats = named)
        val seats = multi.seats.map { it.discipline }.toSet()
        named.forEach { name -> assertTrue("点名议员 $name 被淘汰", name in seats) }
        assertTrue(multi.seats.size >= 8)
    }

    // ==================== P1 论证图 / 反例 / 审计 ====================

    @Test
    fun argument_graph_builds_claims_evidence_counterexamples_and_all_edge_types() {
        val engine = DoctorCouncilEngine()
        val briefing = engine.convene(
            "为什么长期熬夜后工作效率下降，且不同学科对风险判断有冲突？请给出可证伪方案。",
            deep = true,
            maxSeats = 5
        )
        val graph = briefing.argumentGraph
        assertNotNull(graph)
        requireNotNull(graph)
        assertTrue(graph.claims.size >= 6)
        assertTrue(graph.edges.isNotEmpty())
        assertTrue(graph.evidenceCount() > 0)

        // 每条 claim 的字段完整
        for (c in graph.claims) {
            assertTrue(c.id.isNotBlank())
            assertTrue(c.statement.isNotBlank())
            assertTrue(c.warrant.isNotBlank())
            assertTrue(c.falsifier.isNotBlank())
        }
        // 四类反例全部生成
        val kinds = graph.counterexamples().map { it.kind }.toSet()
        assertTrue(CounterexampleKind.BOUNDARY in kinds)
        assertTrue(CounterexampleKind.CONDITION in kinds)
        assertTrue(CounterexampleKind.ALTERNATIVE in kinds)
        assertTrue(CounterexampleKind.MISSING_DATA in kinds)
        graph.counterexamples().forEach {
            assertTrue(it.condition.isNotBlank())
            assertTrue(it.invalidates.isNotBlank())
            assertTrue(it.cheapTest.isNotBlank())
        }
        // 五类边全部出现
        assertTrue(graph.edges.any { it.type == ArgumentEdgeType.SUPPORTS })
        assertTrue(graph.edges.any { it.type == ArgumentEdgeType.REBUTS })
        assertTrue(graph.edges.any { it.type == ArgumentEdgeType.CAUSAL })
        assertTrue(graph.edges.any { it.type == ArgumentEdgeType.PREMISE })
        assertTrue(graph.edges.any { it.type == ArgumentEdgeType.CROSS_EXAMINE })
        // 红队/伦理具备 rebuts 目标
        assertTrue(graph.claims.any { it.rebuts.isNotEmpty() })

        val argumentText = briefing.renderArgumentsText()
        assertTrue(argumentText.contains("论证链"))
        assertTrue(argumentText.contains("证据来源"))
        assertTrue(argumentText.contains("反例"))
        assertTrue(argumentText.contains("可证伪测试"))
        assertTrue(argumentText.contains("论证审计"))

        // 旧 renderText 与快思考通道不回归
        val old = briefing.renderText()
        assertTrue(old.contains("博士议会"))
        assertTrue(old.contains("元魂收敛方案"))
        val fast = engine.maybeConvene("你好，今天天气怎么样", deep = false)
        assertNull(fast)
    }

    @Test
    fun nine_rule_families_cover_all_14_categories() {
        val categories = listOf(
            "哲学", "经济学", "法学", "教育学", "文学", "历史学", "理学", "工学",
            "农学", "医学", "管理学", "艺术学", "军事学", "交叉学科"
        )
        val families = categories.map { ArgumentEngine.ruleFamilyFor(it) }
        assertTrue(families.none { it == RuleFamily.GENERAL })
        assertEquals(9, families.distinct().size)
        assertEquals(RuleFamily.FORMAL_EMPIRICAL, ArgumentEngine.ruleFamilyFor("理学"))
        assertEquals(RuleFamily.ENGINEERING, ArgumentEngine.ruleFamilyFor("工学"))
        assertEquals(RuleFamily.AGRI_LIFE, ArgumentEngine.ruleFamilyFor("农学"))
        assertEquals(RuleFamily.CLINICAL, ArgumentEngine.ruleFamilyFor("医学"))
        assertEquals(RuleFamily.LEGAL, ArgumentEngine.ruleFamilyFor("法学"))
        assertEquals(RuleFamily.MILITARY, ArgumentEngine.ruleFamilyFor("军事学"))
        assertEquals(RuleFamily.INTERDISCIPLINARY, ArgumentEngine.ruleFamilyFor("交叉学科"))
    }

    @Test
    fun audit_downgrades_unsupported_claim_and_detects_cycles_and_contradictions() {
        val noEvidence = Claim(
            id = "c1",
            seatId = "s1",
            seatName = "无证据席位",
            type = ClaimType.FACT,
            statement = "这是一个没有证据的断言",
            warrant = "无",
            confidence = 0.99f,
            unknown = listOf("不知道：缺少证据")
        )
        val downgraded = ArgumentEngine.audit(ArgumentGraph("测试", listOf(noEvidence), emptyList()))
        assertTrue(downgraded.report.downgradedClaimIds.contains("c1"))
        val audited = downgraded.graph.claim("c1")
        assertNotNull(audited)
        assertTrue(audited!!.downgradedToHypothesis)
        assertTrue(audited.confidence <= 0.32f)
        assertTrue(downgraded.report.issues.any { it.kind == "NO_EVIDENCE" })
        assertTrue(downgraded.report.unknownCount >= 1)

        // 循环论证 + 互相矛盾
        val a = noEvidence.copy(id = "a", statement = "A", premiseIds = listOf("b"), rebuts = listOf("b"))
        val b = noEvidence.copy(id = "b", statement = "B", premiseIds = listOf("a"), rebuts = listOf("a"))
        val cyclic = ArgumentEngine.audit(ArgumentGraph("循环", listOf(a, b), listOf(ArgumentEdge("a", "b", ArgumentEdgeType.REBUTS), ArgumentEdge("b", "a", ArgumentEdgeType.REBUTS))))
        assertTrue(cyclic.report.cycles.isNotEmpty())
        assertTrue(cyclic.report.contradictions.isNotEmpty())
        assertFalse(cyclic.report.ok)
    }

    // ==================== P0 设备验收中心 ====================

    @Test
    fun device_acceptance_runs_10_chains_with_audit_and_offline_report() {
        val probes = (1..10).map { i ->
            object : DeviceAcceptanceProbe {
                override val id: String = "T-${i.toString().padStart(2, '0')}"
                override val chain: String = "测试链路$i"
                override fun run(): ProbeOutcome = when (i) {
                    1 -> ProbeOutcome(AcceptanceStatus.PASS, "证据$i", "")
                    2 -> ProbeOutcome(AcceptanceStatus.FAIL, "失败证据$i", "修复建议$i")
                    3 -> ProbeOutcome(AcceptanceStatus.SKIP, "跳过证据$i", "无外设")
                    10 -> throw IllegalStateException("模拟探查异常")
                    else -> ProbeOutcome(AcceptanceStatus.PASS, "证据$i", "")
                }
            }
        }
        val audited = ArrayList<AcceptanceResult>()
        val center = DeviceAcceptanceCenter(probes = probes, auditSink = { audited.add(it) })
        val report = center.runAll()
        assertEquals(10, report.results.size)
        assertEquals(10, audited.size)
        assertEquals(7, report.passed)
        assertEquals(2, report.failed)
        assertEquals(1, report.skipped)
        assertTrue(report.results.all { it.requestId.startsWith("acc-") })
        assertTrue(report.results.all { it.elapsedMs >= 0 })
        assertTrue(report.results.any { it.status == AcceptanceStatus.FAIL && it.suggestion.isNotBlank() })
        assertTrue(report.results.any { it.status == AcceptanceStatus.SKIP })
        assertTrue(report.results.last().evidence.contains("验收探查异常"))
        assertEquals(report.generatedAt, center.lastReport()?.generatedAt)

        val text = report.renderText()
        listOf("万物之影", "设备自检/验收报告", "PASS", "FAIL", "SKIP", "纯本地离线").forEach {
            assertTrue("报告缺少 $it", text.contains(it))
        }
        val tmp = File.createTempFile("device_acceptance_", ".txt")
        try {
            val saved = center.exportReport(report, tmp)
            assertNotNull(saved)
            assertTrue(tmp.readText().contains("T-10"))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun default_device_probes_cover_10_required_chains() {
        val probes = DeviceAcceptanceProbes.default { null }
        assertEquals(10, probes.size)
        val chains = probes.joinToString(" | ") { it.chain }
        listOf("冷启动", "权限引导", "AxSnapshot", "FLAG_SECURE", "vivo", "USB", "BLE", "HID", "MQTT", "博士议会").forEach {
            assertTrue("缺少验收链路：$it", chains.contains(it))
        }
        // 无真机环境默认探查不会伪造全部 PASS
        val center = DeviceAcceptanceCenter(probes = probes, auditSink = {})
        val report = center.runAll()
        assertEquals(10, report.results.size)
        assertTrue(report.results.any { it.status != AcceptanceStatus.PASS })
        assertTrue(report.results.all { it.evidence.isNotBlank() })
    }

    // ==================== P2 因果自传 ====================

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(date.year, date.month, date.dayOfMonth, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun autobiography_builds_episodes_and_distinguishes_confirmed_vs_hypothesis_links() {
        val file = File.createTempFile("autobiography_", ".json")
        try {
            val store = AutobiographyStore(file)
            val engine = AutobiographyEngine(store, clock = { at(LocalDate.of(2026, 12, 20), 9) }, zone = zone)
            val day = LocalDate.of(2026, 12, 18)
            val events = listOf(
                LifeEvent(1, at(day, 9, 0), WorldOrgan.BODY, "body", "电量偏低，仅剩 12%，且未充电", source = "battery", verified = true, payload = mapOf("battery" to "12", "goalKey" to "report")),
                LifeEvent(2, at(day, 9, 20), WorldOrgan.HANDS, "task", "任务：整理季度报告失败，卡住了", source = "planner", verified = true, payload = mapOf("outcome" to "BLOCKED", "causeEventId" to "1", "causeRelation" to "BLOCKED", "goalKey" to "report", "hit" to "密码是abc123")),
                LifeEvent(3, at(day.plusDays(1), 10, 0), WorldOrgan.HANDS, "task", "继续任务：整理季度报告，仍未完成", source = "planner", verified = true, payload = mapOf("outcome" to "FAILED", "goalKey" to "report"))
            )
            val created = engine.bootstrapFromEvents(events)
            assertTrue(created >= 3)
            assertEquals(0, engine.bootstrapFromEvents(events)) // 幂等增量
            assertEquals(events.size.toLong(), store.snapshot().lastProcessedEventId)

            val episodes = engine.episodes()
            assertTrue(episodes.size >= 3)
            // 已确认因果边（causeEventId）与推测跨日延续边严格区分
            assertTrue(engine.links().any { it.status == LinkStatus.CONFIRMED && it.relation == CausalRelation.BLOCKED })
            assertTrue(engine.links().any { it.status == LinkStatus.HYPOTHESIS && it.relation == CausalRelation.CONTINUED })

            // 无证据的“确认链接”必须自动降级为推测
            val e1 = episodes.first { it.eventIds.contains(1L) }
            val e2 = episodes.first { it.eventIds.contains(2L) }
            val noEvidenceLink = engine.link(e1.id, e2.id, CausalRelation.CAUSED, LinkStatus.CONFIRMED, emptyList(), "无证据断言")
            assertNotNull(noEvidenceLink)
            assertEquals(LinkStatus.HYPOTHESIS, noEvidenceLink!!.status)
            assertTrue(noEvidenceLink.note.contains("自动降级"))
            // 用户确认后才升级为已确认
            engine.confirmLink(noEvidenceLink.id)
            assertEquals(LinkStatus.CONFIRMED, store.snapshot().causalLinks.first { it.id == noEvidenceLink.id }.status)

            // 重启恢复：从磁盘加载仍保留四表数据与因果边
            val reloaded = AutobiographyStore(file)
            assertTrue(reloaded.counts()["episodes"]!! >= 3)
            assertTrue(reloaded.counts()["causal_links"]!! >= 2)
            assertEquals(store.snapshot().lastProcessedEventId, reloaded.snapshot().lastProcessedEventId)

            // 证据不足的因果问答必须区分“已确认/推测”且不编造
            val answer = engine.ask("为什么前天任务卡住", now = at(LocalDate.of(2026, 12, 20), 9))
            assertTrue(answer.matchedEpisodes.isNotEmpty())
            assertTrue(answer.answer.contains("已确认因果链"))
            assertTrue(answer.answer.contains("整理季度报告") || answer.answer.contains("任务"))
            assertTrue(answer.uncertainty.isNotEmpty() || answer.causalChain.any { it.status == LinkStatus.HYPOTHESIS })

            // 问不到的时间不能编造
            val missing = engine.ask("为什么今天任务卡住", now = at(LocalDate.of(2026, 12, 20), 9))
            assertTrue(missing.matchedEpisodes.isEmpty())
            assertTrue(missing.answer.contains("不会编造"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun autobiography_reflects_morning_night_on_charging_and_filters_privacy() {
        val file = File.createTempFile("autobiography_reflect_", ".json")
        try {
            val store = AutobiographyStore(file)
            val today = LocalDate.of(2026, 12, 20)
            val now = at(today, 8)
            val engine = AutobiographyEngine(store, clock = { now }, zone = zone)
            val yesterday = today.minusDays(1)
            val events = listOf(
                LifeEvent(11, at(yesterday, 21, 0), WorldOrgan.HANDS, "task", "完成任务：设置密码是abc123，验证码 888999，支付 500 元", source = "planner", verified = true, payload = mapOf("outcome" to "COMPLETED", "goalKey" to "privacy")),
                LifeEvent(12, at(yesterday, 21, 20), WorldOrgan.HANDS, "task", "又一项任务：银行卡号 6222021234567890123 不要写进自传", source = "planner", verified = false, payload = mapOf("outcome" to "FAILED", "goalKey" to "privacy2"))
            )
            engine.bootstrapFromEvents(events, now = at(today, 0, 10))
            // 隐私过滤：敏感内容绝不进入 Episode / 章节 / 问答正文
            val allText = engine.store.snapshot().episodes.joinToString(" ") { it.title + " " + it.goal + " " + it.actions.joinToString(" ") + " " + it.context.values.joinToString(" ") }
            assertFalse("密码明文泄露", allText.contains("abc123"))
            assertFalse("验证码明文泄露", allText.contains("888999"))
            assertFalse("银行卡明文泄露", allText.contains("6222021234567890123"))
            assertTrue(allText.contains("[已脱敏]") || allText.contains("[已脱敏交易]") || allText.contains("[已脱敏号码]"))
            assertTrue(SensitiveTextFilter.redact("password=topsecret").contains("[已脱敏]"))

            // 非充电/未到反思时不生成章节
            val notDue = RhythmReading(
                phase = RhythmPhase.MORNING_REFLECTION, label = "晨间反思", voiceLine = "", fatigue = false,
                throttleLoad = false, reflectionDue = false, reflectionBrief = "", pulsePeriodMs = 5000, at = now
            )
            assertNull(engine.reflectFromRhythm(notDue, now))
            // 充电触发晨间反思 -> 回顾昨日
            val due = notDue.copy(reflectionDue = true, phase = RhythmPhase.MORNING_REFLECTION, label = RhythmPhase.MORNING_REFLECTION.label)
            val morning = engine.reflectFromRhythm(due, now)
            assertNotNull(morning)
            assertEquals(ChapterKind.MORNING, morning!!.kind)
            assertEquals(yesterday.toString(), morning.dateKey)
            assertTrue(morning.narrative.contains("晨间"))
            assertFalse(morning.narrative.contains("abc123"))
            assertFalse(morning.narrative.contains("888999"))
            // 幂等：同一天同一类型只保留一章
            engine.reflect(ChapterKind.MORNING, now)
            assertEquals(1, engine.store.snapshot().chapters.count { it.kind == ChapterKind.MORNING && it.dateKey == yesterday.toString() })

            // 夜间章节回顾当日
            val nightNow = at(today, 23)
            val night = engine.reflect(ChapterKind.NIGHT, nightNow)
            assertEquals(ChapterKind.NIGHT, night.kind)
            assertEquals(today.toString(), night.dateKey)
            assertTrue(engine.latestChapter() != null)
        } finally {
            file.delete()
        }
    }

    @Test
    fun autobiography_forget_correct_and_persona_self_model_are_persisted() {
        DigitalPersona.resetSelfModelForTest()
        val file = File.createTempFile("autobiography_persona_", ".json")
        try {
            val store = AutobiographyStore(file)
            val now = at(LocalDate.of(2026, 12, 20), 12)
            val engine = AutobiographyEngine(store, clock = { now }, zone = zone)
            val ep = engine.recordEpisode(
                Episode(
                    id = "ep-manual",
                    startAt = now,
                    endAt = now + 1000,
                    title = "用户任务：准备演示",
                    goal = "准备演示",
                    actions = listOf("准备演示"),
                    outcome = EpisodeOutcome.OPEN,
                    eventIds = listOf(100L)
                )
            )
            // 纠错
            val corrected = engine.correctEpisodeTitle(ep.id, "用户任务：准备发布演示")
            assertNotNull(corrected)
            assertEquals("用户任务：准备发布演示", corrected!!.title)
            assertTrue(DigitalPersona.selfModel().corrections.isNotEmpty())
            // 自我模型可编辑
            engine.editSelfModel(preferences = listOf("早晨先看计划"), patterns = listOf("拖延"), commitments = listOf("周五发布"))
            assertEquals(listOf("早晨先看计划"), engine.selfModel().preferences)
            assertTrue(DigitalPersona.describeSelfModel().contains("偏好"))
            // 遗忘：从自传可见/检索移除，但原始 Episode 仍在存储中（软标记，不删除审计）
            assertTrue(engine.forgetEpisode(ep.id))
            assertTrue(engine.episodes().none { it.id == ep.id })
            assertTrue(engine.episodes(includeForgotten = true).any { it.id == ep.id && it.forgotten })
            assertTrue(DigitalPersona.selfModel().forgotten.isNotEmpty())
            // 持久化
            val reloaded = AutobiographyStore(file)
            assertTrue(reloaded.snapshot().episodes.any { it.id == ep.id && it.forgotten })
            assertEquals(listOf("早晨先看计划"), reloaded.snapshot().persona.preferences)
        } finally {
            DigitalPersona.resetSelfModelForTest()
            file.delete()
        }
    }

    // ==================== 版本 / 数据零减少 ====================

    @Test
    fun version_and_data_invariants_for_430_complete() {
        val root = repoRoot()
        val gradle = File(root, "app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionCode = 50507"))
        assertTrue(gradle.contains("versionName = \"5.6.9-installfix\""))
        val disciplines = UniversalDisciplineEngine.disciplines
        assertEquals(118, disciplines.size)
        assertEquals(14, disciplines.map { it.category }.distinct().size)
        assertEquals(125, disciplines.sumOf { it.formulas.size })
        // 既有数据资产仍在（零减少）
        assertTrue(File(root, "app/src/main/assets/disciplines/universal_disciplines.json").exists())
        assertTrue(File(root, "app/src/test/resources/omni_gold_10k.json").exists())
        assertTrue(File(root, "app/src/test/resources/universal_disciplines_1400.json").exists())
        assertTrue(File(root, "app/src/main/java/com/shadow/allthings/living/argument/ArgumentEngine.kt").exists())
        assertTrue(File(root, "app/src/main/java/com/shadow/allthings/diagnostics/DeviceAcceptanceCenter.kt").exists())
        assertTrue(File(root, "app/src/main/java/com/shadow/allthings/life/autobiography/AutobiographyEngine.kt").exists())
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
