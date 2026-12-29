# 万物之影（ShadowOfAllThings）v2.0.2-ultra 盲测审计报告

> 视角：独立红队安全总监 + 世界 500 强科技巨头首席架构师（首次接触，不参考任何历史结论）
> 对象：`ww17161820-dev/ShadowOfAllThings-Open` @ `36d874a676eba51327d63e3e2d7e7dfd69486f0e`（main，未改代码）
> APK：`ShadowOfAllThings-2.0.2-ultra-arm64.apk`（1,046,464,886 B，versionCode 20002）
> APK SHA-256：`7870b4998590179843c2c83c3ac8949e744f9835204b448303c77b85b4dbd4e0`
> 方法：222 个 Kotlin 源文件白盒审计；Python 沙箱本地复现测试；APK 解包（ZIP/ELF/签名块/镜像 SQLite 实查）；`unzip -tq` 完整性通过。

---

## 0. 总评分与真实坐标

| 核心维度 | 评分/10 | 结论 |
|---|---|---|
| 架构与全局状态真实度 | **7.0** | 单一写锁与真实读数已落地，但默认常量仍“首帧假满血”，错误态不可自愈，页面仍有双源 |
| 业务功能广度与闭环完整度 | **8.0** | 端侧 Agent 广度罕见；自动化、PBD、跨端、MCP/A2A 均真实接线 |
| 安全防线（网关/高危/沙箱/网络） | **5.5** | 语义识别大幅进步，但 **Python 沙箱可逃逸（已实测）**、多条脚本路径未过网关、重定向绕过未全清 |
| 隐私脱敏与数据保护 | **7.5** | API Key/Bearer/车牌/微信/QQ 已覆盖，字段仍缺 AWS/sk-ant 等若干形态 |
| 原生兼容/包体/稳定性 | **7.5** | 16KB 对齐 32/32；签名链连续；但 1.16GB 升级后全量哈希、安装占用 ~2.3GB、dex 53MB 未裁剪 |
| **综合** | **6.9** | **Tier 2.5+：成熟度很高的极客级端侧 Agent 工作台，尚未达到一线大厂“可无障碍发布”生产门槛** |

**对标结论（Apple/Google/OpenAI/Anthropic/Samsung/华为/字节/腾讯/UiPath 等）**
- 强于多数开源个人 Agent 项目：单一执行网关、ExecutionContext 审计、PBD、跨端、MCP/A2A、16KB 对齐、Baseline Profile、55+ 单测。
- 弱于一线大厂生产基线：**沙箱隔离强度不足（安全底线）**、策略执行不闭合（多处未过网关）、状态默认值与错误态设计不严谨、包体治理缺失、无 v3 签名/rotation。
- 一句话：**“能力像一线产品，安全与收口像优秀个人作品”**。

---

## 1. 全局状态同步真实度（逐页 + 数据流）

### 1.1 已做对的
- `GlobalUiActions.writeCounts` 使用单一 `Mutex` 串行化写（`GlobalUiActions.kt:20-37`），消除了双写竞态。
- `StatsController.merge` 删除了 `maxOf(..., BASE_*)` 造假逻辑（`StatsController.kt:21-36`），只透传真实读数。
- `ShadowViewModel.refreshCatalogStats` 只经 `GlobalUiActions.publishCatalog` 写权威源（`ShadowViewModel.kt:1586-1625`），不再直接 `reduce(Counts)`。
- `GlobalUiStateHub.Action.Counts` 真正归约真实数（`GlobalUiStateHub.kt:87-94`）。

### 1.2 仍存在的问题（带行号）
1. **首帧“假满血”默认值仍在（P1）**
   - `GlobalUiStateHub.kt:19-22` 常量 9581/588438/420000/14640；`State` 默认值直接引用它们（`:39-43`）。
   - `ShadowViewModel.kt:188-194`：`totalKnowledge=588438`、`totalChatbook=420000`、`totalSkills=9581`、`totalCareers=14640`。
   - `ShadowApp.kt:461`：镜像直挂失败时 `getOrDefault(588438)`。
   - 结果：首帧（LOADING/SYNCING）页面会渲染满血数字；StatController 声明“彻底删除硬编码基线”只是局部真，假象源自默认值，不是读数。
