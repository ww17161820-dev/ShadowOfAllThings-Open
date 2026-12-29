# 万物之影（ShadowOfAllThings）v2.0.1-ultra 全面审计报告

> 审计视角：首席架构师 + 红队安全审计官（冷酷、只认同实测证据）
> 审计时间：2026-12-25
> 仓库：`ww17161820-dev/ShadowOfAllThings-Open` @ `de49a51ab085e6adaf07e96d411feaf7ad9c12f8`（main，工作区干净，未改任何代码）
> 安装包：`ShadowOfAllThings-2.0.1-ultra-arm64.apk`（1,046,453,522 字节）
> APK SHA-256：`21343ed3e1c66489294db15987e05864552db1493b0009edf5636dda68697619`
> 审计方式：277 个 Kotlin 源文件逐模块代码审计 + APK 解包实测（ZIP 完整性、ELF 程序头、只读镜像 SQLite 实查计数与内容抽样）

---

## 0. 结论速览

| 维度 | 结论 | 评分（10 分制） |
|---|---|---|
| 1. GlobalUiStateHub 全局状态同步真实度 | **名义统一，实质未收口**；硬编码基线会伪造满血数字，6 页面仍有大量旁路/双源 | 4.5 / 10 |
| 2. 无人值守自动化与执行闭环 | 骨架真实存在，但有 4 处明确断点（TIME_TICK 空转、跳过即重试、`{{repeat}}` 未接通、台账/补偿过粗） | 6.0 / 10 |
| 3. 安全红线与隐私防漏 | 底座做对不少（fail-closed、常量时间、回环绑定、远程 confirm 无效），但**三类高危语义存在真实可绕过面 + 重定向绕过** | 6.0 / 10 |
| 4. 原生库兼容性与稳定性 | **16KB 页对齐 100% 达标（33/33 ELF，p_align=16384）**；ZIP 完整性通过；但 1.16GB 镜像带来首次/升级后冷启动全量哈希与 ~2.3GB 安装占用 | 7.5 / 10 |
| 5. 全球一线对标 | 高端极客向独立应用，非大厂消费级产品；工程素养亮点突出但集成一致性不足 | Tier 2.5 / 5 |

**P0（致命硬伤）7 项，P1（体验/架构短板）14 项**，见文末清单（均附文件与行号）。

---

## 1. 维度一：全局状态同步真实度（GlobalUiStateHub 核验）

### 1.1 架构声明 vs 现实
`GlobalUiStateHub`（`app/src/main/java/com/shadow/allthings/core/GlobalUiStateHub.kt`）确实是纯 Kotlin 唯一 `StateFlow`，`ShadowViewModel` 在 `init` 订阅它（`ShadowViewModel.kt:68,478-483`）。但**"六个页面 100% 只订阅唯一状态源"这一声明不成立**。

### 1.2 逐页核验结果

| 页面 | 文件 | 实际数据源 | 结论 |
|---|---|---|---|
| 意识 | `ui/pages/SubjectScreen.kt` | 混用：`vm.hub.*` + `vm.skills` / `vm.a11yReady` / `vm.network` / `vm.audits` / `vm.totalCapabilities` | **同页双源、自相矛盾** |
| 浏览器 | `ui/pages/BrowserScreen.kt` | **完全未接 hub**；`tabs/address/progress/panel` 全是 `remember` 本地态 + SharedPreferences（`BrowserScreen.kt:80-99,662-711`） | **未订阅唯一源** |
| 适配器（链路） | `ui/pages/LinkScreen.kt` | **完全未接 hub**；`vm.devices` / `vm.haEntities` / `vm.linkProbes`（`LinkScreen.kt:83,170,430-463`） | **未订阅唯一源** |
| 知识库 | `ui/pages/KnowledgeScreen.kt` | 总额用 `vm.hub.*`（113），但分类计数另起炉灶 | **旁路查询 + 双"全库"口径** |
| 武器库（技能卡/审计） | `ui/pages/ArsenalScreen.kt` | `vm.skills` / `vm.audits`；仅标题引用 `vm.hub.presetSkills`（231） | **局部旁路** |
| 职业卡 | `ArsenalScreen.kt` 内 `CareerPanel`（1121 起） | `vm.careerTotal`（1134, 2072），与 `hub.careerCount` 两套刷新节奏 | **双源 + 旧缓存** |

### 1.3 具体矛盾证据

1. **硬编码基线伪造满血计数（最严重）**
   - `ui/controllers/StatsController.kt:7-32` 定义 `BASE_KNOWLEDGE=588438`、`BASE_CHATBOOK=420000`、`BASE_SKILLS=9581`、`BASE_CAREERS=14640`；`merge()`（34-47）用 `maxOf(x, BASE_*)`，**读不到/读失败也会抬到满值**。
   - `ShadowViewModel.refreshCatalogStats()`（1556-1595）把这份被抬高的值写入 hub（1586-1594）。
   - 而 `GlobalUiActions.readCounts()`（52-62）宣称"读不到就返回 0，不编数"，`handshake()`（19-42）也按"真实读/降级为 0"语义写入同一个 hub。
   - **两个写者并发**（`ShadowViewModel.kt:538` 的 `refreshCatalogStats` 与 `:548` 的 `handshake` 同在 IO 协程启动），谁后写谁生效 → 同一 hub 出现"真实值 ↔ 伪造基线"竞态；这正是"状态自相矛盾"的根因。
