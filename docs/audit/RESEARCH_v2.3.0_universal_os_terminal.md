# 《万物之影》2.3.0 全终端数字生命方案：全球标准调研与可达成路线

> 调研日期：2026-12-26
> 基线：`main @ d496b15`，v2.2.1 全量 606 项单测通过
> 目标：按最严格三层验收标准，判断“完全开放式·数字生命真人操作系统终端”哪些能做成、怎么做、如何验收。

## 1. 调研结论（先看结论）

用户目标可以接近，但必须用正确工程定义：

**做不到**：一个 Android 单 APK 在不装任何东西、不获得系统授权的情况下，原生接管 iOS/Windows/macOS/Linux/车载/所有 IoT，并且零模型理解任意自然语言、动态生成任意新系统底层 API。

**做得到**：手机内置数字生命内核 + 统一开放能力协议（JSON-RPC/MCP 风格）+ 各平台原生适配器（Android 直连，Windows/macOS/Linux 安装或生成代理，浏览器扩展，智能家居协议）+ 运行期技能/设备模板 DSL 与沙箱脚本 + 规则执行闭环 + 网页研究沉淀。用户感知是“博士自带全世界能力”，实际是“一个内核调度开放生态”。

## 2. 全球标准与平台官方事实核对

### 2.1 Android 默认主桌面
- Android 有 `ROLE_HOME` 角色，应用需有处理 HOME Intent 的 Activity 才有资格；通过 `RoleManager.createRequestRoleIntent` 弹系统角色确认框，用户确认后才成为默认桌面；资格不符会直接 `RESULT_CANCELED`。应用不能静默强制设为默认。
- 因此 2.3.0 应加 HOME/DEFAULT category 和 `stateNotNeeded=true`，提供“挂载为默认主桌面”入口跳系统确认，同时必须提供“退出默认桌面”入口。
- 来源：AOSP Android roles、RoleManagerCompat、Android Role 文档。

### 2.2 Android 无障碍能力与边界
- AccessibilityService 需要 `canRetrieveWindowContent=true`（读界面树）和 `canPerformGestures=true`（调度手势）；能读取节点、执行节点动作、`dispatchGesture` 点击/滑动、全局返回/主页。
- 边界：锁屏、FLAG_SECURE 安全窗口、系统权限/支付/生物识别等受保护界面不可读不可控；Android 14 起应用可标记 `ACCESSIBILITY_DATA_PRIVATE_YES` 限制非无障碍工具读取；Android 16+ 增强保护可能收窄非无障碍用途的服务权限；厂商后台清理也会影响常驻。
- 因此要声明 `isAccessibilityTool`、走用户授权、提供 OCR 截图兜底（安全窗口仍不可读）、无法操作时如实报 `PROTECTED/NEEDS_PERMISSION`，不可宣称 100% 接管所有界面。

### 2.3 iOS 体系
- Apple 官方论坛明确：iOS/iPadOS 没有公开 API 让第三方 App 点击/操作其他 App 的 UI，用户授权也不改变这一点；ScreenCaptureKit 只能截屏不能代点。系统级自动化只能走外部 XCTest/WebDriverAgent（需 Mac/Xcode、签名 WDA、USB/网络，不是普通 App 内能力）、捷径/App Intents、URL scheme、外接 HID、MDM 等有限路线。
- 因此《万物之影》对 iOS 应诚实定位为“有限配合/外部代理”，不能列为本机直接控制。

### 2.4 桌面三平台
- Windows：UI Automation 读取控件树（可配合缓存请求降开销）；SendInput 合成键鼠；PostMessage 可后台送消息但受 UIPI 限制；UAC 提权窗口需同等完整性/用户授权；代理建议本地单文件/MCP 服务。
- macOS：AXUIElement 读写其他应用 UI 需 Accessibility 权限（`AXIsProcessTrusted`，未授权返回 `APIDisabled/CannotComplete`）；CGEventPost/CGEventTap 涉及独立 TCC 权限（Accessibility/PostEvent/ListenEvent），2026 年权限拆分更严格；代理需用户授权、签名/公证（若对外分发）。
- Linux：AT-SPI2 over D-Bus 是标准无障碍树（ISO/IEC TR 13066-4、W3C Core-AAM 映射）；输入 X11 用 XTEST，Wayland 用 ydotool/uinput/wtype/libei/portal；Wayland 对窗口枚举/聚焦/输入限制因合成器而异（GNOME/KDE/Hyprland/Sway 需分别适配），需要用户开启无障碍总线并授权。
- 因此 Windows/macOS/Linux 必须是“手机 + 每平台轻量原生代理”，不能指望 Android APK 直接调用桌面 API。

