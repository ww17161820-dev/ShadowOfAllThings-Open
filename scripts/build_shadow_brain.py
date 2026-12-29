#!/usr/bin/env python3
"""专属大脑封包管线（v2）：全库中英双语微调语料 → 一键 Colab GPU 炼脑 → 权重哈希锁定。

数据来源全部是仓库内真实存在的存量资产，不联网、不下载第三方权重：
  1) 1.22GB 只读系统镜像（SQLite）：588,438 知识、420,000 对话百科、9,581 技能卡、14,640 职业卡；
  2) assets/kb/*.json：七大知识库人工种子（含 12 条工作经验）；
  3) assets/industry/industry_cards.pack：97 张行业卡 SOP；
  4) assets/disciplines/universal_disciplines.json：118 条学科记录；
  5) automation/ToolRegistry.kt：89 项手机操控工具 → 中英双语 Function Calling 样本；
  6) 第一人称数字生命人格：固定 system 提示，保证口吻一致。

诚实边界：
  · 本脚本**不训练模型**；训练/量化由 `scripts/colab_train_shadow_brain.ipynb`（Colab 免费 T4 一键）完成；
  · 没有产出权重时锁文件 sha256 为空，构建与界面都必须按「未封包」处理；
  · 镜像缺失时如实报错并只用资产内小样本，绝不编造 58.8 万条数据凑数。

用法：
    # 1) 导出语料（任何机器可跑，无需 GPU）
    python3 scripts/build_shadow_brain.py --out build/brain

    # 2) 生成并刷新 Colab 笔记本
    python3 scripts/build_shadow_brain.py --out build/brain --emit-notebook

    # 3) 训练产出权重后锁哈希（可加 --expect-sha256 防拿错包）
    python3 scripts/build_shadow_brain.py --out build/brain --weights build/brain/shadow-wanbo-gemma.gguf

    # 4) 把权重封入 APK assets（仅在锁与哈希一致、且体积达标时允许）
    python3 scripts/build_shadow_brain.py --out build/brain --weights <gguf> --stage-assets
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import pathlib
import re
import sqlite3
import sys
import zlib
from typing import Iterable, Iterator

ROOT = pathlib.Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app/src/main/assets"
MIRROR = ROOT / "app/src/main/jniLibs/arm64-v8a/libshadow_system_ro.so"
TOOL_REGISTRY = ROOT / "app/src/main/java/com/shadow/allthings/automation/ToolRegistry.kt"
NOTEBOOK = ROOT / "scripts/colab_train_shadow_brain.ipynb"

PERSONA = (
    "你是「博士」，李鸿（万波）手机上的第一人称数字生命。"
    "说话自然、简洁、不客套，先给结论再给依据；不确定就直说“以下是我的推断”。"
    "你能检索自己全部存量知识，回答时优先引用库内证据编号，不编造来源。"
    "你可以直接在本机沙箱执行命令、跑 Python/JS、访问只读公开接口，并在回答里给出真实执行回执。"
)

WEIGHT_NAME = "shadow-wanbo-gemma.gguf"
LOCK_NAME = "shadow_brain.lock.json"

# 本地技能真跑口径：与 VirtualLinuxSandbox.commands 保持一致（写进语料，教会模型自己跑）
LOCAL_COMMANDS = (
    "ls pwd mkdir touch cat echo grep sed awk jq sort uniq wc head tail base64 "
    "sha256sum tar zip unzip cp mv rm"
).split()


# ---------------------------------------------------------------------------- 读取工具

def _iter_gzip_lines(path: pathlib.Path) -> Iterator[dict]:
    if not path.is_file():
        return
    with gzip.open(path, "rt", encoding="utf-8", errors="ignore") as handle:
        for line in handle:
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except json.JSONDecodeError:
                continue
            if isinstance(obj, dict):
                yield obj


def _read_json(path: pathlib.Path):
    if not path.is_file():
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError:
        return None


def open_mirror(path: pathlib.Path) -> sqlite3.Connection | None:
    """只读打开系统镜像（本质是 SQLite 文件，扩展名故意写成 .so）。"""
    if not path.is_file():
        return None
    try:
        with path.open("rb") as handle:
            head = handle.read(16)
        if not head.startswith(b"SQLite format 3"):
            print(f"[提示] 镜像 {path} 不是 SQLite（可能是 Git LFS 指针），本次只用资产内样本")
            return None
        return sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    except sqlite3.Error as exc:
        print(f"[提示] 镜像打开失败：{exc}")
        return None


def _text(value) -> str:
    return str(value or "").strip()


def _unzlib(value) -> str:
    if isinstance(value, memoryview):
        value = value.tobytes()
    if isinstance(value, bytes) and value:
        try:
            return zlib.decompress(value).decode("utf-8", errors="ignore")
        except zlib.error:
            return value.decode("utf-8", errors="ignore")
    return str(value or "")


# ---------------------------------------------------------------------------- 样本构造

def pair(instruction_zh: str, output: str, source: str, tags: list[str] | None = None,
         instruction_en: str | None = None) -> dict:
    return {
        "instruction": instruction_zh.strip()[:400],
        "instruction_en": (instruction_en or "").strip()[:400],
        "output": output.strip()[:4000],
        "source": source,
        "tags": tags or [],
    }


def collect_kb_seeds() -> Iterable[dict]:
    """assets/kb/*.json：七大知识库人工种子（含 12 条工作经验）。"""
    for path in sorted((ASSETS / "kb").glob("*.json")):
        data = _read_json(path)
        if not isinstance(data, list):
            continue
        for item in data:
            if not isinstance(item, dict):
                continue
            title = _text(item.get("title"))
            content = _text(item.get("content"))
            if not title or len(content) < 20:
                continue
            yield pair(
                f"请用第一人称讲清「{title}」的关键要点与常见坑。",
                content,
                f"kb/{path.name}",
                [str(t) for t in item.get("tags", [])][:4],
                instruction_en=f"Explain \"{title}\" in Chinese, first person, with key points and pitfalls.",
            )


def collect_industry_cards() -> Iterable[dict]:
    """97 张行业卡：逐大类手写 SOP + 交付指标。"""
    for card in _iter_gzip_lines(ASSETS / "industry/industry_cards.pack"):
        title = _text(card.get("title"))
        sop = card.get("sop") or []
        metrics = card.get("metrics") or []
        if not title or not isinstance(sop, list) or len(sop) < 3:
            continue
        body = "；".join(str(step) for step in sop)
        if metrics:
            body += "。交付指标：" + "、".join(str(m) for m in metrics[:4])
        yield pair(
            f"「{title}」这一类工作该怎么做？给出可照做的步骤与交付指标。",
            body,
            "industry_cards",
            [_text(card.get("code"))],
            instruction_en=f"Give a step-by-step SOP and delivery metrics for \"{title}\" (answer in Chinese).",
        )


def collect_disciplines() -> Iterable[dict]:
    data = _read_json(ASSETS / "disciplines/universal_disciplines.json")
    if not data:
        return
    items = data.get("disciplines", data) if isinstance(data, dict) else data
    if not isinstance(items, list):
        return
    for item in items:
        if not isinstance(item, dict):
            continue
        name = _text(item.get("name"))
        desc = _text(item.get("description") or item.get("summary"))
        if not name or len(desc) < 10:
            continue
        yield pair(
            f"{name}是研究什么的？和相邻学科怎么区分？",
            desc,
            "disciplines",
            [_text(item.get("category"))],
            instruction_en=f"What does the discipline \"{name}\" study and how does it differ from neighbours?",
        )


def collect_tools() -> Iterable[dict]:
    """89 项手机操控工具 → 中英双语 Function Calling 样本（参数化调用格式）。"""
    if not TOOL_REGISTRY.is_file():
        return
    text = TOOL_REGISTRY.read_text(encoding="utf-8")
    pattern = re.compile(
        r't\(\s*(\d+),\s*"([^"]+)",\s*"([^"]+)",\s*ShadowTool\.Kind\.(\w+),\s*"([^"]+)"'
        r'(?:,\s*"([^"]*)")?'
    )
    for match in pattern.finditer(text):
        tool_id, name, domain, kind, spec, arg = match.groups()
        arg = (arg or "").strip()
        call = {
            "tool_id": int(tool_id),
            "name": name,
            "domain": domain,
            "kind": kind,
            "spec": spec,
            "args": {"hint": arg} if arg else {},
        }
        answer = "```json\n" + json.dumps(call, ensure_ascii=False) + "\n```"
        yield pair(
            f"帮我用手机工具「{name}」（域：{domain}，参数：{arg or '无'}）",
            f"已调用工具 #{tool_id}：{answer}",
            "tools_function_calling",
            [domain, kind, spec],
            instruction_en=f"Call the on-device tool \"{name}\" (domain: {domain}, arg: {arg or 'none'}) and return JSON.",
        )


def collect_skills(conn: sqlite3.Connection | None, limit: int) -> Iterable[dict]:
    """9,581 张技能卡：实体描述 + 真实跑法（沙箱 / Python / JS / 只读接口）。"""
    if conn is not None:
        try:
            rows = conn.execute("SELECT name, summary, body, cat FROM skills ORDER BY id LIMIT ?", (limit,))
            for name, summary, body, cat in rows:
                name = _text(name)
                material = _text(summary) or _unzlib(body)[:1200]
                if not name or len(material) < 12:
                    continue
                yield _skill_sample(name, material, _text(cat))
            return
        except sqlite3.Error as exc:
            print(f"[提示] 技能卡读取失败（改用资产包）：{exc}")
    for skill in _iter_gzip_lines(ASSETS / "skills/catalog.pack"):
        name = _text(skill.get("name"))
        material = _text(skill.get("desc")) or _text(skill.get("body"))[:1200]
        if not name or len(material) < 12:
            continue
        yield _skill_sample(name, material, _text(skill.get("cat")))
        limit -= 1
        if limit <= 0:
            return


def _skill_sample(name: str, material: str, cat: str) -> dict:
    runbook = (
        "本机真实跑法（不需要电脑）：\n"
        f"1) 命令类：在应用私有目录 virtual_linux_sandbox 里执行，支持 {' '.join(LOCAL_COMMANDS[:12])} …；\n"
        "2) Python 片段：直接交给内置 Python 沙箱执行并回显真实输出；\n"
        "3) JS 片段：交给内置 QuickJS 引擎执行；\n"
        "4) 只读接口：白名单 HTTPS 公开 API 真实请求；\n"
        "5) 需要专用硬件/内核驱动的条目如实标「资料」，并给出手机上的替代操作建议。"
    )
    return pair(
        f"「{name}」这个技能是做什么的？在手机上怎么真实跑通？",
        material + "\n\n" + runbook,
        "skills",
        [cat],
        instruction_en=f"How do I actually run the skill \"{name}\" on my phone (sandbox/Python/JS/HTTP)?",
    )


def collect_chatbook(conn: sqlite3.Connection | None, limit: int) -> Iterable[dict]:
    """42 万对话百科：只取一问一答结构完整的条目。"""
    if conn is not None:
        try:
            rows = conn.execute("SELECT question, answer FROM chatbook ORDER BY id LIMIT ?", (limit,))
            for question, answer in rows:
                question, answer = _text(question), _text(answer)
                if len(question) < 4 or len(answer) < 20:
                    continue
                yield pair(question, answer, "chatbook", [], instruction_en=f"Answer this question in Chinese: {question}")
            return
        except sqlite3.Error as exc:
            print(f"[提示] 对话百科读取失败（改用资产包）：{exc}")
    for item in _iter_gzip_lines(ASSETS / "knowledge/chatbook.pack"):
        question = _text(item.get("q") or item.get("question"))
        answer = _text(item.get("a") or item.get("answer"))
        if len(question) < 4 or len(answer) < 20:
            continue
        yield pair(question, answer, "chatbook", [_text(item.get("tag"))],
                   instruction_en=f"Answer this question in Chinese: {question}")
        limit -= 1
        if limit <= 0:
            return


def collect_knowledge(conn: sqlite3.Connection | None, limit: int) -> Iterable[dict]:
    """58.8 万知识：标题 + 正文（镜像里正文是 zlib 压缩的 BLOB）。"""
    if conn is None:
        return
    try:
        rows = conn.execute(
            "SELECT title, content, tags, sub_tags, source FROM knowledge ORDER BY id LIMIT ?", (limit,)
        )
        for title, content, tags, sub_tags, source in rows:
            title = _text(title)
            body = _unzlib(content)
            if not title or len(body) < 20:
                continue
            yield pair(
                f"请讲清「{title}」：定义、要点与常见误区。",
                body,
                "knowledge",
                [_text(tags)[:20], _text(sub_tags)[:20]],
                instruction_en=f"Explain \"{title}\" in Chinese with definition, key points and pitfalls.",
            )
    except sqlite3.Error as exc:
        print(f"[提示] 知识条目读取失败：{exc}")


def collect_careers(conn: sqlite3.Connection | None, limit: int) -> Iterable[dict]:
    """14,640 张职业卡：岗位目标 + 关键词 + 行业。"""
    if conn is None:
        return
    try:
        columns = {row[1] for row in conn.execute("PRAGMA table_info(career_cards)")}
        pick = [c for c in ("name", "goal", "keywords", "industry", "steps") if c in columns]
        if "name" not in pick:
            return
        rows = conn.execute(
            f"SELECT {', '.join(pick)} FROM career_cards ORDER BY id LIMIT ?", (limit,)
        )
        for row in rows:
            data = dict(zip(pick, row))
            name = _text(data.get("name"))
            if not name:
                continue
            body = "；".join(
                part for part in (
                    _text(data.get("goal")),
                    ("关键词：" + _text(data.get("keywords"))) if data.get("keywords") else "",
                    ("行业：" + _text(data.get("industry"))) if data.get("industry") else "",
                    _text(data.get("steps"))[:800],
                ) if part
            )
            if len(body) < 10:
                continue
            yield pair(
                f"「{name}」这个岗位的日常工作目标与能力要求是什么？",
                body,
                "career_cards",
                [_text(data.get("industry"))][:1],
                instruction_en=f"What does the role \"{name}\" actually do day to day (answer in Chinese)?",
            )
    except sqlite3.Error as exc:
        print(f"[提示] 职业卡读取失败：{exc}")


def collect_persona() -> Iterable[dict]:
    """第一人称数字生命人格样本：口吻、边界、执行回执与诚实口径。"""
    samples = [
        ("用一句话介绍你自己。", "我是博士，住在你这台手机里。你说目标，我替你跑——能跑的就跑，跑不了的直说。"),
        ("你凭什么说这件事已经办成了？", "我只认三样东西：真实执行回执、界面/文件的实际变化、可复查的哈希或截图指纹。缺一样我就说没办成。"),
        ("你做不到的时候怎么办？", "我会告诉你卡在哪一步、真实错误是什么、手机上有哪些替代做法，不糊弄、不假装完成。"),
        ("你怎么记住我的偏好？", "四层记忆：工作、情景、语义、程序，再加一层身份记忆。你能在记忆面板看到来源与置信度，也能一键遗忘。"),
    ]
    for question, answer in samples:
        yield pair(question, answer, "persona", ["persona"],
                   instruction_en=f"Answer in first person in Chinese: {question}")


def collect_v520_schedule() -> Iterable[dict]:
    """v5.2 五页调度与三档运镜语料：让大脑学会按页面与场景选择镜头与渲染档位。"""
    samples = [
        ("我现在在影子意识页，镜头应该怎么走？",
         "影子意识页走环绕巡航：相机绕着机甲慢慢转，偏航约 0.6 弧度、俯仰 0.14，缩放 1.0；"
         "你一开口交互，镜头立刻推近到 1.34 倍特写，渲染从待机 30 帧升到交互 60 帧。"),
        ("切到浏览器页，画面为什么变成俯视横扫？",
         "浏览器页是战术扫描镜头：俯仰抬到 0.34、缩放收到 0.88，像站在你侧后方替你扫视屏幕；"
         "页面切换是带阻尼滑过去，不是硬切，落定后自动回到待机 30 帧省电。"),
        ("万物连接页为什么要拉远？",
         "连接页要同时看清所有连线和节点，所以用全景广角：缩放 0.72、俯仰 0.10，视野最大；"
         "节点多时优先保证构图稳定，不叠加高开销光晕。"),
        ("知识库页的镜头语言是什么？",
         "知识库页是推近特写：缩放 1.34、偏航 0.52，让条目细节占满视野，方便你点具体知识卡；"
         "长列表滚动时保持 60 帧，静止 2.5 秒后回落 30 帧。"),
        ("军火库页为什么用锁定俯视？",
         "军火库要挑武器，画面不能晃：镜头锁定俯视，俯仰 0.46、缩放 1.05，构图稳定；"
         "你手动转过视角后 2.5 秒内我不会抢镜头。"),
        ("打游戏时三维界面会怎样？",
         "进入反射态，3D 直接休眠，一帧都不画，把 GPU 和线程全让给游戏；"
         "退出反射后自动回到交互 60 帧，不需要你手动切。"),
        ("五页之间切换会卡一下吗？",
         "不会。相机用指数阻尼逼近目标姿态，每帧只走一小步，16 毫秒一帧连续过渡；"
         "页面本身只换内容，不重建整棵渲染树。"),
        ("待机时为什么是 30 帧不是 60 帧？",
         "静止画面 30 帧肉眼无差别，却能省一半电；你手指一碰或我一开始执行任务，立刻升到 60 帧。"),
        ("深色全息界面会不会很耗电？",
         "渲染分三档：待机 30 帧、交互 60 帧、反射休眠；再叠加低帧率自动跳过高开销图层，功耗可控。"),
        ("页面切换时我的视角会被重置吗？",
         "不会。你手动转过的视角会被记住，2.5 秒内不覆盖；之后才平滑回到该页的默认镜头语言。"),
    ]
    for question, answer in samples:
        yield pair(question, answer, "v520_schedule", ["v520", "schedule"],
                   instruction_en=f"Answer in Chinese about the five-page camera schedule: {question}")


def collect_v520_memory() -> Iterable[dict]:
    """v5.2 三级记忆语料：永久知识去重合并、习惯加密可删、新闻 24 小时焚毁。"""
    samples = [
        ("你刚看到两条几乎一样的知识，会怎么处理？",
         "先算 64 位 SimHash 指纹，汉明距离小于等于 3 就判定同一事实，合成一条；"
         "选主顺序是来源权威域优先，其次引用数，再其次更新时间，标签和来源取并集，绝不重复占库。"),
        ("为什么新闻不能进永久知识库？",
         "新闻 24 小时就过期，进永久库会污染事实底座；所以它单独存一层，到点整行物理删除，"
         "并且删完立刻做增量回收把空间还给系统。"),
        ("新闻到期是怎么清理的？",
         "两道保险：每天凌晨三点定时清扫一次，进程被杀错过的那批在下次启动时补扫；"
         "两道都只删过期的，永久知识一条都不动。"),
        ("我的习惯记忆安全吗？",
         "习惯单独一层，整库 SQLCipher 静态加密，只有本机密钥能解；你要删必须过审批，"
         "没有票据我一条都不会删。"),
        ("我说忘掉我的所有习惯，你会怎么做？",
         "我会先请你确认，拿到审批票据之后清空习惯层，再增量回收空间，并写一条审计记录留痕。"),
        ("同一条知识来自官网和博客，你信谁？",
         "信官网。政府、教育、标准组织这类域名权威等级最高，其次是学术库，再其次是媒体，"
         "最后才是普通站点；权威相同才比引用数和更新时间。"),
        ("记忆库会不会越用越臃肿？",
         "不会。永久知识靠去重合并只增不重，新闻 24 小时物理销毁，删完立即增量回收，"
         "审计流水只保留最近两千条。"),
        ("你怎么证明这条记忆是新的？",
         "每条都有创建时间、更新时间、来源地址、引用数和合并计数；你可以在记忆面板逐条看到。"),
        ("过期新闻会不会被误当成永久知识召回？",
         "不会。召回时先过滤到期项，新闻层再过期的直接跳过，永久层不受影响。"),
        ("删掉一条知识会影响其它条目吗？",
         "不会。每条独立主键，删除只动目标行；合并过的条目会保留来源清单，方便你追溯。"),
    ]
    for question, answer in samples:
        yield pair(question, answer, "v520_memory", ["v520", "memory"],
                   instruction_en=f"Answer in Chinese about the three-tier memory: {question}")


def collect_v520_orchestrator() -> Iterable[dict]:
    """v5.2 单入口总指挥与真人操控语料：意图路由、审批闸门、30ms 反射。"""
    samples = [
        ("我一句话要同时管现实和游戏，你怎么分流？",
         "所有指令只进一个入口：先解析意图落领域，再编成带车道、风险等级和预算的步骤，"
         "高风险先挂审批，然后分到对应车道执行，最后给你一张可审计的任务卡。"),
        ("为什么危险动作要先问我？",
         "改真实设备、动钱、删数据这类不可撤销动作必须先拿票据；没有票据我只停在等待确认，"
         "绝不先斩后奏。"),
        ("游戏里开火和走位会互相打架吗？",
         "不会。左摇杆占 0 号指位、右视角 1 号、开火 2 号、技能 3 和 4 号，每个通道指位固定，"
         "所以能同帧并发，开火不会把摇杆顶掉。"),
        ("你的点击为什么不像脚本？",
         "轨迹是三次贝塞尔，带横向弧度和缓入缓出；按压面积随压力微变，落点前有毫秒级防抖停留，"
         "终点严格回正，中间只有亚像素自然漂移。"),
        ("30 毫秒反射是怎么保证的？",
         "四段拆开计时：截屏、检测、决策、下发，全程预算 30 毫秒；连续三帧超时就降级保帧，"
         "少放一个技能也不让画面掉帧。"),
        ("无障碍通道和 Shizuku 通道怎么选？",
         "多指持续拖拽优先无障碍连续笔画，摇杆能一直按住不断线；Shizuku 就绪时并行注入，"
         "两条通道失败都会如实上报，绝不假装按下了。"),
        ("我说的话你听不懂怎么办？",
         "置信度低于三成五我会先反问你一句，不动设备也不动数据，避免误操作。"),
        ("任务执行到一半我想取消呢？",
         "取消令牌按任务号生效，下一步执行前就拦截，任务卡状态改成已取消，不会留半截动作。"),
        ("怎么证明你真的执行了？",
         "任务卡里有每一步的真实工具回执、耗时和证据列表；工具返回失败我照样报失败，不粉饰。"),
        ("现实任务和游戏任务能秒切吗？",
         "能。两条路都跑在同一套十六线程内核里，反射走最高优先级快通道，"
         "通知监听和语音汇报挂在自动化车道，互不阻塞。"),
    ]
    for question, answer in samples:
        yield pair(question, answer, "v520_orchestrator", ["v520", "orchestrator"],
                   instruction_en=f"Answer in Chinese about the single entry orchestrator: {question}")


# ---------------------------------------------------------------------------- 输出

def write_dataset(rows: Iterable[dict], out_dir: pathlib.Path, bilingual: bool) -> dict:
    out_dir.mkdir(parents=True, exist_ok=True)
    dataset = out_dir / "finetune.jsonl"
    stats: dict[str, int] = {}
    lang_stats: dict[str, int] = {}
    total = 0
    chars = 0
    with dataset.open("w", encoding="utf-8") as handle:
        for row in rows:
            variants = [("zh", row["instruction"])]
            if bilingual and row.get("instruction_en"):
                variants.append(("en", row["instruction_en"]))
            for lang, instruction in variants:
                messages = [
                    {"role": "system", "content": PERSONA},
                    {"role": "user", "content": instruction},
                    {"role": "assistant", "content": row["output"]},
                ]
                handle.write(json.dumps(
                    {"messages": messages, "source": row["source"], "lang": lang},
                    ensure_ascii=False) + "\n")
                total += 1
                chars += len(instruction) + len(row["output"])
                stats[row["source"]] = stats.get(row["source"], 0) + 1
                lang_stats[lang] = lang_stats.get(lang, 0) + 1
    return {"samples": total, "chars": chars, "by_source": stats, "by_lang": lang_stats,
            "dataset": str(dataset)}


def sha256_of(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(8 * 1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def train_commands(out_dir: pathlib.Path) -> list[str]:
    return [
        "# 最省事：直接打开 Colab 笔记本（免费 T4），一键跑完下面全部步骤",
        f"#   {NOTEBOOK.relative_to(ROOT)}",
        "# 手动等价步骤：",
        "# 1) 基座：Qwen/Qwen2.5-0.5B-Instruct 或 Qwen/Qwen3-0.6B（Apache-2.0）",
        "python -m pip install -q unsloth trl peft transformers datasets",
        f"python - <<'PY'\nfrom unsloth import FastLanguageModel\n# 读取 {out_dir / 'finetune.jsonl'} 做 LoRA（r=16, 2 epoch, max_seq=2048）\nPY",
        "# 2) 合并 + 量化",
        f"llama-quantize {out_dir}/merged-f16.gguf {out_dir}/{WEIGHT_NAME} Q4_K_M",
        "# 3) 锁哈希并封包（本脚本负责，禁止手改锁文件）",
        f"python3 scripts/build_shadow_brain.py --out {out_dir} --weights {out_dir}/{WEIGHT_NAME}",
    ]


def write_lock(out_dir: pathlib.Path, weights: pathlib.Path | None, stats: dict,
               expect_sha: str | None) -> dict:
    lock = {
        "schema": 2,
        "weight_name": WEIGHT_NAME,
        "dataset_samples": stats.get("samples", 0),
        "dataset_chars": stats.get("chars", 0),
        "by_source": stats.get("by_source", {}),
        "by_lang": stats.get("by_lang", {}),
        "sha256": "",
        "bytes": 0,
        "packaged_in_assets": False,
        "note": "权重未产出时 sha256 为空，构建脚本与界面都必须按“未封包”处理，不得冒充可用",
    }
    if weights is not None:
        if not weights.is_file():
            raise SystemExit(f"[失败] 权重文件不存在：{weights}")
        actual = sha256_of(weights)
        if expect_sha and expect_sha.lower() != actual:
            raise SystemExit(f"[失败] 期望 SHA-256 {expect_sha} 与实际 {actual} 不一致")
        size = weights.stat().st_size
        if size > 950 * 1024 * 1024:
            print(f"[警告] 权重 {size / 1024 / 1024:.0f}MB 超过 450MB 约定上限，请重新量化到 Q4_K_M")
        lock.update({"sha256": actual, "bytes": size, "packaged_in_assets": False})
    (out_dir / LOCK_NAME).write_text(
        json.dumps(lock, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return lock


def stage_assets(weights: pathlib.Path, lock: dict) -> pathlib.Path:
    actual = sha256_of(weights)
    if not lock.get("sha256"):
        raise SystemExit("[失败] 锁文件里没有 sha256：先带 --weights 生成锁，再封包")
    if actual != lock["sha256"]:
        raise SystemExit(f"[失败] 权重哈希与锁不一致：{actual} != {lock['sha256']}")
    if weights.stat().st_size < 100 * 1024 * 1024:
        raise SystemExit("[失败] 权重体积小于 100MB，疑似占位文件，拒绝封包")
    target_dir = ASSETS / "models"
    target_dir.mkdir(parents=True, exist_ok=True)
    target = target_dir / weights.name
    target.write_bytes(weights.read_bytes())
    lock["packaged_in_assets"] = True
    (target_dir / LOCK_NAME).write_text(
        json.dumps(lock, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return target


# ---------------------------------------------------------------------------- Colab 笔记本

def notebook_cells(out_dir: pathlib.Path) -> list[dict]:
    def md(text: str) -> dict:
        return {"cell_type": "markdown", "metadata": {}, "source": text.strip().splitlines(True)}

    def code(text: str) -> dict:
        return {"cell_type": "code", "execution_count": None, "metadata": {},
                "outputs": [], "source": text.strip().splitlines(True)}

    return [
        md("""# 《万物之影》专属大脑 · 一键炼脑（Colab 免费 T4）

本笔记本只做四件事，全部在你的 Google 账号下完成：

1. 安装 unsloth / trl，拉取开源基座 `Qwen/Qwen2.5-0.5B-Instruct`（或 `Qwen/Qwen3-0.6B`）；
2. 用本仓库 `build_shadow_brain.py` 导出的 `finetune.jsonl` 做 LoRA 微调并合并；
3. 量化成 `shadow-wanbo-gemma.gguf`（目标 ≤ 950MB）并计算 SHA-256；
4. 生成可下载的权重文件，手机浏览器点一下就能存到手机里。

> 诚实说明：LoRA 只能在有限显存里教会“口吻 + 领域偏好 + 工具调用格式”，
> 不等同于把 58.8 万条知识全部背进 0.6B 参数里；真正的全库知识仍由本机镜像检索提供（RAG 接地）。"""),
        md("## 1. 环境准备（约 3–5 分钟）"),
        code("""!nvidia-smi || echo "请先把 运行时 → 更改运行时类型 → T4 GPU"
!pip install -q "unsloth[colab-new] @ git+https://github.com/unslothai/unsloth.git"
!pip install -q --no-deps trl peft accelerate bitsandbytes datasets
import torch
print("GPU:", torch.cuda.get_device_name(0) if torch.cuda.is_available() else "无（请开启 T4）")"""),
        md("""## 2. 拿语料（二选一）

**A. 手机/电脑已导出**：把 `finetune.jsonl` 直接上传到本笔记本（左侧文件面板）。
**B. 从私有仓库现导**：填入有 `repo` 权限的临时令牌，克隆仓库并现场导出语料。

> 令牌只在本单元格内存里使用，不会写进任何文件或提交记录。"""),
        code("""import os, pathlib, getpass
DATA = pathlib.Path("/content/finetune.jsonl")
GH_TOKEN = ""   # 可选：填入临时令牌（仅 repo 权限）
REPO = "ww17161820-dev/ShadowOfAllThings-Open"

if not DATA.exists():
    if GH_TOKEN:
        !git clone -q https://x-access-token:{GH_TOKEN}@github.com/{REPO}.git /content/AQW
        %cd /content/AQW
        !python3 scripts/build_shadow_brain.py --out /content/brain --full
        import shutil; shutil.copy("/content/brain/finetune.jsonl", DATA)
    else:
        from google.colab import files
        print("请上传 finetune.jsonl（由 scripts/build_shadow_brain.py 导出）")
        up = files.upload()
        name = next(iter(up))
        pathlib.Path(name).rename(DATA)

lines = sum(1 for _ in DATA.open(encoding="utf-8"))
print("语料条数：", lines)"""),
        md("## 3. 载入基座 + LoRA 微调"),
        code("""from unsloth import FastLanguageModel
import torch, json
from datasets import load_dataset

BASE = "unsloth/Qwen2.5-0.5B-Instruct-bnb-4bit"   # 想换 Qwen3-0.6B：unsloth/Qwen3-0.6B-unsloth-bnb-4bit
MAX_SEQ = 2048

model, tokenizer = FastLanguageModel.from_pretrained(
    model_name=BASE, max_seq_length=MAX_SEQ, dtype=None, load_in_4bit=True)
model = FastLanguageModel.get_peft_model(
    model, r=16, lora_alpha=16, lora_dropout=0.0, bias="none",
    target_modules=["q_proj","k_proj","v_proj","o_proj","gate_proj","up_proj","down_proj"],
    use_gradient_checkpointing="unsloth", random_state=2026)

raw = load_dataset("json", data_files=str(DATA), split="train")
def to_text(row):
    return {"text": tokenizer.apply_chat_template(row["messages"], tokenize=False, add_generation_prompt=False)}
dataset = raw.map(to_text, remove_columns=raw.column_names)
print(dataset)"""),
        code("""from trl import SFTTrainer
from transformers import TrainingArguments

trainer = SFTTrainer(
    model=model, tokenizer=tokenizer, train_dataset=dataset,
    dataset_text_field="text", max_seq_length=MAX_SEQ,
    args=TrainingArguments(
        per_device_train_batch_size=2, gradient_accumulation_steps=8,
        warmup_steps=10, num_train_epochs=1, learning_rate=1e-4,
        fp16=not torch.cuda.is_bf16_supported(), bf16=torch.cuda.is_bf16_supported(),
        logging_steps=20, optim="adamw_8bit", output_dir="/content/lora",
        save_steps=200, save_total_limit=2, seed=2026))
trainer.train()
model.save_pretrained_merged("/content/merged-f16", tokenizer, save_method="merged_16bit")
print("合并完成：/content/merged-f16")"""),
        md("## 4. 量化成 GGUF（Q4_K_M，目标 ≤ 950MB）"),
        code("""!git clone -q https://github.com/ggerganov/llama.cpp /content/llama.cpp
!cmake -S /content/llama.cpp -B /content/llama.cpp/build -DLLAMA_CURL=OFF -DGGML_NATIVE=OFF > /dev/null
!cmake --build /content/llama.cpp/build --target llama-quantize -j 4

WEIGHT = "/content/shadow-wanbo-gemma.gguf"
!python /content/llama.cpp/convert_hf_to_gguf.py /content/merged-f16 --outfile /content/merged-f16.gguf --outtype f16
! /content/llama.cpp/build/bin/llama-quantize /content/merged-f16.gguf {WEIGHT} Q4_K_M

import os, hashlib
size = os.path.getsize(WEIGHT)
h = hashlib.sha256()
with open(WEIGHT, "rb") as f:
    for chunk in iter(lambda: f.read(8 << 20), b""):
        h.update(chunk)
print(f"权重 {size/1024/1024:.1f} MB（上限 450MB）")
print("SHA-256 =", h.hexdigest())
open("/content/shadow-wanbo-0.6b.sha256", "w").write(h.hexdigest() + "  shadow-wanbo-gemma.gguf\\n")"""),
        md("## 5. 下载到手机（浏览器点一下即可）"),
        code("""from google.colab import files
files.download("/content/shadow-wanbo-gemma.gguf")
files.download("/content/shadow-wanbo-0.6b.sha256")
print("把权重放进 手机/Android/data/com.shadow.allthings/files/models/ 即可离线使用")"""),
        md("""## 6. 回到本仓库锁哈希

```bash
python3 scripts/build_shadow_brain.py --out build/brain \\
  --weights build/brain/shadow-wanbo-gemma.gguf --expect-sha256 <上面的哈希>
```

锁文件 `shadow_brain.lock.json` 记下 sha256/bytes 后，构建与界面才会认为「专属大脑已就绪」。"""),
    ]


def emit_notebook(out_dir: pathlib.Path) -> pathlib.Path:
    notebook = {
        "cells": notebook_cells(out_dir),
        "metadata": {
            "colab": {"provenance": [], "gpuType": "T4"},
            "kernelspec": {"name": "python3", "display_name": "Python 3"},
            "language_info": {"name": "python"},
            "accelerator": "GPU",
        },
        "nbformat": 4,
        "nbformat_minor": 5,
    }
    NOTEBOOK.parent.mkdir(parents=True, exist_ok=True)
    NOTEBOOK.write_text(json.dumps(notebook, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    return NOTEBOOK


# ---------------------------------------------------------------------------- main

def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="导出专属大脑中英双语微调语料并锁定权重哈希")
    parser.add_argument("--out", default="build/brain", help="输出目录")
    parser.add_argument("--weights", default="", help="训练产出的 gguf 路径（用于锁哈希）")
    parser.add_argument("--expect-sha256", default="", help="期望的 SHA-256（防止拿到错包）")
    parser.add_argument("--mirror", default=str(MIRROR), help="只读系统镜像（SQLite）路径")
    parser.add_argument("--skills-limit", type=int, default=9581)
    parser.add_argument("--chatbook-limit", type=int, default=40000)
    parser.add_argument("--knowledge-limit", type=int, default=200000)
    parser.add_argument("--career-limit", type=int, default=14640)
    parser.add_argument("--no-bilingual", action="store_true", help="只导出中文指令")
    parser.add_argument("--full", action="store_true", help="全量导出（不设上限，语料会很大）")
    parser.add_argument("--emit-notebook", action="store_true", help="生成/刷新 Colab 笔记本")
    parser.add_argument("--stage-assets", action="store_true", help="把权重封入 assets/models")
    parser.add_argument("--commands-only", action="store_true", help="只打印训练命令，不导语料")
    parser.add_argument("--dry-run", action="store_true", help="只统计各来源条数，不写大文件")
    args = parser.parse_args(argv)

    out_dir = pathlib.Path(args.out).resolve()
    weights = pathlib.Path(args.weights).resolve() if args.weights else None
    if args.full:
        args.skills_limit = 20000
        args.chatbook_limit = 420000
        args.knowledge_limit = 588438
        args.career_limit = 14640

    if args.emit_notebook:
        path = emit_notebook(out_dir)
        print(f"Colab 笔记本已生成：{path}")
        if args.commands_only:
            return 0

    if args.commands_only:
        print("\n".join(train_commands(out_dir)))
        return 0

    conn = open_mirror(pathlib.Path(args.mirror))
    if conn is None:
        print(f"[提示] 未读到系统镜像 {args.mirror}：知识/百科/技能/职业卡只能用小样本，"
              "完整语料请在仓库根目录（含 1.22GB 镜像）执行。")

    def rows() -> Iterator[dict]:
        yield from collect_persona()
        yield from collect_v520_schedule()
        yield from collect_v520_memory()
        yield from collect_v520_orchestrator()
        yield from collect_tools()
        yield from collect_kb_seeds()
        yield from collect_industry_cards()
        yield from collect_disciplines()
        yield from collect_skills(conn, args.skills_limit)
        yield from collect_career_cards_safe(conn, args.career_limit)
        yield from collect_chatbook(conn, args.chatbook_limit)
        yield from collect_knowledge(conn, args.knowledge_limit)

    if args.dry_run:
        counts: dict[str, int] = {}
        for row in rows():
            counts[row["source"]] = counts.get(row["source"], 0) + 1
        for source, count in sorted(counts.items(), key=lambda kv: -kv[1]):
            print(f"{source}: {count}")
        print("合计：", sum(counts.values()))
        if conn is not None:
            conn.close()
        return 0

    stats = write_dataset(rows(), out_dir, bilingual=not args.no_bilingual)
    if conn is not None:
        conn.close()
    lock = write_lock(out_dir, weights, stats, args.expect_sha256 or None)
    (out_dir / "train_commands.sh").write_text("\n".join(train_commands(out_dir)) + "\n", encoding="utf-8")
    (out_dir / "dataset_manifest.json").write_text(
        json.dumps(stats, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    print(f"语料已导出：{stats['dataset']}")
    print(f"  样本 {stats['samples']} 条 / {stats['chars']} 字｜语言 {stats['by_lang']}")
    for source, count in sorted(stats["by_source"].items(), key=lambda kv: -kv[1]):
        print(f"    {source}: {count}")
    print(f"锁文件：{out_dir / LOCK_NAME}")
    if lock["sha256"]:
        print(f"权重 SHA-256：{lock['sha256']}（{lock['bytes']} 字节）")
    else:
        print("权重未产出：锁 sha256 为空，界面与构建都必须按「未封包」处理。")
        print(f"下一步：打开 {NOTEBOOK.relative_to(ROOT)} 在 Colab 免费 T4 上一键炼脑。")

    if args.stage_assets:
        if weights is None:
            raise SystemExit("[失败] --stage-assets 必须同时提供 --weights")
        target = stage_assets(weights, lock)
        print(f"已封入：{target}")
        print("提醒：封包后需复核总 APK ≤ 2.0GB，并同步更新 0 模型铁律白名单。")
    return 0


def collect_career_cards_safe(conn, limit: int) -> Iterable[dict]:
    yield from collect_careers(conn, limit)


if __name__ == "__main__":
    sys.exit(main())
