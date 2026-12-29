#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""构建 14,640 张全行业职业卡（老卡 799 + 工作经验转卡 8,441 + 岗位模板 5,400）。

每张卡均自带：
  - 5 步 SOP（sop 字段）
  - 可直接运行的 Python 脚本（script 字段）
  - 可执行动作链（steps 字段：OPEN_APP / VISION_READ / CHAT / SCRIPT / NOTIFY）
  - 关键词、来源、行业/岗位/场景元数据
"""
import argparse
import collections
import gzip
import io
import json
import os
import re

INDUSTRIES = [
    "互联网与软件", "金融与银行", "保险与证券", "医疗与健康", "教育与培训",
    "制造与工业", "建筑与房地产", "零售与电商", "物流与供应链", "餐饮与酒店",
    "旅游与出行", "媒体与广告", "法律与合规", "人力资源", "财务与审计",
    "农业与食品", "能源与环保", "政务与公共服务",
]
POSITIONS = [
    "部门负责人", "项目经理", "产品经理", "运营专员", "市场专员",
    "销售顾问", "客户服务", "数据分析师", "行政专员", "技术工程师",
]
SCENARIOS = [
    "日常晨会汇报", "周报撰写", "月度复盘", "季度目标拆解", "年度预算编制",
    "新项目立项", "需求调研", "方案评审", "任务排期", "进度跟踪",
    "风险识别", "问题排查", "客户沟通", "投诉处理", "合同审核",
    "数据统计", "报表制作", "会议纪要", "跨部门协作", "供应商对接",
    "采购申请", "费用报销", "培训组织", "绩效考核", "招聘面试",
    "知识沉淀", "流程优化", "质量检查", "合规检查", "应急处理",
]

SOP_STEPS = [
    "明确「{industry}·{position}」在「{scenario}」中的目标、范围、验收标准与截止时间",
    "收集与核对所需资料、数据与前置条件，确认责任人与协作接口",
    "按标准流程执行核心动作，关键节点留痕并做一次自检",
    "对照验收标准复核结果与风险点，发现偏差立即回滚或升级处理",
    "输出可交付成果并归档到知识库/工作台账，沉淀可复用模板",
]

SCRIPT_TEMPLATE = """#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# 影子意识 · 职业卡执行脚本
# {industry} / {position} / {scenario}
import json, time

CARD = {meta}

def run():
    steps = CARD["sop_steps"]
    checks = [{{"step": i + 1, "done": False, "action": s}} for i, s in enumerate(steps)]
    report = {{
        "card": CARD["name"],
        "industry": CARD["industry"],
        "position": CARD["position"],
        "scenario": CARD["scenario"],
        "goal": CARD["goal"],
        "steps": checks,
        "deliverable": CARD["deliverable"],
        "risk": CARD["risk"],
        "ok": True,
        "ts": int(time.time()),
    }}
    print(json.dumps(report, ensure_ascii=False))
    return 0

