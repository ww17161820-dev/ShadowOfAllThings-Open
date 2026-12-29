#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 assets/industry/industry_cards.pack（97 张 GB/T 4754—2017 大类纯金行业卡）。

每张卡逐大类手写：6 步实战 SOP + 真实可运行 Python 脚本 + 交付物指标。
构建时逐张在本地 Python 里预跑一遍（语法/断言/回执），再 gzip JSONL 落盘；
真机/云端由 Chaquopy 沙箱再逐张实跑 97/97（IndustryCardAudit）。
"""
import gzip
import io
import json
import pathlib
import sys
import contextlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))

import industry_specs_part1 as p1  # noqa: E402
import industry_specs_part2 as p2  # noqa: E402
import industry_specs_part3 as p3  # noqa: E402

OUT = ROOT / "app/src/main/assets/industry/industry_cards.pack"
COVERAGE = ROOT / "app/src/main/assets/industry/industry_coverage.json"


def main():
    specs = p1.SPECS + p2.SPECS + p3.SPECS
    assert len(specs) == 97, len(specs)
    codes = [s["code"] for s in specs]
    assert codes == [f"{i:02d}" for i in range(1, 98)], codes

    coverage = json.loads(COVERAGE.read_text(encoding="utf-8"))
    divisions = {d["code"]: d for d in coverage["gbt_divisions"]}
    assert len(divisions) == 97

    titles, sops, scripts = set(), set(), set()
    cards = []
    for spec in specs:
        code = spec["code"]
        div = divisions[code]
        assert len(spec["sop"]) >= 5, code
        assert len(spec["metrics"]) >= 2, code
        assert spec["script"].strip(), code
        assert spec["title"] not in titles, "标题重复：" + code
        titles.add(spec["title"])
        sop_key = "|".join(spec["sop"])
        assert sop_key not in sops, "SOP 模板复写：" + code
        sops.add(sop_key)
        assert spec["script"] not in scripts, "脚本模板复写：" + code
        scripts.add(spec["script"])
        assert code in spec["script"], "脚本缺少行业代码：" + code

        # 本地预跑：必须无异常且打印回执
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            exec(compile(spec["script"], "<card-" + code + ">", "exec"), {"__name__": "__card__"})
        out = buf.getvalue()
        assert "行业卡执行回执 " + code in out, "脚本未输出回执：" + code

        cards.append({
            "code": code,
            "section": div["section"],
            "name": div["name"],
            "title": spec["title"],
            "goal": spec["goal"],
            "sop": spec["sop"],
            "script": spec["script"],
            "metrics": spec["metrics"],
            "deliverables": spec["deliverables"],
            "keywords": div["keywords"],
            "discipline": div["discipline"],
            "career_industry": div["career_industry"],
            "standard": "GB/T 4754-2017",
        })

    raw = "\n".join(json.dumps(c, ensure_ascii=False) for c in cards) + "\n"
    with open(OUT, "wb") as f:
        with gzip.GzipFile(fileobj=f, mode="wb", mtime=0) as gz:
            gz.write(raw.encode("utf-8"))
    print("OK 行业卡已生成：", OUT, "|", len(cards), "张 |", OUT.stat().st_size, "bytes")


if __name__ == "__main__":
    main()
