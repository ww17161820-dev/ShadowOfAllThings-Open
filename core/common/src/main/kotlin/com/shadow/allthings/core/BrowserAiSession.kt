package com.shadow.allthings.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class BrowserAiRequest(
    val id: String,
    val question: String,
    val context: String,
    val at: Long = System.currentTimeMillis()
)

data class BrowserAiTurn(val question: String, val answer: String, val at: Long = System.currentTimeMillis())

/**
 * 内置浏览器 AI 助手模式的会话桥：
 * FourStageQuest 三阶发出 request → BrowserScreen 收到并由浏览器 AI 模式回答 → 回填请求方。
 * 同时保留多轮追问历史，供用户继续在 BrowserScreen 里追问。
 */
object BrowserAiSession {

    private val _request = MutableStateFlow<BrowserAiRequest?>(null)
    val request: StateFlow<BrowserAiRequest?> = _request

    private val _turns = MutableStateFlow<List<BrowserAiTurn>>(emptyList())
    val turns: StateFlow<List<BrowserAiTurn>> = _turns

    val aiMode = MutableStateFlow(false)

    private val waiters = ConcurrentHashMap<String, CompletableDeferred<String>>()
    @Volatile var lastAnsweredBy: String = ""

    fun openMode() { aiMode.value = true }

    fun closeMode() {
        aiMode.value = false
        _request.value = null
    }

    suspend fun ask(question: String, context: String, timeoutMs: Long = 9000): String? {
        val id = "bai-" + UUID.randomUUID()
        val deferred = CompletableDeferred<String>()
        waiters[id] = deferred
        aiMode.value = true
        _request.value = BrowserAiRequest(id, question, context.take(4000))
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }?.also { answer ->
                addTurn(question, answer)
            }
        } finally {
            waiters.remove(id)
            if (_request.value?.id == id) _request.value = null
        }
    }

    fun respond(id: String, answer: String, by: String = "浏览器 AI 助手"): Boolean {
        val d = waiters.remove(id) ?: return false
        lastAnsweredBy = by
        d.complete(answer)
        return true
    }

    fun addTurn(question: String, answer: String) {
        _turns.value = (_turns.value + BrowserAiTurn(question, answer)).takeLast(20)
    }

    fun clearTurns() { _turns.value = emptyList() }
}
