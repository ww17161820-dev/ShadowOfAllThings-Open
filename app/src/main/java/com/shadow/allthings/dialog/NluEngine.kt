package com.shadow.allthings.dialog

import com.shadow.allthings.automation.ActionComposer
import com.shadow.allthings.data.KnowledgeLibrary

enum class ShadowIntent {
    GREETING,
    SELF_INTRO,
    HELP,
    STATUS,
    SEARCH_KB,
    LIST_KB,
    RUN_SKILL,
    OPEN_APP,
    UI_ACTION,
    INPUT_TEXT,
    SCAN_LAN,
    DEVICE_PROBE,
    SCHEDULE,
    WORKFLOW,
    SCRIPT,
    SWARM,
    TOOL_RUN,
    TIME_DATE,
    CLEAR_MEMORY,
    CHITCHAT,
    UNKNOWN
}

data class NluResult(
    val intent: ShadowIntent,
    val confidence: Double = 0.7,
    val slots: Map<String, String> = emptyMap(),
    val raw: String = ""
) {
    fun slot(key: String): String? = slots[key]
}

/**
 * 纯本地规则 NLU：意图分类 + 槽位抽取。
 * 参考 Rasa/Leon/Mycroft 的意图-实体分层思路，零模型、零联网、毫秒级。
 */
class NluEngine {

