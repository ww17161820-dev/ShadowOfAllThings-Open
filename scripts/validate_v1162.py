#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""v1.16.2-ultra 数据库校验门禁：数据配额、零空壳、FTS5 与二元组倒排全部核验。"""
import gzip
import json
import os
import sqlite3
import sys
import zlib

CLEAN = os.environ.get("SHADOW_CLEAN_DIR", "/workspace/work/v1162/clean")
MIRROR = os.environ.get("SHADOW_MIRROR", "/workspace/work/v1162/libshadow_system_ro.so")

TARGET = {
    "encyclopedia": 465381, "reality": 98208, "work": 8990,
    "programming": 8758, "game": 4965, "troubleshooting": 1492, "security": 644,
}


def main():
    errors = []

    def check(name, cond, detail=""):
        print(("PASS  " if cond else "FAIL  ") + name + (f"  {detail}" if detail else ""))
        if not cond:
            errors.append(name)

    # 1) 七库配额
    report = json.load(open(os.path.join(CLEAN, "report.json"), encoding="utf-8"))
    check("七库总条数=588438", report["final_total"] == 588438, str(report["final_total"]))
    check("七库配额精确", report["final_libraries"] == TARGET, json.dumps(report["final_libraries"], ensure_ascii=False))
    check("配额校验标记", bool(report.get("quota_ok")))
    check("chatbook=420000", report["chatbook"] == 420000, str(report["chatbook"]))
    check("技能目录=9581", report["skills_catalog"] == 9581, str(report["skills_catalog"]))
    check("老职业卡=800", report["work_cards"] == 800, str(report["work_cards"]))

    # 2) 技能 0 空壳
    sk = json.load(open(os.path.join(CLEAN, "skills_report.json"), encoding="utf-8"))
    check("技能总数=9581", sk["total"] == 9581, str(sk["total"]))
    check("技能 0 空壳", sk["empty_shells"] == 0, str(sk["empty_shells"]))
    check("技能三类来源合计", sk["original_count"] + sk["fetched_count"] + sk["generated_count"] == 9581,
          f"{sk['original_count']}+{sk['fetched_count']}+{sk['generated_count']}")

    # 3) 职业卡 0 空壳
    cr = json.load(open(os.path.join(CLEAN, "career_report.json"), encoding="utf-8"))
    check("职业卡总数=14640", cr["total"] == 14640, str(cr["total"]))
    check("职业卡 0 空壳", cr["empty_shells"] == 0, str(cr["empty_shells"]))
    check("职业卡分类 799/8441/5400",
          cr["kinds"] == {"old": 799, "work": 8441, "template": 5400}, json.dumps(cr["kinds"]))
    check("模板 18x10x30=5400", cr["templates"] == 5400, str(cr["templates"]))

    # 4) 镜像 DB
    check("镜像文件存在", os.path.isfile(MIRROR), f"{os.path.getsize(MIRROR)/1048576:.1f} MB")
    con = sqlite3.connect(f"file:{MIRROR}?mode=ro", uri=True)
    check("integrity_check=ok", con.execute("PRAGMA integrity_check").fetchone()[0] == "ok")
    counts = {
        "knowledge": con.execute("SELECT COUNT(*) FROM knowledge").fetchone()[0],
        "chatbook": con.execute("SELECT COUNT(*) FROM chatbook").fetchone()[0],
        "skills": con.execute("SELECT COUNT(*) FROM skills").fetchone()[0],
        "career": con.execute("SELECT COUNT(*) FROM career_cards").fetchone()[0],
        "bigram": con.execute("SELECT COUNT(*) FROM bigram").fetchone()[0],
    }
    check("镜像 knowledge=588438", counts["knowledge"] == 588438, str(counts["knowledge"]))
    check("镜像 chatbook=420000", counts["chatbook"] == 420000, str(counts["chatbook"]))
    check("镜像 skills=9581", counts["skills"] == 9581, str(counts["skills"]))
    check("镜像 career=14640", counts["career"] == 14640, str(counts["career"]))
    check("镜像 bigram 非空", counts["bigram"] > 1000000, str(counts["bigram"]))
    for lib, want in TARGET.items():
        got = con.execute("SELECT COUNT(*) FROM knowledge WHERE library=?", (lib,)).fetchone()[0]
        check(f"镜像库 {lib}={want}", got == want, str(got))
    check("镜像技能 0 空壳", sum(1 for (b,) in con.execute("SELECT body FROM skills") if not zlib.decompress(b).strip()) == 0)
    check("镜像职业卡 SOP/脚本/动作链非空",
          con.execute("SELECT COUNT(*) FROM career_cards WHERE length(sop)=0 OR length(script)=0 OR length(steps)=0").fetchone()[0] == 0)

    # 5) 检索门禁
    fts = con.execute(
        "SELECT k.title FROM knowledge_fts JOIN knowledge k ON k.id=knowledge_fts.rowid "
        "WHERE knowledge_fts MATCH ? LIMIT 3", ('"高血压"',)
    ).fetchall()
    check("FTS5 trigram 知识检索命中", len(fts) > 0, str([r[0][:16] for r in fts]))
    chat = con.execute(
        "SELECT c.question FROM chatbook_fts JOIN chatbook c ON c.id=chatbook_fts.rowid "
        "WHERE chatbook_fts MATCH ? LIMIT 3", ('"感冒时"',)
    ).fetchall()
    check("FTS5 trigram 对话检索命中", len(chat) > 0, str([r[0][:16] for r in chat]))
    skill = con.execute(
        "SELECT s.name FROM skills_fts JOIN skills s ON s.id=skills_fts.rowid "
        "WHERE skills_fts MATCH ? LIMIT 3", ('"a2a"',)
    ).fetchall()
    check("FTS5 trigram 技能检索命中", len(skill) > 0, str([r[0][:16] for r in skill]))
    career = con.execute(
        "SELECT k.name FROM career_fts JOIN career_cards k ON k.id=career_fts.rowid "
        "WHERE career_fts MATCH ? LIMIT 3", ('"月度复盘"',)
    ).fetchall()
    check("FTS5 trigram 职业卡检索命中", len(career) > 0, str([r[0][:16] for r in career]))
    bg = con.execute("SELECT COUNT(*) FROM bigram WHERE kind=1 AND term='高血'").fetchone()[0]
    check("二元组倒排 2 字词命中", bg > 0, str(bg))
    con.close()

    # 6) 旧 .pack 排除检查（构建产物由构建日志另行核验）
    print(f"\n门禁结果：{'全部通过' if not errors else '失败 ' + ','.join(errors)}")
    if errors:
        sys.exit(2)


if __name__ == "__main__":
    main()
