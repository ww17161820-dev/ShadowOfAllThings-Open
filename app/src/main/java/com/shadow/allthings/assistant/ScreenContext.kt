package com.shadow.allthings.assistant

import com.shadow.allthings.vision.VisionHub

/**
 * 屏幕上下文：把当前画面的 OCR 文本带进多轮对话，解决「刚才那个页面说了啥」「点第三个」这类问题。
 * 只在用户明确提到屏幕/页面/刚才时才读取，避免无谓截屏耗电。
 */
object ScreenContext {

    data class Snapshot(val text: String, val blocks: Int)

    private val HINTS = listOf(
        "这个页面", "当前屏幕", "屏幕上", "这一页", "这个界面", "刚才那",
        "这里写", "第几个", "帮我看看这", "屏幕上写的", "现在显示"
    )

    fun isScreenQuery(text: String): Boolean = HINTS.any { text.contains(it) }

    /** 读取一次屏幕；未授权或识别为空返回 null，由调用方降级。 */
    suspend fun read(): Snapshot? {
        val frame = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenContext") { VisionHub.readScreen() }.getOrNull() ?: return null
        val text = frame.blocks.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ").trim()
        if (text.length < 4) return null
        return Snapshot(text.take(1200), frame.blocks.size)
    }
}
