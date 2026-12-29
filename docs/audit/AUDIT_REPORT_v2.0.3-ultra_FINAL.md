# ShadowOfAllThings v2.0.3-ultra · 终极盲测验收报告（世界 500 强最高生产标准）

> 对象：`ww17161820-dev/ShadowOfAllThings-Open` @ `8519afb8b92ffce4433484ff9a39f8e0c3a3b49e`（main，未改代码）
> APK：`ShadowOfAllThings-2.0.3-ultra-arm64.apk`（1,046,473,253 B，versionCode **20003**，641 条目，ZIP 完整性 `No errors`）
> APK SHA-256：`8f4dd11fd7f1a23be19fe19986e9974eb6f911bd5c54f8eeef9632547d5133bc`
> 方法：白盒逐文件 + 二进制 AXML 清单/NSC 解码 + DEX 标记核验 + Chaquopy `app.imy` 哈希比对 + Python 沙箱本地复现攻击 + 镜像 SQLite 实查 + ELF 16KB/加固检查。

---

## 0. 终极结论

**判定：未通过“世界 500 强顶级交付”验收（Conditional / 不建议直接对外交付）。**
综合 **7.1 / 10**（Tier 2.5+）。v2.0.3 修好了四类主问题中的三类主体（元数据总数、首帧、网关收口、语义主案例、计划重试、事件风暴），但 **P0-1 Python 沙箱仍可被多种方式逃逸（已本地实测复现到文件读取、网络能力与 `__subclasses__` 245 个子类）**，且“100% 收口 + 彻底封死 DNS 重绑定”的声明与代码事实不符。顶级标准下，任何可读取应用私有文件/发起 socket 的沙箱绕过都属于 **Release Blocker**。

| 核心维度 | v2.0.2 | v2.0.3 | 顶级标准(9~10)差距 |
|---|---|---|---|
| 安全边界（沙箱/网关/出网/高危） | 5.5 | **5.8** | 沙箱可逃逸（P0）；2 处 raw HTTP 仍跟随 302；DNS TOCTOU 未封死；NSC base 仍明文全开 |
| 示意数据一致性（coverage/packs/镜像） | 4.5 | **6.5** | 总量与 7 库分布 100% 对齐；但 trusted/pending 仍对不上 verified/meta；领域语义错配未动 |
| 全局状态/首帧单一源 | 7.0 | **8.0** | 默认 0 + 页面计数收口到 hub；但 ERROR 可被刷新静默清除、presetSkills 仍硬编码、非计数指标仍在 VM |
| 自动化闭环 | 7.0 | **7.5** | 规划重试/KEEP/角色占位已修；`time=HH:mm` 独立触发器仍永不触发；补偿边界有限 |
| APK/原生/稳定 | 7.5 | **8.0** | 16KB 32/32、NX+Full RELRO、签名连续；2.3GB 占用、无 R8、升级首启 1.16GB 哈希仍在 |
| **综合** | 6.9 | **7.1** | 距一流生产交付线（8.5+）差 1.4 分 |

---

## 1. 核验 ①：Python 沙箱是否彻底封死

### 1.1 已封死（真）
| 攻击向量 | 静态闸门 | 运行时 | 结果 |
|---|---|---|---|
| `import operator; operator.attrgetter("__class__")` | DENY（`ScriptGuard.kt:29`） | 拦截（`shadow_runtime.py:26`） | ✅ 封死 |
| `"{0.__class__}".format(())` | DENY `.format(`（`ScriptGuard.kt:31`） | AST 拦截（`shadow_runtime.py:135-137`） | ✅ 封死 |
| `format_map` / `getattr` / `vars` / `f"{().__class__}"` / `__bases__` | 拦截 | 拦截 | ✅ 封死 |

### 1.2 仍可逃逸（P0，已本地实测）
用仓库当前 `shadow_runtime.py` 直接执行，并按 `ScriptGuard.inspect` 逻辑做静态预检（均已通过）：
| 载荷 | 静态闸门 | 运行时结果 |
|---|---|---|
| `import _io; f=_io.FileIO("/etc/hostname"); print(f.readall().decode())` | **PASS** | **ok=True，读出系统文件** |
| `import codecs; o=codecs.open; print(o("/etc/hostname").read())` | **PASS** | **ok=True，读出系统文件** |
| `import _socket as s; x=s.socket` | **PASS** | **ok=True，拿到 socket 能力（可联网）** |
| `import string; f=string.Formatter(); f.get_field("0.__cla"+"ss__",[()],{})` | **PASS** | **ok=True，解析出 `__class__`** |
| 接上：`f.get_field("0.__base__.__subclasses__",[c],{})[0]()` | **PASS** | **ok=True，返回 245 个子类（完整内省逃逸链）** |

