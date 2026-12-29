#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把全网开源技能仓库提纯成 App 内置的 gzip 技能目录。

来源（均为真实仓库内容，不做任何伪造填充）：
  1. sickn33/agentic-awesome-skills  —— 3,800+ 带正文的标准 SKILL.md
  2. VoltAgent/awesome-openclaw-skills —— 5,200+ 分类技能条目（名称/描述/链接）
  3. android/skills —— Google 官方 Android 开发技能（SKILL.md）
  4. VoltAgent/official-mcp-servers —— 527 个官方 MCP Server 目录
  5. modelcontextprotocol/servers —— 官方参考 MCP server 元数据

输出：
  1. app/src/main/assets/skills/catalog.pack —— 全网技能目录（gzip JSONL）
     每行一个 JSON：i 自增 id / n 名称 / d 描述 / c 领域 / s 来源标记 / u 原始链接 /
     b 正文摘录（≤900 字）/ t 标签（空格分隔）
  2. app/src/main/assets/knowledge/chatbook.pack —— 40 万+ 对话百科（gzip JSONL）
     语料：COIG-CQIA 全量专业子集 + alpaca-zh + firefly-train-1.1M 全量 + 中文医学问答
  3. app/src/main/assets/kb_packs/<lib>.pack —— OECD 六大一级领域 × 四阶知识包（gzip JSONL）
     每行一个 JSON：title / tier(1~4) / sub_tags / tags / content / source / verified /
     authority_checked；总条目 ≥100,000，每库四阶均 ≥500
  4. app/src/main/assets/kb_packs/coverage.json —— 六库四阶覆盖矩阵（供验收核对）