2. **ERROR 态不可自愈（P1 状态机缺陷）**
   - `GlobalUiStateHub.kt:92`：`Action.Counts` 仅在 `LOADING/SYNCING` 才转 `READY`；`:100` `Fail` → `ERROR`；`:93` 清 `error` 但不改 phase。
   - `GlobalUiActions.refresh()`（`:87-90`）直写 Counts，不先发 `Syncing`。因此一次瞬时失败进入 `ERROR` 后，后续任何刷新都无法恢复，页面永久提示“错误：”（空错误串）。
3. **页面仍有双源 / 局部旧缓存（P1）**
   - 意识页：`:129` `StatPill("技能卡", "${vm.skills.size} 张")` 与 `:251` `vm.hub.skillTotal` 同屏两口径。
   - 知识库：头部 `:103` 用 `hub.knowledgeTotal`，列表脚注 `:224` 仍用 `vm.kbLibraryTotal / vm.kbTotal`（ViewModel 自身字段）。
   - 职业卡：`ArsenalScreen.kt:1134` 用 `vm.careerTotal`，与 `hub.careerCount` 刷新节奏不同。
   - 浏览器/适配器：已接入 hub 头部（`BrowserScreen.kt:194-213`、`LinkScreen.kt:79-96`），但业务数据（tabs、devices）仍为本地/VM 态，属可接受，但“6 页面 100% 单一源”仍不成立。
4. **镜像读失败被“局部计数”掩盖**
   - `GlobalUiActions.kt:78-81`：`mirrorTotalFast()` 为 0 时回落到 `countOf(TROUBLESHOOTING)`（JSON 种子 1492），使 `state.empty` 为 false，不会进入 EMPTY/ERROR，用户看到 1492 而非“镜像不可用”。建议失败即 0 + 显式错误。

---

## 2. 无人值守自动化与执行闭环

### 2.1 已修好/真实的部分
- 事件总线真实接入：电量/时间/网络/通知/前台应用五路；TIME_TICK 已纳入路由并 55s 节流（`AutomationEventBridge.kt:21-24,45-52,63-73`）。
- SKIPPED 语义正确：条件不满足返回 `Status.SKIPPED`，Worker 返回 `Result.success()`（`WorkflowEngine.kt:37-45,64-71`；`AutomationWorker.kt:30-36`）。
- `time=` 条件可匹配 TIME_TICK：`AutomationEventBus.kt:96-98`。
- PBD `{{repeat:N}}` 已接通：`SkillBinder.kt:44-78`，`render` 先 `expandRepeat`（`:84`），`ActionChainExecutor.kt:204-207` 调用。
- `SkillForge.tournament` 已接线：`Dreamkeeper.kt:102`。
- 自主闭环失败步自身也进入补偿：`AutonomousLoop.kt:90-95`。

### 2.2 仍存在的断点/短板
1. **`time=HH:mm` 单独作为触发器永远不触发（P1）**
   - `TriggerSpec.parse("time=08:00")` → `schedule="time=08:00"`、`conditions=[]`（`TriggerSpec.kt:44-49`）。
   - `AutomationEventBus.satisfied` 在 `conditions.isEmpty()` 时直接 `return false`（`:71-72`）。
   - `AutomationEventRouter.routeTime` 却只按 `trigger.contains("time=")` 过滤（`AutomationWorker.kt:89-93`）→ 命中候选后 `satisfied=false`，永远不跑。只有写成 `manual|time=08:00` 这类带排程前缀的形式才生效。
   - 另：`c.value` 匹配 `event.detail.startsWith`，`8:00` vs `08:00` 会不匹配（`AutomationEventBus.kt:98` + `TriggerSpec.kt:88`）。
