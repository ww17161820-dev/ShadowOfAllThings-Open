#!/usr/bin/env python3
"""操作小窗门禁：顶部 30% 图纸右下角的小窗 = 手机屏幕的实时镜像，点小窗即同步点真机。

用户硬要求：没有虚拟屏，就在应用里开一个小窗口；小窗里呈现整台手机的样子，
在小窗里点哪里（点点点、玩游戏），手机就同步响应，像人拿着手机点一样。

逐项核对生产源码（对标 scrcpy 控制通道 / droidVNC-NG 的屏幕流 + 输入注入）：
  1. 小窗挂在意识页顶部 30% 图纸区域右下角（92×68dp），平面近黑；
  2. 画面源 = ScreenCaptureService 的 MediaProjection 连续帧（currentFrame / isMirroring），
     约 120ms 刷新；未授权时如实提示「点此授权镜像」并能拉起 authorizeVision；
     它自己在做事时仍可回退 VisionHub.captureOperationThumb（无障碍缩略帧）；
  3. 小窗自身不创建 VirtualDisplay / MediaProjection / ImageReader（这些只在 ScreenCaptureService 里），
     不得引用 MultiDisplayController（后台隐藏虚拟屏）；
  4. 点击闭环：onSizeChanged 记录小窗尺寸 → detectTapGestures → vm.tapMirrorWindow →
     ScreenMirrorMapping.map 反算全屏像素（留黑区返回 null 不注入）→ 无障碍 service.tap 注入；
  5. ViewModel 未镜像先 authorizeVision、无障碍未连接如实提示、注入失败如实提示；
  6. 待机且未镜像时不取景；底部动作条读 operationWindowAction；
  7. 无动画/渐变/三维视口/历史视觉语汇。
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from _shadow_roots import main_roots
MAIN = main_roots()  # 批次 F2：多模块源码根


def strip_comments(src: str) -> str:
    """去掉 // 与 /* */ 注释后再做禁用词扫描，避免注释误报。"""
    src = re.sub(r"/\*.*?\*/", "", src, flags=re.S)
    return re.sub(r"//[^\n]*", "", src)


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
    window = read("ui/components/OperationMiniWindow.kt")
    vm = read("ui/ShadowViewModel.kt")
    vision = read("vision/VisionHub.kt")
    capture = read("vision/ScreenCaptureService.kt")
    mapping = read("core/ScreenMirrorMapping.kt")

    # 1) 小窗在意识页顶部 30% 图纸区域内，尺寸很小
    stage = block(frame, "if (page == Page.SUBJECT)", "Column(modifier = Modifier.padding(horizontal = 16.dp")
    if "val bannerHeight = maxHeight * 0.3f" not in frame:
        issues.append("意识页顶部 30% 高度锚点缺失")
    if "OperationMiniWindow(" not in stage:
        issues.append("30% 图纸区域未挂操作小窗")
    if "R.drawable.shadow_consciousness" not in stage:
        issues.append("30% 图纸本体缺失")
    if not re.search(r"size\(width = 92\.dp, height = 68\.dp\)", stage):
        issues.append("操作小窗尺寸不是很小（应 92×68dp）")
    if "Alignment.BottomEnd" not in stage:
        issues.append("操作小窗未固定在本体右下角")

    # 2) 画面源：MediaProjection 实时镜像流 + 未授权提示 + 活动期缩略帧回退
    if "ScreenCaptureService.isMirroring()" not in window:
        issues.append("小窗未检测屏幕镜像会话")
    if "ScreenCaptureService.currentFrame()" not in window:
        issues.append("小窗未读 MediaProjection 实时镜像帧")
    if "delay(120L)" not in window:
        issues.append("小窗实时镜像刷新节律缺失（应 120ms）")
    if "点此授权镜像" not in window:
        issues.append("未授权镜像时缺少如实提示「点此授权镜像」")
    if "VisionHub.captureOperationThumb(360)" not in window:
        issues.append("未授权镜像时缺少无障碍缩略帧回退")
    if "vm.operationWindowAction" not in window:
        issues.append("小窗动作条未读 operationWindowAction 真源")
    if "vm.operationWindowActive" not in window:
        issues.append("小窗回退缩略帧未按 operationWindowActive 控制")
    if "withContext(Dispatchers.IO)" not in window:
        issues.append("小窗缩略帧抓取未放到 IO 线程")
    thumb = block(vision, "fun captureOperationThumb(", "fun isCaptureReady()")
    if "AccessibilityBridge.captureBitmap(maxWidth)" not in thumb:
        issues.append("缩略帧未走无障碍原生截屏")
    if "readScreen(" in thumb or "OcrEngine." in thumb:
        issues.append("缩略帧不得触发 OCR/看屏全链路")

    # 3) 镜像帧仓库：连续帧 + 尺寸 + 伴生访问，不另起截图
    if "fun latestFrame(): Bitmap?" not in capture or "fun frameSize(): Pair<Int, Int>" not in capture:
        issues.append("ScreenCaptureService 未暴露实时帧/帧尺寸")
    for token in ("fun isMirroring(): Boolean", "fun currentFrame(): Bitmap?",
                  "fun currentFrameSize(): Pair<Int, Int>"):
        if token not in capture:
            issues.append(f"ScreenCaptureService 伴生入口缺失：{token}")
    if "latestCachedFrame = bmp" not in capture:
        issues.append("实时镜像帧未在 MediaProjection 帧回调里更新")

    # 4) 小窗自身不得创建隐藏虚拟屏；也不得引 MultiDisplayController
    window_code = strip_comments(window)
    for bad in ("VirtualDisplay", "MediaProjection", "ImageReader", "MultiDisplayController", "createVirtualDisplay"):
        if bad in window_code:
            issues.append(f"操作小窗自身不得创建虚拟屏/隐藏屏：{bad}")
        if bad in strip_comments(stage):
            issues.append(f"30% 本体区域不得使用隐藏虚拟屏能力：{bad}")

    # 5) 点击同步闭环：小窗坐标 → 映射 → 无障碍注入
    for token in ("detectTapGestures", "onSizeChanged", "vm.tapMirrorWindow(offset.x, offset.y, wPx, hPx)"):
        if token not in window:
            issues.append(f"小窗点击同步链缺失：{token}")
    tap = block(vm, "fun tapMirrorWindow(", "fun clearMirrorHint()")
    for token in ("ScreenCaptureService.isMirroring()", "authorizeVision()", "AccessibilityBridge.service()",
                  "ScreenCaptureService.currentFrameSize()", "ScreenMirrorMapping.map(windowW, windowH, fw, fh, px, py)",
                  "service.tap(mapped.first, mapped.second)"):
        if token not in tap:
            issues.append(f"ViewModel 小窗同步映射缺少：{token}")
    if "无障碍服务未连接" not in tap or "注入失败" not in tap:
        issues.append("小窗同步注入失败未如实反馈")
    if "if (service == null)" not in tap:
        issues.append("无障碍未连接时未提前返回")

    # 6) 坐标映射纯函数：等比缩放 + 居中留黑 + 越界返回 null
    for token in ("minOf(windowW / frameW, windowH / frameH)", "offsetX", "offsetY",
                  "if (fx < 0f || fy < 0f || fx > frameW || fy > frameH) return null"):
        if token not in mapping:
            issues.append(f"ScreenMirrorMapping 缺少映射规则：{token}")
    if "object ScreenMirrorMapping" not in mapping:
        issues.append("ScreenMirrorMapping 未定义")

    # 7) 待机不取景 + 平面近黑、无动画/渐变/三维视口、无禁用文案
    if "frame = null" not in window:
        issues.append("待机且未镜像时未清空取景")
    for bad in ("Brush.", "rememberInfiniteTransition", "Spatial3DView(", "infiniteRepeatable"):
        if bad in window:
            issues.append(f"操作小窗出现非极简绘制：{bad}")
    for lit in re.findall(r'"(?:[^"\\]|\\.)*"', window):
        for term in ("3D", "机甲", "全息", "座舱", "战甲", "装甲", "霓虹", "光阵", "流光", "透视投影", "渐变"):
            if term in lit:
                issues.append(f"操作小窗可见文案含历史视觉语汇「{term}」：{lit[:40]}")
                break
    if "Color(0xFF000000)" not in window:
        issues.append("操作小窗底色不是纯黑")

    print("=== 操作小窗（顶部 30% 本体右下角 · 手机屏幕实时镜像 + 点击同步） ===")
    print("位置 意识页顶部 30% 图纸区域右下角 · 92×68dp")
    print("画面 ScreenCaptureService.currentFrame()（MediaProjection 连续帧，120ms 刷新，整屏 Fit 显示）")
    print("点击 小窗坐标 → ScreenMirrorMapping.map 反算全屏像素 → AccessibilityBridge.service().tap 注入")
    print("未授权 提示「点此授权镜像」并拉起 authorizeVision；无障碍未连接/注入失败如实反馈")
    if issues:
        print("\n门禁失败：")
        for i in issues:
            print(" -", i)
        return 1
    print("门禁通过：小窗是整屏实时镜像，点哪里真机就点哪里；无隐藏虚拟屏、无假画面、无装饰动画")
    return 0


if __name__ == "__main__":
    sys.exit(main())
