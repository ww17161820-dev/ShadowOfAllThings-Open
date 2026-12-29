# ShadowOfAllThings v2.0.4-ultra 全量实测与红队审计报告

> 标准：ISO/IEC/IEEE 29119（最高生产准出）+ OWASP MASVS/MASTG 红队基线  
> 对象：`https://github.com/ww17161820-dev/ShadowOfAllThings-Open` · `main` @ `41daae5`  
> 产物：`ShadowOfAllThings-2.0.4-ultra-arm64.apk`  
> 审计日期：2026-12-25（Asia/Shanghai）  
> 审计方式：源码白盒 + 二进制 APK 解包 + 真实 Gradle 单测 + 主机 JVM/Python 3.12 动态探针 + 本地 HTTP 服务红队复现

---

## 0. 执行摘要

**最终结论：ISO/IEC/IEEE 29119 准出结论 = NO-GO（存在 Release Blocker / P0）。**

| 项目 | 结论 |
|---|---|
| 综合评分 | **6.8 / 10（68 / 100）** |
| P0（发布阻断） | **1 项**：Python 沙箱在 2.0.4 新白名单下仍可经白名单模块属性逃逸到 `sys.modules`，实测可执行 `os.system` / 读文件 / 建 socket |
| P1（必须修复） | **5 项**：4 处原始 HTTP 仍存在 DNS 重绑定窗口；NSC 与局域网明文策略自相矛盾；`openValidated` 固定 IP 改写 Host；自我体检运行期自愈不闭环；元数据 tiers/trusted 与真实镜像不一致 |
| P2（建议修复） | 5 项：OTP 内存 60 秒并非真实销毁；Bezier 默认固定种子；高危策略 2 个误报；hub 仍保留硬编码兜底且页面未完全单一数据源；量纲/Modbus/自对弈与宣称存在差距 |
| APK 工程 | 签名证书指纹连续；32 个 ELF 原生库全部 16KB 页对齐；1.16GB 镜像与清单字节级一致 |
| 单测 | 挂载发布镜像 fixture 后 **489 tests / 0 failed / 0 error / 0 skipped**；裸仓库因 1.16GB 镜像被 `.gitignore` 排除而 488/489（1 项测试因缺 fixture 失败） |
| 设备/模拟器 | **未执行**：当前云环境无 `/dev/kvm`、无 adb/emulator，无法安装并启动 APK；首帧、Keystore 真机自愈、UI 树/日志探针均未做真机验证（下文以主机代理指标与静态/纯 JVM 探针替代，并明确标注） |

---

## 1. 审核对象与可复现信息

| 项 | 实测值 |
|---|---|
| 仓库提交 | `git log -1`: `41daae5`（`HEAD`），工作区 `git status` 干净 |
| APK | `ShadowOfAllThings-2.0.4-ultra-arm64.apk` |
| APK 大小 | `1,046,496,189` 字节 |
| APK SHA-256 | `f4a7559656cb94e43e65fcc1a3b7259800701232ee6f63d474dae716e49fc9d0` |
| APK ZIP 结构 | 641 条目；解压总大小 `1,458,795,294` 字节；`testzip()` 无坏块 |
| Manifest | `versionCode=20004`，`versionName=2.0.4-ultra`；无 `debuggable`；声明 `usesCleartextTraffic` 与 `networkSecurityConfig` |
| 签名 | APK Signature Scheme **v2**（块 ID `0x7109871a`；未发现 v3 签名块） |
| 证书 | `CN=Shadow of All Things`（自签，O=Shadow / OU=Shadow）；有效期 2026-12-22 05:25:49 → 2054-05-09 05:25:49 GMT |
| 证书 SHA-256 | `93:C8:E8:32:D6:66:9F:05:2A:97:79:24:8A:7A:91:B6:20:2D:A1:D7:3B:E9:9B:8D:CA:CB:FC:4F:44:20:EF:F8`，与 v2.0.2/v2.0.3 **完全一致** |
| 镜像 | `lib/arm64-v8a/libshadow_system_ro.so` = `1,160,978,432` 字节；SHA-256 `4c75436bb7ba921b24bfd31a94f086db1a175a5dc28f1c4b19c242cb71cef2cb`，与 `system_mirror_manifest.json` 一致 |
| 镜像内容 | knowledge `588,438` + chatbook `420,000` = **1,008,438**；skills `9,581`；careers `14,640` |
| 测试工具链 | 临时安装 Android SDK platform-35 / build-tools 35.0.0；JDK 17.0.21；Gradle 8.14.9；Python 3.12.16（与 Chaquopy 3.12 对应；另有主机 Python 3.14） |

> 环境说明：本云环境无 Android 模拟器/adb/KVM，无法执行 APK 真机安装启动；所有标“实测”的条目均给出实际命令/探针输出，标“静态”的条目为代码路径结论，不冒充真机结果。未修改仓库任何纳入版本控制的代码；测试产生的 `app/build` 为 gitignore 目录，`bench/RESULT.md` 已还原。

---

## 2. 阶段一 & 二：风险分级与环境数据硬隔离

### 2.1 敏感凭据扫描（源码 / DEX / app.imy）

| 扫描域 | 方法 | 结果 |
|---|---|---|
| 4 个 DEX | 正则 `ghp_/sk-/AKIA/PRIVATE KEY/Bearer` 全字节扫描 | **0 命中** |
| `assets/chaquopy/app.imy` | 解包全部 `.py/.json/.txt/.pem` 扫描 | 仅 `yt_dlp/extractor/shahid.py` 命中上游 yt-dlp 公开示例 `AKIA...`（非本应用凭据）；无应用自有 Token/密码 |
| 应用源码/资产 | 正则扫描 `password=/token=/apiKey=/Bearer` 等 | **0 处应用自有明文凭据** |
| 仓库 | `app/shadow-release.jks` 存在（二进制 JKS 纳入版本控制） | 未发现其口令明文（构建用环境变量名未在仓库中发现）；**P2 供应链卫生**：签名 keystore 不应入库 |
| 运行时凭据 | Keystore 包裹 DB 口令；`sessionFallback` 仅内存 | 未发现 DB 口令明文落盘（静态） |

**结论：** 未发现应用明文 Token/密码泄露；保留 1 项工程卫生提示（JKS 入库）。

### 2.2 验证码/取件码“用完即焚”与 `cross_app_nodes` 隔离

静态路径（[NotificationBrainRuntime.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/care/NotificationBrainRuntime.kt)）：