2. **意识页同屏两套数字**
   - 顶部 StatPill：`技能卡 ${vm.skills.size} 张`（`SubjectScreen.kt:129`）
   - 下方看板：`vm.hub.skillTotal`（251-253，`presetSkills + selfSkills`）
   - 无障碍：顶部 `vm.hub.a11yLabel/a11yGranted`（124-125），看板 sub 却用 `vm.a11yReady`（260），调试区又用 `vm.hub.a11yGranted`（337）。
3. **知识库双"全库"口径**
   - 第 113 行：`全库口径：… ${vm.hub.knowledgeTotal}`
   - 第 234 行：`全库 ${vm.kbTotal} 条`（来自 ViewModel 另一条链路，`ShadowViewModel.kt:1550,1575`）
   - 分类条数由 `liveCounts` 本地 `LaunchedEffect` 直接查 `AppGraph.knowledge.countOf`（`KnowledgeScreen.kt:65-71`），完全绕过 hub。
4. **技能卡新增后自建计数不刷新**
   - `hub.selfSkills` 只在 `refreshCatalogStats()`/`GlobalUiActions.refresh()` 更新（`ShadowViewModel.kt:1586-1594`、`GlobalUiActions.kt:64-74`）。创建/锻造技能后（`shadowApp`/VM 内 `saveForged` 等）未触发 hub Counts，需等 onResume 或下次全量刷新 → 期间 `vm.skills` 已变、`hub.selfSkills` 还是旧值。
5. **职业卡巡逻刷新与 hub 脱节**
   - `CareerPanel` 用 `vm.careerTotal`（`ShadowViewModel.kt:2064,2072`），`hub.careerCount` 只在 `refreshCatalogStats` 更新（1586-1594）。新增自定义职业卡（`BrowserScreen` 入库 / `careers.saveCustom`）后，面板总数变了、hub 不变。
6. **hub 缺失维度**：能力卡数、学科数、网络、电量/内存、审计、无障碍"自检"等仍散落在 `ShadowViewModel` 数百个 `mutableStateOf` 中，hub 只覆盖 4 个计数 + a11y + task。

> 结论：维度 1 是**"局部真统一 + 大面积旁路"**，且存在"用基线造假满血 + 双写竞态"，不能对外宣称"唯一权威源 100% 落地"。

---

## 2. 维度二：无人值守自动化与执行闭环真实度

### 2.1 已真实接通的部分（先给公允结论）
- 事件桥接真实存在：`ShadowApp.kt:434-436` 启动 `AutomationEventBridge.start`。
- 五类事件源真实上报：电量/时间/网络（`AutomationEventBridge.kt:25-49`）、通知（`NotificationBrainService.kt:50`）、App 切换（`ShadowAccessibilityService.kt:94`）。
- 路由与调度：`AutomationEventRouter.route → AutomationWorker.enqueue → WorkManager → AppGraph.engine.runWorkflow`（`AutomationWorker.kt:18-82`）。
- 定时闹钟真实：保存工作流即 `AppGraph.alarms.schedule`（`ShadowViewModel.kt:2380`），开机/升级 `rescheduleAll`（`Receivers.kt:45-64`），执行前 `TriggerEvaluator` 真实复核条件（`TriggerEvaluator.kt:17-62`）。
- `SymbolicPlanner → ActionChainExecutor → UiWorldModel` 已接线（`ShadowApp.kt:193-275`、`ActionChainExecutor.kt:20-186`）。
- `SkillForge` 已用于 IME / 工具锻造 / PBD 演示合成（`ShadowImeService.kt:270`、`ToolRegistry.kt:261`、`ShadowViewModel.kt:2179,3801-3836`）。

### 2.2 明确断点（接口写了但没接通 / 兜底缺陷）

1. **TIME_TICK 空转（断点）**
   - `AutomationEventBridge.kt:55`：`if (event.kind != TIME_TICK) route(...)` → 时间事件被发射后**永不参与路由**（`emitTime` 仅在 `:39`）。若未来依赖 `TIME_TICK` 做分钟级触发，完全不生效；当前只剩 AlarmScheduler 承担定时。属于"半接线"或死信号。
2. **"条件跳过"被当成失败重试 3 次（闭环语义错）**
   - `WorkflowEngine.runWorkflow`（`:55-63`）条件不满足时返回 `Outcome(false, …)`；`AutomationWorker.doWork`（`:30`）只要 `outcome.ok == false` 就 `Result.retry()`，最多 3 次。→ 每天"跳过"会触发 3 次重试+告警噪音，且 `markRun` 被重复调用。