### 2.5 开放协议与生态标准（2026）
- MCP（Model Context Protocol，Linux Foundation 项目，JSON-RPC，2026-07-28 规范）已成为工具/数据接入的开放标准；A2A 1.0（2026-03）用于代理间协作。
- 建议 `OpenLifeBus` 在自身能力清单/适配器协议上兼容 MCP 工具 schema 与 JSON-RPC 传输，外部 MCP 服务可直接注册为“终端能力”；技能卡/设备模板用 Manifest + JSON Schema + 版本化，不闭门造车。
- 智能家居：Matter 是开放标准，基于 Wi-Fi/Thread + IPv6/mDNS，Home Assistant Matter Server/MQTT/HA WebSocket 可作为本地汇聚层；私有空调红外协议仍需码库导入/学习。
- 来源：MCP 规范、A2A 2026 动态、Home Assistant Matter 文档。

### 2.6 零模型与自然语言边界
- 零 GGUF/零外部大模型是产品约束，必须坚持；纯规则能稳定做槽位抽取、指代、复合指令拆解、设备/技能模板生成、抽取式网页摘要。
- 但不能保证任意开放闲聊/任意隐含意图达到生成式模型水平；缺参数时单句确认、未知意图走检索/知识库/明确说明，避免“装懂”和“假完成”。

## 3. 要达到目标，正确架构是什么

```
[数字生命内核 DigitalLifeCore（手机内置，纯规则）]
  感知融合/上下文/规划/自适应执行/安全网关/记忆/技能模板
        │ OpenLifeBus（JSON-RPC + MCP 兼容 + Manifest + 签名）
        ├─ AndroidLocalAdapter（无障碍/OCR/传感器/红外/NFC/日历/HID/应用调度/桌面角色）
        ├─ WindowsAgent（UIA + SendInput + 剪贴板/文件）
        ├─ macOSAgent（AXUIElement + CGEvent）
        ├─ LinuxAgent（AT-SPI2 + X11/YDOTOOL/libei）
        ├─ BrowserExtension（网页无障碍树/标签页/表单）
        ├─ Home/IoTAdapter（IR码库/MQTT/HA/Matter）
        └─ iOSLimitedAdapter（Shortcuts/URL/HID；明确不支持系统级控制）
```

关键模块：
1. **AdaptiveExecutionPolicy**：统一处理加载等待、安全弹窗关闭、失败分类、重试、备选路径、单句反问；每步真实验证，禁止假成功。
2. **OpenLifeBus + CapabilityManifest**：能力声明（schema、风险、验证规则、版本）、握手/配对/签名指纹、观察/动作/结果/事件、MCP 兼容导入。
3. **RuntimeSkillRegistry**：口述生成/修改/删除/测试技能卡与 HTTP/WS/MQTT/SSH/HID/IR 设备模板；本地持久化；运行时调用；第三方模板/沙箱脚本导入免重打包；新 Android 权限/原生 API 仍需升级 APK（如实提示）。
4. **GlobalOsTerminalHub**：适配器路由、优先级、超时、降级、真实状态；剪贴板/文件分块传输与校验；iOS 与实际未装代理的平台如实显示。
5. **WebResearchOrchestrator**：查询改写→现有 SearchRouter 多引擎→正文抓取净化→抽取式摘要/引用→知识库候选晋升；网页内容视为不可信数据。
6. **终端挂载**：HOME 角色入口、退出默认桌面、全屏悬浮球、全机应用调度页签（PackageManager + 语音开应用 + 无障碍接管）。

