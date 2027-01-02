#!/usr/bin/env python3
"""批次 F4：模块依赖方向校验（Gradle 模块图单向约束）。

对照 Now in Android 的模块化原则，冻结以下规则：
  R1  所有 include 的模块目录必须真实存在 build.gradle.kts，依赖必须指向已注册模块；
  R2  :core:* 不得反向依赖 :app 或 :feature:*；
  R3  :feature:* 不得互相依赖，也不得依赖 :app；
  R4  :core:model 零模块依赖（纯 Kotlin 领域模型）；
  R5  :core:common 只允许依赖 :core:model（纯 Kotlin 工具层）；
  R6  依赖图必须无环；
  R7  只允许 :app -> core/feature、:feature -> core 的单向依赖；
  R8  :core:data 是数据层，只允许依赖 :core:model / :core:common（不得依赖 designsystem / app / feature）。

退出码 0 = 全部门禁通过；非 0 = 输出违规清单并失败。
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def module_dir(module: str) -> Path:
    return ROOT / module.lstrip(":").replace(":", "/")


def main() -> int:
    settings = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
    modules = re.findall(r'include\("(:[^"]+)"\)', settings)
    errors = []
    deps = {}

    # R1：模块与依赖登记
    for m in modules:
        bf = module_dir(m) / "build.gradle.kts"
        if not bf.is_file():
            errors.append(f"{m}: 目录缺少 build.gradle.kts")
            deps[m] = []
            continue
        txt = bf.read_text(encoding="utf-8")
        deps[m] = sorted(set(re.findall(r'project\("(:[^"]+)"\)', txt)))
    for m, ds in deps.items():
        for d in ds:
            if d not in modules:
                errors.append(f"{m} 依赖未在 settings.gradle.kts 注册的模块 {d}")

    # R2 / R3 / R7
    for m, ds in deps.items():
        if m.startswith(":core:"):
            for d in ds:
                if d == ":app" or d.startswith(":feature:"):
                    errors.append(f"{m} 是 core 模块，不得反向依赖 {d}")
        if m.startswith(":feature:"):
            for d in ds:
                if d == ":app":
                    errors.append(f"{m} 是 feature 模块，不得依赖 :app")
                if d.startswith(":feature:") and d != m:
                    errors.append(f"{m} 是 feature 模块，不得依赖其它 feature: {d}")

    # R4 / R5：纯 Kotlin 模块的零/限定依赖
    if ":core:model" in deps and deps[":core:model"]:
        errors.append(f":core:model 必须零模块依赖，实际依赖 {deps[':core:model']}")
    if ":core:common" in deps:
        bad = [d for d in deps[":core:common"] if d != ":core:model"]
        if bad:
            errors.append(f":core:common 只允许依赖 :core:model，实际依赖 {bad}")

    # R8：数据层依赖白名单
    if ":core:data" in deps:
        bad = [d for d in deps[":core:data"] if d not in (":core:model", ":core:common")]
        if bad:
            errors.append(f":core:data 只允许依赖 :core:model / :core:common，实际依赖 {bad}")

    # R6：环检测（三色标记）
    color = {}
    stack = []

    def dfs(m):
        color[m] = 1
        stack.append(m)
        for d in deps.get(m, []):
            if color.get(d, 0) == 1:
                cycle = " -> ".join(stack + [d])
                errors.append(f"模块依赖成环：{cycle}")
            elif color.get(d, 0) == 0 and d in modules:
                dfs(d)
        stack.pop()
        color[m] = 2

    for m in modules:
        if color.get(m, 0) == 0:
            dfs(m)

    if errors:
        print("门禁失败：模块依赖方向违规")
        for e in errors:
            print("  - " + e)
        return 1
    print(
        f"门禁通过：模块依赖单向（共 {len(modules)} 个模块：app→core/feature、feature→core；"
        "core 不反向依赖 app/feature，core:model 零依赖，feature 不互依，无环）"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
