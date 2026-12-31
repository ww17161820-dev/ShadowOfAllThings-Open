package com.shadow.allthings.core

import com.shadow.allthings.automation.ToolContracts
import com.shadow.allthings.omni.SafetyNet
import com.shadow.allthings.runtime.AgentLoopSentinel
import com.shadow.allthings.runtime.AgentRunReplay
import com.shadow.allthings.runtime.ContextCompactor
import com.shadow.allthings.runtime.GoalChecker
import com.shadow.allthings.runtime.SessionTurnCoordinator
import com.shadow.allthings.runtime.UniversalAgentLoop
import com.shadow.allthings.runtime.UniversalAgentRunner
import com.shadow.allthings.voice.VoiceStreamBridge
import com.shadow.allthings.voice.VoiceTurnGate

/**
 * 活代码契约：开源对标过来的内核必须「真接进主链路」，不能只在自检里 new 一次就丢掉。
 *
 * 每个条目都对应一个**生产入口**（不是测试、不是契约文件本身）：
 * · `UniversalAgentRunner` → `ShadowViewModel.runExplore` 自主探索入口
 * · `VoiceStreamBridge` → `ShadowViewModel` 语音绑定 / `speakAsDigital` / `acceptVoiceText`
 * · `UniversalAgentLoop` / `AgentLoopSentinel` / `ContextCompactor` / `SafetyNet` / `AgentRunReplay`
 *   → `UniversalAgentRunner.runInternal` 逐步闭环
 * · `ToolContracts` → `ToolRegistry.execute` 执行前参数校验
 * · `SessionTurnCoordinator` / `VoiceTurnGate` → 语音与自动化共用互斥回合
 *
 * 运行期契约只做交叉核对，真正的「是否被生产调用」由 `scripts/check_live_wiring.py`
 * 静态扫描保证：任何内核失去生产调用点，脚本直接非零退出，CI 不会放过。
 */
object LiveWiringContract {

    data class LiveKernel(
        val name: String,
        val productionEntry: String,
        val openSourceAnchor: String
    )

    /** 与开源/黑科技逐项对照后的活代码清单（顺序即主链路顺序）。 */
    val kernels: List<LiveKernel> = listOf(
        LiveKernel("UniversalAgentRunner", "ShadowViewModel.runExplore", "Droidrun observe/act + ARTEMIS Flash + Mika stepGate"),
        LiveKernel("UniversalAgentLoop", "UniversalAgentRunner.runInternal", "Droidrun Manager/Executor 单动作紧反馈"),
        LiveKernel("AgentLoopSentinel", "UniversalAgentLoop.execute", "ApkClaw 4 轮 screenHash 死循环检测"),
        LiveKernel("ContextCompactor", "UniversalAgentLoop.prompt", "ARTEMIS Flash 历史压缩 / 1B token 预算"),
        LiveKernel("SafetyNet", "UniversalAgentLoop.execute", "ARTEMIS Pro 动作前独立 Checker"),
        LiveKernel("GoalChecker", "UniversalAgentRunner.runInternal", "ARTEMIS Checker 证据化验收 + fail-open 释放"),
        LiveKernel("AgentRunReplay", "UniversalAgentRunner.runInternal", "Mika 每步可回放 + AppAgent 失败点复现"),
        LiveKernel("ToolContracts", "ToolRegistry.execute", "PalmClaw ToolArgumentsValidator 结构化 recovery_hint"),
        LiveKernel("VoiceStreamBridge", "ShadowViewModel 语音入口", "MobileClaw VoiceInput/TextToSpeech 流式首句"),
        LiveKernel("VoiceTurnGate", "VoiceStreamBridge.gate", "PalmClaw SessionTurnCoordinator 会话互斥"),
        LiveKernel("SessionTurnCoordinator", "VoiceTurnGate.turns", "PalmClaw 全局有界并发"),
        LiveKernel("AntiStallPolicy", "AutomationArchitecture.verify", "OpenClaw 不阻塞主链路 + 五大项目防卡壳共识")
    )

    /** 编译期强引用：删掉任何一个内核都会在这里直接编译失败，不会静默变成死代码。 */
    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (kernels.size < 12) issues += "活代码清单不完整"
        if (kernels.distinctBy { it.name }.size != kernels.size) issues += "活代码清单存在重复条目"
        if (kernels.any { it.productionEntry.isBlank() || it.openSourceAnchor.isBlank() }) {
            issues += "活代码条目缺少生产入口或开源对标"
        }
        issues += UniversalAgentRunner.verify()
        issues += VoiceStreamBridge.verify()
        issues += VoiceTurnGate().verify()
        issues += SessionTurnCoordinator().verify()
        issues += AgentLoopSentinel().verify()
        issues += ContextCompactor.verify()
        issues += SafetyNet.verify()
        issues += GoalChecker.verify()
        issues += ToolContracts.verify()
        // 只做编译期强引用，不在自检里实例化账本（避免每次启动都写一条运行记录）
        if (AgentRunReplay.SOURCE.isBlank()) issues += "运行回放来源标识为空"
        issues += UniversalAgentLoop(goal = "verify").verify()
        issues += AntiStallPolicy.verify()
        // 顶部 30% 图纸必须是「既说又做」的同一主体，不能退化成静态贴图
        issues += ConsciousnessIdentity.verify()
        return issues
    }
}