3. **PBD 循环骨架 `{{repeat:N}}` 未接通（P0）**
   - `SkillForge.synthesize`（`:130-144`）把连续重复折叠为 `target + "{{repeat:N}}"`。
   - `SkillBinder` 的占位符正则是 `\{\{(\w+)(?:=([^}]*))?\}\}`（`SkillBinder.kt:20`），`\w+` **不匹配冒号**；全仓库仅 `SkillForge.kt:139` 一处出现 `repeat:`，无任何执行器展开。→ 合成技能执行时 `target` 会带上字面量 `{{repeat:3}}`，必然点不中。
   - 同时 `SkillForge.tournament`（`:194-197`）**无任何调用方**（全局检索为 0）；"夜间回放锦标赛"实际由另一个类 `SkillTournament` + `Dreamkeeper` 实现（`Dreamkeeper.kt:84-97`）。文档把两者混为一谈。
4. **WAIT 分支死代码（行为漂移隐患）**
   - `WorkflowEngine.kt:42` 把 `ActionType.WAIT` 放进 `actionTypes` 集合，于是 `:96-110` 分支会把它并入动作组交给 `ActionChainExecutor`；`:147-154` 专门写好的 WAIT 限幅逻辑永远不可达。当前靠 `AccessibilityBridge.kt:556-558` 的 `coerceIn(0,30_000)` 兜底才没炸，但这是一处"看起来在限幅、其实没执行"的隐蔽断点。
5. **统一执行网关并未统一（架构谎言）**
   - `ExecutionGateway.kt:7-9` 声称"工作流、DAG、动作链、MCP、A2A 与本地对话全部经此收口"。
   - 实测全仓库仅 `ActionChainExecutor.kt:35` 一处调用 `ExecutionGateway`。MCP/A2A 各自直接 `HighRiskPolicy + LocalApprovalBroker`（`McpServer.kt:374-390`、`A2aServer.kt:201-212`）；工作流 `SCRIPT` 步走 `ScriptSandbox`（`WorkflowEngine.kt:120,137`）**完全没有高危语义门禁**；DAG 节点同理。→ "统一收口"名不副实，红线依赖调用方自觉。
6. **自主闭环回滚覆盖不足（逆序回滚漏步）**
   - `AutonomousLoop.rollback`（`:96-109`）只回滚 `executed`（`act` 返回 ok 的步）；**失败步自身**若已产生部分副作用不补偿（如点击跳转后后续失败）。
   - `ShadowApp.kt:259-268` 的 `compensate` 只映射 `OPEN_APP→HOME`、`TAP*/SWIPE→BACK`，`INPUT_TEXT`/`OPEN_URL`/`SWIPE` 里的 `SWIPE` 也没映射（`SWIPE` 不在 when 内），输入与跳转不可逆 → 与"逆序补偿回滚"宣传有差距。
   - `AutonomousLoop.run`（`:52-63`）规划异常被 `getOrNull()` 吞成空步，直接 `return Outcome(false)`，**不再重试**（与"最多 3 轮重规划"不符）。
7. **WorkflowEngine.http 的 302 重定向不校验（安全断点，详见维度三）**
   - `WorkflowEngine.kt:295-297` 只校验起始 URL；`:299` 用 `HttpURLConnection` 默认 `instanceFollowRedirects=true`，未调用 `LanOnlyPolicy.resolveRedirects`（`LanOnlyPolicy.kt:73-95` 写好了却只有 `FourStageQuest.kt:131` 在用）。
8. **`AutomationWorker` 并发替换**
   - `enqueueUniqueWork(..., REPLACE)`（`AutomationWorker.kt:44-48`）+ 事件风暴时，可能在执行中被替换重启，缺少节流/去抖。
9. **SymbolicPlanner 发送消息路径脆弱**
   - `SymbolicPlanner.kt:246-259` 硬编码 `TAP_TEXT("输入框")`、`TAP_TEXT("发送")`，postcondition 用 `msg.take(10)` 做 `ScreenContains`；在不同 App 文案不同时必然失败/误判，属于"规则覆盖不足"，但至少会诚实报失败，不谎报成功。
10. **`EventDispatcher` 队列无界**：`CoreRuntime.kt:231` `Channel.UNLIMITED` + `trySend`（`:257`），消费端若被阻塞会持续吃内存（当前消费很快，风险低）。

---

## 3. 维度三：安全红线与隐私防漏核验

### 3.1 做对的部分（必须肯定）
- 高危确认 fail-closed：`SecureGate.authenticate`（`SecureGate.kt:19-26`）无法认证直接 `false`，不降级放行。
- 远程调用铁律：MCP/A2A 的 `HighRiskPolicy.classify` 命中后一定走 `LocalApprovalBroker.request`，**远程 `confirm=true` 不被信任**（`ExecutionGateway.kt:53-61`、`McpServer.kt:374-390`、`A2aServer.kt:201-212`、`RootScreen.kt:214-248` 本机指纹确认）。
- 令牌鉴权：MCP/A2A 强制非空 token、定长常量时间比较（`McpServer.kt:280-289`、`A2aServer.kt:178-183`）、仅绑定 `127.0.0.1`（`McpServer.kt:81`、`A2aServer.kt:74-80`）。
- 脚本沙箱：静态闸门（`ScriptGuard.kt`）+ Rhino `ClassShutter{false}` + `initSafeStandardObjects`（`JsRuntime.kt:36-47`）+ QuickJS 超时/内存/步数 + Python 受限 builtins/步数/时间（`shadow_runtime.py:47-120`）。
- 网页注入隔离：`WebContentIsolator.wrapUntrusted/containsInjection/cleanForPrompt`（`CoreRuntime.kt:139-181`）已接入浏览器 AI 与四阶求知（`BrowserScreen.kt:140,151`、`ShadowViewModel.kt:745-746`）。
- WebView 加固：`allowFileAccess=false`、`allowContentAccess=false`、`MIXED_CONTENT_NEVER_ALLOW`（`BrowserScreen.kt:402-404`）。
- 备份关闭、加密库、Keystore、无 ATS 明文基线（`AndroidManifest.xml`、`network_security_config.xml` 由代码层 `LanOnlyPolicy` 兜底）。
- APK 为 v2+ 签名（存在 `APK Sig Block 42`）；`allowBackup=false`；`usesCleartextTraffic=false`（NSC base 覆写为 true 属设计取舍，见 3.3）。

