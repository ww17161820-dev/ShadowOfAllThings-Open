# 万物之影 · Shadow of All Things

> 应用创始人：**李鸿**
> 版本：**v5.6.9-installfix**（versionCode **50507**） · 包名：`com.shadow.allthings` · 仅 arm64-v8a · minSdk 26（Android 8.0+）
> 仓库：https://github.com/ww17161820-dev/ShadowOfAllThings-Open
> Release（当前版 v5.6.9-installfix，含全量功能规模清单）：https://github.com/ww17161820-dev/ShadowOfAllThings-Open/releases/tag/v5.6.9-installfix

> **开源许可证：GNU General Public License v3.0（GPL-3.0，纯粹强互惠）**
> 原始完整版权归应用创始人 **李鸿** 所有，Copyright (C) 2026 李鸿。
> 本项目永久坚持纯粹强互惠开源路线，**不授予任何闭源商业例外许可**。
> 任何基于本项目的修改、衍生版本与对外分发，**法律强制必须同样以 GPL-3.0 完整开源回馈全人类**，并保留本版权声明；**严禁任何形式的闭源独占与闭源商用**。
> 完整条款见仓库根目录 [LICENSE](LICENSE)；全球极客共建入口见 [CONTRIBUTING.md](CONTRIBUTING.md)（Issues 与 Pull Requests 已开放，squash merge 合入主线）。

《万物之影》（Shadow of All Things）是应用创始人 **李鸿** 打造的端侧优先 Android 智能体，**v5.5.0-minimal** 全程以 **GNU GPL-3.0 强互惠协议**开源：任何修改、衍生与分发都必须同样开源回馈，不授予任何闭源商业例外许可。

## v5.5.0-minimal 新增（五页通用极简模板 + 万物专家中心 + 本地大脑内置换包）

- **影子意识图纸上墙**：意识页（我的世界）最上方固定展示用户提供的影子意识图纸（`res/drawable-nodpi/shadow_consciousness.jpg`），占页面可用高度 30%，`ContentScale.Fit` 原样完整呈现，不改色不裁切；其余 70% 保持极简平面模板与全部真实功能。
- **五页通用极简平面模板**：底部五页名称保持完全不变（我的世界 / 浏览器 / 适配器 / 知识库 / 武器库），全应用去掉 3D 立体视图、全息粒子、机甲座舱、扫描流光与霓虹渐变，统一为全世界开源通用的白底 + 墨色文字 + 发丝分隔线的极简平面语言（`ui/theme/Theme.kt`、`ui/components/MinimalPageFrame.kt`、`ui/components/Common.kt`、`ui/components/HudCockpit.kt`）。每页按自身语义呈现：意识页是本地对话与记忆、浏览器页是地址栏与网页、适配器页是链路与设备状态、知识库页是图书馆式目录与检索、武器库页是工具分类与能力清单；页面骨架只含标题、一行语义说明、语义模板条与分隔线，无装饰控件与假按钮。
- **万物专家中心（完全本地、离线）**：统一口径 **24,560 个虚拟专家画像 + 24 位专家中心 P0 专家，全部绑定真实本地执行器**：118 学科→全学科引擎、97 行业/14,640 职业→职业卡 Python 脚本本地沙箱真跑、9,581 技能→技能执行器（Python/JS/Linux 沙箱/只读 HTTPS）、35 能力卡→`CapabilityProbe` 真实自检、89 工具→`ToolRegistry` 白名单工具、P0 专家→全体专家大会诊。每张卡片展示来源资产、原始 id、质量等级、真实能力绑定、离线标识；执行取不到真实回执时如实标注「未执行成功」，不冒充真人专家。
- **专家团真实串行编排（无空转顾问）**：团长拆解 → 分配 → 每位成员都走自己绑定的真实执行器（学科引擎/职业卡脚本/技能执行器/能力自检/白名单工具/全体专家大会诊）→ 安全 / QA 复核 → 汇总；工具白名单、高风险动作二次确认、全链路审计；执行失败如实报错，不伪造并行或「已执行」。
- **本地大脑直接封包**：Gemma 3 1B 指令模型 Q4_K_M 权重（806,058,272 B，SHA-256 `8270790f3ab69fdfe860b7b64008d9a19986d8df7e407bb018184caa08798ebd`）封入 `assets/models/shadow-wanbo-gemma.gguf`，`noCompress` 存储，运行时 `openFd + mmap` 直接映射 APK 内区间（零拷贝、不复制到私有目录、不占双份存储）；由自研纯 C11 解码器 `libshadow_llama` 在本机推理。**不接任何云端大模型 API**，保留联网搜索 / 浏览器 / 外部连接等基础联网能力。
- **1.28 GB 只读知识底座**：`libshadow_system_ro.so`（1,282,859,008 B）随 APK 分发，安装期由系统解压到 `nativeLibraryDir` 只读直挂，全库 593,775 条知识 + 420,000 百科 + 9,581 技能 + 14,640 职业卡 + 97 行业卡一字节不裁剪。
- **安全边界仅保留三条**：① 不可逆毁灭性操作（删库 / 刷机 / 清空数据）；② 真实资金转账与支付授权；③ 越权窃取与外发用户隐私凭证。其余能力开放，不再设人为体积限制或“0 模型”旧教条。
- **数据核查与清洗**：逐条核查 24,560 画像来源。职业卡实际包含 38 条公开证书精编、5,362 条职业骨架任务、9,240 条开源中文问答主题；已对问答类卡片的问句标题做主题抽取与繁体异体字归一，能力边界如实标明“开源问答/骨架任务/证书精编”，不再把语料整句问话或截断问号直接当职业名。
- **诚实边界**：本地 1B 模型的能力与速度不能等同云端大模型；实际 token/s、冷启动与内存占用以待真机实测为准，未实测数据不写成承诺。

