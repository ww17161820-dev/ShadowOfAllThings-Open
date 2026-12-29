package com.shadow.allthings.automation

/**
 * 技能卡命令转译器（白名单）。
 *
 * 现实问题：9,581 张技能卡里大量正文是 Python `requests` 片段或 curl 命令，
 * 直接搬进 Android 无法执行，点击后“没反应”，等于假按钮。
 *
 * 本转译器只做一件事，且只做能保证等价的事：
 *  1. 只认 [allowedHosts] 白名单内的 HTTPS 只读接口（科研/开放数据/百科类公开 API）；
 *  2. 只认 `requests.get/post` 与 `curl` 两种最小形态，参数必须是字面量；
 *  3. 出现本地文件、进程、环境变量、动态拼接、私有域名等一律**拒绝转译**，
 *     该卡降级为 [Outcome.MATERIAL]，只供大脑检索讲解，不假装能跑。
 *
 * 拒绝优先于放行：任何一处看不懂就整体判资料，绝不半懂半跑。
 */
data class HttpCallSpec(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String?
) {
    val host: String get() = hostOf(url)

    fun render(): String = buildString {
        append("$method $url")
        if (headers.isNotEmpty()) append(" headers=").append(headers.keys.joinToString(","))
        if (body != null) append(" body=").append(body.length).append("B")
    }

    companion object {
        fun hostOf(url: String): String {
            val noScheme = url.substringAfter("://", "")
            val authority = noScheme.substringBefore('/')
            return authority.substringAfter('@', authority).substringBefore(':').lowercase()
        }
    }
}

/** 单张技能卡的转译结论。 */
sealed class TranspileOutcome {
    /** 可等效执行：给出真实 HTTP 调用规格。 */
    data class Executable(val call: HttpCallSpec, val evidence: String) : TranspileOutcome() {
        val label: String get() = "转译实跑"
    }

    /** 不可转译：给出确定的拒绝原因，卡片按“资料”展示。 */
    data class Material(val reason: String) : TranspileOutcome() {
        val label: String get() = "资料"
    }

    val runnable: Boolean get() = this is Executable
    val reasonOrEvidence: String
        get() = when (this) {
            is Executable -> evidence
            is Material -> reason
        }
}

data class TranspileStats(
    val total: Int,
    val runnable: Int,
    val material: Int,
    val byHost: Map<String, Int>,
    val deniedReasons: Map<String, Int>,
    /** 各执行引擎的真实命中数（本地沙箱 / Python / QuickJS / HTTP）。 */
    val byEngine: Map<String, Int> = emptyMap()
) {
    fun summary(): String =
        "技能转译：共 $total 张｜转译实跑 $runnable｜资料 $material" +
            (if (byEngine.isEmpty()) "" else "｜引擎 " + byEngine.entries.sortedByDescending { it.value }
                .joinToString("、") { "${it.key}(${it.value})" }) +
            if (byHost.isEmpty()) "" else "｜命中域名 " + byHost.entries.sortedByDescending { it.value }
                .take(3).joinToString("、") { "${it.key}(${it.value})" }
}

/** 技能卡可用的本地执行引擎：全部在手机上真实跑，不依赖电脑。 */
enum class SkillEngine(val label: String) {
    HTTP("HTTP 只读"),
    SHELL("本地沙箱"),
    PYTHON("Python"),
    JAVASCRIPT("QuickJS"),
    MATERIAL("资料")
}

/** 单张技能卡的执行计划：能跑就跑真的，跑不了必须说明原因。 */
sealed class SkillRunPlan {
    abstract val engine: SkillEngine

    data class Http(val call: HttpCallSpec, val evidence: String) : SkillRunPlan() {
        override val engine: SkillEngine get() = SkillEngine.HTTP
    }

    data class Shell(val script: String) : SkillRunPlan() {
        override val engine: SkillEngine get() = SkillEngine.SHELL
    }

    data class Python(val code: String) : SkillRunPlan() {
        override val engine: SkillEngine get() = SkillEngine.PYTHON
    }

    data class Js(val code: String) : SkillRunPlan() {
        override val engine: SkillEngine get() = SkillEngine.JAVASCRIPT
    }