    fun parse(input: String): NluResult {
        val text = input.trim()
        if (text.isEmpty()) return NluResult(ShadowIntent.UNKNOWN, 0.1, raw = text)
        val lower = text.lowercase()

        if (containsAny(lower, "清空记忆", "清除记忆", "清空聊天", "清除聊天", "清空数据库", "清空记录", "删掉所有")) {
            return NluResult(ShadowIntent.CLEAR_MEMORY, 0.95, raw = text)
        }
        if (containsAny(lower, "七个知识库", "七大知识库", "七库", "知识库有哪些", "列出知识库", "知识库列表", "有哪些知识")) {
            return NluResult(ShadowIntent.LIST_KB, 0.9, raw = text)
        }
        if (containsAny(lower, "自检", "状态如何", "运行状态", "系统状态", "健康检查")) {
            return NluResult(ShadowIntent.STATUS, 0.9, raw = text)
        }
        if (containsAny(lower, "你是谁", "你叫什么", "介绍你自己", "自我介绍", "什么模型", "你是ai", "你是 ai")) {
            return NluResult(ShadowIntent.SELF_INTRO, 0.9, raw = text)
        }
        if (containsAny(lower, "帮助", "指令", "怎么用", "能做什么", "功能列表", "使用说明", "命令")) {
            return NluResult(ShadowIntent.HELP, 0.85, raw = text)
        }
        if (containsAny(lower, "技能卡", "上次怎么", "复用技能", "执行技能", "技能库")) {
            return NluResult(ShadowIntent.RUN_SKILL, 0.8, raw = text)
        }
        if (containsAny(lower, "扫描", "发现设备", "局域网", "附近的设备", "连电脑", "连接电脑", "搜索设备")) {
            val address = extractAddress(text)
            return if (address != null) NluResult(
                ShadowIntent.DEVICE_PROBE, 0.9, mapOf("address" to address), text
            ) else NluResult(ShadowIntent.SCAN_LAN, 0.85, raw = text)
        }
        if (lower.contains("连接")) {
            val address = extractAddress(text)
            if (address != null) return NluResult(ShadowIntent.DEVICE_PROBE, 0.9, mapOf("address" to address), text)
            // 不再把任何“连接”都粗暴扫局域网：蓝牙/智能家居/未知设备先澄清，避免答非所问。
            return NluResult(
                ShadowIntent.UNKNOWN, 0.42,
                mapOf("clarify" to "你是想扫描局域网、连接蓝牙设备，还是打开设备适配器？可以补充“局域网/蓝牙/智能家居”。"),
                text
            )
        }
        if (containsAny(lower, "工作流", "流水线", "积木", "自动执行")) {
            return NluResult(ShadowIntent.WORKFLOW, 0.75, raw = text)
        }
        if (containsAny(lower, "蜂群", "分身", "并行", "拆解任务", "多任务")) {
            return NluResult(ShadowIntent.SWARM, 0.8, raw = text)
        }
        if (containsAny(lower, "定时", "每天", "闹钟", "到点", "整点")) {
            val time = extractTime(text)
            val slots = HashMap<String, String>()
            if (time != null) slots["time"] = time
            return NluResult(ShadowIntent.SCHEDULE, 0.85, slots, text)
        }
        if (containsAny(lower, "脚本", "写段代码", "写个代码", "python", "js ", "javascript", "rhino")) {
            val slots = HashMap<String, String>()
            extractCode(text)?.let { slots["code"] = it }
            slots["runtime"] = if (containsAny(lower, "python", "py")) "python" else "js"
            return NluResult(ShadowIntent.SCRIPT, if (slots.containsKey("code")) 0.9 else 0.75, slots, text)
        }
        // 显式「查知识库/问知识库：X」必须先于时间/日期判定：
        // 否则「查知识库：时间管理」会因为含「时间」被判成问几点，真机上答成了「现在是 23:22…」
        if (lower.contains("知识库") && !lower.contains("全学科")) {
            val library = detectLibrary(lower)
            val query = extractQuery(text)
            val slots = HashMap<String, String>()
            slots["query"] = query.ifBlank { text }
            if (library != null) slots["library"] = library.key
            return NluResult(ShadowIntent.SEARCH_KB, 0.9, slots, text)
        }
        if (containsAny(lower, "几点", "时间", "日期", "几号", "星期几")) {
            return NluResult(ShadowIntent.TIME_DATE, 0.85, raw = text)
        }

        // 知识库优先于动作，但“为什么打不开/连不上”这类操作问题先澄清，避免全被检索吞掉。
        val explicitKb = containsAny(
            lower, "知识库", "查一下", "查查", "资料", "百科", "原理", "排障", "排错",
            "攻略", "技巧", "手册"
        )
        val questionWord = containsAny(lower, "为什么", "是什么", "怎么解决", "如何解决")
        val troubleshootingAction = containsAny(lower, "打不开", "闪退", "连不上", "没反应", "登不上", "点不动", "卡死")
        if (explicitKb || (questionWord && !troubleshootingAction)) {
            val library = detectLibrary(lower)
            val query = extractQuery(text)
            val slots = HashMap<String, String>()
            slots["query"] = query.ifBlank { text }
            if (library != null) slots["library"] = library.key
            return NluResult(ShadowIntent.SEARCH_KB, 0.85, slots, text)
        }
        if (questionWord && troubleshootingAction) {
            return NluResult(
                ShadowIntent.UNKNOWN, 0.45,
                mapOf("clarify" to "你是想让我按排障流程检查，还是查知识库？可以说“排障：${text.take(12)}”或“查知识库：${text.take(12)}”。"),
                text
            )
        }

        // 屏幕动作：交给确定性动作编译器判断
        val composed = com.shadow.allthings.automation.ActionComposer.compose(text)
        if (composed != null) {
            val hasInput = composed.any { it.type == com.shadow.allthings.data.ActionType.INPUT_TEXT }
            val hasTap = composed.any { it.type == com.shadow.allthings.data.ActionType.TAP_TEXT }
            val hasOpen = composed.any { it.type == com.shadow.allthings.data.ActionType.OPEN_APP }
            val intent = when {
                hasOpen -> ShadowIntent.OPEN_APP
                hasInput && !hasTap -> ShadowIntent.INPUT_TEXT
                else -> ShadowIntent.UI_ACTION
            }
            val slots = HashMap<String, String>()
            slots["command"] = text
            extractApp(text)?.let { slots["app"] = it }
            return NluResult(intent, 0.9, slots, text)
        }

        // 口语直连工具箱：说出动作名就该执行，不该回一句"超出词典"
        matchTool(lower)?.let { alias ->
            return NluResult(
                ShadowIntent.TOOL_RUN, 0.88,
                mapOf("tool" to alias.id.toString(), "label" to alias.label),
                text
            )
        }

        if (containsAny(lower, "你好", "hello", "hi", "在吗", "早上好", "晚上好", "嗨")) {
            return NluResult(ShadowIntent.GREETING, 0.9, raw = text)
        }
        if (containsAny(lower, "谢谢", "多谢", "再见", "拜拜", "辛苦了")) {
            return NluResult(ShadowIntent.CHITCHAT, 0.85, raw = text)
        }
        return NluResult(ShadowIntent.UNKNOWN, 0.3, raw = text)
    }