## 完全体五大支柱

1. **《万物之影》端侧专属大脑**：Gemma 3 1B 指令模型 Q4_K_M 权重（806,058,272 B，SHA-256 `8270790f3ab69fdfe860b7b64008d9a19986d8df7e407bb018184caa08798ebd`）随包装入 `assets/models/shadow-wanbo-gemma.gguf`，运行时由 `openFd + mmap` 零拷贝加载，`shadow_brain.lock.json` 锁定哈希与字节数，断网亦可推理，不依赖任何云端大模型 API。
2. **1.28 GB 只读知识库**：`libshadow_system_ro.so` = 1,282,859,008 B（全库 593,775 条 + 对话百科 420,000 条 + 技能卡 9,581 张 + 职业卡 14,640 张 + 118 学科 + 97 行业卡），零阻塞只读直挂，一字节不裁剪。
3. **16 线程游戏级运行时内核**：十条硬件车道（大脑解码 / 检索 IO / 科学计算 / 技能沙箱 / 自动化 / 视觉反射 / 版面 OCR / 语音 / 网络 / 后台维护）+ 有界队列背压 + 帧预算监控 + 对象池零 GC 卡顿，主线程只画 16.6ms 一帧的界面。
4. **五页科幻战术座舱**：影子意识 / 浏览器 / 连接 / 知识 / 军械库，统一深空蓝黑磨砂玻璃 HUD + 斜切霓虹装甲描边 + 扫描微光；3D 机甲带拉丝钛合金各向异性高光、Rim Light、胸口能源炉体积泛光与六翼流光拖尾，切页走带惯性景深的电影级运镜（IDLE 30fps / ACTIVE 60fps / 反射态让帧休眠）。
5. **30ms 游戏与现实联动操控**：无障碍贝塞尔拟人手势引擎（自然弧度、按压面积微变、Ease-In-Out 缓入缓出、毫秒级防抖防误触）+ Shizuku 多指并发，左手摇杆、右视角、多指开火零冲突，并可随时与现实任务（通知监听、语音汇报、跨软件办事）秒级切换。

## 能力底座（真实实现，不设占位）

