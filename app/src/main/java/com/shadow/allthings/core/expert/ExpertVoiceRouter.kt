package com.shadow.allthings.core.expert

/**
 * 专家中心语音/文本指令路由（纯 Kotlin，确定性，可单测）。
 * 支持：
 *  - 「打开专家中心 / 进入万物专家中心」→ [Command.OpenCenter]
 *  - 「叫测试专家检查应用 / 让法律顾问看看合同」→ [Command.RunExpert]
 *  - 「让专家团帮我做方案 / 专家团帮我验收」→ [Command.RunTeam]
 *  - 「搜索数据专家 / 找一下 Android 专家」→ [Command.Search]
 * 其余文本返回 null，交回原有对话链路。
 */
sealed class ExpertVoiceCommand {
    object OpenCenter : ExpertVoiceCommand()
    data class RunTeam(val goal: String, val teamId: String? = null) : ExpertVoiceCommand()
    data class RunExpert(val expertKeyword: String, val goal: String) : ExpertVoiceCommand()
    data class Search(val query: String) : ExpertVoiceCommand()
}

object ExpertVoiceRouter {

    private val openRegex = Regex("(打开|进入|去|看看|打开一下).{0,6}(万物)?专家(中心|目录|团)")
    private val callRegex = Regex("(叫|让|请)(.{1,12}?专家).{0,4}(检查|看看|评审|处理|帮|做|分析|给|写|排查|验收)")
    private val teamRegex = Regex("(让|叫|请)?专家团.{0,6}(帮我|帮忙|做|来|处理|验收|出|给|写|分析)")
    private val searchRegex = Regex("(搜索|查找|找一下|找).{0,4}(.{1,12}?)(专家|画像|能力条目)")

    fun parse(raw: String): ExpertVoiceCommand? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (openRegex.containsMatchIn(t)) return ExpertVoiceCommand.OpenCenter
        val team = teamRegex.find(t)
        if (team != null) {
            val id = when {
                t.contains("安全") || t.contains("合规") || t.contains("隐私") -> "team:security"
                t.contains("内容") || t.contains("文案") || t.contains("增长") -> "team:content"
                t.contains("验收") || t.contains("工程") || t.contains("测试") || t.contains("构建") -> "team:engineering"
                else -> null
            }
            return ExpertVoiceCommand.RunTeam(t, id)
        }
        val call = callRegex.find(t)
        if (call != null) {
            val keyword = call.groupValues[2].removeSuffix("专家").ifBlank { call.groupValues[2] }
            return ExpertVoiceCommand.RunExpert(keyword, t)
        }
        val search = searchRegex.find(t)
        if (search != null) {
            val q = search.groupValues[2].trim()
            if (q.isNotEmpty()) return ExpertVoiceCommand.Search(q)
        }
        return null
    }
}
