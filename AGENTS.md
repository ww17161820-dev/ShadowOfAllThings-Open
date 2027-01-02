# 《万物之影》项目规则 · 永恒强制回归门禁 + 四同步铁律（v5.2.0-wanbo-oek）

本仓库任何一次代码改动、技能发布或安装包构建，**必须**完整通过以下四项门禁；任一项未满分通过，**禁止出包、禁止发布或上线新技能**：

1. **全量单元测试 100% 通过、0 失败**：`./gradlew :app:testDebugUnitTest --console=plain --no-daemon`。
2. **100,000 题终极金标 100,000 / 100,000 通过、0 失败**：测试类 `OmniGold100kTest`，主程序内置确定性引擎 `OmniGold100kEngine`（10 组 × 10,000 题，固定种子，不依赖测试大文件，不膨胀 APK）。
3. **WorldMesh 0 模型铁律（白名单）扫描 0 违规**：`LivingIronLaw.scan(app/src/main/java, includeBuildScript = true)` 必须为空；端侧模型只允许 `ModelGovernance` 白名单内条目经外置按需下载 + SHA-256 校验使用，权重文件**永不进 APK**（assets 内 0 个 gguf/onnx/tflite/safetensors/pt/bin），云端 AI 接口（openai.com / api.openai / chatgpt.com / deepseek.com）一律禁用。
4. **全量数据零减少校验通过**：1,282,859,008 字节系统镜像（SHA-256 `e59aa813484990a451d9e4a19b203736aa2af10561143f72a66ec9e04600900d`）；593,775 知识与 420,000 百科（派生总数 1,013,775 条）；9,581 技能；14,640 职业卡；14 门类 118 学科；35 能力卡；89 工具；10 验收链路；5 页；30-70 机甲全息界面。

## 四同步铁律（永久强制，详见 `.trae/rules/omni-four-sync.md`）

未来任何版本更新、功能新增或微调，必须同时完成以下四同步，任何一项未同步完禁止出包或上线：

1. **代码与 5 页 UI 界面同步**：新功能必须在 5 页/功能中心/能力地图提供真实可见、可点击、可浏览入口；必须闭环 `actionId → ViewModel → 真实引擎 → 结果状态持久化 → 页面实时显示`；禁止假按钮、空 `onClick`、TODO/占位页、假数据。
2. **代码与能力总线/六器官总装同步**：新功能必须接入 `OmniCapabilityFabric`、`ToolProtocolCatalog`、`CapabilityRegistry` 与 `DigitalHumanAssembler` 六器官遥测；冻结口径零减少。
3. **代码与十万金标/单元测试同步**：新功能必须纳入 `OmniGold100kEngine` 校验规则与单元测试，实际跑通 100,000/100,000、0 失败。
4. **本地改动与 GitHub 私人仓库同步**：过门打包后必须推送全部源码与正式签名 `.apk` 到私人仓库 `main` 和对应 Release；必须经 GitHub API 复核 main SHA、tag、Asset 名称/state=uploaded/size 与本地一致；未复核前标记 `REMOTE_PENDING`，不得宣称同步完成。

## 强制执行入口

- 本地/CI 总门禁：`./scripts/release_gate.sh`（含四同步本地三项）；发布后远端 API 复核：`./scripts/release_gate.sh --verify-remote`（需 `GH_TOKEN`）。
- Gradle 发布门禁：`./gradlew :app:omniEternalGate`（`assembleRelease` / `bundleRelease` 自动依赖此任务，未过门禁无法出包）。
- 技能上线门禁：`SkillReleaseGate.decideWithEternalGate(...)` 或传入 `GateOptions(requireEternalGate = true)`；需先记录四项全绿且 `fourSyncPassed=true` 的 `EternalRegressionGate` 证据，否则一律 REJECT。
- 四同步策略代码：`FourSyncPolicy.audit(...)`；真实 UI 入口：首页「金标自检」快捷胶囊与 `＋ 全部功能 → 数字人 · 语音 · 金标`（含六器官诊断、拟人语音自检、十万金标自测/抽考、设备验收）。
- 真机自检指令：在 App 输入 `金标自测` 运行 100,000 题全量自测；输入 `抽考十万题` / `抽考十万题 20` 随机抽考。自测为后台异步、无副作用（只调用纯评估入口，不改真实审批/记忆审计统计）。

## 诚实口径

- 十万金标与相关验收均为“确定性生成器自动质检（种子规则）”，不冒充人工复核，不冒充真机实测；真机麦克风/扬声器时延、安装包签名与设备兼容性需另行真机/构建复核。
- 页面自检的语音部分明确标注“算法自检，非真机麦克风实测”；未授权/未就绪时显示真实原因，不伪造成功。
- 发布日志与汇报必须如实记录通过数、失败数、哈希与验签结果；禁止伪造计数或跳过门禁。
- 签名口令仅通过进程环境变量（`SHADOW_STORE_PASSWORD` / `SHADOW_KEY_PASSWORD`）内存注入，绝不写入代码、脚本、日志或提交记录；GitHub 令牌同理。