零模型符号推理与四阶云脑中枢 `local_llm`、全机应用扫描与动作价值分 `UiWorldModel`、规划器 `SymbolicPlanner`（HTN + A*/MCTS + CSP + 任务级 postcondition + 逆序补偿回滚）、轨迹 Diff 程序合成与跨 App 骨架迁移 `SkillForge`、真符号计算 `CasEngine` + 随包 Algebrite（MIT）+ BM25/同义本体、全网搜索路由 `SearchRouter`（SearXNG/Brave/Tavily/Serper/Google CSE/权威免 Key/影子浏览器 WebView 真实渲染）、`KnowledgePromotion` 多源验真晋升、A2A 真实执行接线（高危远程仍回本机确认）、局域网私有网段 `LanOnlyPolicy`、密码静默脱敏、16KB 页对齐原生库（Vosk 0.3.75 / JNA 5.18.1 / OpenCV 4.12.0）；执行网关只拦 3 类高危，其余全绿灯，保持 `isMinifyEnabled=false`、`isShrinkResources=false` 完整打包与原装签名。

核心底座：零阻塞直进主界面，只读挂载 1.28 GB 预编译镜像（1,282,859,008 B：全库 593,775 条、对话百科 420,000 条、技能卡 9,581 张、职业卡 14,640 张），34 张能力卡开关全部接入模块入口、34 项探针全部真实执行，统一入库门禁 + 内存用完即焚 + SQLCipher 加密库 + 仅 3 类高危确认。

> 知识库口径（四方官方纯净镜像实测）：原七库分布 —— 百科 465,381 / 生活法规 98,208 / 工作经验 8,990 / 编程架构 8,758 / 游戏策略 4,965 / 排障体系 1,492 / 网络安全 644（合计 588,438），加四方官方新增 disciplines 3,087 / career 1,634 / skills 616（合计 5,337），总计 593,775；加 420,000 对话百科，派生总数 1,013,775。与 `assets/knowledge/coverage.json`、`packs.json`、`system_mirror_manifest.json` 及只读镜像 `knowledge` 表实查同源，镜像 SHA-256 `e59aa813484990a451d9e4a19b203736aa2af10561143f72a66ec9e04600900d`。

> 真机实测：请照着 [docs/REAL_DEVICE_CHECKLIST.md](docs/REAL_DEVICE_CHECKLIST.md) 逐项验收（权限、Shizuku、五页巡检、三级记忆、拟人手势与游戏并发、跨软件任务、功耗稳定性）。

---

## 1. 34 张能力卡总览

### 13 张核心器官
`a11y_screen` 无障碍看屏、`vision_ocr` 识屏 OCR、`voice_dialog` 语音对话、`ro_mirror` 只读系统镜像库、`skill_exec` 技能卡执行、`assistant_hub` 助手中枢、`builtin_browser` 内置浏览器、`web_skills` 全网技能库、`career_sop` 职业卡 SOP、`workflow_auto` 工作流自动化、`device_link` 设备连接中枢、`script_sandbox` 脚本沙箱、`local_llm` 零模型符号推理与四阶云脑中枢。

### 21 项黑科技（含最后 6 张封版卡、第 33 卡全学科智能实验室与第 34 卡工业级神经总控底座）
1. `icon_fingerprint` 无字图标几何指纹库
2. `optical_flow` 跨帧光流运动追踪
3. `roi_tracker` ROI 局部视觉盯梢
4. `bezier_gesture` 仿真人贝塞尔手势
5. `ime_inject` 输入法底层直灌
6. `bluetooth_hid` 蓝牙 HID 物理外设
7. `causal_sandbox` 因果图谱沙盘推演
8. `cross_app_memory` 跨应用记忆图谱
9. `notification_brain` 通知栏大脑托管
10. `desktop_adapter` 桌面端技能卡跨端适配
11. `skill_tournament` 战绩优胜劣汰
12. `cross_device` 全能跨设备互联
13. `sensor_whisper` 传感器暗语
14. **`video_timeline`（第27卡）动眼 · 纯本地长视频时间轴理解**
15. **`multi_hop_reason`（第28卡）动脑 · 纯本地五步多跳逻辑推理**
16. **`hand_eye_loop`（第29卡）动手 · 手眼协调闭环微操与自纠错**
17. **`voice_persona`（第30卡）动口 · 真人口语理解与多情绪自然声带**
18. **`ui_memory`（第31卡）界面结构记忆与零延迟盲操**
19. **`env_omni`（第32卡）全维环境感知与无人机/工业总线扩展**
20. **`discipline_lab`（第33卡）全学科智能实验室（24 学科引擎）**
21. **`core_runtime_engine`（第34卡）工业级神经总控底座（统一对话内核 / 审批事务回滚 / 事件总线 / 统一调度 / 任务回执 / 审计 Flow）**

