# 万物之影 v2.1.3-3d-ultra 全链路复测与红队审计报告

- 审计日期：2026-12-26
- 审计对象：
  - 已发布 Release APK：`ShadowOfAllThings-2.1.3-3d-ultra-arm64.apk`
  - APK SHA-256：`f4f3394003abd1548df6d34249d19731ec67468150c17d90cbceacb564fb1941`
  - APK 大小：1,046,618,757 字节
  - 对应源码基线：`main @ cb4904c`
  - 修复验证基线：当前工作区（修复代码尚未升版/重新打包）
- 审计范围：数字生命五件套规则闭环、动作前后屏幕校验与重试、ViewModel 集成、3D 黑曜机神程序化网格、主页 HUD、博士人格改写，以及 v2.1.3 Release 包静态与签名完整性。

## 1. 结论摘要

- **Release 包本体验收通过**：包名/版本、ZIP 完整性、v2 签名、16 KB 对齐、`classes.dex` 新类、嵌入 Python 源码、1.16 GB 知识镜像哈希全部一致；证书指纹与历史原装签名一致。
- **全量单元测试通过**：`564` 项通过，`0` 失败、`0` 错误、`0` 跳过。
- **数字生命新逻辑发现 3 个 P1 + 6 个 P2 问题**：
  - 其中 1 个 P1 为**高风险操作可能被自动重试**的安全/可靠性问题；
  - 其余均已在工作区修复并补充回归测试；
  - 1 个 P2（3D 场景 20 Hz 全量重建的性能风险）仅量化记录，未做优化。
- **重要提示**：当前 GitHub Release 上的 v2.1.3 APK 是 **修复前** 的 `cb4904c` 构建，不包含本次修复；如需让手机端拿到修复，建议升版 `2.1.4-3d-ultra` 重新打包发布。

## 2. 静态与包体校验结果

| 检查项 | 结果 | 证据 |
|---|---|---|
| 包名/版本 | `com.shadow.allthings` / `20103` / `2.1.3-3d-ultra` | aapt2 dump badging |
| ZIP 完整性（641 entries） | `testzip=None` | audit213_apk_static.log |
| APK 签名 | v2 通过；v1/v3 未启用；1 signer | audit213_signature.log |
| 签名证书 SHA-256 | `93c8e832d6669f052a9779248a7a91b6202da1d73be99b8dcacbfc4f4420eff8` | apksigner |
| 16 KB 对齐 | `zipalign -c -P 16 4` 通过 | audit213_zipalign.log |
| 常规 4 字节对齐 | `zipalign -c 4` 通过 | audit213_zipalign4.log |
| DEX 新类 | `VerifiedActionLoop`、`DigitalLifeController`、`DigitalPersona`、`Spatial3DEngine`、`AVATAR` 均存在 | audit213_apk_static.log |
| 30 个嵌入式 ELF `.so` | PT_LOAD 最小 p_align 全部 16384（16 KB） | audit213_apk_static.log |
| 嵌入 Python 源码 | `app.imy` 内 2 个 `.py` 与仓库源文件 SHA-256 全部一致 | audit213_apk_static.log |
| 知识镜像 | APK 内 `lib/arm64-v8a/libshadow_system_ro.so` 1,160,978,432 字节，SHA-256 `4c75436bb7ba921b24bfd31a94f086db1a175a5dc28f1c4b19c242cb71cef2cb`，与 `mirror_ro.sqlite` 一致 | audit213_apk_static.log |

> 说明：未运行任何手动 `zipalign`/`apksigner` 后处理；以上仅为只读校验结果。

## 3. 动态与随机测试结果

| 测试项 | 结果 | 说明 |
|---|---|---|
| 全量单测 `testReleaseUnitTest` | `564 / 0 / 0 / 0` | 5m31s，BUILD SUCCESSFUL |
| `DigitalLifeTest` | 11 项全部通过 | 新增失败分类、多步 expect、重试边界、眼睛状态、任务推进、代码块保留 |
| `Ultra2130Test` | 2 项全部通过 | 3D 场景完整性与 20,000 + 3,000 轮随机变异 |
| 随机变异不变量 | 不崩溃 | 随机字符串/动作/意图/观察结果下任务进度、状态、建议分类保持合法 |
| 3D 网格完整性 | 通过 | AVATAR 12 个部件，3215 顶点、4412 三角面，索引/有限值/预算均通过；动画帧间顶点变化 |

