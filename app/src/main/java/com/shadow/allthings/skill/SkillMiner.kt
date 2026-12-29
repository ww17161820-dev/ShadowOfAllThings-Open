package com.shadow.allthings.skill

import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.AutomationMemoryRepository
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.data.TextTokens

/**
 * 技能沉淀器：
 * - 全链路真实成功 → 提炼结构化技能卡（关键词 + 动作链），下次 0.05 秒内可召回；
 * - 失败轨迹 → 只进错题本，绝不进技能库。
 */
class SkillMiner(private val memory: AutomationMemoryRepository) {

    fun match(goal: String): SkillCard? = memory.matchSkill(goal)

    fun distill(goal: String, steps: List<ActionStep>, elapsedMs: Long): SkillCard? {
        if (goal.isBlank() || steps.isEmpty()) return null
        val name = cardName(goal)
        val keywords = keywords(goal, steps)
        val existing = memory.skills().firstOrNull { it.name == name }
        val success = (existing?.successCount ?: 0) + 1
        val fail = existing?.failCount ?: 0
        val avg = if (existing == null || existing.avgMs <= 0) elapsedMs
        else (existing.avgMs * 3 + elapsedMs) / 4
        memory.saveSkill(
            name = name,
            goal = goal,
            keywords = keywords,
            steps = ActionCodec.encode(SkillBinder.templatize(steps, goal)),
            successCount = success,
            failCount = fail,
            avgMs = avg
        )
        return memory.skills().firstOrNull { it.name == name }
    }

    fun recordFailure(goal: String, reason: String, steps: List<ActionStep>) {
        if (goal.isBlank()) return
        memory.recordMistake(goal, reason.take(200), ActionCodec.encode(steps))
    }

    fun cardName(goal: String): String {
        val cleaned = goal.replace(Regex("\\s+"), " ").trim()
        return "技能·" + cleaned.take(16)
    }

    fun keywords(goal: String, steps: List<ActionStep>): List<String> {
        val raw = buildString {
            append(goal).append(' ')
            steps.forEach {
                append(it.target).append(' ').append(it.value).append(' ')
            }
        }
        return TextTokens.tokenize(raw)
            .filter { it.length >= 2 && it !in STOPWORDS }
            .distinct()
            .take(10)
    }

    companion object {
        private val STOPWORDS = setOf(
            "打开", "点击", "然后", "一个", "这个", "那个", "帮我", "一下", "可以",
            "现在", "然后", "并且", "进行", "使用", "操作", "执行", "输入", "然后"
        )
    }
}
