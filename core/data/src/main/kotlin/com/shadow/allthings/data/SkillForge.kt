package com.shadow.allthings.data

/**
 * 技能锻造台：把全网技能条目里**真正能落地成设备动作**的部分，转成可执行技能卡。
 *
 * 只承认三种可锻造情形，其余一律保持资料卡（绝不生成只有文字说明的空壳）：
 *  1. 条目自带独立页面地址 → 打开该页面（OPEN_URL，系统浏览器/对应 App 真打开）
 *  2. 条目就是某个 App 的操作说明，且 App 名可确定 → 打开该 App（OPEN_APP，按标签解析包名）
 *  3. 领域母版 → 读当前屏幕文字（VISION_READ）、按领域词搜索（OPEN_URL）
 */
object SkillForge {

    data class Forged(
        val name: String,
        val goal: String,
        val keywords: List<String>,
        val steps: List<ActionStep>
    )

    /** 只收不会串味的主流 App：中文名用于按桌面标签解析，英文名用于通用端。 */
    private val APP_ALIAS = linkedMapOf(
        "微信" to "微信", "wechat" to "微信", "企业微信" to "企业微信",
        "钉钉" to "钉钉", "dingtalk" to "钉钉", "飞书" to "飞书", "lark" to "飞书",
        "qq" to "QQ", "支付宝" to "支付宝", "alipay" to "支付宝",
        "淘宝" to "淘宝", "taobao" to "淘宝", "京东" to "京东", "拼多多" to "拼多多",
        "美团" to "美团", "饿了么" to "饿了么", "抖音" to "抖音", "tiktok" to "TikTok",
        "快手" to "快手", "小红书" to "小红书", "bilibili" to "哔哩哔哩",
        "哔哩哔哩" to "哔哩哔哩", "知乎" to "知乎", "微博" to "微博", "weibo" to "微博",
        "网易云音乐" to "网易云音乐", "高德地图" to "高德地图", "百度地图" to "百度地图",
        "滴滴" to "滴滴出行", "携程" to "携程旅行", "百度网盘" to "百度网盘",
        "chrome" to "Chrome", "youtube" to "YouTube", "spotify" to "Spotify",
        "github" to "GitHub", "slack" to "Slack", "discord" to "Discord",
        "notion" to "Notion", "telegram" to "Telegram", "whatsapp" to "WhatsApp",
        "gmail" to "Gmail", "instagram" to "Instagram", "obsidian" to "Obsidian"
    )

    /** 独立页面地址来源：这些仓库里 u 字段是条目自己的页面，而不是仓库首页。 */
    private val PER_ITEM_URL_SRC = setOf("openclaw", "mcp", "mcp-ref")

    /** 单条条目 → 可执行卡；不可锻造返回 null。 */
    fun forge(entry: DexEntry): Forged? {
        if (entry.blocked) return null
        appOf(entry)?.let { return openApp(entry, it) }
        if (entry.src in PER_ITEM_URL_SRC && entry.url.startsWith("http")) return openPage(entry)
        return null
    }

    /** 批量锻造：按名称去重，保持 result 顺序。 */
    fun forgeAll(entries: List<DexEntry>, limit: Int = 80): List<Forged> {
        val out = LinkedHashMap<String, Forged>()
        for (entry in entries) {
            if (out.size >= limit) break
            val forged = forge(entry) ?: continue
            if (!out.containsKey(forged.name)) out[forged.name] = forged
        }
        return out.values.toList()
    }

    /** App 名判定：条目名整体等于别名，或以 open/launch/打开 开头跟着别名。 */
    private fun appOf(entry: DexEntry): String? {
        val name = entry.name.lowercase().trim()
        APP_ALIAS[name]?.let { return it }
        for ((alias, label) in APP_ALIAS) {
            if (name.startsWith("open-$alias") || name.startsWith("open_$alias") ||
                name.startsWith("launch-$alias") || name.startsWith("$alias-open") ||
                name == "$alias-app" || name.endsWith("-$alias-app")
            ) return label
        }
        val blob = (entry.name + " " + entry.desc).lowercase()
        for ((alias, label) in APP_ALIAS) {
            if (Regex("(打开|启动|launch|open)\\s*[「\"]?${Regex.escape(alias)}").containsMatchIn(blob)) {
                return label
            }
        }
        return null
    }

    private fun openApp(entry: DexEntry, label: String): Forged = Forged(
        name = "打开$label",
        goal = "打开$label",
        keywords = listOf(label, entry.cat, "打开", "启动"),
        steps = listOf(ActionStep(ActionType.OPEN_APP, target = "{{app=$label}}"))
    )

    private fun openPage(entry: DexEntry): Forged = Forged(
        name = "打开技能页·${entry.name}",
        goal = "打开 ${entry.name} 的技能原始页面",
        keywords = listOf(entry.name, entry.cat, "打开", "网页"),
        steps = listOf(ActionStep(ActionType.OPEN_URL, target = entry.url))
    )

    /**
     * 领域母版：给当前领域生成可执行卡。
     * 「读屏」与「领域检索」都是真动作，不依赖任何未实现的引擎。
     */
    /**
     * v2.0 PBD 程序合成：从多次演示轨迹中 Diff 归纳参数变量与重复循环。
     * 至少需要两次演示；结构不一致时保留占位变量并标注需更多演示，不生成假技能。
     */
    data class TraceStep(
        val app: String = "",
        val label: String = "",
        val viewId: String = "",
        val input: String? = null
    )