## 4. 发现问题与修复

| ID | 级别 | 问题 | 影响 | 修复状态 |
|---|---|---|---|---|
| A1 | P1 | 高风险/已确认动作仍可能进入自动重试 | 已确认的支付类 `TAP` 若界面未变，可能被重复点击，违背“有副作用动作不重试” | 已修复：风险/已确认时 `allowRetry=false`；新增回归测试 |
| A2 | P1 | 多步动作把所有步骤的 `expect` 都拿去校验最终屏幕 | 前一步页面文字消失会误判失败并多跑一次，常见多步流程假失败 | 已修复：只校验最后一条非空 `expect`，分步由执行器校验；新增回归测试 |
| A3 | P1 | `ActionRecovery` 只要包含“确认”就判为高风险 | 失败文案“无法确认「WLAN」”被误判成需授权，放弃重试并给出错误建议 | 已修复：仅匹配“需要确认/本机确认/高风险/高危/审批”等显式词；新增回归测试 |
| B1 | P2 | 屏幕观察失败后眼睛/身体就绪状态仍显示已观察 | 无障碍快照为 null 时 HUD 误报“已观察”，身体误报眼就绪 | 已修复：新增 `hasObservation`，失败重置为 false；HUD 识别“未读取” |
| B2 | P2 | 任务状态在异常分支卡 RUNNING / 误报成功 | 清空记忆待验证、工具不存在、工具输出失败、扫描进行中、探测空地址、蜂群有 SKIPPED 节点时状态不准确 | 已修复：确认/取消清空收尾、工具失败判失败并附建议、扫描/探测早退收尾、蜂群改用 `DagResult.ok` |
| B3 | P2 | 新对话不清理旧任务 | 多跳推理、实验室等不走主链的分支会残留上一轮任务卡 | 已修复：`send()` 新回合开始即清理旧任务 |
| B4 | P2 | `Dispatchers.IO` 线程直接回写 Compose 状态 | `refreshDigitalScreen()` 在 IO 线程更新数字生命 state，存在并发/重组风险 | 已修复：改为 `observeDigitalScreen()`，IO 仅抓屏，回主线程再更新状态 |
| B5 | P2 | `markActive(1)` 后旧 ACTIVE 步骤未标 DONE | 任务推进时可能出现两个 ACTIVE，进度与当前步不一致 | 已修复：前序 PENDING/ACTIVE 统一置 DONE；新增测试 |
| B6 | P2 | 博士口吻改写会改动代码块；SCROLL_FORWARD 成功条件不一致 | 代码块中 `✅ ` / `没听清` 被替换；滑动手势仍显示“返回成功” | 已修复：保护 ``` 代码块；滑动纳入视觉动作；新增测试 |
| B7 | P2（风险） | 3D AVATAR 场景每 50 ms 全量重建并删除/重上传 12 组 GPU 缓冲 | JVM 实测 20 次构建 131 ms（约 6.6 ms/次，不含 GL 上传），在手机端叠加 20 Hz 上传可能带来帧抖动/功耗 | **未优化**，已记录并建议后续改为静态机体缓存 + 仅动态部件重建/降频 |

## 5. 残余项与未覆盖范围

1. **真机运行时未覆盖**：容器内无可用真机/模拟器，GLES 实际帧率、触控命中、vivo 安装升级、系统无障碍实操仍需手机验收。
2. **已发布 v2.1.3 APK 未包含本次修复**：修复目前停在源码工作区（已通过 564 项测试）；需升版 `20104 / 2.1.4-3d-ultra` 并重新 `assembleRelease` 后才会进入可下载包。
3. **功能覆盖仍非全量**：职业卡执行、部分本地命令/语音人格分支尚未接入数字生命任务卡；任务卡片进度仍主要是 0% → 100%，尚未显示执行中第 N 步实时百分比。
4. **3D 性能风险**：见 B7，建议在真机实测 FPS 与内存后再决定是否优化。

## 6. 验收建议

1. 将本次修复升版为 `2.1.4-3d-ultra`（`versionCode 20104`）。
2. 用原装 `shadow-release.jks` + Gradle 原生 `assembleRelease` 重新打包，继续沿用只读校验，不做手动后处理。
3. 真机重点复测：多步“打开设置并进入 WLAN”、高风险点击不重复触发、失败后自动重试一次、清空记忆确认/取消任务收尾、3D 机神连续旋转 60 秒的帧率与温度。
