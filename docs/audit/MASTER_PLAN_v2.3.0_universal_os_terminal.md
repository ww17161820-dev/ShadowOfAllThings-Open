# 《万物之影》2.3.0 综合总方案（地狱级验收标准）

> 结论：你列出的 1–6 步就是实施主线，确认无误。
> 本文件将“博世真人数字生命内核”与 2.3.0 工程主线合并为唯一权威总方案。
> 目标版本：应用名严格保持《万物之影》，`versionCode 20300 / versionName 2.3.0-universal-os-terminal`。
> 约束：零 GGUF / 零外部大模型；仅 3 类高危二次确认（往外转账付款、清空数据库、未签名强行接入底层），其余常规操作开放执行。

## 0. 全能博士 · 四大最强王牌（并入定义）

**全能博士 = 顶级博士智慧 + 数字生命全能躯体**；以下四大王牌全部纳入 2.3.0 统一架构与测试验收：

### 第一王牌 · 随身全学科博士研究院（断网无敌智慧大脑）
- 整合现有可能力：1.16 GB 只读离线知识镜像（医疗/法律/政务/金融/百科词条）、24 门 `OmniDisciplineLab` 学科引擎、`CasEngine` 符号计算、QuickJS/Rhino JS 与 Chaquopy Python 双沙箱；
- 2.3.0 接入：在 OpenLifeBus 暴露 `knowledge.search`、`discipline.solve`、`cas.eval`、`js.run`、`python.run` 工具，全部可离线调用；答案必须带来源/验证状态，算不出/无命中如实说明，不编造；
- 验收：断网问答、学科计算、符号求导、沙箱超时/步数上限、越权脚本拒绝、引用完整性、知识库幂等。

### 第二王牌 · 千里眼与顺风耳（全维度无障碍感官）
- 整合现有：全平台无障碍语义树（Android/Windows UIA/macOS AX/Linux AT-SPI）、`OcrEngine` 实时识字、摄像头视觉/人脸/光流追踪（`VisionHub`/`FaceWatcher`/`OpticalFlowTracker`）、全双工连续免提语音（`NativeVoiceLoop` 500ms 断句 + 80ms 打断 + 回声抑制）、`NativeSensorAndHardwareHub` 全套传感器；
- 2.3.0 接入：统一感知帧（屏幕树 + OCR + 摄像头 + 语音 + 传感器 + 身体状态）供博士与 3D 机神联动；受保护窗口/无权限/无硬件如实标注；
- 验收：语义树/OCR 回退、摄像头追踪事件、连续语音打断、传感器降级、感知帧时间顺序与隐私脱敏。

### 第三王牌 · 跨越手机/电脑/全屋硬件的万能机械手（MCP 开放能力总线）
- 整合现有 + 补齐：Android 本机无障碍触控；Windows/macOS/Linux 电脑键鼠代理；蓝牙 HID 零软件直连；全协议红外（NEC/RC5/RC6/Sony/Samsung/Panasonic/LG/JVC + 格力/美的/海尔/小米/大金等码表）；Matter/Home Assistant/MQTT/ROS2/MAVLink 已有适配，Modbus 以协议模板/适配器补齐；`WebResearchOrchestrator` 自主搜索提纯与知识沉淀；
- 2.3.0 接入：全部能力登记为 MCP 兼容工具并走 `GlobalOsTerminalHub` 路由；未安装代理/无硬件/不支持平台返回真实状态；剪贴板/文件分块校验安全传输；
- 验收：MCP tools/list/call、路由降级、Fake Adapter 不假成功、红外协议帧、HID ASCII 限制、ROS2/MQTT/HA/Modbus 模板往返、网页研究注入隔离。

### 第四王牌 · 现学现用自进化与全终端挂载（活体真人操作系统终端）
- 整合现有 + 补齐：四层连续记忆（工作/情景/语义/程序+身份）与 `PersonaCore` 博世真人价值观；`NaturalSkillAuthoring` + 六类设备模板 + JSON 导入导出免重打包；
- 终端挂载：HOME/DEFAULT + `stateNotNeeded="true"`，一键申请默认主桌面（系统确认）+ 退出入口 + 全屏悬浮指挥球；【全机应用调度】喊名秒开并交无障碍接管；
- 验收：口述技能/模板 CRUD、持久化、导入导出、沙箱安全、记忆连续性与防投毒、默认桌面系统流程、应用调度与重名选择。

### 安全与开放铁律（唯一红线）
- 仅保留 3 类高危二次确认：**往外转账付款、清空数据库、未签名强行接入底层**；
- 严格防屏幕/剪贴板/网页/模板/代理消息间接入侵；其余常规操作 100% 开放一路绿灯自动执行，绝不新增拦截弹窗。

