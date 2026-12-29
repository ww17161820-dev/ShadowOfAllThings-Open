package com.shadow.allthings.digital

enum class RecoveryKind { NONE, PERMISSION, RISK, NOT_FOUND, NO_EFFECT, TIMEOUT, EMPTY, UNKNOWN }

data class RecoveryAdvice(
    val kind: RecoveryKind,
    val retryable: Boolean,
    val label: String,
    val advice: String
)

/** 把执行失败翻译成原因与下一步建议，避免只返回一句「失败」。 */
object ActionRecovery {

    fun classify(detail: String, verified: Boolean = false, ok: Boolean): RecoveryAdvice {
        if (ok) {
            return RecoveryAdvice(
                RecoveryKind.NONE, false, "已完成",
                if (verified) "动作已通过界面验证。" else "命令已执行完成。"
            )
        }
        val text = detail.lowercase()
        return when {
            text.contains("无障碍") || text.contains("未授权") || text.contains("权限") ->
                RecoveryAdvice(RecoveryKind.PERMISSION, false, "权限不足", "请先在系统设置中开启无障碍或对应权限，再重新发起任务。")
            text.contains("需要确认") || text.contains("需要你确认") || text.contains("本机确认") ||
                text.contains("高危") || text.contains("高风险") || text.contains("审批") ->
                RecoveryAdvice(RecoveryKind.RISK, false, "需要确认", "该操作涉及高风险，需在本机完成确认后执行。")
            text.contains("假成功") || text.contains("没有变化") || text.contains("未生效") ||
                text.contains("界面没有") || text.contains("没有出现") || text.contains("未出现") ||
                text.contains("无变化") ->
                RecoveryAdvice(RecoveryKind.NO_EFFECT, true, "界面未变化", "目标控件可能未命中或页面尚未稳定，可等待后换入口重试。")
            text.contains("未找到") || text.contains("找不到") || text.contains("不存在") ||
                text.contains("没有找到") || text.contains("不在") ->
                RecoveryAdvice(RecoveryKind.NOT_FOUND, true, "目标未找到", "当前页面未发现目标，可滚动、返回或换用应用名称重试。")
            text.contains("超时") || text.contains("timeout") || text.contains("timed out") ->
                RecoveryAdvice(RecoveryKind.TIMEOUT, true, "执行超时", "可检查网络/应用是否卡住，稍后重试一次。")
            text.contains("为空") || text.contains("empty") ->
                RecoveryAdvice(RecoveryKind.EMPTY, false, "缺少输入", "请补充目标、内容或参数后重新执行。")
            else ->
                RecoveryAdvice(RecoveryKind.UNKNOWN, true, "执行失败", "可保留当前页面并重试一次；仍失败时请提供当前屏幕内容。")
        }
    }

    fun report(title: String, detail: String, verified: Boolean, ok: Boolean): String {
        val advice = classify(detail, verified, ok)
        return if (ok) {
            "已完成：$title。\n${detail.ifBlank { advice.advice }}"
        } else {
            DigitalPersona.failure(title, "${advice.label}：$detail", advice.advice)
        }
    }
}
