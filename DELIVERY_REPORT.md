# 交付报告 · v1.16.0

- 应用：万物之影 / Shadow of All Things
- 包名：`com.shadow.allthings`
- 版本：**v1.16.0**，versionCode **11600**
- 应用创始人：**李鸿**
- 交付日期：2026-12-23
- 源码仓库：https://github.com/ww17161820-dev/ShadowOfAllThings-Open
- Release：https://github.com/ww17161820-dev/ShadowOfAllThings-Open/releases/tag/v1.16.0-final

---

## 1. 本轮变更（v1.15.7 → v1.16.0）

| # | 变更 | 主要文件 |
|---|---|---|
| 1 | Mem0 式跨会话记忆流：偏好 / 联系人 / 高频指令 / 经验轨迹，自动抽取、去重累加、按需召回注入对话与任务规划 | `memory/MemoryFlow.kt`、`data/ShadowDb.kt`、`dialog/LocalBrain.kt` |
| 2 | Smart-Crop 隐私打码：密码框/验证码/卡号区域先涂黑再 OCR；关键词局部裁剪放大二次识图 | `vision/SmartCropPolicy.kt`、`vision/SmartCrop.kt`、`vision/VisionHub.kt` |
| 3 | 适配器真 Socket 探活：逐协议 TCP 握手（SSH 版本串 / WinRM HTTP / ADB CNXN / Modbus 读寄存器 / Matter mDNS），连接灯只认真实结果 | `link/SocketProbe.kt`、`ui/pages/LinkScreen.kt`、`ui/ShadowViewModel.kt` |
| 4 | 取消主体发消息的模态小窗，改为主界面中央透明对话流卡片，回复实时落在页面上 | `assistant/AssistantBottomSheet.kt`、`ui/RootScreen.kt` |
| 5 | 可选云端兼容插槽：默认关闭、2.5 秒超时、连续 3 次失败熔断 5 分钟、高敏词/聊天金融应用强制本地 | `llm/CloudSlot.kt`、`core/SettingsStore.kt`、`ui/RootScreen.kt` |
| 6 | bench/ 20 项基准 + 实测报告；长任务轻量前台保活，空闲 10 分钟自动释放 | `app/src/test/.../BenchHarnessTest.kt`、`bench/RESULT.md`、`workflow/ShadowForegroundService.kt` |

> v1.15.x 的浏览器补全、武器库瀑布流、适配器立体卡、规划器与反思器详见 `GLOBAL_BENCHMARK_AUDIT.md`。

## 2. 质量门禁

| 项目 | 结果 |
|---|---|
| 单元测试 | **253 项，0 失败，0 错误** |
| 基准 | **20 项全部 PASS**，合计 17,600 次调用 / 943 ms（JVM 实测） |
| 编译 | `:app:assembleRelease` 成功 |
| 签名 | `CN=Shadow of All Things`，SHA-256 `93c8e832d6669f052a9779248a7a91b6202da1d73be99b8dcacbfc4f4420eff8` |
| 目标 ABI | arm64-v8a |
| minSdk | 26（Android 8.0 起） |

## 3. 产物

| 产物 | 说明 |
|---|---|
| `shadow-allthings-v1.16.0-release.apk` | 448,058,511 字节（约 427 MiB），MD5 `d52ddf9107cd9610cfa1691bb4c4dc45`，已验签 |
| `signing-key-archive.zip` | 签名密钥归档（`shadow-release.jks` + 口令说明），仅放 Release，不入仓库 |

## 4. 自有原生 / 零外部依赖的边界

- **无网时**：58.8 万条七库检索、元素编号、ML Kit 本地 OCR、规划器/反思器、动作链全部本机可跑。
- **有网时**：自有浏览器、HTTP、MQTT(Paho 内置)、rosbridge、TCP/UDP Socket 探活与 Modbus 读写。
- **云端大模型**：仅在设置页显式开启并填好 Key 后才启用；关闭时整条链路零外部依赖。
- 云端插槽只发文字，不发截图；高敏词与聊天/金融类前台应用直接拦回本地。

## 5. 已知限制（不隐瞒）

1. 无视觉大模型 grounding，陌生 App 任意任务成功率低于 UI-TARS-2 一类云端方案。
2. 未参加 AndroidWorld 等公榜评测，无同口径成功率数字。
3. 规划器是规则拆句，反思器是规则判定，都不是 LLM 规划/反思；嵌套条件句会切粗。
4. 适配器 7 类模板中：Modbus 做了真实读寄存器，SSH/WinRM/ADB 做到协议握手探活，但**没有实现完整客户端**（不能代替 ssh/adb 命令行）；Matter 只做 TCP/mDNS 在线探测。
5. 记忆流是规则抽取，抽不到的不会硬记；不含向量语义检索。
6. 浏览器为单 WebView 复用，切标签会重载页面。
7. 前台保活会被部分厂商 ROM 杀后台策略影响；服务空闲 10 分钟自动退出。
8. 20 项基准是 JVM 引擎内核耗时，真机灌库/OCR/动作链耗时仍需真机验证。

## 6. 复现命令

```bash
export JAVA_HOME=<JDK17>
export ANDROID_HOME=<Android SDK>
gradle :app:testDebugUnitTest --no-daemon   # 253 项 + 重写 bench/RESULT.md
gradle :app:assembleRelease --no-daemon
```

---

**应用创始人：李鸿**