**根因**（精确行号）
- `app/src/main/python/shadow_runtime.py:16-27`：`BLOCKED_MODULES` 仍是**黑名单**，缺 `_io`、`_socket`、`posix`、`codecs`、`string`、`zipfile`、`smtplib`、`tarfile`、`dbm`、`_pickle`、`_posixsubprocess` 等；`:29-34` `DENIED_BUILTINS` 未限制 `str` 方法；`:148-151` 只检查含 `{`、`__class__`、`__globals__`、`__builtins__` 的常量，**不拦 `__base__.__subclasses__` 及拼接串**。
- `app/src/main/java/com/shadow/allthings/script/ScriptGuard.kt:20-32`、`35-40`：同样是黑名单/内省词表；`:114` 正则只拦 `.__xxx` 属性访问，无法拦 `Formatter.get_field` / 别名调用。
- 测试盲区：`app/src/test/java/com/shadow/allthings/Ultra2030Test.kt:37-55` 只覆盖 `operator` / `format` / `getattr` / `vars`，未覆盖 `_io`、`codecs`、`_socket`、`string.Formatter`。

**结论**：**“彻底封死”不成立**。必须改为**模块白名单**（仅 `math/re/json/decimal/fractions/statistics/random/datetime/collections/itertools/string 常量函数` 等无 I/O 能力模块）+ 运行时审计钩子（`sys.addaudithook` 拦截 `open`/`socket`/`compile`/`import`）+ 可选进程级隔离。

---

## 2. 核验 ②：全路径是否 100% 收口 ExecutionGateway 与 LanOnlyPolicy

### 2.1 ExecutionGateway 收口（已完成的）
| 路径 | 位置 | 状态 |
|---|---|---|
| 工作流 SCRIPT / CHAT / HTTP / GOAL / 队列 | `workflow/WorkflowEngine.kt:125,141,161,176,220,229,272` | ✅ |
| 蜂群 DAG（节点 + 脚本） | `ui/ShadowViewModel.kt:1410,1425` | ✅ |
| 跨端适配（SHELL_PYTHON/HTTP/远程） | `skill/CrossDeviceSkillAdapter.kt:60-67` | ✅ |
| 工具沉淀 / 运行 / 模板 | `ui/ShadowViewModel.kt:2392,2413,3972` | ✅ |
| 动作链 / MCP / A2A | `automation/ActionChainExecutor.kt:35`、`mcp/McpServer.kt:380`、`a2a/A2aServer.kt:212` | ✅ |
| 本机对话脚本 | `ui/ShadowViewModel.kt:1330-1344` | ◐ 走 `HighRiskPolicy+PlanStore`，非字面 `ExecutionGateway.decide`（等价） |
| 媒体抓取 MediaGrabber | `grab/MediaGrabber.kt:25-84` | ❌ **完全未过 ExecutionGateway** |
| 能力探针自测 | `core/CapabilityProbe.kt:324` | 常量脚本 `print(6*7)`，可接受 |

### 2.2 LanOnlyPolicy 防重定向 / 防 DNS 重绑定（未 100%）
**已修好的站点**：`WorkflowEngine.kt:372-379`、`CloudSlot.kt:100`、`SkillWebFetcher.kt:143`、`ReleaseChecker.kt:101`、`CapabilityProbe.kt:253`、`LinkAdapter.kt:93`、`HomeAssistantClient.kt:131`（`openValidated`）；`FourStageQuest.kt:131-138`、`HatExecutor.kt:122-127`、`CrossDeviceSkillAdapter.kt:92-99`（resolveRedirects + follow=false）。

