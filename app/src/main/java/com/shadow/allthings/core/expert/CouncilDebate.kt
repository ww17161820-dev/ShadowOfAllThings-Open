package com.shadow.allthings.core.expert

import android.content.Context
import java.io.File

/**
 * 会诊辩论与收敛引擎（v5.6.4）：把全世界开源多智能体项目验证过的机制全面解剖后固化本地。
 *
 * 机制来源（只借机制，代码全部原创，不抄任何项目源码）：
 *  - 多智能体辩论（Multi-Agent Debate，Du et al. 2023；AutoGen MultiAgentDebate 模式；
 *    LangGraph「生成器↔评审」条件边模板）：第一轮独立陈述后，议员互看立场摘要，
 *    各自用自己的真实执行器针对分歧点复跑质询，输出「维持/修正 + 理由」。
 *  - 规范化投票（Self-Consistency 多数决；AutoGen aggregator；MetaGPT X Selector）：
 *    立场必须先规范化成固定枚举再投票（否则"是/yes/确实如此"会投票失效），
 *    按证据置信度加权计票；票比 < 0.75 自动升级仲裁（投票→裁判组合）。
 *  - 程序保证终止（LangGraph 条件边思想）：辩论轮数由代码钉死，绝不无限争论。
 *  - SOP 结构化交付物（MetaGPT）：会诊输出升级为「会诊处方」——目标/成员分工/
 *    任务依赖序/验收标准/风险边界，角色间以结构化文档为协议。
 *  - 检查点回放（LangGraph checkpointer）：每场会诊完整简报落盘本地，可回看。
 *
 * 诚实边界：立场代码一律由「真实执行器回执的证据类型」机械映射而来，
 * 绝不凭空生成立场；复跑失败如实标注；全程零云端大模型 API。
 */
object CouncilDebate {

    /** 规范化立场枚举：投票前立场必须归一到固定值（答案可规范化才能投票）。 */
    enum class CouncilStanceCode(val label: String) {
        SUPPORT("支持"),
        CONDITIONAL("有条件支持"),
        INSUFFICIENT("证据不足");

        companion object {
            /** 由证据类型机械映射立场：真执行回执→支持；仅镜像检索→有条件支持；无回执→证据不足。 */
            fun fromEvidence(evidence: ExpertEvidence, executed: Boolean): CouncilStanceCode = when {
                !executed -> INSUFFICIENT
                evidence == ExpertEvidence.EXECUTED_FACT -> SUPPORT
                evidence == ExpertEvidence.LOCAL_KB || evidence == ExpertEvidence.MODEL_ADVICE -> CONDITIONAL
                else -> INSUFFICIENT
            }
        }
    }

    /** 一位专家议员的规范化立场（第一轮陈述产出）。 */
    data class CouncilPosition(
        val expertName: String,
        val bindingLabel: String,
        val stance: CouncilStanceCode,
        val confidence: Int,
        val executed: Boolean,
        val keyPoint: String
    )

    /** 一位议员辩论轮的复跑结论。 */
    data class CouncilRevision(
        val expertName: String,
        val maintained: Boolean,
        val reason: String,
        val executed: Boolean
    )

    /** 规范化投票结果。 */
    data class CouncilVoteResult(
        val winner: CouncilStanceCode?,
        val tally: Map<CouncilStanceCode, Int>,
        val ratio: Double,
        val escalated: Boolean,
        val note: String
    )

    /** LangGraph 条件边思想：轮数由代码钉死，程序保证终止。 */
    const val DEBATE_ROUNDS = 1
    /** AutoGen aggregator 经验值：胜出票比低于该阈值升级到仲裁席位。 */
    const val ESCALATION_RATIO = 0.75
    /** 辩论复跑成本高（轮数×席位数），只对前 N 席真跑复跑，其余用首轮回执参与投票。 */
    const val DEBATE_MAX_SEATS = 4

    /**
     * 规范化投票：置信度加权（80%→4 票、65%→3 票、55%→2 票、30%→1 票），
     * 票比 ≥ 0.75 直接采信；否则 escalated=true，升级给魔鬼代言人/收敛席位仲裁。
     */
    fun vote(positions: List<CouncilPosition>): CouncilVoteResult {
        val valid = positions.filter { it.executed }
        if (valid.isEmpty()) {
            return CouncilVoteResult(
                null, emptyMap(), 0.0, true,
                "无一位议员产出真实回执，投票不构成决议——全员升级特别席位仲裁，结论如实标注未验证"
            )
        }
        val tally = linkedMapOf<CouncilStanceCode, Int>()
        for (p in valid) {
            val w = maxOf(1, p.confidence / 20)
            tally[p.stance] = (tally[p.stance] ?: 0) + w
        }
        val winner = tally.maxByOrNull { it.value }?.key
        val total = tally.values.sum()
        val ratio = if (winner != null && total > 0) tally[winner]!!.toDouble() / total else 0.0
        val escalated = ratio < ESCALATION_RATIO
        val votes = tally.entries.joinToString("；") { "${it.key.label} ${it.value} 票" }
        val note = buildString {
            append("有效席位 ").append(valid.size).append("，加权计票：").append(votes)
            append(" → 胜出「").append(winner?.label ?: "无").append("」票比 ")
            append(String.format("%.2f", ratio))
            if (escalated) append("（低于 0.75，升级特别席位仲裁——采纳部分立场而非全盘单选）")
            else append("（≥ 0.75，直接采信）")
        }
        return CouncilVoteResult(winner, tally, ratio, escalated, note)
    }

