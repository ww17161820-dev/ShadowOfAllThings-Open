#!/usr/bin/env python3
"""五页逐页对标 + 极简平面黑 静态门禁。

对标成熟开源统一做法（MobileClaw BottomNavItem + stringResource、Kiwix Library、
Firefox Focus 地址栏、Home Assistant 实体面板）：
  1. 一页 = 一个功能名词，名称唯一真源，架构/页框/底部导航同源；
  2. 页名与职责、开源对应物、必备能力锚点登记在 PageOpenSourceParity.kt；
  3. 呈现层近黑平面：无 3D 视口、无渐变、无扫描线、无装饰动画、无历史视觉语汇。
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
# 批次 F2：多模块源码根（app / core:* / feature:*），包名不变
sys.path.insert(0, str(Path(__file__).resolve().parent))
from _shadow_roots import main_roots
MAIN = main_roots()
UI = MAIN.sub("ui")

# 不参与渲染的历史兼容层（符号别名，留着供历史单测与既有引用，禁止再挂到页面）
COMPAT = {
    "ui/holo/HoloVisuals.kt",
    "ui/components/HudCockpit.kt",
    "ui/components/ApexMechaCore.kt",
    "ui/components/ApexStage.kt",
    "ui/components/CodeMechaIllustration.kt",
}
FORBIDDEN_TEXT = ["3D", "机甲", "全息", "座舱", "战甲", "装甲", "霓虹", "光阵", "流光", "透视投影"]
FORBIDDEN_CODE = ["Brush.", "rememberInfiniteTransition", "Spatial3DView(", "infiniteRepeatable", "drawTacticalSandbox"]
STR = re.compile(r'"(?:[^"\\]|\\.)*"')

def labels_from(path, pattern):
    return re.findall(pattern, path.read_text(encoding="utf-8"))

def main():
    issues = []
    vm = MAIN / "ui/ShadowViewModel.kt"
    block = re.search(r"enum class Page\(.*?\)\s*\{(.*?)\n\}", vm.read_text(encoding="utf-8"), re.S)
    ui_labels = re.findall(r'^\s*\w+\("([^"]+)"', block.group(1), re.M) if block else []
    parity = MAIN / "core/PageOpenSourceParity.kt"
    pt = parity.read_text(encoding="utf-8")
    parity_labels = re.findall(r'page = "([^"]+)"', pt)
    arch = (MAIN / "core/AppArchitecture.kt").read_text(encoding="utf-8")

    if len(ui_labels) != 5 or len(set(ui_labels)) != 5:
        issues.append(f"UI 五页名称不完整或重复：{ui_labels}")
    if parity_labels != ui_labels:
        issues.append(f"对标登记与 UI 名称不一致：{parity_labels} vs {ui_labels}")
    if "val pages: List<String> = PageOpenSourceParity.labels" not in arch:
        issues.append("架构五页清单未从对标真源派生")
    for label in ui_labels:
        if f'"{label}"' not in pt:
            issues.append(f"对标登记缺少页面 {label}")
    for anchor in ("ossProjects", "anchors", "carriers", "duty"):
        if pt.count(anchor) < 6:
            issues.append(f"对标登记字段 {anchor} 不完整")
    if "PageOpenSourceParity.verify()" not in arch:
        issues.append("架构自检未接入逐页对标门禁")

    # 底部导航与页框必须读同一份 Page.label
    root = (UI / "RootScreen.kt").read_text(encoding="utf-8")
    frame = (UI / "components/MinimalPageFrame.kt").read_text(encoding="utf-8")
    if "底部导航：${p.label}" not in root or "Page.entries.forEach" not in root:
        issues.append("底部导航未使用 Page.label 唯一真源")
    # 5.6.11 极简重构：页框不再重复标题，页面名唯一真源由底栏 Page.label 承载
    if "page: Page" not in frame or "Page.label" not in frame:
        issues.append("页框未沿用 Page.label 唯一真源")

    # 主题近黑
    theme = (UI / "theme/Theme.kt").read_text(encoding="utf-8")
    if "val ShadowVoid = Color(0xFF0B0C0E)" not in theme or "background = ShadowVoid" not in theme:
        issues.append("主题背景不是近黑纯色")
    if "STYLE = \"minimal-flat-dark\"" not in arch:
        issues.append("极简平面风格令牌缺失")

    live_files = sorted(p for p in UI.rglob("*.kt") if str(p.relative_to(ROOT).as_posix()).removeprefix(
        "app/src/main/java/com/shadow/allthings/") not in COMPAT)
    checked_text_lines = 0
    for p in live_files:
        rel = p.relative_to(ROOT).as_posix()
        s = p.read_text(encoding="utf-8")
        for code in FORBIDDEN_CODE:
            if code in s:
                issues.append(f"{rel} 仍有非极简绘制：{code}")
        for m in STR.finditer(s):
            lit = m.group(0)
            checked_text_lines += 1
            for term in FORBIDDEN_TEXT:
                if term in lit:
                    issues.append(f"{rel}:{s[:m.start()].count(chr(10)) + 1} 可见文案含历史视觉语汇「{term}」：{lit[:60]}")
                    break

    print(f"五页名称：{' / '.join(ui_labels)}")
    print(f"对标登记：{parity_labels}")
    print(f"活渲染文件 {len(live_files)} 个｜兼容层（不渲染）{len(COMPAT)} 个｜可见字符串 {checked_text_lines} 条")
    print(f"开源对标项目 {pt.count('ossProjects')} 处登记｜锚点字段 {pt.count('anchors')} 处｜载体字段 {pt.count('carriers')} 处")
    if issues:
        print("\n门禁失败：")
        for i in issues:
            print(" -", i)
        return 1
    print("门禁通过：五页功能名词唯一真源、逐页开源对标齐全、呈现层近黑平面无 3D/渐变/装饰动画")
    return 0

if __name__ == "__main__":
    sys.exit(main())
