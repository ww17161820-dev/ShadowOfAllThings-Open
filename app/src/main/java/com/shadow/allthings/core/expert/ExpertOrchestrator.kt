package com.shadow.allthings.core.expert

import com.shadow.allthings.security.ActionKind
import com.shadow.allthings.security.ActionTriple
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.security.RiskTriplePolicy
import com.shadow.allthings.security.TripleDecision

/** 工具执行器：只有真正的执行层（ViewModel/自动化桥）才实现它；JVM 单测可注入假执行器验证拦截。 */
fun interface ExpertToolExecutor {
    fun invoke(expert: ExpertEntry, toolId: Int, goal: String): String
}

/**
 * 专家团编排器（v5.5.0-minimal，纯 Kotlin、离线、确定性）。
 *
 * 真实流程（不伪造并行）：
 *  1) 团长拆解目标 → 2) 分配相关专家 → 3) 本地串行逐位执行（无真并行，明确标注「串行」）
 *  → 4) 安全 / QA 复核 → 5) 汇总中文报告、证据分类与剩余风险。
 *
 * 安全边界：
 *  - 每个专家只能调用自己白名单里的工具（[gateTool]）；白名单外的工具直接拦截；
 *  - 高风险动作（转账/支付、删除清空、安装卸载、授权限、改系统设置、覆盖写文件、底层直连等）
 *    先经 [RiskTriplePolicy] 与 [HighRiskPolicy] 判定，命中即停在「待你确认」，绝不自动执行；
 *  - 顾问型专家、没有真实执行器时，只能输出「未验证」，不假装已经操作手机。
 */
object ExpertOrchestrator {

    data class ToolGate(val allowed: Boolean, val reason: String)

    data class RiskScreen(val requiresConfirm: Boolean, val code: String, val reason: String)

    /** 工具白名单闸门：先看是否顾问型，再看是否在本人白名单，最后看工具 id 是否真实存在。 */
    fun gateTool(entry: ExpertEntry, toolId: Int): ToolGate {
        if (entry.advisoryOnly) return ToolGate(false, "顾问型专家「${entry.name}」没有工具调用权限，只能给建议")
        if (toolId !in entry.allowedToolIds) {
            return ToolGate(false, "工具 #$toolId「${ExpertCapabilityMapper.toolName(toolId)}」不在「${entry.name}」的白名单内，已拦截")
        }
        if (!ExpertCapabilityMapper.isToolAllowed(entry, toolId)) {
            return ToolGate(false, "工具 #$toolId 不存在于 ToolRegistry，已按 fail-closed 拦截")
        }
        return ToolGate(true, "白名单内工具 #$toolId「${ExpertCapabilityMapper.toolName(toolId)}」")
    }

    /** 从目标文本粗判动作类型（只用于把文本交给三元组策略，不用于放行任何动作）。 */
    private fun inferKind(goal: String): ActionKind {
        val g = goal.lowercase()
        fun has(vararg w: String) = w.any { g.contains(it) }
        return when {
            has("转账", "汇款", "支付", "付款", "打钱", "充值", "提现", "收款码", "付款码", "买") -> ActionKind.FUNDS
            has("删除", "清空", "格式化", "清除数据", "卸载全部", "抹掉", "擦除") -> ActionKind.DATA_WIPE
            has("卸载") -> ActionKind.UNINSTALL
            has("安装", "装个", "安装包", "apk") -> ActionKind.INSTALL
            has("授予", "开启无障碍", "授权", "shizuku", "deviceowner", "设备管理员", "悬浮窗权限", "root") -> ActionKind.PERMISSION_GRANT
            has("改系统设置", "修改设置", "关掉定位", "打开开发者", "系统设置") -> ActionKind.SYSTEM_SETTING
            has("覆盖", "改写文件", "写入文件", "保存文件", "删文件", "改文件") -> ActionKind.FILE_WRITE
            has("底层", "直连", "shell", "adb") -> ActionKind.LOW_LEVEL_ACCESS
            has("打开", "进入", "点一下", "点击", "滑动", "返回") -> ActionKind.NAVIGATION
            else -> ActionKind.READ_ONLY
        }
    }

