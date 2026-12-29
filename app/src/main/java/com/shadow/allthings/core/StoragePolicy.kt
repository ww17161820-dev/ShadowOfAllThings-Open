package com.shadow.allthings.core

import com.shadow.allthings.data.KnowledgeLibrary

enum class StoreKind { KNOWLEDGE, SKILL, CAREER, NONE }

enum class StoreDecision { STORE, BURN }

/**
 * 严格入库边界铁律：
 * 只有①七大知识库高价值原理/法规/编程/游戏策略/网络安全/排障/工作经验、②技能卡、③职业卡
 * 才允许提纯写入加密用户库 shadow_user_rw.db；新闻、天气、视频、游戏过程等一次性资料用完即焚。
 */
object StoragePolicy {

    /**
     * 2.1.1 P2-24：只把**真正的实时/临时信息**列为即焚。
     * 旧实现用「临时 / 一次性 / 聊天记录」这类宽词，把「临时身份证办理流程」「一次性工伤医疗补助金」
     * 「聊天记录法律证据」这类长期专业知识也误焚了。
     */
    private val ephemeralWords = listOf(
        "今日天气", "今天天气怎么样", "明天天气", "天气预报", "实时天气",
        "最新新闻", "今日新闻", "实时新闻", "热搜", "热榜", "股票行情", "实时股价",
        "彩票开奖", "比赛结果", "今日比分", "综艺", "电影票房", "短视频", "刷视频",
        "游戏过程", "这把游戏", "刚才那局", "对话记录", "临时配置",
        "now playing", "latest news", "today's weather", "stock price", "temporary config"
    )

    /** 长期专业知识保护词：命中即绝不即焚（即使同时出现「临时 / 一次性」等字面）。 */
    private val longTermProtected = listOf(
        "办理流程", "流程", "规范", "标准", "法律", "法规", "条款", "合规", "证据", "司法",
        "算法", "原理", "机制", "补助金", "工伤", "社保", "医保", "公积金", "身份证",
        "用电安全", "安全规范", "otp", "一次性密码", "直播带货", "合规法律", "数值算法"
    )

    private fun normalize(raw: String): String =
        java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
            .replace(Regex("""[\u200B-\u200D\uFEFF]"""), "")
            .lowercase()

    private val knowledgeSignals: Map<KnowledgeLibrary, List<String>> = mapOf(
        KnowledgeLibrary.ENCYCLOPEDIA to listOf(
            "原理", "定律", "定理", "历史", "朝代", "地理", "物理", "化学", "生物", "数学",
            "天文", "文学", "哲学", "物种", "行星", "元素", "文化", "人类学", "经济学原理"
        ),
        KnowledgeLibrary.REALITY to listOf(
            "法律", "法规", "合同", "社保", "公积金", "医保", "个税", "诉讼", "劳动法", "办事流程",
            "医疗", "症状", "用药", "疾病", "治疗", "心理", "抑郁", "焦虑", "理财", "保险", "租房", "维权"
        ),
        KnowledgeLibrary.PROGRAMMING to listOf(
            "编程", "代码", "函数", "算法", "数据结构", "数据库", "接口", "框架", "编译", "并发",
            "协程", "异步", "线程", "锁", "死锁", "内存", "网络协议", "docker", "git", "sql",
            "python", "kotlin", "java", "架构"
        ),
        KnowledgeLibrary.GAME to listOf(
            "游戏机制", "阵容", "出装", "对局", "关卡", "副本", "攻略", "连招", "段位", "卡池",
            "资源规划", "策略", "角色", "装备", "天赋", "团战", "推塔", "野区"
        ),
        KnowledgeLibrary.SECURITY to listOf(
            "网络安全", "漏洞", "渗透", "加密", "认证", "权限", "防火墙", "注入", "逆向", "取证",
            "威胁", "攻防", "合规", "零信任", "木马", "钓鱼", "xss", "csrf", "cve"
        ),
        KnowledgeLibrary.TROUBLESHOOTING to listOf(
            "故障", "排障", "排查", "报错", "异常", "崩溃", "闪退", "卡顿", "断网", "无法连接",
            "数据恢复", "驱动", "重装", "备份", "还原", "蓝屏", "黑屏", "安装失败"
        ),
        KnowledgeLibrary.WORK to listOf(
            "SOP", "工作流", "流程", "交付物", "复盘", "汇报", "周报", "绩效", "审批", "台账",
            "岗位", "行业", "客户", "项目", "验收", "风险", "模板"
        )
    )

    fun isEphemeral(text: String): Boolean {
        val t = normalize(text)
        if (t.isBlank()) return false
        // 长期专业知识优先保护：只要命中保护词，就绝不当即焚
        if (longTermProtected.any { t.contains(it) }) return false
        return ephemeralWords.any { t.contains(it) }
    }

    fun classifyKnowledge(text: String): KnowledgeLibrary? {
        if (text.isBlank() || isEphemeral(text)) return null
        var best: KnowledgeLibrary? = null
        var bestScore = 0
        for ((lib, words) in knowledgeSignals) {
            val score = words.count { text.contains(it, ignoreCase = true) }
            if (score > bestScore) {
                bestScore = score
                best = lib
            }
        }
        return if (bestScore >= 1) best else null
    }

    fun classify(text: String, hasSop: Boolean = false, hasActionChain: Boolean = false): StoreKind {
        if (text.isBlank() || isEphemeral(text)) return StoreKind.NONE
        if (hasActionChain || hasSop) return StoreKind.CAREER
        if (text.contains("SKILL.md", true) || text.startsWith("# ") && text.contains("技能")) return StoreKind.SKILL
        return if (classifyKnowledge(text) != null) StoreKind.KNOWLEDGE else StoreKind.NONE
    }

    fun decide(kind: StoreKind, content: String): StoreDecision {
        if (kind == StoreKind.NONE) return StoreDecision.BURN
        if (content.isBlank() || content.length < 12) return StoreDecision.BURN
        if (isEphemeral(content)) return StoreDecision.BURN
        return StoreDecision.STORE
    }

    /** 入库前的统一裁决：返回 null 表示用完即焚，不得写入加密库。 */
    fun libraryFor(text: String): KnowledgeLibrary? {
        val kind = classify(text)
        if (decide(kind, text) != StoreDecision.STORE) return null
        return if (kind == StoreKind.KNOWLEDGE) classifyKnowledge(text) else null
    }

    fun shouldPersist(text: String, hasSop: Boolean = false, hasActionChain: Boolean = false): Boolean =
        decide(classify(text, hasSop, hasActionChain), text) == StoreDecision.STORE
}
