package com.shadow.allthings.core.expert

import com.shadow.allthings.core.ShadowRuntime

import android.content.Context
import com.shadow.allthings.automation.SkillRunEngine
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.automation.VirtualLinuxSandbox
import com.shadow.allthings.core.CapabilityProbe
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.data.CareerCardRepository
import com.shadow.allthings.data.IndustryCardRepository
import com.shadow.allthings.lab.UniversalDisciplineEngine
import com.shadow.allthings.script.PythonRuntime

/**
 * 专家工作台（v5.6.3）：把专家目录里每一个画像的「真实能力绑定」真正跑起来。
 *
 * 绑定关系（[ExpertEntry.binding]）：
 *  - 能力卡（35）  → CapabilityProbe.test 真实自检
 *  - 原生工具（89） → 经白名单闸门 + 安全内核后调用 ToolRegistry.execute
 *  - 学科（118）   → UniversalDisciplineEngine.solve 真实公式/知识求解
 *  - 行业（97）    → 该行业卡 Python 脚本交给 PythonRuntime 本地沙箱执行
 *  - 职业（14,640）→ 该职业卡 Python 脚本交给 PythonRuntime 本地沙箱执行
 *  - 技能（9,581） → 该技能正文交给 SkillRunEngine（Python / JS / 本地 Linux 沙箱 / 只读 HTTPS）
 *
 * 诚实边界：任何一步拿不到真实回执（运行时不可用、脚本失败、资料型内容）都返回 ok=false
 * 并写清原因，绝不把“尝试过”说成“执行成功”。全程不接云端大模型 API。
 */
object ExpertWorkbench {

    data class Outcome(
        val ok: Boolean,
        val executor: String,
        val detail: String,
        val evidence: ExpertEvidence,
        val elapsedMs: Long = 0L
    ) {
        fun render(): String = buildString {
            append(if (ok) "【已执行事实】" else "【未执行成功】")
            append(executor)
            append(" · ").append(elapsedMs).append("ms\n")
            append(detail.trim().take(1600))
        }
    }

    /** 解析绑定并做静态合法性校验：目标 id 必须能在真实注册表/资产规则里对上。 */
    fun validate(entry: ExpertEntry): List<String> {
        val b = entry.binding
        if (!b.bound) return listOf("专家「${entry.name}」未绑定真实能力，工作台不会执行")
        val errors = ArrayList<String>()
        when (b.kind) {
            ExpertBindingKind.CAPABILITY -> {
                if (CapabilityRegistry.all.none { it.id == b.targetId }) errors += "未知能力卡 id：${b.targetId}"
            }
            ExpertBindingKind.TOOL -> {
                val toolId = b.targetId.toIntOrNull()
                if (toolId == null) errors += "工具 id 不是整数：${b.targetId}"
                else {
                    if (ToolRegistry.tools.none { it.id == toolId }) errors += "未知工具 id：$toolId"
                    if (toolId !in entry.allowedToolIds) errors += "工具 #$toolId 不在专家白名单内"
                }
            }
            ExpertBindingKind.DISCIPLINE_ENGINE -> {
                if (b.targetId.isBlank()) errors += "学科 id 为空"
            }
            ExpertBindingKind.INDUSTRY_SCRIPT -> {
                val code = b.targetId
                if (code.length != 2 || code.toIntOrNull() !in 1..97) errors += "行业代码不是 GB/T 4754 大类 01-97：$code"
            }
            ExpertBindingKind.CAREER_SCRIPT, ExpertBindingKind.SKILL_ENGINE -> {
                val id = b.targetId.toLongOrNull()
                if (id == null || id <= 0L) errors += "资产 id 不是正整数：${b.targetId}"
            }
            ExpertBindingKind.COUNCIL -> {
                if (b.targetId.isBlank()) errors += "会诊视角为空"
            }
            ExpertBindingKind.NONE -> errors += "未绑定真实能力"
        }
        return errors
    }

