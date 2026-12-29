package com.shadow.allthings.swarm

enum class SubTaskKind { KNOWLEDGE, ACTION, SCRIPT, DEVICE, SCHEDULE, GENERIC }

data class SubTask(
    val index: Int,
    val kind: SubTaskKind,
    val title: String,
    val payload: String
)

data class TaskPlan(
    val goal: String,
    val subtasks: List<SubTask>,
    val rationale: String
)

/**
 * 任务拆解器（纯规则，离线确定性）：
 * 把复合句按连接词切开，再按语义线索分派给知识库/屏幕动作/脚本/设备/定时执行器。
 */
class TaskPlanner {

    private val splitters = Regex("(并且|然后|接着|同时|再|，|,|；|;|\\s+并\\s+)")

    fun plan(goal: String): TaskPlan {
        val cleaned = goal
            .removePrefix("拆解任务：")
            .removePrefix("拆解任务:")
            .removePrefix("分几个分身：")
            .removePrefix("蜂群：")
            .trim()
        val clauses = cleaned.split(splitters)
            .map { it.trim().trim('。', '！', '!', '？', '?') }
            .filter { it.length >= 2 && it !in CONNECTORS }
            .distinct()
            .take(6)
        val source = if (clauses.isEmpty()) listOf(cleaned) else clauses
        val subtasks = source.mapIndexed { index, clause ->
            SubTask(index, classify(clause), clause.take(40), clause)
        }
        val rationale = when {
            subtasks.size == 1 -> "单点任务，直接执行"
            else -> "复合任务，拆为 ${subtasks.size} 段并行/接力执行"
        }
        return TaskPlan(cleaned, subtasks, rationale)
    }

    fun classify(clause: String): SubTaskKind {
        val t = clause.lowercase()
        return when {
            listOf("脚本", "python", "js", "代码").any { t.contains(it) } -> SubTaskKind.SCRIPT
            listOf("扫描", "局域网", "设备", "连接电脑", "局域网").any { t.contains(it) } -> SubTaskKind.DEVICE
            listOf("定时", "每天", "闹钟", "到点").any { t.contains(it) } -> SubTaskKind.SCHEDULE
            listOf("打开", "点击", "点开", "输入", "滑动", "下滑", "返回", "桌面").any { t.contains(it) } ->
                SubTaskKind.ACTION
            listOf("查", "知识", "攻略", "排障", "原理", "为什么", "怎么解决", "技巧").any { t.contains(it) } ->
                SubTaskKind.KNOWLEDGE
            else -> SubTaskKind.GENERIC
        }
    }

    companion object {
        private val CONNECTORS = setOf("并且", "然后", "接着", "同时", "再", "并")
    }
}