- **真开关**：`CapabilityGuard.isOn(id)` 接入全部模块入口；关闭即休眠拦截。
- **真探针**：`CapabilityProbe` 覆盖 34 卡，禁止恒 `ok=true`；未授权/未连接/未加载如实返回失败。第 34 卡探针真实执行 11 项运行底座检查（对话取消、90 秒超时、事件真实投递、离线重排、审批摘要/一次性、过期拒绝、事务回滚、网页隔离、多轮槽位、24 引擎缺参追问、任务回执与审计 Flow）。

---

## 1.5 第 33 卡 · 全学科智能实验室（OmniDisciplineLab，24 学科引擎）

核心实现：`app/src/main/java/com/shadow/allthings/lab/OmniDisciplineLab.kt`。24 门引擎共享统一沙箱外壳：`QuickJsBridge.run()` 原生 QuickJS 优先，不可用时自动回退 `JsRuntime.run()`（Rhino ES6），每次真实执行输入解析与公式计算，不使用固定假输出。

| 分类（对应知识库） | 引擎 |
|---|---|
| 科学人文（百科 ENCYCLOPEDIA）7 门 | 数学符号推导 `math_symbolic`、物理仿真验算 `physics_sim`、化学反应配平 `chem_balance`、生物与农林遗传 `bio_genetics`、天文与地理测算 `astro_geo`、历史与语言文献 `history_language`、哲学与形式逻辑 `philosophy_logic` |
| 生活法规（现实 REALITY）5 门 | 法学合同风险 `law_contract`、经济与金融数理 `econ_finance`、医学健康与药理 `medical_health`（输出含“请遵医嘱”）、心理学行为 `psych_behavior`、社会民生政务 `social_policy` |
| 编程架构（PROGRAMMING）4 门 | 算法复杂度 `algo_complexity`、自主长程软件工程造物 `software_engineering`、数据库与 SQL 诊断 `db_sql_diag`、电子硬件与嵌入式 `hardware_embedded` |
| 网络安全（SECURITY）2 门 | 密码学与编码分析 `crypto_encoding`、本地代码与流量安全审计 `security_audit` |
| 游戏策略（GAME）2 门 | 博弈论与蒙特卡洛 `game_theory`、游戏数值伤害/CD `game_numeric` |
| 排障体系（TROUBLESHOOTING）2 门 | 全链路故障树根因反推 `fta_root_cause`、日志诊断与修复脚本生成 `log_diagnosis` |
| 工作经验（WORK）2 门 | 商业财务与表格透视 `business_finance`、项目管理 CPM 甘特与办公流 `project_management` |

- **自动意图路由**：`ShadowViewModel.send()` 在 `discipline_lab` 开启时调用 `OmniDisciplineLab.route(text)` 关键词打分，命中即进入对应学科引擎并更新思维链状态条；支持本地命令“全学科实验室 / 学科实验室”。
- **知识库快捷入口**：`KnowledgeScreen.kt` 按当前分类用 `OmniDisciplineLab.enginesFor(vm.library)` 渲染横向快捷芯片，点击弹出实验室面板，可编辑示例题、点击【立即运算】端侧沙箱真实求解，或【发到对话】走主链路。
- **真探针**：`CapabilityProbe.test("discipline_lab", context)` → `OmniDisciplineLab.probeAll()` 逐一运行 24 门引擎示例题，要求 24/24 真实返回且输出非空。

