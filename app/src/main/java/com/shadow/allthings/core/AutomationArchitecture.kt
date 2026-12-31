package com.shadow.allthings.core

import com.shadow.allthings.automation.ToolContracts
import com.shadow.allthings.omni.SafetyNet
import com.shadow.allthings.runtime.AgentLoopSentinel
import com.shadow.allthings.runtime.ContextCompactor
import com.shadow.allthings.runtime.SessionTurnCoordinator
import com.shadow.allthings.voice.VoiceTurnGate

/**
 * 5.6.0 手机自动化架构契约：站在全世界开源的肩膀上，而不是闭门造车。
 *
 * 对标（均为公开开源/公开论文成果）：
 * · OpenClaw（龙虾 🦞，MIT，本地个人 Agent / 电脑自动化）：Gateway 单一真相源、
 *   Skills 与插件注册、Exec/Browser/Web 工具执行 + 审批与沙箱、持久记忆、Cron/Hooks/Webhooks 触发、BYOM；
 * · AppAgent（腾讯）：探索期沉淀操作文档知识库，部署期检索复用；Set-of-Mark 标号定位；
 * · AppAgentX：带进化机制的任务链 shortcuts；
 * · Droidrun（AndroidWorld 91.4%）：Manager→Executor 单动作紧反馈环、差分状态跟踪、
 *   屏幕稳定化、扩展动作空间、记忆注入、按任务路由专门子代理；
 * · Mobile-Agent v2/v3（阿里）：纯视觉多智能体 规划/决策/反思，逐步截图自纠错；
 * · MobileAgent-Android：Manager/Executor/Reflector/Notetaker 四阶段；
 * · AutoDroid（清华）：UI 控件树压缩为紧凑文本 + App 记忆图谱，纯文本模型即可推理；
 * · UI-TARS（字节）：端到端视觉定位，截图直接映射动作；
 * · mobile-use / AndroidWorld：交互稳定性与 116 任务基准。
 *
 * 我们不是照搬云端 VLM 方案：同样的闭环用端侧 Gemma + OCR/视觉中枢 + AccessibilityService
 * + 只读权威镜像 + FTS5 海马体在手机本地跑，且做成"任意 App / 任意游戏"的通用自动化，
 * 不写死包名、界面名、坐标白名单。这是比"电脑自动化搬到手机"再进一阶的部分。
 */

enum class BenchmarkOrigin(val project: String, val origin: String, val idea: String, val ourLanding: String) {
    OPENCLAW_GATEWAY("OpenClaw", "MIT 开源本地个人 Agent", "Gateway 作为会话/路由/渠道的单一真相源", "core/RuntimeCore + GlobalUiStateHub 统一状态与路由"),
    OPENCLAW_SKILLS("OpenClaw", "MIT 开源本地个人 Agent", "Skills/插件注册表，能力可复用、可自写", "core/CapabilityRegistry + 只读镜像 skills 表"),
    OPENCLAW_TOOLS("OpenClaw", "MIT 开源本地个人 Agent", "Exec/Browser/Web 工具把说变成做，审批与沙箱控制副作用", "UniversalExperienceLoop.detectSensitive + shouldPause 敏感动作暂停"),
    OPENCLAW_MEMORY("OpenClaw", "MIT 开源本地个人 Agent", "持久记忆与按会话隔离状态", "SQLite/FTS5 海马体 + chatbook + UniversalExperienceLoop.learn"),
    OPENCLAW_TRIGGERS("OpenClaw", "MIT 开源本地个人 Agent", "Cron/Hooks/Webhooks 主动触发，不必等人开口", "HandsFreeService + 前台服务 + 无障碍事件驱动"),
    APPAGENT_EXPLORE("AppAgent", "腾讯开源 / 论文", "探索期生成 App 操作文档，部署期检索复用", "UniversalAgentLoop.record 把成功轨迹沉淀为可检索技能"),
    APPAGENT_SOM("AppAgent", "腾讯开源 / 论文", "Set-of-Mark：控件标号避免直接预测像素坐标", "UniversalExperienceLoop.Anchor 语义标签 + 归一化坐标"),
    APPAGENTX_EVOLVE("AppAgentX", "开源下一代 GUI 智能体", "高频动作链进化为 shortcut，减少逐步推理", "UniversalAgentLoop 技能命中后直接复用动作链"),
    DROIDRUN_LOOP("Droidrun", "开源 Android Agent 框架", "Manager 出子目标 → Executor 只做单个动作 → Manager 立即重评估", "UniversalAgentLoop 单步紧反馈环"),
    DROIDRUN_DIFF("Droidrun", "开源 Android Agent 框架", "差分状态跟踪、动作后等屏幕稳定、前后控件树对比", "AgentStateDiff + AgentPhase.REFLECT"),
    DROIDRUN_ROUTING("Droidrun", "开源 Android Agent 框架", "文本密集子任务路由到专门子代理", "按 Understanding 语义路由，不按包名白名单"),
    MOBILE_AGENT_REFLECT("Mobile-Agent v2/v3", "阿里开源", "规划/决策/反思多智能体，逐步截图自纠错", "AgentPhase.REFLECT 无变化即重规划"),
    MOBILE_AGENT_NOTES("MobileAgent-Android", "开源 Android 原生实现", "Reflector 判定结果，Notetaker 抽取屏上信息", "UniversalAgentLoop.record 写回海马体"),
    AUTODROID_TREE("AutoDroid", "清华开源", "UI 树压缩为紧凑文本，纯文本本地模型可推理", "UniversalExperienceLoop.fromFrame 生成紧凑语义帧"),
    UITARS_GROUNDING("UI-TARS", "字节开源", "端到端视觉定位，图像直接映射动作", "OCR/视觉中枢 + 端侧 Gemma 决策"),
    ANDROIDWORLD_BENCH("AndroidWorld", "开源评测基准", "116 任务量化闭环可靠性，紧反馈优于一次规划到底", "UniversalAgentLoop 可单测的确定性闭环指标")
}

