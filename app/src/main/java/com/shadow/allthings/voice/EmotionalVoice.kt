package com.shadow.allthings.voice

/**
 * 第 30 卡：动口 · 真人口语理解与多情绪自然声带。
 *
 * 纯本地规则：去口头禅、补全省略主语/动词、识别情绪场景并生成 TTS 语速/音高/停顿计划；
 * 社交/通话场景可生成高情商代回复。Android TTS 侧由 VoiceIo 应用这些参数，配合硬件 AEC 链路。
 */
data class ColloquialResult(
    val original: String,
    val normalized: String,
    val completed: String,
    val fillersRemoved: Int,
    val subjectCompleted: Boolean,
    val intentHint: String
)

enum class VoiceScene(
    val label: String,
    val rateScale: Float,
    val pitch: Float,
    val pauseMs: Long,
    val prefix: String
) {
    ALERT("紧急告警", 1.18f, 1.08f, 120, "注意，"),
    GAME("游戏实时报点", 1.28f, 1.12f, 55, ""),
    LECTURE("专业知识讲解", 0.92f, 0.96f, 260, ""),
    CHAT("日常闲聊", 1.0f, 1.0f, 180, ""),
    SOCIAL("高情商社交", 0.98f, 1.03f, 220, "")
}

data class VoicePlan(
    val scene: VoiceScene,
    val rate: Float,
    val pitch: Float,
    val pauseMs: Long,
    val styledText: String,
    val styleNote: String,
    /** 1.16.6：长句自动注入的自然换气停顿数。 */
    val breathCount: Int = 0
)

data class ProsodyPlan(
    val text: String,
    val breathCount: Int,
    val pausesMs: List<Long>,
    val note: String
)

object ColloquialUnderstanding {

    private val FILLERS = listOf(
        "嗯", "呃", "额", "那个", "这个", "就是", "反正", "你知道吧",
        "怎么说呢", "其实吧", "哎", "啊", "哦", "对吧", "你懂我意思吧"
    )

    private val END_PARTICLES = Regex("[呗吧呀呢嘛哦啊啦嘞]+$")

    private val VERBS = listOf(
        "查", "搜", "打开", "发送", "发消息", "打电话", "定闹钟", "设闹钟",
        "播放", "关闭", "翻译", "总结", "导航", "提醒", "看看", "看一下", "找"
    )

    fun normalize(raw: String): String {
        var s = raw.trim()
        for (f in FILLERS) {
            s = s.replace(Regex(Regex.escape(f) + "[，,、\\s]*"), "")
        }
        s = s.replace(Regex("\\s+"), " ").trim()
        s = s.trim('，', ',', '。', '.', ' ', '、')
        s = s.replace(END_PARTICLES, "").trim()
        return s.ifBlank { raw.trim() }
    }

    fun completeIntent(raw: String): String {
        val n = normalize(raw)
        if (n.isBlank()) return raw.trim()
        if (n.startsWith("帮我") || n.startsWith("请") || n.startsWith("给我") || n.startsWith("麻烦")) return n
        val startsVerb = VERBS.any { n.startsWith(it) } ||
            Regex("^(查一下|看一下|搜一下|打开一下|来一下|帮我)").containsMatchIn(n)
        return if (startsVerb) "帮我$n" else n
    }

    fun analyze(raw: String): ColloquialResult {
        val normalized = normalize(raw)
        val completed = completeIntent(raw)
        val removed = FILLERS.sumOf { f -> Regex(Regex.escape(f)).findAll(raw).count() }
        val intent = when {
            completed.contains("天气") -> "WEATHER"
            completed.contains("视频") || completed.contains("电影") -> "VIDEO"
            completed.contains("打开") -> "OPEN_APP"
            completed.contains("高情商") || completed.contains("回复") -> "SOCIAL_REPLY"
            completed.contains("为什么") || completed.contains("怎么") -> "QUESTION"
            else -> "GENERAL"
        }
        return ColloquialResult(
            original = raw,
            normalized = normalized,
            completed = completed,
            fillersRemoved = removed,
            subjectCompleted = completed.startsWith("帮我") && !normalized.startsWith("帮我"),
            intentHint = intent
        )
    }
}

object EmotionalVoiceEngine {