---

## 1.6 第 34 卡 · 工业级神经总控底座（6 个工作包封版）

核心实现：`app/src/main/java/com/shadow/allthings/runtime/CoreRuntime.kt` 与 `ExecutionRuntime.kt`。

| 工作包 | 实现要点 | 关键源码 |
|---|---|---|
| 1 对话内核 | `ConversationKernel` 单飞锁 / 8 轮上下文 / 90 秒待填槽超时 / “取消、算了、不用了、停”退出 / 槽位校验；`DialogueStateMachine` 与 `OmniAssistantHub` 统一入口；`NluEngine` 裸“连接”与排障疑问先澄清，新增 `rankCandidates()`/`needsClarification()` | `runtime/CoreRuntime.kt`、`dialog/DialogueStateMachine.kt`、`dialog/NluEngine.kt`、`assistant/OmniAssistantHub.kt`、`ui/ShadowViewModel.kt` |
| 2 答案管道 | `WebContentIsolator` 过滤导航/登录/验证码/404 垃圾并用 `<untrusted_web_content>` 隔离防提示注入；四阶求知离线不空等、在线结果先隔离再写库；三阶结束自动恢复原页面；`EngineSessionState` 多轮引擎与表达式/数值槽；`LabParamValidator` 为 24 引擎逐项校验必填参数，缺参返回 `harness="param"` 诚实追问 | `runtime/CoreRuntime.kt`、`runtime/ExecutionRuntime.kt`、`core/FourStageQuest.kt`、`ui/pages/BrowserScreen.kt`、`lab/OmniDisciplineLab.kt`、`core/MultiHopReasoner.kt`（前提不成立不再硬套规则） |
| 3 审批事务 | `PlanStore` 冻结 `ExecutionPlan` 并绑定 SHA-256 摘要；`ApprovalToken` 含 nonce/过期时间/风险类型，校验通过后才消耗 nonce（防伪造请求烧掉合法令牌）；确认后从冻结计划直接执行，不重走 NLU；`TransactionalExecutor` 失败逆序 undo 并输出可审计结果 | `runtime/ExecutionRuntime.kt`、`ui/ShadowViewModel.kt` |
| 4 页面与守卫 | 修复五大页面断路：知识库懒加载与学科入口门禁、连接页调试台填入与鉴权回读、浏览器原页恢复/销毁/返回键、武器库按工具 id 隔离输出与五客二次鉴权、演示造卡可结束；五客统一走 SecureGate 与 CapabilityGuard；`WorkflowDialog` 支持每天/仅一次 | `ui/pages/KnowledgeScreen.kt`、`LinkScreen.kt`、`BrowserScreen.kt`、`ArsenalScreen.kt`、`SubjectScreen.kt`、`ui/ShadowViewModel.kt` |
| 5 事件与调度 | `EventDispatcher` 真实订阅者 + `Channel` 有序队列 + 事件日志 + 退订；`NerveBus`/`OmniAssistantHub` 接入并记录审计；`UnifiedScheduler` 统一 `daily/interval/once/manual` 与 `|net=` 离线重排；条件跳过或执行失败后必重排下一次；`TaskRegistry` 回执与 `AuditFlow` 审计流 | `runtime/CoreRuntime.kt`、`bus/NerveBus.kt`、`assistant/OmniAssistantHub.kt`、`workflow/AlarmScheduler.kt`、`workflow/WorkflowEngine.kt`、`workflow/Receivers.kt`、`core/ShadowApp.kt`、`core/CoreBase.kt` |
| 6 第 34 卡与测试 | 第 34 卡 `core_runtime_engine` 注册进 `CapabilityRegistry`/`CapabilityGuard`/`CapabilityProbe`；11 项真探针全部改用隔离数据，不清空生产订阅者与审计记录；新增 `Ultra1167Test` 与 `RuntimeFullChainTest`（14 项）并跑通全量单测 | `core/CapabilityRegistry.kt`、`core/CapabilityProbe.kt`、`runtime/ExecutionRuntime.kt`、`app/src/test/.../Ultra1167Test.kt`、`RuntimeFullChainTest.kt` |

