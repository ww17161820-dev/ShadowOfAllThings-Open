#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""对 ClawSkills 直链失败的技能，改从 ClawHub 详情页提取真实 SKILL.md 正文。"""
import concurrent.futures
import gzip
import json
import os
import re
import time
import urllib.request
from html.parser import HTMLParser

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.environ.get("SHADOW_SKILL_BODY_CACHE", os.path.join(ROOT, ".skill-bodies"))
CATALOG = os.environ.get("SHADOW_CATALOG", os.path.join(ROOT, "app/src/main/assets/skills/catalog.pack"))
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"


def norm(text: str) -> str:
    return re.sub(r"[^a-z0-9\u4e00-\u9fff]+", "-", (text or "").lower()).strip("-")


def http_get(url: str, timeout: int = 25) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "*/*"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        if resp.status != 200:
            raise RuntimeError(f"HTTP {resp.status}")
        return resp.read()


def extract_markdown(page: str) -> str:
    """提取 skill-tabpanel-readme 中 markdown 区块并转成纯文本 Markdown。"""
    start = page.find('id="skill-tabpanel-readme"')
    if start < 0:
        return ""
    m = re.search(r'<div class="markdown">', page[start:])
    if not m:
        return ""
    base = start + m.end()
    depth = 1
    i = base
    end = -1
    while i < len(page) and depth > 0:
        nxt_open = page.find("<div", i)
        nxt_close = page.find("</div>", i)
        if nxt_close < 0:
            break
        if 0 <= nxt_open < nxt_close:
            depth += 1
            i = nxt_open + 4
        else:
            depth -= 1
            if depth == 0:
                end = nxt_close
                break
            i = nxt_close + 6
    if end < 0:
        end = i
    segment = page[base:end]
    if len(segment) < 80:
        return ""

    class Conv(HTMLParser):
        def __init__(self):
            super().__init__()
            self.out = []
            self.skip = False
            self.in_pre = False
            self.in_code = False

        def handle_starttag(self, tag, attrs):
            if tag in ("script", "style"):
                self.skip = True
            if tag in ("h1", "h2", "h3", "h4"):
                self.out.append("\n" + "#" * int(tag[1]) + " ")
            elif tag == "li":
                self.out.append("\n- ")
            elif tag in ("p", "br", "tr", "figure"):
                self.out.append("\n")
            elif tag == "pre":
                self.in_pre = True
                self.out.append("\n```\n")
            elif tag == "code" and not self.in_pre:
                self.out.append("`")

        def handle_endtag(self, tag):
            if tag in ("script", "style"):
                self.skip = False
            if tag in ("h1", "h2", "h3", "h4", "p", "li"):
                self.out.append("\n")
            elif tag == "pre":
                self.in_pre = False
                self.out.append("\n```\n")
            elif tag == "code" and not self.in_pre:
                self.out.append("`")

        def handle_data(self, data):
            if not self.skip:
                self.out.append(data)

    conv = Conv()
    conv.feed(segment)
    text = "".join(conv.out)
    text = re.sub(r"[ \t]+\n", "\n", text)
    text = re.sub(r"\n{3,}", "\n\n", text).strip()
    return text


def fetch_one(item, entry):
    idx = entry["i"]
    out = os.path.join(CACHE, f"{idx}.md")
    if os.path.exists(out) and os.path.getsize(out) > 100:
        return (idx, "cached", 0)
    url = entry.get("u", "")
    candidates = []
    m = re.match(r"https?://(?:www\.)?clawhub\.ai/([^/]+)/([^/?#]+)", url)
    if m:
        candidates.append(f"https://clawhub.ai/{m.group(1)}/{m.group(2)}")
    slug = url.rstrip("/").split("/")[-1]
    name = norm(entry.get("n", ""))
    if name and slug.endswith("-" + name):
        owner = slug[: -(len(name) + 1)]
        candidates.append(f"https://clawhub.ai/{owner}/{name}")
    # 也尝试 catalog 名字直接拼
    if name:
        candidates.append(f"https://clawhub.ai/{slug}/{name}")
    for cand in dict.fromkeys(candidates):
        try:
            page = http_get(cand).decode("utf-8", "ignore")
            body = extract_markdown(page)
            if len(body) < 80:
                continue
            with open(out, "w", encoding="utf-8") as f:
                f.write(body[:6000])
            return (idx, "ok", len(body))
        except Exception as exc:
            last = str(exc)[:80]
            continue
    return (idx, "fail", 0)


def main():
    os.makedirs(CACHE, exist_ok=True)
    summary_path = os.path.join(CACHE, "summary.json")
    summary = json.load(open(summary_path, encoding="utf-8")) if os.path.exists(summary_path) else {}
    with gzip.open(CATALOG, "rt", encoding="utf-8") as f:
        cat = {json.loads(l)["i"]: json.loads(l) for l in f}
    todo = []
    for idx, entry in cat.items():
        if (entry.get("b") or "").strip() or entry.get("s") != "openclaw":
            continue
        if os.path.exists(os.path.join(CACHE, f"{idx}.md")):
            continue
        todo.append(idx)
    print(f"ClawHub 重试 {len(todo)} 条", flush=True)
    ok = fail = 0
    started = time.time()
    with concurrent.futures.ThreadPoolExecutor(max_workers=12) as ex:
        for n, (idx, st, sz) in enumerate(ex.map(lambda i: fetch_one(i, cat[i]), todo), 1):
            if st == "ok":
                ok += 1
            elif st == "fail":
                fail += 1
            if n % 40 == 0 or n == len(todo):
                print(f"进度 {n}/{len(todo)} ok={ok} fail={fail} 耗时 {time.time()-started:.0f}s", flush=True)
    summary["clawhub_retry"] = {"total": len(todo), "ok": ok, "fail": fail}
    with open(summary_path, "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2)
    print(f"完成 ok={ok} fail={fail}", flush=True)


if __name__ == "__main__":
    main()
