# ShadowOfAllThings v2.0.2-ultra · APK 深度解包审计（续）

> 对象：`ShadowOfAllThings-2.0.2-ultra-arm64.apk`（1,046,464,886 B，SHA-256 `7870b4998590179843c2c83c3ac8949e744f9835204b448303c77b85b4dbd4e0`）
> 方法：二进制 AXML 清单解码、DEX 字符串/密钥扫描、Chaquopy `app.imy` 比对、镜像 SQLite 实查、ELF 加固检查。

---

## 1. 安装包与源码一致性（核验通过）
- DEX（`classes3.dex`）命中 v2.0.2 新增代码标记：`expandRepeat`、`resolveRedirects`、`repeat:`、`本机未确认`、`清空全部数据`、`pendingRisk`、`PlanStore` → **APK 确由 36d874a 构建**。
- `assets/chaquopy/app.imy`（zip，1093 条目）内：
  - `shadow_runtime.py` SHA-256 `44425f54…bb0e2b`，与仓库源码**逐字节一致**。
  - `shadow_grab.py` SHA-256 `099f9dd9…a262ee5`，一致。
  - 附带 `certifi` 与 `yt-dlp 2026.12.12`（含 `yt_dlp/extractor` 全量，约 1000 个文件）。
- 结论：不存在“源码修了但 APK 没打包”的错位。

## 2. 二进制 AndroidManifest（APK 实测解码）
| 项 | 值 | 判定 |
|---|---|---|
| package | `com.shadow.allthings` | — |
| versionCode / versionName | 20002 / 2.0.2-ultra | 与 build.gradle 一致 |
| minSdk / targetSdk / compileSdk | 26 / 35 / 35 | 符合 16KB 新规场景 |
| allowBackup | false | 通过 |
| largeHeap | true | 内存策略需注意 |
| extractNativeLibs | **true** | 配合 legacy packaging；安装期解压全部 lib（含 1.16GB 镜像） |
| usesCleartextTraffic | false（但被 NSC 覆盖，见下） | 见第 3 节 |
| debuggable | 未声明 = false | 通过 |
| appComponentFactory | `androidx.core.app.CoreComponentFactory` | 正常 |

**权限（29 项）**：INTERNET / NETWORK / WIFI / POST_NOTIFICATIONS / FOREGROUND_SERVICE(+SPECIAL_USE/MEDIA_PROJECTION/MICROPHONE) / CHANGE_WIFI_MULTICAST_STATE / RECEIVE_BOOT_COMPLETED / WAKE_LOCK / SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM / REQUEST_IGNORE_BATTERY_OPTIMIZATIONS / VIBRATE / RECORD_AUDIO / **QUERY_ALL_PACKAGES** / **SYSTEM_ALERT_WINDOW** / BLUETOOTH(+SCAN/CONNECT) / ACCESS_FINE_LOCATION / Shizuku API_V23 / CAMERA / USE_BIOMETRIC / USE_FINGERPRINT。
- 未见 READ_SMS/READ_CONTACTS/READ_EXTERNAL_STORAGE（权限面克制，符合端侧自动化定位）。
- 商店合规提示：`QUERY_ALL_PACKAGES`、`SYSTEM_ALERT_WINDOW`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`USE_EXACT_ALARM` 属 Google Play 重点审核项；侧载无影响。

**导出组件审查**：
- 必要导出且受系统权限保护：`ShadowImeService`（BIND_INPUT_METHOD）、`ShadowAccessibilityService` / `AssistantAccessibilityService`（BIND_ACCESSIBILITY_SERVICE）、`NotificationBrainService`（BIND_NOTIFICATION_LISTENER_SERVICE）、`ShizukuProvider`（`rikka.shizuku.permission.PROVIDER`）、`SystemJobService`（BIND_JOB_SERVICE）。
- `BootReceiver`：exported=true，但 `onReceive` 开头严格校验 `ACTION_BOOT_COMPLETED` / `ACTION_MY_PACKAGE_REPLACED`（`Receivers.kt:50-54`），其他 App 无法借显式 Intent 触发 → **无越权面**。
- `DiagnosticsReceiver` / `ProfileInstallReceiver`：exported=true 但受 `android.permission.DUMP`（仅系统/shell）。
- 未导出：FileProvider、AlarmReceiver、ImActionReceiver、AutoDistiller$Receiver、ScreenCaptureService、GhostPipService、AssistantBubbleService、ShadowForegroundService、HandsFreeService。
- 结论：**组件暴露面清洁，无新增裸导出高危组件**。

