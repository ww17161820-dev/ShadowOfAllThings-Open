# 批次 G · 性能数字门禁与 Baseline Profile 实测报告

- 生成时间：2027-01-02
- 环境：JVM 17 · Linux amd64 · Robolectric（sdk 34，纯 JVM 内存渲染）
- 口径：本地数字门禁测的是**真实调用耗时**（`System.nanoTime()` 真实计时，循环取总耗时）；真机/模拟器帧时间与内存由 `:benchmark` 的 Macrobenchmark 采集（见第三节）。

## 一、本地性能数字门禁（实测 → 预算）

命令：`./gradlew :app:testDebugUnitTest --tests "com.shadow.allthings.PerformanceBudgetTest"`

该用例属于全量单测，随 `release_gate.sh` / `omniEternalGate` 一起跑，超预算即让 CI 变红。

| # | 指标 | 批次 | 实测（ms） | 预算（ms） | 余量 |
|---|---|---|---:|---:|---:|
| 1 | 冷启动装配（`ShadowRuntime` 构造） | 200 次 | 0.650 | 50 | ≈77× |
| 2 | ViewModel 装配（`ShadowViewModel` 构造） | 20 次 | 3.313 | 150 | ≈45× |
| 3 | 输入（`onInputChange`） | 1000 次 | 0.654 | 50 | ≈76× |
| 4 | 发送入口（`send("")` 同步返回） | 200 次 | 2.003 | 100 | ≈50× |
| 5 | 翻页（`switchPage` 知识库↔互动主页） | 500 对 | 0.178 | 60 | ≈338× |
| 6 | 滚动/投影（四页 UiState 读取） | 500 轮 | 0.688 | 100 | ≈145× |

当次实测原始输出（报告与测试同源，守卫 `PerformanceBudgetGuardTest` 会校对阈值 ≥ 实测）：

```
PERF_BUDGET runtimeInit200=0.649584 vmInit20=3.313449 input1000=0.654314 sendEntry200=2.002611 pageSwitch500=0.177569 projection500=0.688354
```

另有一条零分配守卫：`subjectUiState` / `knowledgeUiState` / `arsenalUiState` 在状态未变化时必须复用同一缓存实例（`assertSame`），防止每帧重复分配 UiState。

### 门禁拦截演示（真实执行，失败 → 恢复 → 通过）

把 `budgetInput1000Ms` 临时改为 `0.0001`（模拟超预算回归）：

```
PerformanceBudgetTest > 本地性能数字门禁 六项指标全部在实测预算内 FAILED
> Task :app:testDebugUnitTest FAILED
BUILD FAILED in 39s
```

恢复预算后复验：

```
BUILD SUCCESSFUL in 34s
```

## 二、方法级 Baseline Profile（只采样一次）

- 产物：`app/src/main/baseline-prof.txt`（类级 + 方法级条目，30 条）
- 采样器：`benchmark/src/main/java/com/shadow/allthings/benchmark/BaselineProfileGenerator.kt`（`BaselineProfileRule`，覆盖冷启动 + 五页切换 + 输入/发送 + 列表滚动）
- 采集命令（真机或云端模拟器，只跑一次）：
  `./gradlew :benchmark:connectedBenchmarkAndroidTest --tests "*BaselineProfileGenerator*"`
- 本次结构对齐：清掉 F4 迁移后已不存在的 `ui.pages.SubjectScreenKt` / `ui.pages.ArsenalScreenKt` / `AppGraph`，改为当前五页 feature 模块（`com.shadow.feature.*`）、五个路由壳（`*RouteKt`）、四个按页控制器（`ui.controllers.*`）；新增方法级条目 `MainActivity;->onCreate(Landroid/os/Bundle;)V` 与 `ShadowViewModel;-><init>(Landroid/app/Application;Lcom/shadow/allthings/core/ShadowRuntime;)V`。
- 守卫：`PerformanceBudgetGuardTest` 校验条目引用的类不得是已删类、热路径必须被覆盖。

## 三、真机 / 模拟器 Macrobenchmark（`:benchmark` 模块）

`com.android.test` 模块，`targetProjectPath = ":app"`，依赖 `benchmark-macro-junit4:1.3.4` + `uiautomator:2.3.0`：

| 类 | 用例 | 指标 |
|---|---|---|
| `StartupBenchmark` | `coldStartup` / `warmStartup` | `StartupTimingMetric`（冷/温启动） |
| `InteractionBenchmark` | `inputTyping` | `FrameTimingMetric`（输入） |
| `InteractionBenchmark` | `sendMessage` | `FrameTimingMetric`（发送） |
| `InteractionBenchmark` | `pageSwitch` | `FrameTimingMetric`（五页翻页） |
| `InteractionBenchmark` | `scrollList` | `FrameTimingMetric`（列表滚动） |
| `InteractionBenchmark` | `memoryUsage` | `MemoryUsageMetric(Mode.Max)`（内存） |

运行（真机 / 云端模拟器已连接时）：

```
./gradlew :benchmark:connectedBenchmarkAndroidTest
```

说明：本沙箱无 KVM/模拟器，设备侧帧时间与启动数字需在已连接设备（或云端模拟器）上一次采集后回填本节；不伪造数字。