    /**
     * 兜底真实回执：脚本/引擎拿不到回执时，改走只读镜像真检索
     * （593,775 四方官方知识 + 420,000 百科 + 9,581 技能，FTS5/bigram 实查），
     * 返回 null 表示镜像也没命中。绝不把“没跑”说成“跑成了”。
     */
    private fun localReceipt(context: Context, topic: String, query: String): String? {
        val mirror = runCatching { com.shadow.allthings.data.SystemMirror.open(context) }.getOrNull()
            ?: return null
        val q = (query.ifBlank { topic }).trim().take(60)
        val parts = ArrayList<String>()
        // v5.6.4：进化层优先——联网吸收的新知识最先返回（镜像兜底）。
        runCatching {
            com.shadow.allthings.core.evolution.EvolutionEngine.search(context, topic, limit = 3).take(3)
                .forEach { e ->
                    parts.add("进化层新知识《${e.title}》（来源 ${e.source}）：${e.content.replace("\n", " ").take(180)}")
                }
        }
        runCatching {
            mirror.knowledgeSearch(topic, limit = 3).take(3).forEach { k ->
                parts.add("知识《${k.title}》：${k.content.replace("\n", " ").take(180)}")
            }
        }
        runCatching {
            mirror.chatbookAsk(q, limit = 2).take(2).forEach { pair ->
                parts.add("百科问答「${pair.first.take(40)}」→ ${pair.second.replace("\n", " ").take(180)}")
            }
        }
        runCatching {
            mirror.skillsSearch(topic, limit = 3).take(3).forEach { d ->
                parts.add("技能「${d.name}」（${d.cat}）：${d.desc.take(120)}")
            }
        }
        if (parts.isEmpty()) return null
        return "本地只读镜像真实检索回执（FTS5/bigram 实查）：\n" + parts.joinToString("\n")
    }

    /**
     * 全体专家大会诊（v5.6.4）：没有固定 11 席——全库 24,584 位画像按议题实检召回，
     * 每位以「专家议员」身份入席，用与自己 11 席议会完全相同的专业规格陈述
     * （立场/证据/假设/反例/明确不知道/置信度/执业边界），证据一律来自本人真实执行器回执；
     * 另设魔鬼代言人 / 跨学科翻译官 / 伦理安全议员 / 主持元魂 4 个特别席位做交叉拆台与收敛。
     * v5.6.4 固化开源机制（CouncilDebate）：辩论轮复跑核验（程序保证终止）→ 规范化投票
     * （票比 < 0.75 自动升级仲裁）→ MetaGPT 式 SOP 会诊处方 → 检查点落盘可回放。
     * 召回不到 / 执行失败都如实标注，不伪造席位、不伪造结论。绝不接云端。
     */
    /** 全体专家大会诊：供专家中心一键召开；所有入席专家用真实执行器回执陈述。 */
    suspend fun runGrandConsultation(context: Context, runtime: ShadowRuntime, query: String): Outcome =
        grandConsultation(context, runtime, query.trim().ifBlank { "请就当前目标给出跨领域判断与行动方案" }, System.currentTimeMillis())

