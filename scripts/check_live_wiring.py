#!/usr/bin/env python3
"""活代码 + 开源对标静态门禁。

用途：从全世界手机端开源智能体（OpenClaw / Droidrun / ARTEMIS / Mika / Eta / Operit /
ApkClaw / MobileClaw / PalmClaw / dsh-Go / AppAgent）借鉴过来的运行时内核，必须真的
被生产入口调用，不能只在 verify() 自检里挂名变成死代码。

检查两件事：
1) 每个内核至少有一个「非契约 / 非测试 / 非自身」的生产引用点，且命中登记的生产入口；
2) 每条已在手机上跑通的开源能力都有我方落地文件（人无我有、人有我更要有）。

任一不满足即非零退出，可直接接进 CI。
"""
from pathlib import Path
import sys
import re

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/com/shadow/allthings"


def module_main_dirs():
    """批次 F2：源码按模块分布（app / core:* / feature:*），扫描与定位必须跨模块。"""
    dirs = [MAIN]
    for group in ("core", "feature"):
        g = ROOT / group
        if not g.is_dir():
            continue
        for m in sorted(g.iterdir()):
            for sub in ("src/main/java/com/shadow/allthings", "src/main/kotlin/com/shadow/allthings"):
                d = m / sub
                if d.is_dir():
                    dirs.append(d)
    return dirs


def resolve_in_modules(rel: str):
    for d in module_main_dirs():
        cand = d / rel
        if cand.exists():
            return cand
    return None

# 自检 / 契约 / 架构声明类文件：这些文件里出现内核名不算「生产调用」
CONTRACT_HINTS = (
    "Architecture", "Policy", "Contract", "Stack", "ShadowApp.kt",
    "LiveWiringContract", "OpenSourceStack", "AppArchitecture",
    "AutomationArchitecture", "SmoothRuntime", "AntiStallPolicy",
)

# 内核名 -> (生产入口文件关键字, 开源对标)
KERNELS = {
    "UniversalAgentRunner": ("ShadowViewModel.kt", "Droidrun observe/act + ARTEMIS Flash + Mika stepGate"),
    "UniversalAgentLoop": ("UniversalAgentRunner.kt", "Droidrun Manager/Executor 单动作紧反馈"),
    "AgentLoopSentinel": ("UniversalAgentLoop.kt", "ApkClaw 4 轮 screenHash 死循环检测"),
    "ContextCompactor": ("UniversalAgentLoop.kt", "ARTEMIS Flash 历史压缩 / 1B token 预算"),
    "SafetyNet": ("UniversalAgentLoop.kt", "ARTEMIS Pro 动作前独立 Checker"),
    "GoalChecker": ("UniversalAgentRunner.kt", "ARTEMIS Checker 证据化验收 + fail-open 释放"),
    "AgentRunReplay": ("UniversalAgentRunner.kt", "Mika 每步可回放 + AppAgent 失败点复现"),
    "ToolContracts": ("ToolRegistry.kt", "PalmClaw ToolArgumentsValidator 结构化 recovery_hint"),
    "VoiceStreamBridge": ("ShadowViewModel.kt", "MobileClaw VoiceInput/TextToSpeech 流式首句"),
    "VoiceTurnGate": ("VoiceStreamBridge.kt", "PalmClaw SessionTurnCoordinator 会话互斥"),
    "SessionTurnCoordinator": ("VoiceTurnGate.kt", "PalmClaw 全局有界并发"),
    "UniversalExperienceLoop": ("UniversalAgentLoop.kt", "看屏理解 → 端侧决策 → 现学现记"),
    "DurableRunJournal": ("WorkflowEngine.kt", "OpenClaw Memory / Mika 运行账本"),
    "ExecutionGateway": ("WorkflowEngine.kt", "OpenClaw Gateway 统一准入"),
    "ToolRegistry": ("ShadowViewModel.kt", "OpenClaw Skills / Eta 按域工具目录"),
}