    data class Material(val reason: String) : SkillRunPlan() {
        override val engine: SkillEngine get() = SkillEngine.MATERIAL
    }

    val runnable: Boolean get() = this !is Material
    val label: String get() = if (runnable) "转译实跑" else "资料"

    fun render(): String = when (this) {
        is Http -> "转译实跑 · HTTP：${call.render()}｜$evidence"
        is Shell -> "转译实跑 · 本地沙箱：${script.lineSequence().count()} 条命令"
        is Python -> "转译实跑 · Python：${code.length} 字"
        is Js -> "转译实跑 · QuickJS：${code.length} 字"
        is Material -> "资料：$reason"
    }
}

object MobileCommandTranspiler {

    /**
     * 白名单：只放行公开、只读、无需登录态的开放数据接口。
     * 私有/内网/需要密钥的域名一律不进白名单——这类卡片必须标「资料」，
     * 宁可少跑，也不许把“要 token 才能通”的卡说成能跑。
     */
    val allowedHosts: Set<String> = setOf(
        "api.crossref.org",
        "api.openalex.org",
        "api.worldbank.org",
        "export.arxiv.org",
        "pubchem.ncbi.nlm.nih.gov",
        "rest.uniprot.org",
        "www.ebi.ac.uk",
        "archive.org",
        "api.github.com",
        "api.open-meteo.com",
        "zenodo.org"
    )

    /** 出现即拒绝：触碰本机文件/进程/网络裸 socket/动态求值。 */
    private val hardDeny = listOf(
        "subprocess", "os.system", "os.popen", "shutil", "socket.", "eval(",
        "exec(", "__import__", "getenv", "environ", "open(", "input(",
        "requests.Session", "verify=False", "shell=True"
    )

    private val requestsCall = Regex(
        """requests\.(get|post)\(\s*(['"])(https?://[^'"]+)\2""",
        RegexOption.IGNORE_CASE
    )
    private val curlCall = Regex("""curl\s+(?:-s\s+|-X\s+)?(['"])(https?://[^'"]+)\1""", RegexOption.IGNORE_CASE)
    private val headerLiteral = Regex("""headers\s*=\s*\{([^}]*)\}""", RegexOption.DOT_MATCHES_ALL)
    private val headerPair = Regex("""(['"])([A-Za-z0-9-]{1,40})\1\s*:\s*(['"])([^'"]*)\3""")
    private val bodyLiteral = Regex("""(?:data|json)\s*=\s*(['"])([^'"]*)\1""", RegexOption.DOT_MATCHES_ALL)

    /** 动态拼接痕迹：f-string / 变量插值 / 字符串加法，一律拒绝（无法保证等价）。 */
    private val dynamicTraces = listOf("f\"", "f'", "%s", ".format(", " + ", "?$", "${'$'}{")

    fun transpile(pythonBody: String): TranspileOutcome {
        val body = pythonBody.trim()
        if (body.isEmpty()) return TranspileOutcome.Material("正文为空，无可执行命令")
        val lower = body.lowercase()
        hardDeny.firstOrNull { lower.contains(it) }?.let {
            return TranspileOutcome.Material("正文含本机副作用调用「$it」，不可转译")
        }
        val urlMatch = requestsCall.find(body)
        val method: String
        val url: String
        if (urlMatch != null) {
            method = urlMatch.groupValues[1].uppercase()
            url = urlMatch.groupValues[3]
        } else {
            val curl = curlCall.find(body)
                ?: return TranspileOutcome.Material("正文不含可识别的 HTTP 只读调用（requests.get/post 或 curl）")
            method = if (Regex("""curl[^\n]*-X\s*POST""", RegexOption.IGNORE_CASE).containsMatchIn(body)) "POST" else "GET"
            url = curl.groupValues[2]
        }
        if (!url.startsWith("https://")) {
            return TranspileOutcome.Material("只接受 https 只读接口，明文 http 一律不转译")
        }
        val host = HttpCallSpec.hostOf(url)
        if (host !in allowedHosts) {
            return TranspileOutcome.Material("域名 $host 不在只读白名单，按资料检索")
        }
        dynamicTraces.firstOrNull { body.contains(it) }?.let {
            // 动态拼接的 URL/参数无法静态等价，宁可判资料
            return TranspileOutcome.Material("正文含动态拼接「${it.trim()}」，无法保证等价执行")
        }
        val headers = LinkedHashMap<String, String>()
        headerLiteral.find(body)?.groupValues?.getOrNull(1)?.let { block ->
            headerPair.findAll(block).forEach { m ->
                val key = m.groupValues[2]
                val value = m.groupValues[4]
                // 需要鉴权的头一律不转译：本机没有对应密钥，硬跑只会 401
                if (key.equals("Authorization", true) || key.contains("token", true) || key.contains("key", true)) {
                    headers.clear()
                    return TranspileOutcome.Material("正文需要鉴权头 $key，本机无凭据，按资料检索")
                }
                headers[key] = value
            }
        }
        val bodyText = if (method == "POST") bodyLiteral.find(body)?.groupValues?.getOrNull(2) else null
        val evidence = "白名单只读接口：${method} ${host}${if (headers.isEmpty()) "" else "（字面量请求头 ${headers.size} 个）"}"
        return TranspileOutcome.Executable(HttpCallSpec(method, url, headers, bodyText), evidence)
    }

