package com.shadow.allthings.ui.controllers

/**
 * 全量看板统计控制器（纯格式化/合并逻辑，可单测）。
 *
 * 2.0.2 P0-4：彻底删除 593775/420000/9581/14640 这类硬编码基线兜底。
 * 页面看到的每个数字都必须来自真实读取（只读镜像 / 加密库 / 职业库），
 * 读不到就显示 0，由 GlobalUiStateHub 统一标记空态——不允许用常量把数字「撑」起来。
 */
object StatsController {

    data class Stats(
        val knowledge: Int,
        val chatbook: Int,
        val skills: Int,
        val careers: Int,
        val disciplines: Int,
        val capabilities: Int
    )

    /** 原样透传真实读数；任何负数归零，绝不与常量取 max。 */
    fun merge(
        knowledge: Int = 0,
        chatbook: Int = 0,
        skills: Int = 0,
        careers: Int = 0,
        disciplines: Int = 0,
        capabilities: Int = 0
    ): Stats = Stats(
        knowledge = knowledge.coerceAtLeast(0),
        chatbook = chatbook.coerceAtLeast(0),
        skills = skills.coerceAtLeast(0),
        careers = careers.coerceAtLeast(0),
        disciplines = disciplines.coerceAtLeast(0),
        capabilities = capabilities.coerceAtLeast(0)
    )

    fun formatNote(stats: Stats, upgradeNote: String, mirrorError: String?): String =
        (if (upgradeNote.isNotBlank()) "$upgradeNote ｜ " else "") +
            "全量统计：知识 ${stats.knowledge} · 百科 ${stats.chatbook} · 技能 ${stats.skills} · 职业 ${stats.careers} · " +
            "学科 ${stats.disciplines} · 能力卡 ${stats.capabilities}" +
            if (!mirrorError.isNullOrBlank()) "（镜像校验异常：$mirrorError）" else ""
}
