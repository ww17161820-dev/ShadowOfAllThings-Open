#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 disciplines/discipline_caliber_2022.json（学科口径校准资产）。

数据来源（逐条对照，不凭记忆）：
  国务院学位委员会 教育部《研究生教育学科专业目录（2022 年）》
  学位〔2022〕15 号 附件 1，2023 年起实施
  http://www.moe.gov.cn/srcsite/A22/moe_833/202209/W020220914572994461110.pdf

口径：14 门类 / 117 一级学科 / 36 博士专业学位类别 / 31 硕士专业学位类别。
库内 universal_disciplines.json 的 118 条记录一字节不减，本文件只做「旧版记录 → 2022 口径」
显式映射，并对目录内、镜像中缺失的一级学科做目录级补录（不改动引擎镜像与 118 冻结基线）。

行业标准口径注释：GB/T 4754—2017《国民经济行业分类》（含第 1 号修改单，2019-03-15 实施）
现行有效（2023-12-28 复审继续有效）；修订计划 20253393-T-410 在途，尚未发布替代版本。
"""
import json
import pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "app/src/main/assets/disciplines/discipline_caliber_2022.json"
MIRROR = ROOT / "app/src/main/assets/disciplines/universal_disciplines.json"

CATEGORIES = [
    ("01", "哲学"), ("02", "经济学"), ("03", "法学"), ("04", "教育学"),
    ("05", "文学"), ("06", "历史学"), ("07", "理学"), ("08", "工学"),
    ("09", "农学"), ("10", "医学"), ("11", "军事学"), ("12", "管理学"),
    ("13", "艺术学"), ("14", "交叉学科"),
]

FIRST_LEVEL = """
0101 哲学
0201 理论经济学
0202 应用经济学
0301 法学
0302 政治学
0303 社会学
0304 民族学
0305 马克思主义理论
0306 公安学
0307 中共党史党建学
0308 纪检监察学
0401 教育学
0402 心理学
0403 体育学
0501 中国语言文学
0502 外国语言文学
0503 新闻传播学
0601 考古学
0602 中国史
0603 世界史
0701 数学
0702 物理学
0703 化学
0704 天文学
0705 地理学
0706 大气科学
0707 海洋科学
0708 地球物理学
0709 地质学
0710 生物学
0711 系统科学
0712 科学技术史
0713 生态学
0714 统计学
0801 力学
0802 机械工程
0803 光学工程
0804 仪器科学与技术
0805 材料科学与工程
0806 冶金工程
0807 动力工程及工程热物理
0808 电气工程
0809 电子科学与技术
0810 信息与通信工程
0811 控制科学与工程
0812 计算机科学与技术
0813 建筑学
0814 土木工程
0815 水利工程
0816 测绘科学与技术
0817 化学工程与技术
0818 地质资源与地质工程
0819 矿业工程
0820 石油与天然气工程
0821 纺织科学与工程
0822 轻工技术与工程
0823 交通运输工程
0824 船舶与海洋工程
0825 航空宇航科学与技术
0826 兵器科学与技术
0827 核科学与技术
0828 农业工程
0829 林业工程
0830 环境科学与工程
0831 生物医学工程
0832 食品科学与工程
0833 城乡规划学
0835 软件工程
0836 生物工程
0837 安全科学与工程
0838 公安技术
0839 网络空间安全
0901 作物学
0902 园艺学
0903 农业资源与环境
0904 植物保护
0905 畜牧学
0906 兽医学
0907 林学
0908 水产
0909 草学
0910 水土保持与荒漠化防治学
1001 基础医学
1002 临床医学
1003 口腔医学
1004 公共卫生与预防医学
1005 中医学
1006 中西医结合
1007 药学
1008 中药学
1009 特种医学
1011 护理学
1012 法医学
1101 军事思想与军事历史
1102 战略学
1103 联合作战学
1104 军兵种作战学
1105 军队指挥学
1106 军队政治工作学
1107 军事后勤学
1108 军事装备学
1109 军事管理学
1110 军事训练学
1111 军事智能
1201 管理科学与工程
1202 工商管理学
1203 农林经济管理
1204 公共管理学
1205 信息资源管理
1301 艺术学
1401 集成电路科学与工程
1402 国家安全学
1403 设计学
1404 遥感科学与技术
1405 智能科学与技术
1406 纳米科学与工程
1407 区域国别学
"""

DOCTORAL = """
0351 法律
0352 社会工作
0451 教育
0452 体育
0453 国际中文教育
0454 应用心理
0551 翻译
0553 出版
0751 气象
0854 电子信息
0855 机械
0856 材料与化工
0857 资源与环境
0858 能源动力
0859 土木水利
0860 生物与医药
0861 交通运输
0862 风景园林
0951 农业
0952 兽医
0954 林业
1051 临床医学
1052 口腔医学
1053 公共卫生
1055 药学
1057 中医
1058 医学技术
1253 会计
1257 审计
1352 音乐
1353 舞蹈
1354 戏剧与影视
1355 戏曲与曲艺
1356 美术与书法
1357 设计
1451 文物
"""

MASTER = """
0151 应用伦理
0251 金融
0252 应用统计
0253 税务
0254 国际商务
0255 保险
0256 资产评估
0258 数字经济
0353 警务
0354 知识产权
0355 国际事务
0552 新闻与传播
0651 博物馆
0851 建筑
0853 城乡规划
0955 食品与营养
1054 护理
1056 中药
1059 针灸
1152 联合作战指挥
1153 军兵种作战指挥
1154 作战指挥保障
1155 战时政治工作
1156 后勤与装备保障
1157 军事训练与管理
1251 工商管理
1252 公共管理
1254 旅游管理
1255 图书情报
1256 工程管理
1452 密码
"""

# 旧版记录 → 2022 口径的非同名映射（其余同名记录按代码+名称自动 identity）
LEGACY_OVERRIDES = {
    "军事思想及军事历史": ("1101", "军事思想与军事历史", "renamed", "2022 目录更名为「军事思想与军事历史」"),
    "战役学": ("1103", "联合作战学", "renamed", "2022 目录更名为「联合作战学」"),
    "战术学": ("1104", "军兵种作战学", "renamed", "2022 目录更名为「军兵种作战学」"),
    "军制学": ("1109", "军事管理学", "renamed", "2022 目录更名为「军事管理学」，代码顺延至 1109"),
    "工商管理": ("1202", "工商管理学", "renamed", "2022 目录更名为「工商管理学」"),
    "公共管理": ("1204", "公共管理学", "renamed", "2022 目录更名为「公共管理学」"),
    "艺术学理论": ("1301", "艺术学", "merged", "2011 口径艺术学门类 5 个一级学科，2022 合并为 1 个「艺术学」"),
    "音乐与舞蹈学": ("1301", "艺术学", "merged", "2022 并入「艺术学」，音乐/舞蹈改为专业学位类别 1352/1353"),
    "戏剧与影视学": ("1301", "艺术学", "merged", "2022 并入「艺术学」，戏剧与影视改为专业学位类别 1354"),
    "美术学": ("1301", "艺术学", "merged", "2022 并入「艺术学」，美术与书法改为专业学位类别 1356"),
    "设计学": ("1403", "设计学", "moved", "2022 设计学（1403）归交叉学科门类，本次只做口径说明，不迁移、不删除库内记录"),
    "医学技术": ("1058", "医学技术", "to_professional", "2022 目录改为专业学位类别 1058，不再作为 1010 一级学科"),
    "风景园林学": ("0862", "风景园林", "to_professional", "2022 目录改为专业学位类别 0862，不再作为 0834 一级学科"),
}

# 目录内有、118 条引擎镜像中没有的一级学科：在口径资产内完整补录（含定义/公理/工具/实战卡）
CATALOG_SUPPLEMENT = [
    {
        "code": "0307", "name": "中共党史党建学", "category": "法学",
        "definition": "以中国共产党历史、党的建设与党的领导为对象，研究党的理论、组织、制度、作风与执政规律的学科。",
        "axioms": ["党的领导是中国特色社会主义最本质的特征", "党史研究以史料考证与历史唯物主义为方法前提", "党的建设必须同党的政治路线相适应"],
        "tools": ["史料考证", "口述史访谈", "党建质量评估", "案例复盘"],
        "distilled_card": "【中共党史党建学】以党史、党建与党的领导为对象，强调史料考证、历史唯物主义与党建质量评估，输出可复核的党史党建研究报告与制度建议。",
        "keywords": ["党史", "党建", "党的领导", "史料考证"]
    },
    {
        "code": "0308", "name": "纪检监察学", "category": "法学",
        "definition": "研究纪检监察制度、监督执纪执法、腐败治理与廉洁建设的学科，强调程序正当与证据规则。",
        "axioms": ["监督必须依法依规依程序", "执纪执法坚持事实清楚、证据确凿、定性准确、处理恰当、手续完备", "惩治与预防并重"],
        "tools": ["问题线索研判", "证据链审查", "谈话笔录规范", "廉政风险评估"],
        "distilled_card": "【纪检监察学】研究纪检监察制度与腐败治理，核心是程序正当、证据确凿与惩治预防并重，产出可复核的问题线索研判与廉政风险评估。",
        "keywords": ["纪检监察", "监督执纪", "廉政", "证据链"]
    },
    {
        "code": "0910", "name": "水土保持与荒漠化防治学", "category": "农学",
        "definition": "研究水土流失规律、水土保持措施与荒漠化防治技术的学科，服务生态修复与土地可持续利用。",
        "axioms": ["水土流失量随坡度、坡长与植被盖度变化", "植被盖度提升可显著降低侵蚀模数", "防治需工程措施与生物措施结合"],
        "tools": ["RUSLE 侵蚀模数估算", "植被盖度调查", "梯田与淤地坝设计", "风蚀输沙量测算"],
        "distilled_card": "【水土保持与荒漠化防治学】以水土流失规律与防治技术为对象，用 RUSLE 估算侵蚀模数、以植被盖度与工程措施组合设计治理方案，输出可验收的防治指标。",
        "keywords": ["水土保持", "荒漠化", "侵蚀模数", "植被盖度"]
    },
    {
        "code": "1111", "name": "军事智能", "category": "军事学",
        "definition": "研究人工智能在军事指挥、作战保障与装备体系中的应用边界、对抗机理与安全治理的学科。",
        "axioms": ["军事智能应用必须人在回路、责任可追溯", "智能系统效能受数据质量与对抗环境约束", "算法决策不得替代指挥员法定职责"],
        "tools": ["兵棋推演", "智能体对抗评估", "数据质量审计", "人机协同流程设计"],
        "distilled_card": "【军事智能】研究军事领域人工智能应用与对抗，坚持人在回路、责任可追溯，产出可推演的智能体效能评估与人机协同流程。",
        "keywords": ["军事智能", "兵棋推演", "人机协同", "对抗评估"]
    },
    {
        "code": "1301", "name": "艺术学", "category": "艺术学",
        "definition": "2022 目录艺术学门类唯一一级学科，含音乐、舞蹈、戏剧与影视、戏曲与曲艺、美术与书法、设计等的历史、理论与评论研究。",
        "axioms": ["艺术研究以作品与史料为本", "艺术评价需说明标准与语境", "创作、理论、评论三者互证"],
        "tools": ["作品分析", "艺术史分期", "展陈策划", "评论写作"],
        "distilled_card": "【艺术学】2022 目录艺术学门类唯一一级学科，覆盖音乐、舞蹈、戏剧影视、戏曲曲艺、美术书法与设计的历史、理论与评论，产出有标准、有语境的艺术研究与展陈方案。",
        "keywords": ["艺术学", "艺术史", "艺术评论", "展陈"]
    },
]


def parse_codes(text):
    out = []
    for line in text.strip().splitlines():
        code, name = line.split(None, 1)
        out.append((code, name.strip()))
    return out


def category_of(code):
    prefix = code[:2]
    for c, n in CATEGORIES:
        if c == prefix:
            return c, n
    raise SystemExit("未知门类代码：" + code)


def main():
    first = parse_codes(FIRST_LEVEL)
    doctoral = parse_codes(DOCTORAL)
    master = parse_codes(MASTER)
    assert len(first) == 117, len(first)
    assert len(doctoral) == 36, len(doctoral)
    assert len(master) == 31, len(master)
    assert len({c for c, _ in first}) == 117

    items = []
    for code, name in first:
        cc, cn = category_of(code)
        items.append({"code": code, "name": name, "category_code": cc, "category": cn})
    master_items = []
    for code, name in master:
        cc, cn = category_of(code)
        assert code[2] == "5", code
        master_items.append({"code": code, "name": name, "category_code": cc, "category": cn})
    doctoral_items = []
    for code, name in doctoral:
        cc, cn = category_of(code)
        doctoral_items.append({"code": code, "name": name, "category_code": cc, "category": cn})

    mirror = json.loads(MIRROR.read_text(encoding="utf-8"))
    records = mirror["disciplines"]
    assert len(records) == 118, len(records)
    by_name = {x["name"]: x for x in records}
    official = {name: code for code, name in first}

    mapping = []
    for rec in records:
        name = rec["name"]
        if name in LEGACY_OVERRIDES:
            code, target, relation, note = LEGACY_OVERRIDES[name]
        elif name in official:
            code, target, relation, note = official[name], name, "identity", "同名同码，2022 目录继续保留"
        else:
            raise SystemExit("库内记录无法映射到 2022 口径：" + name)
        professional = {n: c for c, n in doctoral + master}
        if relation == "to_professional":
            if professional.get(target) != code:
                raise SystemExit("映射目标不在 2022 专业学位目录：" + target)
        else:
            if target not in official:
                raise SystemExit("映射目标不在 2022 一级学科目录：" + target)
            if official[target] != code:
                raise SystemExit("映射目标代码不符：" + name + " -> " + code)
        mapping.append({
            "legacy_code": rec["code"], "legacy_name": name, "legacy_category": rec["category"],
            "caliber_code": code, "caliber_name": target, "relation": relation, "note": note
        })
    assert len(mapping) == 118

    for rec in CATALOG_SUPPLEMENT:
        assert rec["name"] in official, rec["name"]
        assert official[rec["name"]] == rec["code"], rec["name"]
        assert rec["name"] not in by_name, rec["name"]

    covered = {m["caliber_name"] for m in mapping if m["relation"] != "to_professional"}
    missing = [n for n in official if n not in covered and n not in {r["name"] for r in CATALOG_SUPPLEMENT}]
    assert not missing, missing

    data = {
        "version": "2.0.0",
        "title": "学科口径校准 · 研究生教育学科专业目录（2022 年）",
        "standard": "14 个学科门类 / 117 个一级学科 / 36 个博士专业学位类别 / 31 个硕士专业学位类别",
        "source": {
            "document": "国务院学位委员会 教育部《研究生教育学科专业目录（2022 年）》学位〔2022〕15 号 附件 1",
            "url": "http://www.moe.gov.cn/srcsite/A22/moe_833/202209/W020220914572994461110.pdf",
            "effective": "2023 年起实施",
            "note": "本文件 117 个一级学科与 36/31 个专业学位类别的代码、名称逐条录自上述目录，未混入任何已废止版本"
        },
        "gbt_note": "GB/T 4754—2017《国民经济行业分类》（含第 1 号修改单，2019-03-15 实施）现行有效，2023-12-28 复审继续有效；修订计划 20253393-T-410 在途，尚未发布替代版本；97 个行业大类口径不变。",
        "counts": {
            "categories": 14, "first_level": 117,
            "doctoral_professional": 36, "master_professional": 31
        },
        "observed": {
            "records": 118,
            "categories": 14,
            "engine_mirror_frozen": True,
            "note": "universal_disciplines.json 的 118 条记录一字节不改（含 2011 口径的 5 条艺术学记录与 2018 前旧名），本文件用显式映射把它们全部对齐到 2022 口径；目录内有而镜像中没有的 5 个一级学科在 catalog_supplement 完整补录（含定义/公理/工具/实战卡），不改动引擎镜像与 118 冻结基线。"
        },
        "categories": [{"code": c, "name": n} for c, n in CATEGORIES],
        "first_level": items,
        "professional_degrees": {
            "doctoral": doctoral_items,
            "master": master_items,
            "note": "名称后加 * 的仅可授硕士专业学位（共 31 个）；其余可授硕士、博士专业学位（共 36 个）"
        },
        "legacy_mapping": mapping,
        "catalog_supplement": CATALOG_SUPPLEMENT,
    }
    OUT.write_text(json.dumps(data, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print("OK 学科口径已生成:", OUT)
    print("   门类 14 / 一级学科 117 / 博专 36 / 硕专 31 / 旧版映射 118 / 目录补录", len(CATALOG_SUPPLEMENT))


if __name__ == "__main__":
    main()
