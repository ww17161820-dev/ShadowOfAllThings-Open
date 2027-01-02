# 《万物之影》四同步铁律（永久强制门禁）

本规则与 `omniEternalGate`、`scripts/release_gate.sh`、`SkillReleaseGate` 共同执行，适用于未来任何版本更新、功能新增或微调。**任一项未完成，禁止出包、禁止发布或上线新技能。**

## 铁律内容

### 1. 代码与 5 页 UI 界面同步
- 任何新增功能、技能、工具、器官或门禁，必须同步在对应页面、功能中心（`FunctionCenterPanel`）或能力地图（`CapabilityDeck`）提供**真实可见、可点击、可浏览**的入口。
- 必须有完整闭环：`页面按钮 actionId → ShadowViewModel 方法 → 真实引擎调用 → 结果状态持久化 → 页面实时显示`。
- 严禁假按钮、空 `onClick = {}`、TODO/占位页、写死假数据、只写后台代码但页面无入口。
- 页面结果必须持久化到应用存储；切页、返回、重启应用后仍能看到真实结果。
- 当前 v5.1 真实入口：首页快捷胶囊「金标自检」与 `＋ 全部功能 → 数字人 · 语音 · 金标`，包含：
  - `digital.refresh` 刷新数字人/语音/金标真实状态；
  - `digital.organ_diagnose` 六器官健康诊断；
  - `voice.prosody_self_check` 拟人语音 ToBI 韵律与声线算法自检；
  - `gold.self_test_100k` 十万金标全量自测；
  - `gold.draw_10` / `gold.draw_50` 抽考十万题；
  - `digital.acceptance_entry` 10 条设备验收链路；
  - `digital.back_chat` 回到对话页发话。

### 2. 代码与能力总线 / 六器官总装同步
- 新功能必须接入 `OmniCapabilityFabric` 能力门面、`ToolProtocolCatalog` 安全协议、`CapabilityRegistry` 能力矩阵与 `DigitalHumanAssembler` 六器官遥测。
- 必须保持冻结口径零减少：89 工具、35 能力卡、10 验收链、5 页、14 门类 118 条学科记录（一字节不减，按《研究生教育学科专业目录（2022 年）》117 个一级学科 / 36 博专 / 31 硕专 逐条显式映射，目录内缺失的 5 个一级学科在 `discipline_caliber_2022.json` 的 `catalog_supplement` 完整补录），以及 1,282,859,008 字节系统镜像（SHA-256 `e59aa813484990a451d9e4a19b203736aa2af10561143f72a66ec9e04600900d`）、593,775 知识、420,000 百科（派生总数 1,013,775 条）、9,581 技能、14,640 职业卡。
- 行业对标口径：`app/src/main/assets/industry/industry_coverage.json` 必须逐条覆盖 GB/T 4754—2017（含第 1 号修改单，现行有效；修订计划 20253393-T-410 在途）全部 20 门类 / 97 大类、联合国 ISIC Rev.5（现行：22 section / 87 division / 258 group / 463 class）全部 87 个 division，并保留 ISIC Rev.4（21 section / 88 division）作历史交叉映射且标注 `superseded_by: ISIC Rev.5`；每个 GB/T 大类至少挂接 1 张可真实执行的学科实战卡（117 目录一级学科）+ 1 个行业职业能力包；映射只增不减，禁止伪造对口卡凑数。
- 行业卡口径：`app/src/main/assets/industry/industry_cards.pack` 必须严格覆盖 GB/T 4754—2017 全部 97 个行业大类，逐大类手写 ≥5 步实战 SOP + 可运行 Python 脚本 + 交付物指标，97 张卡的标题/SOP/脚本三者互不重复（禁止换名模板复写），并在武器库「行业卡」页签真实展示与执行。
- 行业卡强制门禁：97 张行业卡脚本必须全部在真实 Chaquopy 沙箱逐张跑通 97/97（`IndustryCardAudit`），结果写入审计；云端真机 E2E 必须抽检 5–8 张跨行业代表卡真实点「一键执行」并核对回执。
- `ShadowApp` 启动必须完成 `OmniCapabilityFabric.attach(digitalHuman, naturalVoice)`。
- 每个工具必须有安全协议描述，每个能力卡必须在能力地图中可真实测试。

### 3. 代码与十万金标 / 单元测试同步
- 任何新功能、微调或门禁规则，必须同步纳入 `OmniGold100kEngine` 校验规则与单元测试。
- 必须实际跑通 `100,000 / 100,000` 通过、0 失败；总题数固定 10 组 × 10,000 题 = 100,000，不允许减少题量或跳过分组。
- 主程序内置的确定性引擎不得膨胀 APK：不得把测试题大文件放入 `app/src/main/assets` 或 `res`。
- 金标为“确定性生成器自动质检（种子规则）”，不冒充人工复核或真机实测；真机麦克风/扬声器/点击体验需另行真机验收并如实记录。

### 4. 本地改动与 GitHub 私人仓库同步
- 每次过门打包后，必须把全部源码、测试、脚本与工程配置提交并推送到私人仓库 `main`，同时将正式签名 APK 上传到对应 GitHub Release Assets。
- 发布提交必须与标签一致（`v5.1.0-wanbo-oek`）。
- 必须通过 GitHub API 复核：`main` HEAD SHA 等于本地发布提交、tag 指向该提交、Release Asset 存在且 `state=uploaded`、`size` 与本地 APK 完全一致。
- 未完成 API 复核前，状态必须标记 `REMOTE_PENDING`，禁止宣称同步完成。
- GitHub 令牌仅通过进程环境变量 `GH_TOKEN` 临时使用，绝不写入代码、脚本、日志或提交记录；签名口令仅通过 `SHADOW_STORE_PASSWORD` / `SHADOW_KEY_PASSWORD` 内存注入。

## 强制执行方式

```bash
# 1) 全量单测 + 100,000 金标 + 0 模型铁律扫描 + 数据零减少 + 四同步本地三项 + Gradle 门禁
./scripts/release_gate.sh

# 2) 发布后带 GitHub API 复核（需临时注入 GH_TOKEN）
GH_TOKEN=... ./scripts/release_gate.sh --verify-remote

# 3) 单独运行 Gradle 门禁
./gradlew :app:omniEternalGate --console=plain --no-daemon

# 4) 技能/功能上线门禁
# SkillReleaseGate.decideWithEternalGate(...)，须先记录四项全绿 + fourSyncPassed=true 的
# EternalGateEvidence，否则一律 REJECT。
```

## 失败处置

- `FourSyncPolicy.audit(...)` 任一本地项失败：立即停止打包，补齐真实 UI 入口/真实引擎调用/协议/遥测/金标规则后重跑。
- 全量单测或十万金标有任一失败：修复后重跑，不允许降低题量或跳过测试。
- GitHub API 复核失败（远端 SHA/标签/资产不符或缺失）：不得宣告发布完成，重新推送/上传并复核。