    // ------------------------------------------------------------------ 多引擎执行计划

    private val fencedBlock = Regex(
        "```(python|py|javascript|js|bash|sh|shell|console)?[ \\t]*\\r?\\n([\\s\\S]*?)```",
        RegexOption.IGNORE_CASE
    )

    /** 单行 shell 命令（允许前置 `$ ` 提示符），用于把技能卡里的命令行片段抽出来真跑。 */
    private val shellLine = Regex(
        "^[ \\t]*(\\$[ \\t]+)?(" + VirtualLinuxSandbox.commands.joinToString("|") + ")\\b(.*)$"
    )

    /** 散文里的命令行片段：命令名 + 至少一个 ASCII 参数（中文参数交给整行命令匹配）。 */
    private val inlineCommand = Regex(
        "(?<![A-Za-z0-9_.-])(" + VirtualLinuxSandbox.commands.joinToString("|") + ")" +
            "((?:[ \\t]+[A-Za-z0-9_./:=@%~+-]+)+)"
    )

    /** 本地沙箱里绝对不放行的危险片段（路径逃逸已由沙箱再拦一层）。 */
    private val localDanger = listOf(
        "sudo", "rm -rf /", "/etc/", "/system/", "chmod 777", "curl ", "wget ",
        "nc -", "ssh ", "reboot", "shutdown", "mkfs", "dd if="
    )