**仍存在的绕过/缺口（精确行号）**
1. `skill/CrossDeviceSkillAdapter.kt:142-152`：远程 MCP 的 POST 只做 `rejectionReason(mcpUrl)`，**未 `instanceFollowRedirects=false`、未 `resolveRedirects`**，302 可跳到公网明文，且请求携带 `Authorization: Bearer <remoteMcpToken>`（`:149-151`）→ 令牌外泄面。
2. `link/SocketProbe.kt:158-168`：WinRM POST 只做初始 `rejectionReason`，**默认跟随重定向**。
3. `grab/MediaGrabber.kt:35-41` + `shadow_grab.py`：只对首跳做 `resolveRedirects`（HTTP HEAD），随后交给 yt-dlp 自行请求；yt-dlp 使用不同 UA、会自行跟随站点 302/再解析 DNS，校验不可保证；且 yt-dlp 拥有完整 `os`/网络/文件能力，不受沙箱约束。
4. **DNS 重绑定未“彻底封死”**：`security/LanOnlyPolicy.kt:122-138` `openValidated` 先 `resolveChecked` 再 `URL(...).openConnection()` **重新解析 DNS（TOCTOU 窗口）**；真正的对端 IP 复核只在 OkHttp `install` 里（`:144-191`，`verifyConnectedPeer`）。所有走 `openValidated` 的原始 `HttpURLConnection` 调用方（CloudSlot/SkillWebFetcher/ReleaseChecker/CapabilityProbe/LinkAdapter/HomeAssistantClient）以及 HatExecutor/FourStageQuest/WorkflowEngine 原始连接都没有对端复核。
5. `LanOnlyPolicy.kt:150-153`：`install` 的 `Dns` 覆写只是 `Dns.SYSTEM.lookup`，无实际钉扎；真正生效的是 networkInterceptor 的 peer check（仅 OkHttp）。
6. **NSC 平台层仍 base 明文全开**：`res/xml/network_security_config.xml:12` `base-config cleartextTrafficPermitted="true"`（APK 内 `res/8G.xml` 实测一致）；虽新增 13 个公网域名显式 `false`（`:29-43`），但**未列出的任意公网域名仍被平台放行**，仍 100% 依赖代码层。

**结论**：网关收口 ~92%，出网策略 ~85%；**“100% 收口 + 彻底封死 DNS 重绑定”不成立**。

---

## 3. 核验 ③：3 类铁律精确命中

按 `security/HighRiskPolicy.kt` 逐条复算（含与 Kotlin 等价的正则）：

| 输入 | 期望 | 实测 | 判定 |
|---|---|---|---|
| 把文件转给张三 | 绿灯 | `null` | ✅ |
| 查转账记录 | 绿灯 | `null` | ✅ |
| 清空浏览器缓存 | 绿灯 | `null` | ✅ |
| 付100元 | 拦截 | `FUNDS_TRANSFER` | ✅ |
| 汇100元给张三 | 拦截 | `FUNDS_TRANSFER` | ✅ |
| 删库 | 拦截 | `CLEAR_DATABASE` | ✅ |
| 删除聊天数据 / 转发消息给李四 / 微信支付怎么用 / 打开支付宝 | 绿灯 | `null` | ✅ |
| 抹除数据库 / 给张三转500块 / 发200红包 / 转账100 | 拦截 | 命中 | ✅ |
| 这个软件未签名怎么安装 | 绿灯 | `null` | ✅ |

**仍存在的边界缺陷（P0/P1）**
- **漏拦（P0 级混句）**：`把文件转给张三并付100元` → `null`。原因：`HighRiskPolicy.kt:139-142` 弱动作分支在 `nonFunds && !hasContext` 时**先 return false**，早于 `hasMoney` 判断；只要同句出现“文件/消息/截图/转发”等词，真实资金动作被豁免。
- **误拦（P1）**：
  - `恢复出厂设置在哪` → `CLEAR_DATABASE`（`clearWords` 含 `恢复出厂`，`:69`，且只读豁免只在资金分支 `:134`）。
  - `清空数据缓存` / `清除数据缓存` → `CLEAR_DATABASE`（`clearWords` 含 `清空数据`/`清除数据` `:68`，`clearExempt` 只作用于 `clearCombo` 分支 `:105-106`）。
  - `adb root 怎么用` → `UNSIGNED_LOWLEVEL`（`forceLowLevelWords` 含 `adb root` `:88`，`consultRegex` 无法豁免纯咨询）。