2. **规划异常不重试（P1）**：`AutonomousLoop.run` 在 `hooks.plan` 抛异常时 `getOrNull()` → `Plan(emptyList())` → `:60-62` 直接 `return Outcome(false)`，与“最多 3 轮重规划”不符。
3. **WAIT 死分支残留（P2）**：`ActionType.WAIT` 仍在 `actionTypes`（`WorkflowEngine.kt:47-53` 含 `:50`），`when { ActionType.WAIT -> Unit }`（`:170`）不可达；靠 `AccessibilityBridge` 兜底，但“Workflow 层 WAIT”逻辑名存实亡。
4. **补偿能力有限**：`ShadowApp.kt` 的 `compensate` 对文本输入/打开 URL/滑动手势不可逆；失败步补偿可能二次误操作（例如失败步是 `TAP_TEXT`，补偿映射 `BACK` 可能退出目标页）。属设计边界，需在 UI 明确“不可逆步不回滚”。
5. **WorkManager REPLACE 仍可能重启在途任务**：`AutomationWorker.kt:50-54`，事件密集时同一 workflow 会被替换重跑（可加节流/`KEEP`/`APPEND_OR_REPLACE` 依据语义）。

---

## 3. 安全防线与隐私

### 3.1 “3 类确认、其余绿灯”核验结论
**核心阀门实现比 2.0.1 健全，但尚未做到“全路径闭环”：**
- `HighRiskPolicy`（`security/HighRiskPolicy.kt`）已做：只读豁免（`:39-42,89`）、品牌剔除（`:45,84`）、金额/收款人组合（`:30-35,82-97`）、清库组合式（`:54,71-74`）、词表补全（`:48-53`）。
- `ExecutionGateway.decide/gate` 正确：外部 `remoteConfirmed` 无效（`ExecutionGateway.kt:53-65`）；`localConfirmed` 才放行（`:50-52`）。
- `RootScreen.kt:205-206,237-243` 高危确认与本机审批均走 `SecureGate`（指纹/密码）。
- `ShadowViewModel.kt:338-342,692-707` 审批令牌绑定“同一文本 + 90 秒”，消费后清空；`confirmPendingRisk`（`:293-321`）只认证后调用（UI 层由 SecureGate 守着）。`PlanStore` 摘要/风险/过期/一次性校验（`ExecutionRuntime.kt:65-84`）正确。
- MCP/A2A：常量时间 token、仅回环、已禁用 `?token=`（`A2aServer.kt:22,180-185`）；A2A 已改协程并发、移除 CORS `*`（`A2aServer.kt:88-105`，grep 计数 0）；MCP 高危审批改挂起，不再 `runBlocking` 占线程（`McpServer.kt:379-405`）。

### 3.2 P0 级安全/执行断裂（实测证据）

**P0-A｜Python 沙箱可逃逸（已本地复现，最高优先级）**
- 静态闸门：`ScriptGuard.kt:20-35,104-110` 未禁 `operator`、未禁 `str.format` 的动态属性访问。
- 运行时：`shadow_runtime.py:16-39` 仍为模块黑名单；`:123-136` 只检查 AST 里的 `ast.Attribute` 与 Name。
- 本地以同款 `run()` 实测（非理论推测）：
  - `"{0.__class__}".format(())` → `ok=True`，输出 `<class 'tuple'>`
  - `import operator; operator.attrgetter("__class__")(())` → `ok=True`
  - `operator.attrgetter("__subclasses__")(operator.attrgetter("__base__")(operator.attrgetter("__class__")(())) )` → `ok=True`，返回 **242 个子类**
- 影响：Chaquopy 与 App 同进程、同 UID；逃逸后可触达文件系统/网络/本机数据，且下面 P0-B 使 AI 生成脚本无需确认即可进沙箱。
- 修复：模块改白名单（仅 math/re/json/decimal/fractions/statistics/random/datetime/collections/itertools/string/unicodedata）；`DENIED_BUILTINS` 之外在 AST 层禁止 `str.format`/`format`/`operator.attrgetter`/`getattr` 等价调用；用 `sys.addaudithook` 运行时拦截 `object.getattr`/`sys._getframe`；更强方案是隔离进程/子解释器 + 关闭网络。

