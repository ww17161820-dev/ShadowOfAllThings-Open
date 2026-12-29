#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""在 industry_coverage.json 中补入联合国 ISIC Rev.5（2024）全量结构，并标注 Rev.4 已被取代。

权威口径：
  · ISIC Rev.5 现行有效（联合国统计委员会 2023 年通过结构、2024 年全文核准）：
    22 sections / 87 divisions / 258 groups / 463 classes
  · ISIC Rev.4（21 sections / 88 divisions）保留为历史交叉映射，标注 superseded_by = ISIC Rev.5
  · Rev.5 相较 Rev.4 的 division 级变化：原 45（机动车批发零售与修理）并入 46/47，division 总数 88 → 87
  · 22 个 section 的 division 区间逐条录自联合国统计司《Introduction to ISIC, Rev. 5》(2025-05)
    https://unstats.un.org/unsd/classifications/Workshops/Santiago2025/Session2.1_UNSD_Intro_to_ISIC_Rev5_rev1.pdf

本脚本只增不减：Rev.4 的 21/88 条一条不删，新增 Rev.5 的 22/87 条；97 个 GB/T 大类覆盖关系不变。
"""
import json
import pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
PATH = ROOT / "app/src/main/assets/industry/industry_coverage.json"

# 联合国 ISIC Rev.5 官方 22 个 section 与 division 区间
REV5_SECTIONS = [
    ("A", "Agriculture, forestry and fishing", ["01", "02", "03"]),
    ("B", "Mining and quarrying", ["05", "06", "07", "08", "09"]),
    ("C", "Manufacturing", [f"{i:02d}" for i in range(10, 34)]),
    ("D", "Electricity, gas, steam and air conditioning supply", ["35"]),
    ("E", "Water supply; sewerage, waste management and remediation activities", ["36", "37", "38", "39"]),
    ("F", "Construction", ["41", "42", "43"]),
    ("G", "Wholesale and retail trade", ["46", "47"]),
    ("H", "Transportation and storage", ["49", "50", "51", "52", "53"]),
    ("I", "Accommodation and food service activities", ["55", "56"]),
    ("J", "Publishing, broadcasting, and content production and distribution activities", ["58", "59", "60"]),
    ("K", "Telecommunications, computer programming, consultancy, computing infrastructure, and other information service activities",
     ["61", "62", "63"]),
    ("L", "Financial and insurance activities", ["64", "65", "66"]),
    ("M", "Real estate activities", ["68"]),
    ("N", "Professional, scientific and technical activities", [f"{i:02d}" for i in range(69, 76)]),
    ("O", "Administrative and support service activities", [f"{i:02d}" for i in range(77, 83)]),
    ("P", "Public administration and defence; compulsory social security", ["84"]),
    ("Q", "Education", ["85"]),
    ("R", "Human health and social work activities", ["86", "87", "88"]),
    ("S", "Arts, sports and recreation", ["90", "91", "92", "93"]),
    ("T", "Other service activities", ["94", "95", "96"]),
    ("U", "Activities of households as employers; undifferentiated goods- and services-producing activities of households for own use", ["97", "98"]),
    ("V", "Activities of extraterritorial organizations and bodies", ["99"]),
]

# Rev.5 相对 Rev.4 有实质变化的 division 标题（其余沿用原英文标题）
REV5_NAME_PATCH = {
    "46": "Wholesale trade",
    "47": "Retail trade",
    "60": "Broadcasting and content distribution activities",
    "63": "Computing infrastructure, data processing, hosting and other information service activities",
}


def main():
    data = json.loads(PATH.read_text(encoding="utf-8"))
    rev4 = {d["code"]: d for d in data["isic_divisions"]}
    assert len(rev4) == 88, len(rev4)

    rev5 = []
    for section, _, codes in REV5_SECTIONS:
        for code in codes:
            src = rev4[code]
            gbt = list(src["gbt"])
            if code == "47" and "81" not in gbt:
                # Rev.4 的 45（机动车修理）并入 Rev.5 的 46/47；GB/T 81 修理业随之挂到 47
                gbt.append("81")
            rev5.append({
                "code": code,
                "name": REV5_NAME_PATCH.get(code, src["name"]),
                "section": section,
                "gbt": gbt,
            })
    assert len(rev5) == 87, len(rev5)
    assert len({x["code"] for x in rev5}) == 87

    data["title"] = ("行业大类权威映射 · GB/T 4754—2017（20 门类/97 大类） + 联合国 ISIC Rev.5（22 section/87 division，"
                     "258 group/463 class）现行 + ISIC Rev.4（21 section/88 division）历史交叉")
    data["note"] = (
        "97 个 GB/T 大类逐条挂接：①一个 117 目录内的一级学科（全学科总引擎的学科实战卡，真实可执行）；"
        "②一个 18 行业职业能力包（每包含五步 SOP 职业卡）；③行业检索关键词（用于 9581 纯金技能卡真实检索命中）。"
        "ISIC Rev.5 的 87 个 division 逐条映射到 GB/T 大类（现行标准）；Rev.4 的 88 个 division 保留为历史交叉映射并标注 superseded_by。"
        "本文件只做口径映射，不新增/删减任何技能卡、职业卡与知识条目。"
    )
    data["standards"] = [
        {"id": "GB/T 4754-2017", "name": "国民经济行业分类（含第 1 号修改单）", "sections": 20, "divisions": 97,
         "status": "现行有效（2019-03-15 实施第 1 号修改单；2023-12-28 复审继续有效；修订计划 20253393-T-410 在途）"},
        {"id": "ISIC Rev.5", "name": "所有经济活动的国际标准行业分类（联合国，2024 全文核准）", "sections": 22,
         "divisions": 87, "groups": 258, "classes": 463, "status": "现行有效"},
        {"id": "ISIC Rev.4", "name": "所有经济活动的国际标准行业分类（联合国，2008）", "sections": 21,
         "divisions": 88, "status": "历史交叉映射", "superseded_by": "ISIC Rev.5"},
    ]
    data["isic_rev4_status"] = {"superseded_by": "ISIC Rev.5", "note": "Rev.4 的 21 section / 88 division 一条不删，仅作历史交叉映射"}
    data["isic_sections"] = [
        {"code": s["code"], "name": s["name"], "superseded_by": "ISIC Rev.5"} for s in data["isic_sections"]
    ]
    data["isic_rev5_sections"] = [{"code": c, "name": n, "divisions": codes} for c, n, codes in REV5_SECTIONS]
    data["isic_rev5_divisions"] = rev5
    data["isic_rev5_totals"] = {"sections": 22, "divisions": 87, "groups": 258, "classes": 463,
                                "source": "联合国统计司 ISIC Rev.5（2024）官方结构"}

    gbt_codes = {g["code"] for g in data["gbt_divisions"]}
    covered5 = {c for d in rev5 for c in d["gbt"]}
    assert covered5 == gbt_codes, sorted(gbt_codes - covered5)
    covered4 = {c for d in data["isic_divisions"] for c in d["gbt"]}
    assert covered4 == gbt_codes

    PATH.write_text(json.dumps(data, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print("OK ISIC Rev.5 已并入：22 section / 87 division；Rev.4 21/88 保留并标注 superseded_by")


if __name__ == "__main__":
    main()
