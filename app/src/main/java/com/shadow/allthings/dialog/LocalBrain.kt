package com.shadow.allthings.dialog

import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.automation.ActionComposer
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.AutomationMemoryRepository
import com.shadow.allthings.data.ChatRepository
import com.shadow.allthings.data.ChatbookRepository
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeRepository
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.swarm.TaskPlanner
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

data class BrainReply(
    val text: String,
    val intent: ShadowIntent,
    val citations: List<KnowledgeEntry> = emptyList(),
    val skill: SkillCard? = null,
    val actions: List<ActionStep> = emptyList(),
    val script: String? = null,
    val runtime: String? = null,
    val scheduleAt: Long? = null,
    val scheduleDaily: Boolean = false,
    val needsAuth: Boolean = false,
    val source: String = "local",
    val suggestions: List<String> = emptyList(),
    val toolId: Int? = null,
    val toolLabel: String = ""
)

/**
 * 纯本地主脑：意图 → 知识库检索 → 技能召回 → 动作/脚本/定时编排 → 自然中文回复。
 * 全程不联网；云端只作为有网时的可选增强，失败即静默回退。
 */
class LocalBrain(
    private val knowledge: KnowledgeRepository,
    private val memory: AutomationMemoryRepository,
    private val chats: ChatRepository,
    private val runtimeStatus: () -> String = { "" },
    private val chatbook: ChatbookRepository? = null,
    private val memoryFlow: com.shadow.allthings.memory.MemoryFlow? = null,
    private val runtime: com.shadow.allthings.core.ShadowRuntime? = null
) : Brain {

    private val nlu = NluEngine()
    private val dialogue = DialogueStateMachine()
    private val planner = TaskPlanner()
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    override fun reply(input: String): BrainReply {
        val raw = input.trim()
        val parsed = dialogue.consume(nlu.parse(raw))
        chats.append("user", raw)
        // 先记：偏好 / 联系人 / 高频指令，跨会话累积
        val learned = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LocalBrain") { memoryFlow?.observe(raw).orEmpty() }.getOrDefault(emptyList())
        // 跨应用记忆图谱：把新学到的实体持久化写入加密库，供跨 App 检索与关联
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LocalBrain") {
            if (runtime != null && runtime.ready) {
                learned.forEach { draft ->
                    runtime.crossAppMemory.remember(
                        "mem-${draft.kind.name}-${draft.subject.take(40)}",
                        "记忆流", draft.kind.label, draft.value.take(80)
                    )
                }
            }
        }
        // v2.3.5 铁律：所有回答均由本地知识库/职业卡/全学科引擎生成，不调用任何外部接口
        val reply = dispatch(raw, parsed)
        chats.append("shadow", reply.text)
        return withMemory(raw, reply, learned)
    }

    /**
     * 记忆注入：命中相关记忆时在回复末尾补一行【记忆】，并给建议项。
     * 纯动作/脚本类回复不掺记忆，避免干扰执行确认。
     */
    private fun withMemory(
        raw: String,
        reply: BrainReply,
        learned: List<com.shadow.allthings.memory.MemoryDraft>
    ): BrainReply {
        val justLearned = learned.firstOrNull()
        val extra = buildString {
            if (justLearned != null) append("\n已记下：${justLearned.value}")
            val hint = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LocalBrain") { memoryFlow?.hint(raw).orEmpty() }.getOrDefault("")
            if (hint.isNotBlank() && reply.actions.isEmpty() && reply.skill == null && reply.script == null) {
                append("\n$hint")
            }
        }
        if (extra.isBlank()) return reply
        return reply.copy(text = reply.text + extra)
    }

    override fun parseForUi(input: String): NluResult = nlu.parse(input)

    override fun pendingQuestion(): String? = dialogue.pendingQuestion()

    override fun resetDialogue() = dialogue.reset()

    private fun dispatch(raw: String, parsed: NluResult): BrainReply = when (parsed.intent) {
        ShadowIntent.GREETING -> BrainReply(
            "系统在线。我是数字生命「博士」。请说明目标：查询本地知识库、操控手机界面、运行沙箱脚本，或调度定时任务。",
            parsed.intent
        )
        ShadowIntent.SELF_INTRO -> BrainReply(
            "我是本地数字生命「博士」，由规则推理、屏幕感官、无障碍执行器、记忆与沙箱组成。" +
                "可完成知识库检索、屏幕操控、跨 App 技能复用、Python/JS 沙箱、蜂群并行、定时与工作流。" +
                "断网时仍可检索、看屏、执行与生成脚本；未经验证的动作不会报成成功。",
            parsed.intent
        )
        ShadowIntent.HELP -> BrainReply(
            "可以按以下方式下达任务：\n" +
                "· 查询知识库：协程结构化并发、排障：应用闪退、游戏阵容怎么选\n" +
                "· 动手：打开微信然后点击搜索、下滑、返回、输入你好\n" +
                "· 看屏：看图点击开始游戏、找图点击开始游戏、读屏找登录成功（游戏/自绘界面用）\n" +
                "· 技能：用上次的方法打开设置（参数自动替换）\n" +
                "· 脚本：用 Python 打印当前时间；联网时还能让云端生成代码\n" +
                "· 积木：流水线：整理本周游戏日常（端侧模型拆模块、接力执行）\n" +
                "· 挂机：武器库→游戏，填场景计划后开始；卡死/弹窗会自动恢复\n" +
                "· 定时：每天 8:00 执行早报，可加条件 net=online / battery>=30\n" +
                "· 连接：扫描局域网设备；连接页可接 Home Assistant\n" +
                "· 蜂群：拆解任务：查排障方案并且写脚本验证",
            parsed.intent
        )
        ShadowIntent.STATUS -> {
            val status = runtimeStatus()
            BrainReply(
                "自检：七大知识库共 ${knowledge.total()} 条；技能卡 ${memory.skills().size} 张；" +
                    "错题 ${memory.mistakes().size} 条；工具 ${memory.tools().size} 个。" +
                    if (status.isBlank()) "" else "\n$status",
                parsed.intent
            )
        }
        ShadowIntent.LIST_KB -> buildListReply(parsed)
        ShadowIntent.SEARCH_KB -> buildSearchReply(parsed)
        ShadowIntent.RUN_SKILL -> buildSkillReply(raw, parsed)
        ShadowIntent.OPEN_APP, ShadowIntent.UI_ACTION, ShadowIntent.INPUT_TEXT -> buildActionReply(raw, parsed)
        ShadowIntent.SCAN_LAN -> BrainReply(
            "开始扫描局域网：会并行探测网关网段的常见端口，并把发现的设备真实状态回读后存进设备库。",
            parsed.intent
        )
        ShadowIntent.DEVICE_PROBE -> BrainReply(
            "准备探测 ${parsed.slot("address")}：读状态、记指纹，不通就进错题本，不假装成功。",
            parsed.intent
        )
        ShadowIntent.SCHEDULE -> buildScheduleReply(raw, parsed)
        ShadowIntent.WORKFLOW -> BrainReply(
            "积木工作流在「武器库 → 工作流」里：可以整点唤醒、多步连跑、断网入队、联网静默重放。" +
                "说「每天 8:00 执行早报」我就替你建一条。",
            parsed.intent
        )
        ShadowIntent.SCRIPT -> buildScriptReply(raw, parsed)
        ShadowIntent.SWARM -> buildSwarmReply(raw)
        ShadowIntent.TIME_DATE -> {
            val now = LocalDateTime.now()
            val week = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[now.dayOfWeek.value - 1]
            BrainReply("现在是 ${now.format(timeFormatter)}，${now.toLocalDate()} $week。", parsed.intent)
        }
        ShadowIntent.CLEAR_MEMORY -> BrainReply(
            "清空记忆属于高危动作，必须指纹/密码确认。确认后我会清空聊天与技能记忆（七大知识库保留）。",
            parsed.intent,
            needsAuth = true
        )
        ShadowIntent.TOOL_RUN -> {
            val id = parsed.slot("tool")?.toIntOrNull()
            val label = parsed.slot("label").orEmpty()
            if (id == null) {
                BrainReply("请说明需要运行的工具编号或名称。", parsed.intent)
            } else {
                BrainReply("执行工具：$label", parsed.intent, toolId = id, toolLabel = label)
            }
        }
        ShadowIntent.CHITCHAT -> {
            val t = raw.lowercase()
            when {
                t.contains("谢谢") || t.contains("辛苦") -> BrainReply("不客气。需要时继续说明目标即可。", parsed.intent)
                t.contains("再见") || t.contains("拜拜") -> BrainReply("好的。我保持本地待命，需要时继续叫我。", parsed.intent)
                else -> chatbookReply(raw, parsed)
                    ?: BrainReply("我在。请说明是需要查询知识，还是让我在屏幕上执行操作。", parsed.intent)
            }
        }
        ShadowIntent.UNKNOWN -> buildUnknownReply(raw, parsed)
    }

    private fun buildListReply(parsed: NluResult): BrainReply {
        val lines = KnowledgeLibrary.entries.joinToString("\n") {
            "· ${it.label}（${knowledge.countOf(it)} 条）— ${it.subtitle}"
        }
        return BrainReply("七大知识库都在本地加密库里：\n$lines", parsed.intent)
    }

    private fun buildSearchReply(parsed: NluResult): BrainReply {
        val query = parsed.slot("query") ?: parsed.raw
        val library = parsed.slot("library")?.let { KnowledgeLibrary.from(it) }
        var hits = knowledge.search(query, library, limit = 4)
        if (hits.isEmpty()) hits = knowledge.search(query, limit = 4)
        if (hits.isEmpty()) {
            return BrainReply(
                "七大知识库暂时没有直接命中「$query」。换个说法，或让我用脚本/屏幕操作去现场试。",
                parsed.intent,
                suggestions = listOf("查知识库：应用闪退", "协程 结构化并发", "游戏 阵容 克制")
            )
        }
        val main = hits.first()
        val text = KnowledgeAnswer.compose(main, hits.drop(1))
        return BrainReply(text, parsed.intent, citations = hits)
    }

    private fun buildSkillReply(raw: String, parsed: NluResult): BrainReply {
        val goal = raw
            .replace("用上次的方法", "")
            .replace("上次怎么", "")
            .replace("执行技能", "")
            .replace("技能卡", "")
            .replace("怎么做的", "")
            .trim()
            .trim('：', ':', '?', '？', ' ')
            .ifBlank { raw }
        val card = memory.matchSkill(goal)
        return if (card != null) {
            BrainReply(
                "命中技能卡「${card.name}」（成功率 ${card.reliability}%，平均 ${card.avgMs} 毫秒）。" +
                    "复用轨迹：${ActionCodec.describe(ActionCodec.decode(card.steps))}",
                parsed.intent,
                skill = card
            )
        } else {
            BrainReply(
                "技能库里还没有同类轨迹。我先按动作链执行，全链通过屏幕指纹验证后再自动沉淀；失败会进错题本。",
                parsed.intent,
                actions = ActionComposer.compose(goal).orEmpty()
            )
        }
    }

    private fun buildActionReply(raw: String, parsed: NluResult): BrainReply {
        val steps = ActionComposer.compose(raw)
        if (steps.isNullOrEmpty()) {
            return BrainReply(
                "这句我没法可靠地翻译成动作。可以试试：打开设置、点击搜索、下滑、返回。",
                parsed.intent
            )
        }
        return BrainReply(
            "执行方案：${ActionCodec.describe(steps)}。每一步都会校验界面结果；未生效将判定失败并保留现场。",
            parsed.intent,
            actions = steps
        )
    }

    private fun buildScheduleReply(raw: String, parsed: NluResult): BrainReply {
        val timeText = parsed.slot("time")
        if (timeText == null) {
            dialogue.await(
                ShadowIntent.SCHEDULE, "time",
                "几点执行？说「每天 8:00」或「晚上九点半」都行。",
                parsed.slots
            )
            return BrainReply("请说明定时时间，例如「每天 8:00」。", parsed.intent)
        }
        val time = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LocalBrain") { LocalTime.parse(timeText) }.getOrNull()
            ?: return BrainReply("时间格式无法识别，请使用「8:30」格式。", parsed.intent)
        val now = LocalDateTime.now()
        var target = LocalDateTime.of(LocalDate.now(), time)
        if (!target.isAfter(now)) target = target.plusDays(1)
        val daily = raw.contains("每天") || raw.contains("天天")
        val epoch = target.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val goal = raw.replace(Regex("每天|定时|闹钟|到点|整点|在?" + Regex.escape(timeText)), "")
            .trim().ifBlank { "影子定时任务" }
        return BrainReply(
            "已排程：${if (daily) "每天" else "下一次"} ${target.format(timeFormatter)} 执行「$goal」。" +
                "到点会精确唤醒；断网就入队，联网后静默补齐。",
            parsed.intent,
            scheduleAt = epoch,
            scheduleDaily = daily,
            suggestions = listOf(goal)
        )
    }

    private fun buildScriptReply(raw: String, parsed: NluResult): BrainReply {
        val code = parsed.slot("code") ?: scriptTemplate(raw)
        if (code == null) {
            dialogue.await(
                ShadowIntent.SCRIPT, "code",
                "把 Python 或 JS 代码发我（支持 ``` 代码块）。我会在受限沙箱里跑，超时和步数都有上限。",
                parsed.slots
            )
            return BrainReply("请提供要执行的代码，支持 Python 或 JS。", parsed.intent)
        }
        val runtime = parsed.slot("runtime") ?: "python"
        return BrainReply(
            "脚本已装入沙箱（$runtime）：禁止文件/进程/网络等越权模块，超时自动终止。准备好就执行。",
            parsed.intent,
            script = code,
            runtime = runtime
        )
    }

    private fun scriptTemplate(raw: String): String? {
        val lower = raw.lowercase()
        return when {
            lower.contains("时间") || lower.contains("日期") ->
                "from datetime import datetime\nprint(datetime.now().strftime('%Y-%m-%d %H:%M:%S'))"
            lower.contains("斐波那契") ->
                "a, b = 0, 1\nfor _ in range(20):\n    print(a, end=' ')\n    a, b = b, a + b\nprint()"
            lower.contains("质数") ->
                "print([n for n in range(2, 100) if all(n % i for i in range(2, int(n ** 0.5) + 1))])"
            lower.contains("九九") || lower.contains("乘法表") ->
                "for i in range(1, 10):\n    print(' '.join(f'{i}x{j}={i*j}' for j in range(1, i + 1)))"
            Regex("计算\\s*([0-9+\\-*/(). ]+)").containsMatchIn(raw) -> {
                val expr = Regex("计算\\s*([0-9+\\-*/(). ]+)").find(raw)?.groupValues?.get(1)
                expr?.let { "print($it)" }
            }
            else -> null
        }
    }

    private fun buildSwarmReply(raw: String): BrainReply {
        val plan = planner.plan(raw)
        val lines = plan.subtasks.mapIndexed { i, st -> "${i + 1}. ${st.title}" }.joinToString("\n")
        return BrainReply(
            "蜂群模式：拆成 ${plan.subtasks.size} 个子任务，按资源守卫的并发上限并行执行，最后汇总。\n$lines",
            ShadowIntent.SWARM,
            suggestions = plan.subtasks.map { it.title }
        )
    }

    private fun buildUnknownReply(raw: String, parsed: NluResult): BrainReply {
        chatbookReply(raw, parsed)?.let { return it }
        val hits = knowledge.search(raw, limit = 2)
        if (hits.isNotEmpty()) {
            return BrainReply(
                "我按字面在七大知识库里找到了这些，看看是不是你要的：\n" +
                    hits.joinToString("\n") { "· ${it.title}：${it.content.replace("\n", " ").take(100)}…" },
                ShadowIntent.SEARCH_KB,
                citations = hits
            )
        }
        val near = nlu.nearestTools(raw)
        val best = near.firstOrNull()
        // v5.1.1：模糊匹配只给候选，绝不自动执行（旧版 ≥0.5 直接执行属于越权动作）。
        // 用户复述精确指令时会命中 NluEngine.matchTool 的白名单别名，那条路径才是真执行。
        if (best != null && best.second >= 0.5) {
            val percent = (best.second * 100).toInt()
            val others = near.drop(1).map { it.first.label }.distinct()
            return BrainReply(
                "这句我没有十足把握，最接近的是「${best.first.label}」（匹配 $percent%），" +
                    "所以不会自动动手。确认要执行就完整说一遍「${best.first.label}」；也可以换更明确的说法。" +
                    if (others.isEmpty()) "" else "\n其余候选：${others.joinToString(" / ")}",
                parsed.intent,
                suggestions = (listOf(best.first.label) + others).distinct().take(4)
            )
        }
        val guesses = near.map { it.first.label }.distinct().take(3)
        return BrainReply(
            "这句我没把握。我不瞎猜——换个说法，或者直接说动作名：" +
                "「截屏」「回桌面」「下拉通知栏」「读屏」「自检」「查知识库：xxx」。" +
                if (guesses.isEmpty()) "" else "\n你是想：${guesses.joinToString(" / ")}？直接说其中一个即可。",
            parsed.intent,
            suggestions = (guesses + listOf("自检", "查知识库：排障")).distinct().take(4)
        )
    }

    /**
     * 对话百科兜底：命中就照实回答并标明出处与耗时；没命中返回 null 交给上层。
     * 不做"编一段"——百科里没有的，宁可说不会。
     */
    private fun chatbookReply(raw: String, parsed: NluResult): BrainReply? {
        val repo = chatbook ?: return null
        if (!repo.ready) return null
        val hit = repo.ask(raw, limit = 1).firstOrNull() ?: return null
        return BrainReply(
            text = hit.second,
            intent = parsed.intent,
            source = "chatbook",
            suggestions = listOf("自检", "查知识库：排障", "扫描局域网")
        )
    }
}

