package com.shadow.allthings.life

/** 权限一条龙清单项：required=true 计入核心 8 项，optional 仅推荐。 */
data class PermissionStepInfo(
    val id: String,
    val title: String,
    val detail: String,
    val required: Boolean,
    val secondaryLabel: String = ""
)

/**
 * 一键启动总闸的纯规则编排：只负责排序、进度与下一步，不假装能绕过系统授权弹窗。
 * 状态必须由调用方通过真实系统 API 回读后传入；vivo 私有“自启动/后台弹出界面”不可自动检测，
 * 这里只把可检测的“忽略电池优化”计入进度，并在文案中如实提示需到应用详情页确认。
 */
object PermissionGuide {
    val steps: List<PermissionStepInfo> = listOf(
        PermissionStepInfo(
            "a11y_screen", "看屏操控无障碍服务",
            "读屏、点击、手势与跨 App 动作链；vivo 若开关灰色，先到应用详情「允许受限设置」再回来开。",
            required = true
        ),
        PermissionStepInfo(
            "a11y_text", "文字助手无障碍服务",
            "底部文字助手按文字点击、返回、回桌面；与看屏操控是两个独立服务。",
            required = true
        ),
        PermissionStepInfo(
            "overlay", "悬浮窗 / 显示在其他应用上层",
            "全屏悬浮球、悬浮指挥球、幽灵画中画需要此权限。",
            required = true
        ),
        PermissionStepInfo(
            "oem_bg", "后台高耗电 / 忽略电池优化",
            "进度绿勾只代表系统「忽略电池优化」已允许；vivo 的“自启动 / 后台弹出界面”不开放自动检测，请点右侧「应用详情」手动确认。",
            required = true,
            secondaryLabel = "应用详情"
        ),
        PermissionStepInfo(
            "mic", "麦克风语音权限",
            "语音输入、免提连续对话、VAD 断句与回声抑制。",
            required = true
        ),
        PermissionStepInfo(
            "camera", "相机视觉权限",
            "摄像头视觉追踪、人脸检测与画面识别。",
            required = true
        ),
        PermissionStepInfo(
            "notif_listener", "通知使用权",
            "读取通知、消息辅助与提醒；需在系统通知使用权页单独允许。",
            required = true
        ),
        PermissionStepInfo(
            "calendar_alarm", "日历与闹钟提醒权限",
            "写入系统日历、精确闹钟与定时提醒。",
            required = true
        ),
        PermissionStepInfo(
            "home", "默认主屏幕桌面挂载（可选）",
            "设为默认桌面后按 Home 键回到博士终端；可随时退出恢复原桌面。",
            required = false
        )
    )

    val coreSteps: List<PermissionStepInfo> = steps.filter { it.required }

    fun nextMissing(states: Map<String, Boolean>): PermissionStepInfo? =
        steps.firstOrNull { states[it.id] != true }

    fun grantedCount(states: Map<String, Boolean>): Int =
        steps.count { states[it.id] == true }

    fun coreGrantedCount(states: Map<String, Boolean>): Int =
        coreSteps.count { states[it.id] == true }

    fun coreReady(states: Map<String, Boolean>): Boolean =
        coreSteps.all { states[it.id] == true }

    fun progress(states: Map<String, Boolean>): String {
        val done = coreGrantedCount(states)
        return if (done == coreSteps.size) "核心权限已就绪 ${done}/${coreSteps.size}"
        else "核心权限 ${done}/${coreSteps.size}"
    }

    fun optionalCounts(states: Map<String, Boolean>): String =
        "可选 ${if (states["home"] == true) 1 else 0}/1（默认桌面）"

    fun statusLabel(states: Map<String, Boolean>, step: PermissionStepInfo): String = when {
        states[step.id] == true -> "已开启"
        step.required -> "未开启"
        else -> "未开启（可选）"
    }
}
