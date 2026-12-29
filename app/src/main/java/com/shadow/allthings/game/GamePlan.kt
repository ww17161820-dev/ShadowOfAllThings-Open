package com.shadow.allthings.game

/**
 * 游戏挂机计划：用纯文本描述“场景 → 动作”，便于用户自己改，也便于沉淀分享。
 *
 * 格式示例：
 * ```
 * 场景=主界面
 * 关键词=开始,主线,冒险
 * 图标=start_btn
 * 动作=tap:开始|wait:1200
 * ---
 * 场景=战斗
 * 关键词=自动,攻击
 * 动作=img:attack_btn|wait:700
 * ```
 */
data class GameScene(
    val name: String,
    val keywords: List<String> = emptyList(),
    val templates: List<String> = emptyList(),
    val actions: List<String> = emptyList()
)

data class GamePlan(
    val scenes: List<GameScene>,
    val goalScene: String = "",
    val maxRounds: Int = 80,
    val intervalMs: Long = 900,
    val stuckRounds: Int = 3
)

val DEFAULT_GAME_PLAN_SAMPLE = """
    # 场景名必填；关键词用逗号分隔；图标名来自「视觉 → 图标模板」
    # 动作用 | 分隔：tap:文字 / img:图标 / swipe:dx,dy / wait:毫秒 / back / dismiss
    场景=主界面
    关键词=开始,开始游戏,主线,继续
    图标=start_btn
    动作=tap:开始游戏|wait:1500
    ---
    场景=战斗
    关键词=自动,攻击,技能
    图标=attack_btn
    动作=img:attack_btn|wait:800
""".trimIndent()

object GamePlanParser {
    fun parse(raw: String, goalScene: String = "", maxRounds: Int = 80): GamePlan {
        val blocks = raw.split(Regex("(?m)^\\s*---\\s*$"))
        val scenes = blocks.mapNotNull { parseBlock(it) }.filter { it.name.isNotBlank() }
        return GamePlan(
            scenes = scenes,
            goalScene = goalScene.trim(),
            maxRounds = maxRounds.coerceIn(1, 9999)
        )
    }

    private fun parseBlock(block: String): GameScene? {
        var name = ""
        val keywords = ArrayList<String>()
        val templates = ArrayList<String>()
        val actions = ArrayList<String>()
        block.lineSequence().forEach { line ->
            val text = line.trim()
            if (text.isEmpty() || text.startsWith("#")) return@forEach
            val index = text.indexOf('=')
            if (index <= 0) return@forEach
            val key = text.substring(0, index).trim()
            val value = text.substring(index + 1).trim()
            when (key) {
                "场景", "scene" -> name = value
                "关键词", "keyword", "keywords" -> keywords += splitList(value)
                "图标", "template", "templates" -> templates += splitList(value)
                "动作", "action", "actions" -> actions += splitActions(value)
            }
        }
        if (name.isBlank()) return null
        return GameScene(name, keywords, templates, actions)
    }

    private fun splitList(value: String): List<String> =
        value.split(',', '，', '|').map { it.trim() }.filter { it.isNotBlank() }

    /** 动作内部用 | 分隔；tap:文字 里的文字允许带空格。 */
    private fun splitActions(value: String): List<String> =
        value.split('|').map { it.trim() }.filter { it.isNotBlank() }
}
