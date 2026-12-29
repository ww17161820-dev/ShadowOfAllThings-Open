package com.shadow.allthings.speech

/**
 * 全局语音播放状态：主界面语音播报与免提服务共用，用于回声抑制（播放时不让识别器把自己的声音当用户指令）。
 */
object VoicePlaybackState {
    @Volatile
    var speaking: Boolean = false
        private set

    @Volatile
    var lastSpoken: String = ""
        private set

    @Volatile
    var lastSpokenAt: Long = 0L
        private set

    fun begin(text: String) {
        lastSpoken = text
        lastSpokenAt = System.currentTimeMillis()
        speaking = true
    }

    fun end() {
        speaking = false
        lastSpokenAt = System.currentTimeMillis()
    }

    fun isRecentEcho(candidate: String, windowMs: Long = 5000L): Boolean {
        val last = lastSpoken
        if (last.isEmpty()) return false
        if (System.currentTimeMillis() - lastSpokenAt > windowMs) return false
        val a = candidate.filter { it.isLetterOrDigit() }
        val b = last.filter { it.isLetterOrDigit() }
        if (a.isEmpty() || b.isEmpty()) return false
        val overlap = a.count { it in b }
        return overlap.toFloat() / a.length >= 0.55f
    }
}
