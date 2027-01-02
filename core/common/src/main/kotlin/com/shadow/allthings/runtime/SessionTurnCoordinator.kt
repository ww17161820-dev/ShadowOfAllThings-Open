package com.shadow.allthings.runtime

/**
 * 会话轮次协调：对标 PalmClaw `SessionTurnCoordinator` 的「每会话 Mutex + 全局有界并发」。
 *
 * 解决真机上的老大难：语音打断、定时任务、MCP 回调同时打进来时，
 * 同一会话并发跑两个大脑回合会互相踩屏、互相清队列、把语音播报叠在一起。
 * 纯 Kotlin 同步实现，无协程/Android 依赖，便于 JVM 单测。
 */
class SessionTurnCoordinator(private val maxConcurrent: Int = 2) {
    private val activeSessions = HashSet<String>()
    private val lock = Any()

    /** true = 拿到本会话本回合执行权；同会话已有回合在跑或全局已满则 false。 */
    fun tryBegin(sessionId: String): Boolean = synchronized(lock) {
        if (sessionId.isBlank()) return false
        if (sessionId in activeSessions) return false
        if (activeSessions.size >= maxConcurrent) return false
        activeSessions += sessionId
        true
    }

    fun end(sessionId: String) = synchronized(lock) { activeSessions -= sessionId }

    fun isActive(sessionId: String): Boolean = synchronized(lock) { sessionId in activeSessions }
    fun activeCount(): Int = synchronized(lock) { activeSessions.size }
    fun capacity(): Int = maxConcurrent

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (maxConcurrent <= 0) issues += "全局并发上限异常"
        return issues
    }
}