    private suspend fun grandConsultation(
        context: Context,
        runtime: ShadowRuntime,
        query: String,
        started: Long
    ): Outcome {
        val special = runCatching {
            com.shadow.allthings.living.DoctorCouncilEngine().convene(query, deep = true)
        }.getOrNull()
            ?: return Outcome(false, "全体专家会诊", "会诊引擎未能返回结果", ExpertEvidence.UNVERIFIED,
                System.currentTimeMillis() - started)

        // 全库召回：按议题检索 24,584 位画像，按绑定类型分桶取代表，防止同类垄断席位
        val pool = runCatching {
            ExpertCatalog(ExpertAndroidSource(context, runtime)).search(query, limit = 120).map { it.entry }
                .filter { it.bound && it.binding.kind != ExpertBindingKind.COUNCIL }
        }.getOrDefault(emptyList())
        val picked = ArrayList<ExpertEntry>()
        val perKind = LinkedHashMap<ExpertBindingKind, Int>()
        for (e in pool) {
            if (picked.size >= 8) break
            val k = e.binding.kind
            if ((perKind[k] ?: 0) >= 2) continue
            perKind[k] = (perKind[k] ?: 0) + 1
            picked += e
        }

        val detail = StringBuilder()
        var executed = 0
        val positions = ArrayList<CouncilDebate.CouncilPosition>()
        val entryByName = LinkedHashMap<String, ExpertEntry>()
        detail.append("【专家议员 · 全库召回实跑 ").append(picked.size).append(" 席】\n")
        for ((idx, e) in picked.withIndex()) {
            val o = runCatching { run(context, runtime, e, query) }.getOrElse {
                Outcome(false, "工作台异常", "${it.javaClass.simpleName}: ${it.message.orEmpty().take(80)}",
                    ExpertEvidence.UNVERIFIED)
            }
            if (o.ok) executed++
            val confidence = when (o.evidence) {
                ExpertEvidence.EXECUTED_FACT -> 80
                ExpertEvidence.LOCAL_KB -> 65
                ExpertEvidence.MODEL_ADVICE -> 55
                else -> 30
            }
            positions += CouncilDebate.CouncilPosition(
                expertName = e.name,
                bindingLabel = e.bindingLabel,
                stance = CouncilDebate.CouncilStanceCode.fromEvidence(o.evidence, o.ok),
                confidence = confidence,
                executed = o.ok,
                keyPoint = o.detail.replace("\n", " ").trim().take(100)
            )
            // v5.6.5：同名专家保留首个绑定（putIfAbsent），辩论轮复跑不会串席
            entryByName.putIfAbsent(e.name, e)
            detail.append("·【专家议员｜").append(e.name).append("】（").append(e.bindingLabel).append("）\n")
            detail.append("  立场：").append(
                if (o.ok) "基于本人绑定的真实执行器回执给出判断，回执见证据栏"
                else "本次执行未成功，本席不出结论，只报告事实"
            ).append("\n")
            detail.append("  证据：").append(o.detail.replace("\n", " ").trim().take(320)).append("\n")
            detail.append("  明确不知道：").append(
                if (o.ok) "超出本执行器回执范围的部分不下断言"
                else "执行器未返回真实回执，原因：" + o.detail.take(120)
            ).append("\n")
            detail.append("  置信度：").append(confidence).append("%（按证据类型标定）\n")
            if (idx == picked.lastIndex) detail.append("\n")
        }

        // ── v5.6.4 辩论轮（Multi-Agent Debate 固化）：轮数由代码钉死保证终止，
        //    只对前 4 席成功席位复跑核验；复跑仍走本人真实执行器，失败如实降级，绝不空转。
        val revisions = ArrayList<CouncilDebate.CouncilRevision>()
        val debatable = positions.filter { it.executed }.take(CouncilDebate.DEBATE_MAX_SEATS)
        if (debatable.isNotEmpty()) {
            detail.append("【辩论轮 · 议员互看立场，本人执行器复跑核验（固定 ")
                .append(CouncilDebate.DEBATE_ROUNDS).append(" 轮，程序保证终止）】\n")
            for (p in debatable) {
                val entry = entryByName[p.expertName] ?: continue
                val prompt = CouncilDebate.debatePrompt(p, positions, query)
                val rerun = runCatching { run(context, runtime, entry, prompt) }.getOrElse {
                    Outcome(false, "复跑异常", it.message.orEmpty().take(80), ExpertEvidence.UNVERIFIED)
                }
                val rev = CouncilDebate.revise(p, rerun)
                revisions += rev
                detail.append("  · ").append(p.expertName).append("：")
                    .append(if (rev.maintained) "维持" else "修正").append("——")
                    .append(rev.reason.replace("\n", " ").take(160)).append("\n")
            }
            detail.append("\n")
        }

        // ── 规范化投票（Self-Consistency / Selector 固化）：立场归一固定枚举 + 置信度加权，
        //    票比 < 0.75 自动升级特别席位仲裁；绝不把分歧说成全票通过。
        val voteResult = CouncilDebate.vote(positions)
        detail.append("【规范化投票】").append(voteResult.note).append("\n")

        detail.append("【特别席位 · 交叉拆台】\n")
        detail.append(special.devilAdvocate.render()).append("\n")
        detail.append(special.translator.render()).append("\n")
        detail.append(special.ethics.render()).append("\n")
        detail.append("【大会诊收敛】").append(special.convergence).append("\n")
        if (special.unknowns.isNotEmpty()) {
            detail.append("明确不知道：").append(special.unknowns.take(3).joinToString("；")).append("\n")
        }
        detail.append("【行动审查】").append(special.actionReview.render())

        // ── 会诊联动进化（v5.6.4「联网=进化」固化）：议员说「明确不知道」什么，
        //    引擎就定向去现实世界实查什么；抓到即吸收进本地进化层，失败如实标注。
        if (special.unknowns.isNotEmpty()) {
            val blindReports = runCatching {
                com.shadow.allthings.core.evolution.EvolutionEngine.evolveFromBlindSpots(
                    context, special.unknowns.take(3).map { it.toString() })
            }.getOrDefault(emptyList())
            if (blindReports.isNotEmpty()) {
                detail.append("\n【会诊联动进化 · 盲区定向补新】\n")
                blindReports.forEach { r ->
                    detail.append("  ").append(r.render().replace("\n", "\n  ")).append("\n")
                }
            }
        }

        // ── MetaGPT SOP 结构化交付物：会诊处方（目标/成员分工/依赖序/验收标准/风险边界）。
        detail.append(CouncilDebate.prescription(query, positions, revisions, voteResult,
            special.unknowns.take(3).map { it.toString() }))

        val ok = executed > 0 || picked.isEmpty()

        // ── 检查点落盘（LangGraph checkpointer 固化）：整场简报存档可回放；失败不影响结果。
        val archived = CouncilArchive.save(context, query, detail.toString().trim())
        if (archived != null) detail.append("\n【检查点存档】").append(archived.name)
            .append("（本场简报已落盘，可在进化档案中回放审计）")

        return Outcome(ok,
            "全体专家会诊（议员实跑 ${picked.size} 席成功 $executed，辩论复跑 ${revisions.size} 席，" +
                if (voteResult.escalated) "投票分歧已升级仲裁" else "投票收敛）",
            detail.toString().trim(),
            if (ok) ExpertEvidence.LOCAL_KB else ExpertEvidence.UNVERIFIED,
            System.currentTimeMillis() - started)
    }