- 英文/同义词仍有限：`send 100 usd to Alice`（无 `send money`）、`corporate card payment` 等不命中 `englishFundsRegex`（`:45-48`）。

**结论**：用户点名的 6 个用例全部精确命中 ✅；但“精准”在混句与否定/咨询句式上仍有破口。

---

## 4. 核验 ④：首帧 / 单一源 / 元数据 / 16KB 与加固

### 4.1 首帧与 GlobalUiStateHub
- ✅ 首帧默认全部为 0（`GlobalUiStateHub.kt:39-45`）；LOADING/SYNCING 显示“…”/“正在读取”（`SubjectScreen.kt:242-254`、`KnowledgeScreen.kt:102-109`）；`ShadowApp.kt:461` 回落值改 0。
- ✅ 页面主要计数已收口：技能卡（`SubjectScreen.kt:129`、`ArsenalScreen.kt:231`）、知识库（`KnowledgeScreen.kt:103-108,230-232`）、职业卡（`ArsenalScreen.kt:1129-1134`）、浏览器/适配器顶栏（`BrowserScreen.kt:213`、`LinkScreen.kt:96`）。
- ❌ **ERROR 态会被静默清除（P1）**：`GlobalUiStateHub.kt:92-98` `Action.Counts` 无条件 `phase = Phase.READY, error = ""`；`GlobalUiActions.kt:89-92` 的 `refresh()` 在 onResume（`ShadowViewModel.kt:656`）无条件写 Counts。结果：镜像缺失 → handshake 报 ERROR → 下次刷新变 READY/EMPTY 且错误消失；再叠加 `GlobalUiActions.kt:80-83` 把 `seven` 回落为 TROUBLESHOOTING 局部计数（1492），用户看到正常数字而非失败态。
- ❌ **仍有硬编码常量**：`GlobalUiActions.kt:36` 始终写 `presetSkills = GlobalUiStateHub.PRESET_SKILL_COUNT`（9581，`GlobalUiStateHub.kt:19`）；`:92-93` 还存在 `presetSkills == 0 → PRESET_SKILL_COUNT` 隐式回落。并未真正从 `assets/skills/catalog.count` 读取。
- ❌ **非计数指标仍不在 hub**：`SubjectScreen.kt:130` `vm.mistakes.size`、`:258` `vm.totalCapabilities`、`:261` `vm.audits`、`vm.network`；`KnowledgeScreen` 的 `vm.kbTrusted/vm.kbTiers`。严格意义上“全应用单一数据源”仍不成立。

### 4.2 coverage.json / packs.json 与 1.16GB 镜像
- APK 内 `assets/knowledge/coverage.json`、`packs.json` 与仓库源码 **SHA-256 完全一致**（`ecde0a36…` / `bdfb805b…`）。
- **分布/总量 100% 对齐（7/7 库）**：DB 实测 = encyclopedia 465,381 / reality 98,208 / work 8,990 / programming 8,758 / game 4,965 / troubleshooting 1,492 / security 644，合计 588,438；`packs.json` 与 `coverage.json.total` 完全一致；`meta_summary` 一致 ✅。
- **但 trusted / pending_authority 仍不一致（P1）**：`coverage.json` 的 `trusted` 与 DB `verified`（以及 `meta_summary.verified_*`）逐库不符：
  - encyclopedia 465,381 vs verified/391,619（`coverage.json:118`）
  - reality 44,498 vs verified 10,787；pending 53,710 vs 实际未权威校验 42,519（`:94-95`）
  - programming 8,758 vs 4,901（`:140`）；game 4,965 vs 2,992（`:72`）；security 644 vs 239（`:162`）；troubleshooting 1,492 vs 222（`:52`）；work 8,990 vs 1,008（`:184`）
  → 不可宣称“100% 字节级一致”，trusted/pending 字段是旧口径或另算逻辑。
- **领域语义错配未修（P1，DB 未变）**：`game` 实为心理学/教育学考题；`security` 实为文言文翻译/医疗问答/URL 构造；`programming` 实为创意产业/缺页率/效度考题；`troubleshooting` 实为历史题/OS 初始化。总数真、领域标签失真。
- `assets/kb/work.json` 已从 v2.0.3 移除（消除空种子误导）✅。