## 3. 网络安全配置（APK 内 `res/8G.xml` 实测解码）
```
network-security-config
  base-config cleartextTrafficPermitted=true
  trust-anchors -> certificates src=system
  domain-config(local) cleartextTrafficPermitted=true
```
- 由于 NSC 的 `base-config` 打开了全量明文，清单里的 `usesCleartextTraffic=false` 不生效；即**平台层允许任意 http 明文，唯一的“仅局域网明文”约束完全依赖代码层 `LanOnlyPolicy`**。
- 结合前一份报告的 P0-3（8 处 `HttpURLConnection` 仍跟随 302 且仅校验初始 URL），该配置使 P0-3 的实际风险更高：一旦某条代码路径漏校验（如 `CrossDeviceSkillAdapter.kt:70-78,121-131`），就是可直接利用的公网明文/SSRF 面。
- 建议：base-config 改 `cleartextTrafficPermitted=false`，仅对 `localhost/127.0.0.1/local` 和私网域名段显式放行（或用 networkSecurityConfig 的 debug-overrides 分离），平台层先挡一层。

## 4. 镜像与元数据真实性（本次最重的新发现）

### 4.1 APK 内 `assets/knowledge/coverage.json` / `packs.json` 与真实 DB 严重不符
实际 DB（与 manifest sha 一致，`mirror_ro.sqlite` 实测）：

| 库 | coverage/packs 宣称 | DB 实测 | 偏差 |
|---|---:|---:|---|
| encyclopedia | 320,000 | **465,381** | +45.4% |
| reality | 100,000 | **98,208** | -1.8% |
| game | 48,685 | **4,965** | **9.8× 注水** |
| programming | 54,205 | **8,758** | **6.2× 注水** |
| security | 32,782 | **644** | **50.9× 注水** |
| troubleshooting | 23,776 | **1,492** | **15.9× 注水** |
| work | 8,990 | 8,990 | 一致 |
| 合计 | 588,438 | 588,438 | 总数真实、分布失真 |

`trusted`/`verified` 同样对不上：
- troubleshooting 宣称 trusted 8,353 → 实际 verified **222**
- reality 42,399 → **10,787**
- programming 28,521 → **4,901**
- game 35,399 → **2,992**
- security 宣称（据 coverage）远高于实际 **239**
- encyclopedia 280,784 → **391,619**（偏低）
- coverage 宣称 reality `pending_authority=51,176`，实际 `authority_checked=55,689`（pending 应为 42,519）

> 结论：APK 里的 `coverage.json`/`packs.json` 是旧版/另一批次的构建元数据，**不能作为真实口径**。而 `meta_summary` 与 DB 四表自洽（465381/98208/…），说明 App 内部计数可信、随包宣传元数据不可信。

### 4.2 领域语义错配（抽样实证）
- `game` 抽样：`游戏是儿童认识新的复杂客体和事件的途径…复演论`、`6-8 个月婴儿交往…以客体为中心阶段` → 实为**心理学/教育学考题**，非游戏策略。
- `security` 抽样：`翻译成文言文…`、`鱼头装束后门有话聊，也属于癌症吗…`、`在域名 www.example.com 后添加…` → 与网络安全无关。
- `programming` 抽样：`创意产业集群化…`、`缺页率…`、`研究效度…` → 通用考试题。
- `troubleshooting` 抽样：`战国时期诸侯争霸…`、`操作系统初始化创建…`、`句子插入…`。
- `encyclopedia` 抽样：`数值乘区模型：伤害公式与边际收益`（来自游戏 wiki）。
- 判定：**总条数 588,438 真实，但“按七大专业领域自动分类”语义标签可信度低**；用户若按领域检索会大量命中不相关考题。P1（数据真实度/品牌信誉），需重新跑分类器或如实标注“自动归类·未校验”，并重建 coverage.json。
- 附带：`skills` 表 9,581 条全部非空（avg 1,194B；fetched 5,051 / original 3,971 / generated_action_chain 559），但 `risk` 列全部为 `safe`（含安全/权限类技能）→ 风险标注字段未启用（P2）。
- `career_cards` 14,640 = template 5,400 + old 799 + work 8,441；样本多为“请详细解释 X”的模板提示词，应按“模板样例/行业 SOP”分口径展示（P1）。
- `assets/kb/work.json` 为 `[]`（种子空，真实 work 数据在镜像），易让静态检查误判 work 库缺失（P2）。