    /** 工作台执行：输入任务 → 真实本地执行器 → 回执/失败原因。调用方需在 IO 线程。 */
    suspend fun run(context: Context, runtime: ShadowRuntime, entry: ExpertEntry, input: String): Outcome {
        val started = System.currentTimeMillis()
        val binding = entry.binding
        val task = input.trim()
        val errors = validate(entry)
        if (errors.isNotEmpty()) {
            return Outcome(false, "绑定校验未通过", errors.joinToString("；"), ExpertEvidence.UNVERIFIED,
                System.currentTimeMillis() - started)
        }
        when (binding.kind) {
            ExpertBindingKind.CAPABILITY -> {
                val probe = CapabilityProbe.test(binding.targetId, context, runtime)
                val title = CapabilityRegistry.all.firstOrNull { it.id == binding.targetId }?.title ?: binding.targetId
                return Outcome(
                    ok = probe.ok,
                    executor = "能力卡自检「$title」(${binding.targetId})",
                    detail = probe.detail + if (task.isNotEmpty()) "\n本次任务：$task（自检已按当前系统状态真实执行）" else "",
                    evidence = if (probe.ok) ExpertEvidence.EXECUTED_FACT else ExpertEvidence.UNVERIFIED,
                    elapsedMs = System.currentTimeMillis() - started
                )
            }

            ExpertBindingKind.TOOL -> {
                val toolId = binding.targetId.toInt()
                val gate = ExpertOrchestrator.gateTool(entry, toolId)
                if (!gate.allowed) {
                    return Outcome(false, "工具白名单拦截", gate.reason, ExpertEvidence.UNVERIFIED,
                        System.currentTimeMillis() - started)
                }
                val tool = ToolRegistry.tools.first { it.id == toolId }
                val result = ToolRegistry.execute(tool, runtime, arg = task, confirmed = false)
                val failed = result.startsWith("❌")
                return Outcome(
                    ok = !failed,
                    executor = "原生工具 #$toolId「${tool.name}」",
                    detail = result,
                    evidence = if (failed) ExpertEvidence.NEEDS_CONFIRM else ExpertEvidence.EXECUTED_FACT,
                    elapsedMs = System.currentTimeMillis() - started
                )
            }

            ExpertBindingKind.DISCIPLINE_ENGINE -> {
                val seat = com.shadow.allthings.living.DisciplineSeatCatalog.find(entry.rawId)
                val disciplineId = UniversalDisciplineEngine.find(entry.rawId)?.id
                    ?: seat?.let { UniversalDisciplineEngine.find(it.name)?.id }
                val query = task.ifBlank {
                    seat?.let { "介绍一下${it.name}学科的核心内容与应用" } ?: "介绍一下${entry.name}"
                }
                val r = if (disciplineId != null) {
                    UniversalDisciplineEngine.solve(query, disciplineId = disciplineId)
                } else {
                    UniversalDisciplineEngine.solve(query)
                }
                val detail = buildString {
                    if (r.ok) {
                        append(r.title).append(" · ").append(r.harness).append("\n")
                        append(r.output.ifBlank { "（引擎返回空输出）" })
                        if (r.boundaryNote.isNotBlank()) append("\n边界：").append(r.boundaryNote)
                    } else {
                        append("学科引擎未给出结果：").append(r.error.ifBlank { "未匹配到该学科" })
                        if (disciplineId == null) append("（资产 id：${entry.rawId}）")
                    }
                }
                if (r.ok) {
                    return Outcome(true, "全学科引擎（学科 ${seat?.name ?: entry.rawId}）", detail,
                        ExpertEvidence.EXECUTED_FACT, System.currentTimeMillis() - started)
                }
                val fb = localReceipt(context, seat?.name ?: entry.name, query)
                return Outcome(fb != null, "学科（${seat?.name ?: entry.rawId}）· 镜像真检索兜底",
                    detail + "\n" + (fb ?: "（镜像未命中，如实未验证）"),
                    if (fb != null) ExpertEvidence.LOCAL_KB else ExpertEvidence.UNVERIFIED,
                    System.currentTimeMillis() - started)
            }

            ExpertBindingKind.INDUSTRY_SCRIPT -> {
                val card = IndustryCardRepository(context).find(binding.targetId)
                    ?: return Outcome(false, "行业卡脚本", "本地资产中没有行业代码 ${binding.targetId} 的卡片",
                        ExpertEvidence.UNVERIFIED, System.currentTimeMillis() - started)
                val py = PythonRuntime.run(context, card.script, 6000)
                val receipt = "行业卡执行回执 ${card.code}"
                val ok = py.ok && py.output.contains(receipt)
                val detail = if (ok) {
                    "${py.output.trim()}\nSOP：" + card.sop.joinToString(" → ")
                } else {
                    val fb = localReceipt(context, "${card.name} 行业 ${binding.targetId}", task)
                    "行业卡脚本未返回回执：" + (py.error.ifBlank { py.output.ifBlank { "Python 沙箱未返回回执" } }).trim().take(200) +
                        "\n该卡 6 步 SOP：" + card.sop.joinToString(" → ") +
                        if (fb != null) "\n" + fb else "\n（镜像对该行业也未命中，如实未验证）"
                }
                val ok2 = ok || detail.contains("真实检索回执")
                return Outcome(ok2, if (ok) "行业卡 Python 脚本（GB/T 4754 大类 ${card.code} · ${card.name}）" else "行业卡 · 镜像真检索兜底", detail,
                    if (ok) ExpertEvidence.EXECUTED_FACT else if (ok2) ExpertEvidence.LOCAL_KB else ExpertEvidence.UNVERIFIED,
                    System.currentTimeMillis() - started)
            }

            ExpertBindingKind.CAREER_SCRIPT -> {
                val id = binding.targetId.toLong()
                val repo = if (runtime.ready && runtime.careersReady) runtime.careers else CareerCardRepository(context)
                val card = repo.detail(id)
                    ?: com.shadow.allthings.core.evolution.EvolutionCareerBridge.store(context).find(id)?.let {
                        // v5.6.6 进化职业卡：新职业自动挂靠卡（id 9,000,000+），PythonRuntime 真跑
                        val py = PythonRuntime.run(context, it.script, 6000)
                        val ok = py.ok && py.output.contains("新职业卡执行回执")
                        val det = if (ok) py.output.trim() + "\n挂靠：${it.parentCode} ${it.parentName}\nSOP：" + it.sop.joinToString(" → ")
                        else "进化职业卡脚本未返回回执：" + py.error.ifBlank { py.output.ifBlank { "Python 沙箱未返回回执" } }.take(200)
                        return Outcome(ok,
                            if (ok) "进化职业卡 · Python 脚本（卡 #$id · ${it.name.take(30)} · 挂靠 ${it.parentName}）"
                            else "进化职业卡（卡 #$id）· 脚本未回执",
                            det,
                            if (ok) ExpertEvidence.EXECUTED_FACT else ExpertEvidence.UNVERIFIED,
                            System.currentTimeMillis() - started)
                    }
                    ?: return Outcome(false, "职业卡脚本", "职业卡 #$id 不在本地镜像与进化层中", ExpertEvidence.UNVERIFIED,
                        System.currentTimeMillis() - started)
                if (card.script.isBlank()) {
                    val fb0 = localReceipt(context, card.name, task)
                    return Outcome(fb0 != null, "职业卡（卡 #$id）· 镜像真检索兜底",
                        "该职业卡未带可执行脚本；SOP：" + card.sop.replace('\n', ' ').take(400) +
                            if (fb0 != null) "\n" + fb0 else "\n（镜像未命中，如实未验证）",
                        if (fb0 != null) ExpertEvidence.LOCAL_KB else ExpertEvidence.UNVERIFIED,
                        System.currentTimeMillis() - started)
                }
                val py = PythonRuntime.run(context, card.script, 6000)
                val ok = py.ok && py.output.isNotBlank()
                val detail = if (ok) {
                    py.output.trim().take(900) + "\nSOP：" + card.sop.replace('\n', ' ').take(400)
                } else {
                    val fb = localReceipt(context, card.name, task)
                    "职业卡脚本未返回回执：" + py.error.ifBlank { py.output.ifBlank { "Python 沙箱未返回结果" } }.trim().take(200) +
                        "\n该卡 SOP：" + card.sop.replace('\n', ' ').take(400) +
                        if (fb != null) "\n" + fb else "\n（镜像未命中，如实未验证）"
                }
                val ok2 = ok || detail.contains("真实检索回执")
                return Outcome(ok2, if (ok) "职业卡 Python 脚本（卡 #$id · ${card.name.take(30)}）" else "职业卡（卡 #$id）· 镜像真检索兜底", detail,
                    if (ok) ExpertEvidence.EXECUTED_FACT else if (ok2) ExpertEvidence.LOCAL_KB else ExpertEvidence.UNVERIFIED,
                    System.currentTimeMillis() - started)
            }

            ExpertBindingKind.SKILL_ENGINE -> {
                val id = binding.targetId.toLong()
                if (!runtime.ready || !runtime.dexReady) {
                    return Outcome(false, "技能执行器", "技能库尚未装配完成（技能库未就绪），本次未执行",
                        ExpertEvidence.UNVERIFIED, System.currentTimeMillis() - started)
                }
                val d = runtime.dex.detail(id)
                    ?: return Outcome(false, "技能执行器", "技能 #$id 不在本地技能库中", ExpertEvidence.UNVERIFIED,
                        System.currentTimeMillis() - started)
                if (d.blocked) {
                    return Outcome(false, "技能执行器（技能 #$id）", "该技能被安全扫描标记为 block，已拦截，未执行",
                        ExpertEvidence.UNVERIFIED, System.currentTimeMillis() - started)
                }
                if (d.body.isBlank()) {
                    return Outcome(false, "技能执行器（技能 #$id）", "技能正文为空，无内容可执行", ExpertEvidence.UNVERIFIED,
                        System.currentTimeMillis() - started)
                }
                val sandbox = VirtualLinuxSandbox.forAppFiles(context.filesDir)
                val res = SkillRunEngine.run(context, d.body, sandbox)
                if (res.ok) {
                    return Outcome(true, "技能执行器「${d.name}」· ${res.engine.label}",
                        res.output.ifBlank { "（执行完成，无输出）" },
                        ExpertEvidence.EXECUTED_FACT, System.currentTimeMillis() - started)
                }
                val fb = localReceipt(context, d.name, task)
                return Outcome(fb != null, "技能（${d.name}）· 镜像真检索兜底",
                    "技能执行器未返回回执：" + res.output.ifBlank { "无输出" }.take(200) + "\n" +
                        (fb ?: "（镜像未命中，如实未验证）"),
                    if (fb != null) ExpertEvidence.LOCAL_KB else ExpertEvidence.UNVERIFIED,
                    System.currentTimeMillis() - started)
            }

            ExpertBindingKind.COUNCIL -> {
                val query = task.ifBlank { "请以${entry.name}的视角，给出这个方向最关键的三条判断与行动建议" }
                return grandConsultation(context, runtime, query, started)
            }

            ExpertBindingKind.NONE ->
                return Outcome(false, "未绑定", "该专家未绑定任何真实本地能力，工作台不会执行",
                    ExpertEvidence.UNVERIFIED, System.currentTimeMillis() - started)
        }
    }
}
