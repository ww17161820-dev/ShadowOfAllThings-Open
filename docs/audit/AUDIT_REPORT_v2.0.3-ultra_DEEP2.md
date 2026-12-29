# ShadowOfAllThings v2.0.3-ultra · 续审（APK 二进制深扫 + 代码纵深）

> 对象：`8519afb` 源码 / `ShadowOfAllThings-2.0.3-ultra-arm64.apk`（1,046,473,253 B，versionCode 20003）
> 范围：上一份终极盲测（P0-1 沙箱、网关收口、元数据、16KB）之外的**剩余攻击面**：组件暴露、Intent/PendingIntent、WebView、无障碍/通知/输入法隐私、密钥与 DB、特权通道、MCP/A2A 本地服务、依赖与原生库全量加固。

---

## 1. APK 二进制复核（新增结论）

| 项 | 结果 |
|---|---|
| 组件暴露 | Launcher 仅 MAIN/LAUNCHER，**无 deep link**；Accessibility/IME/NotificationListener/ShizukuProvider/SystemJobService 均受系统权限保护；BootReceiver 校验 `BOOT_COMPLETED|MY_PACKAGE_REPLACED`；其余全部 `exported=false`。✅ |
| PendingIntent | 全量 `FLAG_IMMUTABLE`（ScreenCaptureService/Dreamkeeper/AutoDistiller/ImAutoReply/AlarmScheduler/Notifier）。✅ |
| WebView | 无 `addJavascriptInterface`、无 `setAllowUniversalAccessFromFileURLs`、无 `onReceivedSslError` 放行；浏览器 `allowFileAccess=false`、`mixedContent=NEVER`。⚠ 隐藏搜索/云端 WebView 开启 third-party cookies 并复用浏览器 Cookie。 |
| 清单属性 | versionCode 20003 / 2.0.3-ultra；minSdk 26 / targetSdk 35；`allowBackup=false`、`largeHeap=true`、`extractNativeLibs=true`、未 debuggable。 |
| 原生库全量 | **32/32 ELF 16KB 对齐**；31/32 NX+Full RELRO、无 TEXTREL/RPATH；仅 `libsqlite3_python.so` 带 `RUNPATH=/usr/local/lib`（Chaquopy 构建残留，Android 上无该目录，风险低）。 |
| 密钥/字符串扫描 | DEX 无 `ghp_/sk-/AKIA/AIza` 等凭据；`X509TrustManager/HostnameVerifier` 命中来自 OkHttp/Conscrypt 等库，源码无自定义 TrustManager/HostnameVerifier。 |
| 依赖版本 | okhttp 4.12.0、sqlcipher 4.6.1、webkit 1.12.1、work 2.9.1、shizuku 13.1.5、rhino 1.7.15、opencv 4.12.0、jna 5.18.1、mlkit OCR 16.0.1、vosk 0.3.75（均较新）；**paho mqttv3 1.2.5（2020 年产物，偏旧）**。 |
| 其他 | `isMinifyEnabled=false`/`isShrinkResources=false` 未变；2.3GB 安装占用；签名 v2-only。 |

---

## 2. 新发现（按严重度）

### P1-1 任意通知可触发无人值守屏幕动作（含打开系统设置）
- `care/NotificationBrainRuntime.kt:36-63,77-115,117-123`：任何 App 的 `StatusBarNotification` 只要文本命中 `验证码/取件` 且含 4–8 位数字，就进入 `triggerCareerCard()`；`careers.search(query, limit=1)` 命中即**自动执行整条职业卡动作链**（`chain.execute(card.goal, steps)`，无冷却、无来源包白名单、无用户二次开关）。
- 实测镜像中唯一命中「验证码」的卡：`id=8751 [行业实战] 业务逻辑 / 越权 / 验证码 / 支付篡改`，解压 `steps` 为：
  `OPEN_APP 系统设置 → VISION_READ → CHAT → SCRIPT(python) → NOTIFY`。
