package com.shadow.allthings.core

import com.shadow.allthings.automation.ToolContracts
import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.omni.SafetyNet
import com.shadow.allthings.runtime.AgentLoopSentinel
import com.shadow.allthings.runtime.ContextCompactor
import com.shadow.allthings.runtime.SessionTurnCoordinator
import com.shadow.allthings.runtime.UniversalExperienceLoop
import com.shadow.allthings.voice.VoiceTurnGate

/**
 * 防卡壳策略：把 8 个手机端开源智能体里"经过真机验证的不卡壳机制"逐条落到我方代码，并做成可自检契约。
 *
 * 对标来源（均为实际 clone 读过源码的项目）：
 * · OpenClaw：Never block ingestion on enrichment（旁路观测不得阻塞主链路）、Gateway 单一真相源；
 * · Mika：RunAgentStage.stepGate 每步统一门禁、EachLoopDetector、maxIterations；
 * · PalmClaw：SessionTurnCoordinator 每会话 Mutex + 全局有界并发、AlwaysOnRecoveryPolicy；
 * · ApkClaw：4 轮 (screenHash, toolCall) 死循环检测、五级容错、历史压缩；
 * · ARTEMIS：Planner/Operator/Checker 分离、动作前 Safety Net、超时重试；
 * · Droidrun：ScreenProvider.observe() 与 Operator.do() 分离、单动作紧反馈；
 * · Eta：AgentRuntimePolicy.constrain 运行时自裁决能力；
 * · Mobile-Agent / UI-TARS：反思重规划、UI 树压缩。
 *
 * 纯 Kotlin 自检，不碰磁盘、不阻断启动；由 ShadowApp 与架构契约一起调用。
 */
object AntiStallPolicy {

    data class Guard(
        val id: String,
        val label: String,
        val origin: String,
        val landing: String,
        val effect: String
    )

    val guards = listOf(
        Guard("single_action", "单动作紧反馈 + 最大步数", "Droidrun / Mika stepGate",
            "UniversalAgentLoop / AgentLoopSentinel(maxSteps)", "一次只做一个原子动作，杜绝一次规划到底跑飞"),
        Guard("loop_detector", "4 轮同屏同动作指纹强制换路", "ApkClaw / Mika EachLoopDetector",
            "AgentLoopSentinel(window=4)", "原地打转只注入换路提示，不阻断执行也不卡死"),
        Guard("step_gate", "锁屏/接管/作废统一动作前门禁", "Mika RunAgentStage.stepGate",
            "AgentLoopSentinel.gate", "环境异常立即暂停交还用户，不继续盲点"),
        Guard("safety_net", "动作前独立 Checker 复核", "ARTEMIS Safety Net",
            "omni/SafetyNet.kt", "出动作的一方不能自己判自己安全"),
        Guard("context_budget", "上下文压缩 + 1B token 预算裁剪", "ApkClaw 历史压缩 / Eta 约束",
            "runtime/ContextCompactor.kt", "提示不随轨迹无限增长，避免推理越跑越慢"),
        Guard("turn_mutex", "会话互斥 + 全局有界并发", "PalmClaw SessionTurnCoordinator",
            "SessionTurnCoordinator / VoiceTurnGate", "语音、定时任务、MCP、自动化不互相踩屏叠播报"),
        Guard("tool_contract", "参数契约 + 结构化恢复提示", "PalmClaw ToolArgumentsValidator",
            "automation/ToolContracts.kt", "参数毛刺就地给出 recovery_hint，不进引擎哑等"),
        Guard("journal_throttle", "旁路轨迹持久化节流", "OpenClaw Never block ingestion on enrichment",
            "omni/DurableRunJournal.kt PERSIST_EVERY", "步骤回执每 4 步写一次盘，状态变更强制立即落盘"),
        Guard("infer_bound", "推理有界线程池 + 超时 abort", "Mika stepGate / ARTEMIS 超时重试",
            "HeavyWork.dispatcher / UniversalExperienceLoop.INFER_TIMEOUT_MS", "1B 原生解码卡住不会拖死自动化闭环"),
        Guard("replan_cap", "连续无效动作安全终止", "Mobile-Agent 反思 / ApkClaw 容错",
            "AutomationArchitecture.MAX_REPLAN_PER_TASK", "界面无变化达上限即收束，不无限重试")
    )

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (guards.size < 10) issues += "防卡壳机制不足 10 条"
        if (guards.map { it.id }.distinct().size != guards.size) issues += "防卡壳机制 id 重复"
        guards.forEach {
            if (it.origin.isBlank() || it.landing.isBlank() || it.effect.isBlank()) {
                issues += "${it.id} 缺少对标来源或落点"
            }
        }
        // 每条契约都必须是有界值，不能靠"无限"来兜底
        if (!AutomationArchitecture.SINGLE_ACTION_PER_STEP) issues += "未启用单动作紧反馈"
        if (AutomationArchitecture.MAX_REPLAN_PER_TASK <= 0) issues += "重规划上限异常"
        if (DurableRunJournal.PERSIST_EVERY < 2) issues += "旁路持久化未节流，会阻塞主链路"
        if (DurableRunJournal.MAX_RECORDS != 200) issues += "运行账本容量异常"
        if (UniversalExperienceLoop.INFER_TIMEOUT_MS <= 0 ||
            UniversalExperienceLoop.INFER_TIMEOUT_MS > 60_000L) issues += "推理超时预算异常"
        if (HeavyWork.parallelism !in 2..4) issues += "重算力线程池并发越界"
        // 与真实内核交叉核对：不能只写在文档里
        issues += AgentLoopSentinel().verify()
        issues += SafetyNet.verify()
        issues += ContextCompactor.verify()
        issues += SessionTurnCoordinator().verify()
        issues += ToolContracts.verify()
        issues += VoiceTurnGate().verify()
        issues += SmoothRuntime.verify()
        return issues
    }

    fun summary(): String = buildString {
        appendLine("防卡壳策略：${guards.size} 条机制，对标 ${guards.map { it.origin }.distinct().size} 类开源实践")
        guards.forEach { appendLine("  ${it.label} ← ${it.origin} → ${it.landing}") }
        appendLine("自检：${verify().ifEmpty { listOf("通过") }.joinToString("; ")}")
    }
}
