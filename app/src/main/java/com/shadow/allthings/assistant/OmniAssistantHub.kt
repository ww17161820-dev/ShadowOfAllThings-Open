package com.shadow.allthings.assistant

import com.shadow.allthings.core.SemanticRouter
import com.shadow.allthings.dialog.NluEngine
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * 助手中枢要调度到的"器官"：由界面层（ShadowViewModel）真实实现，
 * 中枢自己只做决策，不碰 Android API——这样路由逻辑可以被单测完整覆盖。
 */
interface HubOrgans {
    /** 切到五大页面之一：subject / browser / link / knowledge / arsenal。 */
    fun gotoPage(key: String): String?

    /** 4.0.0 3D 孪生节点深链：gotoPage(key, params) 可带 node/overlay 参数定位节点。 */
    fun gotoPage(key: String, params: Map<String, String>): String? = gotoPage(key)

    /** 执行 66 项原生工具中的一项，返回真实结果或"已下发"回执。 */
    fun runTool(id: Int): String?

    /** 自检：七大知识库/技能/工具/无障碍/网络现状。 */
    fun selfCheck(): String

    /** 释放内存、清临时缓存。 */
    fun cleanUp(): String

    /** 生命体征：电量/温度/内存/充电。 */
    fun vitals(): String

    /** 截屏识屏（会按需向用户申请截屏授权）。 */
    fun captureScreen(): String

    /** 肌肉记忆：在已沉淀技能卡里找最像的一张并直接开跑。 */
    fun runSkillCard(goal: String): String?

    /** 自主探索：没现成技能卡时，边看界面边试错，跑通后自动固化技能卡。 */
    fun runExplore(goal: String): String?

    /** 第六级兜底：七大知识库 FTS5 + 对话百科。 */
    fun lookupKnowledge(query: String): String?
}

/**
 * 全能统一助手中枢（OmniAssistantHub）。
 *
 * 一条指令进来，按五级顺序路由，命中即返回，全部本地、零大模型：
 * 1. 肌肉记忆技能卡（FTS5 + 相似度，命中直接开跑）
 * 2. 内部器官与五大页面（浏览器 / 连接 / 武器库 / 知识库 / 清理 / 体征 / 识屏）
 * 3. 系统设置页与已装第三方 App
 * 4. 无障碍点击、返回、回桌面与 66 项原生工具
 * 5. 七大知识库 FTS5 与对话百科兜底
 *
 * 所有结果通过 [events] 这条 SharedFlow 总线广播，供界面、日志与后续 Agent 消费。
 */
object OmniAssistantHub {

    enum class Source(val label: String) {
        TEXT("打字"), VOICE("语音"), IME("输入法"), CLIPBOARD("剪贴板"), BUBBLE("悬浮球")
    }

    enum class Level(val label: String) {
        MUSCLE("肌肉记忆"),
        ORGAN("内部器官"),
        SYSTEM("系统与应用"),
        DEVICE("无障碍与工具"),
        KNOWLEDGE("七大知识库与百科"),
        DIALOGUE("多轮对话")
    }

    data class HubReply(
        val text: String,
        val level: Level,
        val elapsedMs: Long,
        val pending: Boolean = false
    )

    data class HubEvent(
        val source: Source,
        val input: String,
        val text: String,
        val level: Level,
        val elapsedMs: Long,
        val at: Long
    )

    private enum class Pending(val verb: String, val question: String) {
        OPEN("打开", "要打开什么？说应用名或设置页就行，比如「微信」「蓝牙」「设置」。"),
        SEARCH("搜索", "要搜什么？把关键词说给我，我去七大知识库和对话百科里翻。"),
        CLICK("点击", "要点哪段文字？把界面上那行字说给我。")
    }

    private val _events = MutableSharedFlow<HubEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<HubEvent> = _events

    private val recent = ArrayList<HubEvent>()

