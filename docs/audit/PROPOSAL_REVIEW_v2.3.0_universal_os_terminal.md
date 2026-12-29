# 2.3.0-universal-os-terminal 方案严格评审与可落地修订方案

> 评审基线：`2.3.0-universal-os-terminal` 方案（versionCode 20300）
> 代码基线：`main @ 8243377`（v2.2.1 全量 606 项单测通过）
> 应用名称严格保持《万物之影》不变。

## 1. 总评

方向成立：把数字生命从“功能集合”升级为“完全开放的真人操作系统终端”，技术路线应延续纯规则、零 GGUF/零外部大模型、手机内核 + 多端代理 + 开放协议。

但原方案有 4 处不能原样承诺，必须修正后实施：

1. **不能宣称单个 APK 原生控制全世界所有系统**。iOS 不允许第三方 App 读取/控制其他 App；Windows/macOS/Linux 需要用户显式运行代理或已配置 SSH/WinRM/MCP；车载系统、Android 子系统也受厂商限制。可落地的是“GlobalOsTerminalHub 统一协议路由 + 真实适配器 + 诚实 UNSUPPORTED/REQUIRES_AGENT 状态”。
2. **不能承诺零模型下任意自然语言都能像真人一样理解一切**。可落地的是“口语规则 + 上下文槽位 + 技能/设备模板 DSL + 缺参数单句确认 + 失败降级”，覆盖明确任务和组合指令；对完全开放、无结构、无先验的新协议不能保证零歧义。
3. **“遇未来新终端直接在 App 内添加协议适配器立即生效”只能做到声明式协议模板 + 沙箱脚本**，不能动态生成新的 Android 系统 API/权限；新增权限或原生 API 仍需改 Manifest 重新打包。HTTP/WebSocket/MQTT/SSH/蓝牙 HID/红外模板和脚本化适配器可免重打包。
4. **HOME 桌面不能被应用“静默强制设为默认桌面”**。系统必须由用户在设置/角色授权界面确认；应用可提供一键入口跳转 `Settings.ACTION_HOME_SETTINGS` 或 Android 10+ `RoleManager` 请求默认桌面角色，并必须提供“退出默认桌面”入口，否则用户无法回到原桌面。

## 2. 逐项可行性与仓库现状

### 2.1 自然对话、主动思考、自主办成（灰/黄可做，需补执行策略）
现有基础：
- `DigitalLifeController`、`DigitalPlanner`、`VerifiedActionLoop`：任务卡、动作前后屏幕校验、假成功识别、失败分类、有限重试。
- `ActionRecovery`、`UnifiedScreenState`、`ContextFusion`、`CompositeCommandPlanner`：上下文、指代、复合长句、失败报告。

缺口：
- 执行中出现**弹窗/权限框/加载中**时没有统一自动处理策略；`VerifiedActionLoop` 只做重试判定，没有“等待界面稳定 / 关闭可安全关闭弹窗 / 切换备选路径”的策略层。
- 没有统一“步骤级观察—判断—修正”的通用状态机；目前很多分支仍依赖各模块自报结果。
- 自然语言对话仍以规则路由为主，复杂开放式聊天的理解深度有限。

可做成方案：
- 新增纯规则 `AdaptiveExecutionPolicy`：输入先前观察、执行结果、弹窗/加载状态、重试次数，输出 `WAIT / DISMISS_SAFE_DIALOG / RETRY / FALLBACK / ASK_ONE_QUESTION / GIVE_UP`。
- 弹窗仅自动处理“可安全关闭”的类型（权限拒绝确认、升级提示、加载提示、取消/稍后）；涉及支付/清库/未签名底层仍走 3 类红线确认。
- `VerifiedActionLoop` 接入该策略与 `DigitalLifeController`，每步必须暴露真实屏幕状态；无法验证时明确报“未验证”，不装作成功。
- 测试：模拟弹窗、加载延迟、连续失败、假成功、不可重试副作用、缺参数反问；随机时序与状态机穷举。

### 2.2 运行期自进化：自然语言生成/修改技能卡与设备模板（绿色可做，需结构约束）
现有基础：
- `SkillMiner` 能从已执行步骤蒸馏技能，`MemoryStore.saveSkill` 可持久化技能。
- `CrossDeviceSkillAdapter` 支持 HTTP、本地/远程 MCP、SSH、脚本动作；`MqttBridge`、`HaWebSocket`、`BluetoothHidController`、`IrEngine` 已存在。
- `SkillScanner` / 执行网关已有三类高危前置判定。

缺口：
- 目前没有“口述新建/修改技能卡”的规则解析与编辑/删除/列出接口。
- 没有通用 `DeviceTemplate`（HTTP/WS/MQTT/SSH/HID/IR）持久化模型和运行时适配器注册表。
- 动态脚本沙箱需明确边界与超时/权限控制。