    private val ALERT_WORDS = listOf("报警", "警告", "危险", "紧急", "过热", "故障", "立即停止", "火警", "断开", "异常", "告急")
    private val GAME_WORDS = listOf("敌方", "打野", "团战", "推塔", "技能", "冷却", "快撤", "草丛", "报点", "开团", "小心", "下路", "上路", "中路", "残血")
    private val LECTURE_WORDS = listOf("原理", "定义", "证明", "公式", "架构", "为什么", "解释", "分析", "机制", "推导", "结论", "定理")
    private val SOCIAL_WORDS = listOf("回复", "代回", "高情商", "邀请", "约", "道歉", "感谢", "祝福", "关心", "拒绝", "婉拒")

    fun detectScene(text: String, intent: String? = null, highRisk: Boolean = false): VoiceScene {
        if (highRisk) return VoiceScene.ALERT
        val t = text.trim()
        if (ALERT_WORDS.any { t.contains(it) }) return VoiceScene.ALERT
        if (GAME_WORDS.any { t.contains(it) }) return VoiceScene.GAME
        if (LECTURE_WORDS.any { t.contains(it) }) return VoiceScene.LECTURE
        if (intent == "SOCIAL_REPLY" || SOCIAL_WORDS.any { t.contains(it) }) return VoiceScene.SOCIAL
        return VoiceScene.CHAT
    }

    fun plan(text: String, scene: VoiceScene? = null, baseRate: Float = 1.0f): VoicePlan {
        val s = scene ?: detectScene(text)
        val rate = (baseRate.coerceIn(0.5f, 1.8f) * s.rateScale).coerceIn(0.5f, 2.0f)
        val clean = text.trim().replace(Regex("\\s+"), " ").take(400)
        val styledRaw = if (s.prefix.isNotEmpty() && !clean.startsWith(s.prefix)) s.prefix + clean else clean
        val prosody = applyProsody(styledRaw, s)
        val pauseNote = when (s) {
            VoiceScene.ALERT -> "紧急短句，提升语速与音高"
            VoiceScene.GAME -> "节拍短促，最小停顿"
            VoiceScene.LECTURE -> "放慢语速，句间自然停顿 ${s.pauseMs}ms"
            VoiceScene.SOCIAL -> "温和语气，句间停顿 ${s.pauseMs}ms"
            VoiceScene.CHAT -> "自然日常语气"
        }
        return VoicePlan(
            s, rate, s.pitch, s.pauseMs, prosody.text,
            "$pauseNote；${prosody.note}", prosody.breathCount
        )
    }

    private val BREAK_WORDS = listOf(
        "以及", "并且", "但是", "所以", "因为", "如果", "那么", "此外", "同时",
        "另外", "比如", "其中", "通过", "对于", "然后", "接着", "而且", "不过", "还有"
    )
    private val BREAK_CHARS = "，,、；;：:"

    private fun splitLongClause(clause: String, maxClause: Int): List<String> {
        if (clause.length <= maxClause) return listOf(clause)
        val parts = ArrayList<String>()
        var rest = clause.trim()
        while (rest.length > maxClause) {
            val window = rest.substring(0, minOf(maxClause + 4, rest.length))
            var cut = -1
            for (w in BREAK_WORDS) {
                val idx = window.lastIndexOf(w)
                if (idx in (maxClause / 2)..maxClause) {
                    cut = idx
                    break
                }
            }
            if (cut < 0) {
                for (i in minOf(maxClause, rest.length - 1) downTo (maxClause / 2)) {
                    if (rest[i] in BREAK_CHARS || rest[i] == '。' || rest[i] == '！' || rest[i] == '？') {
                        cut = i + 1
                        break
                    }
                }
            }
            if (cut < 0) {
                for (i in minOf(maxClause, rest.length - 1) downTo (maxClause / 2)) {
                    if (rest[i] in "的了着过和与及或在把被就都也再") {
                        cut = i + 1
                        break
                    }
                }
            }
            if (cut <= 0) cut = maxClause
            val piece = rest.substring(0, cut).trim().trim('，', ',', '、', '；', ';', '：', ':')
            if (piece.isNotEmpty()) parts.add(piece)
            rest = rest.substring(cut).trim().trimStart('，', ',', '、', '；', ';', '：', ':').trim()
        }
        if (rest.isNotEmpty()) parts.add(rest)
        return parts
    }

