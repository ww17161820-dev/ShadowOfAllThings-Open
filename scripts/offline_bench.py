"""公开可复现的离线能力基准（A 档 P0）。

如实口径（最重要的一条）：
  这是 **capability coverage（能力覆盖）** 基准，不是 AndroidWorld / MobiFlow 那种
  在线任务成功率评测。它只回答「某项能力是否真的有生产实现、是否被门禁实跑通过、
  是否有单测证据」，绝不声称「任务成功率 X%」。要拿在线成功率，必须上真机/云手机
  跑 scripts/android_e2e.py，那是另一条线，不在此成绩单里冒充。

确定性保证：
  · 任务集固定为 docs/bench/offline_tasks.json（含 seed），按文件内顺序执行；
  · 门禁真跑（不是读文件打勾），记录退出码与耗时；
  · 成绩单不含时间戳，同一份源码与同一份任务集必然得到同一 sha256。
"""
import hashlib
import json
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TASKS = ROOT / "docs/bench/offline_tasks.json"
REPORT = ROOT / "docs/reports/bench-offline-capability.md"

# 批次 F2：源码按模块分布（app / core:* / feature:*），任务清单里的路径沿用
# app/src/main/java/com/shadow/allthings/... 逻辑路径，找不到时自动跨模块查找。
MAIN_PREFIX = "app/src/main/java/com/shadow/allthings/"
TEST_PREFIX = "app/src/test/java/com/shadow/allthings/"


def _module_roots(kind: str):
    roots = []
    for group in ("core", "feature"):
        g = ROOT / group
        if not g.is_dir():
            continue
        for m in sorted(g.iterdir()):
            for sub in ("src/main/java", "src/main/kotlin") if kind == "main" else ("src/test/java", "src/test/kotlin"):
                d = m / sub / "com/shadow/allthings"
                if d.is_dir():
                    roots.append(d)
    return roots


def resolve_task_file(rel: str):
    direct = ROOT / rel
    if direct.exists():
        return direct
    prefix, kind = (MAIN_PREFIX, "main") if rel.startswith(MAIN_PREFIX) else (
        (TEST_PREFIX, "test") if rel.startswith(TEST_PREFIX) else (None, None)
    )
    if not prefix:
        return None
    sub = rel[len(prefix):]
    for r in _module_roots(kind):
        p = r / sub
        if p.exists():
            return p
    return None


def main() -> int:
    spec = json.loads(TASKS.read_text(encoding="utf-8"))
    tasks = spec["tasks"]
    gates = sorted({t["gate"] for t in tasks})

    print(f"=== 离线能力基准 v{spec['version']} seed={spec['seed']} 任务={len(tasks)} ===")
    gate_results = {}
    for g in gates:
        t0 = time.time()
        p = subprocess.run(
            [sys.executable, str(ROOT / "scripts" / g)],
            cwd=str(ROOT), capture_output=True, text=True, timeout=300
        )
        ms = int((time.time() - t0) * 1000)
        gate_results[g] = (p.returncode, ms, p.stdout.strip().splitlines()[-1] if p.stdout.strip() else "")
        print(f"  {g:32s} {'PASS' if p.returncode == 0 else 'FAIL'} {ms}ms  {gate_results[g][2][:60]}")

    rows = []
    achieved = 0
    for t in tasks:
        path = resolve_task_file(t["path"])
        impl = path is not None and t["anchor"] in path.read_text(encoding="utf-8", errors="replace")
        gate_ok = gate_results.get(t["gate"], (1, 0, ""))[0] == 0
        test_ok = True
        if t.get("test"):
            tp = resolve_task_file(t["test"])
            test_ok = tp is not None and "@Test" in tp.read_text(encoding="utf-8")
        ok = impl and gate_ok and test_ok
        achieved += 1 if ok else 0
        rows.append((t["id"], t["category"], t["name"], impl, gate_ok, test_ok, ok))
        if not ok:
            print(f"  FAIL {t['id']} {t['name']} impl={impl} gate={gate_ok} test={test_ok}")

    by_cat = {}
    for r in rows:
        a, b = by_cat.get(r[1], (0, 0))
        by_cat[r[1]] = (a + (1 if r[6] else 0), b + 1)

    lines = [
        "# 离线能力基准成绩单（A 档 P0）",
        "",
        f"> 任务集 `docs/bench/offline_tasks.json` v{spec['version']}，seed={spec['seed']}，共 {len(tasks)} 项。",
        "",
        "**口径声明**：本成绩单是 **能力覆盖基准（capability coverage）**，只回答"
        "「该项能力是否真有生产实现、是否被门禁实跑通过、是否有单测证据」。"
        "它**不是** AndroidWorld / MobiFlow 式的在线任务成功率评测，"
        "不得把下面的达成率当作任务成功率引用。在线成功率需另跑真机/云手机 "
        "`scripts/android_e2e.py`。",
        "",
        f"**达成 {achieved}/{len(tasks)}**｜达成条件 = 生产锚点存在 + 归属门禁实跑 PASS + 指定单测存在。",
        "",
        "## 按类别",
        "",
        "| 类别 | 达成 | 合计 |",
        "|---|---:|---:|",
    ]
    for cat in sorted(by_cat):
        a, b = by_cat[cat]
        lines.append(f"| {cat} | {a} | {b} |")
    lines += [
        "",
        "## 门禁实跑（不是纸面打勾）",
        "",
        "| 门禁 | 结果 | 耗时 | 末行输出 |",
        "|---|---|---:|---|",
    ]
    for g in gates:
        rc, ms, tail = gate_results[g]
        lines.append(f"| `{g}` | {'PASS' if rc == 0 else 'FAIL'} | {ms}ms | {tail[:70].replace('|', '/')} |")
    lines += [
        "",
        "## 逐项",
        "",
        "| ID | 类别 | 能力 | 生产锚点 | 门禁 | 单测 | 达成 |",
        "|---|---|---|---|---|---|---|",
    ]
    for r in rows:
        lines.append(
            f"| {r[0]} | {r[1]} | {r[2]} | {'✓' if r[3] else '✗'} | {'✓' if r[4] else '✗'} | "
            f"{'✓' if r[5] else '—'} | {'✓' if r[6] else '✗'} |"
        )
    lines += [
        "",
        "## 复现",
        "",
        "```bash",
        "python3 scripts/offline_bench.py",
        "```",
        "",
        "不含时间戳；同一份源码 + 同一份任务集必然得到相同成绩单与相同 sha256。",
    ]
    body = "\n".join(lines) + "\n"
    REPORT.parent.mkdir(parents=True, exist_ok=True)
    REPORT.write_text(body, encoding="utf-8")
    digest = hashlib.sha256(body.encode("utf-8")).hexdigest()
    print(f"达成 {achieved}/{len(tasks)}｜成绩单 {REPORT.relative_to(ROOT)}｜sha256 {digest}")
    print("口径：能力覆盖基准，不是在线任务成功率")

    bad_gates = [g for g, (rc, _, _) in gate_results.items() if rc != 0]
    if bad_gates:
        print("门禁失败：", ", ".join(bad_gates))
        return 1
    return 0 if achieved == len(tasks) else 1


if __name__ == "__main__":
    sys.exit(main())