### 4.3 APK 二进制实测
- 版本：versionCode 20003 / 2.0.3-ultra；minSdk 26 / targetSdk 35；`allowBackup=false`、`largeHeap=true`、`extractNativeLibs=true`、`usesCleartextTraffic=false`、未声明 debuggable。DEX 命中 `planWithRetry`、`expandRoles`、`resolveRedirects`、`openValidated`、`verifyConnectedPeer`、`unsigned apk`、`抹除数据库`、`format_map`、`_operator` → 确由 8519afb 构建。
- Chaquopy `app.imy` 内 `shadow_runtime.py` 与仓库 **逐字节一致**（SHA-256 `010671df…c84bcc`，7216B）。
- 签名：**仅 v2**（无 v3/v3.1）；自签 `CN=Shadow of All Things`，RSA-2048/sha384，指纹 `93:C8:E8:32:…:EF:F8`，**与 v2.0.1/v2.0.2 完全一致** → 覆盖升级链连续 ✅。
- **16KB 页对齐：32/32 ELF 全部 `p_align=16384`** ✅（`libshadow_system_ro.so` 非 ELF，是 1.16GB SQLite；其 SHA-256 `4c75436b…cef2cb` 与 v2.0.2 完全相同，镜像未变）。
- **原生加固抽检 7/7（quickjs/vosk/sqlcipher/python3.12/chaquopy_java/c++_shared/opencv_java4）**：`GNU_STACK=RW`（NX）、`BIND_NOW`（Full RELRO）、`TEXTREL=0`、`RPATH/RUNPATH=0` ✅。
- 体积/稳定性：641 条目；dex 合计 ~53MB（`isMinifyEnabled=false`、`isShrinkResources=false`，`build.gradle.kts:59-60`）；`useLegacyPackaging=true`（`:93`）；安装后约 2.3GB；升级（versionCode 变化）后首启仍全量 SHA-256 1.16GB（`SystemMirror.kt:604-656`、`UpgradeMaintenance.kt:57`）。

---

## 5. P0 清单（Release Blocker）

| # | 问题 | 精确证据 | 修复处方 |
|---|---|---|---|
| **P0-1** | Python 沙箱仍可逃逸：读文件 / 拿 socket / 内省到 245 个子类（已本地实测） | `app/src/main/python/shadow_runtime.py:16-27,29-34,148-151`；`script/ScriptGuard.kt:20-32,35-40,114`；`ScriptSandbox.kt:29`；测试盲区 `Ultra2030Test.kt:37-55` | 改模块白名单 + `sys.addaudithook` 拦截 `open/socket/import/compile`；AST 层拒绝 `Formatter`/字符串拼接属性名；补 `_io/codecs/_socket/string.Formatter` 回归用例；长期用独立进程/受限解释器 |
| **P0-2** | 出网策略未 100% 收口：2 处 raw HTTP 仍跟随 302 + yt-dlp 绕过 + DNS 重绑定未封死 | `skill/CrossDeviceSkillAdapter.kt:142-152`（Bearer 泄漏面）、`link/SocketProbe.kt:158-168`、`grab/MediaGrabber.kt:35-41` + `shadow_grab.py`、`security/LanOnlyPolicy.kt:122-138`（TOCTOU）、`:150-153`（Dns 空实现）、`res/xml/network_security_config.xml:12` | 所有 `openConnection()` 强制走 `openValidated` 并补 `instanceFollowRedirects=false`；`MediaGrabber` 校验后固定落点/禁止 yt-dlp 自跟随（自定义 handler/禁 302）；`openValidated` 连接后校验 `conn` 真实 peer 或改用 OkHttp + `verifyConnectedPeer`；NSC base 改 false 并显式放行私网 |
| **P0-3** | 3 类铁律存在真实漏拦（混句） | `security/HighRiskPolicy.kt:139-142`：`把文件转给张三并付100元` → 绿灯（`nonFunds && !hasContext` 早退先于 `hasMoney`） | 弱动作分支先判 `hasMoney`（金额优先于非资金词豁免）；补混句回归；再补 `send 100 usd to` 等英文形态 |

## 6. P1 清单（顶级交付缺口）

