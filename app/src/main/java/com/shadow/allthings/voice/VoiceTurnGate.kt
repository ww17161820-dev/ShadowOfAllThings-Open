package com.shadow.allthings.voice

import com.shadow.allthings.runtime.SessionTurnCoordinator

/** 回合来源：语音、定时任务、MCP 回调、自动化闭环共用同一个门禁。 */
enum class VoiceTurnSource(val label: String) {
    VOICE("语音"),
    TIMER("定时任务"),
    MCP("MCP 回调"),
    AUTOMATION("自动化闭环")
}

data class TurnVerdict(val allowed: Boolean, val reason: String, val preempted: Boolean = false) {
    fun recovery(): String = if (allowed) "" else "会话回合门禁拒绝：${reason}"
}

/**
 * 语音回合门禁：把 PalmClaw `SessionTurnCoordinator` 的「每会话互斥 + 全局有界并发」
 * 真正接到语音入口上，解决语音打断、定时任务、MCP 回调、自动化闭环同时打进来时
 * 同会话并发跑两个大脑回合、互相踩屏 / 清队列 / 叠播报的问题。
 *
 * 抢占语义：用户开口（barge-in）时语音必须能挤掉正在跑的低优先级回合，
 * 由 [preempt] 先释放旧占用再 acquire；定时任务与 MCP 回调不能反向抢占语音。
 * 纯 Kotlin，无 Android 依赖，可 JVM 单测。
 */
class VoiceTurnGate(
    private val defaultSession: String = "voice-main",
    private val turns: SessionTurnCoordinator = SessionTurnCoordinator(maxConcurrent = 2)
) {
    private val owners = HashMap<String, VoiceTurnSource>()
    private val lock = Any()

    /** 获取一个回合执行权；同会话已有回合或全局已满时返回结构化拒绝原因。 */
    fun acquire(source: VoiceTurnSource, sessionId: String = defaultSession): TurnVerdict =
        synchronized(lock) {
            if (sessionId.isBlank()) return TurnVerdict(false, "会话标识为空")
            val busy = owners[sessionId]
            // 同一来源重入视为重置本回合（语音 start 被重复调用），不额外占用并发额度
            if (busy == source) return TurnVerdict(true, "${source.label}重入本回合")
            if (busy != null) return TurnVerdict(false, "会话 $sessionId 正由「${busy.label}」占用")
            if (!turns.tryBegin(sessionId)) {
                return TurnVerdict(false, "全局并发已达上限 ${turns.capacity()}")
            }
            owners[sessionId] = source
            TurnVerdict(true, "${source.label}已获得回合执行权")
        }

    /** 用户开口打断：语音可抢占任意来源，其他来源只能抢占比自己更低优先级的回合。 */
    fun preempt(source: VoiceTurnSource, sessionId: String = defaultSession): TurnVerdict =
        synchronized(lock) {
            val busy = owners[sessionId]
            if (busy == null) return acquire(source, sessionId)
            if (busy == source) return TurnVerdict(true, "${source.label}本就持有回合")
            if (source != VoiceTurnSource.VOICE && busy == VoiceTurnSource.VOICE) {
                return TurnVerdict(false, "语音回合进行中，${source.label}不得抢占")
            }
            turns.end(sessionId)
            owners.remove(sessionId)
            if (!turns.tryBegin(sessionId)) return TurnVerdict(false, "抢占后全局并发已满")
            owners[sessionId] = source
            TurnVerdict(true, "${source.label}抢占「${busy.label}」成功", preempted = true)
        }

    fun release(sessionId: String = defaultSession): Boolean = synchronized(lock) {
        val had = owners.remove(sessionId) != null
        turns.end(sessionId)
        had
    }

    fun isActive(sessionId: String = defaultSession): Boolean = synchronized(lock) {
        owners.containsKey(sessionId) && turns.isActive(sessionId)
    }

    fun owner(sessionId: String = defaultSession): VoiceTurnSource? = synchronized(lock) { owners[sessionId] }
    fun activeCount(): Int = synchronized(lock) { owners.size }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (defaultSession.isBlank()) issues += "缺少默认会话标识"
        issues += turns.verify()
        val g = VoiceTurnGate("verify-session", SessionTurnCoordinator(maxConcurrent = 1))
        if (!g.acquire(VoiceTurnSource.VOICE).allowed) issues += "首回合应可获取"
        if (g.acquire(VoiceTurnSource.TIMER).allowed) issues += "同会话并发未被互斥"
        if (!g.preempt(VoiceTurnSource.VOICE).allowed) issues += "语音抢占失败"
        if (g.acquire(VoiceTurnSource.MCP).allowed) issues += "非语音来源不得抢占语音"
        g.release()
        if (g.isActive()) issues += "回合释放后仍为活跃"
        return issues
    }
}
