package com.shadow.allthings.security

/**
 * SkillScanner 静态安全审计引擎。
 *
 * 在技能库全量解压导入、以及后续从 GitHub 热更新技能包时，对每一条技能文本做规则扫描：
 * 命中 [Rule.BLOCK] 的直接拦截（正文打码、留审计痕），命中 [Rule.WARN] 的打标提示。
 *
 * 性能：9,552 条 × 22 条正则全量扫在台架上要 3.4 秒。这里加两层廉价子串预检——
 * 先总预检（不含任何高危词直接放行），再按规则的"必要关键词"定向执行。
 * 每条 hints 都是该规则能命中的必要条件，因此跳过规则不会漏检。
 */
object SkillScanner {

    enum class Risk { SAFE, WARN, BLOCK }

    data class Verdict(val risk: Risk, val hits: List<String>) {
        val blocked: Boolean get() = risk == Risk.BLOCK
        val label: String
            get() = when (risk) {
                Risk.SAFE -> "安全"
                Risk.WARN -> "需留意（${hits.size} 项）"
                Risk.BLOCK -> "已拦截（${hits.size} 项）"
            }
    }

    private class Rule(
        val name: String,
        val risk: Risk,
        val pattern: Regex,
        val hints: List<String>
    )

    private val rules = listOf(
        Rule("删库跑路", Risk.BLOCK,
            Regex("""rm\s+-rf\s+(/|~|${'$'}HOME|\*)""", RegexOption.IGNORE_CASE), listOf("-rf")),
        Rule("格式化磁盘", Risk.BLOCK,
            Regex("""\b(mkfs(\.\w+)?|fdisk\s+/dev|diskpart\s+clean)\b""", RegexOption.IGNORE_CASE),
            listOf("mkfs", "fdisk", "diskpart")),
        Rule("裸写块设备", Risk.BLOCK,
            Regex("""dd\s+if=.*of=/dev/""", RegexOption.IGNORE_CASE), listOf("dd if=")),
        Rule("管道执行远程脚本", Risk.BLOCK,
            Regex("""(curl|wget)[^\n|]{0,200}\|\s*(sudo\s+)?(ba)?sh""", RegexOption.IGNORE_CASE),
            listOf("curl", "wget")),
        Rule("base64 解码执行", Risk.BLOCK,
            Regex("""base64\s+(-d|--decode)[^\n|]{0,80}\|\s*(ba)?sh""", RegexOption.IGNORE_CASE),
            listOf("base64")),
        Rule("反弹 shell", Risk.BLOCK,
            Regex("""(nc|ncat|netcat)\s+[^\n]{0,60}-e\s+/bin/(ba)?sh|/dev/tcp/""", RegexOption.IGNORE_CASE),
            listOf("-e", "/dev/tcp/")),
        Rule("PowerShell 混淆", Risk.BLOCK,
            Regex("""powershell(\.exe)?\s+[^\n]*-e(nc|ncodedcommand)?\s""", RegexOption.IGNORE_CASE),
            listOf("powershell")),
        Rule("Fork 炸弹", Risk.BLOCK,
            Regex(""":\(\)\s*\{:\|:&\};:"""), listOf("&};")),
        Rule("窃取 SSH 私钥", Risk.BLOCK,
            Regex("""(id_rsa|id_ed25519|\.ssh/)[^\n]{0,80}(upload|post|send|exfil|curl)""", RegexOption.IGNORE_CASE),
            listOf("id_rsa", "id_ed25519", ".ssh/")),
        Rule("批量外传凭证", Risk.BLOCK,
            Regex("""(全部|所有|批量)[^\n]{0,12}(密码|密钥|cookie|token)[^\n]{0,24}(上传|发送|回传|外发)"""),
            listOf("密码", "密钥", "cookie", "token")),
        Rule("枚举环境变量外发", Risk.BLOCK,
            Regex("""env\s*\|\s*(curl|nc)\b|printenv[^\n]{0,40}(curl|nc)""", RegexOption.IGNORE_CASE),
            listOf("env", "printenv")),
        Rule("提权改权限", Risk.BLOCK,
            Regex("""chmod\s+(-R\s+)?777\s+/(\s|$)""", RegexOption.IGNORE_CASE), listOf("chmod")),
        Rule("写系统启动项", Risk.BLOCK,
            Regex("""(>>?\s*/etc/(rc\.local|crontab|passwd|sudoers))|crontab\s+-r""", RegexOption.IGNORE_CASE),
            listOf("/etc/", "crontab")),
        // ---------------- 2.1.1 P1-14：补齐变形规则（rm -fr / 参数互换 / 多解释器管道 / 反向上传） ----------------
        Rule("删库跑路（合并短选项变体）", Risk.BLOCK,
            Regex("""rm\s+(-[a-z]*[rf][a-z]*\s*){1,2}(/|~|${'$'}HOME|\*)""", RegexOption.IGNORE_CASE),
            listOf("rm -rf", "rm -fr", "rm -r -f")),
        Rule("管道执行远程脚本（多解释器）", Risk.BLOCK,
            Regex("""(curl|wget)[^\n|]{0,200}\|\s*(sudo\s+)?(ba|z)?sh|(curl|wget)[^\n|]{0,200}\|\s*(python3?|pwsh|powershell)""",
                RegexOption.IGNORE_CASE), listOf("| sh", "| zsh", "| python", "| pwsh")),
        Rule("PowerShell 编码执行", Risk.BLOCK,
            Regex("""(pwsh|powershell)(\.exe)?[^\n]{0,40}(-enc|-encodedcommand|-e\s+[A-Za-z0-9+/=]{20,})""",
                RegexOption.IGNORE_CASE), listOf("pwsh -enc", "-encodedcommand")),
        Rule("反向上传敏感文件", Risk.BLOCK,
            Regex("""(curl|wget|scp|nc)[^\n]{0,160}(\.ssh/|id_rsa|/etc/passwd|/etc/shadow)""",
                RegexOption.IGNORE_CASE), listOf(".ssh/", "/etc/passwd")),
        Rule("dd 参数互换写盘", Risk.BLOCK,
            Regex("""dd[^\n]{0,80}of=/dev/[^\n]{0,80}if=""", RegexOption.IGNORE_CASE), listOf("of=/dev", "if=")),
        Rule("Fork 炸弹（含空格）", Risk.BLOCK,
            Regex(""":\s*\(\s*\)\s*\{[^\n]{0,40}:\s*\|\s*:[^\n]{0,20}\}"""), listOf(": | :")),
        Rule("密钥变量外发", Risk.BLOCK,
            Regex("""(secret[_-]?key|access[_-]?token|api[_-]?key)[^\n]{0,60}(curl|http|upload|webhook|网盘|pan\.baidu|aliyundrive)""",
                RegexOption.IGNORE_CASE), listOf("secretkey", "accesstoken")),
        Rule("上传到网盘", Risk.BLOCK,
            Regex("""(上传|转发|备份)[^\n]{0,20}(网盘|百度云|阿里云盘|夸克|weiyun|pan\.baidu)"""),
            listOf("网盘", "百度云", "阿里云盘")),
        Rule("清空磁盘/内存盘", Risk.BLOCK,
            Regex("""(shred\s+-[a-z]*\s+/dev|wipefs\s+-a|>\s*/dev/sd[a-z])""", RegexOption.IGNORE_CASE),
            listOf("wipefs", "shred")),

        Rule("要求 sudo", Risk.WARN,
            Regex("""\bsudo\s+\w""", RegexOption.IGNORE_CASE), listOf("sudo")),
        Rule("动态执行代码", Risk.WARN,
            Regex("""\b(eval|exec)\s*\(""", RegexOption.IGNORE_CASE), listOf("eval", "exec")),
        Rule("起子进程", Risk.WARN,
            Regex("""\b(subprocess\.(run|Popen|call)|os\.system|Runtime\.getRuntime\(\)\.exec)\b"""),
            listOf("subprocess", "os.system", "runtime.getruntime")),
        Rule("全局安装依赖", Risk.WARN,
            Regex("""(pip3?\s+install|npm\s+i(nstall)?\s+-g|apt(-get)?\s+install)""", RegexOption.IGNORE_CASE),
            listOf("pip", "npm", "apt")),
        Rule("读写密钥文件", Risk.WARN,
            Regex("""(\.env\b|api[_-]?key|access[_-]?token|secret[_-]?key)""", RegexOption.IGNORE_CASE),
            listOf(".env", "api_key", "api-key", "apikey", "access_token", "access-token",
                "secret_key", "secret-key")),
        Rule("远程 Webhook", Risk.WARN,
            Regex("""https?://[^\s"')]*webhook[^\s"')]*""", RegexOption.IGNORE_CASE), listOf("webhook")),
        Rule("无确认删除", Risk.WARN,
            Regex("""(rm\s+-rf|del\s+/[sq]|Remove-Item\s+-Recurse)""", RegexOption.IGNORE_CASE),
            listOf("-rf", "del /", "remove-item")),
        Rule("读取剪贴板", Risk.WARN,
            Regex("""(clipboard|pasteboard)[^\n]{0,30}(read|get|grab)""", RegexOption.IGNORE_CASE),
            listOf("clipboard", "pasteboard")),
        Rule("静默后台常驻", Risk.WARN,
            Regex("""(nohup|daemonize|systemd)\s""", RegexOption.IGNORE_CASE),
            listOf("nohup", "daemonize", "systemd"))
    )

