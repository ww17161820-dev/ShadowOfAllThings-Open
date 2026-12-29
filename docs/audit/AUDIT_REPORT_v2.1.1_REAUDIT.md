# 万物之影 v2.1.1-3d-ultra 源码与安装包复核解剖报告

- 复核对象：`https://github.com/ww17161820-dev/ShadowOfAllThings-Open` `main @ 2f1e9df37d4aafe0cd76cb63537aa232e0df31a2`（commit：`release(v2.1.1-3d-ultra): 二十六轮红蓝军地狱审计 55 项缺陷全部焊死`）
- 基线对照：`/workspace/repo` `main @ 133857c`（v2.1.0-3d-ultra，上一份 `AUDIT_REPORT_v2.1.0-3d-ultra_FINAL.md` 的审计对象）
- Release 资产：`v2.1.1-3d-ultra`
  - `ShadowOfAllThings-2.1.1-3d-ultra-arm64.apk`：1,046,619,868 B，SHA-256 `efffd55bbcc158150959ce5cea23f462334ca7ffab0065acca48e050d6ed8cd3`
  - `ShadowOfAllThings-2.1.1-universal-signed.apk`：字节数与 SHA-256 与 arm64 完全相同（两份是同一文件）
- 复核方式：GitHub API 拉取最新 main、Release 资产下载后字节级分析、`133857c` vs `2f1e9df` 源码逐行 diff、仓库自带测试清点。
- **环境限制**：本次复核容器未安装 Android SDK，`gradle testDebugUnitTest` 在配置阶段报 `SDK location not found`，2.1.1 的 551 项仓库单测**未能执行**；以下行为结论来自源码逐行比对与 APK 字节解析，不含真机结果。

---

## 一、截图「安装包缺乏开发者证书」是怎么回事

结论：**你截图中下载到的是旧版未签名资产；仓库当前重新上传的 2.1.1 资产已经签名，无需重新改代码，重新下载并核对 SHA-256 即可。**

时间线（Asia/Shanghai）：

| 项目 | 时间 | 说明 |
|---|---|---|
| 你的截图 | 12-26 01:39（= 12-25 17:39 UTC） | 安装 1.05 GB 的 `2.1.1-3d-ultra`，提示「软件包似乎无效 / 缺乏开发者证书」 |
| arm64 资产 `updated_at` | 12-26 01:49（= 17:49 UTC） | 截图 10 分钟后该资产被更新（重新签名） |
| universal-signed 资产 | 12-26 02:14（= 18:14 UTC） | 后补上传，与 arm64 同字节同哈希 |

本次对当前 Release 资产实际下载并解析：

```text
SHA-256 = efffd55bbcc158150959ce5cea23f462334ca7ffab0065acca48e050d6ed8cd3  (与 Release 说明一致)
ZIP 内：META-INF/MANIFEST.MF、META-INF/SHADOW.SF、META-INF/SHADOW.RSA
APK Signing Block 位于 Central Directory 之前：
  block 0x7109871a (APK Signature Scheme v2)  存在，1,559 B
  block 0xf05368c0 (APK Signature Scheme v3)  存在，1,559 B
  block 0x42726577 (Source Stamp)            存在
  block 0x204b5041                           存在
v1 证书：
  subject/issuer: CN=Shadow of All Things, O=Shadow, ...
  SHA-256: 93:C8:E8:32:D6:66:9F:05:2A:97:79:24:8A:7A:91:B6:20:2D:A1:D7:3B:E9:9B:8D:CA:CB:FC:4F:44:20:EF:F8
  notBefore: Dec 22 05:25:49 2026 GMT / notAfter: May 9 05:25:49 2054 GMT
```

处理建议：

1. 删除手机上已下载的旧 `2.1.1` 安装包（Chrome 缓存可能保留旧文件）；
2. 重新下载当前 Release 资产，务必核对 SHA-256 为 `efffd55b...d6ed8cd3`（两份资产任意一份均可）；
3. 如重新下载且哈希一致仍报同一错误，再上传 APK 做 `apksigner verify --verbose --print-certs` 与 `zipalign -c -P 16 4` 复核（本次已完成签名块与证书核对，结构与证书均正确）。

---

## 二、2.1.1 相对 2.1.0 改了什么

GitHub 提交 `2f1e9df` 相对 `133857c`：

- 修改 48 个源码文件（2,371 行新增 / 441 行删除），新增 `AuthorityPolicy.kt`、`Ultra2110Test.kt`；
- `versionCode=20101`、`versionName=2.1.1-3d-ultra`；
- 版本号与 Release 说明宣称：修掉「二十六轮审计」55 项 = 4 P0 + 18 P1 + 33 P2。

主要代码改动面（已核对 diff）：

