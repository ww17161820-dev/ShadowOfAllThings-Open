package com.shadow.allthings.automation

/**
 * 元素编号视图：把当前屏幕压成一份「[序号] 文字（角色）」清单。
 *
 * 对齐 Phone-MCP / Mobilerun 这类成熟实现的做法——先给编号，再按编号点，
 * 比让模型或规则直接猜坐标稳得多，也便于日志复盘与人工接管。
 */
object ElementIndex {

    data class Item(val index: Int, val element: UiElement)

    /** 只收可交互、有文字、几何合法的元素，按从上到下、从左到右编号。 */
    fun build(snapshot: ScreenSnapshot, max: Int = 60): List<Item> {
        val picked = ArrayList<Item>(max)
        val seen = HashSet<String>()
        val sorted = snapshot.elements
            .asSequence()
            .filter { it.enabled && it.label.isNotBlank() }
            .filter { it.clickable || it.editable }
            .filter { it.right > it.left && it.bottom > it.top }
            .sortedWith(compareBy({ it.top / 12 }, { it.left }))
        for (el in sorted) {
            if (picked.size >= max) break
            // 同一格里的父子节点会重复报同一段文字，按「文字 + 粗粒度坐标」去重
            val key = "${el.label}@${el.centerX / 24},${el.centerY / 24}"
            if (!seen.add(key)) continue
            picked.add(Item(picked.size + 1, el))
        }
        return picked
    }

    fun render(items: List<Item>): String =
        items.joinToString("\n") { "[${it.index}] ${it.element.label}（${roleOf(it.element)}）" }

    fun roleOf(e: UiElement): String = if (e.editable) "输入框" else "按钮"

    /**
     * 从「点 #3」「点击 3」「第3个」里取编号；没有数字返回 null。
     * 只接受纯数字/带 # 的短句，避免把「点击开始游戏」误判成编号。
     */
    fun parseIndex(text: String): Int? {
        val trimmed = text.trim()
        val hasHash = trimmed.contains("#")
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        if (!hasHash && trimmed.length > 4) return null
        if (!hasHash && trimmed != digits) return null
        return digits.toIntOrNull()
    }
}