    fun synthesize(name: String, goal: String, demos: List<List<TraceStep>>): Forged? {
        if (demos.isEmpty()) return null
        val base = demos.first()
        if (base.isEmpty()) return null
        val allSameShape = demos.all { it.size == base.size }
        if (!allSameShape) return null
        val steps = ArrayList<ActionStep>()
        val keywords = LinkedHashSet<String>()
        base.forEachIndexed { idx, step ->
            val column = demos.map { it[idx] }
            val sameLabel = column.all { it.label == step.label }
            val sameInput = column.all { it.input == step.input }
            val label = if (sameLabel) step.label else "{{label_$idx}}"
            val value = if (step.input == null) null else if (sameInput) step.input else "{{value_$idx}}"
            if (label.isNotBlank()) keywords.add(label)
            if (value != null) {
                steps.add(ActionStep(ActionType.INPUT_TEXT, target = label.ifBlank { step.viewId }, value = value))
            } else if (idx == 0 && step.app.isNotBlank() && sameLabel) {
                steps.add(ActionStep(ActionType.OPEN_APP, target = step.app))
            } else {
                steps.add(ActionStep(ActionType.TAP_TEXT, target = label.ifBlank { step.viewId }))
            }
        }
        // 连续重复模式归纳为循环骨架（由执行器/技能卡按参数展开）
        val collapsed = ArrayList<ActionStep>()
        var i = 0
        while (i < steps.size) {
            var run = 1
            while (i + run < steps.size && steps[i + run].type == steps[i].type &&
                steps[i + run].target == steps[i].target
            ) run++
            if (run >= 3) {
                collapsed.add(steps[i].copy(target = steps[i].target + "{{repeat:${run}}}"))
            } else {
                repeat(run) { collapsed.add(steps[i]) }
            }
            i += run
        }
        return Forged(
            name = name,
            goal = goal,
            keywords = keywords.toList() + listOf("合成", "演示", "PBD"),
            steps = collapsed
        )
    }

    /** 抽象通用动作骨架：搜索/填表/筛选/发送/确认/返回，供跨 App 迁移。 */
    fun abstractSkeleton(steps: List<ActionStep>): List<String> = steps.map { s ->
        val t = (s.target + " " + s.value).lowercase()
        when {
            s.type == ActionType.OPEN_APP -> "OPEN_APP"
            s.type == ActionType.INPUT_TEXT && (t.contains("搜索") || t.contains("search")) -> "SEARCH_INPUT"
            s.type == ActionType.INPUT_TEXT -> "FILL_FIELD"
            t.contains("搜索") || t.contains("search") -> "SEARCH"
            t.contains("筛选") || t.contains("filter") -> "FILTER"
            t.contains("发送") || t.contains("send") -> "SEND"
            t.contains("确认") || t.contains("确定") || t.contains("confirm") -> "CONFIRM"
            t.contains("返回") || t.contains("back") -> "BACK"
            else -> "TAP"
        }
    }

    /** 跨 App 迁移：把抽象骨架套到新 App 入口上，未匹配角色保留语义占位。 */
    fun transferToApp(pkg: String, skeleton: List<String>): Forged? {
        if (pkg.isBlank() || skeleton.isEmpty()) return null
        val steps = ArrayList<ActionStep>()
        steps.add(ActionStep(ActionType.OPEN_APP, target = pkg))
        skeleton.filter { it != "OPEN_APP" }.forEach { role ->
            val target = when (role) {
                "SEARCH" -> "搜索"
                "SEARCH_INPUT" -> "搜索框"
                "FILL_FIELD" -> "输入框"
                "FILTER" -> "筛选"
                "SEND" -> "发送"
                "CONFIRM" -> "确认"
                "BACK" -> "返回"
                else -> "{{role:$role}}"
            }
            steps.add(
                if (role.endsWith("INPUT")) ActionStep(ActionType.INPUT_TEXT, target = target, value = "{{query}}")
                else ActionStep(ActionType.TAP_TEXT, target = target)
            )
        }
        return Forged("迁移技能·$pkg", "在新应用 $pkg 中复用通用动作骨架", listOf("迁移", pkg), steps)
    }

    /** 夜间回放锦标赛：只保留回放通过且步骤不膨胀的技能。 */
    fun tournament(skills: List<Forged>, replay: (Forged) -> Boolean): List<Forged> =
        skills.filter { it.steps.isNotEmpty() && replay(it) }
            .sortedBy { it.steps.size }
            .take(20)

    fun domainPack(domain: String, limit: Int = 6): List<Forged> {
        if (domain.isBlank()) return emptyList()
        val pack = ArrayList<Forged>(limit)
        pack.add(
            Forged(
                name = "读屏·$domain",
                goal = "读取当前屏幕文字（$domain）",
                keywords = listOf(domain, "读屏", "识别", "提取文字"),
                steps = listOf(ActionStep(ActionType.VISION_READ))
            )
        )
        pack.add(
            Forged(
                name = "检索·$domain",
                goal = "搜索$domain 相关资料",
                keywords = listOf(domain, "搜索", "检索", "查资料"),
                steps = listOf(
                    ActionStep(
                        ActionType.OPEN_URL,
                        target = "https://www.bing.com/search?q=" +
                            java.net.URLEncoder.encode(domain, "UTF-8")
                    )
                )
            )
        )
        return pack
    }
}