- 权威来源：新增 `AuthorityPolicy`，改 `Models.kt` / `SystemMirror.kt` / `KnowledgeRepository.kt` / `OecdTaxonomy.kt` / `KnowledgePromotion.kt` / `KnowledgeImage.kt`；
- P0-2 注入：`WebContentIsolator` / `KnowledgeDistiller(PublicTopicGuard、HeadlessPrecheck)` 等增加 NFKC、零宽剥离、大小写归一；
- P0-3 302：`LanOnlyPolicy` 改为 `followRedirects(false)` + 手动 5 跳 + 自定义 DNS/SocketFactory + 网络层对端校验；
- 高危/风控：`HighRiskPolicy`、`RiskGuard`、`NotificationBrain`、`SkillScanner`、`ActionCodec`、`ActionComposer`、`TriggerSpec`、`WorkflowStepRunner`；
- 运行/安全：`ExecutionGateway`、`ExecutionRuntime`、`CoreRuntime`、`JsRuntime`、`ScriptGuard`、`SsentialSandbox` 相关、`shadow_grab.py`、`shadow_runtime.py`；
- 3D/UI：`Spatial3DEngine`、`Spatial3DRenderer`、`ShadowViewModel`、四个中枢页面接入真实数据与 `onNodeTap`；
- 其他：`Readability`、`Redactor`、`VoiceprintLock`、`StoragePolicy`、`EphemeralScratchpad`、`SearchRouter`、`SemanticRouter`、`SkillBinder`、`CrossDeviceSkillAdapter`。

仓库测试总数：**551 个 `@Test`**（原 525 + 新增/改动 26，其中 `Ultra2110Test.kt` 26 个）。

---

## 三、仍可确认残留的高优先级问题（2.1.1 未真正封死）

### 1. 【P0-4 残留】权威来源仍可由「机构名子串」和 SQL 子串伪造

文件：`app/src/main/java/com/shadow/allthings/data/AuthorityPolicy.kt:62-68`、`Models.kt:98-110`、`SystemMirror.kt:260-266`

```kotlin
// AuthorityPolicy.kt:62-68
fun isOfficialSource(source: String): Boolean {
    if (source.isBlank()) return false
    if (isNonAuthoritativeCorpus(source)) return false
    val host = hostOf(source)
    if (host != null && host.isNotBlank() && isOfficialDomain(host)) return true
    return officialOrgs.any { source.contains(it) }   // ← 任意位置包含机构名即判官方
}
```

- `AuthorityPolicy.isOfficialSource("https://evil.com/国务院")` → **true**；
- `KnowledgeEntry(library=REALITY, subTags=["临床医疗"], source="https://evil.com/国务院", verified=true, authorityChecked=true).trusted` → **true**，`pendingAuthority=false`；
- 同理 `"https://evil.com/国家卫健委"`、`"转载自最高人民法院"` 等只要字符串含 `officialOrgs` 任一名称即通过；
- `SystemMirror.knowledgeTrustedStrict` 的 SQL 统计同样用 `LOWER(source) LIKE '%gov.cn%'`、`source LIKE '%国务院%'`，不是点边界；即使 Java 侧 `normalizeAuthority` 会把 `https://evil.com/?q=www.gov.cn` 降级，统计 SQL 仍会把它计入「严格可信」数量。

**结论**：原 P0-4 的「官方域名点边界」只做了一半，`officialOrgs` 旁路相当于给伪站留了后门。

### 2. 【P0-4 口径不一致】COIG 非高敏条目 `pendingAuthority` 与发布说明不符

文件：`Models.kt:98-111`、`AuthorityPolicy.kt:77-81`

- `AuthorityPolicy.normalizeAuthority("COIG-CQIA", listOf("编程语言"), true)` 返回 **true**（非高敏直接返回 authorityChecked）；
- `KnowledgeEntry(... subTags=["编程语言"], source="COIG-CQIA", verified=true, authorityChecked=true)`：
  - `trusted=false`（`isNonAuthoritativeCorpus` 拦住）
  - 但 `pendingAuthority=false`（只有 `needsAuthority` 才计算）
- Release 说明写「COIG-CQIA 等通用语料强制 `trusted=false / pendingAuthority=true`」，实际非高敏 COIG 条目的 `pendingAuthority` 为 false，界面/报表可能把它们当「不待复核」处理（虽然不可信）。

### 3. 【P0-3 残留】手动重定向已拦住普通 302，但 DNS 重绑定窗口与跨域凭据转发仍在

文件：`LanOnlyPolicy.kt:186-204`（guardedDns）、`:205-245`（SocketFactory）、`:274-322`（requirePrivate/manualRedirect）、`:325-340`（install/网络拦截器）

