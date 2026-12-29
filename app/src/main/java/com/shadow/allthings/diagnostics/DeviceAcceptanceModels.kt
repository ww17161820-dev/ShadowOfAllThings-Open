package com.shadow.allthings.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AcceptanceStatus(val label: String) {
    PASS("PASS"),
    FAIL("FAIL"),
    SKIP("SKIP")
}

data class ProbeOutcome(
    val status: AcceptanceStatus,
    val evidence: String,
    val suggestion: String = ""
)

data class AcceptanceResult(
    val id: String,
    val chain: String,
    val status: AcceptanceStatus,
    val evidence: String,
    val suggestion: String = "",
    val elapsedMs: Long = 0L,
    val requestId: String = "",
    val at: Long = System.currentTimeMillis()
) {
    fun render(): String = buildString {
        append("[").append(id).append("] ").append(chain).append(" → ").append(status.label)
        append("（").append(elapsedMs).append("ms，").append(requestId).append("）")
        append("\n  证据：").append(evidence.ifBlank { "无" })
        if (suggestion.isNotBlank()) append("\n  修复建议：").append(suggestion)
    }.trim()
}

data class AcceptanceReport(
    val generatedAt: Long,
    val results: List<AcceptanceResult>,
    val appVersion: String = "",
    val device: String = ""
) {
    val passed: Int get() = results.count { it.status == AcceptanceStatus.PASS }
    val failed: Int get() = results.count { it.status == AcceptanceStatus.FAIL }
    val skipped: Int get() = results.count { it.status == AcceptanceStatus.SKIP }

    fun renderText(): String = buildString {
        append("【万物之影 · 设备自检/验收报告】\n")
        append("生成时间：").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(generatedAt))).append("\n")
        if (appVersion.isNotBlank()) append("应用版本：").append(appVersion).append("\n")
        if (device.isNotBlank()) append("设备：").append(device).append("\n")
        append("汇总：共 ").append(results.size).append(" 条链路，PASS ").append(passed)
            .append(" / FAIL ").append(failed).append(" / SKIP ").append(skipped)
            .append("（纯本地离线生成，零联网）\n")
        results.forEach { append("\n").append(it.render()).append("\n") }
    }.trim()
}

interface DeviceAcceptanceProbe {
    val id: String
    val chain: String
    fun run(): ProbeOutcome
}
