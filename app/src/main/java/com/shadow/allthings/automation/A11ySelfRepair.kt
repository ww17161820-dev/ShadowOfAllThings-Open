package com.shadow.allthings.automation

/** 「🛠 无障碍自修」诊断结果：可检测项如实回读，vivo 私有受限设置只给引导不假装自动完成。 */
data class A11yRepairAdvice(
    val healthy: Boolean,
    val title: String,
    val summary: String,
    val vivoRestrictedHint: String,
    val steps: List<String>,
    val lastThrottleNote: String = ""
)

object A11ySelfRepair {
    const val TITLE = "🛠 无障碍自修"
    const val VIVO_RESTRICTED_HINT =
        "vivo / OriginOS 受限设置：若「看屏操控 / 文字助手」开关为灰色，请到 设置 → 应用管理 → 万物之影 → 右上角 ⋮ → 允许受限设置，再回来开启无障碍；自启动/后台弹出界面是 vivo 私有权限，系统不开放自动检测，请到应用详情手动确认。"

    fun diagnose(
        a11yReady: Boolean,
        serviceAttached: Boolean = a11yReady,
        secureWindowDetected: Boolean = false,
        lastThrottleNote: String = ""
    ): A11yRepairAdvice {
        if (a11yReady && serviceAttached) {
            return A11yRepairAdvice(
                healthy = true,
                title = TITLE,
                summary = "无障碍服务已连接：AX 快照 + ref 回执校验可用" +
                    if (secureWindowDetected) "（当前为 FLAG_SECURE 敏感页，已自动跳过采集）" else "",
                vivoRestrictedHint = VIVO_RESTRICTED_HINT,
                steps = listOf(
                    "1. 服务已连接，直接试「AX 快照」或「按 ref 点击」",
                    "2. 动作后会回读 AX 状态；失败时自动切视觉 OCR 兜底",
                    "3. 遇到支付/密码/防截屏页会自动停手并交还人工"
                ),
                lastThrottleNote = lastThrottleNote
            )
        }
        return A11yRepairAdvice(
            healthy = false,
            title = TITLE,
            summary = if (serviceAttached) "无障碍服务已附加但尚未就绪，请按步骤重试"
            else "无障碍服务未连接：看屏操控与 ref 点击暂不可用",
            vivoRestrictedHint = VIVO_RESTRICTED_HINT,
            steps = listOf(
                "1. 打开 系统设置 → 无障碍 → 已下载的服务 → 万物之影看屏操控，重新开关一次",
                "2. vivo/OriginOS 开关为灰色时，先到应用详情右上角 ⋮ → 允许受限设置",
                "3. 回到应用点「刷新授权」，状态以系统真实回读为准",
                "4. 若为 FLAG_SECURE/支付密码页，系统会跳过自动操作，请手动接管"
            ),
            lastThrottleNote = lastThrottleNote
        )
    }
}