    data class IntentCandidate(val intent: ShadowIntent, val score: Double, val slots: Map<String, String> = emptyMap())

    /** 供总控底座与测试使用的候选评分：不直接硬返回，便于在分差过小时要求澄清。 */
    fun rankCandidates(input: String): List<IntentCandidate> {
        val text = input.trim()
        if (text.isEmpty()) return emptyList()
        val lower = text.lowercase()
        val out = ArrayList<IntentCandidate>()
        if (containsAny(lower, "技能卡", "技能库", "执行技能", "复用技能")) out.add(IntentCandidate(ShadowIntent.RUN_SKILL, 0.82))
        if (containsAny(lower, "扫描", "发现设备", "局域网", "附近的设备", "搜索设备")) out.add(IntentCandidate(ShadowIntent.SCAN_LAN, 0.86))
        if (containsAny(lower, "工作流", "流水线", "积木", "自动执行")) out.add(IntentCandidate(ShadowIntent.WORKFLOW, 0.76))
        if (containsAny(lower, "蜂群", "分身", "并行", "拆解任务", "多任务")) out.add(IntentCandidate(ShadowIntent.SWARM, 0.8))
        if (containsAny(lower, "定时", "每天", "闹钟", "到点", "整点")) out.add(IntentCandidate(ShadowIntent.SCHEDULE, 0.84))
        if (containsAny(lower, "脚本", "写段代码", "写个代码", "python", "javascript", "rhino")) out.add(IntentCandidate(ShadowIntent.SCRIPT, 0.84))
        if (containsAny(lower, "知识库", "查一下", "查查", "资料", "百科", "原理", "排障", "攻略", "手册")) out.add(IntentCandidate(ShadowIntent.SEARCH_KB, 0.86))
        if (ActionComposer.compose(text) != null) out.add(IntentCandidate(ShadowIntent.UI_ACTION, 0.88))
        matchTool(lower)?.let { out.add(IntentCandidate(ShadowIntent.TOOL_RUN, 0.88, mapOf("tool" to it.id.toString(), "label" to it.label))) }
        return out.sortedByDescending { it.score }
    }

    fun needsClarification(input: String): Boolean {
        val ranked = rankCandidates(input)
        return ranked.size > 1 && ranked[0].score - ranked[1].score < 0.08
    }

    fun detectLibrary(lower: String): KnowledgeLibrary? = when {
        containsAny(lower, "网安", "安全", "漏洞", "渗透", "加密", "密码", "攻击", "加固", "隐私") ->
            KnowledgeLibrary.SECURITY
        containsAny(lower, "游戏", "上分", "阵容", "对局", "英雄", "段位", "卡牌", "fps", "rts") ->
            KnowledgeLibrary.GAME
        containsAny(lower, "谈判", "沟通", "时间管理", "精力", "决策", "人际", "现实", "财务", "目标") ->
            KnowledgeLibrary.REALITY
        containsAny(lower, "百科", "物理", "化学", "生物", "历史", "哲学", "经济", "数学", "心理", "信息论") ->
            KnowledgeLibrary.ENCYCLOPEDIA
        containsAny(lower, "排障", "排错", "故障", "崩溃", "闪退", "卡顿", "发热", "连不上", "没反应") ->
            KnowledgeLibrary.TROUBLESHOOTING
        containsAny(lower, "编程", "代码", "安卓", "kotlin", "compose", "数据库", "网络协议", "架构", "性能优化") ->
            KnowledgeLibrary.PROGRAMMING
        else -> null
    }