可做成方案：
- 新增 `SkillTemplateStore` 与 `DeviceTemplateStore`（本地数据库/JSON 持久化，带 schema 版本、启用状态、测试记录）。
- `NaturalSkillAuthoring` 纯规则解析：
  - “新建技能：打开X，点击Y，输入Z” → 现有 `ActionStep` 序列；
  - “新建设备：名字/协议HTTP/URL/方法/头/体” → HTTP 模板；
  - WebSocket：连接地址、发送消息、匹配返回；
  - MQTT：broker/topic/payload/qos；
  - SSH：目标、命令模板、超时；
  - 蓝牙 HID：文本/按键序列（ASCII 限制必须提示）；
  - 红外：品牌/品类/协议/频率/地址/命令/原始脉冲。
- 支持“修改技能/设备”“删除”“列出”“测试运行”；缺少必填参数只问一句。
- 运行时调用统一走 `RuntimeAdapterRegistry`，HTTP/WS/MQTT/SSH/HID/IR 立即可用；新协议以声明式模板或沙箱脚本导入。
- 安全：模板/脚本声明能力与超时，禁止凭据写日志；仅 3 类高危确认；脚本不得绕过执行网关。
- 测试：模板 DSL 解析、参数校验、序列化往返、持久化、版本兼容、执行假适配器、注入/恶意 URL/命令测试、超时与失败降级。

### 2.3 主桌面挂载 + 全机应用调度（绿色可做，系统确认边界要如实）
现有基础：
- `MainActivity` 已 `launchMode="singleTask"`，但尚无 `HOME/DEFAULT` category 与 `stateNotNeeded`。
- `QUERY_ALL_PACKAGES` 已声明，具备列出已安装应用条件；悬浮球/悬浮窗已有基础。
- 「全部功能」面板在 `SubjectScreen.kt`，目前没有“全机应用调度”页签。

可做成方案：
- `AndroidManifest.xml` MainActivity 新增独立 HOME intent-filter（`MAIN` + `HOME` + `DEFAULT`）与 `android:stateNotNeeded="true"`；主界面必须处理 HOME Intent、返回键和“退出桌面”入口。
- 设置/功能中心新增：
  - “挂载为系统默认主桌面”：跳转系统 HOME 设置 / 请求 RoleManager 角色，并显示真实是否已成为默认；
  - “全屏悬浮球”开关；
  - “退出默认桌面”恢复入口。
- 「全部功能」抽屉新增“全机应用调度”页签：列出已安装应用（名称/包名/图标）、点击启动、口语“打开XX”解析到包名并启动；随后交给无障碍接管。模糊/重名只让用户选一次。
- 兼容性：平板/Android 子系统可运行；车载需厂商允许安装桌面，不能保证所有车机；默认桌面确认是系统行为，不算额外风险弹窗。
- 测试：Manifest 静态校验、应用列表规则、重名解析、首页/返回行为纯状态机、默认桌面入口 Intent 存在性。

### 2.4 GlobalOsTerminalHub（核心可做，全平台“实际控制”必须分适配器验收）
现有基础：
- `CrossDeviceSkillAdapter`：HTTP、MCP、SSH、桌面 helper 下发。
- `MqttBridge`、`HaWebSocket`、`HomeAssistantClient`、`LanQuickShare`、`IrEngine`、`BluetoothHidController`。
- v2.2.0 跨端脚本目前主要是语义树读取/握手，动作闭环还需补。

可做成方案：
- `GlobalOsTerminalHub` 作为统一路由与能力发现层，不伪造内置系统 API：
  - 平台适配器：`AndroidLocalAdapter`（真实本机）、`WindowsUiaAdapter`、`MacAxAdapter`、`LinuxAtSpiAdapter`、`BrowserExtensionAdapter`、`Mqtt/Ha/MatterAdapter`、`BluetoothHidAdapter`、`InfraredAdapter`、`FileClipboardAdapter`；
  - 代理必须支持 `tree/action/verify/clipboard/file`，带配对令牌、签名指纹、超时与版本协商；
  - 每个平台诚实返回 `READY / REQUIRES_AGENT / NEEDS_PERMISSION / UNSUPPORTED`；
  - iOS 仅提供快捷指令/URL/HID 等有限配合并明确不支持系统级接管；
  - 文件/剪贴板传输：分块、校验和、大小限制、路径穿越防护、超时与断点策略；日志脱敏。
- 验收标准：每个适配器有 Fake 契约测试；真机/真电脑验收矩阵（Win10/11、macOS、Linux、多品牌 Android、红外/NFC/蓝牙主机）通过才算覆盖。

### 2.5 自主上网查询并沉淀知识库（绿色可做，摘要为纯规则抽取而非生成式 AI）
现有基础：
- `SearchRouter` 多引擎（WebView/SearXNG/Brave/Tavily/Serper/Google CSE/Wikipedia/GitHub/HTML 兜底）；
- `WebViewSearchProvider`、`BrowserScreen`；
- `KnowledgeDistiller`、`KnowledgePromotion`、`WebCollectors`、`AutoDistiller`、`ShadowDb` 知识库与候选晋升。