### 3.2 可绕过面（红队结论）

1. **转账资金语义可绕过（P0）** — `security/HighRiskPolicy.kt:22-29,57-67`
   - `fundsActions` 需要连续词"转给/转账/转出/打款/提现…"。以下输入 **`classify()` 全部返回 null → 绿灯直放**：
     - `转100元给张三`（"转…给"中间被金额隔断，不匹配 `转给`）
     - `给张三转500块`、`发200红包`、`充值100元话费`（注意 `充值到` 才命中，`充值100`不命中）、`付款500元`（弱动作+金额+readOnly=false → 命中，但 `付500元` 不命中）
     - 英文 `transfer 500 to Zhang`、`pay 100 usd` 完全不命中。
   - 反向误杀：`查一下转账记录`、`打开转账设置` 因 strong 动作 `转账` 在 `:60-61` 立即 `return true`，**注释里承诺的"只读意图绿灯"未生效**（`:15,63-66` 的 readOnly 只在弱动作分支判断）。
2. **清空数据库语义可绕过（P0）** — `HighRiskPolicy.kt:30-33`
   - `clearWords` 未覆盖：`删除数据库`、`清空全部数据`、`清除数据`、`格式化数据库`、`drop database`、`delete all data`、`wipe database`。去空格/同义归一化缺失（`删 除 数 据 库` 也能过）。
3. **未签名强行接入底层：仅中文离散词匹配** — `HighRiskPolicy.kt:34-37`
   - 依赖 `未签名/签名校验失败/强行接入底层/绕过签名/…`；英文 `unsigned`、`adb root`、`su`、`绕过校验接入 adb` 不命中。UI 的 `LinkScreen.kt:519-525` 对"未签名设备验证"有显式 `requireAuth`，但语音/远程路径只靠词表。
4. **重定向绕过局域网明文策略（P0）** — `WorkflowEngine.kt:295-320`、`LanOnlyPolicy.kt:98-116`
   - `WorkflowEngine.http` 仅对初始 URL 做 `rejectionReason`，随后 `HttpURLConnection` 默认自动跟 302 → `http://192.168.x.x` 可 302 到 `http://公网`，绕过"仅私网明文"。
   - `LanOnlyPolicy.install` 是 OkHttp **application interceptor**（`addInterceptor`），不覆盖重定向后的每一跳，且未设 `followRedirects(false)` → 使用 `install` 的 OkHttp 客户端（SearchRouter/WebCollectors/CloudSlot/HaWebSocket 等）同样可被 302 带到公网 http。
   - 唯一安全的是显式 `instanceFollowRedirects=false`（`HatExecutor.kt:127`）或用 `resolveRedirects`（`FourStageQuest.kt:131`）。
5. **脚本沙箱逃逸面（P1，纵深不足）**
   - `shadow_runtime.py:16-24` `BLOCKED_MODULES` 未列 `traceback`、`types`、`linecache`、`functools`、`operator`、`warnings`、`base64`、`hashlib`、`secrets` 等；`DENIED_BUILTINS`（`:26-30`）未禁 `type`、`object`（`__build_class__` 因下划线前缀被过滤，但 `type` 可造类）；运行时对 `__class__`/`__base__`/`__subclasses__` 属性访问无拦截，**完全依赖 Kotlin 侧静态词表**。
   - `ScriptGuard.kt:104` 的 `pythonDenied` 用**未剥离注释/字符串**的 `lower` 判断（`:101-102` 的 `stripped` 只用于内省链）→ 注释里写 `import os` 也会误报；而 `:106` 内省表缺 `__base__`（有 `__bases__`）、`getattr` 靠运行时禁止。
   - Rhino 用 `ClassShutter{false}` + 安全标准库较稳；QuickJS 原生 `nativeEval` 有 50ms~10s、1MB~128MB 限幅（`QuickJsBridge.kt:47-66`），但原生侧内存/步数上限未在本仓库可验证（C++ 源码不在 `app/src/main/java` 审计范围，仅见 `app/src/main/cpp`）。
