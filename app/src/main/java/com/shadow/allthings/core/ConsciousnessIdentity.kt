package com.shadow.allthings.core

import com.shadow.allthings.runtime.UniversalAgentRunner
import com.shadow.allthings.voice.VoiceStreamBridge

/**
 * 影子意识本体契约：意识页顶部 30% 的图纸不是静态贴图，而是同一个主体的可见化身。
 *
 * 硬要求「我叫它干什么就动手操作，说话也是它说的，做事也是它做」拆成五条同源环节：
 *  1. 下指令：轻触图纸 → `onConsciousnessTap` → `toggleListening` → `acceptVoiceText` → `send`
 *  2. 开口：`speakAsDigital` → `VoiceStreamBridge.speak`，同时把原话写入 `lastSpokenLine`
 *  3. 动手：`UniversalAgentRunner.run` / 无障碍真实动作，与语音共享 `VoiceStreamBridge.gate` 回合互斥
 *  4. 呈现：`ConsciousnessTurnStrip` 只读相位、指令、发声原话、执行链末步，无动画与假台词
 *  5. 校验：`scripts/check_conscious_agent.py` 静态确认五个环节都挂在生产链上
 *
 * 与开源对标的差别：MobileClaw / PalmClaw 的 ChatScreen 把「消息列表」和「工具执行」分成两块，
 * 这里要求**同一个主体既说又做**，且顶部 30% 就是它的状态，而不是另一个装饰组件。
 */
object ConsciousnessIdentity {

    const val NAME = "影子意识"

    data class Link(
        val name: String,
        val productionEntry: String,
        val openSourceAnchor: String
    )

    /** 顺序即一条真实回合的流向，不允许出现独立的「假说话」或「假动作」分支。 */
    val links: List<Link> = listOf(
        Link("下指令", "ShadowViewModel.onConsciousnessTap → toggleListening → acceptVoiceText → send", "MobileClaw VoiceInput / PalmClaw ChatScreen 输入"),
        Link("开口", "ShadowViewModel.speakAsDigital → VoiceStreamBridge.speak → lastSpokenLine", "MobileClaw TextToSpeech 流式首句"),
        Link("动手", "ShadowViewModel.runExplore → UniversalAgentRunner.run → AccessibilityBridge", "Droidrun observe/act + ARTEMIS Pro Checker"),
        Link("回合互斥", "VoiceStreamBridge.gate → VoiceTurnGate → SessionTurnCoordinator", "PalmClaw SessionTurnCoordinator 会话互斥"),
        Link("本体呈现", "MinimalPageFrame.ConsciousnessTurnStrip", "Kiwix / Firefox Focus 单一状态条")
    )

    /** 顶部 30% 状态条的四行真源，UI 与测试共用同一份定义。 */
    data class Turn(
        val phase: String,
        val command: String,
        val spoken: String,
        val action: String
    ) {
        val lines: List<String>
            get() = listOf(
                "$NAME · $phase",
                "你：${command.ifBlank { "直接说话或输入指令" }}",
                "它说：${spoken.ifBlank { "待命中" }}",
                "它做：${action.ifBlank { "待命" }}"
            )
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (NAME.isBlank()) issues += "本体名称为空"
        if (links.size != 5) issues += "本体同源环节不完整"
        if (links.distinctBy { it.name }.size != links.size) issues += "本体同源环节重复"
        if (links.any { it.productionEntry.isBlank() || it.openSourceAnchor.isBlank() }) {
            issues += "本体环节缺少生产入口或开源对标"
        }
        // 编译期强引用：说话与动手两条链任一被删，此处直接编译失败，不会静默退化成贴图。
        if (VoiceStreamBridge.gate::class.java.simpleName != "VoiceTurnGate") issues += "语音回合互斥门缺失"
        if (UniversalAgentRunner::class.java.simpleName != "UniversalAgentRunner") issues += "通用执行闭环缺失"
        val sample = Turn("执行", "打开设置", "我来打开设置", "点击设置图标")
        if (sample.lines.size != 4 || sample.lines[2] != "它说：我来打开设置" || sample.lines[3] != "它做：点击设置图标") {
            issues += "本体状态条四行真源映射错误"
        }
        return issues
    }
}