**P0-B｜“3 类确认”未覆盖所有 AI 生成脚本与跨端路径**
以下 `sandbox.run` 调用点没有 `HighRiskPolicy` / `ExecutionGateway` 门禁（grep 全量证据）：
- `ShadowViewModel.kt:1371`（蜂群 DAG 脚本节点，`runSwarm` → `handleDagNode`）
- `WorkflowEngine.kt:151`（CHAT 回复里的脚本）、`:216`（`executeGoal` 脚本；离线队列 `drainQueue` 的 `"goal"` 也走这里）
- `CrossDeviceSkillAdapter.kt:60-64`（`SHELL_PYTHON` 分支；`:82-93` 只给 `else` 分支加了 classify）
- `ShadowViewModel.kt:2330,2350,3905`（自学习/工具锻造/基准试跑脚本）
- `ToolRegistry.kt:234`（`runScript`；仅由 MCP 调用方按文本判定，工具自身无门禁）
- `ActionChainExecutor` 与 MCP/A2A 有正确门禁，但上述旁路让“全路径强制”声明不成立。
- 修复：封装唯一 `SandboxEntry.run(source, text, code, runtime, localApprover)` 强制先 `ExecutionGateway.decide`；把 `Source.DAG` 真正用起来（当前 `ExecutionGateway.Source.DAG` 枚举定义了但零调用）。

**P0-C｜重定向绕过“仅局域网明文”仍存在于多处原生连接**
- 已修：`WorkflowEngine.kt:340-351`、`FourStageQuest.kt:131-138`、`HatExecutor.kt:122-127` 使用逐跳校验/关闭跟随。
- 未修（仍在跟随 302 且只校验初始 URL）：
  - `CrossDeviceSkillAdapter.kt:70-78`（默认 follow；初始 `rejectionReason` 只在 `:71`）
  - `CrossDeviceSkillAdapter.kt:121-131`（远端 MCP URL 同上）
  - `CapabilityProbe.kt:253-258`（显式 `instanceFollowRedirects = true`）
  - `SkillWebFetcher.kt:142-146`（显式 `true`）
  - `LinkAdapter.kt:93-98`（显式 `true`）
  - `CloudSlot.kt:100-101`（默认 follow）
  - `HomeAssistantClient.kt:131-133`（默认 follow）
  - `ReleaseChecker.kt:101-102`（默认 follow）
  - `LanOnlyPolicy.kt:99-101` 的 `Dns` 覆写只是调用 `Dns.SYSTEM.lookup`，没有实际防重绑定（注释与实现不符）。
- 修复：抽 `LanOnlyPolicy.safeOpen(url, method)`：先 `resolveRedirects`，再 `instanceFollowRedirects=false`，统一替换所有 `openConnection()`；`install()` 保留 `networkInterceptor` 作为 OkHttp 兜底。

**P0-D｜3 类铁律仍有可复现的漏拦与误拦（真实路径）**
- 漏拦（`HighRiskPolicy.kt:22-35,82-97` 只认“转/付款/支付/充值/红包”等词根）：
  - `付100元`、`汇100元给张三`、`打100元给张三`（均含金额但动词不在 weakFundsActions；`汇`/`打`/`付` 单字未列）→ `isFundsTransfer=false`
  - 英文 `transfer 100 to Alice`、`pay 100 usd` → false
  - `删库`、`抹除数据库`（`clearCombo` 有“抹掉”，无“抹除”；“删库”无“数据/库”组合）→ false
  - `adb root`、`unsigned device`、`强接 adb`（`lowLevelWords` 仅中文离散词，`:55-58`）→ false
  - `未签名` 的英文/命令行包装可绕过。
- 误拦（同一实现）：
  - `把文件转给张三`（`转给` 强动作 + `给张三` 收款人正则）→ 误判为转账
  - `清空浏览器缓存数据`、`删除聊天数据`（`clearCombo` “清空/删除 + 0-8 字 + 数据” `:54`）→ 误判清库
  - `这个软件未签名怎么安装`（叙述句，无只读豁免）→ 误判未签名强接底层
- 修复：在现有规则上做“去噪/意图归一”：英文/单字动词补全；`clearCombo` 排除“缓存/聊天/临时/日志”等非库对象；`lowLevelWords` 增加“怎么/如何/教程/说明”豁免；并把 `isGreenLight` 纳入真实入口断言测试。

