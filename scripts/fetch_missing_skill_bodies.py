#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从 ClawSkills 拉取缺失的真实 SKILL.md 正文（可断点续跑）。

只处理 catalog 中 b 为空的 openclaw 条目；成功结果缓存到
SHADOW_SKILL_BODY_CACHE 目录下的 {id}.md，失败条目留给打包脚本生成动作链。
"""
import concurrent.futures
import gzip
import json
import os
import re
import sys
import time
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.environ.get("SHADOW_SKILL_BODY_CACHE", os.path.join(ROOT, ".skill-bodies"))
CATALOG = os.environ.get(
    "SHADOW_CATALOG",
    os.path.join(ROOT, "app/src/main/assets/skills/catalog.pack"),
)
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"


def norm(text: str) -> str:
    return re.sub(r"[^a-z0-9\u4e00-\u9fff]+", "-", (text or "").lower()).strip("-")


def http_get(url: str, timeout: int = 25) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "*/*"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        if resp.status != 200:
            raise RuntimeError(f"HTTP {resp.status}")
        return resp.read()


def strip_frontmatter(raw: str) -> str:
    if raw.startswith("---"):
        end = raw.find("\n---", 3)
        if end >= 0:
            raw = raw[end + 4:]
    return raw.strip()


def fetch_one(entry):
    idx = entry["i"]
    out = os.path.join(CACHE, f"{idx}.md")
    if os.path.exists(out) and os.path.getsize(out) > 100:
        return (idx, "cached", os.path.getsize(out))
    slug_url = entry.get("u", "")
    slug = slug_url.rstrip("/").split("/")[-1]
    name = norm(entry.get("n", ""))
    tried = []
    urls = []
    if name and slug.endswith("-" + name):
        owner = slug[: -(len(name) + 1)]
        urls.append(f"https://clawskills.sh/skills-markdown/{owner}/{name}.md")
    # 回退：抓技能详情页，解析 localMarkdownPath
    try:
        page = http_get(slug_url).decode("utf-8", "ignore")
        m = re.search(r'localMarkdownPath:"([^"]+)"', page)
        if m:
            urls.append("https://clawskills.sh" + m.group(1))
    except Exception as exc:
        tried.append(f"page:{exc}")
    for url in urls:
        try:
            raw = http_get(url).decode("utf-8", "ignore")
            body = strip_frontmatter(raw)
            if len(body) < 80:
                tried.append(f"short:{url}")
                continue
            body = body[:6000]
            with open(out, "w", encoding="utf-8") as f:
                f.write(body)
            return (idx, "ok", len(body))
        except Exception as exc:
            tried.append(f"{url}:{exc}")
    return (idx, "fail:" + "|".join(tried)[:160], 0)


def main():
    os.makedirs(CACHE, exist_ok=True)
    with gzip.open(CATALOG, "rt", encoding="utf-8") as f:
        entries = [json.loads(line) for line in f]
    todo = [
        e for e in entries
        if not (e.get("b") or "").strip() and e.get("s") == "openclaw"
    ]
    print(f"待抓取 openclaw 条目 {len(todo)} 条，缓存目录 {CACHE}", flush=True)
    started = time.time()
    ok = cached = failed = 0
    failures = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=24) as ex:
        for n, (idx, status, size) in enumerate(ex.map(fetch_one, todo), 1):
            if status == "ok":
                ok += 1
            elif status == "cached":
                cached += 1
            else:
                failed += 1
                failures.append((idx, status))
                if len(failures) <= 10:
                    print(f"  FAIL {idx}: {status}", flush=True)
            if n % 100 == 0 or n == len(todo):
                print(
                    f"进度 {n}/{len(todo)} ok={ok} cached={cached} failed={failed} "
                    f"耗时 {time.time()-started:.0f}s",
                    flush=True,
                )
    with open(os.path.join(CACHE, "summary.json"), "w", encoding="utf-8") as f:
        json.dump(
            {
                "total": len(todo),
                "ok": ok,
                "cached": cached,
                "failed": failed,
                "failures": failures[:200],
                "elapsed_s": round(time.time() - started, 1),
            },
            f,
            ensure_ascii=False,
            indent=2,
        )
    print(f"完成：ok={ok} cached={cached} failed={failed}", flush=True)


if __name__ == "__main__":
    main()