/** 对标 Droidrun / MobileAgent-Android 的闭环阶段。 */
enum class AgentPhase(val label: String) {
    OBSERVE("观察：截屏 + 控件树 + OCR 生成语义帧"),
    MANAGE("管理：按目标与记忆给出当前子目标"),
    EXECUTE("执行：只做一个原子动作，绝不批量盲跑"),
    STABILIZE("稳定：等界面稳定后再取下一帧"),
    REFLECT("反思：对比前后状态差分，判定成功/无效/需重规划"),
    RECORD("记录：成功轨迹与要点沉淀为技能与记忆"),
    PAUSED("暂停：命中验证码/人脸/支付等敏感场景，交还用户"),
    DONE("完成")
}

object AutomationArchitecture {
    const val SINGLE_ACTION_PER_STEP = true
    const val MAX_REPLAN_PER_TASK = 3
    const val STABILIZE_MS = 500L

    val principles = listOf(
        "单一真相源：所有会话、能力、状态经统一编排层，不各处散落",
        "能力注册：动作/工具/技能进注册表，可发现、可复用、可进化",
        "单动作紧反馈：一次只做一个原子动作，随即重评估，优于一次规划到底",
        "差分观察：前后屏语义帧对比，识别无效动作并动态重规划",
        "反思与纠错：无变化即重试或换策略，不假装成功",
        "记忆与技能沉淀：探索期学到的操作链可在部署期直接复用",
        "审批边界：验证码/人脸/支付等副作用动作一律暂停交还用户",
        "本地优先：端侧模型 + 无障碍 + 只读镜像，不依赖云端 VLM",
        "通用而非白名单：按屏幕语义理解任意 App 与游戏，禁写死包名与固定坐标",
        "可观测：每步阶段、动作、理由、差分均可记录与单测"
    )

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        val origins = BenchmarkOrigin.entries
        if (origins.size < 12) issues += "开源对标项不足"
        if (origins.map { it.project }.toSet().size < 8) issues += "对标开源项目覆盖不足"
        origins.forEach {
            if (it.idea.isBlank() || it.ourLanding.isBlank()) issues += "${it.project} 缺少落地映射"
        }
        val phases = AgentPhase.entries
        listOf(AgentPhase.OBSERVE, AgentPhase.MANAGE, AgentPhase.EXECUTE,
            AgentPhase.REFLECT, AgentPhase.RECORD, AgentPhase.PAUSED).forEach {
            if (it !in phases) issues += "闭环缺少阶段 $it"
        }
        if (phases.first() != AgentPhase.OBSERVE || phases.last() != AgentPhase.DONE) {
            issues += "闭环阶段顺序异常"
        }
        if (!SINGLE_ACTION_PER_STEP) issues += "违反单动作紧反馈"
        if (principles.size < 10) issues += "架构原则不足"
        // 与既有架构/丝滑/开源技术栈契约交叉核对
        issues += AppArchitecture.verify()
        issues += SmoothRuntime.verify()
        // 5.6.1：运行时内核必须是真机制，不能只停留在契约声明
        issues += ToolContracts.verify()
        issues += SafetyNet.verify()
        issues += ContextCompactor.verify()
        issues += AgentLoopSentinel().verify()
        issues += SessionTurnCoordinator().verify()
        // 5.6.2：工具契约全覆盖、逐步回放账本与语音回合门禁也必须自检
        issues += VoiceTurnGate().verify()
        if (ToolContracts.coveredSpecs().size < ToolContracts.structuredSpecs().size) {
            issues += "工具参数契约未覆盖全部结构化参数工具"
        }
        // 5.6.2 防卡壳：逐条核对 10 条开源验证过的不卡壳机制都有真实落点
        issues += AntiStallPolicy.verify()
        return issues
    }

    fun summary(): String = buildString {
        appendLine("手机自动化架构 v5.6.0 · 对标 ${BenchmarkOrigin.entries.map { it.project }.toSet().size} 个开源项目 / ${BenchmarkOrigin.entries.size} 条原则")
        appendLine("闭环 ${AgentPhase.entries.size} 阶段，单动作紧反馈，敏感动作暂停，轨迹沉淀技能")
        BenchmarkOrigin.entries.forEach { appendLine("  ${it.project}: ${it.idea} → ${it.ourLanding}") }
    }
}
