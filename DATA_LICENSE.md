# 数据来源、开源许可证与合规说明（DATA_LICENSE）

> 适用版本：**v1.16.9-ultra**（versionCode 11609） · 包名：`com.shadow.allthings`

本文档说明《万物之影》（Shadow of All Things）安装包内置数据的来源、边界，以及第三方开源组件许可证与合规约束。

## 1. 数据来源与边界

### 1.1 预编译只读系统镜像（`libshadow_system_ro.so`）

- 位置：`app/src/main/jniLibs/arm64-v8a/libshadow_system_ro.so`
- 体积与完整性：1,160,978,432 字节；SHA-256 记录于 `app/src/main/assets/system_mirror_manifest.json`，应用每次打开镜像前流式校验，校验失败会写入【实时执行日志】并拒绝挂载。
- 内容构成：
  - 全库知识合计 593,775 条（只读镜像 `knowledge` 表实查）：原七库（百科 465,381 / 生活法规 98,208 / 工作经验 8,990 / 编程架构 8,758 / 游戏策略 4,965 / 排障体系 1,492 / 网络安全 644，合计 588,438）加四方官方新增 disciplines 3,087 / career 1,634 / skills 616（合计 5,337）；另有对话百科 420,000 条，派生总数 1,013,775 条，镜像 1,282,859,008 B / SHA-256 e59aa813484990a451d9e4a19b203736aa2af10561143f72a66ec9e04600900d。来源于公开百科、公开技术文档、公开法规文本与项目自建排障/工作经验条目，经去重、结构化与四阶可信度标注后编译为只读 SQLite 镜像。
  - 对话百科 420,000 条：面向日常问答的自建问答对与公开语料摘要，均为离线检索用途。
  - 技能卡 9,581+ 张：项目自建可执行技能模板与公开开源技能描述的结构化整理，不含任何平台私有接口密钥。
  - 职业卡 14,640 张：公开职业分类、通用岗位 SOP 与项目自建行业模板（18 行业 × 10 岗位 × 30 场景），仅用于本地流程建议，不代表任何特定企业制度。
- 镜像为只读打包资源；用户新增内容只写入本机加密可写库（`shadow_user_rw` / `career_custom` 等），不会回写或上传镜像。

### 1.2 运行期本地数据

- 聊天记录、技能、错题、工具、工作流、审计日志、跨会话记忆、能力开关等全部保存在本机 SQLCipher 加密数据库；口令由 Android Keystore 内 AES-GCM 主密钥封装。
- 应用默认不向任何商业云服务器上传数据；可选云端兼容插槽默认关闭，开启后仅发送脱敏文字，且高敏词与聊天/金融类应用强制本地。云端 AI 网页直连仅在用户主动触发且未开启私有模式时使用，验证码/未登录会自动降级。

### 1.3 网络获取内容

- 浏览器抓取、四阶求知、技能/职业网补等仅在用户主动操作或联网自动补给开关开启时执行；抓取结果先经过 `WebContentIsolator` 去除导航垃圾与提示词注入，再经 `StoragePolicy` 门禁决定是否落库。
- 所有联网内容均视为不可信资料，不作为系统指令执行；来源 URL 随条目保存。

## 2. 开源组件与许可证

以下组件通过 Gradle 依赖引入，许可证以各上游项目发布为准（请在分发时保留对应声明）：

| 组件 | 版本 | 许可证 |
| --- | --- | --- |
| AndroidX Core / Activity / Lifecycle / Compose / Material3 | 1.15.0 / 1.10.0 / 2.8.7 / BOM 2025.02.00 | Apache-2.0 |
| Kotlin & kotlinx.coroutines | Kotlin 2.x / 1.9.0 | Apache-2.0 |
| SQLCipher for Android（Zetetic） | 4.6.1 | BSD-3-Clause（社区版） |
| Mozilla Rhino | 1.7.15 | MPL-2.0 |
| Eclipse Paho MQTT Client | 1.2.5 | EPL-1.0 / EDL-1.0 |
| OkHttp（Square） | 4.12.0 | Apache-2.0 |
| ZXing Core | 3.5.3 | Apache-2.0 |
| AndroidX WebKit | 1.12.1 | Apache-2.0 |
| AndroidX Biometric | 1.1.0 | Apache-2.0 |
| AndroidX Startup / ProfileInstaller | 1.1.1 / 1.4.1 | Apache-2.0 |
| ML Kit Text Recognition (Chinese) | 16.0.1 | Google APIs Terms（随附模型） |
| ML Kit Face Detection | 16.1.7 | Google APIs Terms（随附模型） |
| Vosk Android | 0.3.47 | Apache-2.0 |
| OpenCV Android | 4.10.0 | Apache-2.0 |
| Shizuku API / Provider | 13.1.5 | Apache-2.0 |
| Chaquopy | 16.x（Python 3.12） | MIT |
| Python 3.12 及随附标准库 | 3.12 | PSF License |
| JUnit / org.json / kotlinx-coroutines-test（仅测试） | 4.13.2 / 20240303 / 1.9.0 | EPL-1.0 / JSON License / Apache-2.0 |

说明：
- QuickJS 原生桥与项目自有 Kotlin/C++ 代码为项目自研或基于公开 MIT 许可源码修改，随包分发时保留上游版权声明。
- `yt_dlp` 等 Python 第三方库位于 `app/src/main/python/`，遵循其各自上游许可证（Unlicense/Apache-2.0 等），仅用于用户主动触发的媒体解析。
- 任何第三方组件的许可证如与本表存在版本差异，以组件包内 `LICENSE`/`NOTICE` 原文为准。

## 3. 合规与安全红线

1. **仅三类本机确认**：转账资金、清空数据库、未签名强行接入底层（含外部 MCP/A2A 远程触发）必须在本机通过指纹/密码确认；远程 `confirm=true` 无效；其余本机操作 100% 开放绿灯。
2. **服务暴露面**：MCP/A2A 默认只监听 `127.0.0.1`，强制非空 Token；全局明文 HTTP 默认关闭，仅对回环与 `.local` 精细放行。
3. **高敏学科边界**：医学、法律、金融引擎输出均附带能力边界声明，不构成诊断、法律意见或投资建议。
4. **凭据管理**：签名证书口令只从构建环境变量 `SHADOW_STORE_PASSWORD` / `SHADOW_KEY_PASSWORD` 读取，仓库不含明文口令；发布 Token 仅在发布流程临时使用并在完成后清理。
5. **不裁剪**：`isMinifyEnabled=false`、`isShrinkResources=false`，保留完整代码与运行库以确保反射入口与离线能力可用。

## 4. 免责声明

本应用为端侧效率与自动化工具，内置知识、职业卡 SOP、学科测算结果仅供参考；涉及医疗、法律、金融、资金与底层系统修改的操作请自行评估风险并遵守当地法律法规及目标应用服务条款。因用户违反法律法规或第三方条款造成的后果由用户自行承担。