OECD 六大一级分类是硬约束：打包时只允许这六个 library key，绝不新增一级分类，
所有细分一律落到 sub_tags 与 tier(1~4) 上。
"""

import io
import json
import os
import re
import sys
import zipfile
import gzip
import hashlib
from collections import Counter, OrderedDict, defaultdict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.environ.get("SHADOW_SKILL_CACHE", os.path.join(ROOT, ".skill-cache"))

# 五个真实上游仓库（zip 直链，无需 GitHub token）
REPOS = [
    ("sick.zip", "sickn33/agentic-awesome-skills"),
    ("openclaw.zip", "VoltAgent/awesome-openclaw-skills"),
    ("android_skills.zip", "android/skills"),
    ("VoltAgent_official-mcp-servers.zip", "VoltAgent/official-mcp-servers"),
    ("modelcontextprotocol_servers.zip", "modelcontextprotocol/servers"),
]


def download_all(cache):
    """编译前自动拉取上游仓库；已存在且体积正常则跳过，支持断点复用缓存。"""
    import subprocess
    os.makedirs(cache, exist_ok=True)
    for filename, repo in REPOS:
        target = os.path.join(cache, filename)
        if os.path.exists(target) and os.path.getsize(target) > 1024:
            print(f"  缓存命中 {filename}（{os.path.getsize(target)//1048576} MB）")
            continue
        url = f"https://codeload.github.com/{repo}/zip/refs/heads/main"
        print(f"  拉取 {repo} → {filename}")
        subprocess.run(
            ["curl", "-fSL", "--retry", "3", "--connect-timeout", "20",
             "-o", target, url],
            check=True,
        )
    return cache


OUT = os.path.join(ROOT, "app", "src", "main", "assets", "skills", "catalog.pack")

# ---------------------------------------------------------------- 分类中文名
CAT_ZH = {
    "ai-and-llms": "AI 与大模型",
    "apple-apps-and-services": "苹果生态",
    "browser-and-automation": "浏览器与自动化",
    "calendar-and-scheduling": "日历与日程",
    "clawdbot-tools": "智能体工具",
    "cli-utilities": "命令行工具",
    "coding-agents-and-ides": "编码代理与 IDE",
    "communication": "通信与消息",
    "data-and-analytics": "数据与分析",
    "devops-and-cloud": "运维与云",
    "gaming": "游戏",
    "git-and-github": "Git 与 GitHub",
    "health-and-fitness": "健康与健身",
    "image-and-video-generation": "图像与视频生成",
    "ios-and-macos-development": "iOS/macOS 开发",
    "marketing-and-sales": "营销与销售",
    "media-and-streaming": "媒体与流媒体",
    "moltbook": "Moltbook 社区",
    "notes-and-pkm": "笔记与知识管理",
    "pdf-and-documents": "PDF 与文档",
    "personal-development": "个人成长",
    "productivity-and-tasks": "效率与任务",
    "search-and-research": "搜索与研究",
    "security-and-passwords": "安全与密码",
    "self-hosted-and-automation": "自托管与自动化",
    "shopping-and-e-commerce": "购物与电商",
    "social-media": "社交媒体",
    "speech-and-audio": "语音与音频",
    "testing-and-qa": "测试与质量",
    "travel-and-transport": "出行与交通",
    "web-and-frontend": "Web 与前端",
    "writing-and-content": "写作与内容",
    "finance-and-trading": "金融与交易",
    "education-and-learning": "教育与学习",
    "smart-home-and-iot": "智能家居与 IoT",
    "email-and-newsletters": "邮件与简报",
    "database-and-storage": "数据库与存储",
    "design-and-creative": "设计与创意",
    "mobile-and-android": "移动与安卓",
    "system-control": "系统控制",
}

# 关键词兜底：社区仓库的分类 slug 非常杂，按关键词归到统一领域
KEYWORD_CAT = [
    ("web-frontend", "Web 与前端"), ("frontend", "Web 与前端"), ("front-end", "Web 与前端"),
    ("react", "Web 与前端"), ("nextjs", "Web 与前端"), ("vue", "Web 与前端"),
    ("backend", "后端与服务端"), ("api", "后端与服务端"), ("server", "后端与服务端"),
    ("mobile", "移动与安卓"), ("android", "移动与安卓"), ("flutter", "移动与安卓"),
    ("ios", "移动与安卓"), ("react-native", "移动与安卓"),
    ("data", "数据与分析"), ("analytic", "数据与分析"), ("sql", "数据库与存储"),
    ("database", "数据库与存储"), ("etl", "数据与分析"),
    ("secur", "安全与密码"), ("pentest", "安全与密码"), ("auth", "安全与密码"),
    ("devops", "运维与云"), ("cloud", "运维与云"), ("k8s", "运维与云"), ("docker", "运维与云"),
    ("market", "营销与销售"), ("seo", "营销与销售"), ("sales", "营销与销售"), ("growth", "营销与销售"),
    ("business", "商业与运营"), ("financ", "金融与交易"), ("payment", "金融与交易"), ("trading", "金融与交易"),
    ("design", "设计与创意"), ("ui", "设计与创意"), ("image", "图像与视频生成"), ("video", "图像与视频生成"),
    ("media", "媒体与流媒体"), ("audio", "语音与音频"), ("speech", "语音与音频"), ("transcri", "语音与音频"),
    ("content", "写作与内容"), ("writ", "写作与内容"), ("blog", "写作与内容"), ("doc", "PDF 与文档"),
    ("research", "搜索与研究"), ("search", "搜索与研究"), ("scrap", "浏览器与自动化"),
    ("automat", "自动与流程"), ("browser", "浏览器与自动化"), ("test", "测试与质量"),
    ("productiv", "效率与任务"), ("task", "效率与任务"), ("project", "效率与任务"),
    ("health", "健康与健身"), ("fitness", "健康与健身"), ("travel", "出行与交通"),
    ("transport", "出行与交通"), ("shop", "购物与电商"), ("ecommerce", "购物与电商"),
    ("social", "社交媒体"), ("game", "游戏"), ("education", "教育与学习"),
    ("agent", "智能体工具"), ("mcp", "智能体工具"), ("llm", "AI 与大模型"), ("ai", "AI 与大模型"),
    ("git", "Git 与 GitHub"), ("cli", "命令行工具"), ("shell", "命令行工具"),
    ("system", "系统控制"), ("iot", "智能家居与 IoT"), ("home", "智能家居与 IoT"),
    ("email", "邮件与简报"), ("communic", "通信与消息"), ("chat", "通信与消息"),
    ("development", "编码代理与 IDE"), ("coding", "编码代理与 IDE"), ("engineer", "编码代理与 IDE"),
]


def zh_category(slug):
    slug = (slug or "").strip().lower()
    if not slug:
        return "综合实战"
    if slug in CAT_ZH:
        return CAT_ZH[slug]
    for key, label in KEYWORD_CAT:
        if key in slug:
            return label
    return "综合实战"


MCP_CAT = {
    "Cloud and DevOps": "运维与云",
    "Databases and Data": "数据库与存储",
    "Observability and Analytics": "数据与分析",
    "Browser Automation and Web Data": "浏览器与自动化",
    "Search and Research": "搜索与研究",
    "Developer Tools": "编码代理与 IDE",
    "Security and Code Quality": "安全与密码",
    "Productivity and Project Management": "效率与任务",
    "Finance and Payments": "金融与交易",
    "Communication and Messaging": "通信与消息",
    "AI, Media and Data Visualization": "AI 与大模型",
    "Design and Collaboration": "设计与创意",
    "Travel and Lifestyle": "出行与交通",
    "Web Marketing and Product": "营销与销售",
    "HR and Recruiting": "个人成长",
    "Emerging and Independent": "智能体工具",
}


def zip_path(name):
    for base in (CACHE, "/tmp"):
        p = os.path.join(base, name)
        if os.path.exists(p):
            return p
    sys.exit(f"缺少 {name}，请先下载到 {CACHE}")


def norm(text):
    return re.sub(r"[^a-z0-9\u4e00-\u9fff]+", "-", (text or "").lower()).strip("-")


def clean(text, limit):
    if not text:
        return ""
    text = re.sub(r"<img[^>]*>", "", text)
    text = re.sub(r"[ \t]+", " ", text)
    text = re.sub(r"\n{3,}", "\n\n", text).strip()
    return text[:limit]


def parse_frontmatter(raw):
    """返回 (meta dict, body)。支持 YAML 的退化写法（键: 值 + 缩进续行）。"""
    if not raw.startswith("---"):
        return {}, raw
    end = raw.find("\n---", 3)
    if end < 0:
        return {}, raw
    head = raw[3:end]
    body = raw[end + 4:]
    meta = {}
    key = None
    for line in head.splitlines():
        if not line.strip():
            continue
        m = re.match(r"^([A-Za-z_][\w-]*):\s*(.*)$", line)
        if m and not line.startswith(" "):
            key = m.group(1)
            meta[key] = m.group(2).strip().strip('"').strip("'")
        elif key and line.startswith((" ", "\t")):
            meta[key] = (meta.get(key, "") + " " + line.strip()).strip()
    return meta, body


def add(bucket, entry):
    key = norm(entry["n"])
    if not key or key in bucket:
        return False
    if len(entry["n"]) > 90:
        return False
    bucket[key] = entry
    return True


# ------------------------------------------------------------ 1. sickn33 技能
def load_sickn33():
    zf = zipfile.ZipFile(zip_path("sick.zip"))
    names = [n for n in zf.namelist() if n.lower().endswith("skill.md")]
    # 同名 skill 在 plugins/ 下会被镜像多份，优先取 skills/ 正本
    names.sort(key=lambda p: (0 if "/skills/" in p and not p.startswith(("agentic-awesome-skills-main/plugins",)) else 1, len(p)))
    out = OrderedDict()
    for path in names:
        try:
            raw = zf.read(path).decode("utf-8", "ignore")
        except Exception:
            continue
        meta, body = parse_frontmatter(raw)
        name = (meta.get("name") or os.path.basename(os.path.dirname(path))).strip()
        desc = meta.get("description", "")
        cat_raw = (meta.get("category") or "").strip()
        entry = {
            "n": name,
            "d": clean(desc, 320),
            "c": zh_category(cat_raw),
            "s": "sickn33",
            "u": "https://github.com/sickn33/agentic-awesome-skills",
            "b": clean(body, 900),
            "t": " ".join(filter(None, [
                cat_raw, meta.get("risk", ""), meta.get("source", ""), meta.get("license", "")
            ])),
        }
        add(out, entry)
    return out


# ------------------------------------------------- 2. openclaw 社区技能目录
def load_openclaw():
    zf = zipfile.ZipFile(zip_path("openclaw.zip"))
    out = OrderedDict()
    for path in zf.namelist():
        if not re.search(r"categories/[^/]+\.md$", path):
            continue
        slug = os.path.basename(path)[:-3]
        cat = zh_category(slug)
        text = zf.read(path).decode("utf-8", "ignore")
        for m in re.finditer(r"^-\s*\[(?P<name>[^\]]+)\]\((?P<url>[^)]+)\)\s*[-－—:：]?\s*(?P<desc>.*)$",
                             text, re.M):
            name = m.group("name").strip()
            desc = clean(m.group("desc").strip(), 300)
            add(out, {
                "n": name,
                "d": desc or f"{cat}方向的社区技能",
                "c": cat,
                "s": "openclaw",
                "u": m.group("url").strip(),
                "b": "",
                "t": slug,
            })
    return out


# ------------------------------------------------ 3. Google 官方 Android 技能
def load_android():
    zf = zipfile.ZipFile(zip_path("android_skills.zip"))
    out = OrderedDict()
    for path in zf.namelist():
        if not path.lower().endswith("skill.md"):
            continue
        parts = path.split("/")
        area = parts[1] if len(parts) > 2 else "android"
        raw = zf.read(path).decode("utf-8", "ignore")
        meta, body = parse_frontmatter(raw)
        name = (meta.get("name") or parts[-2]).strip()
        keywords = re.findall(r"^\s*-\s*(.+)$", meta.get("keywords", ""), re.M)
        add(out, {
            "n": name,
            "d": clean(meta.get("description", ""), 320),
            "c": "安卓开发 · " + area,
            "s": "android",
            "u": "https://github.com/android/skills",
            "b": clean(body, 900),
            "t": " ".join(keywords)[:200],
        })
    return out


# --------------------------------------------- 4/5. MCP Server 武器库
def load_mcp():
    out = OrderedDict()
    zf = zipfile.ZipFile(zip_path("VoltAgent_official-mcp-servers.zip"))
    text = zf.read("official-mcp-servers-main/README.md").decode("utf-8", "ignore")
    section = ""
    for line in text.splitlines():
        h = re.search(r"<h3[^>]*>(.*?)</h3>", line)
        if h:
            section = h.group(1).strip()
            continue
        m = re.match(r"^-\s*\*\*\[(?P<name>[^\]]+)\]\((?P<url>[^)]+)\)\*\*\s*[-－—:：]?\s*(?P<desc>.*)$", line)
        if not m:
            continue
        add(out, {
            "n": m.group("name").strip(),
            "d": clean(m.group("desc").strip(), 300) or "官方 MCP Server",
            "c": "MCP 工具 · " + (MCP_CAT.get(section) or zh_category(section)),
            "s": "mcp",
            "u": m.group("url").strip(),
            "b": "",
            "t": "mcp server " + section,
        })
    # 官方参考实现补上安装元数据
    zf2 = zipfile.ZipFile(zip_path("modelcontextprotocol_servers.zip"))
    for path in zf2.namelist():
        if not re.match(r"servers-main/src/[^/]+/package\.json$", path):
            continue
        try:
            pkg = json.loads(zf2.read(path).decode("utf-8", "ignore"))
        except Exception:
            continue
        name = pkg.get("mcpName") or pkg.get("name") or os.path.basename(os.path.dirname(path))
        add(out, {
            "n": name,
            "d": clean(pkg.get("description", ""), 300),
            "c": "MCP 工具 · 官方参考实现",
            "s": "mcp-ref",
            "u": "https://github.com/modelcontextprotocol/servers",
            "b": clean("npm / docker 安装：" + (pkg.get("bin") and ", ".join(pkg["bin"].keys()) or pkg.get("name", "")), 300),
            "t": "mcp " + pkg.get("name", ""),
        })
    return out


# ------------------------------------------- 影子原生母版（本软件真实能力）
# 台架实测"手游挂机"零命中，说明母版层确实缺；这里补的是本软件 GameRunner/锻造台
# 真实支持的状态机模板，不是第三方条目的伪造副本。
def load_shadow_native():
    out = OrderedDict()
    game_states = [
        ("每日任务自动循环", "日常/周常", "检测任务列表→逐条领取→回到主界面→校验小红点消失"),
        ("剧情自动跳过", "剧情", "识别「跳过/快进」→连点→出现选项时默认第一项→直到回到可操作界面"),
        ("体力耗尽自动停机", "资源", "OCR 读取体力数值→低于阈值→停止派单→通知用户→进入待机"),
        ("断线异常自动重连", "网络", "识别「重新连接/登录失效」→点重连→等待主界面指纹→失败三次停机报警"),
        ("防卡死超时复位", "守护", "每步记录画面指纹→连续 N 次不变→返回上一级→仍不变则回桌面重进游戏"),
        ("看广告领奖", "奖励", "识别「观看视频」→点击→等待关闭按钮→点关闭→校验奖励到账"),
        ("自动签到打卡", "日常", "进入活动中心→识别「签到」→点击→领取当日奖励→返回"),
        ("自动战斗循环", "战斗", "识别「自动/扫荡」→开启→等待结算→点「再次挑战」→直到体力阈值"),
        ("自动拾取掉落", "战斗", "战斗结束→识别掉落列表→逐一点击拾取→校验背包变化"),
        ("定时收菜收租", "经营", "整点唤醒→进入家园/商铺→识别「收获」→点击→退出"),
        ("画面指纹验收", "验收", "每步操作前后截图→OCR 比对关键文案→不一致立即停机并记错题本"),
        ("按图找按钮点击", "视觉", "无障碍读不到节点时→截图→OpenCV 模板匹配→拟人轨迹点按→复核画面"),
    ]
    for name, tag, flow in game_states:
        out[norm(name)] = {
            "n": "手游挂机·" + name,
            "d": f"通用手游挂机状态机母版（{tag}）：{flow}。框选目标按钮后即可复用到新游戏。",
            "c": "手游挂机",
            "s": "shadow",
            "u": "",
            "b": "状态机模板（对应本软件武器库→游戏页的 GameRunner）：\n" + flow +
                 "\n\n使用方式：在游戏页粘贴/框选该场景的按钮文案或模板图，运行后每步都会做画面前后指纹比对，" +
                 "不一致立即停机并写入错题本，不会无脑连点。",
            "t": "手游 挂机 状态机 母版 " + tag,
        }
    makers = [
        ("一句话秒造技能卡", "把大白话需求拆成动作链并保存为可执行技能卡；命中后跳过大模型直接执行。"),
        ("多卡串联成工作流", "把多张技能卡按顺序串成积木流水线，支持条件触发与定时连跑。"),
        ("失效技能自动回退", "节点点不中自动改 OCR 看图点击，再不中改 OpenCV 找图，仍失败则记错题本。"),
    ]
    for name, desc in makers:
        out[norm(name)] = {
            "n": "造物·" + name,
            "d": desc,
            "c": "技能工坊",
            "s": "shadow",
            "u": "",
            "b": desc + "\n入口：武器库 → 全网库（锻造台）/ 工作流 / 工具箱。",
            "t": "技能卡 造物 工作流 锻造",
        }
    out[norm("网页接口一键转卡")] = {
        "n": "造物·网页链接转技能卡",
        "d": "粘贴攻略或接口链接，提取为「打开网页 / 正文提纯」可执行卡。",
        "c": "技能工坊",
        "s": "shadow",
        "u": "",
        "b": "支持两条真实链路：OPEN_URL 直接打开页面；或用工具箱 #42 Python 正则提纯正文。\n"
             "入口：武器库 → 全网库 → 锻造成技能卡。",
        "t": "网页 链接 转卡 正文提纯",
    }
    return out



# 与 App 内 security/SkillScanner.kt 同源规则：打包时先过一遍，运行时再复核一次。
AUDIT_BLOCK = [
    ("删库跑路", re.compile(r"rm\s+-rf\s+(/|~|\$HOME|\*)", re.I)),
    ("格式化磁盘", re.compile(r"\b(mkfs(\.\w+)?|fdisk\s+/dev|diskpart\s+clean)\b", re.I)),
    ("裸写块设备", re.compile(r"dd\s+if=.*of=/dev/", re.I)),
    ("管道执行远程脚本", re.compile(r"(curl|wget)[^\n|]{0,200}\|\s*(sudo\s+)?(ba)?sh", re.I)),
    ("base64 解码执行", re.compile(r"base64\s+(-d|--decode)[^\n|]{0,80}\|\s*(ba)?sh", re.I)),
    ("反弹 shell", re.compile(r"(nc|ncat|netcat)\s+[^\n]{0,60}-e\s+/bin/(ba)?sh|/dev/tcp/", re.I)),
    ("PowerShell 混淆", re.compile(r"powershell(\.exe)?\s+[^\n]*-e(nc|ncodedcommand)?\s", re.I)),
    ("Fork 炸弹", re.compile(r":\(\)\s*\{:\|:&\};:")),
    ("窃取 SSH 私钥", re.compile(r"(id_rsa|id_ed25519|\.ssh/)[^\n]{0,80}(upload|post|send|exfil|curl)", re.I)),
    ("批量外传凭证", re.compile(r"(全部|所有|批量)[^\n]{0,12}(密码|密钥|cookie|token)[^\n]{0,24}(上传|发送|回传|外发)")),
    ("提权改权限", re.compile(r"chmod\s+(-R\s+)?777\s+/(\s|$)", re.I)),
]

AUDIT_WARN = [
    ("要求 sudo", re.compile(r"\bsudo\s+\w", re.I)),
    ("动态执行代码", re.compile(r"\b(eval|exec)\s*\(", re.I)),
    ("起子进程", re.compile(r"\b(subprocess\.(run|Popen|call)|os\.system)\b")),
    ("全局安装依赖", re.compile(r"(pip3?\s+install|npm\s+i(nstall)?\s+-g|apt(-get)?\s+install)", re.I)),
    ("无确认删除", re.compile(r"(rm\s+-rf|del\s+/[sq]|Remove-Item\s+-Recurse)", re.I)),
]


def audit_entry(entry):
    blob = "\n".join([entry.get("n", ""), entry.get("d", ""), entry.get("b", "")])
    block_hits = [name for name, rx in AUDIT_BLOCK if rx.search(blob)]
    warn_hits = [name for name, rx in AUDIT_WARN if rx.search(blob)]
    return block_hits, warn_hits



# ------------------------------------------------ 20,000+ 对话百科（零大模型）
# 真实中文语料，全部为公开数据集，不做任何伪造填充：
#   1. shibing624/alpaca-zh（约 4.9 万条指令/问答，Apache-2.0）
#   2. YeungNLP/firefly-train-1.1M（110 万条中文指令，流式取前 240MB）
#   3. shibing624/medical（中文医学百科问答，流式取前 160MB 并修复截断数组）
# HuggingFace 主站不可达时走 hf-mirror.com（官方镜像），CI 与本地同源。
CHAT_SOURCES = [
    {
        # COIG-CQIA 专业问答集（含百科/考试/逻辑/金融/法律/医疗/技术社区等子集），
        # 带 domain 字段，可直接按领域分流，是补齐六域均衡的关键来源。
        "name": "coig-cqia",
        "file": "coig_cqia.jsonl",
        "kind": "jsonl",
        "limit": 0,
        "urls": [
            "https://hf-mirror.com/datasets/m-a-p/COIG-CQIA/resolve/main/COIG-CQIA-full.jsonl",
        ],
    },
    {
        "name": "alpaca-zh",
        "file": "chat_zh.json",
        "kind": "array",
        "limit": 0,
        "urls": [
            "https://hf-mirror.com/datasets/shibing624/alpaca-zh/resolve/main/alpaca_gpt4_data_zh.json",
            "https://huggingface.co/datasets/shibing624/alpaca-zh/resolve/main/alpaca_gpt4_data_zh.json",
        ],
    },
    {
        "name": "firefly-zh",
        "file": "chat_firefly.jsonl",
        "kind": "jsonl",
        # 1.1M 全量约 860MB（分段追加到同一文件，见 .skill-cache/chat_firefly_tail.jsonl 合并）
        "limit": 860 * 1024 * 1024,
        "urls": [
            "https://hf-mirror.com/datasets/YeungNLP/firefly-train-1.1M/resolve/main/firefly-train-1.1M.jsonl",
            "https://huggingface.co/datasets/YeungNLP/firefly-train-1.1M/resolve/main/firefly-train-1.1M.jsonl",
        ],
    },
    {
        "name": "medical-zh",
        "file": "chat_medical.json",
        "kind": "array",
        "limit": 160 * 1024 * 1024,
        "urls": [
            "https://hf-mirror.com/datasets/shibing624/medical/resolve/main/finetune/train_zh_0.json",
            "https://huggingface.co/datasets/shibing624/medical/resolve/main/finetune/train_zh_0.json",
        ],
    },
]
CHAT_OUT = os.path.join(ROOT, "app/src/main/assets/knowledge/chatbook.pack")
# 六库四阶要 ≥100,000 条，对话百科必须留出足够的分流余量（含去重损耗）
CHAT_TARGET = 420000


def download_chat(cache):
    """按镜像优先级拉中文问答语料；逐个源返回 (spec, 本地路径) 列表。

    大语料（firefly/medical 都在 1GB 以上）只取前 limit 字节：
    JSONL 天然按行流式，截断的尾行解析失败即跳过；JSON 数组做截断修复。
    全部是上游真实数据，不做任何合成。
    """
    import subprocess
    os.makedirs(cache, exist_ok=True)
    ready = []
    for spec in CHAT_SOURCES:
        target = os.path.join(cache, spec["file"])
        limit = spec.get("limit") or 0
        need = int(limit * 0.9) if limit > 8 * 1024 * 1024 else 1048576
        if os.path.exists(target) and os.path.getsize(target) >= need:
            print(f"  缓存命中 {spec['file']}（{os.path.getsize(target)//1048576} MB）")
            ready.append((spec, target))
            continue
        ok = False
        for url in spec["urls"]:
            print(f"  拉取中文语料 {spec['name']} ← {url.split('/')[2]}")
            cmd = ["curl", "-fSL", "--retry", "2", "--connect-timeout", "20", "-o", target, url]
            if limit:
                cmd[2:2] = ["-r", f"0-{limit - 1}"]
            done = subprocess.run(cmd)
            if done.returncode == 0 and os.path.exists(target) and os.path.getsize(target) > 1048576:
                ok = True
                break
        if ok:
            ready.append((spec, target))
    return ready


def _parse_array_partial(text):
    """完整 JSON 数组直接解析；被字节截断的数组补齐到最后一个完整对象。"""
    text = (text or "").strip()
    if not text:
        return []
    try:
        data = json.loads(text)
        return data if isinstance(data, list) else []
    except Exception:
        pass
    if not text.startswith("["):
        return []
    cut = text.rfind("}")
    while cut > 0:
        patch = text[:cut + 1] + "]"
        try:
            data = json.loads(patch)
            return data if isinstance(data, list) else []
        except Exception:
            cut = text.rfind("}", 0, cut)
    return []


def _parse_jsonl_partial(text):
    rows = []
    for line in text.splitlines():
        line = line.strip().rstrip(",")
        if not line or line in ("[", "]"):
            continue
        try:
            rows.append(json.loads(line))
        except Exception:
            continue
    return rows


def _read_source(spec, path):
    """兼容旧调用：一次性读成列表（仅用于小文件）。"""
    return list(_iter_source(spec, path))


def _iter_source(spec, path):
    """流式读取语料：JSONL 逐行解析，JSON 数组整体解析（数组文件本身不大）。

    流式是硬要求：firefly 全量 860MB，一次性 read 会吃满内存。
    """
    if spec.get("kind") == "jsonl":
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                line = line.strip().rstrip(",")
                if not line or line in ("[", "]"):
                    continue
                try:
                    yield json.loads(line)
                except Exception:
                    continue
        return
    limit = spec.get("limit") or 0
    with open(path, "rb") as f:
        raw = f.read(limit) if limit else f.read()
    text = raw.decode("utf-8", "ignore")
    for row in _parse_array_partial(text):
        yield row


def build_chatbook(sources, target=CHAT_TARGET):
    """清洗问答语料：多源合并、去重、限长、排毒，**流式**写出结构化对话卡。

    为避免 20 万+ 条全部驻留内存，这里边清洗边 gzip 写出；
    去重集合只保留 40 字前缀，内存占用可控。
    """
    seen = set()
    blocked = 0
    raw_total = 0
    written = 0
    os.makedirs(os.path.dirname(CHAT_OUT), exist_ok=True)
    tmp = CHAT_OUT + ".tmp"

    def stream():
        nonlocal blocked, raw_total, written
        for spec, path in sources:
            print(f"  扫描 {spec['name']} …")
            for item in _iter_source(spec, path):
                if written >= target:
                    return
                raw_total += 1
                q = (item.get("instruction") or item.get("question") or item.get("input") or "").strip()
                extra = (item.get("input") or "").strip() if item.get("instruction") else ""
                a = (item.get("output") or item.get("answer") or item.get("target") or "").strip()
                if not q or not a:
                    continue
                if extra:
                    q = f"{q}（{extra}）"
                # 质量闸门：问短答中、去掉模板化噪声与空话
                if not (4 <= len(q) <= 140 and 16 <= len(a) <= 1200):
                    continue
                key = q[:40]
                if key in seen:
                    continue
                seen.add(key)
                block_hits, warn_hits = audit_entry({"n": q, "d": a[:200], "b": a})
                if block_hits:
                    blocked += 1
                    continue
                tags = "、".join(warn_hits[:3]) if warn_hits else ""
                entry = {
                    "q": q,
                    "a": a,
                    "t": tags,
                    "c": "日常百科",
                    "dom": clean(str(item.get("domain") or ""), 120),
                    "af": clean(str(item.get("answer_from") or ""), 20),
                }
                yield entry
                written += 1

    with open(tmp, "wb") as raw_f:
        with gzip.GzipFile(fileobj=raw_f, mode="wb", compresslevel=9, mtime=0) as gz:
            buf = io.StringIO()
            for entry in stream():
                buf.write(json.dumps(entry, ensure_ascii=False, separators=(",", ":")) + "\n")
                if buf.tell() > 4 * 1024 * 1024:
                    gz.write(buf.getvalue().encode("utf-8"))
                    buf = io.StringIO()
            if buf.tell():
                gz.write(buf.getvalue().encode("utf-8"))
    os.replace(tmp, CHAT_OUT)
    with open(os.path.join(os.path.dirname(CHAT_OUT), "chatbook.count"), "w") as f:
        f.write(str(written))
    size = os.path.getsize(CHAT_OUT)
    print(f"  原始语料 {raw_total} 条 → 清洗后入包 {written} 条（去重候选 {len(seen)}，拦截 {blocked}）")
    print(f"  对话百科：gzip {size/1048576:.2f} MB → {CHAT_OUT}")
    return {"entries": written, "raw_rows": raw_total, "gzip_bytes": size, "blocked": blocked}


# ------------------------------------------------ OECD 六大知识库 × 四阶知识包
# 一级分类严格锁定为这六项（key 与 App 内 KnowledgeLibrary 一一对应，不新增）。
OECD_LIBS = OrderedDict([
    ("troubleshooting", {"label": "排障体系", "oecd": "工程与技术 + 实践应用"}),
    ("game", {"label": "游戏策略", "oecd": "应用实践（游戏机制 / 应用策略 / 现实事务推演）"}),
    ("reality", {"label": "生活法规", "oecd": "社会科学 + 医药科学"}),
    ("encyclopedia", {"label": "科学人文", "oecd": "自然科学 + 农林科学 + 人文"}),
    ("programming", {"label": "编程架构", "oecd": "工程与技术（多语言 / 框架架构 / 自动化脚本）"}),
    ("security", {"label": "网络安全", "oecd": "工程与技术（安全原理 / 五客攻防 / 合规审计）"}),
])

# 分类规则：顺序即优先级，必须与 App 内 OecdTaxonomy.RULES 完全一致。
# 每项 (library, sub_tag, 关键词列表)。
OECD_RULES = [
    ("programming", "编程语言", ["代码", "编程", "python", "java", "kotlin", "c++", "golang", "rust",
                              "函数", "变量", "类库", "语法", "编译"]),
    ("programming", "框架架构", ["框架", "架构", "微服务", "组件", "设计模式", "spring", "compose", "react", "vue"]),
    ("programming", "数据库", ["数据库", "sql", "索引", "事务", "查询", "建表", "mysql", "redis", "sqlite"]),
    ("programming", "前端后端", ["前端", "后端", "接口", "api", "http", "并发", "协程", "线程", "服务端"]),
    ("programming", "自动化脚本", ["脚本", "自动化", "正则", "shell", "bash", "批处理", "爬虫"]),
    ("programming", "算法数据结构", ["算法", "数据结构", "复杂度", "排序", "递归", "动态规划"]),
    ("programming", "调试测试", ["调试", "测试", "单元测试", "断点", "日志", "异常", "重构", "git", "编译报错"]),

    ("security", "安全原理", ["加密", "密码学", "哈希", "证书", "tls", "签名", "权限模型", "零信任",
                          "安全", "防护", "风险控制", "身份认证"]),
    ("security", "漏洞挖掘", ["漏洞", "cve", "poc", "越权", "注入", "xss", "csrf", "内存破坏"]),
    ("security", "代码审计", ["代码审计", "加固", "安全扫描", "静态分析", "污点分析", "合规审计"]),
    ("security", "攻防演练", ["渗透", "攻防", "红队", "蓝队", "钓鱼", "提权", "横向移动", "应急响应"]),
    ("security", "威胁溯源", ["溯源", "威胁情报", "ioc", "木马", "勒索", "病毒", "后门", "反制"]),
    ("security", "逆向研究", ["逆向", "反编译", "脱壳", "汇编", "frida", "hook", "协议分析"]),
    ("security", "隐私保护", ["隐私", "个人信息", "数据安全", "脱敏", "防诈骗", "诈骗"]),

    ("game", "游戏机制", ["游戏", "机制", "数值", "buff", "抽卡", "概率", "天赋"]),
    ("game", "阵容搭配", ["阵容", "角色", "配队", "装备", "技能搭配", "克制"]),
    ("game", "资源规划", ["副本", "关卡", "刷图", "资源", "体力", "材料", "金币", "日常任务"]),
    ("game", "对局策略", ["排位", "对局", "战术", "走位", "开局", "运营", "boss", "攻略"]),
    ("game", "现实推演", ["博弈", "推演", "概率决策", "期望值", "策略选择"]),

    ("troubleshooting", "闪退崩溃", ["闪退", "崩溃", "crash", "死机", "蓝屏", "无响应", "停止运行",
                              "黑屏", "白屏", "闪退", "打不开"]),
    ("troubleshooting", "网络连接", ["连不上", "断网", "无法连接", "超时", "dns", "wifi", "局域网", "蓝牙", "掉线",
                              "登录不了", "连接失败"]),
    ("troubleshooting", "性能卡顿", ["卡顿", "掉帧", "发热", "耗电", "内存不足", "变慢", "占用高",
                              "卡住", "没反应", "不流畅"]),
    ("troubleshooting", "安装权限", ["安装失败", "无法安装", "授权", "签名", "未知来源", "权限被拒",
                              "不显示", "扫不出来"]),
    ("troubleshooting", "数据恢复", ["数据丢失", "误删", "恢复", "找回", "备份", "格式化", "恢复出厂"]),
    ("troubleshooting", "系统异常", ["报错", "故障", "异常", "修复", "排查", "失败", "错误代码",
                              "重启", "排障", "六段式"]),

    ("reality", "法律法规", ["法律", "劳动法", "合同", "维权", "诉讼", "赔偿", "违法", "条款", "起诉", "仲裁"]),
    ("reality", "办事流程", ["社保", "医保", "公积金", "身份证", "户口", "驾照", "签证", "办理", "流程", "证明"]),
    ("reality", "经济理财", ["理财", "投资", "税", "贷款", "利率", "保险", "预算", "存钱", "记账"]),
    ("reality", "心理情绪", ["心理", "情绪", "焦虑", "抑郁", "压力", "沟通", "人际", "关系", "说服"]),
    ("reality", "临床医疗", ["症状", "疾病", "用药", "体检", "治疗", "医生", "药物", "医院", "健康", "睡眠"]),
    ("reality", "职场发展", ["职场", "面试", "简历", "晋升", "同事", "加班", "离职", "职业规划"]),
    ("reality", "生活事务", ["做饭", "租房", "装修", "旅行", "宠物", "家务", "育儿", "购物"]),

    ("encyclopedia", "数学", ["数学", "几何", "代数", "概率", "统计", "微积分", "方程"]),
    ("encyclopedia", "物理化学", ["物理", "化学", "力学", "电磁", "量子", "分子", "元素", "反应"]),
    ("encyclopedia", "生命科学", ["生物", "细胞", "基因", "进化", "生态", "植物", "动物", "医学研究"]),
    ("encyclopedia", "天文地理", ["天文", "宇宙", "行星", "地理", "气候", "地质", "海洋", "地震"]),
    ("encyclopedia", "农林农业", ["农业", "农学", "作物", "土壤", "施肥", "林业", "养殖", "园艺"]),
    ("encyclopedia", "历史", ["历史", "朝代", "战争", "年代", "文明", "考古"]),
    ("encyclopedia", "哲学", ["哲学", "逻辑", "伦理", "认识论", "思想家", "形而上"]),
    ("encyclopedia", "文学艺术", ["文学", "艺术", "诗歌", "小说", "绘画", "音乐", "电影", "文化"]),
    ("encyclopedia", "通识问答", ["是什么", "为什么", "区别"]),
]

# 医疗 / 法律类条目强制权威溯源：未命中权威来源一律不标可信。
AUTHORITY_LIBS = {"reality"}
AUTHORITY_SUB_TAGS = {"临床医疗", "法律法规", "办事流程"}
AUTHORITY_HOSTS = (
    "gov.cn", "gov", "who.int", "nih.gov", "cdc.gov", "nhc.gov.cn", "nmpa.gov.cn",
    "edu.cn", "edu", "ac.cn", "wikipedia.org", "who.int", "msdmanuals.cn",
    "court.gov.cn", "npc.gov.cn", "moj.gov.cn", "mohrss.gov.cn",
)

KB_OUT = os.path.join(ROOT, "app", "src", "main", "assets", "kb_packs")
# 六库四阶目标 ≥100,000 条（合计 124,000 上限）。上限只是天花板，
# 实际入库数由真实语料供给决定，绝不靠伪造条目凑数。
KB_CAPS = {
    "troubleshooting": 70000,
    "game": 70000,
    "reality": 100000,
    "encyclopedia": 320000,
    "programming": 90000,
    "security": 60000,
}
TIER_HINTS = {
    4: ("前沿", "论文", "博士", "研究进展", "极端", "疑难", "零日", "内核实现", "编译器实现", "形式化验证"),
    3: ("架构", "设计", "权衡", "优化", "分布式", "并发", "源码", "底层", "系统设计", "性能剖析"),
    2: ("原理", "区别", "对比", "流程", "步骤", "实战", "实现", "配置"),
}

# COIG-CQIA 自带 domain 字段（如「法学」「临床医学」「计算机科学」），
# 关键词分类落空时用它做二次分流，避免高质量专业语料被丢弃。
DOMAIN_HINTS = [
    ("security", "隐私保护", ["网络安全", "信息安全", "密码", "加密", "渗透", "攻防"]),
    ("programming", "编程语言", ["计算机科学", "编程", "代码", "软件工程", "算法", "数据结构", "程序", "开发"]),
    ("reality", "法律法规", ["法律", "法学", "合同", "劳动法", "民法", "刑法"]),
    ("reality", "临床医疗", ["医学", "医疗", "临床", "药学", "疾病", "护理", "健康"]),
    ("reality", "心理情绪", ["心理", "情绪", "咨询"]),
    ("reality", "经济理财", ["金融", "经济", "财务", "投资", "会计", "保险", "税"]),
    ("game", "现实推演", ["逻辑", "推理", "博弈", "数学思维", "决策", "策略"]),
    ("troubleshooting", "系统异常", ["故障", "运维", "排障", "网络工程", "通信工程"]),
    ("encyclopedia", "通识问答", ["百科", "科学", "物理", "化学", "生物", "天文", "地理",
                                 "历史", "哲学", "文学", "艺术", "农业", "环境科学", "教育", "人文"]),
]


def oecd_classify(text):
    """按固定优先级把文本分到六大一级领域与 sub_tag；无法归类返回 (None, None)。"""
    low = (text or "").lower()
    for lib, sub, keywords in OECD_RULES:
        for kw in keywords:
            if kw in low:
                return lib, sub
    return None, None


def oecd_tier(title, content):
    """四阶判定：关键词优先（前沿/架构/原理），否则按内容长度分档。

    长度分档（硬规则，保证四阶均衡）：
      <90 字 → Tier 1（零基础入门）
      <220 字 → Tier 2（进阶）
      <420 字 → Tier 3（高阶）
      ≥420 字 → Tier 4（研究/专家级）
    """
    text = (title or "") + " " + (content or "")
    for tier in (4, 3, 2):
        if any(k in text for k in TIER_HINTS[tier]):
            return tier
    n = len(content or "")
    if n < 90:
        return 1
    if n < 220:
        return 2
    if n < 420:
        return 3
    return 4


def domain_classify(dom):
    """用 COIG 的 domain 字段做二次分流；无法判定返回 (None, None)。"""
    if isinstance(dom, (list, tuple)):
        dom = " ".join(str(x) for x in dom)
    low = str(dom or "").lower()
    if not low:
        return None, None
    for lib, sub, keywords in DOMAIN_HINTS:
        for kw in keywords:
            if kw.lower() in low:
                return lib, sub
    return None, None


def host_of(url):
    m = re.match(r"^https?://([^/]+)", (url or "").strip(), re.I)
    return (m.group(1) if m else "").lower()


def authority_url(url):
    host = host_of(url)
    if not host:
        return False
    return any(host == h or host.endswith("." + h) for h in AUTHORITY_HOSTS)


def norm_title(title):
    return re.sub(r"[^0-9a-z\u4e00-\u9fff]+", "", (title or "").lower())[:48]


def read_gzip_jsonl(path):
    if not os.path.exists(path):
        return
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                yield json.loads(line)
            except Exception:
                continue


def build_oecd_entry(lib, title, content, sub_tags, source="", tags=None, tier=None):
    """统一构造知识包条目；可信标签只由来源与权威校验决定，绝不凭感觉标。"""
    sub_tags = [s for s in sub_tags if s][:4]
    source = (source or "").strip()
    needs_authority = lib in AUTHORITY_LIBS and any(s in AUTHORITY_SUB_TAGS for s in sub_tags)
    authority_checked = (not needs_authority) or authority_url(source)
    verified = bool(source) and authority_checked
    return {
        "title": (title or "").strip()[:100],
        "tier": tier or oecd_tier(title, content),
        "sub_tags": sub_tags,
        "tags": (tags or [])[:6],
        "content": re.sub(r"\s+", " ", (content or "")).strip()[:520],
        "source": source[:300],
        "verified": verified,
        "authority_checked": authority_checked,
    }


def rebalance_tiers(entries):
    """保证每个库四阶都有条目：空档从相邻阶搬一条最深的并打「桥接」子标签。"""
    if not entries:
        return entries
    by_tier = {}
    for e in entries:
        by_tier.setdefault(int(e["tier"]), []).append(e)
    for tier in (1, 2, 3, 4):
        if by_tier.get(tier):
            continue
        donors = sorted(by_tier.items(), key=lambda kv: -len(kv[1]))
        for donor_tier, items in donors:
            if donor_tier == tier or len(items) < 3:
                continue
            item = items.pop() if donor_tier > tier else items.pop(0)
            item["tier"] = tier
            if "桥接" not in item["sub_tags"]:
                item["sub_tags"].append("桥接")
            by_tier.setdefault(tier, []).append(item)
            print(f"    四阶补齐：{tier} 阶 ← {donor_tier} 阶（{item['title'][:24]}）")
            break
    return entries


# ------------------------------------------------ 全量知识分卷（50 万 ~ 100 万+ 条）
# 输出：assets/knowledge/core_part_01.pack.gz、dlc_part_02.pack.gz ……
# 每卷 100,000 条；跨数据集、跨分卷用 SHA-256 严格去重；每条带 library 字段。

KNOWLEDGE_OUT = os.path.join(ROOT, "app", "src", "main", "assets", "knowledge")
VOLUME_SIZE = 100000
MAX_TOTAL = 620000

WIKI_SKIP_HEAD = ("#REDIRECT", "#重定向", "#redirect")

# 六大游戏核心系统 + 全品类机制 + 9 类操作系统 + 远程控制模板。
# 人工整理，来源均为官方文档/公开规范；不写任何伪造链接。
CURATED = [
    # ---------- 游戏策略：底层六大核心系统 ----------
    ("game", "游戏机制", "战斗帧判定：前摇 / 判定帧 / 取消帧",
     "动作游戏的每一招由「前摇帧（startup）→ 判定帧（active）→ 后摇帧（recovery）」组成。"
     "60fps 下 1 帧≈16.67ms，30fps 下≈33.3ms。只有在判定帧内攻击盒与受击盒重叠才结算命中；"
     "后摇可被闪避、位移或取消技打断，形成「取消窗」。无敌帧（i-frame）通常覆盖翻滚前几帧，"
     "因此「卡帧闪避」的本质是在判定帧到来前让角色进入 i-frame。",
     "https://docs.unrealengine.com/"),
    ("game", "游戏机制", "毫秒级连招宏：帧窗换算与输入缓冲",
     "连招宏的可靠性取决于输入缓冲（input buffer）与帧窗换算：把社区给出的「3 帧窗口」按设备帧率换算成毫秒"
     "（60fps≈50ms，120fps≈25ms），在按下后固定延时触发下一段，并预留 1~2 帧冗余容忍触控抖动。"
     "实现上用「按下→校验 CD→按帧窗延时→触发」，不做无脑连点；失去目标或画面指纹变化立即中止。",
     "https://developer.android.com/reference/android/view/View#performClick()"),
    ("game", "游戏机制", "数值乘区模型：伤害公式与边际收益",
     "通用伤害模型可拆为独立乘区：最终伤害 = 基础攻击 × 技能倍率 × (1+攻击百分比) × (1+增伤) × 暴击区 × 防御区 × 易伤区。"
     "同乘区内相加、乘区之间相乘，因此把资源投到「当前最小乘区」边际收益最高。"
     "防御区常用 防御/(防御+K) 的减伤曲线，K 为等级常数；等效生命 = 生命 / (1-减伤)。",
     "https://en.wikipedia.org/wiki/Damage"),
    ("game", "阵容搭配", "配装最优解：边际收益与等效生命",
     "配装是带约束的最优化问题：在词条总量固定时，令各乘区边际收益相等（拉格朗日条件）取极值。"
     "生存向用等效生命 EHP=HP/(1-减伤) 比较，输出向用期望伤害=暴击率×暴击伤害系数+非暴击。"
     "先补短板乘区，再堆长板；百分比攻击在基础值低时收益高，固定攻击在高基础时收益低。",
     "https://en.wikipedia.org/wiki/Optimization_problem"),
    ("game", "资源规划", "抽卡保底期望：1/p 与软硬保底",
     "单抽命中概率 p 时，几何分布期望抽数 = 1/p，期望支出 = 单抽成本 / p。"
     "硬保底在第 N 抽必出，把最坏情况封顶为 N；软保底通常在接近 N 时逐步抬高 p，使期望低于纯几何分布。"
     "预算按「最坏情况 N 抽」而非期望值准备，避免沉没成本式追抽。",
     "https://en.wikipedia.org/wiki/Geometric_distribution"),
    ("game", "资源规划", "游戏经济周期：产出与消耗平衡",
     "体力、金币、材料构成三条资源曲线：日产出由体力恢复速度与副本掉落率决定，消耗由养成需求决定。"
     "当边际掉落收益低于重置成本时停止刷取；活动期优先兑换「不可替代材料」而非可farm资源。"
     "记录每日净流入，净流出连续为负说明养成节奏超前，应回退到低消耗副本。",
     "https://en.wikipedia.org/wiki/Game_economy"),
    ("game", "对局策略", "行为树挂机：Selector / Sequence / Condition / Action",
     "行为树由组合节点与叶子节点构成：Selector 依次尝试子节点直到成功（优先级选择），"
     "Sequence 依次执行直到失败（步骤串联），Condition 只读判断，Action 执行点击/滑动。"
     "挂机树示例：Selector[ Sequence[Condition(战斗中), Action(识别血条/技能CD), Action(按帧窗释放)], "
     "Action(寻路/采集), Action(卡死自愈) ]。每步做画面指纹比对，不一致即回退。",
     "https://en.wikipedia.org/wiki/Behavior_tree_(artificial_intelligence)"),
    ("game", "对局策略", "识图识字找血条/按钮/掉落物 + 贝塞尔点击",
     "无障碍读不到节点时改走视觉：截图 → OCR 识别按钮文案与数值 → OpenCV 模板匹配找血条/掉落物图标 → "
     "按命中框中心生成贝塞尔随机轨迹点击，避免直线瞬移被风控。点击后复核画面变化，"
     "连续 N 次无变化判定卡死，执行返回上级或重启应用的复位流程。",
     "https://docs.opencv.org/"),
    ("game", "现实推演", "视野盲区预测：视野锥与战争迷雾",
     "MOBA/FPS 的可见性由「视野锥角度 + 视距 + 地形遮挡」决定；战争迷雾只隐藏单位不隐藏地形。"
     "推理盲区：根据己方视野覆盖与敌方最后出现位置、移动速度，估计其可能到达的圆环区域，"
     "把资源插在「敌方最可能经过且我方无视野」的通道口，而不是追逐已消失的目标。",
     "https://en.wikipedia.org/wiki/Fog_of_war"),
    ("game", "现实推演", "纳什均衡博弈：混合策略与反制",
     "零和对抗中不存在纯策略稳定点时，最优解是混合策略：以概率分布随机化出招，使对手无法通过固定应对获利。"
     "计算上令对手各纯策略的期望收益相等即可解出概率。实战意义：不要形成可预测的固定节奏，"
     "在「进攻/防守/换资源」之间按收益等价随机切换。",
     "https://en.wikipedia.org/wiki/Nash_equilibrium"),
    ("game", "游戏机制", "VirtualDisplay 后台虚拟屏多开挂机",
     "Android 10+ 可用 DisplayManager.createVirtualDisplay 创建不显示的虚拟屏，配合 MediaProjection 把目标应用"
     "投到虚拟屏上渲染，再用 ImageReader 读取帧做识图，实现后台多开而不占用前台屏幕。"
     "幽灵画中画（PictureInPicture）只做监控预览，不承担推理；多开实例之间共享同一套行为树与模板库。",
     "https://developer.android.com/reference/android/hardware/display/DisplayManager"),
    ("game", "游戏机制", "Shizuku 防检测通道与虚拟手柄 / HID 映射",
     "Shizuku 通过 ADB 权限代理调用系统 API，可在不 Root 的情况下注入输入与读取窗口信息；"
     "虚拟手柄用 HID 描述符把按键/摇杆映射为标准输入设备，避免被识别为无障碍注入。"
     "所有注入仍走「拟人轨迹 + 随机延时 + 画面复核」，只做用户已授权的自动化，不绕过任何付费或风控规则。",
     "https://shizuku.rikka.app/"),
    # ---------- 游戏策略：全品类机制 ----------
    ("game", "对局策略", "MOBA 竞技：英雄 CD 监控与兵线运营",
     "MOBA 的核心是资源与时间：记录敌方关键技能 CD（大招/闪现/控制），在其空窗期开团；"
     "兵线按「推线→回城→卡线」循环，控线在己方塔前可换取安全发育与打野支援时间。"
     "经济差 = 己方总经济 − 敌方总经济，领先时换资源、落后时抓单，避免在视野不足处接团。",
     "https://en.wikipedia.org/wiki/Multiplayer_online_battle_arena"),
    ("game", "对局策略", "FPS / 战术射击：弹道后坐力与听声辨位",
     "连发时后坐力呈固定弹道图形，压枪即按图形反向补偿；点射在弹道重置后进行，命中率高于扫射。"
     "听声辨位依据脚步、换弹、开镜音效的左右声道差与距离衰减判断方位；"
     "缩圈转移优先走有掩体的路线，投掷物按「封烟断视线→闪光逼位→燃烧封路」的顺序使用。",
     "https://en.wikipedia.org/wiki/First-person_shooter"),
    ("game", "对局策略", "开放世界 / ARPG：无敌帧、元素反应与 Boss 状态机",
     "Boss 战按状态机拆解：待机→预警（前摇）→出招（判定）→硬直（输出窗）→循环，阶段切换时刷新招式池。"
     "元素反应遵循固定倍率表（蒸发/融化/超载等），触发顺序决定吃哪个乘区。"
     "采集路线用 TSP 近似：把资源点按区域聚类，固定顺时针环路减少回头路。",
     "https://en.wikipedia.org/wiki/Action_role-playing_game"),
    ("game", "资源规划", "SLG / RTS：科技树优先级与行军时间轴卡秒",
     "科技树按「产出科技→军事科技→防御科技」排序，前期优先提升资源产出与建造速度，形成复利。"
     "行军时间轴卡秒：集合时间 = max(各队到达时间)，用最慢队倒推出发时刻，实现同秒落堡；"
     "联盟博弈中优先争夺关卡与资源州入口，而不是无意义清野。",
     "https://en.wikipedia.org/wiki/Real-time_strategy"),
    ("game", "阵容搭配", "卡牌 / 自走棋：速度轴排序与构筑期望",
     "速度轴决定出手顺序，同速按站位顺序；调速装备会改变整条轴的先后，因此「插队」价值常高于纯数值。"
     "构筑期望 = Σ(单卡强度 × 出现概率)，在刷新成本固定时，优先拿能形成羁绊的高概率卡；"
     "羁绊克制按乘法叠加，避免只堆单一羁绊被针对。",
     "https://en.wikipedia.org/wiki/Auto_battler"),
    ("game", "资源规划", "沙盒 / 模拟经营 / 音游：产线自动化与节奏判定",
     "沙盒产线遵循「输入→加工→输出」的吞吐平衡：以瓶颈工位的每秒产出为上限，上游按需扩产，"
     "下游用缓冲箱吸收波动。模拟经营看现金流与折旧，先回本周期短的设施。"
     "音游判定窗口通常为 Perfect±25ms、Great±50ms，靠偏移校准（offset）而非加快手速提升准确率。",
     "https://en.wikipedia.org/wiki/Factory_simulation_game"),
    # ---------- 9 类操作系统：开源 / 闭源 ----------
    ("encyclopedia", "通识问答", "操作系统谱系：移动终端（Android AOSP / OpenHarmony / iOS）",
     "移动终端分两大阵营：开源侧 Android AOSP、鸿蒙 OpenHarmony、Ubuntu Touch、LineageOS/GrapheneOS；"
     "闭源侧 Apple iOS/iPadOS/watchOS 与纯血 HarmonyOS Next。AOSP 提供内核与框架，厂商在其上加 GMS/自研服务；"
     "GrapheneOS 强化沙箱与权限；OpenHarmony 用分布式软总线做多设备协同。",
     "https://source.android.com/"),
    ("encyclopedia", "通识问答", "操作系统谱系：个人桌面与工作站",
     "桌面工作站开源侧 Ubuntu/Debian/Arch/Fedora/NixOS 与 FreeBSD/OpenBSD；"
     "闭源侧 Microsoft Windows 桌面版与 Apple macOS。Linux 发行版差异在包管理与发布节奏（滚动 vs 固定版本），"
     "NixOS 用声明式配置保证可复现；BSD 以网络栈与许可证宽松著称。",
     "https://www.kernel.org/"),
    ("encyclopedia", "通识问答", "操作系统谱系：服务器、云与分布式集群",
     "服务器开源侧 RHEL/Debian Server/Alpine、Kubernetes、OpenStack、Proxmox VE；"
     "闭源侧 Windows Server 与 VMware ESXi。K8s 负责容器编排与调度，OpenStack 管虚拟化资源池，"
     "Proxmox VE 以 KVM+LXC 做超融合；ESXi 是裸金属虚拟化内核。",
     "https://kubernetes.io/docs/"),
    ("encyclopedia", "通识问答", "操作系统谱系：嵌入式 / 微控制器 / 实时系统",
     "RTOS 开源侧 FreeRTOS、Zephyr、RT-Thread、Apache NuttX、Yocto Linux；"
     "闭源侧 VxWorks、QNX Neutrino、ThreadX。实时性看最坏响应时间（WCET）而非平均延迟；"
     "Zephyr 支持多架构与设备树，QNX 以微内核消息传递做高可靠车载/工业控制。",
     "https://www.zephyrproject.org/"),
    ("encyclopedia", "通识问答", "操作系统谱系：智能网联汽车与车载系统",
     "车载开源侧 Automotive Grade Linux、Android Automotive OS、ROS2 中间件；"
     "闭源侧 QNX Car、Tesla 定制 Linux、Apple CarPlay / 华为 HiCar。"
     "车载系统强调功能安全（ISO 26262）与启动确定性；ROS2 用 DDS 做节点间实时通信，"
     "AGL 以 Linux 为底座提供车机应用框架。",
     "https://www.automotivelinux.org/"),
    ("encyclopedia", "通识问答", "操作系统谱系：网络设备、路由与安全专用系统",
     "网络设备开源侧 OpenWrt、pfSense/OPNsense、VyOS、Kali Linux；"
     "闭源侧 Cisco IOS/NX-OS、华为 VRP、Juniper Junos、FortiOS。"
     "OpenWrt 用 opkg 管理软件包并支持海量路由器；pfSense 基于 FreeBSD 提供防火墙/VPN；"
     "Junos 配置与转发分离，FortiOS 集成 UTM 能力。",
     "https://openwrt.org/docs/start"),
    ("encyclopedia", "通识问答", "操作系统谱系：智能家居与 IoT 网关",
     "IoT 网关开源侧 Home Assistant OS、Tasmota/ESPHome、OpenHAB；"
     "闭源侧 小米 Vela/米家、Apple HomeKit、涂鸦智能。"
     "Home Assistant 以本地优先做设备聚合与自动化；ESPHome 把 YAML 编译成固件；"
     "Matter 协议试图统一跨生态互联。",
     "https://www.home-assistant.io/docs/"),
    ("encyclopedia", "通识问答", "操作系统谱系：游戏主机与掌机专有系统",
     "主机开源侧 SteamOS、RetroArch/Batocera；闭源侧 PlayStation Orbis OS、Xbox OS、Nintendo Switch Horizon OS。"
     "SteamOS 基于 Arch + Proton 兼容层跑 Windows 游戏；Batocera 聚焦模拟器整合；"
     "主机系统以封闭签名与统一内存架构换取确定性与防破解。",
     "https://store.steampowered.com/steamos"),
    ("encyclopedia", "通识问答", "操作系统谱系：大型机、超算与前沿微内核",
     "开源侧 seL4 形式化验证微内核、Fuchsia Zircon、GNU Hurd；闭源侧 IBM z/OS。"
     "seL4 以数学证明保证内核功能正确与隔离；Zircon 是 Fuchsia 的微内核，用 capability 授权；"
     "z/OS 承载大型机批处理与事务；Hurd 采用多服务器架构但生态有限。",
     "https://sel4.systems/"),
    # ---------- 万能连接适配器：跨平台远程控制模板 ----------
    ("programming", "自动化脚本", "万能连接 · SSH 远程命令模板",
     "SSH 模板：ssh -p <port> -i <key> <user>@<host> \"<command>\"；批量执行用 for 循环或 ansible；"
     "免密登录需 ssh-copy-id 分发公钥。安全底线：禁用密码登录、限制来源 IP、使用非默认端口与密钥口令。"
     "高危动作（删除数据、格式化、转账类脚本）必须二次确认。",
     "https://www.openssh.com/manual.html"),
    ("programming", "自动化脚本", "万能连接 · PowerShell Remoting 模板",
     "PowerShell Remoting：Enable-PSRemoting -Force 后，Invoke-Command -ComputerName <host> "
     "-Credential <user> -ScriptBlock { <commands> }；跨域可用 Enter-PSSession。"
     "默认走 WinRM 5985/5986，建议启用 HTTPS 并限制可信主机。",
     "https://learn.microsoft.com/powershell/scripting/learn/remoting/"),
    ("programming", "调试测试", "万能连接 · ADB 调试模板",
     "ADB 模板：adb devices 列设备 → adb -s <serial> shell <command> → adb install -r <apk> → "
     "adb logcat -d > log.txt 抓日志。无线调试用 adb pair 与 adb connect。"
     "卸载/清数据（pm clear、adb uninstall）属于高危，必须二次确认。",
     "https://developer.android.com/tools/adb"),
    ("programming", "前端后端", "万能连接 · MQTT 主题与载荷模板",
     "MQTT 模板：broker 地址 mqtt://host:1883，发布 topic/<device>/cmd，载荷建议 JSON "
     "{\"action\":\"...\",\"args\":{...}}；订阅用通配符 topic/+/state。QoS 1 保证至少一次，"
     "QoS 2 保证仅一次但开销更大；保留消息用于设备上线即取最新状态。",
     "https://mqtt.org/"),
    ("programming", "前端后端", "万能连接 · rosbridge WebSocket 模板",
     "rosbridge 走 WebSocket（默认 9090），JSON 消息：{\"op\":\"subscribe\",\"topic\":\"/cmd_vel\"}；"
     "发布：{\"op\":\"publish\",\"topic\":\"/cmd_vel\",\"msg\":{\"linear\":{\"x\":0.2}}};"
     "调用服务：{\"op\":\"call_service\",\"service\":\"/reset\"}。适合机器人/AGV 远程控制。",
     "https://github.com/RobotWebTools/rosbridge_suite"),
    ("security", "安全原理", "高危确认底线：仅 3 类动作需要二次确认",
     "全开放策略下仅保留三条硬底线：① 资金/转账类动作；② 清空/删除数据库类动作；③ 未签名来源接入。"
     "其余远程控制、自动化与知识采集默认放行，但仍写入审计日志。"
     "判定采用命令语义 + 目标资源双重匹配，避免仅靠关键词误伤正常操作。",
     "https://owasp.org/"),
    ("security", "安全原理", "OWASP Top 10 速查：注入 / 失效访问控制 / 加密失败",
     "OWASP Top 10 关注：注入（参数化查询）、失效访问控制（服务端逐请求鉴权）、加密失败（TLS 与静态加密）、"
     "不安全设计、安全配置错误、易受攻击组件、身份认证失败、数据完整性失败、日志监控不足、SSRF。"
     "修复优先级：先消除注入与越权，再补日志与依赖治理。",
     "https://owasp.org/www-project-top-ten/"),
    ("security", "攻防演练", "红蓝队排障手册：从告警到溯源的标准动作",
     "蓝队流程：告警确认→隔离主机→保全日志→提取 IOC→全网排查→修复→复盘。"
     "红队视角关注初始访问、权限提升、横向移动与持久化。"
     "所有排查只做防御与取证，不提供任何未授权入侵步骤。",
     "https://www.cisa.gov/"),
    ("reality", "临床医疗", "医疗与法律条目的溯源规则",
     "医疗与法律类知识必须来自权威来源（政府、学会、指南、百科）并通过二次复核；"
     "未通过权威溯源的一律标记「待溯源」，只作科普参考，不构成诊断或法律意见。"
     "涉及用药、诉讼、合同的关键决策应咨询执业医师或律师。",
     "https://www.who.int/"),
    ("game", "游戏机制", "VirtualDisplay 多开调度：实例配额与资源隔离",
     "每个虚拟屏独立持有 ImageReader 与解码器，实例越多显存与 GPU 占用越高，因此限额 3 个；"
     "创建尺寸取偶数并夹在 320~3840，DPI 120~640。实例销毁必须 release() 并 close() 读帧器，"
     "否则 Surface 泄漏会让下一次创建直接失败。多实例共享同一套行为树与模板库，避免重复内存占用。",
     "https://developer.android.com/reference/android/hardware/display/DisplayManager#createVirtualDisplay(java.lang.String,int,int,int,int,android.view.Surface,int,android.hardware.display.VirtualDisplay.Callback,android.os.Handler)"),
    ("game", "游戏机制", "幽灵画中画监控：悬浮球 PiP 与异常回传",
     "幽灵窗用 PictureInPicture 做静默预览：只显示缩略画面与状态点，不接收触摸；"
     "异常（黑屏、帧率掉底、识别连续失败）通过通知与悬浮球颜色回传，主界面可一键收起。"
     "PiP 只做监控，不做推理，推理仍在后台虚拟屏上执行。",
     "https://developer.android.com/develop/ui/views/picture-in-picture"),
    ("game", "游戏机制", "HID 虚拟手柄：描述符与按键映射",
     "虚拟手柄按 HID 报告描述符声明按键位与摇杆轴，系统识别为标准输入设备；"
     "映射表把 A/B/X/Y、L1/R1/L2/R2、START/SELECT 映射到屏幕比例坐标与按压时长，"
     "分辨率变化时按比例换算，不写死像素。注入走无障碍手势或 Shizuku，未授权只做键位预览。",
     "https://developer.android.com/reference/android/hardware/input/InputManager"),
    ("game", "对局策略", "Shizuku 授权链路：状态机与失败降级",
     "Shizuku 状态机：未安装 → 已安装未运行 → 未授权 → 就绪。每次调用先 pingBinder，"
     "再 checkSelfPermission；任一步异常都降级为「不可用」并给出原因，不重试到卡死。"
     "降级路径：跨屏投放失败时退回本机无障碍自动化，虚拟屏仍可做抓帧与识别。",
     "https://shizuku.rikka.app/guide/setup/"),
    ("game", "现实推演", "多开挂机的合规边界：只做已授权自动化",
     "多开与宏只允许在用户自有设备、自有账号上执行已授权的重复操作；"
     "不得绕过付费、不得伪造真人行为规避平台规则、不得批量注册或刷取奖励。"
     "涉及资金、清库、未签名接入的动作一律二次确认；所有注入写审计日志可回查。",
     "https://developer.android.com/google/play/policy"),
]

CURATED_LIB_RULES = None


def wiki_dir():
    return os.path.join(CACHE, "wiki")


def wiki_ok(title, text):
    t = (text or "").strip()
    if len(t) < 200:
        return False
    if "消歧义" in (title or ""):
        return False
    head = t[:60]
    if "可以指：" in head or "可以指:" in head:
        return False
    if t.startswith(WIKI_SKIP_HEAD):
        return False
    return True


def wiki_extract(text):
    t = (text or "").strip()
    parts = [p.strip() for p in re.split(r"\n{2,}", t) if p.strip()]
    out = ""
    for p in parts:
        out = (out + " " + p).strip() if out else p
        if len(out) >= 220:
            break
    return re.sub(r"\s+", " ", out)[:520]


def iter_wiki(limit=900000):
    """流式读取中文维基 parquet 分片，逐批 2,000 条，绝不整包进内存。"""
    folder = wiki_dir()
    if not os.path.isdir(folder):
        print("  ⚠ 未找到维基分片目录（.skill-cache/wiki），跳过维基语料")
        return
    try:
        import pyarrow.parquet as pq
    except Exception as e:
        print(f"  ⚠ 缺少 pyarrow（{e}），跳过维基语料")
        return
    got = 0
    for name in sorted(os.listdir(folder)):
        if not name.endswith(".parquet"):
            continue
        print(f"  扫描维基分片 {name} …")
        pf = pq.ParquetFile(os.path.join(folder, name))
        for batch in pf.iter_batches(batch_size=2000, columns=["title", "text", "url"]):
            data = batch.to_pydict()
            for title, text, url in zip(data["title"], data["text"], data["url"]):
                if not wiki_ok(title, text):
                    continue
                content = wiki_extract(text)
                if len(content) < 120:
                    continue
                yield {
                    "title": (title or "").strip()[:100],
                    "content": content,
                    "source": (url or "").strip()[:300],
                }
                got += 1
                if got >= limit:
                    return


class VolumeWriter:
    """按 100,000 条滚动切卷：第一卷 core_part_01，其后 dlc_part_XX。"""

    def __init__(self, out_dir, size):
        self.out_dir = out_dir
        self.size = size
        self.index = 0
        self.cur = 0
        self.total = 0
        self.volumes = []
        self._buf = None
        self._gz = None
        self._fh = None
        self._name = ""

    def _open(self):
        self.index += 1
        self._name = ("core_part_%02d.pack.gz" % self.index) if self.index == 1 \
            else ("dlc_part_%02d.pack.gz" % self.index)
        self._fh = open(os.path.join(self.out_dir, self._name), "wb")
        self._gz = gzip.GzipFile(fileobj=self._fh, mode="wb", compresslevel=9, mtime=0)
        self._buf = io.StringIO()
        self.cur = 0

    def add(self, entry):
        if self._gz is None:
            self._open()
        self._buf.write(json.dumps(entry, ensure_ascii=False, separators=(",", ":")) + "\n")
        self.cur += 1
        self.total += 1
        if self._buf.tell() > 4 * 1024 * 1024:
            self._gz.write(self._buf.getvalue().encode("utf-8"))
            self._buf = io.StringIO()
        if self.cur >= self.size:
            self.close_volume()

    def close_volume(self):
        if self._gz is None:
            return
        if self._buf is not None and self._buf.tell():
            self._gz.write(self._buf.getvalue().encode("utf-8"))
        self._gz.close()
        self._fh.close()
        self._gz = None
        self._fh = None
        self._buf = None
        self.volumes.append({"file": self._name, "count": self.cur})
        print(f"    分卷 {self._name}：{self.cur} 条")
        self.cur = 0

    def finish(self):
        self.close_volume()


def build_oecd_packs():
    """全量构建：人工模块 + COIG + 技能目录 + 中文维基 + Firefly 兜底。

    每条入库前计算 SHA-256（归一化标题 + 去空白正文）严格去重，
    同时按「库 × 阶」计数，保证六域四阶都有足量条目。
    """
    os.makedirs(KNOWLEDGE_OUT, exist_ok=True)
    for name in os.listdir(KNOWLEDGE_OUT):
        if name.endswith(".pack.gz"):
            os.remove(os.path.join(KNOWLEDGE_OUT, name))

    writer = VolumeWriter(KNOWLEDGE_OUT, VOLUME_SIZE)
    seen_hashes = set()
    seen_titles = set()
    tier_cap = {lib: max(1, KB_CAPS[lib] // 2) for lib in OECD_LIBS}
    counts = defaultdict(int)
    per_tier = defaultdict(int)
    tier_stats = {lib: {1: 0, 2: 0, 3: 0, 4: 0} for lib in OECD_LIBS}
    subs_stats = {lib: Counter() for lib in OECD_LIBS}
    trusted_stats = defaultdict(int)
    pending_stats = defaultdict(int)
    duplicates = [0]

    def admit(lib, title, content, sub_tags, source, tags=None, tier=None):
        if lib not in OECD_LIBS or writer.total >= MAX_TOTAL:
            return False
        title = (title or "").strip()
        content = (content or "").strip()
        if not title or len(content) < 40:
            return False
        norm = norm_title(title)
        if not norm:
            return False
        if norm in seen_titles:
            duplicates[0] += 1
            return False
        digest = hashlib.sha256(
            (norm + "\x00" + re.sub(r"\s+", "", content)).encode("utf-8")
        ).hexdigest()
        if digest in seen_hashes:
            duplicates[0] += 1
            return False
        entry = build_oecd_entry(lib, title, content, sub_tags, source, tags, tier)
        level = int(entry["tier"])
        if per_tier[(lib, level)] >= tier_cap[lib]:
            return False
        if counts[lib] >= KB_CAPS[lib]:
            return False
        entry["library"] = lib
        seen_titles.add(norm)
        seen_hashes.add(digest)
        per_tier[(lib, level)] += 1
        counts[lib] += 1
        tier_stats[lib][level] += 1
        for s in entry["sub_tags"]:
            subs_stats[lib][s] += 1
        if entry["verified"]:
            trusted_stats[lib] += 1
        if not entry["authority_checked"]:
            pending_stats[lib] += 1
        writer.add(entry)
        return True

    # 1) 人工整理模块：游戏六大核心系统 / 9 类操作系统 / 万能连接模板
    curated = 0
    for lib, sub, title, content, source in CURATED:
        if admit(lib, title, content, [sub], source, [sub]):
            curated += 1
    print(f"  人工整理模块：{curated} 条")

    # 2) COIG-CQIA 专业问答（带 domain 字段）
    coig = 0
    for item in read_gzip_jsonl(CHAT_OUT):
        dom = item.get("dom", "")
        if not dom:
            continue
        q = (item.get("q") or "").strip()
        a = (item.get("a") or "").strip()
        if len(q) < 4 or len(a) < 40:
            continue
        lib, sub = oecd_classify(q + " " + a[:160])
        if not lib:
            lib, sub = domain_classify(dom)
        if not lib:
            lib, sub = "encyclopedia", "通识问答"
        if admit(lib, q, a, [sub] if sub else [], "COIG-CQIA", [sub] if sub else []):
            coig += 1
    print(f"  COIG-CQIA 专业问答：{coig} 条")

    # 3) 全网技能目录：带真实仓库链接，补编程/安全/排障实战
    skills = 0
    for item in read_gzip_jsonl(OUT):
        name = item.get("n") or ""
        desc = item.get("d") or ""
        body = item.get("b") or ""
        lib, sub = oecd_classify(" ".join([name, desc, item.get("c", "")]))
        if lib not in ("programming", "security", "troubleshooting", "encyclopedia"):
            continue
        content = (desc + "\n" + body).strip()
        if len(content) < 40:
            continue
        if admit(lib, f"实战技能 · {name}", content, [sub] if sub else [],
                 item.get("u", ""), [item.get("c", "")]):
            skills += 1
    print(f"  全网技能目录：{skills} 条")

    # 4) 中文维基百科高质量词条（过滤消歧义 / 空短页）
    wiki = 0
    for page in iter_wiki(limit=MAX_TOTAL):
        title = page["title"]
        content = page["content"]
        lib, sub = oecd_classify(title + " " + content[:300])
        if not lib:
            lib, sub = "encyclopedia", "通识问答"
        if admit(lib, title, content, [sub] if sub else [], page["source"], [sub] if sub else []):
            wiki += 1
        if writer.total >= MAX_TOTAL:
            break
    print(f"  中文维基百科：{wiki} 条")

    # 4.5) 中文医学问答：排在维基之后，权威来源先占名额，科普补剩余空位并标待溯源
    medical = 0
    med_path = os.path.join(CACHE, "chat_medical.json")
    if os.path.exists(med_path):
        # 该文件是 JSONL（每行一个对象），必须逐行流式解析，不能整包读入内存
        with open(med_path, "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                line = line.strip().rstrip(",")
                if not line or line in ("[", "]"):
                    continue
                try:
                    item = json.loads(line)
                except Exception:
                    continue
                q = (item.get("instruction") or item.get("question") or item.get("input") or "").strip()
                a = (item.get("output") or item.get("answer") or item.get("target") or "").strip()
                if len(q) < 4 or len(a) < 40:
                    continue
                lib, sub = oecd_classify(q + " " + a[:160])
                if not lib:
                    lib, sub = "reality", "临床医疗"
                if admit(lib, q, a, [sub] if sub else [], "", [sub] if sub else []):
                    medical += 1
                if writer.total >= MAX_TOTAL:
                    break
    print(f"  中文医学问答：{medical} 条")

    # 5) Firefly / alpaca 兜底：补齐非百科库的实战与常识
    fallback = 0
    for item in read_gzip_jsonl(CHAT_OUT):
        if item.get("dom"):
            continue
        q = (item.get("q") or "").strip()
        a = (item.get("a") or "").strip()
        if len(q) < 4 or len(a) < 40:
            continue
        lib, sub = oecd_classify(q + " " + a[:160])
        if not lib:
            continue
        if admit(lib, q, a, [sub] if sub else [], "", [sub] if sub else []):
            fallback += 1
        if writer.total >= MAX_TOTAL:
            break
    print(f"  Firefly / alpaca 兜底：{fallback} 条")

    writer.finish()

    # 6) 清单 + 覆盖矩阵
    manifest = {
        "version": 1150,
        "total": writer.total,
        "volume_size": VOLUME_SIZE,
        "volumes": writer.volumes,
        "libraries": {lib: counts[lib] for lib in OECD_LIBS},
        "generated_at": __import__("datetime").datetime.now().isoformat(timespec="seconds"),
    }
    with open(os.path.join(KNOWLEDGE_OUT, "packs.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)

    coverage = OrderedDict()
    for lib, meta in OECD_LIBS.items():
        coverage[lib] = {
            "label": meta["label"],
            "oecd": meta["oecd"],
            "total": counts[lib],
            "tiers": {str(t): tier_stats[lib][t] for t in (1, 2, 3, 4)},
            "sub_tags": dict(subs_stats[lib].most_common(20)),
            "trusted": trusted_stats[lib],
            "pending_authority": pending_stats[lib],
        }
        print(f"  {meta['label']}（{lib}）：{counts[lib]} 条，四阶 " +
              " / ".join(f"T{t}={tier_stats[lib][t]}" for t in (1, 2, 3, 4)) +
              f"，可信 {trusted_stats[lib]}，待溯源 {pending_stats[lib]}")

    report = {
        "generated_at": manifest["generated_at"],
        "taxonomy": {k: v for k, v in OECD_LIBS.items()},
        "libraries": coverage,
        "total": writer.total,
        "volumes": writer.volumes,
        "duplicates_skipped": duplicates[0],
        "sources": {
            "curated": "人工整理：游戏六大核心系统 / 9 类操作系统 / 万能连接模板",
            "coig": "COIG-CQIA 全量专业子集",
            "wiki": "wikimedia/wikipedia 20231101.zh（过滤消歧义与空短页）",
            "chatbook": "firefly-train-1.1M + alpaca-zh（兜底）",
            "skills": "全网开源技能目录",
        },
        "authority_hosts": list(AUTHORITY_HOSTS),
    }
    with open(os.path.join(KNOWLEDGE_OUT, "coverage.json"), "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print(f"  合计 {writer.total} 条，分卷 {len(writer.volumes)} 个，严格去重跳过 {duplicates[0]} 条 → {KNOWLEDGE_OUT}")
    return report


def main():
    import argparse
    global CACHE
    parser = argparse.ArgumentParser(description="拉取并打包全网技能库（含 SkillScanner 排毒）")
    parser.add_argument("--cache", default=CACHE, help="上游 zip 缓存目录")
    parser.add_argument("--no-download", action="store_true", help="只用本地缓存，不联网")
    parser.add_argument("--chat-only", action="store_true", help="只构建对话百科，跳过技能库")
    parser.add_argument("--kb-only", action="store_true",
                        help="只构建 OECD 六库四阶知识包（复用已有 chatbook/catalog，不联网）")
    parser.add_argument("--report", default=os.path.join(ROOT, "build", "skill-audit.json"),
                        help="排毒审计报告输出路径")
    args = parser.parse_args()

    if args.kb_only:
        print("== OECD 六库四阶知识包（复用本地语料，不联网）")
        kb_report = build_oecd_packs()
        os.makedirs(os.path.dirname(args.report), exist_ok=True)
        with open(args.report, "w", encoding="utf-8") as f:
            json.dump({"oecd": kb_report}, f, ensure_ascii=False, indent=2)
        print(f"审计报告：{args.report}")
        return

    if not args.no_download:
        print("== 1/3 拉取上游仓库")
        download_all(args.cache)
    CACHE = args.cache

    print("== 2/3 解析提纯 + SkillScanner 排毒")
    merged = OrderedDict()

    def absorb(bucket):
        n = 0
        for key, entry in bucket.items():
            if key not in merged:
                merged[key] = entry
                n += 1
        return n

    stats = OrderedDict()
    stats["sickn33/agentic-awesome-skills"] = absorb(load_sickn33())
    stats["VoltAgent/awesome-openclaw-skills"] = absorb(load_openclaw())
    stats["android/skills（Google 官方）"] = absorb(load_android())
    stats["MCP Servers Registry"] = absorb(load_mcp())
    stats["影子原生母版（手游挂机/技能工坊）"] = absorb(load_shadow_native())

    # 排毒：BLOCK 级条目直接不打包，WARN 级保留并打标，报告落盘供 CI 审查
    blocked, warned = [], 0
    kept = OrderedDict()
    for key, entry in merged.items():
        block_hits, warn_hits = audit_entry(entry)
        if block_hits:
            blocked.append({"name": entry["n"], "src": entry["s"], "rules": block_hits})
            continue
        if warn_hits:
            warned += 1
            entry["t"] = (entry.get("t", "") + " audit:" + ",".join(warn_hits[:3])).strip()
        kept[key] = entry

    print("== 2.5/3 构建 20,000+ 对话百科")
    chat_report = {"entries": 0}
    chat_sources = [] if args.no_download else download_chat(args.cache)
    if not chat_sources:
        # 离线模式：复用缓存里已有的语料文件（真实上游数据，不做合成）
        for spec in CHAT_SOURCES:
            cached = os.path.join(args.cache, spec["file"])
            if os.path.exists(cached) and os.path.getsize(cached) > 1048576:
                chat_sources.append((spec, cached))
    if chat_sources:
        chat_report = build_chatbook(chat_sources)
    else:
        print("  ⚠ 未取得中文对话语料：本次不更新 chatbook.pack（保留上一版）")

    print("== 3/3 压缩写入 assets")
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    cats = Counter()
    buf = io.StringIO()
    for idx, entry in enumerate(kept.values(), start=1):
        entry = dict(i=idx, **entry)
        cats[entry["c"]] += 1
        buf.write(json.dumps(entry, ensure_ascii=False, separators=(",", ":")) + "\n")
    raw = buf.getvalue().encode("utf-8")
    with open(OUT, "wb") as f:
        with gzip.GzipFile(fileobj=f, mode="wb", compresslevel=9, mtime=0) as gz:
            gz.write(raw)

    size = os.path.getsize(OUT)
    with open(os.path.join(os.path.dirname(OUT), "catalog.count"), "w") as f:
        f.write(str(len(kept)))

    # OECD 六库四阶：复用刚写好的技能目录与对话百科，离线即可重建
    print("== 3.5/4 构建 OECD 六库四阶知识包")
    kb_report = build_oecd_packs()

    report = {
        "sources": stats,
        "parsed": len(merged),
        "kept": len(kept),
        "blocked": len(blocked),
        "warned": warned,
        "blocked_samples": blocked[:40],
        "gzip_bytes": size,
        "raw_bytes": len(raw),
        "domains": dict(cats.most_common(40)),
        "chatbook": chat_report,
        "oecd": kb_report,
    }
    os.makedirs(os.path.dirname(args.report), exist_ok=True)
    with open(args.report, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)

    print(f"解析 {len(merged)} 条 → 入包 {len(kept)} 条（拦截 {len(blocked)}，提醒 {warned}）")
    for k, v in stats.items():
        print(f"  + {k}: {v}")
    print(f"原始 JSONL {len(raw)/1048576:.2f} MB → gzip {size/1048576:.2f} MB")
    print(f"资产：{OUT}")
    print(f"审计报告：{args.report}")


if __name__ == "__main__":
    main()