### 3.3 隐私/其他安全面
- `Redactor.kt:15-27` 新增 API Key（sk/ghp/...）、Bearer、车牌、微信、QQ，15 位身份证已补（`:11`）；残留缺口：`AKIA[0-9A-Z]{16}`、`sk-ant-…`、`api_key=`/`secret=` 裸键值、`JDBC` 连接串口令。建议补 `(?i)(api[_-]?key|secret|access[_-]?key)\s*[:=]\s*\S+`。
- `shadow_runtime.py` import 白名单未做；`operator` 导入可通过（已实测）。
- `A2aServer` 已无 CORS `*`、header-only token、协程并发；但任务表 `tasks` 无上限，长期运行存在内存增长风险（P2）；`clearTasksForTest` 仅测试用。建议 LRU/TTL 上限。
- `RootScreen.kt:132,136,175` / `SecureGate` 仍 fail-closed，无新问题。
- `LinkScreen` 未签名设备验证仍显式 `SecureGate`（需确认路径存在）；与新 `HighRiskPolicy` 词表不冲突。

---

## 4. APK 包体解包实测

### 4.1 证书与签名
- 签名方案：**仅 APK Signature Scheme v2**（签名块内 pair：`0x7109871a`、`0x504b4453` source、`0x42726577`）；无 v3/v3.1。`keytool -printcert -jarfile` 报 “Not a signed jar file” 属预期。
- 证书：自签（subject=issuer），`C=CN, ST=World, L=Earth, O=Shadow, OU=Shadow, CN=Shadow of All Things`，RSA-2048 + `sha384WithRSAEncryption`，有效期 `2026-12-22 → 2054-05-09`。
- SHA-256 指纹：`93:C8:E8:32:D6:66:9F:05:2A:97:79:24:8A:7A:91:B6:20:2D:A1:D7:3B:E9:9B:8D:CA:CB:FC:4F:44:20:EF:F8`
- 与 v2.0.1-ultra **同一证书**（指纹逐字一致）→ 覆盖升级链连续，无“换签导致无法升级/被劫持”风险。
- 证据：`APK Sig Block 42` 存在且区段长度自洽（12280=12280）。

### 4.2 原生库 16KB 页对齐
- `lib/arm64-v8a` 20 个 ELF + `assets/chaquopy/bootstrap-native/arm64-v8a` 12 个 ELF = **32 个 ELF，全部 PT_LOAD `p_align=16384`（16KB）→ 32/32 达标**。
- 覆盖 Vosk、OpenCV、MLKit OCR/Face、SQLCipher、Python3.12、Chaquopy、JNA、QuickJS、c++_shared 等。
- 所有 `.so` 在 APK 内为 deflate（`jniLibs.useLegacyPackaging=true`，`app/build.gradle.kts:93`），安装期解压到 `nativeLibraryDir`，不存在未压缩 zip 对齐问题。
- `libshadow_system_ro.so` 非 ELF，是 `SQLite format 3` 只读镜像；`keepDebugSymbols`（`:97`）对该文件无实际作用但无害。

### 4.3 只读镜像真实数据核验
- 镜像 SHA-256：`4c75436b…cef2cb`，**与 v2.0.1 完全相同**（逐字节一致，复用已解压副本核验）。
- 实测（非 manifest 宣称）：
  - `knowledge=588,438`（encyclopedia 465,381 / reality 98,208 / work 8,990 / programming 8,758 / game 4,965 / troubleshooting 1,492 / security 644）
  - `chatbook=420,000`，`skills=9,581`，`career_cards=14,640`
  - 与 `assets/system_mirror_manifest.json` 逐项一致；`meta_summary` 一致。
- 质量提示延续：`career_cards` 含大量模板生成 SOP（earlier sample：`[财务法务实务] 请详细解释以下名词…`）；“14,640 真实行业 SOP”应按“含模板/含实操”区分口径。