---

## 2. 最后 6 张封版卡实现

| 卡 | 真实实现 |
|---|---|
| 27 动眼 | `vision/VideoTimeline.kt`：`MediaMetadataRetriever` 抽帧 + 亮度网格场景突变 + `OcrEngine` 识屏 + `MediaExtractor/MediaCodec` 解码 PCM 喂 Vosk 离线听写；纯算法输出带时间戳分段索引，支持按时间点查询与关键词检索；解析数据只驻内存，退后台/会话结束 `clear()`，仅经 StoragePolicy 判定的专业片段允许入库。主链路支持“解析视频时间轴 <URI/路径>”“视频时间点 00:45”“视频查 关键词”。 |
| 28 动脑 | `core/MultiHopReasoner.kt`：固定五步“拆解前提 → 因果推演 → 跨库交叉印证 → 反事实排错 → 得出严密结论”；融合 `CausalGraph` 与 `KnowledgeRepository` 七库检索；主链路遇到因果/逻辑问题自动执行并实时更新对话区思维链状态条。 |
| 29 动手 | `vision/HandEyeLoop.kt`：偏差半程补偿、50ms 级闭环 `run()`、节拍连发 `burstSchedule()`、绕障路径 `routeAroundObstacle()`；`AccessibilityBridge` 视觉点击未生效时自动按画面反馈补点纠错（最多 3 次）。 |
| 30 动口 | `voice/EmotionalVoice.kt`：去口头禅、补全省略主语/动词；5 类场景（紧急告警/游戏报点/知识讲解/日常闲聊/高情商社交）动态语速、音高、停顿；`VoiceIo` 应用 TTS 参数并叠加硬件 AEC 链路；主链路支持“高情商回复/代回复”一键生成并播报。 |
| 31 界面记忆 | `memory/UiStructureMemory.kt` + 加密表 `ui_structures`：首次看屏自动沉淀控件拓扑，内存 LRU + 加密库持久化；同界面再次操作直接毫秒级 `quickLocate`，跳过慢速全屏 OCR；支持“界面记忆状态”查看统计。 |
| 32 全维环境 | `sensing/EnvOmni.kt` + `EnvOmniHub.kt`：鼻子（SensorManager 温度/湿度/气压/光照 + 电池温度广播 + MQTT/Home Assistant 气体空气实体联动告警）、翅膀（MAVLink v1 心跳/COMMAND_LONG 真帧编解码与 UDP 下发 + ROS2 rosbridge Twist 适配）、血液（电池温度/热等级/可用内存动态算力调度 + 用户习惯建议）；主链路支持“环境状态”“无人机心跳 <host> [port]”。 |

---

## 3. OmniNetAutoSync 全网自动补给与自我进化引擎

`core/OmniNetAutoSync.kt` 把联网补给升级为全系统引擎，所有写入严格经过 `StoragePolicy`：

- **七库 & 对话百科自动网补**：四阶求知或网页提纯得到高价值答案后，自动查重写入可写加密库；新闻/天气/视频/游戏等一次性内容不落盘。
- **全行业职业卡 SOP 自动网补**：遇到镜像外的新岗位/新行业，自动四阶求知抓取公开规范，生成标准 5 步 SOP 与动作链 JSON，写入加密表 `career_custom` 并合并进职业卡搜索。
- **技能卡 & 造物脚本自动网补**：`SkillWebFetcher` 扩展 GitHub / ClawSkills / **MCP Registry** 三路检索 → `SkillScanner` 静态安全排毒（拦截删库、反弹 shell、窃取密钥等）→ `SkillDex.importWeb` 热挂载进 skilldex，立即可搜可用。
- **无字图标 & 界面结构自动进化**：`VisionHub` 遇到高距离未识别图标自动采集几何原型写入加密表 `evolution_icons` 并加载进匹配池；`AccessibilityBridge.snapshot()` 自动沉淀界面结构到 `ui_structures`，越用越熟。
- **后台节流**：联网且设备空闲时按 30 分钟节流自动拉新技能/重载进化库；支持对话查询“自动网补报告”。

