# 万物之影 · 开放式数字生命操作系统总体方案（提案）

> 目标版本建议：`2.3.0-open-life-os`（本文件为方案评审稿，尚未实施）
> 原则：零 GGUF / 零外部大模型；纯规则 + 上下文 + 本地知识；三层工程验收；安全红线只保留 3 类。

## 1. 对“把全世界全部整合进来”的诚实定义

Android 应用无法把 Windows/macOS/Linux 的系统接口、iOS 系统级无障碍、全部厂商私有协议直接编译进一个 APK：这是系统沙箱、签名和厂商权限边界决定的，不是代码量问题。正确解法不是“单 APK 吞掉全世界”，而是：

**一个数字生命内核（手机内置） + 每个平台一个原生能力代理 + 一套开放能力协议 + 可导入的能力/技能生态。**

对用户表现为“数字生命自己有这些能力”：它在手机上直接运行，连电脑/家电时通过内置的代理生成、蓝牙 HID、红外、NFC、网络协议去调度，统一由博士规划、执行、验证和汇报。

能力覆盖分四层：
1. 手机本机原生能力：已实现的传感器/红外/NFC/定位/日历/闹钟/蓝牙 HID/无障碍/OCR/TTS/输入法/悬浮窗，继续补齐通知监听、短信/联系人/电话 Intent、媒体控制、文件/分享、应用深链。
2. 电脑端代理：Windows UI Automation + SendInput；macOS AXUIElement + CGEvent；Linux AT-SPI2 + xdotool/ydotool + D-Bus。每个代理输出统一语义树、接收统一动作协议。
3. 开放协议生态：浏览器扩展（网页可访问性树/标签页/表单）、智能家居（Matter/Thread、Home Assistant、MQTT、DLNA/UPnP）、红外码库导入、NFC 标签、企业远控（SSH/WinRM/VNC，仅在用户授权凭据下）。
4. 知识与技能：现有 1.16 GB 知识库、24 门学科、技能卡/宏录制、外部能力清单导入。

## 2. 总体架构：一个内核 + 一条能力总线

### 2.1 数字生命内核（DigitalLifeCore，手机内置）
- 感知融合：UnifiedScreenState、ContextFusion、NativeSensorAndHardwareHub、NativeVoiceLoop、OCR/屏幕/剪贴板/历史/偏好。
- 规划：CompositeCommandPlanner + DigitalPlanner + CapabilityRouter，纯规则、确定性、可单测。
- 执行：PlanExecutor，统一“观察 → 选择能力 → 执行 → 回读验证 → 分类失败 → 有限重试/降级 → 汇报”。
- 安全：仅 3 类红线（往外转账付款、清空数据库、未签名强行接入底层）展示详情并二次确认；屏幕/剪贴板/网页/插件文字一律视为不可信数据，防间接注入；其余常规操作一路绿灯。
- 记忆：最近 10 轮、偏好、技能卡、宏序列、审计日志（敏感字段脱敏）。

### 2.2 开放能力总线协议（Open Capability Bus）
统一 JSON 协议（建议 WebSocket/HTTP + JSON-RPC 风格）：
- 握手：`hello`（协议版本、平台、设备 ID、能力列表、权限、签名指纹、配对码）。
- 能力声明：`capability.manifest`（id、类别、输入/输出 schema、风险级别、是否需要确认、verification 规则、版本）。
- 观察：`observe.tree` / `observe.screenshot` / `observe.state`。
- 动作：`act`（click/double_click/right_click/move/drag/scroll/key/key_combo/text/get/set/launch/close/invoke）。
- 结果：`result`（ok、detail、verification、latency、error_kind）；无验证不得报成功。
- 事件：`event`（树变化、前台应用、NFC、传感器、通知）。
- 安全：配对码 + 设备签名指纹；未签名/指纹变化走红线确认；敏感字段不落日志。

### 2.3 内置适配器
- Android：机内直接实现，复用 `UniversalA11yEngine`、`NativeSensorAndHardwareHub`、`NativeLifeSteward`、`NativeVoiceLoop`。
- Windows：PowerShell/C# 单文件代理（UIAutomation、SendInput、屏幕截图）。
- macOS：Swift/Python 单文件代理（AXUIElement、CGEvent、screencapture）。
- Linux：Python 单文件代理（AT-SPI2、xdotool/ydotool、D-Bus、grim/import）。
- Web：浏览器扩展（可访问性树、标签页、表单/点击/输入），通过本地协议接入。
- 智能家居：红外码库（标准协议编码 + 外部导入）、Matter/HA/MQTT、NFC 自动化。

### 2.4 开放式扩展方式
- 能力清单 `capabilities.json` 可导入/导出；第三方适配器按协议接入，不修改内核。
- 技能卡：宏录制生成 JSON 步骤（含校验条件、风险标记），可分享/导入。
- 插件签名：签名有效即按声明能力开放；未签名或签名不明才触发“未签名接入”红线确认。
- 版本化：协议 semver，内核向后兼容旧代理；能力过期/缺失如实显示 UNSUPPORTED。

## 3. 覆盖矩阵与边界

