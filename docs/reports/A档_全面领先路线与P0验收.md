# A 档：往「全面领先」走的第一步（不松任何硬规格）

> 用户拍板方向：**先做 A 档**。目标是补齐"能被外部验证"和"节点失明仍能动手"这两块，
> 全程不动纯单机、零云端大模型 API、原版 `gemma-3-1b-it`、1.28GB 只读权威镜像、
> 极简平面黑五页这些硬规格。

## 一、为什么是这三档

上一轮全球对比的结论：按"谁更聪明/生态更大"排进不了第一梯队，按"断网普通手机 +
端侧原版模型 + 只读权威知识 + 系统级类人操作 + 可验收闭环"这个窄口径找不到第二个成品。
瓶颈不在功能数量，而在三个可量化指标：**有没有公开成绩单、生态协议开不开放、模型智能上限**。

2026 年的关键事实是「离线 + 高成功率」已被证明可行：GUI-Owl-1.5-2B 在 AndroidWorld
67.9%、BlueLM-GUI 3B 激活参数 84.9%、AGI-0 端侧小模型 116/116。所以冲突的精确位置不是
"端侧必然笨"，而是硬规格里的「**原版 gemma-3-1b-it、零训练零微调**」——那些高分的全是
专为 GUI 训练/RL 过的模型。

| 档 | 要松什么 | 能拿到什么 |
|---|---|---|
| **A（本轮）** | 什么都不松 | 公开可复现成绩单、开放协议、纯视觉兜底、完整手势 |
| B | 只松「唯一权重」：允许挂载另一个本地 GGUF/LiteRT 引擎，原版 Gemma 仍默认权威 | 成功率可望进入 60~80% 区间，仍断网可用 |
| C | 松「零云端」或「零微调」 | 才谈得上正面比 Claude Cowork / Operator / OpenHands |

建议 A→B；C 等于推翻已立住的规格，不建议。

## 二、P0 落地（文件级）

### 1. 公开可复现离线能力基准

- `docs/bench/offline_tasks.json`：固定 20 项任务集，seed `20270101`，每项登记
  生产文件 + 源码锚点 + 归属门禁 + 可选单测。
- `scripts/offline_bench.py`：**真跑** 5 道门禁（记录退出码与耗时），逐项核对生产锚点
  与单测证据，产出 `docs/reports/bench-offline-capability.md`，成绩单不含时间戳、
  同一源码必然得到同一 sha256。
- 接入 `scripts/release_gate.sh` 的 `[1d/5]`，CI 走同一条命令。

**如实口径**：这是 **capability coverage（能力覆盖）** 基准，只回答"某项能力是否真有
生产实现、是否被门禁实跑通过、是否有单测证据"，**不是 AndroidWorld / MobiFlow 式的在线
任务成功率**，不得把达成率当成功率引用。在线成功率需另跑真机/云手机 `scripts/android_e2e.py`。

### 2. 纯视觉兜底接进主循环

- 新增 `vision/VisualAnchorFallback.kt`：复用既有端侧内核 `ScreenCaptureService.currentFrame()`
  （投屏连续帧）/ `VisionHub.captureOperationThumb(360)`（无障碍原生缩略帧）→
  `OcrEngine.recognizePixels` 文本块 + `FastScreenVisionEngine.analyzeBitmap` 图标指纹 →
  `toScreen()` 把取帧位图坐标**显式**换算成真机屏幕像素。
- 三级安全边界：低分（<0.78）不当锚点；只有 `nodeBlind`（整屏无障碍节点为空）且模型
  归一化坐标合法时才允许最后的坐标回落；任何一路无可靠命中就 `Plan.None`，如实"未点击"。
- `runtime/UniversalAgentRunner.kt` 的 `Decision.Tap` 失败分支接上
  `collect() → plan() → service.tap()`，`verify()` 纳入 `VisualAnchorFallback.verify()`。
- 新增门禁 `scripts/check_visual_fallback.py`（31 组锚点）与
  `app/src/test/java/com/shadow/allthings/vision/VisualAnchorFallbackTest.kt`（7 例）。

对标来源：AppAgent / Mobile-Agent-v3.5 的 Set-of-Mark 与纯视觉定位、AutoDroid 控件树压缩
路线的反面、droidVNC-NG + scrcpy 的坐标缩放反算。

## 三、验收结果

| 项 | 结果 |
|---|---|
| 五道静态门禁 | `check_page_parity` / `check_live_wiring` / `check_conscious_agent` / `check_operation_window` / `check_visual_fallback` 全 PASS |
| 离线能力基准 | **20/20**，成绩单 sha256 `cef40519861606f3a0d1d9b22711dc6977dfc49e05c7aaec41b0c83786cea679` |
| 门禁实跑耗时 | 23~1220ms，无纸面打勾 |
| 单测 | 见 `app/build/test-results/testDebugUnitTest/`，新增视觉回落 7 例 |

## 四、P1 / P2 待办（下一轮）

| 优先 | 事项 | 落点 |
|---|---|---|
| P1 | MCP 工具描述 / 技能 Markdown+YAML 导入导出 | `automation/ToolContracts.kt`、`runtime/AgentRunReplay.kt` |
| P1 | 1.28GB 只读镜像导出为可独立核验的 SQLite/ZIM 兼容格式与清单 | `data/SystemMirror.kt`、`core/AuthorityAnchorIndex.kt` |
| P2 | 小窗补滑动/长按/输入/返回，统一走 `ScreenMirrorMapping` | `ui/components/OperationMiniWindow.kt` |
| P2 | 活代码 34 锚点扩到含导入导出；`ScreenMirrorMappingTest` 扩到手势全覆盖 | `scripts/check_live_wiring.py`、测试 |

**做完 A 档再评估差距**：A 档不改变"1B 原版模型"的智能天花板，它改变的是
"有没有资格被外部拿去比"。真正拉开成功率差距的仍是 B 档那一格，需要用户点头才动。

## 五、可复现

```bash
python3 scripts/check_visual_fallback.py
python3 scripts/offline_bench.py
./scripts/release_gate.sh
```