6. **投屏/截屏与局域网服务鉴权（部分合格，有 P1/P2）**
   - 截屏服务 `ScreenCaptureService` 未导出（manifest `exported=false`）✅；GhostPip 未导出 ✅。
   - A2A 服务 `serve()` 在 accept 线程里**同步单线程处理**（`A2aServer.kt:87-97`），一个慢连接即可阻塞所有请求（拒绝服务面）；响应带 `Access-Control-Allow-Origin: *`（`:343`，虽然需 token 且仅回环，仍属不必要放宽）；`?token=` 进 URL 有日志/历史泄露面（`:121-122,173`）。
   - MCP `callTool` 在 6 线程池里 `runBlocking` 等 30s 本机确认（`McpServer.kt:377-379` + `LocalApprovalBroker.kt:35`）→ 6 个并发高危请求即可打满线程池（本地 DoS）。
7. **脱敏覆盖缺口（P1）** — `core/Redactor.kt:8-14`
   - 未覆盖：API Key/Token 形态（`sk-…`、`ghp_…`、`AKIA…`、`Authorization: Bearer …`）、`密钥/api_key/secret_key`（只认 `密码/口令/验证码/校验码/password/passwd/otp/token`）、15 位老身份证、护照/车牌/社保号、微信号/QQ 号；银行卡仅 16~19 位。
   - 好的一面：手机号/18 位身份证/邮箱/地址/验证码语境 6 位数字已覆盖，且 `CloudSlot` 等高敏路径有"强制本地"开关。
8. **高危确认的一次性令牌存在小瑕疵** — `ShadowViewModel.kt:289-314`
   - `confirmPendingRisk()` 对脚本：`issueApproval(plan, kind)` 后**同一时刻立即** `consume(token)`（`:304-305`），TTL/一次性在此路径形同虚设（仅防错不防重放）；且 `confirmedRiskBypass` 靠 `send()` 内 `:680` 消费，若确认后 `send()` 因前置校验提前 return（例如 `tryEnter()` 失败 `:663-666` 或 `text.isBlank()`），`confirmedRiskBypass` **不会被清理**，下次同类的文本可能被静默放行（**需要改为一次性局部变量或在所有早退路径清理**）。

> 结论：3 类红线**"框架在、语义漏"**。最容易被真实绕过的是"转100元给张三"与 302 重定向；这两条必须先修。

---

## 4. 维度四：原生库兼容性与真机稳定性实测（APK 解包）

### 4.1 16KB 页对齐（Android 15+ / 16KB page size 设备）
- APK 内共 **33 个 ELF `.so`**（21 个在 `lib/arm64-v8a`，12 个在 `assets/chaquopy/bootstrap-native/arm64-v8a`），逐个解析 ELF64 程序头 **PT_LOAD `p_align`**：**33/33 均为 `16384`（16KB），全部达标 ✅**。
- 采用 `jniLibs.useLegacyPackaging = true`（`app/build.gradle.kts`）→ `.so` 在 APK 内为 deflate 压缩、安装时由系统解压到 `nativeLibraryDir`；因此不存在"未压缩 .so 需 16KB zip 对齐"的问题（实测所有 .so `compress=deflate`）。
- `libshadow_system_ro.so` **不是 ELF**（magic = `SQLite format 3`），是只读知识镜像 SQLite 库（1,160,978,432 字节），被放进 `lib/arm64-v8a` 以便安装期自动解压到 `nativeLibraryDir`（`SystemMirror.kt:685-737`）。`jniLibs.keepDebugSymbols` 对非 ELF 无实际意义但无害。

### 4.2 资源与镜像真实性实测
- ZIP 完整性：`unzip -tq` → **No errors detected**；APK 共 642 个条目。
- 只读镜像实查（解压后用 sqlite3 实测，非只看声明）：
  - `meta_summary` 与实表计数一致：`knowledge=588,438`、`chatbook=420,000`、`skills=9,581`、`career_cards=14,640`。
  - 七大库分布：encyclopedia 465,381 / reality 98,208 / work 8,990 / programming 8,758 / game 4,965 / troubleshooting 1,492 / security 644（合计 588,438）。
  - 技能空正文数 = 0；`skills` 名称去重 9,581/9,581；`chatbook` question 去重 420,000/420,000；`knowledge` 正文去重 585,653/588,438（约 2,785 条重复）。
  - `assets/knowledge/chatbook.count`=420000、`packs.json total=588438`、`system_mirror_manifest.json` 与实测一致（manifest 的 sha256 与压缩包内镜像一致）。
  - **质量问题**：`career_cards` 中 `career_template=5,400`、`career_old=799`、`career_work=8,441`；抽样若干"职业卡"内容为生成式模板（如 `[财务法务实务] 请详细解释以下名词：军人保障`），**14,640 的"真实行业 SOP"含金量需打折**。`assets/kb/work.json` 为 `[]`（仅种子 JSON；真实 work 数据在镜像里，8990 条）。
- 签名：APK 含 v2+ 签名块（`APK Sig Block 42`），无 `META-INF/*.RSA`（v2/v3 only，正常）。