    /**
     * 辩论质询词（Multi-Agent Debate）：把其他席位的立场摘要喂给本席，
     * 要求本席用「自己绑定的真实执行器」复跑核验，不许只凭首轮话术维持。
     */
    fun debatePrompt(self: CouncilPosition, peers: List<CouncilPosition>, query: String): String {
        val peerLines = peers.filter { it.expertName != self.expertName }.take(3)
            .joinToString("\n") { "  - ${it.expertName}（${it.bindingLabel}）：${it.stance.label}，要点：${it.keyPoint.take(60)}" }
        return buildString {
            append("首轮你对该议题的立场是「").append(self.stance.label)
            append("」，要点：").append(self.keyPoint.take(80)).append("。\n")
            if (peerLines.isNotBlank()) append("其他议员席位的立场与要点：\n").append(peerLines).append("\n")
            append("请就议题「").append(query.take(60))
            append("」，用你自己绑定的执行器针对上述分歧点复跑核验一次，如实报告维持或修正你的立场。")
        }
    }

    /** 复跑回执 → 辩论结论：第二次执行成功且证据不低于首轮=维持；失败或降级=如实修正。 */
    fun revise(self: CouncilPosition, rerun: ExpertWorkbench.Outcome): CouncilRevision {
        val maintained = rerun.ok && rerun.evidence == ExpertEvidence.EXECUTED_FACT
        val reason = if (!rerun.ok) {
            "复跑未返回真实回执：" + rerun.detail.take(100) + "——首轮立场降级为证据不足"
        } else if (rerun.evidence == ExpertEvidence.EXECUTED_FACT) {
            "复跑再次拿到「已执行事实」回执，立场维持：" + rerun.detail.take(100)
        } else {
            "复跑仅拿到间接证据（" + rerun.evidence.name + "），立场修正为有条件支持：" + rerun.detail.take(100)
        }
        return CouncilRevision(self.expertName, maintained, reason, rerun.ok)
    }

    /**
     * MetaGPT SOP 结构化交付物：会诊处方。
     * 角色间以结构化文档为协作协议；任务依赖序按编号执行（1→2→3…，无环）。
     */
    fun prescription(
        query: String,
        positions: List<CouncilPosition>,
        revisions: List<CouncilRevision>,
        vote: CouncilVoteResult,
        unknowns: List<String>
    ): String = buildString {
        append("\n【会诊处方 · SOP 结构化交付物】\n")
        append("目标：").append(query.take(120)).append("\n")
        append("一、共识（规范化投票）：").append(vote.note).append("\n")
        append("二、成员分工（按真实绑定执行器分派，依赖序无环，按编号执行）：\n")
        val steps = positions.filter { it.executed }
        steps.forEachIndexed { i, p ->
            append("  ").append(i + 1).append(". ").append(p.expertName)
                .append("（").append(p.bindingLabel).append("）→ 用其「").append(p.bindingLabel)
                .append("」执行器完成与目标相关的本专业部分")
                .append(if (i == 0) "" else "；依赖第 ${i} 步产出").append("\n")
        }
        if (steps.isEmpty()) append("  （无任何真实回执席位，本处方降级为「需重新会诊」）\n")
        append("三、辩论修正记录：")
        if (revisions.isEmpty()) append("本轮无复跑修正（席位不足或首轮即收敛）")
        else revisions.joinToString("；") { it.expertName + (if (it.maintained) "维持" else "修正") } + "\n"
        append("四、验收标准：每一步必须返回「已执行事实」级真实回执才算完成；")
        append("只拿到镜像检索回执的步骤标记为「有条件完成」，拿不到回执的如实标记「未完成」，绝不把尝试说成成功\n")
        append("五、风险与边界：")
        if (unknowns.isEmpty()) append("各席均未报告超出回执范围的关键未知项")
        else append(unknowns.take(3).joinToString("；"))
        append("\n")
    }
}

/**
 * 会诊检查点存档（LangGraph checkpointer 机制固化）：每场全体专家大会诊的
 * 完整简报按时间戳落盘到应用私有目录，可回看、可审计。写档失败不影响会诊结果。
 */
object CouncilArchive {

    private const val DIR = "council_sessions"
    /** v5.6.5 容量控制：会诊存档最多保留份数，超出自动清理最旧（防无限堆积）。 */
    const val KEEP = 50

    fun save(context: Context, query: String, briefing: String): File? = runCatching {
        val dir = File(context.filesDir, DIR).apply { if (!exists()) mkdirs() }
        val ts = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
            .format(java.util.Date())
        val safe = query.replace(Regex("[^\\u4e00-\\u9fa5A-Za-z0-9]+"), "_").take(40)
            .ifBlank { "session" }
        val f = File(dir, "council-$ts-$safe.txt")
        f.writeText(briefing)
        prune(dir, KEEP)
        f
    }.getOrNull()

    /** 清理：按文件名倒序保留最近 [keep] 份，删最旧。独立函数 JVM 可测。 */
    internal fun prune(dir: File, keep: Int): Int {
        val files = dir.listFiles()?.sortedByDescending { it.name } ?: return 0
        var removed = 0
        files.drop(keep.coerceAtLeast(0)).forEach { f ->
            if (f.isFile && f.delete()) removed++
        }
        return removed
    }

    /** 回放：列出最近 N 份存档（新→旧）。 */
    fun list(context: Context, limit: Int = 10): List<File> = runCatching {
        val dir = File(context.filesDir, DIR)
        dir.listFiles()?.sortedByDescending { it.name }?.take(limit).orEmpty()
    }.getOrDefault(emptyList())

    fun read(context: Context, name: String): String? = runCatching {
        if (name.contains("..") || name.contains('/')) return@runCatching null
        File(File(context.filesDir, DIR), name).takeIf { it.isFile }?.readText()
    }.getOrNull()
}