| 领域 | 可达方式 | 边界/降级 |
|---|---|---|
| Android 本机 | 原生 API + 无障碍 + 输入法 | 厂商权限/悬浮窗/后台限制；无硬件返回 UNSUPPORTED |
| Windows | UIA + SendInput 代理 | 需在电脑运行代理；UAC 提权窗口需用户授权 |
| macOS | AXUIElement + CGEvent 代理 | 需辅助功能/屏幕录制授权 |
| Linux | AT-SPI2 + xdotool/ydotool 代理 | Wayland 下模拟输入受限，回退 ydotool/D-Bus |
| iOS | Shortcuts/URL/蓝牙 HID 有限配合 | 系统级读屏/操控不支持，诚实标注 |
| 浏览器 | 扩展/本地协议 | 受站点与浏览器权限限制 |
| 智能家居 | 红外/蓝牙/Wi-Fi/Matter/HA/MQTT | 私有协议与具体空调型号需码库/学习校准 |
| 远控电脑 | SSH/WinRM/VNC | 需用户提供凭据；高危仅按既定红线判断 |

## 4. 分阶段实施计划

### Phase A：统一内核与能力总线（优先，可直接进 APK）
1. 新增 `capability` 包：`CapabilityManifest`、`CapabilityRegistry`、`OpenCapabilityBus`、`PlanExecutor`、`ActionVerifier`、`AdapterSession`。
2. 把现有 35 张能力卡、UniversalA11y 六模块、NativeEmbodiment 七类、桥接代理统一登记为能力清单。
3. `CompositeCommandPlanner` 输出动作意图后经 `CapabilityRouter` 选本机/电脑/红外/HID/日历/知识库，缺能力自动降级并报告真实原因。
4. 开放 `capabilities.json`、技能卡 JSON 导入导出；宏录制带验证步骤。
5. 补齐通知监听、短信/联系人/电话 Intent、媒体控制、分享/Deep Link 等手机原生能力（按权限）。
6. 测试：协议校验/握手/签名、路由、验证重试、注入防护、清单导入导出、随机变异。

### Phase B：真实桌面代理闭环
1. 生成并实测三平台代理脚本/单文件实现，支持 tree/action/verify/结果回传。
2. 配对/签名指纹/重连/超时/重试/降级链（代理 → HID → 手机提示）。
3. 代理协议伪造/重放、高风险动作越权测试。
4. 真机验收：Windows 10/11、macOS、Linux 实机完成打开/点击/输入/组合键/拖拽并回读验证。

### Phase C：开放生态与全设备扩展
1. 浏览器扩展、Matter/HA/MQTT、红外外部码库、NFC 自动化模板。
2. 插件/适配器 SDK 与示例；技能卡商店式导入（本地文件，不依赖外部服务）。
3. 版本管理、能力发现、权限范围展示与审计。

### Phase D：全环境验收与发布
1. 低端/旗舰 Android、多厂商真机矩阵；语音连续对话/打断/回声；传感器/红外/NFC/GPS/日历/闹钟/HID。
2. 性能/功耗/内存/3D 帧率回归；无模型约束复核。
3. 原生 Gradle 打包、原装签名、验签、SHA、Release、报告归档。

## 5. 验收标准（沿用三层）

### 第一层：纯 JVM 内核测试（必须全绿）
- 能力协议解析/序列化/版本兼容/非法输入。
- Manifest 校验、能力路由、复合指令槽位、上下文指代与注入隔离。
- PlanExecutor 五态：成功/假成功/失败/重试/降级；副作用动作不重复执行。
- 风险只判定 3 类；其余常规操作不拦截。
- 随机变异与黄金语料；全量既有测试保持 0 失败。

### 第二层：适配器契约测试（Fake Adapter）
- 每个动作请求/响应/错误/超时/重连契约。
- 硬件不存在、权限拒绝、NO_EFFECT、NOT_FOUND 必须如实返回。
- 签名指纹变化/未签名插件/伪造消息必须触发对应处理。
- Manifest 权限与可选 feature 静态检查。

### 第三层：真实验收矩阵（容器外）
- 设备：Android 低端/旗舰、vivo/小米/OPPO/华为/三星；Windows/macOS/Linux 电脑；真实红外家电、NFC 标签、蓝牙主机。
- 通过标准：动作后界面/控件状态可验证；失败有真实原因与建议；连续语音 500ms 断句、80–100ms 打断；无崩溃、无假成功、无越权。
- 真机结果写回 `docs/audit/`，未通过项不得宣称完成。

## 6. 红线与开放性的平衡
- 仅 3 类二次确认：往外转账付款、清空数据库、未签名强行接入底层。
- 其他一切常规能力（跨端、消息、无障碍、红外、日历、设置、关机等）默认开放自动执行。
- 开放不等于无防护：屏幕/剪贴板/网页/插件内容只作数据；防提示注入；凭据不落盘；审计可追溯；用户可查看/撤销配对设备。

## 7. 推荐落地顺序
1. 先做 Phase A 内核与协议（APK 内可完成，纯 JVM 可测，风险最低）。
2. 再做 Phase B 桌面代理真实闭环与真机验收。
3. 最后扩 Phase C 生态与 Phase D 全环境发布。

版本建议：Phase A 作为 `2.3.0-open-capability-bus` 先发；Phase B/C 完成后发 `3.0.0-universal-terminal`，避免把“协议骨架”宣传成“全世界已接管”。
