package com.shadow.allthings.core

import java.util.concurrent.CopyOnWriteArrayList

/**
 * 内存级「用完即焚」临时区：
 * 闲聊、新闻、天气、视频、游戏过程等一次性内容只放在这里，绝不落盘；
 * 退到后台（会话结束）或显式清理时立即销毁。
 */
object EphemeralScratchpad {

    data class Entry(val role: String, val content: String, val at: Long = System.currentTimeMillis())

    private val items = CopyOnWriteArrayList<Entry>()
    private const val MAX_ITEMS = 120
    @Volatile var destroyedCount: Int = 0
        private set

    fun add(role: String, content: String) {
        if (content.isBlank()) return
        items.add(Entry(role, content.take(2000)))
        while (items.size > MAX_ITEMS) items.removeAt(0)
    }

    /** P2-24：limit <= 0 直接返回空列表，绝不当成「取全部」。 */
    fun recent(limit: Int): List<Entry> {
        if (limit <= 0) return emptyList()
        return items.takeLast(limit)
    }

    fun size(): Int = items.size

    /** 会话结束：销毁全部临时内容。 */
    fun destroySession() {
        destroyedCount += items.size
        items.clear()
    }
}