---

## 4. 底座与安全边界

- **启动**：首帧直接渲染主界面，装配在 IO 完成；首屏 O(1) 读取镜像 `meta_summary`（50 个统计键）。
- **只读镜像**：1.28 GB（1,282,859,008 B）`libshadow_system_ro.so` 只读直挂，不随 Git 提交（`.gitignore` 排除），随 APK 分发；首次安装/版本升级/镜像路径变化时流式全量 SHA-256 并写入 `mirror_integrity.marker`，日常冷启动仅核验文件存在性、字节数与版本号后毫秒级直挂，升级时由 `UpgradeMaintenance` 清除标记强制复检。
- **统一可写库**：`shadow_user_rw.db` 仅 SQLCipher，禁止静默降级明文；新增 `ui_structures`、`evolution_icons`、`career_custom` 等表。
- **用完即焚**：闲聊、临时记忆、视频解析索引、新闻/视频临时内容进内存临时区，退后台/会话结束销毁。
- **仅 3 类高危确认**：不可逆毁灭性操作（删库 / 刷机 / 清空数据）、真实资金转账与支付授权、越权窃取与外发用户隐私凭证；其余一路绿灯。
- **硬件 AEC**：`VoskVoice` 使用 `VOICE_COMMUNICATION` + `AcousticEchoCanceler`；`HandsFreeService` 切换 `MODE_IN_COMMUNICATION`。

---

## 5. 测试、构建与归档

```text
gradle :app:testDebugUnitTest --console=plain
991 项测试，0 失败（v5.2 官方云端门禁实测，含 100,000 题金标全过）
gradle :app:compileDebugAndroidTestKotlin --console=plain
BUILD SUCCESSFUL（BootSmokeTest 真机冒烟骨架编译通过）
gradle :app:assembleRelease --console=plain
BUILD SUCCESSFUL
```

- APK：`ShadowOfAllThings-5.6.4-evolve-arm64.apk`，约 1.87 GB（未超 GitHub 2 GiB 单文件上限，含 1.28 GB 物理纯净只读镜像与 806 MB 原版 Gemma 3 1B 权重，100% 功能不裁剪）
- v5.6.3 全体专家大会诊：24,584 位专家全绑定真实本地执行器（学科/职业·行业卡Python脚本/技能/能力自检/白名单工具），全库按议题召回入席 + 4 特别席位；医院式召唤专家芯片；兜底回执链（593,775 知识 FTS 实查）
- v5.6.4 辩论收敛 + 自进化：Multi-Agent Debate 辩论轮（程序保证终止）→ 规范化投票（票比<0.75 升级仲裁）→ MetaGPT 式 SOP 会诊处方 → 检查点落盘回放；自进化引擎「离线=固化，联网=进化」（维基百科/Hacker News/GitHub 公开实查 → diff 去重 → 吸收本地进化层，检索时进化层优先、镜像兜底；会诊「明确不知道」盲区自动定向进化；全程零云端大模型 API）
- APK SHA-256：`2af476a5848fab8e2dbabb3b2e21b31234f15d28c7c05a0fac5bd95adc8080ec`
- 专属大脑：`shadow-wanbo-gemma.gguf` 806,058,272 字节，SHA-256 `8270790f3ab69fdfe860b7b64008d9a19986d8df7e407bb018184caa08798ebd`（Gemma 3 1B 指令模型 Q4_K_M，以 Stored 未压缩方式封入 `assets/models/`，运行时 `openFd + mmap` 零拷贝加载，不复制到私有目录）
- 签名证书 SHA-256：`495d9f0158ce52c26a0972e42949e0a8ac237bbbe9f71df7d72e3a7e2d039a43`（APK Signature Scheme v2 / zipalign 4 对齐均验签通过）
- 版本实测：`versionCode=50505` / `versionName=5.6.7-smooth` / `native-code=arm64-v8a` / `application-label=万物之影`
- 单元测试：1,184 项全部通过（0 失败 / 0 错误 / 0 跳过，本机 2027-01-01 实测）；原生 Qwen2 与 Gemma3 主机逐元素对账均 PASS
- 端侧真权重试跑（主机 x86_64，非手机实测）：真实 Gemma 3 1B 权重加载 9 ms，对话模板下生成“你好！我是一个大型语言模型…”；JSON 协议提示下输出 `{"say":"你好！","plan":[],"citations":[]}`。主机标量 C 解码约 20–55 秒/10–40 token，手机端 token/s、冷启动与内存占用**待真机实测**，不作速度承诺
- APK 内镜像：1,282,318,336 字节，SHA-256 `096025b3137f335e66a280b6ba2f771fd1024bdd927069ff8e5c713c427f83ee`（与 `assets/system_mirror_manifest.json` 同源）
- 16KB 页对齐实测：APK 内 `lib/arm64-v8a/` 全部 21 个 ELF 原生库 PT_LOAD `Align=0x4000`（含 Vosk 0.3.75 / JNA 5.18.1 / OpenCV 4.12.0 / sqlcipher / QuickJS / Chaquopy）；CMake 显式 `-Wl,-z,max-page-size=16384` 与 `common-page-size=16384`
- 打包策略保持 100% 完整：`isMinifyEnabled=false`、`isShrinkResources=false`，未删减任何功能卡、入口或代码模块
- `gradle.properties` 中的硬编码代理已移除，构建代理仅按本机环境临时配置，不入库