    fun extractQuery(text: String): String {
        var q = text.trim()
        val prefixes = listOf(
            "查一下知识库", "问一下知识库", "问知识库", "查知识库", "搜索知识库", "知识库里",
            "查一下", "查查", "知识库", "请问", "帮我查", "查", "帮我", "麻烦", "请", "给我"
        )
        // 反复剥离前缀："查知识库：时间管理" 需要先掉「查知识库」再掉冒号，不能只剥一层
        var changed = true
        while (changed) {
            changed = false
            for (p in prefixes) {
                if (q.startsWith(p)) {
                    q = q.removePrefix(p).trim()
                    changed = true
                }
            }
        }
        q = q.replace(Regex("^(关于|有关)"), "")
        q = q.trim().trimStart('：', ':', '，', ',', ' ')
        return q.ifBlank { text }
    }

    fun extractApp(text: String): String? {
        val regex = Regex("(?:打开|启动|运行)\\s*([^，,。；;\\s]{1,20}?)(?=然后|再|接着|并|，|,|。|；|;|\\s|$)")
        return regex.find(text)?.groupValues?.getOrNull(1)
            ?.removeSuffix("应用")?.removeSuffix("app")?.removeSuffix("APP")?.takeIf { it.isNotBlank() }
    }

    fun extractAddress(text: String): String? {
        Regex("(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(?::\\d{1,5})?)")
            .find(text)?.let { return it.groupValues[1] }
        Regex("(https?://[^\\s，,。]+)").find(text)?.let { return it.groupValues[1] }
        return null
    }

    fun extractCode(text: String): String? {
        Regex("```(?:python|py|js|javascript)?\\s*([\\s\\S]*?)```").find(text)?.let {
            return it.groupValues[1].trim().takeIf { code -> code.isNotBlank() }
        }
        Regex("(?:代码|脚本)[：:]\\s*([\\s\\S]+)").find(text)?.let {
            return it.groupValues[1].trim().takeIf { code -> code.isNotBlank() }
        }
        return null
    }

