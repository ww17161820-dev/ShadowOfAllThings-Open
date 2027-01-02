package com.shadow.allthings.script

/**
 * 纯原生脚本合成器：不依赖任何大模型，用规则模板把大白话需求落成**能真跑**的脚本。
 *
 * 只覆盖有确定性答案的模板；识别不到就如实返回 null，让主脑明说"这条我不会写"，
 * 绝不生成看起来像代码、跑起来报错的空壳。
 */
object ScriptSynthesizer {

    data class Draft(
        val runtime: String,
        val code: String,
        val explanation: String,
        val template: String
    )

    private data class Template(
        val name: String,
        val keywords: List<String>,
        val runtime: String,
        val build: (String) -> String,
        val explanation: String
    )

    private fun py(body: String) = "import sys\n" + body.trimIndent() + "\n"

    private val templates = listOf(
        Template(
            "时间日期", listOf("时间", "日期", "几点", "今天"), "python",
            { py("""
                from datetime import datetime
                now = datetime.now()
                print("现在:", now.strftime("%Y-%m-%d %H:%M:%S"))
                print("星期:", "一二三四五六日"[now.weekday()])
                print("年内第", now.timetuple().tm_yday, "天")
            """) },
            "打印当前日期、时间、星期与年内天数"
        ),
        Template(
            "文本词频", listOf("词频", "统计", "出现次数", "字数"), "python",
            { py("""
                from collections import Counter
                text = "影无形 万物皆可连 生不息 进化永不停 脑自有 万物我都有"
                words = text.split()
                print("总词数:", len(words), "去重:", len(set(words)))
                print("高频:", Counter(words).most_common(5))
                print("字符数:", len(text))
            """) },
            "统计词数、去重数与高频词"
        ),
        Template(
            "JSON 处理", listOf("json", "解析", "格式化"), "python",
            { py("""
                import json
                raw = '{"name":"影子","tools":66,"offline":true}'
                data = json.loads(raw)
                print(json.dumps(data, ensure_ascii=False, indent=2))
                print("字段:", list(data.keys()))
            """) },
            "解析 JSON 并格式化输出"
        ),
        Template(
            "网页正文提纯", listOf("网页", "抓取", "正文", "提纯", "爬"), "python",
            { py("""
                import re, urllib.request
                url = "https://example.com"
                html = urllib.request.urlopen(url, timeout=8).read().decode("utf-8", "ignore")
                html = re.sub(r"(?is)<(script|style).*?</\1>", "", html)
                text = re.sub(r"(?s)<[^>]+>", " ", html)
                text = re.sub(r"\s+", " ", text).strip()
                print("字数:", len(text))
                print(text[:500])
            """) },
            "抓取网页并剥离标签，只留正文"
        ),
        Template(
            "哈希计算", listOf("哈希", "摘要", "md5", "sha", "校验"), "python",
            { py("""
                import hashlib
                data = b"shadow of all things"
                print("md5   :", hashlib.md5(data).hexdigest())
                print("sha256:", hashlib.sha256(data).hexdigest())
            """) },
            "计算 MD5 与 SHA-256 摘要"
        ),
        Template(
            "正则提取", listOf("正则", "提取", "匹配"), "python",
            { py("""
                import re
                text = "订单 A123 金额 88 元，订单 B456 金额 120 元"
                print("订单号:", re.findall(r"[A-Z]\d{3}", text))
                print("金额:", re.findall(r"\d+", text))
            """) },
            "用正则抽取编号与数字"
        ),
        Template(
            "随机抽取", listOf("随机", "抽签", "抽奖", "洗牌"), "python",
            { py("""
                import random
                pool = ["方案一", "方案二", "方案三", "方案四"]
                print("抽取:", random.choice(pool))
                shuffled = pool[:]
                random.shuffle(shuffled)
                print("洗牌:", shuffled)
            """) },
            "从候选池随机抽取并洗牌"
        ),
        Template(
            "Base64 编解码", listOf("base64", "编码", "解码"), "python",
            { py("""
                import base64
                raw = "影子意识".encode("utf-8")
                enc = base64.b64encode(raw).decode()
                print("编码:", enc)
                print("还原:", base64.b64decode(enc).decode("utf-8"))
            """) },
            "UTF-8 文本与 Base64 互转"
        ),
        Template(
            "内存与设备信息", listOf("内存", "设备", "机型", "系统版本"), "python",
            { py("""
                import os, platform, sys
                print("Python:", platform.python_version())
                print("平台:", sys.platform)
                print("CPU 数:", os.cpu_count())
            """) },
            "读取 Python 版本、平台与 CPU 核数"
        ),
        Template(
            "进制转换", listOf("进制", "二进制", "十六进制", "转换"), "python",
            { py("""
                n = 2026
                print("十进制:", n)
                print("二进制:", bin(n))
                print("八进制:", oct(n))
                print("十六进制:", hex(n))
            """) },
            "十进制与二/八/十六进制互转"
        )
    )

    private val jsTemplates = listOf(
        Template(
            "JS 表达式求值", listOf("js", "javascript", "表达式"), "js",
            { "const tools = 66;\n`工具 \${tools} 项，两倍 \${tools * 2}`" },
            "在 Rhino JS 沙箱里求值一个表达式"
        ),
        Template(
            "JS JSON 提取", listOf("js对象", "js json"), "js",
            { "const o = {skills: 9568, domains: 77};\nJSON.stringify({技能: o.skills, 领域: o.domains})" },
            "在 Rhino JS 沙箱里拼装并序列化 JSON"
        ),
        Template(
            "界面操作脚本", listOf("点击", "界面", "自动化", "打卡", "打开应用"), "js",
            {
                """
                var before = screen();
                print("当前界面字数：" + before.length);
                clickText("设置");
                wait(800);
                var after = screen();
                print("点击后界面已变化：" + (after !== before));
                """.trimIndent()
            },
            "用脚本 API 读屏、点按界面文字并复核界面变化"
        )
    )

    /** 返回命中的模板；未命中返回 null（调用方应如实告知用户，不要伪造）。 */
    fun compose(goal: String): Draft? {
        val text = goal.lowercase()
        if (text.isBlank()) return null
        val runtimeHintJs = text.contains("js") || text.contains("javascript") || text.contains("quickjs")
        val pool = if (runtimeHintJs) jsTemplates + templates else templates + jsTemplates
        val hit = pool.firstOrNull { t -> t.keywords.any { text.contains(it) } } ?: return null
        return Draft(hit.runtime, hit.build(goal), hit.explanation, hit.name)
    }

    val templateNames: List<String> get() = (templates + jsTemplates).map { it.name }
}