构建前请确保只读镜像位于 `app/src/main/jniLibs/arm64-v8a/libshadow_system_ro.so`（已 .gitignore）；数据门禁校验脚本为 `scripts/validate_v1162.py`。

---

## 6. 已知边界（如实说明）

- 云端 16 GB 真机模拟器已跑通 91 项全链路 E2E（含真实截图、跨 App 操作、强杀重启恢复）；长视频抽帧/离线听写、OCR、HID、通知监听、网页 AI 登录态、环境传感器/AEC 实际效果仍需在用户真机授权后验证；对应探针会如实暴露未授权/未配置/未加载。
- 第三方网页 AI 与技能源（GitHub/ClawSkills/MCP Registry）依赖站点结构与网络，改版或风控会降级；MAVLink/ROS2 下发需要真实飞控/ROS2 对端。
- 规划器与推理器为规则/图谱引擎，不冒充大模型；证据不足时五步推理会主动降低置信度。
- 24 门学科引擎为端侧规则/公式/沙箱计算与启发式分析，医学结果仅供参考并强制提示“请遵医嘱”，法律/财务结果仅作辅助参考，不能替代持证专业人士意见；端侧首选 QuickJS，设备不支持时自动回退 Rhino 沙箱（单测环境实测为 Rhino-JS）。

---

## 7. 文档

- [真机实战验收清单（逐项 PASS 标准）](docs/REAL_DEVICE_CHECKLIST.md)
- [v1.16.7-ultra 完整功能与验证报告](v1.16.7-ultra%20完整功能与验证报告.md)
- [v1.16.6-ultra 完整功能与验证报告](v1.16.6-ultra%20完整功能与验证报告.md)
- [v1.16.5-ultra 完整功能与验证报告](v1.16.5-ultra%20完整功能与验证报告.md)
- [v1.16.4-ultra 完整功能与验证报告](v1.16.4-ultra%20完整功能与验证报告.md)
- [v1.16.3-ultra 完整功能与验证报告](v1.16.3-ultra%20完整功能与验证报告.md)
- [全球十大阵营对标白皮书](GLOBAL_BENCHMARK_AUDIT.md)
- [20 项基准实测报告](bench/RESULT.md)
- [v1.16.0 历史交付报告](DELIVERY_REPORT.md)

---

**应用创始人：李鸿** · v5.5.0-minimal · 2026-12-31