    /** 支持 "8:30"、"早上八点"、"晚上九点半"、"21点"；返回 HH:mm。 */
    fun extractTime(text: String): String? {
        Regex("([01]?\\d|2[0-3])[:：]([0-5]\\d)").find(text)?.let {
            return "%02d:%02d".format(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }
        val cnMap = mapOf(
            "零" to 0, "一" to 1, "二" to 2, "两" to 2, "三" to 3, "四" to 4,
            "五" to 5, "六" to 6, "七" to 7, "八" to 8, "九" to 9, "十" to 10
        )
        val cnHour = Regex("(早上|上午|中午|下午|晚上|凌晨)?([零一二两三四五六七八九十\\d]{1,3})点(半|([零一二三四五六七八九十]{1,3})分)?")
            .find(text) ?: return null
        val period = cnHour.groupValues[1]
        val hourText = cnHour.groupValues[2]
        val hour = cnNumber(hourText, cnMap) ?: return null
        val minute = when {
            cnHour.groupValues[3] == "半" -> 30
            cnHour.groupValues[4].isNotBlank() -> cnNumber(cnHour.groupValues[4], cnMap) ?: 0
            else -> 0
        }
        var finalHour = hour
        if (period == "下午" || period == "晚上") {
            if (finalHour in 1..11) finalHour += 12
        }
        if (period == "中午" && finalHour in 1..10) finalHour += 12
        if (finalHour !in 0..23 || minute !in 0..59) return null
        return "%02d:%02d".format(finalHour, minute)
    }

    private fun cnNumber(text: String, map: Map<String, Int>): Int? {
        if (text.isEmpty()) return null
        if (text.all { it.isDigit() }) return text.toIntOrNull()
        val normalized = text.trimStart('零')
        if (normalized.isEmpty()) return 0
        if (normalized == "十") return 10
        if (normalized.startsWith("十")) return 10 + (map[normalized.drop(1)] ?: 0)
        if (normalized.contains("十")) {
            val parts = normalized.split("十")
            val tens = map[parts[0]] ?: return null
            val ones = if (parts.size > 1 && parts[1].isNotEmpty()) map[parts[1]] ?: 0 else 0
            return tens * 10 + ones
        }
        return map[normalized]
    }

    private fun containsAny(text: String, vararg keys: String): Boolean =
        keys.any { text.contains(it) }

    /**
     * 口语 → 工具箱直连表。
     * 只挂"不需要额外参数"的工具：说了就执行，不需要再问一句"你要对哪个应用做"。
     * 需要参数的（强行停止应用、执行 Shell）不在这里，避免把半句话当命令乱执行。
     */
    fun matchTool(lower: String): ToolAlias? {
        var best: ToolAlias? = null
        var bestLen = 0
        TOOL_ALIASES.forEach { alias ->
            alias.keys.forEach { key ->
                if (key.length > bestLen && lower.contains(key)) {
                    best = alias
                    bestLen = key.length
                }
            }
        }
        return best
    }

    /**
     * 猜最近的动作：口语句子与工具别名做二元组重合度打分。
     * 只在"完全没命中规则"时用来兜底——宁可给出三个候选，也不回一句"我不懂"。
     */
    fun nearestTools(text: String, limit: Int = 3): List<Pair<ToolAlias, Double>> {
        val q = bigrams(text)
        if (q.isEmpty()) return emptyList()
        return TOOL_ALIASES.map { alias ->
            alias to alias.keys.maxOf { key -> overlap(q, bigrams(key)) }
        }.filter { it.second > 0.25 }
            .sortedByDescending { it.second }
            .take(limit)
    }

    private fun bigrams(text: String): Set<String> {
        val clean = text.lowercase().filter { it in '\u4e00'..'\u9fff' || it.isLetterOrDigit() }
        if (clean.length < 2) return emptySet()
        return (0 until clean.length - 1).map { clean.substring(it, it + 2) }.toSet()
    }

    private fun overlap(query: Set<String>, target: Set<String>): Double {
        if (query.isEmpty() || target.isEmpty()) return 0.0
        return query.count { it in target }.toDouble() / query.size
    }

    data class ToolAlias(val id: Int, val label: String, val keys: List<String>)

    companion object {
        private val TOOL_ALIASES = listOf(
            ToolAlias(11, "返回", listOf("返回", "返回上一页", "退出去", "后退", "往回")),
            ToolAlias(12, "回桌面", listOf("回桌面", "回到桌面", "回主页", "回主屏", "按home", "home键")),
            ToolAlias(13, "列表下滑", listOf("下滑", "往下滑", "向下滑", "往下翻", "滚下去", "翻下一页")),
            ToolAlias(15, "上滑", listOf("上滑", "往上滑", "向上滑", "往上翻")),
            ToolAlias(16, "左滑", listOf("左滑", "往左滑", "向左滑")),
            ToolAlias(17, "右滑", listOf("右滑", "往右滑", "向右滑")),
            ToolAlias(33, "展开通知栏", listOf("通知栏", "下拉通知", "看通知", "有没有通知", "打开通知")),
            ToolAlias(34, "展开快捷设置", listOf("快捷设置", "控制中心", "下拉菜单", "打开开关面板")),
            ToolAlias(35, "特权截屏", listOf("截屏", "截图", "截个图", "屏幕截图")),
            ToolAlias(37, "前台应用", listOf("前台应用", "当前应用", "现在什么应用", "我在用什么")),
            ToolAlias(38, "屏幕分辨率", listOf("分辨率", "屏幕尺寸", "屏幕多大")),
            ToolAlias(57, "生命体征", listOf("生命体征", "体检", "健康度")),
            ToolAlias(58, "内存水位卫士", listOf("内存水位", "清理内存", "释放内存", "内存够不够")),
            ToolAlias(60, "网络哨兵", listOf("网络哨兵", "断网了吗", "有没有网", "网络还通")),
            ToolAlias(1, "读屏提取文字", listOf("读屏", "识别屏幕文字", "屏幕上写了什么", "屏幕上有什么字")),
            ToolAlias(5, "当前画面指纹", listOf("画面指纹", "界面指纹")),
            ToolAlias(48, "技能库总览", listOf("技能库总览", "我有哪些技能")),
            ToolAlias(52, "错题本", listOf("错题本", "失败记录", "我踩过什么坑")),
            ToolAlias(54, "工作流清单", listOf("工作流清单", "我的工作流")),
            ToolAlias(63, "数字生命等级", listOf("生命等级", "我几级了", "进化到哪")),
            ToolAlias(64, "七大知识库条目计数", listOf("七大知识库多少条", "知识库多少条"))
        )
    }
}