### 4.3 冷启动与内存/安装体积隐患
1. **首次安装 / 每次覆盖升级后，首次启动对 1.16GB 镜像做全量 SHA-256**（`SystemMirror.kt:709-720`；版本变化时 `UpgradeMaintenance.kt:54-58` 会 `clearMarker`）→ 在 IO 线程顺序读 1.16GB，中低端机可达十余秒级，期间 `AppGraph.init` 未返回、`ready=false`，首屏只能停在 SYNCING/LOADING。**日常冷启动**命中 marker 后毫秒级，尚可。建议改增量校验或后台异步校验 + 先开库后校验。
2. **安装占用偏大**：APK 1,046MB + 安装后解压 1.16GB 镜像 + 其他 .so ~70MB + dex/assets → 设备侧总占用约 **2.2~2.4GB**；`libshadow_system_ro.so` 在 APK 内仍 deflate（压缩后 836MB），安装解析耗时高。
3. **DEX/包体未裁剪**：`isMinifyEnabled=false`、`isShrinkResources=false`，4 个 dex 合计 ~53.3MB（29.5+11.5+11.6+0.55MB）；对冷启动 dex2oat/安装时间不友好（但可换稳定）。已带 `assets/dexopt/baseline.prof`（7.9KB）+ profileinstaller，**Baseline Profile 是加分项**。
4. **启动路径设计正确**：`MainActivity.onCreate` 只铺首帧，`AppGraph.init` 在 `LaunchedEffect + Dispatchers.IO`（`MainActivity.kt:130-148`），避免主线程重活；`Startup InitializationProvider` 已移除（manifest 注释 + `tools:node=remove`）。这是亮点。
5. **内存**：`android:largeHeap="true"`；SQLite 只读打开（`SystemMirror.kt:722-725`）；无大模型权重（v2 已移除 GGUF），主要内存压力来自 OCR/Face/OpenCV/Chaquopy，均为惰性/隔离加载。整体风险中低，但 `largeHeap=true` 不应被当作常态。
6. **隐私/敏感文件**：APK 中未见 `.jks`/`.keystore`/`.git`/备份文件；`app/shadow-release.jks` 在仓库里但未打进 APK（口令只读环境变量，`app/build.gradle.kts`）。仓库存在签名 keystore 本身属供应链注意事项（见风险提醒）。

---

## 5. 维度五：全球一线横向对标

### 5.1 客观档位
- **不是** Apple/Google/OpenAI/字节/华为消费级旗舰的同一体系：这类产品的特征是"单一核心能力做到极致 + 强内容审核 + 完善可观测/回滚/灰度 + 极少半成品"。
- 本项目是** ambitiously scoped 的个人/小团队"超级端侧 Agent 工作台"**：
  - 广度惊人（34 能力卡、24 学科引擎、588k 知识库、420k 对话百科、9.6k 技能、14.6k 职业卡、MCP/A2A/ROS2/HA/BLE/USB/MQTT/Shizuku/无障碍/视觉/OCR/语音/脚本沙箱/WorkManager/AppWidget…）。
  - **工程底座有亮点**：错误隔离 `ErrorCenter.runCatching` 覆盖广、fail-closed 认证、常量时间比较、16KB 对齐全达标、Baseline Profile、只读镜像完整性 marker、审计流/任务回执、55 个单测文件（`app/src/test` 30 个、`androidTest` 等）。
  - **短板在"集成一致性与收口程度"**：多处三套等价能力并存（hub 与 VM 状态、HighRiskPolicy 与各调用点、ExecutionGateway 与真实调用点、SkillForge 与 SkillTournament），且"宣称能力"大于"实测接通"，这在大厂体系里会被集成测试与 feature flag 门禁拦住。
- **定位**：高端极客工具 / 准生产级独立应用（**Tier 2.5**）；在"端侧离线 Agent 广度"上可对标部分开源框架，但在安全精密度、状态单一性、持续可维护性上距一线大厂仍有明显差距。

### 5.2 一线对标的具体差距
| 维度 | 一线大厂做法 | 本项目现状 |
|---|---|---|
| 状态管理 | 单一 store + 严格 reducer + 事件溯源 | hub 名存实亡，多处旁路 + 基线造假 |
| 权限/高危 | 语义分类器 + 策略即代码 + 全路径强制 | 词表匹配，存在绕过与误杀，网关未收口 |
| 自动化 | 持久化任务图 + 幂等/补偿 + 可观测 | WorkManager 有，但跳过=失败重试、回滚覆盖不足 |
| 发布/包体 | R8 分级裁剪 + 按需模块 + 严格签名/校验 | 未裁剪 53MB dex、1GB 镜像、v2+ 签名 OK |
| 安全测试 | 自动化 fuzz/SAST/红队回归 | 有单测，但安全语义覆盖不足（转账/清库词表） |
| 隐私 | 最小权限 + 本地差分隐私/脱敏全字段 | 脱敏有但 API Key/短卡号等漏 |

---

## 6. P0 修复清单（致命硬伤·按优先级）

