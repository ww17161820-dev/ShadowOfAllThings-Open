package com.shadow.allthings.core

/**
 * 拟人架构思考：8 步确定性思维链（纯逻辑，无 Android 依赖）。
 *
 * 每一步都产出可展示的中间结果，供助手中枢、五客闸门与知识蒸馏共用：
 *   1 感知 → 2 归一 → 3 意图 → 4 槽位 → 5 记忆 → 6 推演 → 7 风险闸门 → 8 验收标准
 *
 * 它是"确定性状态机"，不是大模型：同样的输入永远得到同样的轨迹，便于审计与单测。
 */
object ReasoningChain {

    data class Step(val index: Int, val name: String, val result: String)

    data class Trace(val input: String, val steps: List<Step>) {
        val risky: Boolean
            get() = steps.firstOrNull { it.index == 7 }?.result?.startsWith("需确认") == true
        val summary: String
            get() = steps.joinToString("\n") { "${it.index}. ${it.name}：${it.result}" }
    }

    private val FILLERS = listOf(
        "请帮我", "帮我", "麻烦", "一下", "能不能", "可以", "谢谢", "嗯", "那个", "就是"
    )

    private val RISK_WORDS = listOf(
        "转账", "支付", "清空", "删除", "格式化", "卸载", "root", "刷机",
        "攻击", "爆破", "注入", "提权", "反制", "抓包"
    )

    private val AUTH_WORDS = listOf("授权", "演练", "已授权", "自有", "客户授权", "书面")

    private val INTENTS = listOf(
        "OPEN" to listOf("打开", "启动", "进入", "点开"),
        "SEARCH" to listOf("搜索", "查一下", "查找", "检索", "搜一下"),
        "CLICK" to listOf("点击", "点一下", "按一下", "按下"),
        "LEARN" to listOf("学习", "记住", "教我", "怎么"),
        "SECURITY" to listOf("安全", "审计", "漏洞", "溯源", "逆向"),
        "KNOWLEDGE" to listOf("知识库", "七大知识库", "资料", "是什么", "为什么")
    )

    fun trace(input: String, memory: String = ""): Trace {
        val raw = input.trim()
        val steps = ArrayList<Step>(8)

        val perceived = raw.replace(Regex("\\s+"), " ").take(200)
        steps.add(Step(1, "感知", if (perceived.isBlank()) "空输入" else "收到 ${perceived.length} 字指令"))

        var normalized = perceived
        FILLERS.forEach { normalized = normalized.replace(it, "") }
        normalized = normalized.trim()
        steps.add(Step(2, "归一", normalized.ifBlank { "（归一后为空，保持原样）" }))

        val intent = INTENTS.firstOrNull { (_, words) -> words.any { normalized.contains(it) || perceived.contains(it) } }
        steps.add(Step(3, "意图", intent?.first ?: "CHAT"))

        val slots = ArrayList<String>()
        Regex("""https?://[^\s，。]+""").findAll(perceived).forEach { slots.add("url=${it.value}") }
        Regex("""\b\d+(?:\.\d+)?\b""").findAll(perceived).forEach { slots.add("num=${it.value}") }
        Regex("""[A-Za-z][\w.]+\.[A-Za-z]{2,}""").findAll(perceived).forEach { slots.add("host=${it.value}") }
        steps.add(Step(4, "槽位", slots.distinct().take(6).joinToString("，").ifBlank { "无显式槽位，按多轮追问处理" }))

        steps.add(Step(5, "记忆", memory.ifBlank { "无可用上下文（首轮）" }.take(120)))

        val plan = when (intent?.first) {
            "OPEN" -> "候选动作：解析目标应用 → 无障碍/特权拉起 → 画面指纹复核"
            "SEARCH" -> "候选动作：七大知识库 FTS5 检索 → 技能库 BM25 → 对话百科兜底"
            "CLICK" -> "候选动作：节点文字/描述定位 → 拟人轨迹点按 → 复核点击生效"
            "LEARN" -> "候选动作：拆解步骤 → 沙箱预演 → 沉淀技能卡"
            "SECURITY" -> "候选动作：确认授权范围 → 安全闸门 → 执行 → 独立校验 → 审计"
            "KNOWLEDGE" -> "候选动作：规划主题 → 蒸馏闭环 → 可信知识入库"
            else -> "候选动作：本地语义应答 → 必要时检索七大知识库"
        }
        steps.add(Step(6, "推演", plan))

        val risky = RISK_WORDS.any { perceived.contains(it) }
        val authorized = AUTH_WORDS.any { perceived.contains(it) }
        steps.add(
            Step(
                7, "风险闸门",
                when {
                    !risky -> "放行（无高危词）"
                    risky && authorized -> "放行但留痕（声明了授权范围）"
                    else -> "需确认（高危动作，未声明授权 → 指纹/密码硬锁）"
                }
            )
        )

        steps.add(
            Step(
                8, "验收",
                when {
                    intent?.first == "OPEN" -> "验收：目标包名进入前台 + 画面指纹变化"
                    intent?.first == "SEARCH" -> "验收：返回 ≥1 条结果并附来源"
                    intent?.first == "SECURITY" -> "验收：独立校验通过才允许标 VERIFIED"
                    intent?.first == "KNOWLEDGE" -> "验收：ShadowLab 复核通过才标【可信知识】"
                    else -> "验收：回答可复述、不编造、失败如实说明"
                }
            )
        )
        return Trace(input, steps)
    }
}
