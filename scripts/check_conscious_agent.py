#!/usr/bin/env python3
"""影子意识本体（意识页顶部 30% 图纸）「既说又做」活链静态门禁。

用户硬要求：我叫它干什么就动手操作，说话也是它说的，做事也是它做。
对应开源：MobileClaw VoiceInput/TextToSpeech + PalmClaw ChatScreen 会话互斥 +
          Droidrun observe/act + ARTEMIS Pro Checker + Kiwix/Firefox Focus 单一状态条。

本门禁逐环节核对生产源码，任何一环被换成静态贴图、假台词、假动作或独立装饰组件，
直接非零退出，CI 不放过。
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from _shadow_roots import main_roots
MAIN = main_roots()  # 批次 F2：多模块源码根


def read(rel: str) -> str:
    return (MAIN / rel).read_text(encoding="utf-8")


def block(text: str, start: str, end: str) -> str:
    i = text.find(start)
    j = text.find(end, i + 1) if i >= 0 else -1
    assert i >= 0, f"源码缺少片段 {start}"
    return text[i:j if j > i else len(text)]


def main() -> int:
    issues = []
    frame = read("ui/components/MinimalPageFrame.kt")
    vm = read("ui/ShadowViewModel.kt")
    subject = read("ui/SubjectRoute.kt") + "\n" + (
        ROOT / "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt"
    ).read_text(encoding="utf-8")
    wiring = read("core/LiveWiringContract.kt")
    identity = read("core/ConsciousnessIdentity.kt")
    runner = read("runtime/UniversalAgentRunner.kt")

    # 1) 图纸仍在意识页顶部 30%，且原样展示不裁切不变形
    for token in ("val bannerHeight = maxHeight * 0.3f", "R.drawable.shadow_consciousness",
                  "ContentScale.Fit", "height(bannerHeight)"):
        if token not in frame:
            issues.append(f"30% 图纸缺失锚点：{token}")

    # 2) 我叫它干什么：轻触图纸 → 语音指令 → 与输入框同一条 send() 链
    if "vm.onConsciousnessTap()" not in frame:
        issues.append("图纸点击未绑定本体语音指令入口")
    if not re.search(r"fun onConsciousnessTap\(\)\s*=\s*toggleListening\(\)", vm):
        issues.append("onConsciousnessTap 未复用真实语音入口 toggleListening")
    toggle = block(vm, "fun toggleListening()", "fun speakLast()")
    for token in ("VoiceStreamBridge.beginTurn()", "appRuntime.asr.startListening()", "voiceListening = nativeOk || systemOk"):
        if token not in toggle:
            issues.append(f"语音指令入口缺少真启动：{token}")
    accept = block(vm, "fun acceptVoiceText(", "fun toggleListening()")
    for token in ("VoiceStreamBridge.onUserFinal(text)", "send(text)"):
        if token not in accept:
            issues.append(f"语音识别结果未走同一条 send 链：{token}")

    # 3) 说话也是它说的：发声原话与状态条同源，不另写台词
    speak = block(vm, "private fun speakAsDigital(", "// ---------- 数字生命 · 35 张能力卡")
    for token in ("VoiceStreamBridge.speak(speakable)", "lastSpokenLine = speakable", "digitalSpeaking = true"):
        if token not in speak:
            issues.append(f"本主体发声链缺失：{token}")
    for token in ("val consciousnessCommand: String", "val consciousnessAction: String", "lastSpokenLine"):
        if token not in vm:
            issues.append(f"ViewModel 缺少本体状态真源：{token}")

    # 4) 做事也是它做：真实通用闭环 + 无障碍动作，且与语音共享会话互斥门
    run_call = vm.find("UniversalAgentRunner.run(")
    if run_call < 0:
        issues.append("缺少通用执行闭环调用")
    else:
        window = vm[run_call - 400:run_call + 400]
        if "VoiceStreamBridge.gate" not in window:
            issues.append("动手与说话未共享 VoiceStreamBridge.gate 回合互斥")
    for token in ("UniversalAgentLoop", "AgentRunReplay", "GoalChecker", "observe("):
        if token not in runner:
            issues.append(f"通用执行闭环缺少真实动作内核：{token}")

    # 5) 顶部 30% 内的状态条只读真源，平面近黑、无动画/渐变/三维视口
    if "ConsciousnessTurnStrip(vm" not in frame:
        issues.append("30% 图纸内缺少本体回合状态条")
    for token in ("vm.digitalPhase.label", "vm.consciousnessCommand", "vm.lastSpokenLine",
                  "vm.consciousnessAction", "vm.voiceListening"):
        if token not in frame:
            issues.append(f"状态条未读唯一权威真源：{token}")
    stage = block(frame, "if (page == Page.SUBJECT)", "Column(modifier = Modifier.padding(horizontal = 16.dp")
    for bad in ("Brush.", "rememberInfiniteTransition", "Spatial3DView(", "infiniteRepeatable",
                "3D", "机甲", "全息", "渐变"):
        if bad in stage:
            issues.append(f"30% 本体舞台出现非极简平面绘制：{bad}")

    # 6) 意识页内容区不再重复占 30%，图纸是唯一顶部 30% 主体
    for bad in ("weight(if (imeVisible) 0.12f else 0.30f)", "weight(0.70f)"):
        if bad in subject:
            issues.append(f"意识页重复占用 30% 高度：{bad}")

    # 7) 契约接入运行期自检与静态门禁
    if "ConsciousnessIdentity.verify()" not in wiring:
        issues.append("本体契约未接入 LiveWiringContract 自检链")
    if "object ConsciousnessIdentity" not in identity or "val links: List<Link>" not in identity:
        issues.append("本体五环节契约缺失")
    if "ConsciousnessTurnStrip" not in identity:
        issues.append("契约未登记状态条环节")

    print("=== 影子意识本体：我叫它干什么 → 它开口 → 它动手 ===")
    print("环节                 生产入口                                              开源对标")
    for name, entry, anchor in re.findall(
        r'Link\("([^"]+)",\s*"([^"]+)",\s*"([^"]+)"\)', identity
    ):
        print(f"{name:<10} {entry[:60]:<60} {anchor}")
    print("图纸占顶部 30%｜状态条真源 4 行｜语音与执行共享互斥门｜七组静态核对")
    if issues:
        print("\n门禁失败：")
        for i in issues:
            print(" -", i)
        return 1
    print("门禁通过：顶部 30% 图纸是同一主体，下指令/开口/动手同源，无贴图假台词假动作")
    return 0


if __name__ == "__main__":
    sys.exit(main())