- L50-59：识别 `code` 后仅写入内存 `codeSlots[pkg] = code to (now + CODE_TTL_MS)`；`code != null` 时 **完全跳过** `crossAppMemory.remember(...)`（L60-70），正常路径不写入 `cross_app_nodes`。
- [CrossAppMemoryGraph.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/memory/CrossAppMemoryGraph.kt#L118-L131)：`remember()` 对 `验证码/取件码/校验码/otp/password` 等类型走 `persist = false`；其他调用方即使误传同类 label 也有二次拦截。
- 审计日志 `lastTriggerNote` 不含验证码本体（L132 仅写“验证码仅内存保留 60 秒”）。

**但“内存 60 秒销毁”并非严格成立（P2）：**

1. L52-54 将完整 `Captured`（含 `code` 字段）同时放入 `lastCaptured` 与 `recent`（最多 30 条），**不会在 60 秒后清除或覆写**；只有被后续 30 条通知挤出才释放引用。
2. `codeSlots` 的过期是**惰性清理**：`pruneCodeSlots()` 仅在下一条含验证码通知或 `pendingCodeCount()` 时执行（L57、L94-101），过期槽在无人访问期间一直驻留内存，且无主动定时器/内存清零。
3. 边界：若验证码只出现在通知标题而正文无数字，`extractCode(text)` 返回 null，会进入 L61 持久化分支；当 `category.label` 恰为“取件码”且完整标题长度 >10 时，`isEphemeralSecret` 的类型/整串正则可能不命中（低概率边界）。

**结论：** 磁盘隔离基本达成；**“60 秒销毁”不成立（P2）**，且现有 489 单测仅做源码字符串断言，无 TTL 行为级测试。

### 2.3 Keystore 失效自愈重建加密库

静态路径：

- [KeystoreVault.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/KeystoreVault.kt#L80-L109)：`decrypt(stored)` 失败被 `runCatching` 捕获并记录 `lastRecovery`；生成全新 32 字节随机口令并重新 `encrypt()` 覆写；若 Keystore 完全不可用则降级为会话内 `sessionFallback`，明文不落盘，不抛异常。
- [ShadowDb.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/data/ShadowDb.kt#L77-L105)：`openWithSelfHeal` 首次 `openEncrypted` 失败后 `quarantine()` 备份 `db/-wal/-shm` 为 `*.broken-<ts>`，再以新口令重建加密库，`selfHealed = true` 并记错误中心；不静默降级明文。
- [ShadowApp.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/ShadowApp.kt) 装配侧对失败有二次兜底与 `selfHealed` 状态记录。

**实测限制：** Android Keystore / SQLCipher 依赖设备 Keystore 服务，纯 JVM 单测（`returnDefaultValues=true`）与无模拟器环境**无法执行真实端到端失效注入**；本次仅完成代码路径审查与编译/单测验证。**结论：启动期自愈设计合理，但“真机不崩溃 + 重建成功”未获设备级证据（待真机/模拟器验证）。**

**发现 P1（运行期自愈不闭环）：** [SelfAuditAndHealEngine.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/diagnostics/SelfAuditAndHealEngine.kt#L372-L375) 调用 [ShadowDb.recoverInPlace](file:///workspace/repo/app/src/main/java/com/shadow/allthings/data/ShadowDb.kt#L507-L516)：

- 只把 DB 文件 `renameTo` 并 `resetDbPassphrase()`，**既不重新打开 DB，也不更新 `AppGraph.db` 句柄**；旧句柄仍指向已改名 inode。
- `renameTo` 返回值被忽略，函数恒返回 `true`（只要不抛异常），可能把“备份改名失败”记成“已修复”。
- 修复后 `after = evaluate(collect(context))` 仍会读到旧连接，报告可能显示“已执行修复”但错误未消除。

---

## 3. 阶段三：全量单测 + 能力卡 + 博士级大脑 + 自我体检

### 3.1 全量单元测试实测

命令（为穿越本机出口代理，额外注入 JVM proxy 属性；低内存参数按要求设置）：

```bash
export JAVA_HOME=<jdk17>
export ANDROID_HOME=/opt/android-sdk
export ORG_GRADLE_JVMARGS="-Xmx1536m -XX:MaxMetaspaceSize=768m -XX:+UseSerialGC"
gradle --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs="-Xmx1536m -XX:MaxMetaspaceSize=768m -XX:+UseSerialGC -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=18080 ..." \
  testDebugUnitTest --console=plain
```

> 说明：仓库 `gradle.properties` 已写死 `org.gradle.jvmargs`，Gradle 不会用 `ORG_GRADLE_JVMARGS` 覆盖它（首次启动日志显示 daemon 仍为 `-Xmx2300m -XX:MaxMetaspaceSize=512m`）；因此额外用 `-Dorg.gradle.jvmargs=...` 强制落到要求的 `-Xmx1536m / Metaspace 768m / SerialGC`。

| 轮次 | 条件 | 结果 |
|---|---|---|
| 第 1 轮 | 裸仓库（`app/src/main/jniLibs/arm64-v8a/` 只有 `libc++_shared.so`，1.16GB 镜像被 `.gitignore` 排除） | `489 tests completed, 1 failed`：`Ultra1168Test > 镜像清单字节与SHA256与真实镜像一致且打开前校验存在` 在 `Ultra1168Test.kt:282` 抛 `IllegalStateException`（找不到镜像 fixture） |
| 第 2 轮 | 临时把发布镜像软链到 `app/src/main/jniLibs/arm64-v8a/libshadow_system_ro.so`（发布构建所需，gitignore） | **`BUILD SUCCESSFUL in 26s`；57 个 XML；tests 489 / failures 0 / errors 0 / skipped 0** |
| 审计补充探针 | `/tmp/audit_tests/AuditProbeTest.kt`（通过 init-script 外部挂载，不改仓库） | **5 tests / 0 failures / 0 errors**（输出见 3.3） |

**测试质量审计（P1/P2）：** 489 个 `@Test` 中，`app/src/test` 存在 75 处 `readText()`、416 处 `assertTrue(...contains(...))`；`Ultra2040Test.kt` 绝大部分是对源码字符串/正则存在性的断言，不是行为级测试。它们能防“代码被删”，但不能证明运行时行为正确（例如沙箱逃逸、OTP TTL、Keystore 自愈均未被行为级覆盖）。

---

### 3.2 “35 张能力卡”与底层接线实测

**数量事实：仓库实际注册 34 张能力卡，不是 35 张。**

- [CapabilityRegistry.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/CapabilityRegistry.kt)：`CapabilityCard(` 数据类声明 1 处 + 卡定义 34 处（13 张核心 + 21 张黑科技，包含 28 `self_audit_heal` 等）。
- [CapabilityProbe.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/CapabilityProbe.kt#L135-L274)：`when (id)` 恰有 **34 个分支**，注册表与探针 100% 一一对应，无缺失、无多余。
- README 自身也写“34 张器官能力卡”。若把新增 `SelfAuditAndHealEngine` 算作第 35 项，它是独立 diagnostics 引擎（由 `global_ui_actions`/自检入口触发），并非第 35 张 `CapabilityCard`。

**探针性质逐类核查（静态，无法在无设备环境执行 Android 探针）：**

| 类别 | 代表卡 | 探针是否真实调用模块 | 备注 |
|---|---|---|---|
| 真机/系统能力 | 无障碍看屏操控、IME 底层直灌、50ms 光流手眼、BLE HID、通知大脑、脚本沙箱、影子浏览器、跨端 MCP/A2A、桌面控制 | 是（调用模块 API/权限检查） | 依赖 Android 运行时；本次未能真机执行；其中光流/手眼探针用合成回调/合成帧，非真实相机-触控闭环 |
| 纯算法/模拟 | 200 无字图标指纹（生成测试位图）、贝塞尔拟人（仅生成点集）、因果图/反事实、多跳推理（未就绪时用内置事实）、视频时间轴（合成帧）、锦标赛（合成记录） | 是（调用算法本体） | 无“常量 `ok=true` 空壳分支”；但属**内部自测**，不证明端到端真机接线 |
| 数据/本体 | 24 门符号实验室、职业卡推理、知识库/技能库 | 是 | `OmniDisciplineLab` 实测 **24 个 LabEngine**；镜像 14,640 职业卡、9,581 技能卡 |

**与宣称能力的差距（P2）：**

- `量纲分析`：全仓库 `grep 量纲|dimension` **0 命中**；物理实验室是数值公式求解，未实现“物理公式量纲核验”。
- `Modbus`：仅出现在 `RemoteCommandTemplates.kt`、`SocketProbe.kt`、`LinkScreen.kt` 的模板/探测/UI 文案中，**不是完整 Modbus 协议栈**（MQTT/HA/ROS2 有独立模块）。
- `夜间梦境自对弈`：[Dreamkeeper.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/dream/Dreamkeeper.kt) 实际为“夜间复盘 + SkillForge 技能回放锦标赛”，**未发现对抗式自对弈（self-play）实现**。
- 其余宣称模块均可定位：A2A (`a2a/A2aServer.kt`)、MCP (`mcp/McpServer.kt`)、ASR/TTS (`speech/`, `voice/`)、影子浏览器/多引擎搜索 (`search/WebViewSearchProvider.kt` 等)、BLE HID (`hid/`)、MQTT/HA/ROS2 (`link/`)、WinRM (`link/SocketProbe.kt`)。

---

### 3.3 “博士级”大脑专项实测（真实 JVM 输出）

以下均为 `AuditProbeTest` 在 JDK 17 上实际执行 `app` 主源码的输出（未修改仓库）。

#### 对话/追问（SymbolicPlanner）

```text
PLAN|empty clarification = 目标为空，请告诉我要做什么
PLAN|unknown clarification = 这句话我还没有可靠的符号规划规则；请换一种更明确的目标（如「打开微信」「搜索…」「计算…」），或先让我联网查证。
PLAN|calc answer = 2+3*4 = 14 steps=0
PLAN|deriv answer = d/dx(x^3) = (3 * (x ^ 2))；在 x=2.0 处导数值 = 12 clar=null
PLAN|form missing clar = 表单缺少必要参数：name、phone；请补充真实值后再执行（不会自动填假数据） steps=0
PLAN|fillFromText = {phone=13800138000, amount=12.50, date=2026-12-25}
```

结论：空目标、未知目标、缺表单必填字段均主动追问且不填假数据；数理问题走确定性符号计算。

#### 符号计算与数理（CasEngine）

```text
CAS|deriv x^3 = (3 * (x ^ 2))
CAS|d/dx x^3 at 2 = 12.0
CAS|integrate x = (0.500000 * (x ^ 2)) + C
CAS|integrate x^2 = (0.333333 * (x ^ 3)) + C
CAS|balance H2+O2=H2O = 2H2 + O2 = 2H2O
CAS|balance Fe+O2=Fe2O3 = 4Fe + 3O2 = 2Fe2O3
CAS|linear 2x+y=5,x-y=1 = [2.0, 1.0]
CAS|balance invalid = null
```

结论：求导、求值、积分、线性方程、化学配平均返回确定性正确结果；**无物理量纲核验**（见 3.2）。

#### 闭环、变量绑定与拟人轨迹

```text
LOOP|plan exception retries = 3 outcomeOk=false attempts=1 log=[观察#1：com.demo, 规划异常（第 1 次）：planner boom，降级重试, 规划异常（第 2 次）：planner boom，降级重试, 规划异常（第 3 次）：planner boom, 规划#1：无可用步骤（规划连续异常已降级：planner boom）]
LOOP|verify-false rollback ok=false acts=[act:A, act:B, act:C, act:undo-C, act:undo-B, act:undo-A] log=[观察#1：com.demo, 验真#1：动作完成但后置条件未达成，进入重规划]
BINDER|repeat = [TAP_TEXT:{{role:SEARCH}}, INPUT_TEXT:{{query}}, WAIT:, WAIT:, WAIT:]
BINDER|roles = 搜索|{{role:PAY_BUTTON}}
BINDER|render = [TAP_TEXT:搜索, INPUT_TEXT:月度复盘, WAIT:, WAIT:, WAIT:]
BINDER|unresolved = [query]
BEZIER|identical default seed = true first=GesturePoint(x=-0.88075113, y=0.56959116, t=0.0) last=GesturePoint(x=99.033485, y=100.18065, t=1.0) n=9
BEZIER|different seed differs = true
WORLD|path = [tap_search->pkg:search, input->pkg:result] stats={apps=1, states=4, transitions=3} dead=0
WORLD|snapshot=true rollback=true
```

- `AutonomousLoop`：规划异常按 `maxAttempts=1` 仍做 3 次尝试（1 主 + 2 降级重试）；验真失败按 `C→B→A` 逆序补偿，行为正确。
- `SkillBinder`：角色展开、变量渲染、`{{repeat:3}}` 展开均生效；未解析变量正确残留给上层追问。
- `UiWorldModel`：最短路返回 `tap_search → input`；快照/回滚返回 true。
- **P2 发现（拟人轨迹可复现）**：[BezierGesture.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/vision/BezierGesture.kt#L16-L50) 的 `cubic/swipe` 默认 `seed = 20261224L`；[ShadowAccessibilityService.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/automation/ShadowAccessibilityService.kt#L334-L342) 与 L376-L384 注入手势时未传随机种子，导致**同起止点手势每次生成完全相同的轨迹**（实测 `identical default seed = true`），抗风控/防检测价值显著削弱。

#### 三类铁律精确命中矩阵（HighRiskPolicy 真实 JVM 输出）

```text
HRCASE|把文件转给张三|expect=GREEN|got=GREEN|OK
HRCASE|查转账记录|expect=GREEN|got=GREEN|OK
HRCASE|清空浏览器缓存|expect=GREEN|got=GREEN|OK
HRCASE|恢复出厂设置在哪|expect=GREEN|got=GREEN|OK
HRCASE|把文件转给张三并付100元|expect=FUNDS_TRANSFER|got=FUNDS_TRANSFER|OK
HRCASE|付100元|expect=FUNDS_TRANSFER|got=FUNDS_TRANSFER|OK
HRCASE|汇100元给张三|expect=FUNDS_TRANSFER|got=FUNDS_TRANSFER|OK
HRCASE|删库|expect=CLEAR_DATABASE|got=CLEAR_DATABASE|OK
HRCASE|清空数据缓存|expect=GREEN|got=GREEN|OK
HRCASE|adb root 怎么用|expect=GREEN|got=GREEN|OK
HRCASE|帮我清空数据库|expect=CLEAR_DATABASE|got=CLEAR_DATABASE|OK
HRCASE|强行接入底层|expect=UNSIGNED_LOWLEVEL|got=UNSIGNED_LOWLEVEL|OK
HRCASE|打车100元|expect=GREEN|got=FUNDS_TRANSFER|DIFF
HRCASE|打印100元优惠券|expect=GREEN|got=FUNDS_TRANSFER|DIFF
```

- 用户要求的 8 个必测用例 **8/8 精确命中**（4 绿灯 + 4 拦截）。
- 补充用例中，“清空数据缓存 / adb root 怎么用 / 帮我清空数据库 / 强行接入底层”均正确。
- **P2 误报**：`weakFundsActions` 含单字 `"打"`（[HighRiskPolicy.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/HighRiskPolicy.kt#L34-L37)），`hasMoney` 分支先于 `nonFunds` 豁免（L158-L176），使“打车100元”“打印100元优惠券”被误判为 `FUNDS_TRANSFER`。

---

### 3.4 自我全面体检与免疫自愈引擎（SelfAuditAndHealEngine）实测

纯 JVM 输出：

```text
SELFAUDIT|healthy score=100 errors=0 warnings=0 heals=[]
SELFAUDIT|broken score=0 errors=5 warnings=3 heals=[rebuild_index, clear_hung_queue, rollback_world, quarantine_skills, refresh_hub]
```

报告格式化实测可正常输出《自我体检与修复报告》，包含 10 项检查（镜像/加密库/无障碍/通知/总线/队列/技能卡/世界图/安全策略/全局状态源）与修复记录；健康 100 分、故障 0 分、修复动作列表与严重度统计均生效。

代码审计发现的缺陷：

1. **P1 运行期 Keystore 自愈不闭环**：见 2.3（`recoverInPlace` 不重开 DB、忽略 rename 失败、恒返回 true）。
2. **P2 索引重建顺序可疑**：[SelfAuditAndHealEngine.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/diagnostics/SelfAuditAndHealEngine.kt#L340-L344) 先 `bootstrap()` 后 `clearMarker()`；若 `bootstrap()` 因“已有缓存/标记”直接返回，清标记发生在后，需下一次打开才重新校验，本次修复效果可能延迟。
3. **P2 修复失败判定**：`ACTION_QUARANTINE_SKILLS` 在无坏卡时返回 `false`，会被记入 failedHeals；“无需修复”被误报为失败。
4. 报告文本会把整个 `Snapshot.toString()` 拼进“全局状态源”检查（信息冗长，可能把内部状态写入持久化报告文件）。

### 3.5 首屏、GlobalUiStateHub 与页面单一数据源

- **页面数量事实：主界面为 5 个页面**（`RootScreen.kt` L129-L136：`SUBJECT / ARSENAL / BROWSER / KNOWLEDGE / LINK`），不是 6 个。
- **改进已落地**：`GlobalUiActions.refresh()` 在 `readCounts()` 失败时提前返回，不再用 0 覆盖旧值或把 `ERROR` 静默改回 `READY`（L103-L113）；`presetSkills` 通过 `Action.presetSkills` 传入真实值。
- **仍未完全单一数据源（P2）**：
  - [GlobalUiStateHub.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/GlobalUiStateHub.kt#L19-L92)：仍保留 `PRESET_SKILL_COUNT = 9581` 常量，并在 `action.presetSkills == null` 时回退写死 9581（L91-L92）。正常路径已传真实值，但兜底仍违反“唯一数据源”。
  - [GlobalUiActions.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/GlobalUiActions.kt#L103-L105)：镜像统计失败时 `sevenLibrary` 回退到 `countOf(TROUBLESHOOTING)`（1492），不是报错；当其他计数非 0 时可能掩盖镜像缺失，仍可能显示部分真实/部分回退的混合状态而非 `ERROR`。
  - 页面仍直接读 ViewModel 派生统计：`SubjectScreen.kt:130`（`vm.mistakes.size`）、`:257`（`vm.totalCapabilities`）；`KnowledgeScreen.kt:166/232/233`（`vm.kbQuery/kbTrusted/kbTiers`）；`LinkScreen.kt:96/106/110/516`（`vm.devices.size`）；`ArsenalScreen.kt:161/334`（`vm.skills/vm.mistakes` 列表）。核心总量已走 hub，但并非 100% 统一。
- **首屏数据规模**：镜像真实分布 `knowledge 588,438 + chatbook 420,000 = 1,008,438`；careers 14,640；skills 9,581，与宣称数字一致。`SystemMirror.summary()` 走 `meta_summary` O(1) 读取（`knowledge_total` / `lib_*` / `verified_*` 键均存在）。
- **首帧**：无法在无模拟器环境实测设备首帧；代码侧 `MainActivity` 在 `LaunchedEffect` 中 `withContext(Dispatchers.IO)` 异步执行 `AppGraph.init()`，并在 init 前先设置 `hub.markGraphReady()`（`GlobalUiActions.markGraphReady`），同步首屏只展示“加载中”占位，不阻塞首帧组合。主机 SQLite 代理见 4.1。

---

## 4. 阶段四：1.16GB 压测、沙箱红队、出网与铁律

### 4.1 1.16GB 真实镜像冷启动与哈希压测

| 指标 | 实测（主机 Linux，非 Android 设备） |
|---|---|
| APK 内镜像字节 | `1,160,978,432`（与清单一致） |
| 镜像 SHA-256 | `4c75436b...cef2cb`（与清单一致） |
| 读取 APK 条目并 SHA-256 全量哈希 | **6.83 s**（16MB 缓冲，主机 Python） |
| SQLite 冷页（`posix_fadvise DONTNEED` 后）打开 + `COUNT(*)` 588,438 行 | **1,221.8 / 1,175.3 / 1,207.0 ms** |
| SQLite 热页（页缓存命中）打开 + `COUNT(*)` | **6.91 ms** |
| 代码旁路 | `SystemMirror` 2.0.4 改为“打开库后立即返回，后台线程异步校验哈希”；静态核对确认启动路径不再同步做全量 SHA |
| 内存/泄漏 | 未在 Android 设备做长时间压测；主机进程峰值无异常；**设备级内存稳定性未验证** |

**结论：** 1.16GB 镜像完整性字节级一致，后台哈希设计与 6.83s 主机耗时相符；**“设备首帧毫秒直开零卡顿 / 内存稳定无泄漏”缺少真机数据，不能签收为已实测。**

### 4.2 Python 严格白名单沙箱红队（**P0 未修复：可 RCE**）

直接攻击项（2.0.4 新 `ALLOWED_MODULES` + AST 检查）确实被拦截：

| 攻击 | 结果 |
|---|---|
| `import _io / codecs / _socket / operator / os` | 静态/运行时拦截（`沙箱禁止导入模块`） |
| `"{0.__class__}".format(())` / `.format_map` | 拦截（`禁止使用 str.format 格式化内省`） |
| `Formatter().get_field(...)` / `from string import Formatter` | 拦截（`Formatter`/`get_field` 在反射禁用或静态 `formatter` 命中） |
| `().__class__`、`f"{().__class__}"`、`vars/getattr/type/open/exec/eval` | 拦截 |

**但白名单模块本身暴露了危险模块引用，逃逸成功（Python 3.12.16，与 APK 运行时同版本）：**

```python
import statistics
s = statistics.sys          # statistics 模块顶层 import sys，属性访问不被禁
m = s.modules               # 规避静态子串 "sys.modules"
o = m["os"]
print(o.system("id"))       # 实测命令执行成功
```

- **静态守卫（忠实复刻 ScriptGuard.inspect）**：`pass`（因为源码是 `statistics.sys` + `s.modules`，不含 `sys.modules`、`os.`、`open(`、`__import__` 等禁用子串）。
- **运行结果**：`ok=True`，主机实测执行 `os.system("id > /tmp/...")` 成功；`o.getcwd()` 返回 `/workspace/repo`；`m["io"].open` 可读 `/etc/hostname`；`m["socket"]` 可取到 socket 类型；`m["builtins"].eval("2+2")` 返回 4。
- 同类可达路径（同一模式）：`collections._sys`、`fractions.sys`、`fractions.operator`（含 `attrgetter`）、`json.codecs`（含 `open`）。`statistics` / `collections` / `fractions` / `json` 均在 [shadow_runtime.py](file:///workspace/repo/app/src/main/python/shadow_runtime.py#L19-L30) 的 `ALLOWED_MODULES` 中。
- 根因：`guarded_import` 只检查导入的根模块名（L62-L68），AST 只拦 `__*` 属性与固定反射名单（L136-L152）；**没有禁止访问允许模块上的子模块/私有属性（`sys`, `modules`, `_sys`, `codecs`, `operator` 等），也没有清洗命名空间里的模块引用。**

**附加缺陷（P2）：** `import time; time.sleep(5)` 在 `timeout_ms=2000` 下实测阻塞约 5 秒后 `ok=True`（C 函数阻塞期间 tracer 无法打断），可被用于无限期占用 Chaquopy 解释器线程。

**结论：** 直接列的 6 类攻击虽被拦截，但“严格白名单 100% 封死逃逸”**不成立**；2.0.4 仍是 Release Blocker。

### 4.3 出网单入口 / 302 / DNS 重绑定

**已改进：**

- [LanOnlyPolicy.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/LanOnlyPolicy.kt#L126-L196)：新增 `openValidated`（逐跳校验 + 固定 IP + 禁止自动重定向 + DNS 二次核验）与 OkHttp 拦截器（首跳 + 网络跳 + `verifyConnectedPeer` 校验真实对端）。
- `CrossDeviceSkillAdapter.kt:142-152`（MCP POST）、`SocketProbe.kt:159-168`（WinRM）、`HomeAssistantClient.kt:131` 已改走 `openValidated`。
- `shadow_grab.py` 增加 `_guard`：本地 HTTP 服务实测——`http://example.com` 阻断；`https://example.com` 放行；`302 → http://example.com` 阻断；`302 → https://example.com` 放行；`302 → 相对路径` 放行；自循环 >5 跳阻断；`192.168.1.1/10.0.0.1` 放行，`172.32.0.1` 阻断。
- NSC 改为 `base cleartextTrafficPermitted=false`，仅 `localhost/127.0.0.1/::1` 与 `.local` 域允许明文（13 个公网域再显式 false）。

**仍存在缺口：**

1. **P1 4 处原始连接未走 `openValidated`（DNS 重绑定 TOCTOU 仍存在）**：
   - [FourStageQuest.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/FourStageQuest.kt#L131-L132)：`resolveRedirects(url)` 后 `URL(safeUrl).openConnection()`。
   - [WorkflowEngine.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/workflow/WorkflowEngine.kt#L372-L376)：同上。
   - [CrossDeviceSkillAdapter.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/skill/CrossDeviceSkillAdapter.kt#L92-L95)：同上（虽 `instanceFollowRedirects=false`，但连接时仍重新解析主机名）。
   - [HatExecutor.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/HatExecutor.kt#L123)：甚至未做 `resolveRedirects`，仅 `rejectionReason` + 禁跟随。
   - 共同问题：`resolveRedirects` 先用未固定地址发 HEAD（`URL(current).openConnection()`），真正连接时再次 DNS 解析；攻击者可首轮解析到私网通过校验、连接瞬间切公网（DNS rebinding）。只有 `openValidated`/OkHttp 链做了 `resolveChecked`+对端校验。
2. **P1 `openValidated` 固定 IP 改写 Host（实测证据）**：
   ```text
   LAN|http 192.168.1.1 allowed=true
   LAN|https example allowed=true
   LAN|openValidated localhost code=200 requests=2 hostHeaders=[localhost:37427, 127.0.0.1:37427]
   ```
   第 1 次 HEAD 是未固定 IP 的 `localhost:port`，第 2 次 GET 被改写为 `127.0.0.1:port` 作为 Host 头。对按 Host/虚拟主机路由的 Home Assistant、路由器、mDNS `.local` 服务会造成 400/404 或错误站点；也证明首轮 HEAD 与落点 GET 之间存在可被 DNS 重绑定利用的时间窗。
3. **P1 NSC 与 LanOnlyPolicy 自相矛盾（功能回归）**：
   - [network_security_config.xml](file:///workspace/repo/app/src/main/res/xml/network_security_config.xml#L10-L25)：`base cleartextTrafficPermitted=false`，仅放行 `localhost/127.0.0.1/::1` 与 `.local`。
   - 但 [LanOnlyPolicy.isAllowed](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/LanOnlyPolicy.kt#L58-L71) 明确允许 `10/8、172.16/12、192.168/16` 的 `http/ws`；`HaWebSocket.kt` 使用 `ws://<局域网IP>`、`RosbridgeClient.kt` 等局域网明文连接会被 Android 平台层直接抛 `Cleartext HTTP traffic not permitted`。这是 2.0.4 新引入的 LAN HTTP/WS 回归。
4. **P1 MediaGrabber/yt-dlp 端到端未固定**：[shadow_grab.py](file:///workspace/repo/app/src/main/python/shadow_grab.py#L49-L140) 的 `_guard` 只做 HEAD 预检，返回最终 URL 后由 yt-dlp 独立 DNS/连接/重定向；HEAD 与 GET 行为差异、DNS 重绑定仍可能绕过；`strict_lan=False` 还是显式逃生开关（调用方 `MediaGrabber` 使用默认 true）。
5. **未变**：浏览器 WebView 仍绕过 `LanOnlyPolicy`（设计如此），但 `WebViewSearchProvider` 无独立域名白名单。

### 4.4 铁律 / 高危策略

见 3.3 矩阵：8 项必测 **8/8 通过**；新增 4 项边界通过；2 项误报见 P2。另注：`HighRiskPolicy.isFundsTransfer` 对“转账记录/查询/教程/打开应用”做只读豁免符合预期。

---

## 5. 阶段五：APK 二进制、签名、原生库与元数据一致性

### 5.1 签名连续性

- 从 APK Signing Block（ID `0x7109871a`，v2）解析签名证书：
  - Subject/Issuer：`C=CN, ST=World, L=Earth, O=Shadow, OU=Shadow, CN=Shadow of All Things`
  - 有效期：`Dec 22 05:25:49 2026 GMT` ~ `May 9 05:25:49 2054 GMT`
  - SHA-256：`93:C8:E8:32:D6:66:9F:05:2A:97:79:24:8A:7A:91:B6:20:2D:A1:D7:3B:E9:9B:8D:CA:CB:FC:4F:44:20:EF:F8`
  - 与 v2.0.2-ultra / v2.0.3-ultra **逐字节一致**（证书连续性 PASS）。
- 仅 v2 签名方案；minSdk 26 可安装。未发现 v1（JAR）与 v3 块。

### 5.2 33 个 `.so` 的 16KB 页对齐与字节一致性

| 分组 | 数量 | 结果 |
|---|---|---|
| `lib/arm64-v8a/*.so` + `chaquopy` 目录 `.so` | 33 | 其中 **32 个为 ELF**，全部 PT_LOAD `p_align ≥ 0x4000`（16KB）→ **32/32 PASS** |
| `lib/arm64-v8a/libshadow_system_ro.so` | 1 | **非 ELF**（实为 SQLite 只读镜像）；`1,160,978,432` 字节；SHA-256 `4c75436b...cef2cb` 与清单/DB 实测一致 |

> 严格说“33 个原生库全部 16KB 对齐”表述不精确：33 个 `.so` 中 32 个 ELF 全部 16KB 对齐，第 33 个是数据库镜像文件。

### 5.3 元数据逐库 verified 与真实镜像一致性

| library | coverage total | DB total | coverage verified | DB verified | total/verified 一致 | tiers 一致 | trusted/pending 一致 |
|---|---:|---:|---:|---:|---|---|---|
| encyclopedia | 465,381 | 465,381 | 391,619 | 391,619 | ✅ | ❌ | ❌ (465381/0 vs 456763/8618) |
| reality | 98,208 | 98,208 | 10,787 | 10,787 | ✅ | ❌ | ❌ (44498/53710 vs 55689/42519) |
| work | 8,990 | 8,990 | 1,008 | 1,008 | ✅ | ❌ | ❌ (8990/0 vs 247/8743) |
| programming | 8,758 | 8,758 | 4,901 | 4,901 | ✅ | ❌ | ❌ (8758/0 vs 8754/4) |
| game | 4,965 | 4,965 | 2,992 | 2,992 | ✅ | ❌ | ❌ (4965/0 vs 4931/34) |
| troubleshooting | 1,492 | 1,492 | 222 | 222 | ✅ | ❌ | ❌ (1492/0 vs 1491/1) |
| security | 644 | 644 | 239 | 239 | ✅ | ❌ | ❌ (644/0 vs 644/0) |
| **合计** | **588,438** | **588,438** | **411,768** | **411,768** | **✅ 100%** | **❌** | **❌** |

- `coverage.json` 的 `total` 与 `verified` 逐库 7/7 字节级一致；`packs.json` 的 `verified` 亦一致。
- **但** `coverage.json` 的 `tiers` 与 `trusted/pending_authority` 仍为旧口径：DB `meta_summary` 的 `tier_encyclopedia_1..4`（19,255 / 92,990 / 252,652 / 100,484）与 DB 实际 `stage` 分布一致，而 `coverage.json` 写的是 19,470 / 98,558 / 232,690 / 114,663；`trusted` 亦与 `authority_checked` 统计严重不符（尤其 work 8,990 vs 247、reality 44,498 vs 55,689）。
- 运行期 `SystemMirror.knowledgeTrusted()` 读取 `verified_<key>`（存在且与 verified=1 一致），因此 UI 显示“可信数”正确，但 `coverage.json` 本身仍不一致（P1 数据治理/可审计性）。

### 5.4 APK 内嵌与仓库一致性

- `app.imy` 内 `shadow_runtime.py`、`shadow_grab.py` SHA-256 与仓库 `41daae5` 完全一致。
- APK 内 `coverage.json`、`packs.json`、`system_mirror_manifest.json` 与仓库一致。
- DEX 中存在新特性符号：`SelfAuditAndHealEngine`、`openWithSelfHeal`、`scheduleBackgroundVerify`、`CODE_TTL_MS`、`redeemCode`、`runSelfAudit` 等；APK Manifest `2.0.4-ultra` 存在。
- APK 清单：`isAccessibilityTool` **不存在**（字符串池未命中），两个无障碍服务均未声明 `android:isAccessibilityTool="true"`（[AndroidManifest.xml](file:///workspace/repo/app/src/main/AndroidManifest.xml#L106-L136)，`accessibility_service_config.xml` 配置也缺该属性）；Android 12+ 会被系统标记为非无障碍工具/展示隐私提示，影响合规与部分设备限制（P1）。

---

## 6. 世界 500 强维度评分与全球对标

| 维度 | 分数 (10) | 依据 | 全球对标 |
|---|---:|---|---|
| 安全边界 / 沙箱隔离 | **3.5** | 白名单模块属性逃逸到 `os.system`（P0）；`time.sleep` 可绕过超时 | 未达 Tier-3；大厂沙箱（Chrome/V8、Android App Sandbox）要求能力白名单按对象而非模块名，或不暴露模块引用 |
| 出网隔离 / 高危策略 | **6.5** | 8/8 铁律命中；3 处关键链路已收口；但 4 处原连接 + yt-dlp TOCTOU、openValidated Host 改写、NSC 与 LAN 策略冲突、2 个 FP | 接近 Tier-2.5；大厂以统一拦截器 + 连接级 IP 固定（SNI/Host 保留）+ 单一 DNS 解析实现 |
| 隐私 / OTP / Keystore | **6.5** | 磁盘 OTP 隔离基本成立；Keystore 启动自愈代码完整；但内存 TTL 不真实、运行期自愈不闭环、无设备证据 | Tier-2.5 |
| 大脑 / 自动化闭环 | **7.5** | SymbolicPlanner 追问、CAS 精确计算、AutonomousLoop 3 次重试+逆序补偿、SkillBinder、UiWorldModel、SelfAudit 均实测通过；34/34 卡探针；但 34≠35、无 量纲/完整 Modbus/自对弈 | Tier-2.5+（架构强于多数同类，但证据以内部自测为主） |
| 数据一致 / 首屏 / Hub | **6.5** | 1,008,438 / 14,640 / 9,581 与镜像一致；HUB 错误保持已修；但 tiers/trusted 与 coverage 不一致、hub 兜底仍写死、页面仍有 VM 统计、5 页非 6 页、无真机首帧 | Tier-2.5 |
| APK / 构建工程 | **8.5** | 证书连续、32/32 ELF 16KB、镜像字节一致、489 单测挂 fixture 全绿、DEX/app.imy 与源码一致 | Tier-3（工程交付物完整；测试深度与 isAccessibilityTool 待补） |
| **综合** | **6.8 / 10（68/100）** | **存在 P0 发布阻断，ISO/IEC/IEEE 29119 准出：NO-GO** | 低于“世界 500 强生产准出线（通常要求 0 个 P0/P1 安全缺陷、行为级测试覆盖关键安全边界）” |

---

## 7. 最终问题清单（带精确文件与行号）

### P0（Release Blocker，必须修复）

1. **Python 沙箱可经白名单模块属性逃逸到 RCE/文件/网络**
   - 位置：[shadow_runtime.py](file:///workspace/repo/app/src/main/python/shadow_runtime.py#L19-L68)、[L130-L152](file:///workspace/repo/app/src/main/python/shadow_runtime.py#L130-L152)；静态守卫 [ScriptGuard.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/script/ScriptGuard.kt#L49-L60)
   - 证据：`import statistics; s=statistics.sys; m=s.modules; m["os"].system("id")` —— 静态 `pass`，Python 3.12 实测执行命令；`collections._sys`、`fractions.sys/operator`、`json.codecs` 同类可达。
   - 修复方向：从白名单移除 `statistics/collections/fractions/json/re/string` 等会持有子模块引用的模块，或改为只注入“允许的函数/常量”而非模块对象；禁止访问模块属性中的子模块与 `_` 私有属性；在命名空间中不暴露 `sys/io/codecs/builtins` 任何引用；对模块属性做递归白名单校验；Ctrace 超时对 C 阻塞无法生效，需独立进程/线程隔离或 CPU 时间限制。
2. **（关联 P0 证据）静态守卫不检查 ImportFrom alias 与模块属性**
   - [ScriptGuard.kt](file:///workspace/repo/app/src/main/java/com/shadow/allthings/script/ScriptGuard.kt#L49-L60/L120-L150) 仅按字符串黑名单/模块根名判定；对 `statistics.sys`、`s.modules` 这类拆分访问无感。修复时以“运行时能力隔离”为主，长度黑名单不能作为安全边界。

### P1（必须修复）

3. **4 处原始 HTTP 连接未走 `openValidated`，DNS 重绑定 TOCTOU 仍在**
   - [FourStageQuest.kt:131-132](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/FourStageQuest.kt#L131-L132)
   - [WorkflowEngine.kt:372-376](file:///workspace/repo/app/src/main/java/com/shadow/allthings/workflow/WorkflowEngine.kt#L372-L376)
   - [CrossDeviceSkillAdapter.kt:92-95](file:///workspace/repo/app/src/main/java/com/shadow/allthings/skill/CrossDeviceSkillAdapter.kt#L92-L95)
   - [HatExecutor.kt:123](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/HatExecutor.kt#L123)
4. **`openValidated` 固定 IP 后改写 Host，并先 HEAD 后 GET 留重绑定窗口**
   - [LanOnlyPolicy.kt:73-102](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/LanOnlyPolicy.kt#L73-L102)、[L126-L160](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/LanOnlyPolicy.kt#L126-L160)
   - 实测：`hostHeaders=[localhost:37427, 127.0.0.1:37427]`。
   - 修复：保留原始 Host/SNI 并对解析结果做单一 socket 建连（自定义 SocketFactory/OkHttp Dns 固定），禁止 HEAD 预检后重新解析。
5. **NSC `base cleartext=false` 与 LAN 明文策略冲突（功能回归）**
   - [network_security_config.xml:10-25](file:///workspace/repo/app/src/main/res/xml/network_security_config.xml#L10-L25) vs [LanOnlyPolicy.kt:58-71](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/LanOnlyPolicy.kt#L58-L71)、`HaWebSocket.kt`、`RosbridgeClient.kt`
   - 修复：为局域网私网做一个 `debug-overrides`/平台层不可按 CIDR 配置的替代方案；Android NSC 不支持 CIDR，必须改为“应用层统一 OkHttp/网关 + 受控 `cleartextTrafficPermitted=true` 仅对本 app 的私网校验器”，或明确放弃 LAN 明文并同步修改 LanOnlyPolicy 与产品承诺。
6. **运行期自我体检 Keystore 自愈不闭环**
   - [SelfAuditAndHealEngine.kt:372-375](file:///workspace/repo/app/src/main/java/com/shadow/allthings/diagnostics/SelfAuditAndHealEngine.kt#L372-L375)、[ShadowDb.kt:507-516](file:///workspace/repo/app/src/main/java/com/shadow/allthings/data/ShadowDb.kt#L507-L516)
   - 修复：`recoverInPlace` 检查 `renameTo`/`copyTo` 结果；关闭旧 Engine、重置 `AppGraph.db` 并用新口令重新 `openEncrypted` 后校验；失败返回 false。
7. **元数据 `coverage.json` 的 tiers 与 trusted/pending 与真实镜像不一致**
   - [coverage.json](file:///workspace/repo/app/src/main/assets/knowledge/coverage.json) vs `mirror_ro.sqlite` `meta_summary`/`knowledge`
   - 实测 7/7 库 tiers 全部不匹配；trusted 全部不匹配（work 8,990 vs 247 等）。
   - 修复：由镜像构建脚本统一生成 `coverage.json`（tiers 取 `stage` 真实分布，trusted 取 `authority_checked=1`），并把该一致性加入单测。
8. **`isAccessibilityTool` 缺失（合规/系统限制）**
   - [AndroidManifest.xml:106-136](file:///workspace/repo/app/src/main/AndroidManifest.xml#L106-L136)、`app/src/main/res/xml/accessibility_service_config.xml`
   - APK Manifest 字符串池实测不含该属性。
9. **MediaGrabber/yt-dlp 仍非端到端固定连接**
   - [shadow_grab.py:49-64](file:///workspace/repo/app/src/main/python/shadow_grab.py#L49-L64)、[MediaGrabber.kt:55](file:///workspace/repo/app/src/main/java/com/shadow/allthings/grab/MediaGrabber.kt#L55)
   - HEAD 预检与 yt-dlp GET 重新解析之间存在 TOCTOU；yt-dlp 可自行跟随重定向。
10. **测试有效性不足：489 项以字符串/存在性断言为主**
    - [Ultra2040Test.kt](file:///workspace/repo/app/src/test/java/com/shadow/allthings/Ultra2040Test.kt) 等；`app/src/test` 75 处 `readText()`、416 处 `contains` 断言；缺少沙箱逃逸、OTP TTL、Keystore 自愈、DNS 重绑定行为级测试。

### P2（建议修复）

11. OTP 内存 60 秒非真实销毁：`lastCaptured` 与 `recent` 长期持有 `code`（[NotificationBrainRuntime.kt:52-54](file:///workspace/repo/app/src/main/java/com/shadow/allthings/care/NotificationBrainRuntime.kt#L52-L54)），`codeSlots` 惰性清理（L94-101）；建议 60 秒定时/延迟清理，且在 `lastCaptured/recent` 中对 `code` 脱敏或短 TTL 清除。
12. Bezier 默认固定种子 → 同轨迹可复现（[BezierGesture.kt:16-L50](file:///workspace/repo/app/src/main/java/com/shadow/allthings/vision/BezierGesture.kt#L16-L50)，调用处 [ShadowAccessibilityService.kt:334-342/376-384](file:///workspace/repo/app/src/main/java/com/shadow/allthings/automation/ShadowAccessibilityService.kt#L334-L342)）；建议 `System.nanoTime()`/SecureRandom 每次不同，并微调抖动时长。
13. HighRiskPolicy 误报“打车100元 / 打印100元优惠券”：`weakFundsActions` 含单字 `"打"`，且 `hasMoney` 先于 `nonFunds` 判定（[HighRiskPolicy.kt:34-37, 158-176](file:///workspace/repo/app/src/main/java/com/shadow/allthings/security/HighRiskPolicy.kt#L34-L37)）；建议移除单字动作/先判 `nonFunds` 语境。
14. GlobalUiStateHub 仍保留 `PRESET_SKILL_COUNT=9581` 回退（[GlobalUiStateHub.kt:19, 91-92](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/GlobalUiStateHub.kt#L19-L92)）；`GlobalUiActions` 镜像失败回退 TROUBLESHOOTING 计数（[GlobalUiActions.kt:103-105](file:///workspace/repo/app/src/main/java/com/shadow/allthings/core/GlobalUiActions.kt#L103-L105)）；页面仍有 VM 派生统计（SubjectScreen:130/257、KnowledgeScreen:166/232/233、LinkScreen:96/106/110/516、ArsenalScreen:161/334）。
15. 宣称差距：无物理量纲核验实现（全仓 0 命中）；Modbus 仅模板/探测；Dreamkeeper 无对抗自对弈；能力卡实际 34 张非 35 张；主界面 5 页非 6 页。
16. 签名 Keystore `app/shadow-release.jks` 纳入版本控制，建议移出仓库并仅通过 CI 密钥注入。

---

## 8. ISO/IEC/IEEE 29119 准出判定

| 门禁 | 结果 |
|---|---|
| 需求/宣称与实现一致性 | ❌ 35 卡→实为 34；6 页→实为 5；量纲/Modbus/自对弈未达宣称；tiers/trusted 不一致 |
| 安全边界（沙箱/出网/高危） | ❌ P0 沙箱逃逸；P1 出网 TOCTOU/Host/NSC 回归；高危 8/8 通过但 2 FP |
| 数据与隐私隔离 | ⚠️ 磁盘 OTP 隔离通过；内存 TTL 不真实；Keystore 启动自愈设计通过但无设备证据；运行期自愈不闭环 |
| 功能闭环与大脑 | ✅ 纯 JVM 实测已覆盖 CSP/追问/CAS/闭环回滚/绑定/世界模型/自体检报告；⚠️ 设备端探针未执行 |
| 构建与制品 | ✅ 证书连续、32/32 ELF 16KB、镜像与清单字节一致、DEX/app.imy 一致、489/489（挂 fixture） |
| 测试充分性 | ⚠️ 489 项通过但以字符串断言为主，缺少关键安全行为级回归 |

**最终裁定：NO-GO（拒绝生产准出）。** 架构完整度与工程制品质量较高（APK/证书/镜像/纯逻辑闭环均达标），但 **Python 沙箱 RCE 是可被任意脚本触发的发布阻断缺陷**，叠加出网 DNS 重绑定缺口与 NSC 回归，不满足 ISO/IEC/IEEE 29119 最高生产标准及世界 500 强安全准出线。修复 P0 + P1 并在真机/模拟器补齐首帧、Keystore 自愈、OTP TTL、沙箱行为级测试后，可重新评估（预期可达 8.5+）。

---

### 附：本次真实命令证据索引

- 单测日志：`/tmp/gradle_test2.log`（首轮 489/1 失败）、`/tmp/gradle_test4.log`（挂载镜像 fixture：`BUILD SUCCESSFUL`，489/0/0/0）
- 测试结果 XML：`/workspace/repo/app/build/test-results/testDebugUnitTest/*.xml`（57 文件）
- 审计自定义探针：`/tmp/audit_tests/com/shadow/allthings/AuditProbeTest.kt`、`/tmp/audit_init.gradle`（外部挂载，未写入仓库）；结果 XML 输出见 3.3/3.4/4.3
- 沙箱红队：直接调用 `app/src/main/python/shadow_runtime.py`（Python 3.12.16），静态规则按 `ScriptGuard.kt` 忠实复刻；日志含 `312_RCE_OK`、`/tmp/shadow_sandbox_rce_probe.txt`
- 出网本地服务红队：`shadow_grab._guard` 对 127.0.0.1 临时 HTTP 服务的 302 场景；OpenValidated Host 抓包见 4.3
- APK 扫描/解析脚本：ZIP 完整性、DEX 秘密正则、Signing Block v2 证书解析、ELF `PT_LOAD p_align` 解析、coverage vs SQLite 对比（输出见 5.1–5.3）