/**
 * 知识回答拼装器（对应产品口径里的 KnowledgePresenter）：
 * 第 1 行直接上主题，正文完整输出，工序只抽作者写明的步骤行。
 * 纯函数、零 IO，可单测。
 */
internal object KnowledgeAnswer {

    fun compose(main: KnowledgeEntry, related: List<KnowledgeEntry>): String = buildString {
        append("【").append(main.title).append("】")
        // 一行出处台账：说明本地库真实命中条数，不写"好的/为您查到"这类寒暄。
        append("\n本地知识库命中 ").append(related.size + 1).append(" 条｜首条按原文完整输出")
        append("\n\n▍完整介绍\n")
        append(cleanParagraphs(main.content).ifBlank { "（该条目暂无正文，来源：${main.library.label}）" })
        val steps = extractSteps(main.content)
        if (steps.isNotEmpty()) {
            append("\n\n▍实操工序（SOP）\n")
            steps.forEachIndexed { index, step ->
                append(index + 1).append(". ").append(step).append('\n')
            }
        }
        if (related.isNotEmpty()) {
            append("\n▍相关条目\n")
            related.forEach { entry ->
                append("· ").append(entry.title).append("（").append(entry.library.label).append("）\n")
            }
        }
    }.trim()

    /** 正文按段落完整保留：只压掉多余空行，不摘要、不截断。 */
    fun cleanParagraphs(content: String): String =
        content.replace("\r\n", "\n")
            .split(Regex("\n{2,}"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")

    /**
     * 抽取作者写明的工序行（1. / 第一步 / 步骤N / • - *）。
     * 抽不到就返回空，不显示 SOP 段——绝不把普通段落编成步骤。
     */
    fun extractSteps(content: String): List<String> {
        val pattern = Regex(
            "^\\s*(?:第?[0-9一二三四五六七八九十]+[步、)）.]|\\d+[.、)）]|步骤\\s*\\d*\\s*[:：]?|[•·\\-*])\\s*(.+)$"
        )
        return content.replace("\r\n", "\n")
            .split("\n")
            .mapNotNull { line -> pattern.find(line.trim())?.groupValues?.get(1)?.trim() }
            .filter { it.length in 4..200 }
            .distinct()
            .take(20)
    }
}