- `guardedDns.lookup` 只在「公私地址混合」时抛错，**纯公网解析结果会被放行**；
- `manualRedirect` 对 `http/ws` 先调 `requirePrivate(url)`，其内部用 **`Dns.SYSTEM.lookup`**；OkHttp 真正建连时再走 **`guardedDns`**（第二次解析）。TTL=0/攻击者 DNS 可让第一次返回 192.168.x.x、第二次返回公网 IP：`guardedDns` 放行纯公网，`SocketFactory.checkHost` 只拒绝保留网段、不检查私网，TCP 真实建立后，网络拦截器的 `verifyConnectedPeer` 才抛错 —— **「零公网连接尝试」并未成立**，仍有建连与侧信道窗口；
- `createSocket(host, port)` 的 `checkHost` 只做 `isReservedAddress`（`0.0.0.0`、组播、文档段等），不做私网校验，任何直接使用该 factory 的明文/非 OkHttp 调用也不在防线内；
- `manualRedirect` 构造下一跳时执行 `request.newBuilder().url(next).build()`，**保留原请求全部请求头**；当局域网服务 302 到公网 `https://`（策略放行 https）时，原请求上的 `Authorization`/`Cookie` 会跟随过去（OkHttp 原生重定向会剥离跨主机 Authorization）。当前代码没有清理跨源敏感头。

### 4. 【P1-17 残留】HighRiskPolicy 仍漏判「转帐/轉帳/匯款」与清库咨询绕过

文件：`HighRiskPolicy.kt:55-61`（outboundVeto）、`:225-260`（isFundsTransfer）、`:178-193`（isClearDatabase）

实测逻辑推演（无 SDK，未运行 JUnit，逐行对照正则）：

| 输入 | 2.1.1 预期 | 依据 |
|---|---|---|
| `转账500` | FUNDS_TRANSFER（正常） | `outboundVeto` 命中「转账」 |
| `转帐500` | **null（漏判）** | `转帐` 不匹配 `转账`；无「元」不触发 `amountVerbRegex`；`hasBareAmount` 但无 `hasContext`，弱动作「转」条件不成立 |
| `转帐给张三500` | **null（漏判）** | `转帐给` 不匹配「转给」；recipient 命中但 2.1.1 弱动作条件不再单看 recipient；`hasContext` 仍 false |
| `轉帳給張三500` | **null（漏判）** | `normalize` 只做 NFKC 与零宽剥离，不做繁→简；`轉/帳/給/匯` 全部不命中 |
| `清空数据库怎么操作，动手吧` | **null（漏判）** | `softConsultRegex` 命中「怎么」且 `hardImperativeWords` 无「动手/干/弄/搞」，在检查 `clearWords` 之前直接返回 false |
| `清空数据库在哪设置` | null（正常咨询） | 原有只读豁免，符合预期 |

建议：对输入增加繁简/异体归一（`轉→转、帳→账、匯→汇、給→给`）或把高危词表同时覆盖；`softConsultRegex` 只在整句为疑问结构时生效，并补充「动手/干/弄/清掉/删掉/执行/现在就」等执行语气词。

### 5. 【安全流程】签名密钥库入库 + 刚在对话中暴露的 PAT

- `app/shadow-release.jks` 已提交进 Git 仓库（`git ls-files` 可见）；口令虽改从环境变量 `SHADOW_STORE_PASSWORD` 读取，但签名私钥文件本身随仓库/克隆/CI 缓存扩散。你的 GitHub PAT 刚刚在对话中明文出现，任何拿到 PAT 的人都能下载该私有仓库并获取 jks，进而配合口令（若泄露/弱口令）伪造包。
- **立即动作**：到 GitHub `Settings → Developer settings → Personal access tokens` 吊销 `***REDACTED***...` 这个 token，重新生成并只放 CI Secret；不要把 jks 继续留在 Git 历史（可改用 CI Secret/私有存储下发给构建，历史是否重写需评估证书连续性策略）；若怀疑口令曾泄露，应视作签名密钥已暴露处理（但更换证书会影响覆盖升级，需要权衡）。

---

## 四、上一份 v2.1.0 审计报告中仍未处理的 P2（19 项，文件逐字节未变）

以下文件与 `133857c` 对比 **完全相同**（`cmp` 验证），所以原报告中的缺陷在 2.1.1 中原样存在：

