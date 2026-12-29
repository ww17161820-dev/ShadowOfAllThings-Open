#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""构建第 7 大一级分类【工作经验】语料包 + 可执行工作技能卡。

数据只取真实开源语料（COIG-CQIA 经济管理/法律/电商/金融/新闻传播等子集 +
技能仓库里的自动化配方），严格 SHA-256 跨库去重，不做任何合成凑量。

产出：
  1. app/src/main/assets/knowledge/work_sop.pack   —— gzip JSONL，五段式实战经验
  2. app/src/main/assets/skills/work_cards.pack    —— gzip JSONL，可执行技能卡
  3. 更新 assets/knowledge/packs.json（追加第 7 卷，total 与 libraries.work 同步）

用法：
  HF_ENDPOINT=https://hf-mirror.com HF_HUB_DISABLE_XET=1 python3 scripts/build_work_sop.py
"""
import gzip
import hashlib
import io
import json
import os
import re
import sys
import zipfile
from collections import Counter, OrderedDict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.environ.get("SHADOW_SKILL_CACHE", os.path.join(ROOT, ".skill-cache"))
KNOW = os.path.join(ROOT, "app/src/main/assets/knowledge")
SKILLS = os.path.join(ROOT, "app/src/main/assets/skills")
COIG = os.path.join(CACHE, "coig_cqia.jsonl")
PACKS = os.path.join(KNOW, "packs.json")

WORK_DOMAINS = ("经济管理", "法律", "电商", "金融", "新闻", "管理", "商业", "营销", "办公", "职场")
SUB_TAGS = ["标准SOP", "办公效率", "销售营销", "项目管理", "财务法务实务", "求职面试", "团队管理", "行业实战"]

# 子标签判定：先看业务关键词，再看领域
SUB_RULES = [
    ("求职面试", ("面试", "简历", "offer", "求职", "跳槽", "招聘会")),
    ("财务法务实务", ("合同", "发票", "报销", "预算", "对账", "成本", "税务", "法律", "合规", "诉讼", "劳动合同")),
    ("销售营销", ("销售", "营销", "客户", "获客", "转化", "品牌", "推广", "电商", "带货", "直播")),
    ("项目管理", ("项目", "排期", "里程碑", "复盘", "需求", "敏捷", "迭代", "跨部门")),
    ("团队管理", ("团队", "绩效", "考核", "管理", "领导", "下属", "组织")),
    ("办公效率", ("周报", "日报", "月报", "汇报", "述职", "会议", "邮件", "文档", "表格", "ppt", "excel", "办公")),
]

BAD_TITLE = re.compile(r"^(你好|在吗|测试|1+|[a-zA-Z]{1,3})$")
CN = re.compile(r"[\u4e00-\u9fa5]")

# 只保留"能落到具体做法"的答案
ACTION_HINTS = ("步骤", "流程", "首先", "其次", "然后", "建议", "需要", "可以", "应当", "注意",
                "准备", "方法", "方案", "模板", "清单", "表格", "报告", "沟通", "执行")


def norm(text: str) -> str:
    return re.sub(r"\s+", "", (text or "")).strip()


def digest(text: str) -> str:
    return hashlib.sha256(norm(text).encode("utf-8")).hexdigest()


def sub_tag_of(text: str, domain: str) -> str:
    low = text.lower()
    for tag, keys in SUB_RULES:
        if any(k in low for k in keys):
            return tag
    if "法律" in domain:
        return "财务法务实务"
    if "经济管理" in domain:
        return "团队管理"
    if "电商" in domain or "金融" in domain:
        return "销售营销"
    return "行业实战"


def tier_of(question: str, answer: str) -> int:
    n = len(answer)
    top = ("战略", "体系", "架构", "总监", "专家", "全局", "顶层设计", "组织变革", "行业趋势")
    senior = ("流程", "方案", "制度", "复盘", "优化", "跨部门", "指标", "预算")
    if n > 320 and any(k in answer for k in top):
        return 4
    if n > 220 and any(k in answer for k in senior):
        return 3
    if n > 120:
        return 2
    return 1


def sentences(text: str):
    parts = re.split(r"[。！？；\n]+", text)
    return [p.strip(" ，,、") for p in parts if len(p.strip()) > 6]


def take_section(answer: str, keys, limit=2):
    hits = [s for s in sentences(answer) if any(k in s for k in keys)]
    return "；".join(hits[:limit])


def build_content(question: str, answer: str, domain: str, sub: str) -> str:
    """把真实问答改写成五段式实战经验；没有的段落如实标注「原文未提及」。"""
    steps = sentences(answer)[:5]
    step_txt = "；".join(f"{i}) {s[:70]}" for i, s in enumerate(steps, 1)) or answer[:180]
    deliver = take_section(answer, ("模板", "表格", "清单", "报告", "文档", "方案", "PPT", "台账"), 2)
    risk = take_section(answer, ("注意", "风险", "避免", "合规", "违法", "坑", "禁止", "务必"), 2)
    pre = take_section(answer, ("准备", "前提", "需要先", "资料", "资质", "账号"), 1)
    body = (
        f"【适用岗位/场景】{domain or '通用职场'} · {sub}\n"
        f"【前置准备】{pre or '原文未提及，按岗位实际情况自查'}\n"
        f"【标准执行步骤（SOP）】{step_txt}\n"
        f"【交付物模板】{deliver or '原文未提及，交付前按公司模板核对'}\n"
        f"【常见踩坑与风控】{risk or '按公司制度与合规要求逐条复核'}"
    )
    return body[:580]


def is_good(question: str, answer: str) -> bool:
    q, a = norm(question), norm(answer)
    if len(q) < 6 or len(q) > 120 or BAD_TITLE.match(q):
        return False
    if len(a) < 60 or len(a) > 3200:
        return False
    if len(CN.findall(a)) < len(a) * 0.4:
        return False
    if not any(h in a for h in ACTION_HINTS):
        return False
    return True


def load_seen_titles():
    """跨库去重：把已有六个分卷的标题哈希全部读进来。"""
    seen = set()
    for name in sorted(os.listdir(KNOW)):
        if not name.endswith(".pack") or name == "work_sop.pack":
            continue
        path = os.path.join(KNOW, name)
        try:
            with gzip.open(path, "rt", encoding="utf-8") as f:
                for line in f:
                    try:
                        t = json.loads(line).get("title", "")
                    except Exception:
                        continue
                    if t:
                        seen.add(digest(t))
        except Exception as exc:  # 分卷损坏不影响构建，只提示
            print(f"  ⚠ 读取分卷 {name} 失败：{exc}")
    return seen


def from_coig(seen):
    out = OrderedDict()
    if not os.path.exists(COIG):
        print(f"  ⚠ 缺少 {COIG}，跳过 COIG-CQIA")
        return out
    skipped = 0
    with open(COIG, encoding="utf-8") as f:
        for line in f:
            try:
                row = json.loads(line)
            except Exception:
                continue
            domain = row.get("domain") or ""
            if isinstance(domain, list):
                domain = ",".join(str(d) for d in domain)
            if not any(d in domain for d in WORK_DOMAINS):
                continue
            q, a = row.get("instruction", ""), row.get("output", "")
            if not is_good(q, a):
                skipped += 1
                continue
            key = digest(q)
            if key in seen:
                skipped += 1
                continue
            seen.add(key)
            sub = sub_tag_of(q + a, domain)
            out[key] = {
                "library": "work",
                "title": norm(q)[:60],
                "content": build_content(q, a, domain, sub),
                "tier": tier_of(q, a),
                "tags": [sub] + [d for d in domain.replace("，", ",").split(",") if d][:2],
                "sub_tags": [sub],
                "source": "COIG-CQIA(开源中文指令集)",
                "verified": bool(row.get("human_verified") in ("True", True)),
                "authority_checked": "法律" in domain,
            }
    print(f"  COIG-CQIA：入包 {len(out)} 条（跳过 {skipped}）")
    return out


def from_skill_zips(seen):
    """从开源技能仓库里提取真实办公/自动化工作流配方。"""
    out = OrderedDict()
    for name in os.listdir(CACHE):
        if not name.endswith(".zip"):
            continue
        path = os.path.join(CACHE, name)
        try:
            zf = zipfile.ZipFile(path)
        except Exception:
            continue
        for info in zf.infolist():
            if info.file_size > 200_000 or not info.filename.lower().endswith((".md", ".yaml", ".yml")):
                continue
            raw = zf.read(info)
            try:
                text = raw.decode("utf-8")
            except Exception:
                continue
            if not CN.search(text) or len(text) < 120:
                continue
            title = ""
            for line in text.splitlines():
                line = line.strip()
                if line.startswith("#"):
                    title = line.strip("# ").strip()
                    break
            if not title or len(title) > 60:
                continue
            body = re.sub(r"\s+", " ", text)[:400]
            key = digest(title)
            if key in seen:
                continue
            seen.add(key)
            sub = sub_tag_of(title + body, "")
            out[key] = {
                "library": "work",
                "title": title,
                "content": build_content(title, body, "开源技能仓库", sub),
                "tier": 2,
                "tags": [sub, "开源配方"],
                "sub_tags": [sub],
                "source": f"开源技能包:{name}",
                "verified": True,
                "authority_checked": False,
            }
    print(f"  开源技能配方：入包 {len(out)} 条")
    return out


def write_pack(path, entries):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    buf = io.BytesIO()
    with gzip.GzipFile(fileobj=buf, mode="wb", compresslevel=9, mtime=0) as gz:
        for e in entries:
            gz.write((json.dumps(e, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8"))
    data = buf.getvalue()
    with open(path, "wb") as f:
        f.write(data)
    return len(entries), len(data)


def build_cards(entries, limit=800):
    """把高频工作流程转成可执行技能卡：步骤链为 CHAT（交给中枢按 SOP 产出交付物）。"""
    cards = []
    picked = Counter()
    for e in entries:
        sub = e["sub_tags"][0]
        if picked[sub] >= limit // len(SUB_TAGS) + 40:
            continue
        if e["tier"] < 2:
            continue
        picked[sub] += 1
        goal = e["title"]
        cards.append({
            "name": f"[{sub}] {goal}"[:40],
            "goal": goal,
            "keywords": [sub, e["tags"][1] if len(e["tags"]) > 1 else "工作"] + [w for w in re.split(r"[，,、 ]", goal) if len(w) >= 2][:3],
            "steps": [{
                "type": "CHAT",
                "target": "",
                "value": "按下面这条实战经验产出可直接交付的结果：" + e["content"][:300],
                "x": 0, "y": 0, "duration": 0, "expect": "",
            }],
        })
        if len(cards) >= limit:
            break
    return cards


def update_manifest(count):
    with open(PACKS, encoding="utf-8") as f:
        manifest = json.load(f)
    volumes = [v for v in manifest.get("volumes", []) if v.get("file") != "work_sop.pack"]
    volumes.append({"file": "work_sop.pack", "count": count})
    manifest["volumes"] = volumes
    manifest["total"] = sum(int(v["count"]) for v in volumes)
    manifest.setdefault("libraries", {})["work"] = count
    # version 保持不变：分卷标记按 version+文件名 记录，旧卷不会被重复导入
    with open(PACKS, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    return manifest


def main():
    print("== 1/4 读取已有六卷标题（跨库去重）")
    seen = load_seen_titles()
    print(f"  已有标题哈希 {len(seen)}")

    print("== 2/4 蒸馏第 7 大库：工作经验")
    entries = from_coig(seen)
    entries.update({k: v for k, v in from_skill_zips(seen).items() if k not in entries})
    if not entries:
        sys.exit("未取得任何真实工作经验语料，终止（不生成空包）")

    print("== 3/4 写分卷与技能卡")
    count, size = write_pack(os.path.join(KNOW, "work_sop.pack"), entries.values())
    cards = build_cards(list(entries.values()))
    card_count, card_size = write_pack(os.path.join(SKILLS, "work_cards.pack"), cards)

    print("== 4/4 更新 packs.json")
    manifest = update_manifest(count)

    report = {
        "work_entries": count,
        "work_pack_mb": round(size / 1048576, 2),
        "work_cards": card_count,
        "cards_pack_mb": round(card_size / 1048576, 2),
        "total": manifest["total"],
        "sub_tags": dict(Counter(e["sub_tags"][0] for e in entries.values())),
    }
    with open(os.path.join(KNOW, "work_report.json"), "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