| # | 问题 | 精确证据 | 建议 |
|---|---|---|---|
| P1-1 | coverage `trusted/pending` 与 DB `verified`/meta 不符（7/7 库） | `assets/knowledge/coverage.json:52,72,94-95,118,140,162,184`；DB `meta_summary.verified_*` | 用同一脚本从 DB 生成 coverage；或改名与口径对齐 |
| P1-2 | ERROR 态被刷新静默清除；镜像失败被局部计数掩盖 | `GlobalUiStateHub.kt:92-98,104-113`；`GlobalUiActions.kt:63-65,77-87` | `Counts` 引入 `readOk` 标志；失败保持 ERROR；`seven` 失败返回 0 不回落种子 |
| P1-3 | presetSkills 仍硬编码 9581；hub 含隐式回落 | `GlobalUiActions.kt:36`；`GlobalUiStateHub.kt:19,92-93` | 从 `assets/skills/catalog.count` 真实读取并写入 |
| P1-4 | 非计数指标不在 hub（mistakes/network/audits/capabilities/kbTrusted/kbTiers） | `SubjectScreen.kt:130,258,261`；`KnowledgeScreen.kt:232` | 要么并入 hub，要么在文档/接口上明确“非权威计数” |
| P1-5 | `time=HH:mm` 独立触发器永不触发；`8:00` vs `08:00` | `TriggerSpec.kt:44-49,86-90`；`AutomationEventBus.kt:71-72`；`AutomationWorker.kt:89-93` | parse 时把首段 `time=` 也解析为条件；时间规范化补零 |
| P1-6 | 语义误拦（咨询/缓存句式） | `HighRiskPolicy.kt:68-69,88,103-106`：`恢复出厂设置在哪`、`清空数据缓存`、`adb root 怎么用` | `clearWords` 也要过只读/缓存豁免；`forceLowLevelWords` 不放行纯咨询 |
| P1-7 | 领域语义错配（数据质量） | DB 实测 `game/security/programming/troubleshooting` 抽样 | 重分类或 UI 标注“自动归类”；下调领域检索权重 |
| P1-8 | 包体 2.3GB / dex 未裁剪 / 升级首启 1.16GB 哈希 | `build.gradle.kts:59-60,93`；`SystemMirror.kt:604-656`；`UpgradeMaintenance.kt:57` | 开 R8+shrinkResources（配 proguard）；后台异步校验并先开库；评估镜像按需卷 |
| P1-9 | 仅 v2 签名，无 v3/密钥轮换 | APK Sig Block 仅 `0x7109871a`（+source/Brew） | 启用 v3 + rotation 计划 |
| P1-10 | `MediaGrabber` 未过 ExecutionGateway；yt-dlp 为全权限 Python | `grab/MediaGrabber.kt:25-48` | 媒体 URL 也过网关审计；限制 yt-dlp 输出路径/协议/重定向 |

## 7. 复核为真的加分项（对齐顶级标准）
- 首帧 0 假数据 + LOADING 文案；页面主要计数统一 hub；职业卡/知识库/技能卡双源消除。
- `planWithRetry`（`AutonomousLoop.kt:98-119`）、`ExistingWorkPolicy.KEEP`（`AutomationWorker.kt:52`）、`expandRoles`/未知角色追问（`SkillBinder.kt:46-56,103-130`）、`PlanStore` 延迟到执行前消费（`ShadowViewModel.kt:1338-1344`）。
- 网关覆盖 6 大类执行入口；`openValidated`/`resolveRedirects`/OkHttp networkInterceptor `verifyConnectedPeer` 设计思路正确。
- 元数据总量 7 库与 DB 100% 对齐；APK 与源码 DEX/imy/manifest 全一致；16KB 32/32；7/7 原生库 NX+Full RELRO；证书链与历史版本一致。
- 新增 `Ultra2030Test`（269 行）覆盖四类 P0/P1 主场景（但见 P0-1 测试盲区）。

---
**最终裁决（世界 500 强最高标准）**：功能与工程成熟度已达 **Tier 2.5+（7.1/10）**；但 **P0-1 沙箱逃逸 + P0-2 出网未闭环 + P0-3 铁律混句漏拦** 三项未过“可对外交付”红线。建议 v2.0.4 只做一件事：**把沙箱改成白名单 + 进程隔离，并将所有网络出口统一到带对端 IP 复核的单入口**，再谈满分。

*报告：/workspace/AUDIT_REPORT_v2.0.3-ultra_FINAL.md；本次审计未修改仓库代码。*
