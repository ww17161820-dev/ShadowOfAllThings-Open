#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从旧版 APK / assets 中完整抢救原始底座并执行强信号学科关键词重分类纠偏。

输入（--assets 指向解包后的 assets 目录，或 --apk 直接读 APK）：
  knowledge/core_part_01.pack ... dlc_part_06.pack + work_sop.pack  (588,438 条)
  knowledge/chatbook.pack                                          (420,000 条)
  skills/catalog.pack (9,581 张) + skills/work_cards.pack (800 张)

输出（--out）：
  clean/knowledge/<library>.ndjson.gz  七库纠偏后分卷（精确配额）
  clean/chatbook.ndjson.gz             对话百科（原样 420,000 条）
  clean/skills_catalog.ndjson.gz       原始技能目录（9,581 条）
  clean/work_cards.ndjson.gz           老职业卡（800 条）
  report.json                          条数/配额/重分类审计报告
"""
import argparse
import collections
import gzip
import io
import json
import os
import re
import sys
import zipfile

VOLUMES = [
    "core_part_01.pack",
    "dlc_part_02.pack",
    "dlc_part_03.pack",
    "dlc_part_04.pack",
    "dlc_part_05.pack",
    "dlc_part_06.pack",
]
WORK_PACK = "work_sop.pack"
CHATBOOK = "chatbook.pack"
CATALOG = "catalog.pack"
WORK_CARDS = "work_cards.pack"

# 官方要求的纠偏后精确配额
TARGET = {
    "encyclopedia": 465381,
    "reality": 98208,
    "work": 8990,
    "programming": 8758,
    "game": 4965,
    "troubleshooting": 1492,
    "security": 644,
}
TOTAL = 588438

# ---------------------------------------------------------------- 强信号关键词
# 只做"强信号"：避免"技能/版本/攻击"这类泛词把通识条目误留在专业库。
WORDS = {
    "game": [
        "游戏", "玩家", "副本", "关卡", "BOSS", "boss", "英雄池", "英雄联盟", "英雄克制",
        "阵容", "出装", "铭文", "天赋加点", "连招", "对局", "段位", "排位", "抽卡",
        "卡池", "电竞", "王者荣耀", "原神", "崩坏", "星穹铁道", "明日方舟", "和平精英",
        "吃鸡", "LOL", "DOTA", "CSGO", "Steam", "Switch", "PS5", "Xbox", "手游",
        "端游", "MOBA", "RPG", "FPS", "卡牌游戏", "塔防", "外挂", "代练", "游戏皮肤",
        "赛季更新", "排位赛季", "公会", "组队", "排位匹配", "匹配机制", "刷怪",
        "掉落率", "掉落物", "游戏攻略", "游戏机制", "游戏经济", "电子竞技",
        "掌机", "主机游戏", "单机游戏", "网络游戏", "手游攻略", "氪金", "抽卡保底",
    ],
    "security": [
        "网络安全", "信息安全", "漏洞", "渗透测试", "网络攻击", "攻击面", "攻击链",
        "攻击者", "网络防御", "防御体系", "防御策略", "加密", "解密",
        "身份认证", "认证协议", "多因素认证", "越权", "未授权访问", "权限提升",
        "防火墙", "计算机病毒", "电脑病毒", "手机病毒", "病毒库", "勒索病毒",
        "木马", "勒索软件", "钓鱼邮件", "钓鱼网站", "网络钓鱼", "钓鱼攻击", "注入",
        "XSS", "CSRF", "SSRF", "缓冲区溢出", "逆向工程", "反编译", "脱壳", "混淆",
        "数字证书", "TLS", "SSL", "哈希", "MD5", "SHA", "RSA", "AES", "密钥",
        "口令", "密码学", "零信任", "等保", "安全审计", "合规审计", "风控",
        "威胁情报", "威胁溯源", "取证明", "电子取证", "蜜罐", "WAF", "IDS", "IPS",
        "SOC", "SIEM", "CVE", "CNVD", "0day", "exploit", "payload", "shellcode",
        "提权", "免杀", "加壳", "查壳", "IDA", "Ghidra", "Frida", "Xposed", "Root",
        "越狱", "刷机", "抓包", "Wireshark", "Burp", "Nmap", "Sqlmap", "Metasploit",
        "Kali", "CTF", "红队", "蓝队", "紫队", "靶场", "网络入侵", "入侵检测",
        "后门", "webshell", "漏洞挖掘", "代码审计", "隐私保护", "安全原理",
        "OWASP", "社会工程", "社工库", "安全基线", "杀毒", "查杀", "木马查杀",
    ],
    "programming": [
        "编程", "代码", "函数式", "纯函数", "回调函数", "变量", "面向对象", "对象模型",
        "API接口", "接口文档", "数组", "链表", "二叉树", "红黑树", "算法",
        "数据结构", "编译", "运行时", "Python", "Java", "Kotlin", "JavaScript",
        "TypeScript", "C++", "Rust", "Golang", "PHP", "Ruby", "Swift", "SQL",
        "数据库", "MySQL", "PostgreSQL", "Redis", "MongoDB", "SQLite", "Spring",
        "Django", "Flask", "React", "Vue", "Angular", "Node.js", "npm", "Git",
        "GitHub", "Docker", "Kubernetes", "K8s", "Linux", "Shell", "Bash", "API",
        "HTTP", "REST", "GraphQL", "JSON", "XML", "YAML", "HTML", "CSS",
        "前端开发", "后端开发", "服务端", "客户端开发", "微服务", "分布式",
        "并发编程", "线程", "进程", "内存管理", "堆栈", "GC", "垃圾回收", "调试",
        "单元测试", "部署上线", "CI/CD", "DevOps", "云原生", "Serverless",
        "消息队列", "Kafka", "RabbitMQ", "缓存", "数据库索引", "事务隔离",
        "死锁", "TCP", "UDP", "Socket", "WebSocket", "RPC", "gRPC", "OAuth", "JWT",
        "Cookie", "Session", "容器", "镜像", "集群", "负载均衡", "Nginx", "Apache",
        "Tomcat", "Android", "iOS", "Flutter", "Gradle", "Maven", "pip", "Conda",
        "IDE", "VSCode", "IntelliJ", "正则", "Lambda", "闭包", "递归", "动态规划",
        "贪心算法", "回溯算法", "分治算法", "复杂度", "设计模式", "单例", "工厂模式",
        "观察者模式", "适配器模式", "装饰器模式", "MVC", "MVVM", "DDD", "OOP",
        "AOP", "IoC", "编程语言", "框架架构", "自动化脚本", "算法数据结构",
        "前端后端", "数据库", "调试测试",
    ],
    "troubleshooting": [
        "故障", "排障", "排查", "修复", "数据恢复", "报错", "系统异常", "程序异常",
        "应用异常", "网络异常", "崩溃", "闪退", "卡顿", "卡死", "死机", "蓝屏",
        "黑屏", "无法开机", "无法启动", "无法连接", "无法识别", "无法打开",
        "无法安装", "无法更新", "无法充电", "无法联网", "无法登录", "安装失败",
        "更新失败", "升级失败", "登录失败", "启动失败", "连接失败", "断网",
        "连不上", "WiFi", "Wi-Fi", "路由器", "DNS", "IP地址", "网关", "Ping",
        "丢包", "延迟", "网速", "宽带", "光猫", "热点", "蓝牙", "USB", "充电",
        "电池", "耗电", "发烫", "过热", "风扇", "进水", "屏幕", "触摸", "按键",
        "指纹", "摄像头", "麦克风", "扬声器", "听筒", "信号", "SIM", "运营商",
        "短信", "变砖", "恢复出厂", "重置", "卸载", "权限", "自启动", "通知",
        "推送", "同步", "ANR", "无响应", "驱动", "显卡", "主板", "CPU", "内存不足",
        "磁盘", "硬盘", "U盘", "SD卡", "分区", "格式化", "数据丢失", "误删",
        "找回", "备份", "还原", "重装", "性能卡顿", "网络连接", "安装权限",
        "闪退崩溃",
    ],
    "reality": [
        # 医疗健康
        "医疗", "健康", "疾病", "症状", "治疗", "用药", "医院", "医生", "患者",
        "临床", "诊断", "手术", "疫苗", "感冒", "发烧", "咳嗽", "腹泻", "疼痛",
        "头疼", "失眠", "高血压", "糖尿病", "心脏病", "肝炎", "艾滋", "肿瘤",
        "癌", "抑郁症", "焦虑症", "心理", "抑郁", "焦虑", "情绪", "怀孕", "孕",
        "胎儿", "月经", "妇科", "儿科", "中医", "西医", "副作用", "剂量", "处方",
        "药", "病", "症", "炎", "感染", "康复", "护理", "营养", "减肥", "养生",
        "急救", "中毒", "过敏", "体检", "医保", "挂号", "就诊", "住院", "化验",
        # 法律政务
        "法律", "法规", "合同", "诉讼", "律师", "法院", "违法", "犯罪", "判刑",
        "权益", "赔偿", "劳动法", "条例", "司法", "起诉", "仲裁", "刑法", "民法",
        "婚姻法", "继承", "遗嘱", "抚养", "赡养", "离婚", "工伤", "社保",
        "公积金", "税务", "发票", "维权", "报警", "立案", "取保", "缓刑",
        "违约金", "侵权", "著作权", "专利", "商标", "宪法", "行政法", "治安",
        "拘留", "刑事", "民事", "判决", "上诉", "举证", "证据", "公证", "房产",
        "拆迁", "征地", "户口", "身份证", "护照", "签证", "营业执照", "破产",
        "股权", "债务", "担保", "抵押", "租赁", "借款", "利息", "诈骗", "盗窃",
        "抢劫", "行政处罚", "行政复议", "行政诉讼", "法律援助", "调解", "执行",
        # 经济/办事/生活/职场
        "理财", "投资", "基金", "股票", "保险", "贷款", "信用卡", "存款", "利率",
        "汇率", "税收", "个税", "报销", "预算", "对账", "成本", "会计", "财务",
        "办事", "流程", "材料", "申请", "办理", "证明", "窗口", "政务", "预约",
        "出行", "交通", "驾照", "违章", "车险", "公交", "地铁", "火车", "机票",
        "旅游", "酒店", "租房", "买房", "装修", "物业", "水电", "燃气", "快递",
        "购物", "退换货", "消费者", "投诉", "婚恋", "家庭", "育儿", "养老",
        "职场", "面试", "简历", "跳槽", "加班", "年假", "工资", "绩效", "晋升",
        "社保", "公积金", "退休", "失业", "补贴", "低保", "户籍", "居住证",
    ],
}

ZH_TAGS = {
    "encyclopedia": [
        ("历史", ["历史", "朝代", "皇帝", "王朝", "古代", "世纪", "革命", "战争", "文明", "帝国", "战役", "考古", "文物"]),
        ("天文地理", ["地理", "山脉", "河流", "海洋", "气候", "地形", "国家", "城市", "省", "洲", "岛", "沙漠", "高原", "盆地", "季风", "洋流", "板块", "星系", "行星", "宇宙", "天文"]),
        ("生命科学", ["生物", "细胞", "基因", "DNA", "植物", "动物", "进化", "生态", "物种", "蛋白", "微生物", "细菌", "真菌", "遗传"]),
        ("物理化学", ["物理", "化学", "量子", "相对论", "力学", "电磁", "热力学", "元素", "分子", "原子", "反应", "能量", "光学", "声学"]),
        ("数学", ["数学", "几何", "代数", "微积分", "概率", "统计", "方程", "函数", "定理", "矩阵", "数论"]),
        ("文学艺术", ["文学", "小说", "诗歌", "诗", "作家", "画家", "音乐", "艺术", "戏剧", "电影", "书法", "雕塑", "建筑"]),
        ("哲学", ["哲学", "哲学家", "伦理", "逻辑", "存在主义", "形而上学", "儒家", "道家", "佛学", "康德", "黑格尔"]),
        ("农林农业", ["农业", "农作物", "种植", "养殖", "林业", "园艺", "肥料", "农药", "灌溉", "畜牧", "水产"]),
    ],
    "reality": [
        ("临床医疗", WORDS["reality"][:55]),
        ("法律法规", WORDS["reality"][55:100]),
        ("经济理财", ["理财", "投资", "基金", "股票", "保险", "贷款", "信用卡", "存款", "利率", "汇率", "税收", "个税", "报销", "预算", "对账", "成本", "会计", "财务"]),
        ("职场发展", ["职场", "面试", "简历", "跳槽", "加班", "年假", "工资", "绩效", "晋升", "退休", "失业"]),
        ("办事流程", ["办事", "流程", "材料", "申请", "办理", "证明", "窗口", "政务", "预约", "户口", "身份证", "护照", "签证", "营业执照"]),
        ("心理情绪", ["心理", "抑郁", "焦虑", "情绪", "失眠", "压力", "创伤", "咨询"]),
    ],
    "game": ["阵容搭配", "游戏机制", "资源规划", "对局策略", "现实推演"],
    "security": ["安全原理", "威胁溯源", "漏洞挖掘", "攻防演练", "逆向研究", "隐私保护", "代码审计"],
    "programming": ["调试测试", "前端后端", "编程语言", "数据库", "框架架构", "算法数据结构", "自动化脚本"],
    "troubleshooting": ["数据恢复", "系统异常", "性能卡顿", "网络连接", "安装权限", "闪退崩溃"],
}

WORD_RE = {
    cat: re.compile("|".join(re.escape(w) for w in sorted(set(ws), key=len, reverse=True)), re.I)
    for cat, ws in WORDS.items()
}


def norm_text(text: str) -> str:
    return text or ""


def score_entry(title: str, content: str, orig_lib: str):
    """强信号打分：标题命中权重最高，正文补充；原库只给极小亲和分。"""
    t = norm_text(title)
    c = norm_text(content)[:400]
    scores = {}
    for cat, rx in WORD_RE.items():
        title_hits = rx.findall(t)
        content_hits = rx.findall(c)
        s = 0.0
        if title_hits:
            s += 12.0 * min(len(set(h.lower() for h in title_hits)), 3)
        if content_hits:
            s += 1.0 * min(len(set(h.lower() for h in content_hits)), 8)
        if orig_lib == cat:
            s += 1.5
        scores[cat] = s
    return scores


def classify_subtag(cat: str, title: str, content: str) -> str:
    text = (title or "") + " " + (content or "")[:300]
    for rule in ZH_TAGS.get(cat, []):
        if not isinstance(rule, tuple):
            continue
        tag, keys = rule
        if any(k in text for k in keys):
            return tag
    defaults = {
        "encyclopedia": "通识问答",
        "reality": "生活事务",
        "game": "游戏机制",
        "security": "安全原理",
        "programming": "编程语言",
        "troubleshooting": "系统异常",
    }
    return defaults.get(cat, "通识问答")


def iter_pack_from_assets(assets_dir: str, kind: str, name: str):
    path = os.path.join(assets_dir, kind, name)
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                yield line


def iter_pack_from_apk(apk: str, inner: str):
    with zipfile.ZipFile(apk) as zf:
        with zf.open(inner) as raw:
            with gzip.GzipFile(fileobj=raw) as gz:
                for line in io.TextIOWrapper(gz, encoding="utf-8"):
                    line = line.strip()
                    if line:
                        yield line


def open_source(args, kind: str, name: str):
    if args.apk:
        inner = f"assets/{kind}/{name}"
        return iter_pack_from_apk(args.apk, inner)
    return iter_pack_from_assets(args.assets, kind, name)


def write_gz(path: str, rows):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    buf = io.BytesIO()
    with gzip.GzipFile(fileobj=buf, mode="wb", compresslevel=6, mtime=0) as gz:
        for row in rows:
            gz.write((json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8"))
    with open(path, "wb") as f:
        f.write(buf.getvalue())
    return len(buf.getvalue())


def main():
    ap = argparse.ArgumentParser()
    group = ap.add_mutually_exclusive_group(required=True)
    group.add_argument("--assets", help="解包后的 assets 目录")
    group.add_argument("--apk", help="旧版 APK（直接读取 assets）")
    ap.add_argument("--out", required=True, help="输出目录")
    args = ap.parse_args()

    os.makedirs(os.path.join(args.out, "knowledge"), exist_ok=True)

    # 1) 读取七库原始分卷（6 卷 + work_sop）
    raw_total = 0
    bad_lines = 0
    entries = []  # (orig_lib, dict)
    orig_counts = collections.Counter()
    for vol in VOLUMES:
        for line in open_source(args, "knowledge", vol):
            try:
                obj = json.loads(line)
            except Exception:
                bad_lines += 1
                continue
            title = (obj.get("title") or "").strip()
            content = (obj.get("content") or "").strip()
            if not title or not content:
                bad_lines += 1
                continue
            entries.append((obj.get("library") or "unknown", obj))
            orig_counts[obj.get("library")] += 1
            raw_total += 1
    work_entries = []
    for line in open_source(args, "knowledge", WORK_PACK):
        try:
            obj = json.loads(line)
        except Exception:
            bad_lines += 1
            continue
        if (obj.get("title") or "").strip() and (obj.get("content") or "").strip():
            work_entries.append(obj)
            orig_counts["work"] += 1
            raw_total += 1

    print(f"原始七库读取：{raw_total} 条（坏行 {bad_lines}）", flush=True)
    if raw_total != TOTAL:
        print(f"警告：原始条数 {raw_total} != {TOTAL}", flush=True)

    # 2) 强信号打分 + 精确配额分配
    #    顺序：work 固定 → security/troubleshooting/game/programming → reality → 其余 encyclopedia
    quota = dict(TARGET)
    quota["work"] = len(work_entries)
    scored = []
    for idx, (orig_lib, obj) in enumerate(entries):
        sc = score_entry(obj.get("title", ""), obj.get("content", ""), orig_lib)
        scored.append((idx, orig_lib, obj, sc))

    assigned = {}
    taken = set()

    def take_category(cat: str, need: int):
        ranked = sorted(
            ((sc.get(cat, 0.0), idx) for idx, _, _, sc in scored if idx not in taken),
            key=lambda x: (-x[0], x[1]),
        )
        for s, idx in ranked[:need]:
            assigned[idx] = cat
            taken.add(idx)
        return len(ranked[:need])

    # 先分专业库，再分生活法规，余量全部归科学人文
    for cat in ["security", "troubleshooting", "game", "programming", "reality"]:
        got = take_category(cat, quota[cat])
        print(f"  分配 {cat}: {got} / {quota[cat]}", flush=True)

    # 3) 写回七库分卷，并规范化子标签/标签
    by_lib = collections.defaultdict(list)
    moved = collections.Counter()
    moved_samples = collections.defaultdict(list)
    reclass = collections.Counter()
    for idx, orig_lib, obj, sc in scored:
        new_lib = assigned.get(idx, "encyclopedia")
        new_obj = dict(obj)
        new_obj["library"] = new_lib
        if new_lib != orig_lib:
            reclass[f"{orig_lib}->{new_lib}"] += 1
            new_obj["reclassified_from"] = orig_lib
            if len(moved_samples[f"{orig_lib}->{new_lib}"]) < 5:
                moved_samples[f"{orig_lib}->{new_lib}"].append(
                    {"title": obj.get("title", "")[:60], "sub_tags": obj.get("sub_tags")}
                )
        if new_lib != orig_lib or new_lib in ("encyclopedia", "reality"):
            sub = classify_subtag(new_lib, obj.get("title", ""), obj.get("content", ""))
            new_obj["sub_tags"] = [sub]
            new_obj["tags"] = [sub]
        by_lib[new_lib].append(new_obj)

    for e in work_entries:
        new_obj = dict(e)
        new_obj["library"] = "work"
        by_lib["work"].append(new_obj)

    final_counts = {}
    for lib, rows in by_lib.items():
        path = os.path.join(args.out, "knowledge", f"{lib}.ndjson.gz")
        size = write_gz(path, rows)
        final_counts[lib] = len(rows)
        print(f"写出 {lib}: {len(rows)} 条 -> {size/1048576:.1f} MB", flush=True)

    # 4) 对话百科（原样 420,000 条）
    chat_rows = 0
    chat_path = os.path.join(args.out, "chatbook.ndjson.gz")
    buf = io.BytesIO()
    with gzip.GzipFile(fileobj=buf, mode="wb", compresslevel=6, mtime=0) as gz:
        for line in open_source(args, "knowledge", CHATBOOK):
            try:
                obj = json.loads(line)
            except Exception:
                bad_lines += 1
                continue
            if not (obj.get("q") or "").strip() or not (obj.get("a") or "").strip():
                bad_lines += 1
                continue
            gz.write((json.dumps(obj, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8"))
            chat_rows += 1
    with open(chat_path, "wb") as f:
        f.write(buf.getvalue())
    print(f"写出 chatbook: {chat_rows} 条", flush=True)

    # 5) 技能目录与老职业卡原样提取
    def extract_simple(kind: str, name: str, out_name: str):
        rows = []
        for line in open_source(args, kind, name):
            rows.append(line)
        path = os.path.join(args.out, out_name)
        buf = io.BytesIO()
        with gzip.GzipFile(fileobj=buf, mode="wb", compresslevel=6, mtime=0) as gz:
            for r in rows:
                gz.write((r + "\n").encode("utf-8"))
        with open(path, "wb") as f:
            f.write(buf.getvalue())
        print(f"写出 {out_name}: {len(rows)} 条 -> {len(buf.getvalue())/1048576:.1f} MB", flush=True)
        return len(rows)

    catalog_rows = extract_simple("skills", CATALOG, "skills_catalog.ndjson.gz")
    work_card_rows = extract_simple("skills", WORK_CARDS, "work_cards.ndjson.gz")

    # 6) 校验精确配额
    expected = dict(TARGET)
    ok = True
    for lib, want in expected.items():
        got = final_counts.get(lib, 0)
        if got != want:
            ok = False
            print(f"配额不符 {lib}: got={got} want={want}", flush=True)
    total_final = sum(final_counts.values())
    if total_final != TOTAL:
        ok = False
        print(f"总条数不符: got={total_final} want={TOTAL}", flush=True)

    report = {
        "generated_at": "2026-12-24",
        "source_total": raw_total,
        "source_libraries": dict(orig_counts),
        "final_total": total_final,
        "final_libraries": final_counts,
        "target": TARGET,
        "quota_ok": ok,
        "bad_lines": bad_lines,
        "reclassified_total": sum(reclass.values()),
        "reclassified": dict(reclass.most_common()),
        "moved_samples": dict(moved_samples),
        "chatbook": chat_rows,
        "skills_catalog": catalog_rows,
        "work_cards": work_card_rows,
    }
    with open(os.path.join(args.out, "report.json"), "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print(json.dumps({k: report[k] for k in ("final_total", "final_libraries", "quota_ok")}, ensure_ascii=False), flush=True)
    if not ok:
        sys.exit(2)


if __name__ == "__main__":
    main()
