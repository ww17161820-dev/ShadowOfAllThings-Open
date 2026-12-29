package com.shadow.allthings.game

/**
 * 虚拟手柄 / 键鼠 HID 映射：手柄按键 → 屏幕比例坐标 + 按压时长。
 *
 * 纯映射逻辑，不做任何注入；真正注入由无障碍手势或 Shizuku 通道执行，
 * 未授权时只提供键位预览，不谎称已生效。
 */
object HidMapper {

    data class Binding(
        val key: String,
        val action: String,
        val xRatio: Float,
        val yRatio: Float,
        val holdMs: Int = 40
    )

    private val defaultBindings = listOf(
        Binding("A", "普攻 / 确认", 0.82f, 0.78f),
        Binding("B", "取消 / 返回", 0.90f, 0.62f),
        Binding("X", "技能一", 0.72f, 0.72f),
        Binding("Y", "技能二", 0.63f, 0.78f),
        Binding("L1", "视角左转", 0.12f, 0.50f, 120),
        Binding("R1", "视角右转", 0.88f, 0.50f, 120),
        Binding("L2", "闪避 / 冲刺", 0.20f, 0.80f, 80),
        Binding("R2", "大招", 0.78f, 0.60f, 80),
        Binding("START", "打开背包", 0.50f, 0.08f),
        Binding("SELECT", "自动战斗开关", 0.08f, 0.08f)
    )

    fun bindings(): List<Binding> = defaultBindings

    /** 键名大小写与空白不敏感；未映射返回 null，由调用方如实提示。 */
    fun lookup(key: String): Binding? {
        val target = key.trim()
        if (target.isEmpty()) return null
        return defaultBindings.firstOrNull { it.key.equals(target, ignoreCase = true) }
    }

    /** 比例坐标 → 屏幕像素，越界一律夹到屏幕内。 */
    fun toScreen(binding: Binding, width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val x = (binding.xRatio.coerceIn(0f, 1f) * width).toInt().coerceIn(0, width - 1)
        val y = (binding.yRatio.coerceIn(0f, 1f) * height).toInt().coerceIn(0, height - 1)
        return x to y
    }

    fun describe(): String = defaultBindings.joinToString("；") { "${it.key}→${it.action}" }
}