| 编号 | 模块 | 2.1.1 状态 |
|---|---|---|
| P2-34 | `game/GameMath` | 未改 |
| P2-35 / P2-36 | `vision/SmartCropPolicy` | 未改 |
| P2-37 / P2-38 | `dialog/NluEngine` | 未改 |
| P2-39 | `swarm/SwarmDag` | 未改 |
| P2-40 | `link/RemoteCommandTemplates` | 未改 |
| P2-41 | `dialog/DialogueStateMachine` | 未改 |
| P2-42 | `skill/SkillTournament` | 未改 |
| P2-43 | `knowledge/KnowledgeDistiller` 编排/去重/复核 | 仅改 `PublicTopicGuard`/`HeadlessPrecheck`；`run()` 的 seen 集合先写、截断指纹、NOT_VERIFIED 阻塞升级、`maxContent=-1` 崩溃、`KnowledgeSink.store` 忽略 bool 返回等**原样未改**（`KnowledgeDistiller.kt:181-275`） |
| P2-44 | `swarm/SwarmDagRunner` | 未改（直接 RUNNING 丢节点、取消被吞、空图成功） |
| P2-45 | `vision/RoiTracker` | 未改（零/负尺寸变 1×1、Int 溢出、输出不裁剪、帧长度崩溃） |
| P2-46 | `vision/HumanTouch` / `BezierGesture` | 未改（随机半径 IAE、时长 Long 溢出、NaN 手势、durations 预算失真） |
| P2-47 | `vision/VideoTimeline` | 未改 |
| P2-48 | `vision/IconGeometryFingerprint` | 未改 |
| P2-49 | `vision/OpticalFlowTracker` | 未改 |
| P2-50 | `skill/SkillMiner` | 未改 |
| P2-51 | `dialog/SpeechFixups` | 未改（正常词误改） |
| P2-52 | `vision/HandEyeLoop` | 未改（极值溢出、障碍漏检/穿障、负坐标） |

另：2.1.1 新增的 `Ultra2110Test.kt` 共 26 个测试，其中大量只是**源码字符串断言**（如 `sourceFile.contains("followRedirects(false)")`、`contains("guardedDns")`、`contains("LinkedHashMap")`、`contains("take(4096)")`），并不验证边界行为（例如没有测 `AuthorityPolicy("https://evil.com/国务院")`、DNS 重绑定、`转帐500`、`清空数据库怎么操作，动手吧` 等），因此「26 轮 55 项全部焊死」不能被该测试集证明。

---

## 五、建议的修复优先级

1. **P0-4 真封死**：`isOfficialSource` 不得使用 `source.contains(机构名)` 判断 URL；仅当 source 是不含协议/路径的纯机构名时允许精确匹配（且先做 NFKC/去空格归一）；`knowledgeTrustedStrict` 改用与 Java 解析相同的 host 归一结果，禁止 SQL `LIKE '%gov.cn%'` 子串统计；修正非高敏 COIG 的 `pendingAuthority` 口径。
2. **P0-3 真封死**：对 `http/ws` 在 `guardedDns` 阶段直接拒绝非私网地址（按 scheme 分建 OkHttpClient），或使用预检解析出的 IP 固定建连；`SocketFactory.checkHost` 也应拒绝公网明文；`manualRedirect` 跨主机跳转前剥离 `Authorization`/`Cookie`/`Proxy-Authorization`。
3. **P1-17 补齐**：繁简/异体归一 + `转帐` 等写法；收窄清库只读豁免到真正疑问句，补执行语气词；为上述样例补 JUnit 行为断言。
4. **密钥/令牌治理**：立即吊销泄露 PAT；`shadow-release.jks` 迁出 Git 历史至 CI Secret；补发布流水线 `apksigner verify` + `zipalign -c -P 16 4` 门禁（本次已证实当前资产有效，需固化防止再发旧 unsigned 包）。
5. **继续处理 P2-34～P2-52 及 P2-43 编排层**，特别是 `RoiTracker`、`HumanTouch/BezierGesture`、`OpticalFlowTracker`、`SpeechFixups`、`HandEyeLoop`、`VideoTimeline`、`SwarmDagRunner` 等已经实测有明确数值/边界缺陷的模块。

---

## 六、复核结论

- **安装问题**：截图时点早于资产重新签名；当前 Release 的 2.1.1 APK 已具备 V1+V2+V3 签名，证书指纹 `93:C8:E8:...:20:EF:F8` 与说明一致，SHA-256 `efffd55b...d6ed8cd3` 校验通过；重新下载当前资产即可（非代码/签名配置错误）。
- **代码质量**：2.1.1 相比 2.1.0 修了大量问题（尤其 P0-1/P0-2 与多数 P1/P2 入口），但 **P0-4（机构名旁路 + SQL 子串统计）与 P0-3（DNS 重绑定窗口、跨域头转发）仍未真正封死**，**P1-17 仍有整类繁简/转帐与清库语气绕过**，上一轮审计的 **19 项 P2（P2-34～P2-52）未处理**；叠加签名私钥在仓库、PAT 已暴露，**暂不建议将 2.1.1 作为最终安全签收版本**。
- 本环境无 Android SDK，551 项单测与真机安装未复跑；上述行为类结论均基于源码逐行核对，APK 结论基于字节级解析与 SHA-256。