    /**
     * 1.16.6 拟人韵律：长句按自然词/虚词/标点断点注入换气停顿，并输出节拍停顿表；
     * 告警/游戏场景保持短促不拖拍。
     */
    fun applyProsody(text: String, scene: VoiceScene): ProsodyPlan {
        val base = text.trim().replace(Regex("\\s+"), " ")
        if (base.isEmpty()) return ProsodyPlan("", 0, emptyList(), "空文本")
        val maxClause = when (scene) {
            VoiceScene.LECTURE -> 16
            VoiceScene.SOCIAL -> 20
            VoiceScene.CHAT -> 22
            VoiceScene.GAME, VoiceScene.ALERT -> 12
        }
        if (scene == VoiceScene.GAME || scene == VoiceScene.ALERT || base.length <= maxClause) {
            val pauses = base.mapNotNull {
                when (it) {
                    '。', '！', '？', '!', '?' -> scene.pauseMs
                    '，', '；', ';', ',' -> scene.pauseMs / 2
                    else -> null
                }
            }
            return ProsodyPlan(base, 0, pauses, "短句直出，保持${scene.label}节奏")
        }
        val out = StringBuilder()
        val pauses = ArrayList<Long>()
        var breaths = 0
        val clauses = base.split(Regex("(?<=[。！？；;!?])")).filter { it.isNotBlank() }
        clauses.forEach { clause ->
            val parts = splitLongClause(clause, maxClause)
            parts.forEachIndexed { i, part ->
                if (i > 0) {
                    out.append("，")
                    breaths++
                    pauses.add(scene.pauseMs / 2)
                }
                out.append(part)
            }
            val last = clause.trimEnd().lastOrNull()
            when (last) {
                '。', '！', '？', '!', '?' -> pauses.add(scene.pauseMs)
                '，', '；', ';', ',' -> pauses.add(scene.pauseMs / 2)
            }
        }
        return ProsodyPlan(
            out.toString(), breaths, pauses,
            "长句注入 $breaths 处自然换气停顿，${scene.label}语速/音高协同"
        )
    }

    /** 在句读处插入自然停顿空格，配合 plan 的换气停顿一起喂给 TTS。 */
    fun withPauses(text: String, scene: VoiceScene): String {
        val base = text.trim().replace(Regex("\\s+"), " ")
        return if (scene == VoiceScene.GAME || scene == VoiceScene.ALERT) base
        else base.replace("，", "， ").replace("；", "； ").replace("。", "。 ")
    }

    /** 社交/通话场景一键高情商代回复（本地模板，不冒充联网生成）。 */
    fun highEqReply(contact: String, incoming: String, intent: String = ""): String {
        val name = contact.trim().ifBlank { "你" }
        val msg = incoming.trim()
        return when {
            intent.contains("拒绝") || msg.contains("借钱") || msg.contains("帮忙") && msg.contains("转账") ->
                "$name，特别理解你现在的处境，不过我这边最近确实不太方便，怕答应了反而耽误你，我先如实跟你说一声，咱们一起想别的办法。"
            msg.contains("邀请") || msg.contains("吃饭") || msg.contains("一起") ->
                "$name，谢谢你想着我，真的很开心；我确认一下手头安排，尽快给你准信，如果去不了也绝不让你空等。"
            msg.contains("生气") || msg.contains("对不起") || intent.contains("道歉") ->
                "$name，这件事确实是我考虑不周，让你不舒服了，我先认真道个歉；我会把后面的事补好，不让你再为同样的事费心。"
            msg.contains("谢谢") || intent.contains("感谢") ->
                "$name，别客气，能帮上你我也很开心；以后有需要随时说，我们之间不用这么见外。"
            msg.contains("怎么样") || msg.contains("最近") || intent.contains("关心") ->
                "$name，谢谢你还惦记着我，我最近整体还行，也在慢慢把手头的事理顺；你那边怎么样？有需要我搭手的地方尽管说。"
            else ->
                "$name，收到你的消息啦，我认真想了一下：这件事我很重视，我们找个方便的时间细聊，我会给你一个明确、靠谱的答复。"
        }
    }
}