## 4. 分层实施与发布门禁

### Phase 1（2.3.0-universal-os-terminal 必做，可完全在 APK 内交付）
- 内核：AdaptiveExecutionPolicy + VerifiedActionLoop 接线；单句追问；假成功防护。
- 开放总线：CapabilityManifest/Registry/Router/Session；现有 35 卡、UniversalA11y 六模块、NativeEmbodiment、跨端适配器全部登记；MCP 兼容导入。
- 运行期自进化：NaturalSkillAuthoring + SkillTemplateStore + DeviceTemplateStore + RuntimeAdapterRegistry；持久化、修改、测试运行。
- GlobalOsTerminalHub：统一路由 + Android 本机适配器 + 桌面代理协议与脚本/生成器（动作端点补齐）；剪贴板/文件协议；诚实状态。
- 网页研究编排器 + 知识库晋升。
- HOME 角色入口/退出、悬浮球、全机应用调度页签。
- 安全：仅 3 类红线；所有新入口统一走 `HighRiskPolicy`；旧辅助分类不得增加主流程弹窗。
- 测试：新增 `GlobalOsTerminalTest`；全量测试 0 失败；Manifest/权限静态检查。

### Phase 2（真实跨端闭环，真机真电脑验收）
- Windows/macOS/Linux 代理补全 `/action`、剪贴板、文件、验证回执、重连、签名配对。
- 真机矩阵：Android 低端/旗舰/多厂商；Windows 10/11；macOS；Linux（X11/Wayland 各合成器）；真实红外/NFC/蓝牙主机/麦克风。
- 每项通过才算覆盖，未过显示 REQUIRES_AGENT/UNSUPPORTED。

### Phase 3（生态）
- 浏览器扩展、Matter/HA/MQTT 模板、插件 SDK、技能卡/设备模板导入导出、外部 MCP 服务接入。
- 发布 `3.0.0-universal-terminal` 或按阶段递增版本。

## 5. GlobalOsTerminalTest 严格测试清单
第一层（纯 JVM）：
- AdaptiveExecutionPolicy：加载、弹窗、权限拒绝、连续失败、假成功、不可重试副作用、单句反问。
- OpenLifeBus：握手、Manifest 校验、签名/指纹、MCP 工具 schema 兼容、版本协商、非法 JSON、超时/断线。
- 运行期技能/设备模板：口述 DSL 解析、必填校验、CRUD、持久化、HTTP/WS/MQTT/SSH/HID/IR 假适配器执行、路径/命令注入防护。
- GlobalOsTerminalHub：路由、优先级、降级、诚实状态、iOS 不支持、文件分块校验和/路径穿越、剪贴板脱敏。
- WebResearchOrchestrator：多引擎并发/去重/冲突、净化、抽取摘要引用、知识晋升幂等、网页注入隔离、离线降级。
- 首页/应用调度：包名解析、重名确认、HOME Intent 构造、退出桌面入口。
- 安全：仅 3 类红线，其他全放行；屏幕/剪贴板/网页/模板注入不触发自动高危动作。
第二层（契约/静态）：
- Fake Adapter 超时/异常/断线返回不假成功；Manifest HOME/DEFAULT/stateNotNeeded/权限可选硬件检查。
第三层（真实环境）：
- 默认桌面切换/退出、悬浮球；全机应用调度；桌面三平台代理真实动作；真机硬件与语音；全部记录归档 `docs/audit/`。

## 6. 如何确保“做到你想要的”
1. 不为“全世界所有”写死代码：以开放总线 + 适配器 + 模板生态扩展；新增平台只需装代理/导入模板，不重编译 APK。
2. 不虚标覆盖：iOS 只做有限配合；桌面必须有代理；安全窗口/支付界面如实不可操作；零模型只承诺规则范围内能力。
3. 每项能力必须“有观察、有动作、有验证、有失败降级、有测试”，否则不算完成。
4. 版本节奏：2.3.0 先把内核、协议、Android 侧全量闭环和桌面代理协议做实并测试发布；真实桌面代理与全平台真机矩阵随后完成，再宣称全面终端控制。