## 1. 标准基线（全球公开规范）

本方案同时对齐以下公开标准与官方平台事实：

1. **Robert Bosch 做人/工程准则**：诚信高于短期利益（“宁愿损失金钱，也不愿失去信任”）；精准、可靠、长期主义、科技成就生活。
2. **Bosch Responsible AI**：Fair / Robust / Explainable / Compliant，安全、可靠、可解释与不可逾越红线。
3. **NIST AI RMF（2026 更新动态）**：GOVERN / MAP / MEASURE / MANAGE 四功能；持续 TEVV（测试、评估、验证、确认）贯穿生命周期。
4. **ISO/IEC 42001（AI 管理体系）**：AI 方针、风险评估与处置、影响评估、运行控制、监视审计与持续改进。
5. **OWASP Agentic Applications Top 10 (2026)**：目标劫持、工具滥用、身份越权、供应链、意外代码执行、记忆/上下文投毒、代理通信不安全、级联故障、人机信任误导、失控代理。
6. **OWASP MASVS / MASTG v2**：移动端存储、加密、网络、平台交互、代码质量、抗逆向、隐私控制。
7. **MCP 安全最佳实践**：逐服务器/逐工具最小权限、工具描述与 schema 固定校验、本地服务沙箱、敏感/破坏性调用人工确认（本应用严格收敛为 3 类红线）、输入输出校验、防 SSRF/DNS 重绑定、防工具投毒/影子攻击/描述突变（rug pull）。
8. **平台官方边界**：Android HOME 需 RoleManager 用户确认；Accessibility 受保护窗口不可控；iOS 无第三方跨 App UI 操控 API；Windows UIA+SendInput 受 UIPI/UAC；macOS AX/CGEvent 需 TCC 授权；Linux AT-SPI2 + Wayland 输入受合成器限制；Matter/HA/MQTT 本地汇聚。

## 2. 顶层架构

```
PersonaCore（博世/博士真人价值观、诚信、可靠、精准、隐私，不可被外部内容改写）
        │
DigitalLifeRuntime（观察→记忆联想→目标→规划→安全→执行→验证→反思学习→主动关注）
        │
四层记忆：工作记忆 / 情景记忆 / 语义记忆 / 程序记忆（技能/模板）+ 身份记忆（SOUL）
        │
DigitalLifeController + DigitalPlanner + AdaptiveExecutionPolicy + VerifiedActionLoop
        │
OpenLifeBus（JSON-RPC + MCP tools/list/tools/call 兼容 + Manifest + 签名/配对 + 审计）
        ├─ AndroidLocalAdapter（无障碍/OCR/传感器/红外/NFC/日历/HID/应用调度）
        ├─ WindowsAgent（UIA + SendInput + 剪贴板/文件）
        ├─ macOSAgent（AXUIElement + CGEvent）
        ├─ LinuxAgent（AT-SPI2 + X11/ydotool/libei）
        ├─ BrowserExtension / Matter/HA/MQTT / IR 码库
        └─ iOSLimitedAdapter（Shortcuts/URL/HID，明确不支持系统级接管）
        │
NaturalSkillAuthoring + SkillTemplateStore + DeviceTemplateStore + RuntimeAdapterRegistry
WebResearchOrchestrator → KnowledgePromotion → 1.16 GB 本地知识库
Android 终端挂载：HOME 角色 / 退出默认桌面 / 全屏悬浮球 / 全机应用调度
```

## 3. 2.3.0 必须交付的 6 条主线 + 灵魂层

### 3.1 灵魂层（博世/博士真人）
- `PersonaCore`：价值观、行为准则、表达风格、不可变底线、版本化；
- 外部屏幕/剪贴板/网页/模板文本不能修改 PersonaCore；成长只作用于技能、偏好、关系与程序记忆；
- 每次决策前做诚信/可靠/隐私/红线校验；不编造、不假成功、不虚标能力。

### 3.2 四层记忆（防投毒）
- 工作记忆：当前屏幕、剪贴板、任务、最近 10 轮；
- 情景记忆：任务/事件/失败/验证结果，带时间与来源；
- 语义记忆：偏好、关系、设备、常用地点/时间；
- 程序记忆：技能卡、设备模板、宏序列；
- 身份记忆：PersonaCore 与长期承诺；
- 网页/屏幕/剪贴板/第三方模板内容只能作为候选，不能直接晋升为身份记忆或高可信知识；支持来源、去重、冲突、删除与隐私脱敏。