    init {
        // 真实订阅总控事件总线：保证帮助中枢产生的问答事件有人消费、可审计
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniAssistantHub") {
            com.shadow.allthings.runtime.EventDispatcher.register("assistant-hub") { e ->
                if (e.kind == "hub") {
                    com.shadow.allthings.runtime.AuditFlow.record("hub_event", e.source, e.detail.take(120))
                }
            }
        }
    }

    /** 1.16.6 多轮上下文：最近几轮用户原话，用于「那它呢 / 再算一个」指代补全。 */
    private val context = ArrayList<String>()

    private val nlu = NluEngine()

    private var pending: Pending? = null
    private var pendingAt: Long = 0L

    @Volatile
    var organs: HubOrgans? = null

    fun pendingQuestion(): String? = pending?.question

    fun cancel() {
        pending = null
        pendingAt = 0L
        clearContext()
    }

    private fun rememberContext(text: String) {
        synchronized(context) {
            if (text.isNotBlank()) {
                context.add(text)
                if (context.size > 6) context.removeAt(0)
            }
        }
        // 与主聊天共享同一份多轮上下文，避免两套历史各自失忆
        com.shadow.allthings.runtime.ConversationKernel.remember(text)
    }

    fun clearContext() {
        synchronized(context) { context.clear() }
        com.shadow.allthings.runtime.ConversationKernel.clearHistory()
    }

    /** 最近若干条总线事件（界面进来时先铺满历史）。 */
    fun history(limit: Int = 40): List<HubEvent> = synchronized(recent) {
        recent.takeLast(limit)
    }

    fun submit(raw: String, source: Source = Source.TEXT): HubReply {
        val started = System.nanoTime()
        val text = AssistantCore.normalize(raw)
        if (text.isBlank()) {
            return finish("我在。说一句指令就行，比如「搜索 应用闪退」「打开 蓝牙」。", Level.DIALOGUE, started, source, raw)
        }
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("assistant_hub")) {
            return finish("助手中枢能力卡已关闭（CapabilityGuard: assistant_hub）", Level.DIALOGUE, started, source, raw)
        }

        if (isCancel(text)) {
            val had = pending != null
            pending = null
            val words = if (had) "好，这次不做了。" else "好，随时喊我。"
            return finish(words, Level.DIALOGUE, started, source, raw)
        }

        val waiting = pending
        if (waiting != null) {
            if (System.currentTimeMillis() - pendingAt > 90_000L) {
                pending = null
                pendingAt = 0L
            } else {
                pending = null
                pendingAt = 0L
                // 这一轮只是补了个宾语（"微信"），把动词拼回去再走路由
                val merged = if (text.startsWith(waiting.verb)) text else waiting.verb + text
                rememberContext(text)
                return dispatch(merged, source, raw, started)
            }
        }

        when (text) {
            "打开" -> return askPending(Pending.OPEN, started, source, raw)
            "搜索", "查", "找" -> return askPending(Pending.SEARCH, started, source, raw)
            "点击", "点", "按" -> return askPending(Pending.CLICK, started, source, raw)
        }
        val history = (synchronized(context) { context.toList() } +
            com.shadow.allthings.runtime.ConversationKernel.history()).distinct()
        val contextual = SemanticRouter.complete(text, history)
        rememberContext(text)
        return dispatch(contextual, source, raw, started)
    }

    private fun askPending(state: Pending, started: Long, source: Source, raw: String): HubReply {
        pending = state
        pendingAt = System.currentTimeMillis()
        val reply = finish(state.question, Level.DIALOGUE, started, source, raw)
        return reply.copy(pending = true)
    }

    private fun isCancel(text: String): Boolean =
        text == "取消" || text == "算了" || text == "不用了" || text == "不用" ||
            text == "停" || text == "别弄了" || text.endsWith("算了") || text.startsWith("取消")

    /** 五级路由：命中即返回，绝不多跳一级。 */
    private fun dispatch(text: String, source: Source, raw: String, started: Long): HubReply {
        val organs = organs

        // 零级：显式要求「自己去摸索」——直接进探索状态机，跑通后自动固化成技能卡
        val exploreGoal = when {
            text.startsWith("探索") -> text.removePrefix("探索").trim()
            text.startsWith("自己找") -> text.removePrefix("自己找").trim()
            text.startsWith("自己摸索") -> text.removePrefix("自己摸索").trim()
            text.startsWith("摸索") -> text.removePrefix("摸索").trim()
            else -> ""
        }
        if (exploreGoal.length >= 2) {
            val reply = organs?.runExplore(exploreGoal)
                ?: "自主探索需要先开「看屏操控」，并等器官就绪。"
            return finish(reply, Level.DEVICE, started, source, raw)
        }

        // 一级：肌肉记忆技能卡（纯指令前缀不抢，避免"打开"被技能卡截胡）
        if (!isCommandPrefix(text) && text.length >= 3) {
            organs?.runSkillCard(text)?.let { return finish(it, Level.MUSCLE, started, source, raw) }
        }

        // 一级半：多步复杂任务真实分步执行（「先…然后…最后…」），不再只给一句建议
        executeMultiStep(text, organs)?.let { return finish(it, Level.ORGAN, started, source, raw) }
        causalPlan(text)?.let { return finish(it, Level.ORGAN, started, source, raw) }

        // 二级：注册的内部功能 + 五大页面/器官
        AssistantCore.runSkill(text)?.let { return finish(it, Level.ORGAN, started, source, raw) }
        organRoute(text, organs)?.let { return finish(it, Level.ORGAN, started, source, raw) }

        // 三级：系统设置页与已装第三方 App
        if (text.startsWith("打开")) {
            val target = text.removePrefix("打开").trim()
            if (target.isNotEmpty()) {
                AssistantCore.openSystemPage(target)?.let { return finish(it, Level.SYSTEM, started, source, raw) }
                AssistantCore.launchApp(target)?.let { return finish(it, Level.SYSTEM, started, source, raw) }
                return finish(
                    "没找到「$target」：既不是系统设置页，也没有同名应用。可以先装好它，或换个说法。",
                    Level.SYSTEM, started, source, raw
                )
            }
        }

        // 四级：无障碍点击 / 返回 / 回桌面 + 66 项原生工具
        deviceRoute(text, organs)?.let { return finish(it, Level.DEVICE, started, source, raw) }

        // 四级半：本地常识（时间 / 日期 / 星期 / 身份），不走检索，避免答非所问
        smallTalkRoute(text)?.let { return finish(it, Level.DIALOGUE, started, source, raw) }

        // 五级：七大知识库 FTS5 与对话百科
        val query = when {
            text.startsWith("搜索") -> text.removePrefix("搜索").trim()
            text.startsWith("查") -> text.removePrefix("查").trim()
            text.startsWith("找") -> text.removePrefix("找").trim()
            else -> text
        }.ifBlank { text }
        AssistantCore.knowledge(query)?.let { return finish(it, Level.KNOWLEDGE, started, source, raw) }
        organs?.lookupKnowledge(query)?.let { return finish(it, Level.KNOWLEDGE, started, source, raw) }

        return finish(
            "这句我还接不住。可以说：「搜索 应用闪退」「打开 蓝牙」「点击 开始游戏」「返回」「自检」「清理」「截屏」。",
            Level.KNOWLEDGE, started, source, raw
        )
    }

    private fun isCommandPrefix(text: String): Boolean =
        text.startsWith("打开") || text.startsWith("搜索") || text.startsWith("点击") ||
            text == "返回" || text == "回桌面"

    /**
     * 多步复杂任务真实分步执行：按「先…然后…最后」切句，逐步映射到真实器官，
     * 任何一步没有执行器就停在安全点并如实报告，不再只回复“建议按顺序执行”。
     */
    internal fun executeMultiStep(text: String, organs: HubOrgans?): String? {
        val o = organs ?: return null
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("causal_sandbox")) return null
        if (text.length < 6) return null
        val hasStep = Regex("然后|接着|再然后|最后|之后|下一步|，再|,再|先.+再").containsMatchIn(text)
        if (!hasStep) return null
        val parts = text.split(Regex("然后|接着|再然后|最后|之后|下一步|，再|,再"))
            .map { it.trim(' ', '，', ',', '。', '；', ';') }
            .map { it.removePrefix("先") }
            .filter { it.isNotBlank() }
        if (parts.size < 2) return null
        val log = ArrayList<String>()
        var done = 0
        for ((i, part) in parts.withIndex()) {
            val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniAssistantHub") { executeSingleStep(part, o) }.getOrNull()
            if (result == null || result.isBlank()) {
                log.add("${i + 1}. $part -> 未识别执行器，已停在安全点")
                break
            }
            done++
            log.add("${i + 1}. $part -> ${result.replace("\n", " ").take(90)}")
        }
        if (done == 0) return null
        return "多步任务执行（$done/${parts.size} 步完成，真实逐器官执行）：\n" + log.joinToString("\n")
    }

    private fun executeSingleStep(step: String, o: HubOrgans): String? = when {
        // 「打开设置 → 点击网络和互联网」这类跨应用两步：第一步真的拉起系统设置，
        // 第二步等设置界面渲染出来后用文字助手真实点击，不再只给一句因果沙盘推演。
        step.startsWith("打开设置") || step.startsWith("打开系统设置") || step == "系统设置" ->
            AssistantCore.openSystemPage("系统设置") ?: "没能打开系统设置：系统拒绝或不支持该入口。"
        step.startsWith("点击") || step.startsWith("点开") -> clickByTextStep(step)
        step.contains("自检") || step.contains("体检") || step.contains("状态") -> o.selfCheck()
        step.contains("清理") || step.contains("清缓存") -> o.cleanUp()
        step.contains("电量") || step.contains("体征") || step.contains("温度") -> o.vitals()
        step.contains("截屏") || step.contains("截图") || step.contains("看屏") -> o.captureScreen()
        step.contains("浏览器") || step.contains("网页") -> o.gotoPage("browser")
        step.contains("连接") || step.contains("蓝牙") || step.contains("局域网") -> o.gotoPage("link")
        step.contains("知识库") || step.contains("查资料") -> o.gotoPage("knowledge")
        step.contains("武器库") || step.contains("技能库") -> o.gotoPage("arsenal")
        step.contains("首页") || step.contains("主界面") -> o.gotoPage("subject")
        step.startsWith("搜索") || step.startsWith("查") || step.startsWith("找") ->
            o.lookupKnowledge(step.removePrefix("搜索").removePrefix("查").removePrefix("找").trim())
        else -> null
    }

    /** 等目标界面渲染出来后真实点一次：设置页刚拉起时控件要 1~2 秒才出现。 */
    private fun clickByTextStep(step: String): String {
        val target = step.removePrefix("点击").removePrefix("点开").removePrefix("一下").trim()
        if (target.isBlank()) return "请说明要点击的目标文字。"
        // 系统设置页可能是中文也可能是英文 ROM：同一个入口给出等价候选，命中即点。
        val candidates = buildList {
            add(target)
            if (target.contains("网络") || target.contains("互联网")) {
                add("Network & internet")
                add("Network and internet")
            }
        }.distinct()
        val own = "com.shadow.allthings"
        val deadline = System.currentTimeMillis() + 4000
        while (System.currentTimeMillis() < deadline) {
            // 必须等目标 App 真的到前台再点：否则会点中聊天里自己刚发的那句话（假成功）
            val fg = com.shadow.allthings.automation.AccessibilityBridge.currentPackage()
            if (fg.isNotEmpty() && !fg.startsWith(own)) {
                for (c in candidates) {
                    if (AssistantAccessibilityService.clickNodeByText(c)) return "已点击「$c」。"
                }
            }
            try {
                Thread.sleep(150)
            } catch (_: InterruptedException) {
                break
            }
        }
        return "没点到「$target」：目标界面未到前台、没有这段文字，或「文字助手操控」无障碍未开启。"
    }

    /**
     * 因果图谱沙盘：把多步复杂任务拆成节点，建立前后依赖边并做前向推演，
     * 返回可执行顺序与关键路径。受 causal_sandbox 总开关控制。
     */
    internal fun causalPlan(text: String): String? {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("causal_sandbox")) return null
        if (text.length < 6) return null
        val hasStep = Regex("然后|接着|再然后|最后|之后|下一步|，再|,再").containsMatchIn(text)
        if (!hasStep) return null
        val parts = text.split(Regex("然后|接着|再然后|最后|之后|下一步|，再|,再"))
            .map { it.trim(' ', '，', ',', '。', '；', ';') }
            .filter { it.isNotBlank() }
        if (parts.size < 2) return null
        val graph = com.shadow.allthings.core.CausalGraph()
        parts.forEachIndexed { i, s -> graph.addNode("step${i + 1}", 1.0 + i * 0.1) }
        for (i in 0 until parts.size - 1) graph.addEdge("step${i + 1}", "step${i + 2}", 1.5)
        val sim = graph.simulate(mapOf("step1" to 3.0))
        val confidence = sim["step${parts.size}"]?.let { (it / 6.0).coerceIn(0.0, 1.0) } ?: 0.0
        val chain = parts.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString(" → ")
        return "因果沙盘推演（${parts.size} 步，链路置信度 ${"%.2f".format(confidence)}）：$chain\n" +
            "建议按顺序执行；每步完成后再进入下一步。"
    }

    /** 时间 / 日期 / 星期 / 身份：本地直接算，保证问「几点了」不会再答「接不住」。 */
    private fun smallTalkRoute(text: String): String? {
        val now = java.time.LocalDateTime.now()
        val week = when (now.dayOfWeek.value) {
            1 -> "一"; 2 -> "二"; 3 -> "三"; 4 -> "四"
            5 -> "五"; 6 -> "六"; else -> "日"
        }
        return when {
            text.contains("几点") || text.contains("现在时间") || text == "时间" ->
                "现在是 ${now.hour.toString().padStart(2, '0')}:${now.minute.toString().padStart(2, '0')}。"
            text.contains("几号") || text.contains("日期") || text.contains("今天几") ->
                "今天是 ${now.year} 年 ${now.monthValue} 月 ${now.dayOfMonth} 日，星期$week。"
            text.contains("星期几") || text.contains("周几") -> "今天星期$week。"
            text == "你是谁" || text.contains("你叫什么") ->
                "我是影子意识的端侧助手：指令走本地状态机，专业问题查七大知识库，闲聊用本地检索与规则摘要，全程不调用外部接口。"
            else -> null
        }
    }

    /** 二级：五大页面与内部器官。 */
    private fun organRoute(text: String, organs: HubOrgans?): String? {
        val o = organs ?: return null

        // 明确在"搜索某词"时，不抢着切页面
        val searching = text.startsWith("搜索") || text.startsWith("查") || text.startsWith("找")

        if (!searching) {
            when {
                text.contains("浏览器") || text.contains("网页") || text.contains("抓取") ->
                    return o.gotoPage("browser") ?: "浏览器页没打开成功。"
                text.contains("连接") || text.contains("局域网") || text.contains("蓝牙设备") ||
                    text.contains("otg", true) || text.contains("mqtt", true) || text.contains("设备") ->
                    return o.gotoPage("link") ?: "连接页没打开成功。"
                text.contains("武器库") || text.contains("技能库") || text.contains("工作流") ->
                    return o.gotoPage("arsenal") ?: "武器库没打开成功。"
                text.contains("知识库") || text.contains("七大知识库") ->
                    return o.gotoPage("knowledge") ?: "知识库没打开成功。"
                text.contains("主体") || text.contains("首页") || text.contains("主界面") ->
                    return o.gotoPage("subject") ?: "主界面没打开成功。"
                text.contains("清理") || text.contains("清缓存") || text.contains("释放内存") ->
                    return o.cleanUp()
                text.contains("自检") || text.contains("状态") || text.contains("体检") ->
                    return o.selfCheck()
                text.contains("电量") || text.contains("体征") || text.contains("温度") ->
                    return o.vitals()
                text.contains("截屏") || text.contains("截图") || text.contains("看屏") ->
                    return o.captureScreen()
            }
            semanticOrganRoute(text, o)?.let { return it }
        }
        return null
    }

    /** 1.16.6 语义泛化器官路由：口语不必说「浏览器/连接」等标准词。 */
    private fun semanticOrganRoute(text: String, o: HubOrgans): String? {
        val docs = listOf(
            SemanticRouter.Doc("browser", "浏览器", listOf("浏览器", "网页", "网站", "上网", "冲浪", "浏览"), "打开网页上网看网站"),
            SemanticRouter.Doc("link", "连接", listOf("连接", "设备", "配对", "局域网", "蓝牙", "智能家居", "物联网", "智能灯泡"), "连接配对设备局域网蓝牙"),
            SemanticRouter.Doc("arsenal", "武器库", listOf("武器库", "技能库", "技能卡", "工具箱", "工作台", "能力库"), "技能卡工具箱工作台"),
            SemanticRouter.Doc("knowledge", "知识库", listOf("知识库", "资料库", "百科", "查资料", "搜知识"), "七大知识库查资料百科"),
            SemanticRouter.Doc("subject", "主体", listOf("主体", "首页", "主界面", "主页", "回首页"), "回主界面首页"),
            SemanticRouter.Doc("cleanup", "清理", listOf("清理", "清缓存", "释放内存", "清垃圾", "加速"), "清理缓存释放内存"),
            SemanticRouter.Doc("selfcheck", "自检", listOf("自检", "体检", "检查系统", "诊断系统"), "系统自检体检"),
            SemanticRouter.Doc("vitals", "生命体征", listOf("电量", "电池", "体征", "温度", "内存"), "电量电池温度内存"),
            SemanticRouter.Doc("capture", "截屏", listOf("截屏", "截图", "看屏", "识屏", "屏幕识别"), "截屏识屏看屏幕")
        )
        val hit = SemanticRouter.best(text, docs, threshold = 0.42) ?: return null
        return when (hit.id) {
            "browser" -> o.gotoPage("browser") ?: "浏览器页没打开成功。"
            "link" -> o.gotoPage("link") ?: "连接页没打开成功。"
            "arsenal" -> o.gotoPage("arsenal") ?: "武器库没打开成功。"
            "knowledge" -> o.gotoPage("knowledge") ?: "知识库没打开成功。"
            "subject" -> o.gotoPage("subject") ?: "主界面没打开成功。"
            "cleanup" -> o.cleanUp()
            "selfcheck" -> o.selfCheck()
            "vitals" -> o.vitals()
            "capture" -> o.captureScreen()
            else -> null
        }
    }

    /** 四级：无障碍动作与工具箱直连。 */
    private fun deviceRoute(text: String, organs: HubOrgans?): String? {
        // 编号操控（对齐 Phone-MCP）：说「点 #3」按当前屏幕清单点，比文字模糊匹配更稳
        if (text.startsWith("点") || text.startsWith("按")) {
            val rest = text.removePrefix("点").removePrefix("按").trim()
            val idx = com.shadow.allthings.automation.ElementIndex.parseIndex(rest)
            if (idx != null) {
                val (ok, msg) = kotlinx.coroutines.runBlocking {
                    com.shadow.allthings.automation.AccessibilityBridge.tapIndex(idx)
                }
                return msg
            }
        }
        if (text == "屏幕清单" || text == "看看屏幕" || text == "有哪些按钮") {
            val outline = com.shadow.allthings.automation.AccessibilityBridge.screenOutline(12)
            return if (outline.isBlank()) "读不到屏幕节点：无障碍没开或当前页面无控件。"
            else "当前屏幕可点元素：\n$outline\n说「点 #编号」我就按编号点。"
        }
        if (text.startsWith("点击")) {
            val target = text.removePrefix("点击").trim()
            if (target.isNotEmpty()) {
                return if (AssistantAccessibilityService.clickNodeByText(target)) {
                    "已点击含「$target」的位置。"
                } else {
                    "没点到「$target」：当前屏幕没有这段文字，或「文字助手操控」无障碍还没开。"
                }
            }
        }
        when (text) {
            "返回", "后退", "退回去", "回上一页" ->
                return if (AssistantAccessibilityService.performGlobalBack()) "已返回上一页。"
                else "无障碍没开，按不了返回。"
            "回桌面", "回到桌面", "主屏幕", "主页" ->
                return if (AssistantAccessibilityService.performGlobalHome()) "已回到桌面。"
                else "无障碍没开，回不了桌面。"
        }

        val nearest = nlu.nearestTools(text).firstOrNull { it.second >= 0.55 } ?: return null
        val o = organs ?: return null
        val alias = nearest.first
        return o.runTool(alias.id) ?: "工具「${alias.label}」没跑起来：查一下无障碍或截图授权。"
    }

    private fun finish(
        text: String,
        level: Level,
        startedNs: Long,
        source: Source,
        input: String
    ): HubReply {
        val elapsed = (System.nanoTime() - startedNs) / 1_000_000
        val event = HubEvent(source, input.trim(), text, level, elapsed, System.currentTimeMillis())
        synchronized(recent) {
            recent.add(event)
            if (recent.size > 200) recent.removeAt(0)
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniAssistantHub") { _events.tryEmit(event) }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniAssistantHub") {
            com.shadow.allthings.runtime.EventDispatcher.publish(
                "hub", source.name, "${input.take(40)} -> ${text.take(80)}"
            )
        }
        return HubReply(text, level, elapsed)
    }
}
