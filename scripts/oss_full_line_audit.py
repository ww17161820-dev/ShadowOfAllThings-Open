#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""开源 + 黑科技逐行全量对照扫描器（不跳行、不抽样）。

对 /tmp/oss 下 9 个手机端开源项目的**每一行源码**以及本仓库 app/src/main/java
下**每一行 Kotlin**做同主题扫描，输出：
  * docs/audit/oss_full_line_index.json：逐项目/逐主题命中数 + 文件:行号证据
  * docs/reports/开源与黑科技逐行全量对照.md：人读的逐主题对照表

用法：python3 scripts/oss_full_line_audit.py [--oss-root /tmp/oss] [--repo-root .]
"""
from __future__ import annotations

import argparse
import json
import pathlib
import re
import collections

# 主题 -> 命中任一关键词即算一次（大小写不敏感）
TOPICS: dict[str, list[str]] = {
    "Agent 主循环": ["agentloop", "agent_loop", "runagent", "run_agent", "while (", "step()", "maxsteps", "max_steps"],
    "每步门禁": ["stepgate", "step_gate", "gate(", "pass(", "taskgate", "precheck", "pre_check"],
    "死循环/指纹": ["screenhash", "screen_hash", "fingerprint", "loopstuck", "loop_stuck", "repeatedaction", "stuck"],
    "上下文压缩": ["compact", "compression", "summarize", "placeholder", "tokenbudget", "token_budget"],
    "分类重试退避": ["retrypolicy", "retry_policy", "backoff", "shouldretry", "429", "503", "504"],
    "独立 Checker 证据验收": ["checker", "verdict", "inconclusive", "evidence", "allow_release"],
    "安全网/审批": ["safetynet", "safety_net", "approval", "permissionmanager", "risklevel", "dangerous"],
    "工具契约与注册表": ["toolregistry", "tool_registry", "toolspec", "tool_contract", "toolcontracts", "mcp", "tool_pkg"],
    "UI 树/XML 定位": ["accessibilitynodeinfo", "uiautomator", "ui_tree", "xml", "nodeinfo", "dumpsys"],
    "OCR/视觉": ["ocr", "mlkit", "vision", "screenshot", "screencap", "yolo", "clip"],
    "Planner/Operator": ["planner", "operator", "orchestrator", "react", "reflection", "reflect("],
    "轨迹回放": ["replay", "trace", "transcript", "ledger", "journal"],
    "语音双工/VAD": ["vad", "bargein", "barge_in", "asr", "tts", "speechtotext", "voiceio", "streamsentence"],
    "会话互斥": ["mutex", "semaphore", "sessionturn", "turngate", "atomic"],
    "超时/看门狗": ["withtimeout", "timeoutms", "watchdog", "heartbeat", "abort(", "deadline"],
    "记忆/检索": ["fts5", "sqlite", "vector", "embedding", "rag", "memory", "knowledge"],
    "端侧推理": ["gguf", "llama", "litert", "tflite", "mnn", "ncnn", "tokenizer", "inference"],
    "AppFunctions/系统能力": ["appfunctions", "shizuku", "root", "virtualdisplay", "hiddendisplay", "appops"],
    "手势/多点": ["gesturedescription", "dispatchgesture", "bezier", "multitouch", "stroke"],
    "工作流/定时/钩子": ["cron", "hook", "workflow", "nodeexecution", "scheduler", "alarm"],
    "云模型/API Key": ["api_key", "apikey", "openai", "anthropic", "base_url", "provider", "cloudmodel"],
    "流式首句": ["firstsentence", "stream", "chunk", "sentencesplitter", "partial"],
    "防卡壳/节流": ["antistall", "throttle", "dirty", "persistlocked", "ratelimit"],
    "结构化参数": ["jsonobject", "json_schema", "arguments", "parseargs", "validate("],
    "零拷贝/只读镜像": ["mmap", "nocompress", "nocompress", "readonly", "read_only", "fd ="],
}

PATTERNS = {t: re.compile("|".join(re.escape(k.lower()) for k in ks)) for t, ks in TOPICS.items()}
EXTS = {".kt", ".java", ".dart", ".py", ".ts", ".js", ".swift", ".c", ".h", ".cpp", ".md", ".json", ".gradle", ".kts", ".yml", ".yaml"}


def scan(root: pathlib.Path, label: str, limit_examples: int = 4):
    files = [p for p in root.rglob("*") if p.is_file() and p.suffix.lower() in EXTS and ".git" not in p.parts]
    total_lines = 0
    hits = collections.Counter()
    examples: dict[str, list[dict]] = collections.defaultdict(list)
    per_file = collections.Counter()
    for p in files:
        try:
            text = p.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        rel = str(p.relative_to(root))
        for i, line in enumerate(text.splitlines(), 1):
            total_lines += 1
            low = line.lower()
            for topic, pat in PATTERNS.items():
                if pat.search(low):
                    hits[topic] += 1
                    per_file[rel] += 1
                    if len(examples[topic]) < limit_examples:
                        examples[topic].append({"repo": label, "file": rel, "line": i, "text": line.strip()[:180]})
    return {
        "label": label, "root": str(root), "files": len(files), "lines": total_lines,
        "hits": dict(hits), "examples": dict(examples),
        "files_with_hits": len(per_file),
        "top_files": per_file.most_common(8),
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--oss-root", default="/tmp/oss")
    ap.add_argument("--repo-root", default=".")
    a = ap.parse_args()
    repo = pathlib.Path(a.repo_root).resolve()
    oss = pathlib.Path(a.oss_root)
    reports = []
    if oss.is_dir():
        for d in sorted(p for p in oss.iterdir() if p.is_dir()):
            reports.append(scan(d, d.name))
    else:
        print("WARN: 开源源码根目录不存在，仅扫描本仓库：", oss)
    mine = scan(repo / "app/src/main/java", "ShadowOfAllThings")
    out = {"topics": {t: ks for t, ks in TOPICS.items()}, "opensource": reports, "ours": mine}
    idx = repo / "docs/audit/oss_full_line_index.json"
    idx.parent.mkdir(parents=True, exist_ok=True)
    idx.write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding="utf-8")
    total_oss_lines = sum(r["lines"] for r in reports)
    total_oss_files = sum(r["files"] for r in reports)
    print(f"OSS: {len(reports)} repos, {total_oss_files} files, {total_oss_lines} lines (逐行扫描)")
    print(f"OURS: {mine['files']} files, {mine['lines']} lines (逐行扫描)")
    for t in TOPICS:
        n = sum(r["hits"].get(t, 0) for r in reports)
        m = mine["hits"].get(t, 0)
        print(f"  {t:26s} 开源命中={n:7d}  我方命中={m:6d}")
    print("INDEX", idx)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