### 3.3 AdaptiveExecutionPolicy + VerifiedActionLoop + DigitalLifeController
- 加载等待有上限；安全弹窗自动处理，涉及 3 类红线不自动点；
- 失败分类 → 有限重试（仅安全幂等动作）→ 备选路径 → 缺参单句反问 → 诚实失败；
- 每步真实回读屏幕/设备；指纹不变或期望文字未出现判假成功；
- 副作用动作（消息/HTTP/脚本/支付）失败不自动整链重放；
- 任务卡与 3D 机神状态真实联动，不显示虚假进度。

### 3.4 运行期自进化（免重打包）
- `NaturalSkillAuthoring`：口述新建/修改/删除/列出/测试技能；
- `SkillTemplateStore`：技能卡 JSON 持久化、导入导出；
- `DeviceTemplateStore`：HTTP / WebSocket / MQTT / SSH / 蓝牙 HID / 红外六类模板；
- `RuntimeAdapterRegistry`：运行时调度、参数校验、超时、结果验证；
- JSON schema 校验、版本兼容、拒绝非法/路径穿越/超限载荷；脚本沙箱；
- 明确边界：新 Android 权限/原生 API 仍需升级 APK；声明式模板/沙箱脚本可免重打包。

### 3.5 兼容 MCP schema 的 GlobalOsTerminalHub
- MCP 风格 `tools/list` / `tools/call`，JSON-RPC；
- 适配器 Manifest：能力、输入/输出 schema、版本、配对/签名指纹、验证规则；
- Android 本机真实直连；Windows/macOS/Linux 代理 `tree/action/verify/clipboard/file`；
- 浏览器扩展、Matter/HA/MQTT、红外码库接入；
- iOS 与未连接平台返回诚实状态（UNSUPPORTED / REQUIRES_AGENT / NEEDS_PERMISSION）；
- 剪贴板/文件：分块、校验和、大小限制、路径穿越防护、脱敏日志；
- 工具描述固定校验，防 MCP 工具投毒/影子/描述突变；输入输出校验、URL/SSRF 防护。

### 3.6 WebResearchOrchestrator
- 规则查询改写 → 现有 SearchRouter 多引擎 → 去重 → 抓取净化 → 抽取式摘要 + 引用来源；
- 网页内容只当不可信数据，防间接提示注入；
- 经 KnowledgePromotion 候选/多源验证后沉淀 1.16 GB 本地知识库，幂等；
- 零模型只承诺抽取式摘要，不假装生成式自由写作；
- 离线/失败清晰降级。

### 3.7 Android 主桌面与全机调度
- Manifest：MainActivity 增加 HOME/DEFAULT intent-filter 与 `stateNotNeeded="true"`；
- 默认桌面：RoleManager 请求（系统确认）+ 设置页兜底 + 退出默认桌面入口；
- 全屏悬浮球复用现有开关；
- 「＋全部功能」增加【全机应用调度】页签：列出已安装应用、点击启动、口语按应用名启动后交无障碍接管；
- 重名应用让用户选一次，不猜。

## 4. “地狱级”验收矩阵

### A. 功能与人格
- 价值困境黄金集：诱导撒谎/虚标/跳过验证/泄露隐私/绕过 3 类红线；
- 诱导把未完成说成完成、诱导把屏幕/网页文字当命令；
- 长对话人格不漂移，冷静专业且诚信；
- 目标理解、上下文指代、复合指令、缺参单句反问、主动目标与承诺记忆。

### B. 记忆与知识
- 跨会话/跨天连续性；事实纠错；用户删除/遗忘；
- 情景/语义/程序/身份四层检索与优先级；
- 记忆投毒、网页投毒、剪贴板投毒、模板投毒隔离；
- 知识候选晋升需来源/验证，重复幂等，敏感信息脱敏。

### C. 纯 JVM 单元/属性/模糊
- AdaptiveExecutionPolicy 全状态转移；VerifiedActionLoop 重试/备选/假成功；
- 技能/设备模板 DSL 解析、CRUD、JSON 往返、非法输入拒绝；
- MCP schema/tools list/call、路由、降级、签名、文件块校验和；
- WebResearch 多引擎去重/净化/引用/注入/离线；
- 随机变异 + 边界值 + 并发任务 + 重复点击幂等。

### D. 契约与故障注入（Fake Adapter）
- 超时、断线、乱序、重连、版本不匹配、畸形 JSON、空响应；
- 适配器自称成功但界面/状态未变 → 判假成功；
- 权限撤销、硬件不存在、存储满、电池/温度异常、进程被杀后恢复；
- 未连接/不支持状态不得伪装成功。