### 4.4 包体与稳定性隐患
- 安装占用：APK 1,046MB + 解压后 1.16GB 镜像 + 其他 libs (~70MB) + dex (~53MB) + assets (~160MB) ≈ **2.3–2.4GB**。
- DEX：4 个 dex（29.5/11.5/11.6/0.55 MB，合计 ~53.3MB），**`isMinifyEnabled=false`、`isShrinkResources=false`**（`build.gradle.kts:59-60`），无 R8 裁剪。
- 启动：`MainActivity` 首帧后 `Dispatchers.IO` 装配，正确；含 `assets/dexopt/baseline.prof`（1981B）+ `profileinstaller`，加分。
- **升级后首启仍对 1.16GB 做全量 SHA-256**：`SystemMirror.kt:604-656`（marker 校验字段含 versionCode/length/sha256），`UpgradeMaintenance.kt:57` 在版本变化时 `clearMarker` → 每次覆盖安装后首次启动需读 1.16GB 哈希，`AppGraph` 未 ready 前 UI 只能 SYNCING；中低端机可达十秒级。日常启动命中 marker 为毫秒级。
- 权限/导出组件：接入面广（无障碍、通知监听、Shizuku、录屏/悬浮窗、麦克风、蓝牙/网络/位置）；本次抽查 `ScreenCaptureService`/`GhostPipService`/工作流服务均 `exported=false`，`BootReceiver/NotificationBrainService/AssistantAccessibilityService` 有系统权限保护。无 `allowBackup` 开放。`network_security_config` base cleartext=true + 代码层 LanOnlyPolicy 兜底（策略依赖代码，非平台，见 P0-C）。

---

## 5. P0 清单（致命安全/执行断裂，按优先级）

| # | 问题 | 精确证据 | 修复处方 |
|---|---|---|---|
| **P0-1** | Python 沙箱可逃逸（已复现到 `__subclasses__`，242 子类） | `app/src/main/python/shadow_runtime.py:16-39,123-136`；`script/ScriptGuard.kt:20-35,104-110` | 模块改白名单；AST 禁 `format`/`operator.attrgetter`/`__` 字符串访问；加 `sys.addaudithook` 拦截反射；长期改隔离进程 |
| **P0-2** | 3 类确认未收口到全部脚本/跨端路径 | `ui/ShadowViewModel.kt:1371,2330,2350,3905`；`workflow/WorkflowEngine.kt:151,216`；`skill/CrossDeviceSkillAdapter.kt:60-64`；`automation/ToolRegistry.kt:234`；`runtime/ExecutionGateway.kt:15`（`Source.DAG` 零调用） | 建唯一 `SandboxEntry`，所有 `sandbox.run` 先 `ExecutionGateway.gate`；DAG 节点使用 `Source.DAG` |
| **P0-3** | 重定向绕过“仅局域网明文”仍存在于 8 处原生连接 | `skill/CrossDeviceSkillAdapter.kt:70-78,121-131`；`core/CapabilityProbe.kt:253-258`；`data/SkillWebFetcher.kt:142-146`；`link/LinkAdapter.kt:93-98`；`link/HomeAssistantClient.kt:131-133`；`llm/CloudSlot.kt:100-101`；`core/ReleaseChecker.kt:101-102` | 统一 `LanOnlyPolicy.safeOpen`（先 `resolveRedirects`，再 `instanceFollowRedirects=false`），替换全部 `openConnection()`；补单测 |
| **P0-4** | 3 类铁律仍有漏拦与误拦 | 漏拦：`security/HighRiskPolicy.kt:22-35,82-97`（`付100元`/`汇100元`/`打100元给张三`/英文）；`:54`（`删库`/`抹除数据库`）；`:55-58`（英文/命令行未签名）。误拦：`:54`（`清空浏览器缓存数据`/`删除聊天数据`）、`:33-35`（`把文件转给张三`）、`:65`（`未签名怎么装`） | 补单字动词与英文；`clearCombo` 排除缓存/聊天/临时对象；只读/教程句式豁免 lowLevel；把正反例加入回归单测 |

## 6. P1 清单（真机稳定与体验/架构短板）