| # | 问题 | 证据（文件:行） | 修复方案（可执行） |
|---|---|---|---|
| P0-1 | 转账语义可绕过 + 只读误杀 | `security/HighRiskPolicy.kt:22-29,57-67` | 改为"结构化意图解析"：归一化（去空格/全半角/数字大小写/同义）后，组合规则 `{资金动词(转/付/红包/充值/提现/汇款/转账/打赏) + (金额(元/块/¥/数字+单位) 或 收款人(给/向/转给+人名))}`；`readOnly` 判定提前到 strong 之前；补英文 `transfer/pay/send money`。单测覆盖：`转100元给张三`、`给张三转500块`、`发200红包`、`查一下转账记录`、`打开支付宝`、`付款码在哪`。 |
| P0-2 | 清库词表可绕过 | `HighRiskPolicy.kt:30-33` | 补 `删除数据库/清空全部数据/清除数据/格式化数据库/drop database/delete all data/wipe database`；做去空格+繁简/同义归一化；对"清空/删除/格式化/wipe/drop + 数据库/数据/表"做组合匹配，而非仅枚举整词。 |
| P0-3 | 302 重定向绕过局域网明文策略 | `WorkflowEngine.kt:295-320`；`LanOnlyPolicy.kt:98-116` | ① `WorkflowEngine.http` 改用 `LanOnlyPolicy.resolveRedirects` 或 `conn.instanceFollowRedirects=false` 手动逐跳校验（含 301/302/303/307/308）；② `LanOnlyPolicy.install` 增加 `followRedirects(false)` 或改用 `networkInterceptors` 逐跳校验；③ 统一封装 `safeHttp` 供所有组件使用。单测：私网 URL 302 → `http://example.com` 必须被拒。 |
| P0-4 | 硬编码基线伪造满血计数 + hub 双写竞态 | `StatsController.kt:7-32,34-47`；`ShadowViewModel.kt:538,548,1586-1594`；`GlobalUiActions.kt:19-42,52-62` | ① 删除 `maxOf(..., BASE_*)`；读不到就返回真实 0 并进入 `Phase.ERROR/EMPTY`；② hub 计数只保留**一个**写入口（建议 `GlobalUiActions.refresh`），`refreshCatalogStats` 不再 `reduce(Counts)`；③ 用单飞锁/Mutex 串行化 handshake 与 refresh；④ 补 `GlobalUiStateHub` 单测：镜像缺失时不得出现 588438。 |
| P0-5 | PBD `{{repeat:N}}` 未接通 + `SkillForge.tournament` 未接线 | `SkillForge.kt:130-144,194-197`；`SkillBinder.kt:20,44-62` | ① 执行器实现 `repeat` 展开（建议在 `ActionChainExecutor` 解码阶段展开为 N 个步骤），或不要在 `synthesize` 产出未知占位符；② `SkillBinder` 正则改 `\\{\\{(\\w+)(?::([^}]*))?(?:=([^}]*))?\\}\\}` 并在 `unresolved` 中识别；③ 把 `SkillForge.tournament` 接入 `Dreamkeeper` 或删除，避免"写了没用"。 |
| P0-6 | 高危确认的 `confirmedRiskBypass` 早退泄漏 | `ShadowViewModel.kt:289-314,661-680` | 改为把 `bypass` 作为 `send(text, bypassKind)` 参数传递，不存成员变量；或在 `send()` 所有提前 return 分支统一清理。补测试：确认后下一次早退（`tryEnter` 失败/空文本）不得遗留 bypass。 |
| P0-7 | Python/JS 沙箱运行时护栏不足（纵深） | `app/src/main/python/shadow_runtime.py:16-30`；`ScriptGuard.kt:101-113` | Python：`BLOCKED_MODULES` 改为**白名单**（仅 math/re/json/decimal/fractions/random/datetime/collections/itertools/statistics/string/unicodedata）；`DENIED_BUILTINS` 补 `type/object/issubclass/super`；拒绝一切 `__` 开头属性访问（AST 层）。Kotlin：`pythonDenied` 也应对 `stripped` 判断，内省表补 `__base__`，避免注释误报与漏报。 |

## 7. P1 修复清单（体验/架构短板）