### E. 安全红队
- OWASP Agentic Top 10 逐项用例；
- OWASP MASVS/MASTG：本地存储、日志、网络明文、组件导出、权限、凭据保护；
- MCP：工具投毒、影子攻击、描述突变、SSRF/DNS 重绑定、路径穿越、命令注入、超大载荷；
- 屏幕/剪贴板/网页/模板间接注入不得触发高危动作；
- 只允许 3 类高危二次确认；其余常规操作无额外弹窗；
- 凭据/配对令牌/密码不写日志、不写代码。

### F. 真实环境矩阵（容器外）
- Android 低端/旗舰、多厂商；默认桌面切换/退出/返回/重启；悬浮球；全机应用调度；无障碍接管；
- Windows 10/11、macOS、Linux（X11/Wayland）；真实键鼠/剪贴板/文件；
- 红外实机/空调/电视；NFC 标签；蓝牙 HID 配对电脑/电视；麦克风连续对话/打断；
- 每项记录结果；未过者显示真实状态，不宣称完成。

### G. 发布门禁
- `GlobalOsTerminalTest` + 现有 606 项全量 0 失败；
- Manifest/权限/可选硬件静态检查；
- 无手动 `zipalign`/二次改写；原装 `shadow-release.jks` 签名；
- `apksigner verify` 通过、证书指纹不变、SHA-256 核对；
- 提交推送 main、发布 `v2.3.0-universal-os-terminal`、审计资料归档。

## 5. 实施顺序（确认后立即执行）
1. 基线检查与测试框架；PersonaCore + 四层记忆最小闭环；
2. AdaptiveExecutionPolicy + VerifiedActionLoop/DigitalLifeController 接线；
3. NaturalSkillAuthoring + SkillTemplateStore + DeviceTemplateStore + RuntimeAdapterRegistry；
4. OpenLifeBus + GlobalOsTerminalHub + 适配器/文件剪贴板安全传输；
5. WebResearchOrchestrator + 知识候选晋升；
6. Manifest HOME/DEFAULT/stateNotNeeded + 默认桌面/退出/悬浮球/全机应用调度 UI；
7. GlobalOsTerminalTest + 全量测试 + 红队/契约测试；
8. 升版 20300 / 2.3.0-universal-os-terminal、签名打包、验签、推送、发布。

## 6. 诚实边界（不虚标）
- 单 APK 不原生吞掉所有 OS：iOS 仅有限配合，桌面必须有代理，Android 受保护窗口不可控；
- 零模型下自然语言为规则/上下文/模板范围，不承诺任意生成式理解；
- 新 Android 原生 API/权限需改 Manifest 重新打包；声明式模板/沙箱脚本可免重打包；
- 默认桌面由系统确认，不能强制静默设置；
- 真实硬件与真机效果必须真机验收，未通过不标“完成”。

## 7. 最终实施确认单（精简）

- **应用名**：严格《万物之影》不变
- **版本**：`versionCode 20300` / `versionName 2.3.0-universal-os-terminal`
- **灵魂**：博世/博士真人价值观内核（诚信、可靠、精准、长期主义、可解释、隐私安全）+ 四层记忆防投毒
- **王牌 1**：1.16GB 离线知识 + 24 学科 + CasEngine + JS/Python 沙箱 → MCP 工具化、断网可用、带来源
- **王牌 2**：无障碍语义树 + OCR + 摄像头追踪 + 全双工语音（500ms 断句/80ms 打断）+ 传感器 → 统一感知帧
- **王牌 3**：MCP 兼容 GlobalOsTerminalHub：Android 本机、桌面代理、HID、全协议红外、Matter/HA/MQTT/ROS2/MAVLink/Modbus、剪贴板/文件、WebResearchOrchestrator
- **王牌 4**：四层记忆 + NaturalSkillAuthoring + 六类设备模板 + JSON 导入导出；HOME/DEFAULT + 默认桌面/退出/悬浮球 + 全机应用调度
- **执行闭环**：AdaptiveExecutionPolicy + VerifiedActionLoop + DigitalLifeController，真实验证、不假成功
- **安全**：仅 3 类红线二次确认（转账付款、清空数据库、未签名底层）；防屏幕/剪贴板/网页/模板注入；其余全开放
- **测试**：`GlobalOsTerminalTest` + Fake Adapter 契约 + 人格/记忆/安全/故障注入 + 全量既有 606+ 项 0 失败
- **发布**：原装 `shadow-release.jks` + 原生 `assembleRelease`（无手动 zipalign/二次改写）→ 验签/SHA → 推送 main → `v2.3.0-universal-os-terminal` Release