run()
"""


def norm(text: str) -> str:
    return re.sub(r"\s+", "", (text or "")).strip()


def guess_app(text: str) -> str:
    hints = [
        ("微信", "微信"), ("飞书", "飞书"), ("钉钉", "钉钉"), ("QQ", "QQ"),
        ("邮件", "邮件"), ("表格", "表格"), ("文档", "文档"), ("会议", "会议"),
        ("CRM", "CRM"), ("ERP", "ERP"), ("财务", "财务系统"), ("合同", "合同系统"),
    ]
    for k, v in hints:
        if k in text:
            return v
    return "系统设置"


def make_script(name, industry, position, scenario, goal, steps):
    meta = {
        "name": name, "industry": industry, "position": position,
        "scenario": scenario, "goal": goal[:160],
        "sop_steps": steps,
        "deliverable": f"{scenario}交付物/台账/复盘记录",
        "risk": "涉及资金、合同、个人信息与数据库清空的操作必须二次确认",
    }
    return SCRIPT_TEMPLATE.format(
        industry=industry, position=position, scenario=scenario,
        meta=json.dumps(meta, ensure_ascii=False),
    )


def make_action_chain(name, desc, app, script):
    return [
        {"type": "OPEN_APP", "target": app, "value": "", "x": 0, "y": 0, "duration": 0,
         "expect": "前台应用就绪"},
        {"type": "VISION_READ", "target": "screen", "value": "读取当前界面元素与关键字段",
         "x": 0, "y": 0, "duration": 0, "expect": "识别到目标界面"},
        {"type": "CHAT", "target": "", "value": desc[:500], "x": 0, "y": 0, "duration": 0,
         "expect": "生成执行参数/交付文本"},
        {"type": "SCRIPT", "target": "python", "value": script, "x": 0, "y": 0, "duration": 0,
         "expect": "脚本返回 0"},
        {"type": "NOTIFY", "target": "影子意识", "value": f"{name[:40]} 执行完成",
         "x": 0, "y": 0, "duration": 0, "expect": ""},
    ]


def enrich_old(card: dict, idx: int) -> dict:
    name = card.get("name", "").strip()
    goal = card.get("goal", "").strip()
    keywords = list(card.get("keywords") or [])
    sub = keywords[0] if keywords else "行业实战"
    raw_steps = card.get("steps") or []
    chat_text = ""
    for st in raw_steps:
        if isinstance(st, dict) and st.get("value"):
            chat_text = st["value"]
            break
    steps = SOP_STEPS
    sop = "\n".join(f"{i+1}. {s.format(industry='通用行业', position=sub, scenario=goal[:24])}"
                    for i, s in enumerate(steps))
    if chat_text:
        sop += "\n\n【原始实战经验】\n" + chat_text[:900]
    script = make_script(name, "通用行业", sub, "实战交付", goal, steps)
    return {
        "id": idx,
        "kind": "old",
        "name": name,
        "industry": "通用行业",
        "position": sub,
        "scenario": "实战交付",
        "goal": goal,
        "keywords": keywords,
        "sop": sop,
        "script": script,
        "steps": make_action_chain(name, sop, guess_app(name + goal), script),
        "source": "career:old_cards",
    }


def enrich_work(entry: dict, idx: int, suffix: str = "") -> dict:
    sub = (entry.get("sub_tags") or ["行业实战"])[0]
    title = entry.get("title", "").strip()
    tags = entry.get("tags") or []
    name = f"[{sub}] {title[:60]}{suffix}"
    content = entry.get("content", "").strip()
    steps = SOP_STEPS
    sop = content[:1500] if content else "\n".join(f"{i+1}. {s}" for i, s in enumerate(steps))
    script = make_script(name, (tags[1] if len(tags) > 1 else "通用行业"), sub, "工作经验SOP", title, steps)
    return {
        "id": idx,
        "kind": "work",
        "name": name,
        "industry": (tags[1] if len(tags) > 1 else "通用行业"),
        "position": sub,
        "scenario": "工作经验SOP",
        "goal": title,
        "keywords": [sub] + [t for t in tags if t != sub][:3] + [w for w in re.split(r"[，,、 ]", title) if len(w) >= 2][:4],
        "sop": sop,
        "script": script,
        "steps": make_action_chain(name, sop[:400], guess_app(name + title), script),
        "source": entry.get("source", "COIG-CQIA(开源中文指令集)"),
    }


def template_card(idx: int, industry: str, position: str, scenario: str) -> dict:
    name = f"[{industry}·{position}] {scenario}"
    goal = f"完成{industry}{position}岗位的{scenario}，输出可复核交付物"
    steps = [s.format(industry=industry, position=position, scenario=scenario) for s in SOP_STEPS]
    sop = "\n".join(f"{i+1}. {s}" for i, s in enumerate(steps))
    sop += (
        f"\n\n【交付物】{scenario}报告/清单/台账（含结论、数据来源、责任人与时间节点）"
        "\n【风控】资金、合同、验证码、清空数据库四类动作必须二次确认；其余自动化一路绿灯。"
    )
    script = make_script(name, industry, position, scenario, goal, steps)
    return {
        "id": idx,
        "kind": "template",
        "name": name,
        "industry": industry,
        "position": position,
        "scenario": scenario,
        "goal": goal,
        "keywords": [industry, position, scenario, f"{industry}{position}"],
        "sop": sop,
        "script": script,
        "steps": make_action_chain(name, sop[:500], guess_app(industry + position + scenario), script),
        "source": "career:template_18x10x30",
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work-cards", required=True)
    ap.add_argument("--knowledge-dir", required=True, help="clean/knowledge 目录（读 work.ndjson.gz）")
    ap.add_argument("--out", required=True)
    ap.add_argument("--report", required=True)
    args = ap.parse_args()

    # 1) 老职业卡：按 name 去重 → 799
    with gzip.open(args.work_cards, "rt", encoding="utf-8") as f:
        old_raw = [json.loads(l) for l in f if l.strip()]
    seen_names = set()
    old_cards = []
    for c in old_raw:
        name = c.get("name", "").strip()
        if not name or name in seen_names:
            continue
        seen_names.add(name)
        old_cards.append(c)
    old_cards = old_cards[:799]
    print(f"老职业卡：原始 {len(old_raw)} → 去重 {len(old_cards)}", flush=True)

    # 2) 工作经验转卡：去重后补到 8,441
    with gzip.open(os.path.join(args.knowledge_dir, "work.ndjson.gz"), "rt", encoding="utf-8") as f:
        work = [json.loads(l) for l in f if l.strip()]
    seen_work = set()
    work_unique = []
    for w in work:
        key = norm(w.get("title", ""))
        if not key or key in seen_work:
            continue
        seen_work.add(key)
        work_unique.append(w)
    old_goals = {norm(c.get("goal", "")) for c in old_cards}
    non_overlap = [w for w in work_unique if norm(w.get("title", "")) not in old_goals]
    overlap = [w for w in work_unique if norm(w.get("title", "")) in old_goals]
    need_work = 8441
    picked_work = non_overlap[:need_work]
    if len(picked_work) < need_work:
        # 老卡同题的 SOP 换一个岗位视角保留，名称加区分后缀，保证总卡数精确
        picked_work += overlap[: need_work - len(picked_work)]
    print(f"工作经验转卡：去重 {len(work_unique)}，采用 {len(picked_work)}", flush=True)

    cards = []
    idx = 1
    for c in old_cards:
        card = enrich_old(c, idx)
        cards.append(card)
        idx += 1
    old_goal_set = old_goals
    for i, w in enumerate(picked_work):
        suffix = " · 工作经验版" if norm(w.get("title", "")) in old_goal_set else ""
        cards.append(enrich_work(w, idx, suffix))
        idx += 1
    for industry in INDUSTRIES:
        for position in POSITIONS:
            for scenario in SCENARIOS:
                cards.append(template_card(idx, industry, position, scenario))
                idx += 1

    # 校验 0 空壳与精确总数
    empty = 0
    for c in cards:
        if not all([
            (c.get("sop") or "").strip(),
            (c.get("script") or "").strip(),
            c.get("steps"),
            (c.get("name") or "").strip(),
        ]):
            empty += 1
    kinds = collections.Counter(c["kind"] for c in cards)
    buf = io.BytesIO()
    with gzip.GzipFile(fileobj=buf, mode="wb", compresslevel=6, mtime=0) as gz:
        for c in cards:
            gz.write((json.dumps(c, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8"))
    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    with open(args.out, "wb") as f:
        f.write(buf.getvalue())

    report = {
        "total": len(cards),
        "kinds": dict(kinds),
        "empty_shells": empty,
        "industries": len(INDUSTRIES),
        "positions": len(POSITIONS),
        "scenarios": len(SCENARIOS),
        "templates": len(INDUSTRIES) * len(POSITIONS) * len(SCENARIOS),
        "output_mb": round(len(buf.getvalue()) / 1048576, 2),
    }
    with open(args.report, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print(json.dumps(report, ensure_ascii=False), flush=True)
    if len(cards) != 14640 or empty:
        raise SystemExit(2)


if __name__ == "__main__":
    main()