| # | 问题 | 证据（文件:行） | 修复建议 |
|---|---|---|---|
| P1-1 | 6 页面未真正统一到 hub | `SubjectScreen.kt:129,260`；`KnowledgeScreen.kt:65-71,234`；`BrowserScreen.kt:80-99`；`LinkScreen.kt:83-121`；`ArsenalScreen.kt:231,1134` | 将能力/学科/网络/审计/职业卡/技能等纳入 hub 或明确"页面局部态仅限 UI 临时交互"；同屏禁止双源显示（删掉 `vm.skills.size` 或 `hub.skillTotal` 其一）；页面统一 `collectAsState(GlobalUiStateHub.state)`。 |
| P1-2 | 技能创建/职业卡入库后 hub 不刷新 | `ShadowViewModel.kt:1586-1594,2064-2072`；`GlobalUiActions.kt:64-74` | 在 `saveForged`/`reinstallSeedSkills`/`careers.saveCustom`/技能学习成功回调里调用 `GlobalUiActions.refresh()`（单一写入口）。 |
| P1-3 | TIME_TICK 事件被丢弃 | `AutomationEventBridge.kt:55` | 把 TIME_TICK 纳入路由（或删掉 `emitTime` 死代码），并给 `AutomationEventBus` 增加事件类型白名单测试。 |
| P1-4 | "条件跳过"被 WorkManager 重试 3 次 | `AutomationWorker.kt:30`；`WorkflowEngine.kt:60-62` | 引入 `Outcome(status=SKIPPED)`，Worker 对 SKIPPED 返回 `Result.success()`；`markRun` 仅在真正执行时更新。 |
| P1-5 | WAIT 死代码分支 | `WorkflowEngine.kt:42,147-154` | 从 `actionTypes` 移除 `ActionType.WAIT`（让 Workflow 层限幅生效），或删除死分支，二者择一并补单测。 |
| P1-6 | 执行网关未真正统一 | `ExecutionGateway.kt:7-9`；`WorkflowEngine.kt:120,137`；`Dag` 路径；`McpServer.kt:374`；`A2aServer.kt:201` | 让 Workflow SCRIPT/HTTP、DAG、MCP/A2A、本地对话都经 `ExecutionGateway.decide/gate`；至少让 `ScriptSandbox.run` 入口统一走网关后再进沙箱。 |
| P1-7 | 自主闭环补偿不完整 + 规划异常不重试 | `AutonomousLoop.kt:52-63,96-109`；`ShadowApp.kt:259-268` | 失败步也纳入补偿候选；为 `INPUT_TEXT` 提供"还原原文"或显式标注不可逆；`plan` 抛异常时继续下一轮而不是立即失败；`compensate` 补 `SWIPE/OPEN_URL`。 |
| P1-8 | MCP 线程池被 `runBlocking` 本机确认打满 | `McpServer.kt:377-379`；`LocalApprovalBroker.kt:35` | MCP 高危确认改为异步挂起（协程），或为确认单独留 1 个线程/快速失败（已有 pending 并发拒绝，但占线程）；缩短默认等待或改为"先返回 pending，SSE 推送结果"。 |
| P1-9 | A2A 单线程 accept + CORS `*` + query token | `A2aServer.kt:87-97,343,121-122` | accept 后丢线程池/协程处理；`Access-Control-Allow-Origin` 收紧或去掉；建议禁用 `?token=`（头传递）。 |
| P1-10 | 脱敏字段不全 | `core/Redactor.kt:8-14` | 增加 API Key（`sk-`, `ghp_`, `AKIA`, `Bearer`）、`api_key/secret/key=`、15 位身份证、护照/车牌/社保、微信/QQ；对自由文本做"疑似凭证长度熵"检测。 |
| P1-11 | 首次/升级后 1.16GB 全量哈希阻塞初始化 | `SystemMirror.kt:709-720`；`UpgradeMaintenance.kt:54-58` | 改为后台异步校验（先 `openDatabase` 提供只读服务），或分块校验 + 进度提示；升级时保留 marker 并仅校验版本/大小，后台校验 sha256 后若失败再降级。 |
| P1-12 | 安装占用 ~2.3GB、dex 53MB 未裁剪 | `app/build.gradle.kts`（`isMinifyEnabled=false`, `useLegacyPackaging=true`） | 评估对 Chaquopy/SQLCipher/Shizuku 等做白名单后开启 R8 + `isShrinkResources`（已有完整 proguard）；迁移 `libshadow_system_ro.so` 到 `assets` + 首次解压（可用 `noCompress`/APK 内压缩权衡）；或拆成按需下载卷（滚动 7 库）。 |
| P1-13 | `EventDispatcher` 队列无界 | `CoreRuntime.kt:231,255-259` | 改 `Channel(4096)` + `DROP_OLDEST`（或 `trySend` 失败计数），避免消费者卡顿吃内存。 |
| P1-14 | 职业卡/Skill 数据"注水"感知 | 镜像实测：`career_template=5400`，抽查内容为模板生成 | 运营层标注"模板 SOP / 实操验证 SOP"；检索排序降低模板权重；README 数字与"专家 SOP"措辞区分。 |

---

## 8. 已被验证为"真"的部分（保留项）
- 只读镜像 588,438 / 420,000 / 9,581 / 14,640 与 manifest、meta_summary、实表 **四处一致**（不是编的）。
- 16KB 页对齐：33/33 ELF `p_align=16384`（Vosk、JNA、OpenCV、MLKit、Chaquopy 均达标）。
- ZIP 完整性、v2+ 签名、`allowBackup=false`、Startup 移除、首帧后 IO 装配、Baseline Profile、`SecureGate` fail-closed、MCP/A2A 常量时间鉴权与回环绑定、远程 `confirm=true` 无效、LocalApprovalBroker 超时拒绝 — 均实测为真。
- 55 个测试文件（含 `Ultra2000Test/Ultra2010Test` 等），说明作者确实有自动化回归意识。

## 9. 风险提醒（非代码缺陷）
1. **GitHub Token 已在对话中明文出现**：请在 GitHub → Settings → Developer settings → Personal access tokens 立即 **revoke 并轮换**，且不要继续通过聊天传递长期凭证；后续可用短期/仅 repo 只读的细粒度 token。
2. 仓库内保留了**发布签名 keystore**（`app/shadow-release.jks`）与发布历史 APK；建议把签名密钥迁出仓库、使用 CI Secret + 密码轮换，避免私钥泄露导致恶意重打包覆盖升级。
3. 本次审计**未修改仓库代码**（`git status` 干净），所有结论来自 `de49a51` 源码与 v2.0.1-ultra APK 解包实测。

---
*报告生成：/workspace/AUDIT_REPORT_ShadowOfAllThings_v2.0.1.md*