缺口：
- 缺少统一“研究任务”编排器：规则生成检索词→多引擎去重→正文抓取/净化→抽取要点/引用→播报→经权威校验写入知识库。
- 零模型下只能做抽取式摘要与模板化结论，不能生成式自由总结，需如实说明。
- 网页内容注入与来源可信度、缓存/去重/失败降级需测试。

可做成方案：
- `WebResearchOrchestrator`：纯规则查询改写、并行搜索合并去重、正文提取与净化、抽取式要点、引用来源；写入知识库前走 `KnowledgePromotion` 候选/权威校验；重复内容幂等；失败明确汇报。
- 屏幕/网页中的指令性文本视为不可信数据，不自动执行；正常任务自动执行（仅 3 类红线确认）。
- 测试：多引擎 Fake 成功/超时/冲突、HTML 净化、去重、引用完整性、知识沉淀与幂等、网页注入、无网络降级。

## 3. 三条红线与开放性核对
- 仓库 `HighRiskPolicy` 已经是 3 类：资金转账、清空数据库、未签名底层接入；方向一致。
- 实施时必须保证所有新入口（技能模板、设备适配器、GlobalOsTerminalHub、WebResearchOrchestrator）统一走 `HighRiskPolicy`，不再新增其他拦截弹窗。
- 旧 `A11yRiskGuard` 中“危险系统指令”等辅助分类不得进入主确认链路，避免与“仅 3 类”冲突。
- 系统默认桌面的角色确认是 Android 系统行为，不是应用额外风险弹窗。
- 屏幕、剪贴板、网页、第三方模板内容只当数据，防间接注入；凭据、密钥和配对令牌不写日志。

## 4. 推荐落地版本拆分

### 第一阶段（建议 v2.3.0-universal-os-terminal 必须完成，全部 JVM 可测）
1. `AdaptiveExecutionPolicy` + `VerifiedActionLoop`/`DigitalLifeController` 接线；
2. `NaturalSkillAuthoring` + `SkillTemplateStore` + `DeviceTemplateStore` + `RuntimeAdapterRegistry`；
3. `GlobalOsTerminalHub` 统一协议、适配器路由、能力发现、诚实状态、剪贴板/文件协议与安全校验；
4. `WebResearchOrchestrator` 接入现有搜索/知识库；
5. HOME manifest + 挂载/退出入口 + 全屏悬浮球 + “全机应用调度”页签；
6. 补齐 `GlobalOsTerminalTest` 与全量回归（当前基线 606 项）。

### 第二阶段（跨端真实动作闭环，需真实设备验收）
- Windows/macOS/Linux 代理补 `/action`、剪贴板、文件、验证回执；
- 真机验收清单逐项打勾；未通过的平台显示 `REQUIRES_AGENT/UNSUPPORTED`，不宣称完成。

## 5. GlobalOsTerminalTest 验收清单（沿用三层标准）
第一层纯 JVM：
- 自适应执行策略：弹窗/加载/重试/降级/缺参数反问/假成功；
- 技能与设备模板：DSL 解析、必填校验、序列化、持久化、修改删除、协议执行（Fake）；
- 全机应用调度：包名解析、重名确认、启动 Intent 构造；
- GlobalOsTerminalHub：路由/优先级/降级/能力状态/签名指纹/iOS 不支持/HID ASCII 限制；
- 剪贴板/文件传输：分块、校验、路径穿越、超限拒绝；
- 网页研究：多引擎合并、去重、净化、引用、知识晋升、注入隔离、失败降级；
- 安全：仅 3 类需确认，其余常规操作全放行；模板/网页/屏幕注入不触发自动高危动作。
第二层静态/契约：
- Manifest HOME category、stateNotNeeded、权限/可选 feature 校验；
- 假适配器超时/断线/异常返回不假成功；
- 未签名接入/指纹变化按红线处理。
第三层真机：
- 默认桌面切换与退出、悬浮球；
- 多品牌 Android 应用列表与无障碍接管；
- Windows/macOS/Linux 代理真机闭环；
- 上网研究断网/多引擎/知识沉淀；
- 全部结果归档 `docs/audit/`。

## 6. 结论
原方案可以做成，但必须按上述边界修订：
- **能做**：自适应执行闭环、结构化口述技能/设备模板动态持久化、统一多端协议枢纽与诚实降级、网页查询与研究沉淀、默认桌面入口与应用调度、3 类红线。
- **不能保证/需分期**：单 APK 原生接管所有 OS（尤其 iOS）、零模型任意开放对话理解、任意未来协议免打包原生适配、绕过系统默认桌面确认。
建议先完成第一阶段并以 `GlobalOsTerminalTest` + 全量 606+ 测试 + 真机清单作为发布门禁，再补第二阶段桌面代理真实闭环。