| # | 问题 | 精确证据 | 修复建议 |
|---|---|---|---|
| P1-1 | 首帧假满血默认值 | `core/GlobalUiStateHub.kt:19-22,39-43`；`ui/ShadowViewModel.kt:188-194`；`core/ShadowApp.kt:461` | 默认全部 0；页面按 `phase` 显示“同步中”，不得渲染常量 |
| P1-2 | ERROR 态不可自愈 | `core/GlobalUiStateHub.kt:92-100`；`core/GlobalUiActions.kt:87-90` | `Action.Counts` 应从 ERROR→READY（或 refresh 先 Syncing）；补状态机单测 |
| P1-3 | 页面双源/旧缓存 | `ui/pages/SubjectScreen.kt:129 vs 251`；`KnowledgeScreen.kt:103 vs 224`；`ArsenalScreen.kt:1134` | 删除 VM 侧重复计数，统一读 hub |
| P1-4 | `time=HH:mm` 独立触发器不生效 + 8:00/08:00 格式坑 | `workflow/TriggerSpec.kt:44-49,86-89`；`bus/AutomationEventBus.kt:70-72,96-98`；`workflow/AutomationWorker.kt:89-93` | parse 时识别 `time=` 为其条件；`startWith` 前统一补零 |
| P1-5 | 规划异常不重试 | `runtime/AutonomousLoop.kt:52-54,60-62` | plan 失败记日志后 `continue` 到下一轮，而非直接 false |
| P1-6 | `{{role:...}}` 占位符仍无执行器展开 | `data/SkillForge.kt:183` vs `skill/SkillBinder.kt:20` | 同 `repeat` 机制处理 `role:`，或 `unresolved()` 识别并追问 |
| P1-7 | 升级后首启 1.16GB 全量哈希阻塞 | `data/SystemMirror.kt:604-656`；`core/UpgradeMaintenance.kt:57` | 后台校验 + 先开库；或分块校验并展示进度 |
| P1-8 | 包体 2.3GB、dex 53MB 未裁剪 | `app/build.gradle.kts:59-60,93,97` | 白名单后开启 R8 + shrinkResources；镜像改按需或分层下发 |
| P1-9 | WAIT 死代码分支 | `workflow/WorkflowEngine.kt:50,170` | 从 `actionTypes` 移除 WAIT 或删除死分支 |
| P1-10 | 事件风暴下 REPLACE 可能重跑在途工作流 | `workflow/AutomationWorker.kt:50-54` | 按业务语义改用 `KEEP`/加节流；记录运行中状态防重入 |
| P1-11 | 镜像读失败被局部计数掩盖 | `core/GlobalUiActions.kt:78-81` | 读失败显式 0 + ERROR，不回落局部种子 |
| P1-12 | 确认令牌在脚本分支“签发即消费” | `ui/ShadowViewModel.kt:304-310`；`runtime/ExecutionRuntime.kt:65-84` | 把 `consume` 放到真正执行前；保留 TTL 语义并补重放测试 |
| P1-13 | Redactor 仍缺部分凭证形态 | `core/Redactor.kt:15-27` | 补 `AKIA`、`sk-ant-`、`api_key/secret/access_key=` 键值 |
| P1-14 | A2A 任务表无上限 | `a2a/A2aServer.kt`（`tasks` map） | TTL/LRU 上限，防长跑内存增长 |

## 7. 复核为真的“加分项”
- 16KB 对齐 32/32；ZIP 完整性 `No errors`；签名证书与 v2.0.1 一致；镜像 sha 与 manifest、meta、实表四处一致。
- `AutomationWorker` SKIPPED 语义、`AutomationEventBridge` TIME_TICK 路由、`SkillBinder.expandRepeat`、`Dreamkeeper` 锦标赛、`AutonomousLoop` 失败步补偿、`StatsController` 去基线、`GlobalUiActions` 单写锁 – 均为真实修复。
- A2A 并发改协程、去 CORS、禁用 `?token=`；MCP 审批改挂起；`PlanStore` 摘要/过期/一次性校验；`Redactor` 扩展字段；新增 `Ultra2020Test` 等回归测试。
- `TransactionalExecutor` 逆序 undo（`ExecutionRuntime.kt:94-140+`）、`PlanStore` 防重放设计、`ExecutionGateway` 外部确认无效设计，均达到工程级规范。

---
*报告：/workspace/AUDIT_REPORT_v2.0.2-ultra_BLIND.md（本次审计未修改仓库代码）*