- 结果：收到一条普通验证码短信/推送 → 前台被拉起**系统设置**并执行读屏；到 `CHAT`/`SCRIPT` 步骤时 `AccessibilityBridge.perform` 不支持（`automation/AccessibilityBridge.kt:509-560` `else -> false`）才失败 → 触发失败回滚/错题记录。属于真实的**误触发无人值守动作**，且通知文本参与选卡，存在被恶意应用诱导触发的注入面。
- 修复：通知来源包白名单 + `career_sop` 二次确认/冷却（如 60s）+ 禁止由通知直接跑含 `OPEN_APP/SCRIPT` 的卡；`triggerCareerCard` 仅允许显式标记 `notification_safe` 的卡；`perform` 对 `SCRIPT/CHAT/HTTP` 明确返回“需走网关”而不是 `false` 混在动作链里。

### P1-2 验证码被落盘，与“用完即焚不落盘”注释矛盾
- `care/NotificationBrainRuntime.kt:9-10` 注释称“验证码/取件码只存在内存（用完即焚），不落盘”；实际 `:47-59` 调用 `crossAppMemory.remember("$nodeId-code", pkg, "验证码/取件码", it)`。
- `memory/CrossAppMemoryGraph.kt:41-52` 的 `addNode` 执行 `store.insert("cross_app_nodes", ...)` → 写入 SQLCipher `shadow_user_rw.db`（加密但仍持久化）；`recent` 还保留最近 30 条含验证码原文（`:24,43-46`），`lastCaptured` 持引用。
- 修复：验证码不写 `cross_app_nodes`；如需记忆只存哈希/掩码；`recent` 对 code 脱敏；明确 TTL 清理；同步修正注释。

### P1-3 无障碍服务未声明 `isAccessibilityTool` 且全量跨应用读屏
- `app/src/main/AndroidManifest.xml:106-117,125-136` 两个无障碍 service 均无 `android:isAccessibilityTool`；`res/xml/accessibility_service_config.xml` 与 `assistant_accessibility.xml` 无 `packageNames` 限定，`canRetrieveWindowContent=true`、`flagReportViewIds`、`canPerformGestures=true` → 全应用窗口内容可读。
- 风险/合规：Android 12+ Play 无障碍政策要求声明工具属性与用途说明；未声明 `isAccessibilityTool` 会被系统按“非工具”限制/警示。建议补 `android:isAccessibilityTool="true"`（并准备 Play 声明），增加“仅对指定应用生效”选项与显著隐私提示。

### P1-4 Keystore 解封失败 → 换口令 → 数据库打不开且无恢复路径
- `core/KeystoreVault.kt:71-82`：`dbPassphrase()` 解密失败时**静默生成新 32 字节口令**并覆盖 `db_passphrase_v1`。
- `data/ShadowDb.kt:59-66,69-87`：用新口令 `CipherDb.openOrCreateDatabase(file, passphrase)` 打开既有 SQLCipher 库 → 抛“file is not a database”。
- `core/ShadowApp.kt:302-327`：`coreOk` 失败 → `init` 直接 return，`ready=false`，启动页仅展示错误；无“重建库/导出/重试”路径，旧数据不可恢复。
- 修复：解密失败不得覆盖原口令；提供显式“重建加密库（保留备份）/ 重试解码”流程；把 Keystore 失效纳入 UpgradeMaintenance 的恢复分支并上报。