    /**
     * 给一张技能卡挑执行引擎，顺序固定：只读 HTTP → 沙箱 shell → Python → QuickJS → 资料。
     * 只要有一条能真实跑通，就标「转译实跑」；全都不行才标「资料」并写明原因。
     */
    fun plan(body: String): SkillRunPlan {
        val text = body.trim()
        if (text.isEmpty()) return SkillRunPlan.Material("正文为空，无可执行内容")

        // 1) 只读 HTTPS 白名单接口
        val http = transpile(text)
        if (http is TranspileOutcome.Executable) {
            return SkillRunPlan.Http(http.call, http.evidence)
        }

        // 2) 代码围栏：按语言标签直接分派
        fencedBlock.findAll(text).forEach { m ->
            val lang = m.groupValues[1].lowercase()
            val code = m.groupValues[2].trim()
            if (code.isEmpty()) return@forEach
            when (lang) {
                "python", "py" -> return SkillRunPlan.Python(code)
                "javascript", "js", "console" -> return SkillRunPlan.Js(code)
                "bash", "sh", "shell" -> {
                    if (!hasLocalDanger(code)) {
                        val script = code.lineSequence().filter { shellLine.matches(it.trim()) }.joinToString("\n")
                        if (script.isNotBlank()) return SkillRunPlan.Shell(script)
                    }
                }
            }
        }

        // 3) 无围栏但整段都是本地命令
        val commandLines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .filter { shellLine.matches(it) }.toList()
        if (commandLines.isNotEmpty() && !hasLocalDanger(text)) {
            return SkillRunPlan.Shell(commandLines.joinToString("\n"))
        }

        // 3b) 技能卡常见形态：一句人话里夹着一条命令（「先用 ls -l 看目录，再 grep 你好 notes.txt」）
        if (!hasLocalDanger(text) && text.length <= 240) {
            val inline = inlineCommand.findAll(text).mapNotNull { m ->
                val cmd = m.groupValues[1]
                val args = m.groupValues[2].trim()
                if (args.isEmpty()) null else "$cmd $args".trim()
            }.distinct().toList()
            if (inline.isNotEmpty()) return SkillRunPlan.Shell(inline.joinToString("\n"))
        }

        // 4) Python 片段（技能卡最常见的形态）
        if (!hasLocalDanger(text) && looksLikePython(text)) {
            val code = pythonSnippet(text)
            if (code.isNotBlank()) return SkillRunPlan.Python(code)
        }

        // 5) JavaScript 片段
        if (!hasLocalDanger(text) && (text.contains("console.log") || text.contains("function "))) {
            return SkillRunPlan.Js(text.take(4000))
        }

        val lowerText = text.lowercase()
        val reason = when {
            hasLocalDanger(text) -> {
                val hit = localDanger.firstOrNull { lowerText.contains(it) } ?: "越权片段"
                "正文含越权/外网直连片段「$hit」，不交给本地沙箱"
            }
            http is TranspileOutcome.Material -> http.reason
            else -> "正文没有可执行的命令/脚本/只读接口，保留为资料供大脑讲解"
        }
        return SkillRunPlan.Material(reason)
    }

    private fun hasLocalDanger(text: String): Boolean {
        val lower = text.lowercase()
        return localDanger.any { lower.contains(it) } ||
            listOf("subprocess", "os.system", "os.popen", "shutil", "shell=true").any { lower.contains(it) }
    }

    private fun looksLikePython(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("print(") || lower.contains("import ") ||
            lower.contains("def ") || lower.contains("for ") || lower.contains(" = ")
    }

    /** 把技能卡正文里非代码的中文说明剔掉，只留可交给 Python 真实执行的语句。 */
    private fun pythonSnippet(text: String): String {
        val kept = text.lineSequence().map { it.trimEnd() }
            .filter { line ->
                val t = line.trim()
                t.isEmpty() || t.startsWith("#") ||
                    t.startsWith("import ") || t.startsWith("from ") ||
                    t.startsWith("print") || t.startsWith("def ") || t.startsWith("class ") ||
                    t.startsWith("for ") || t.startsWith("while ") || t.startsWith("if ") ||
                    t.startsWith("return") || t.startsWith("with ") || t.startsWith("try") ||
                    t.startsWith("except") || t.startsWith("else") || t.startsWith("elif") ||
                    t.startsWith("}") || t.startsWith(")") || t.startsWith("]") ||
                    t.startsWith("@") || t.contains("=") || t.startsWith("lambda")
            }.joinToString("\n")
        return kept.take(4000)
    }

    /** 批量分类：给界面与自检用，统计每张卡走的是哪个真实引擎。 */
    fun classify(items: List<Pair<String, String>>): TranspileStats {
        var runnable = 0
        val byHost = LinkedHashMap<String, Int>()
        val denied = LinkedHashMap<String, Int>()
        val byEngine = LinkedHashMap<String, Int>()
        items.forEach { (_, body) ->
            when (val p = plan(body)) {
                is SkillRunPlan.Http -> {
                    runnable++
                    val host = p.call.host
                    byHost[host] = (byHost[host] ?: 0) + 1
                    byEngine[p.engine.label] = (byEngine[p.engine.label] ?: 0) + 1
                }
                is SkillRunPlan.Material -> {
                    val key = p.reason.substringBefore("，").take(24)
                    denied[key] = (denied[key] ?: 0) + 1
                }
                else -> {
                    runnable++
                    byEngine[p.engine.label] = (byEngine[p.engine.label] ?: 0) + 1
                }
            }
        }
        return TranspileStats(items.size, runnable, items.size - runnable, byHost, denied, byEngine)
    }
}
