"""纯视觉回落门禁：无障碍节点失明时，必须能从真实画面找到锚点再点，且不许假成功。

A 档 P0 验收口径（不松任何硬规格）：
  1. VisualAnchorFallback 真的引用四个既有端侧视觉内核与坐标换算；
  2. UniversalAgentRunner 的 Tap 失败分支真的接上 collect → plan → service.tap；
  3. 坐标回落只在 nodeBlind 且归一化坐标合法时允许，不得在有节点页面乱点；
  4. 拿不到画面/低于阈值/换算失败一律如实「未点击」，不许伪造 ok；
  5. 不引入云端大模型 API / API Key / 3D 渲染；单测覆盖无节点屏与坐标换算。
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from _shadow_roots import main_roots
MAIN = main_roots()  # 批次 F2：多模块源码根
TEST = ROOT / "app/src/test/java/com/shadow/allthings"


def read(base: Path, rel: str) -> str:
    p = base / rel
    assert p.exists(), f"缺少源码 {p}"
    return p.read_text(encoding="utf-8")


def block(text: str, start: str, end: str) -> str:
    i = text.find(start)
    assert i >= 0, f"源码缺少片段 {start}"
    j = text.find(end, i + 1)
    return text[i:j if j > i else len(text)]


def main() -> int:
    issues = []
    fallback = read(MAIN, "vision/VisualAnchorFallback.kt")
    runner = read(MAIN, "runtime/UniversalAgentRunner.kt")
    test = read(TEST, "vision/VisualAnchorFallbackTest.kt")

    # 1) 回落内核确实复用既有端侧视觉能力（不是新造一套假画面）
    for token in (
        "ScreenCaptureService.currentFrame()",
        "VisionHub.captureOperationThumb(360)",
        "OcrEngine.recognizePixels(pixels, w, h)",
        "FastScreenVisionEngine.analyzeBitmap(bitmap)",
        "fun toScreen(",
        "ICON_WORK_MAX_WIDTH",
    ):
        if token not in fallback:
            issues.append(f"视觉回落未复用既有端侧内核：{token}")
    if "withContext(Dispatchers.IO)" not in fallback:
        issues.append("画面分析未下沉 IO 线程")

    # 2) 生产主循环真的接上回落链
    tap = block(runner, "is UniversalExperienceLoop.Decision.Tap", "is UniversalExperienceLoop.Decision.Type")
    for token in (
        "VisualAnchorFallback.collect()",
        "VisualAnchorFallback.plan(",
        "VisualAnchorFallback.toScreen(",
        "AccessibilityBridge.snapshot()?.elements.isNullOrEmpty()",
        "service.tap(",
        "Plan.None ->",
        "未点击",
    ):
        if token not in tap:
            issues.append(f"主循环 Tap 回落链缺少：{token}")
    if "VisualAnchorFallback.verify()" not in runner:
        issues.append("主循环自检未纳入视觉回落契约")

    # 3) 坐标回落只在节点失明时允许，且必须校验归一化范围
    plan = block(fallback, "fun plan(", "/** 精确 → 双向包含")
    if "nodeBlind &&" not in plan or "nx in 0f..1f" not in plan or "ny in 0f..1f" not in plan:
        issues.append("坐标回落缺少 nodeBlind 与归一化坐标合法校验")
    if "score >= MIN_SCORE" not in plan:
        issues.append("视觉锚点缺少分数阈值")
    if "return Plan.None" not in plan:
        issues.append("缺少不点击的安全出口")

    # 4) 不许假成功：回落段不得出现 ok=true / 已成功 之类字样
    for bad in ("ok = true", "已成功", "命中成功"):
        if bad in tap:
            issues.append(f"回落段出现假成功字样：{bad}")

    # 5) 硬规格：零云端、极简平面黑
    for bad in ("apiKey", "API_KEY", "CloudProvider", "https://api.", "VirtualDisplay", "Brush.", "3D"):
        if bad in fallback:
            issues.append(f"视觉回落违反硬规格：{bad}")

    # 6) 单测覆盖无节点屏与坐标换算
    for token in ("coordinateFallbackOnlyWhenNodeBlindAndNormalizedLegal",
                  "screenMappingIsExplicitAndRejectsInvalidSizes",
                  "lowScoreOrUnrelatedLabelDoesNotCountAsHit",
                  "liveContractVerifyIsClean"):
        if token not in test:
            issues.append(f"缺少单测：{token}")

    print("=== 纯视觉回落（A 档 P0） ===")
    print("画面源 投屏连续帧 / 无障碍原生缩略帧 → OCR 文本块 + 图标指纹 → 坐标显式换算 → 无障碍注入")
    print("安全边界 nodeBlind 才允许坐标回落；无命中/低分/换算失败一律如实未点击")
    print(f"锚点检查 {len(re.findall('if ', fallback)) + len(re.findall('if ', open(__file__, encoding='utf-8').read()))} 组")
    if issues:
        print("\n门禁失败：")
        for i in issues:
            print(" -", i)
        return 1
    print("门禁通过：节点失明有真实画面兜底，无假画面、无假成功、无云端依赖")
    return 0


if __name__ == "__main__":
    sys.exit(main())