### P2 级问题（补齐清单）
1. `a2a/A2aServer.kt:373-382` `readLine` 无长度上限、`:136-147` 头循环无条数上限 → 本机未认证即可打爆内存（Token 校验在后）；`:57,231-252` `tasks` 只增不减；`:231` 用客户端传入 `id` 覆盖任务记录。建议：头/行限长 8KB、限 64 头、任务 TTL/LRU、服务端生成 taskId。
2. `mcp/McpServer.kt:373-376` `toolId = name.substringAfterLast('_')` 不校验 `shadow_tool_` 前缀（任何 `x_3` 都能映射到工具 3）；`:137-149` 头循环无上限。建议严格匹配 `shadow_tool_<id>` 并限头数。
3. `automation/ActionChainExecutor.kt:189-198` `rollback(compensations)` 直接 `runStep`，绕过 `ExecutionGateway`；虽补偿步由内部生成，仍应复核。
4. `search/WebViewSearchProvider.kt:55-58`、`core/CloudAiWebRunner.kt:106-109` 开启 `setAcceptThirdPartyCookies(true)` 并复用全局 Cookie；后者未显式 `allowFileAccess=false/allowContentAccess=false`（依赖 targetSdk 默认）。建议关闭三方 Cookie、单独 Cookie 隔离、显式关 file/content 访问。
5. `runtime/CoreRuntime.kt:140-181` `WebContentIsolator` 是关键词/正则级提示隔离（`injectWords`、`sanitizeHtml`），可被改写/多语种绕过；只能算纵深防御，不宜称“隔离”。
6. `ime/ShadowImeService.kt:192-210` 剪贴板哨兵把主剪贴板原文直接填入输入框（无 `Redactor`），状态栏还显示前 24 字符；仅手动点执行，但易误触敏感内容（验证码/密码）。建议先脱敏、截断、加二次确认。
7. `privilege/PrivilegeChannel.kt:190-198` `SshDesktop` 的 `describe` 仅含 target，不含 payloadJson，单独调用时 `HighRiskPolicy` 看不到载荷（当前仅 `CrossDeviceSkillAdapter.kt:177-180` 间接调用且前置网关已看全量）；`:280 validToken` 允许 `..` 与绝对路径（Screencap/DumpUi），`:182` target 正则允许以 `-` 开头。建议：describe 纳入 payload 摘要、path 规范化拒绝 `..`、target 禁止 `-` 开头。
8. 依赖：`paho mqttv3 1.2.5`（2020）升级/评估；`libsqlite3_python.so` 去除 `/usr/local/lib` RUNPATH；`libshadow_system_ro.so` 保留非 ELF 1.16GB 的体积问题。

---

## 3. 本轮复核为“干净”的项（避免误报）
- Manifest 组件导出面、BootReceiver 动作校验、Provider 权限、全部 `PendingIntent.FLAG_IMMUTABLE`。
- 无 deep link / 无 browsable intent-filter，外部无法直接拉起内部页面。
- WebView 无 JS Bridge、无 SSL 错误放行；`launchUrl` 仅允许 `http/https`。
- 特权通道已参数化白名单（`Tap/Swipe/Launch/...`），无任意 shell 拼接；`Launch/ForceStop` 包名校验、参数单引号包裹；`exec` 走 `HighRiskPolicy`。
- `PlanStore`（`runtime/ExecutionRuntime.kt:45-92`）：摘要 + 风险类型 + TTL + 一次性 nonce，校验顺序避免提前烧 nonce；实现正确。
- `KeystoreVault`：AndroidKeyStore AES-256-GCM，随机 IV，明文不落盘；`ShadowDb` 仅 SQLCipher、无明文降级。
- `ImAutoReply`：默认关闭、仅微信/QQ 包、先 RiskGuard 刹车、只给“复制建议”，不自动发送。
- 无障碍 `FLAG_SECURE/支付/密码` 页面在 `AccessibilityBridge.kt:332-338` 直接停手。

---

## 4. 建议优先级
1. 先修上一份的 **P0-1 沙箱逃逸**（仍是最重）。
2. 本轮 **P1-1 通知触发自动化**（影响真实使用与安全边界）+ **P1-2 验证码落盘** + **P1-3 无障碍合规**。
3. P2 批量清理（A2A/MCP 限流、Cookie 隔离、剪贴板脱敏、Privilege 参数收紧、依赖升级）。

*报告：/workspace/AUDIT_REPORT_v2.0.3-ultra_DEEP2.md；本次未修改仓库代码。*