## 5. 第三方 Python 供应链
- `app.imy` 含 `yt-dlp 2026.12.12`（版本较新）+ `certifi`；`shadow_grab.py` 经 `MediaGrabber.kt:32` 直接调用（不受 `ScriptGuard` 沙箱约束，拥有 `os`/网络/文件能力）。
- `MediaGrabber` 接收任意 URL：不受 `LanOnlyPolicy` 约束，yt-dlp 自身会跟随重定向/访问任意站点 → 与“后台仅局域网明文”策略存在口径冲突；若 URL 由语音/AI 自动生成，存在被诱导访问内网/本机地址的 SSRF 面（虽正常用途为公网媒体下载）。
- 建议：`shadow_grab` 入口做 URL 校验（禁止私网/回环/明文 http 白名单策略，或明确豁免并审计）；对 yt-dlp 保持版本升级与输入长度/超时限制。

## 6. 原生库加固抽检（6 个代表库）
| 库 | GNU_STACK | RELRO/BIND_NOW | 其他 |
|---|---|---|---|
| libshadowquickjs.so | RW（NX 生效） | GNU_RELRO + BIND_NOW（Full RELRO） | 无 TEXTREL/RPATH |
| libvosk.so | RW | Full RELRO | 无 TEXTREL |
| libsqlcipher.so | RW | Full RELRO | 无 TEXTREL |
| libpython3.12.so | RW | Full RELRO | 无 TEXTREL |
| libchaquopy_java.so | RW | Full RELRO | 无 TEXTREL |
| libc++_shared.so | RW | Full RELRO | 无 TEXTREL |
- 结论：**原生库加固规范（NX + Full RELRO）**；连同 32/32 16KB 对齐，属于加分项。

## 7. 密钥/隐私泄露扫描
- DEX + `app.imy` 扫描 `ghp_ / sk- / AKIA / AIza / xox?- / -----BEGIN PRIVATE KEY-----`：**0 命中**。
- 无 URL 内嵌凭据；仅有 `192.168.1.x` 示例占位地址（非真实泄露）。
- `assets/chaquopy/cacert.pem`、`certifi/cacert.pem` 为公共 CA 根，正常。
- 结论：**包体层无凭据泄露**。

## 8. 本轮新增 P0/P1 清单

**P0 补充**
- P0-3 升级：APK NSC 实测 base `cleartextTrafficPermitted=true`，平台层不拦明文；收口必须完成（8 处 raw HttpURLConnection + base-config 收紧）。

**P1 补充**
- P1-15 `assets/knowledge/coverage.json`、`packs.json` 与真实 DB 分布不符（game/security/troubleshooting/programming 注水 6–51 倍、trusted 大面积不符）→ 重建元数据，禁止随包发布假口径。
- P1-16 领域语义错配（game/security/programming/troubleshooting 大量通用考题），按领域检索质量失真 → 重分类或明确标注自动归类。
- P1-17 `career_cards` 5,400 条为模板提示词，与“行业 SOP”措辞不符 → 分口径展示。
- P1-18 `shadow_grab`/yt-dlp 绕过 LanOnlyPolicy 且可被 URL 诱导 SSRF → 加 URL 校验与沙箱边界说明。
- P2：`skills.risk` 全量 `safe` 字段失效；`assets/kb/work.json` 空种子易误判；签名仅 v2 无 v3 轮换；Play 政策权限需申报。

---
*附：/workspace/AUDIT_REPORT_v2.0.2-ultra_APK_DEEP.md；仓库代码未修改。*