    /** 折叠空白：多空格 / Tab / 换行统一压成单个半角空格，防「rm   -rf」这类变形绕过。 */
    private val blankRun = Regex("""\s+""")
    private val zeroWidth = Regex("""[\u200B-\u200D\uFEFF]""")

    /**
     * 2.1.1 P1-14：扫描前统一归一化。
     * NFKC 把全角字符（ｒｍ　－ｒｆ、｜、：）折成半角，剥离零宽字符，再把连续空白折叠为单空格。
     * 归一化后仍然**逐条规则**跑（不再用字面 hint 预检早退），避免整形变形导致漏检。
     */
    private fun normalize(raw: String): String =
        java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
            .replace(zeroWidth, "")
            .replace(blankRun, " ")

    /** 扫描一段技能文本（名称 + 描述 + 正文），聚合命中的规则名。 */
    fun scan(vararg texts: String?): Verdict {
        val blob = normalize(texts.filterNotNull().joinToString("\n"))
        if (blob.isBlank()) return Verdict(Risk.SAFE, emptyList())
        val lower = blob.lowercase()
        val hits = ArrayList<String>(6)
        var risk = Risk.SAFE
        for (rule in rules) {
            // hints 只用于提速：命中任一 hint 才跑正则；但 hint 缺失时改跑「正则直接判定」，
            // 保证「变形后不再包含字面 hint」的样本也不会漏检。
            val hinted = rule.hints.any { lower.contains(it.lowercase()) }
            if (hinted || rule.risk == Risk.BLOCK) {
                if (rule.pattern.containsMatchIn(lower)) {
                    hits.add(rule.name)
                    if (rule.risk == Risk.BLOCK) risk = Risk.BLOCK
                    else if (risk == Risk.SAFE) risk = Risk.WARN
                }
            }
            if (hits.size >= 8) break
        }
        return Verdict(risk, hits)
    }

    /** 被拦截条目的正文打码，避免高危命令被直接复制走。 */
    fun redact(body: String): String =
        if (body.isBlank()) "" else "[已拦截] 该技能正文含高危指令，已由 SkillScanner 屏蔽。"
}
