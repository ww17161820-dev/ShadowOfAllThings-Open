package com.shadow.allthings.core

/** 首次启动 3 步新手交互指引（文案与步骤纯数据，便于测试与后续国际化）。 */
object Onboarding {
    const val PREFS_KEY = "onboarding_done"

    data class Step(val title: String, val detail: String)

    val steps: List<Step> = listOf(
        Step("开启无障碍", "授权后影子才能真正替你看屏与点按；未开启时也可正常浏览与对话。"),
        Step("认识 34 张能力卡", "主界面默认全展开；每张卡可单独开关并【立即测试】，绿灯即在线。"),
        Step("直接说人话", "例如「查知识库：应用闪退」「打开设置」「跑段脚本」「扫描局域网」。")
    )

    /**
     * v5.1.3 首启分层引导：目标设定 → 必要权限 → 可选增强（可跳过）→ 演示第一个任务 → 展开全部面板。
     * 每层都能跳过，绝不把用户卡在权限墙上；状态由真实权限探针驱动，不伪造绿勾。
     */
    data class Tier(
        val id: String,
        val title: String,
        val detail: String,
        val skippable: Boolean
    )

    val tiers: List<Tier> = listOf(
        Tier("goal", "① 目标设定", "先告诉我要替你办什么（例：每天汇总消息、抢课、批量整理文件）。可直接在对话里说。", true),
        Tier("core", "② 必要权限", "无障碍看屏 + 通知使用权是看屏与点按的底座；未开也能浏览与对话。", false),
        Tier("optional", "③ 可选增强", "Shizuku、屏幕流、悬浮窗属于增强能力，可以稍后再开。", true),
        Tier("demo", "④ 演示第一个任务", "点一下真实跑一次能力总线自检，看到真实回执再继续。", true),
        Tier("expand", "⑤ 展开全部面板", "关闭引导进入主界面，五个页面与全部功能中心都可用。", true)
    )

    fun title(): String = "3 步新手交互指引"
    fun stepText(index: Int): String {
        val i = index.coerceIn(0, steps.lastIndex)
        return "${i + 1}. ${steps[i].title}：${steps[i].detail}"
    }

    fun tierText(id: String): String {
        val tier = tiers.firstOrNull { it.id == id } ?: return ""
        return tier.title + "：" + tier.detail
    }
}