# 已在真机上跑通的开源/黑科技能力 -> 我方落地文件（相对 MAIN）
OSS_PARITY = {
    "OpenClaw Gateway 统一准入": "runtime/ExecutionGateway.kt",
    "OpenClaw Skills 能力注册": "core/CapabilityRegistry.kt",
    "OpenClaw Memory / 长期记忆": "omni/DurableRunJournal.kt",
    "OpenClaw Cron/Hooks 定时任务": "core/BackgroundJobs.kt",
    "Droidrun 单动作紧反馈闭环": "runtime/UniversalAgentRunner.kt",
    "ARTEMIS Flash 反应式循环": "runtime/UniversalAgentLoop.kt",
    "ARTEMIS Pro 动作前 Safety Net": "omni/SafetyNet.kt",
    "ARTEMIS Checker 验证闭环": "runtime/GoalChecker.kt",
    "ARTEMIS Checker fail-open 释放决策": "runtime/GoalChecker.kt",
    "ARTEMIS XML-first 三路定位": "automation/AccessibilityBridge.kt",
    "Mika 每步可回放": "runtime/AgentRunReplay.kt",
    "Mika stepGate 推理超时": "runtime/UniversalExperienceLoop.kt",
    "Mika TaskGate 暂停继续与无人值守超时": "runtime/AgentLoopSentinel.kt",
    "MobileClaw 按HTTP状态分类重试": "data/RetryPolicy.kt",
    "Eta AppFunctions 系统级能力": "core/CapabilityRegistry.kt",
    "Eta 运行时自裁决策略": "core/AntiStallPolicy.kt",
    "Operit ToolPkg / 工具市场": "automation/ToolRegistry.kt",
    "Operit 可视化工作流": "workflow/WorkflowEngine.kt",
    "Operit GGUF 端侧推理": "dialog/NativeBrainRuntime.kt",
    "ApkClaw 死循环检测": "runtime/AgentLoopSentinel.kt",
    "ApkClaw 保护最近3轮的历史压缩": "runtime/ContextCompactor.kt",
    "ApkClaw UI 树压缩": "automation/AccessibilityBridge.kt",
    "MobileClaw 端侧 LiteRT-LM 等价物": "app/src/main/cpp/shadow_llama/gguf_file.c",
    "MobileClaw 语音部分结果先上屏": "voice/VoiceStreamBridge.kt",
    "MobileClaw 斜杠命令 / 技能": "automation/SkillRecorder.kt",
    "PalmClaw 会话互斥 + 有界并发": "voice/VoiceTurnGate.kt",
    "PalmClaw 结构化工具错误": "automation/ToolContracts.kt",
    "PalmClaw AlwaysOn 恢复": "runtime/TaskQueue.kt",
    "AppAgent 探索/部署期复用": "runtime/UniversalAgentLoop.kt",
    "Android 官方 UI/Domain/Data 分层": "core/AppArchitecture.kt",
    "Android AppFunctions 能力协商": "core/CapabilityRegistry.kt",
    "llama.cpp / GGUF fd mmap 零拷贝": "app/src/main/cpp/shadow_llama/gguf_file.c",
    "FTS5 端侧检索增强记忆": "data/SystemMirror.kt",
    "ML Kit / 传统 CV 端侧 OCR": "vision/VisionHub.kt",
    "Operit 工具权限三档（我方五档审批）": "omni/ApprovalPolicy.kt",
    "Operit / Eta 角色卡与授权帽": "security/FiveHats.kt",
    "OpenClaw 技能市场 / 技能挖掘与导入导出": "skill/SkillMiner.kt",
    "Mika / OpenClaw 多智能体并行编排": "swarm/SwarmCoordinator.kt",
    "Eta / AppAgent 本地编码智能体": "codegen/LocalCodeSmith.kt",
    "Operit ToolPkg / dsh-Go 本地插件包市场": "automation/LocalPluginMarket.kt",
    "Eta Android 16 AppFunctions 能力协商桥接": "core/AppFunctionsBridge.kt",
    "MobileClaw LiteRT-LM 端侧 delegate 能力探测": "vision/LocalDelegateProbe.kt",
    "ARTEMIS 无障碍服务不被系统抑制标志": "automation/ShadowAccessibilityService.kt",
}


def is_contract(path: Path) -> bool:
    name = path.name
    return any(h in name for h in CONTRACT_HINTS)


def main() -> int:
    files = [p for d in module_main_dirs() for p in d.rglob("*.kt")]
    contents = {p: p.read_text(encoding="utf-8", errors="ignore") for p in files}
    problems = []

    print("=== 1. 活代码门禁（内核必须被生产入口调用）===")
    print(f"{'内核':<26} {'生产引用':<6} {'入口命中':<8} 开源对标")
    for kernel, (entry, anchor) in KERNELS.items():
        own = MAIN / f"{kernel}.kt"
        refs = []
        for p, s in contents.items():
            if p.name == f"{kernel}.kt":
                continue
            if is_contract(p):
                continue
            if re.search(r"\b" + re.escape(kernel) + r"\b", s):
                refs.append(p.name)
        entry_hit = any(entry == r or entry in r for r in refs)
        ok = len(refs) > 0 and entry_hit
        print(f"{kernel:<26} {len(refs):<6} {'OK' if entry_hit else 'MISS':<8} {anchor}")
        if not ok:
            problems.append(f"内核 {kernel} 未在生产入口 {entry} 调用（引用点：{refs or '无'}）")

    print("\n=== 2. 开源/黑科技能力对标（手机上已跑通的能力须有我方落点）===")
    print(f"{'开源/黑科技能力':<42} 我方落点")
    for anchor, rel in OSS_PARITY.items():
        p = resolve_in_modules(rel)
        if p is None:
            p = ROOT / "app/src/main/java/com/shadow/allthings" / rel
        if not p.exists():
            p = ROOT / rel
        ok = p.exists()
        print(f"{anchor:<42} {rel if ok else '缺失: ' + rel}")
        if not ok:
            problems.append(f"开源能力「{anchor}」缺少落地文件 {rel}")

    print(f"\n源码文件 {len(files)} 个｜活代码内核 {len(KERNELS)} 个｜开源能力锚点 {len(OSS_PARITY)} 条")
    if problems:
        print("\n=== 门禁失败 ===")
        for x in problems:
            print(" -", x)
        return 1
    print("=== 门禁通过：全部内核有生产调用点，全部开源能力有落地文件 ===")
    return 0


if __name__ == "__main__":
    sys.exit(main())