    /** 目标级高危筛查：返回是否需要二次确认、确定编码与理由。 */
    fun screenGoal(goal: String): RiskScreen {
        val kind = inferKind(goal)
        val irreversible = kind in setOf(
            ActionKind.FUNDS, ActionKind.DATA_WIPE, ActionKind.INSTALL, ActionKind.UNINSTALL,
            ActionKind.SYSTEM_SETTING, ActionKind.PERMISSION_GRANT, ActionKind.LOW_LEVEL_ACCESS, ActionKind.FILE_WRITE
        )
        val decision: TripleDecision = RiskTriplePolicy.decide(
            ActionTriple(kind = kind, packageName = "", reversible = !irreversible, text = goal)
        )
        if (decision.requiresConfirm) {
            return RiskScreen(true, decision.code, decision.reason)
        }
        val semantic = HighRiskPolicy.classify(goal)
        if (semantic != null) {
            return RiskScreen(true, "SEMANTIC_${semantic.name}", "文本命中高风险语义：${semantic.label}")
        }
        return RiskScreen(false, decision.code, decision.reason)
    }

    /**
     * 运行专家团。executor 为空时任何专家都不会假装执行过工具，只输出顾问/未核验内容。
     */
    fun run(
        goal: String,
        catalog: ExpertCatalog,
        teamId: String? = null,
        executor: ExpertToolExecutor? = null,
        workbench: ((ExpertEntry, String) -> ExpertWorkbench.Outcome)? = null
    ): ExpertTeamRun {
        val started = System.currentTimeMillis()
        val g = goal.trim()
        // 显式指定了 teamId 但不存在时，不偷偷换成别的团，按临时专家组（team:adhoc）处理，避免误导
        val team = if (teamId != null) catalog.team(teamId) else catalog.pickTeam(g)
        if (g.isEmpty()) {
            val t = team ?: ExpertTeam("", "（无专家团）", "", emptyList(), "", emptyList())
            return ExpertTeamRun(
                teamId = t.id, teamName = t.name, goal = g, steps = emptyList(),
                report = "【专家团】目标为空：未拆解、未分配、未执行任何步骤，也不会编造结果。",
                remainingRisks = listOf("目标为空，无法给出建议"),
                elapsedMs = System.currentTimeMillis() - started
            )
        }
        val teamName = team?.name ?: "临时专家组"
        val teamIdValue = team?.id ?: "team:adhoc"
        val memberIds = ArrayList<String>()
        if (team != null) {
            memberIds += listOf(team.leadId) + team.memberIds
        } else {
            memberIds += catalog.p0.map { it.id }
        }
        val resolvedMembers = memberIds.mapNotNull { catalog.find(it) }.distinctBy { it.id }
        val lead = resolvedMembers.firstOrNull()
            ?: catalog.p0.firstOrNull()
            ?: catalog.functional.firstOrNull { !it.advisoryOnly }
            ?: catalog.functional.firstOrNull()
        if (lead == null) {
            return ExpertTeamRun(
                teamId = teamIdValue, teamName = teamName, goal = g, steps = emptyList(),
                report = "【专家团】专家目录为空，无法分配任何专家；未执行、未编造。",
                remainingRisks = listOf("专家目录为空"),
                elapsedMs = System.currentTimeMillis() - started
            )
        }

        val risk = screenGoal(g)
        val steps = ArrayList<ExpertTeamStep>()
        val routeHits = catalog.routeFunctional(g, 3)
        val textHits = catalog.searchResident(g, limit = 4).map { it.entry }
        // 分配顺序：团长 → 团内成员（最多 3 位）→ 功能路由命中（最多 2 位）；去重后总步骤 ≤ 5。
        val assignees = ArrayList<ExpertEntry>()
        assignees += lead
        resolvedMembers.filter { it.id != lead.id }.take(3).forEach { if (assignees.none { a -> a.id == it.id }) assignees += it }
        (routeHits + textHits).forEach {
            if (assignees.size < 5 && assignees.none { a -> a.id == it.id } && it.id != lead.id) assignees += it
        }
        val assignable = assignees.take(5)

        var index = 0
        // 步骤 1：团长拆解（明确是模型/规则建议，不是已执行事实）
        steps += ExpertTeamStep(
            index = ++index,
            expertId = lead.id,
            expertName = lead.name,
            title = "团长拆解目标与分工",
            mode = "串行",
            status = ExpertStepStatus.DONE,
            evidence = listOf(ExpertEvidence.MODEL_ADVICE),
            output = buildString {
                append("目标：").append(g).append("\n")
                append("拆解：① 明确目标与边界 → ② 分配给最相关的专家 → ③ 本地逐位串行执行 → ④ 安全 / QA 复核 → ⑤ 汇总报告。\n")
                append("分工：").append(assignable.joinToString("、") { it.name })
                append("。执行方式：串行（本地无真并行，不伪造多位专家同时思考）。")
                if (risk.requiresConfirm) append("\n风险预警：命中高风险动作（${risk.reason}），涉及执行的动作会停在「待你确认」。")
            },
            requiresConfirm = false
        )

        val pendingConfirm = ArrayList<String>()
        for (e in assignable) {
            if (e.id == lead.id) continue
            val caps = e.allowedCapabilityIds
            val tools = e.allowedToolIds
            if (risk.requiresConfirm) {
                val why = "命中高风险动作（${risk.code}：${risk.reason}），已拦截，不会自动执行；需要你在界面上二次确认后才能继续。"
                pendingConfirm += e.name
                steps += ExpertTeamStep(
                    index = ++index,
                    expertId = e.id,
                    expertName = e.name,
                    title = "${e.name} · 执行（待你确认）",
                    mode = "串行",
                    toolIds = tools,
                    capabilityIds = caps,
                    status = ExpertStepStatus.NEEDS_CONFIRM,
                    evidence = listOf(ExpertEvidence.NEEDS_CONFIRM, ExpertEvidence.MODEL_ADVICE),
                    output = "【待你确认】$why\n建议步骤：${e.methodology.joinToString("；")}\n能力边界：${e.boundary}",
                    requiresConfirm = true
                )
                continue
            }
            if (tools.isNotEmpty() && executor != null) {
                val toolId = tools.first()
                val gate = gateTool(e, toolId)
                if (!gate.allowed) {
                    steps += ExpertTeamStep(
                        index = ++index, expertId = e.id, expertName = e.name,
                        title = "${e.name} · 工具调用被拦截", mode = "串行",
                        toolIds = tools, capabilityIds = caps, status = ExpertStepStatus.BLOCKED,
                        evidence = listOf(ExpertEvidence.UNVERIFIED), output = "【已拦截】${gate.reason}"
                    )
                } else {
                    val result = runCatching { executor.invoke(e, toolId, g) }.getOrElse {
                        "调用异常：${it.javaClass.simpleName}: ${it.message.orEmpty().take(100)}"
                    }
                    steps += ExpertTeamStep(
                        index = ++index, expertId = e.id, expertName = e.name,
                        title = "${e.name} · 工具执行", mode = "串行",
                        toolIds = listOf(toolId), capabilityIds = caps, status = ExpertStepStatus.DONE,
                        evidence = listOf(ExpertEvidence.EXECUTED_FACT),
                        output = "工具 #$toolId「${ExpertCapabilityMapper.toolName(toolId)}」返回：$result"
                    )
                }
                continue
            }
            // 所有画像都已绑定真实本地能力（学科引擎 / 行业卡 / 职业卡 / 技能执行器 / 能力卡自检 /
            // 全体专家大会诊）：工作台回调存在就真实执行并回执；失败照实标注，不假装成功。
            if (workbench != null && e.bound) {
                val outcome = runCatching { workbench(e, g) }.getOrElse {
                    ExpertWorkbench.Outcome(false, "工作台异常", "${it.javaClass.simpleName}: ${it.message.orEmpty().take(100)}",
                        ExpertEvidence.UNVERIFIED)
                }
                steps += ExpertTeamStep(
                    index = ++index, expertId = e.id, expertName = e.name,
                    title = if (e.binding.kind == ExpertBindingKind.COUNCIL) "${e.name} · 全体专家大会诊" else "${e.name} · 工作台执行", mode = "串行",
                    toolIds = tools, capabilityIds = caps,
                    status = if (outcome.ok) ExpertStepStatus.DONE else ExpertStepStatus.UNVERIFIED,
                    evidence = if (outcome.ok) listOf(outcome.evidence) else listOf(ExpertEvidence.UNVERIFIED),
                    output = "【绑定】${e.bindingLabel}\n" + outcome.render()
                )
                continue
            }
            // 没有执行器 / 仅绑定能力卡：如实标「未验证」，不假装执行
            steps += ExpertTeamStep(
                index = ++index, expertId = e.id, expertName = e.name,
                title = "${e.name} · 执行方案（未实际执行）", mode = "串行",
                toolIds = tools, capabilityIds = caps, status = ExpertStepStatus.UNVERIFIED,
                evidence = listOf(ExpertEvidence.LOCAL_KB, ExpertEvidence.UNVERIFIED),
                output = buildString {
                    append("【未验证】当前没有可用执行器，未实际调用工具或能力自检。\n")
                    append("白名单：").append(ExpertCapabilityMapper.whitelistSummary(e)).append("\n")
                    append("建议步骤：").append(e.methodology.joinToString("；")).append("\n")
                    append("能力边界：").append(e.boundary)
                }
            )
        }

        // 安全 / QA 复核
        val reviewer = resolvedMembers.firstOrNull { it.family == ExpertFamily.SECURITY_PRIVACY && it.id != lead.id }
            ?: catalog.searchResident("安全风控", sourceKind = ExpertSourceKind.SPECIALIST, limit = 1).firstOrNull()?.entry
            ?: lead
        val hasPending = pendingConfirm.isNotEmpty()
        val hasBlocked = steps.any { it.status == ExpertStepStatus.BLOCKED }
        val executed = steps.any { it.status == ExpertStepStatus.DONE && ExpertEvidence.EXECUTED_FACT in it.evidence }
        val reviewOutput = buildString {
            append("【安全 / QA 复核】\n")
            append("· 工具白名单：所有执行型步骤均只使用专家本人白名单内的工具；")
            append(if (hasBlocked) "存在被拦截的越权调用。" else "未发现越权调用。").append("\n")
            append("· 高风险动作：")
            append(if (hasPending) "检测到需要你二次确认的动作（${pendingConfirm.joinToString("、")}），未自动执行。" else "未检测到已放行的高风险动作。").append("\n")
            append("· 真实执行：").append(if (executed) "至少有一步真实调用了本地工具（见「已执行事实」）。" else "本次没有任何步骤真实调用工具，均为顾问建议或未验证内容。").append("\n")
            append("· 并行声明：本地无真并行，全部步骤按串行执行。")
        }
        steps += ExpertTeamStep(
            index = ++index,
            expertId = reviewer.id,
            expertName = reviewer.name,
            title = "安全 / QA 复核",
            mode = "串行",
            status = if (hasPending) ExpertStepStatus.NEEDS_CONFIRM else if (hasBlocked) ExpertStepStatus.BLOCKED else ExpertStepStatus.DONE,
            evidence = if (hasPending) listOf(ExpertEvidence.MODEL_ADVICE, ExpertEvidence.NEEDS_CONFIRM) else listOf(ExpertEvidence.MODEL_ADVICE),
            output = reviewOutput,
            requiresConfirm = hasPending
        )

        val risks = ArrayList<String>()
        risks += "本地没有真并行，专家步骤为串行执行"
        risks += "专家中心画像统一走 全体专家大会诊等真实本地执行器；工具白名单外的动作一律拦截"
        if (!executed) risks += "本次没有真实工具执行结果，所有输出均为建议或未验证内容"
        if (hasPending) risks += "存在待你确认的高风险动作，确认前不会执行"
        if (hasBlocked) risks += "存在被白名单拦截的工具调用"
        risks += "未调用云端模型；不构成医疗、法律、税务、投资等专业意见"

        val report = renderReport(teamIdValue, teamName, g, steps, risks)
        return ExpertTeamRun(
            teamId = teamIdValue,
            teamName = teamName,
            goal = g,
            steps = steps,
            report = report,
            remainingRisks = risks,
            elapsedMs = System.currentTimeMillis() - started
        )
    }

    private fun renderReport(
        teamId: String,
        teamName: String,
        goal: String,
        steps: List<ExpertTeamStep>,
        risks: List<String>
    ): String = buildString {
        append("【专家团 · ").append(teamName).append("（").append(teamId).append("）】\n")
        append("目标：").append(goal).append("\n")
        append("执行方式：串行（本地逐位顺序执行；不伪造并行）\n")
        append("步骤：\n")
        for (s in steps) {
            append("${s.index}. [${s.status.label}][").append(s.mode).append("] ")
            append(s.expertName).append(" · ").append(s.title).append("\n")
            append("   证据：").append(s.evidence.joinToString("、") { it.label }).append("\n")
            append("   ").append(s.output.replace("\n", "\n   ")).append("\n")
        }
        append("剩余风险：\n")
        risks.forEach { append("· ").append(it).append("\n") }
        append("免责声明：").append(EXPERT_TEAM_DISCLAIMER)
    }
}
