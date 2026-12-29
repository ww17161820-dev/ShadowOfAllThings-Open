package com.shadow.allthings.core

/**
 * 能力真实性五态：界面上的每一个能力入口都必须挂一个，禁止用“已完成”含糊带过。
 *
 * · [CLOSED_LOOP] 闭环：真实引擎可跑通，输入→执行→结果回执全链路已接线；
 * · [NEEDS_PERMISSION] 需授权：引擎已就绪，但缺系统权限（无障碍 / 通知监听 / 悬浮窗 / Shizuku）；
 * · [TRANSPILED] 转译实跑：技能卡原文不是 Android 原生代码，经白名单转译后等效执行；
 * · [MATERIAL] 资料：只作为可检索、可讲解的知识素材，不承诺执行；
 * · [HARDWARE] 硬件依赖：需要麦克风 / 传感器 / 蓝牙 / 摄像头等本机硬件实测。
 */
enum class TruthState(val label: String, val short: String) {
    CLOSED_LOOP("闭环", "闭环"),
    NEEDS_PERMISSION("需授权", "需授权"),
    TRANSPILED("转译实跑", "转译"),
    MATERIAL("资料", "资料"),
    HARDWARE("硬件依赖", "硬件")
}

/** 单张能力卡的真实性登记条目。 */
data class CapabilityTruth(
    val id: String,
    val title: String,
    val state: TruthState,
    /** 判定依据：为什么是这个态，界面直接展示，不允许空。 */
    val reason: String,
    /** 需要哪个权限（仅 [TruthState.NEEDS_PERMISSION] 使用）。 */
    val permission: String = "",
    /** 真实引擎入口（类名/方法名），便于按图索骥复核。 */
    val engine: String = ""
) {
    val badge: String get() = "[${state.short}]"

    fun render(): String = buildString {
        append(badge).append(' ').append(title).append("：").append(reason)
        if (permission.isNotBlank()) append("（需授权：").append(permission).append("）")
    }
}

/**
 * 全局能力真实性清单：35 张能力卡逐卡登记，四同步铁律要求“界面徽章直读本清单”，
 * 不允许页面自己写死“已完成”。新增能力卡而未登记时 [audit] 会直接报缺失，
 * 由 `Ultimate5120Test` 卡住，防止漏登记。
 */
object CapabilityTruthRegistry {

    private fun t(
        id: String,
        state: TruthState,
        reason: String,
        permission: String = "",
        engine: String = ""
    ): CapabilityTruth {
        val card = CapabilityRegistry.find(id)
        return CapabilityTruth(
            id = id,
            title = card?.title ?: id,
            state = state,
            reason = reason,
            permission = permission,
            engine = engine
        )
    }

    /** 与 [CapabilityRegistry.all] 一一对应（35 张），顺序一致便于逐卡核对。 */
    val all: List<CapabilityTruth> = listOf(
        // ---------------- 13 核心器官 ----------------
        t("a11y_screen", TruthState.NEEDS_PERMISSION, "读取节点并真实点击/滑动/输入，未开无障碍时明确报错不假装成功", "无障碍服务", "AccessibilityBridge"),
        t("vision_ocr", TruthState.CLOSED_LOOP, "截屏 + 模板匹配已打通；PaddleOCR-ncnn 权重需外置下载，未下载时回落模板匹配", "", "VisionHub / TemplateMatcher"),
        t("voice_dialog", TruthState.HARDWARE, "端侧中文声学频谱识别与内置波形合成可用，真机麦克风/扬声器时延需本机实测", "麦克风 + 扬声器", "VoiceIo / NativeChineseAsrEngine"),
        t("ro_mirror", TruthState.CLOSED_LOOP, "1.22GB 只读镜像 0 拷贝直挂，检索在镜像内完成", "", "SystemMirror"),
        t("skill_exec", TruthState.TRANSPILED, "9,581 张技能卡按多引擎（本地 Linux 沙箱 / Python / QuickJS / 只读 HTTPS）转译实跑，跑不了的标「资料」只做检索讲解", "", "MobileCommandTranspiler+SkillRunEngine"),
        t("assistant_hub", TruthState.CLOSED_LOOP, "助手中枢调度与思维链输出已接线", "", "OmniAssistantHub"),
        t("builtin_browser", TruthState.CLOSED_LOOP, "内置浏览器读取与摘要链路已接线", "", "BrowserAiSession"),
        t("web_skills", TruthState.CLOSED_LOOP, "技能库联网索引与导入已接线，网络不可用时如实报错", "", "SkillWebFetcher"),
        t("career_sop", TruthState.MATERIAL, "14,640 张职业卡作为 SOP/执业边界资料检索，不冒充已逐卡实跑", "", "CareerCardRepository"),
        t("workflow_auto", TruthState.CLOSED_LOOP, "工作流挂机任务与批量执行已接线", "", "WorkflowEngine"),
        t("device_link", TruthState.CLOSED_LOOP, "Home Assistant / MQTT 客户端已接线，Discovery 自动发现需局域网内实测", "", "MqttBridge / HomeAssistantClient"),
        t("script_sandbox", TruthState.CLOSED_LOOP, "QuickJS + Chaquopy Python 沙箱执行并回传 stdout", "", "ScriptSandbox"),
        t("local_llm", TruthState.CLOSED_LOOP, "符号推理(HTN/CAS)与四阶本地核验可用；原生 GGUF 内核未编入时回落规则大脑并明示", "", "SymbolicPlanner / CasEngine"),

        // ---------------- 13 黑科技 ----------------
        t("icon_fingerprint", TruthState.CLOSED_LOOP, "几何指纹匹配纯本地算法，无需权重", "", "TemplateMatcher"),
        t("optical_flow", TruthState.CLOSED_LOOP, "帧间运动矢量纯本地计算", "", "VisionHub"),
        t("roi_tracker", TruthState.CLOSED_LOOP, "ROI 局部盯梢纯本地实现", "", "VisionHub"),
        t("bezier_gesture", TruthState.NEEDS_PERMISSION, "贝塞尔拟人轨迹已实现，注入需无障碍或 Shizuku", "无障碍 / Shizuku", "MultiTouchGestureController"),
        t("ime_inject", TruthState.NEEDS_PERMISSION, "输入法直灌需无障碍输入连接", "无障碍服务", "AccessibilityBridge"),
        t("bluetooth_hid", TruthState.HARDWARE, "蓝牙 HID 需本机蓝牙硬件与配对实测", "蓝牙", "BluetoothHidController"),
        t("causal_sandbox", TruthState.CLOSED_LOOP, "因果 DAG 与反事实推演纯本地确定性算法", "", "CausalGraph"),
        t("cross_app_memory", TruthState.CLOSED_LOOP, "跨应用记忆图落加密库，可写可查", "", "CrossAppMemoryGraph"),
        t("notification_brain", TruthState.NEEDS_PERMISSION, "通知监听器已在 Manifest 注册，需用户授予通知使用权", "通知使用权", "ImNotifyListener"),
        t("desktop_adapter", TruthState.MATERIAL, "桌面端适配规则作为资料检索，跨端注入未在本机闭环", "", "RuntimeAdapterRegistry"),
        t("skill_tournament", TruthState.CLOSED_LOOP, "按成功率/耗时排序淘汰纯本地统计", "", "SkillTournament"),
        t("cross_device", TruthState.CLOSED_LOOP, "局域网秒传与 A2A/MCP 已接线，远端访问需对端在线", "", "LanQuickShareHub"),
        t("sensor_whisper", TruthState.HARDWARE, "传感器编码/解码算法已实现，真实采样需本机传感器", "传感器", "SensorWhisper"),
        t("video_timeline", TruthState.CLOSED_LOOP, "MediaExtractor 抽帧 + OCR 时间轴纯本地", "", "VisionHub"),
        t("multi_hop_reason", TruthState.CLOSED_LOOP, "五步多跳推理纯本地确定性链路", "", "MultiHopReasoner"),
        t("hand_eye_loop", TruthState.NEEDS_PERMISSION, "点击后校验与自纠错已接线，注入需无障碍或 Shizuku", "无障碍 / Shizuku", "VerifiedActionLoop"),
        t("voice_persona", TruthState.HARDWARE, "口语理解与韵律规划已实现，声带播报需本机扬声器实测", "扬声器", "NaturalVoiceModule"),
        t("ui_memory", TruthState.CLOSED_LOOP, "界面结构落加密库并毫秒级定位", "", "UiStructureMemory"),
        t("env_omni", TruthState.HARDWARE, "环境采样需本机传感器；MAVLink/ROS2 需外部设备", "传感器 + 外部设备", "WorldLivingOs"),
        t("discipline_lab", TruthState.CLOSED_LOOP, "118 学科 + CAS/QuickJS/Python 推演逐项自检", "", "UniversalDisciplineEngine"),
        t("core_runtime_engine", TruthState.CLOSED_LOOP, "统一内核 11 项探针真实执行", "", "ExecutionRuntime"),
        t("spatial_3d", TruthState.CLOSED_LOOP, "OpenGL ES 3.0 程序化网格，零图片资源", "", "ApexMechaCore")
    )

    fun of(id: String): CapabilityTruth? = all.firstOrNull { it.id == id }

    fun badgeOf(id: String): String = of(id)?.badge ?: "[未登记]"

    fun countOf(state: TruthState): Int = all.count { it.state == state }

    /** 与注册表比对：返回未登记 / 多登记的 id，空表示完全一致。 */
    fun audit(): List<String> {
        val registered = all.map { it.id }.toSet()
        val declared = CapabilityRegistry.all.map { it.id }.toSet()
        val missing = declared - registered
        val extra = registered - declared
        return (missing.map { "未登记:$it" } + extra.map { "多登记:$it" }).sorted()
    }

    fun summary(): String = buildString {
        append("能力真实性：共 ").append(all.size).append(" 张｜")
        append("闭环 ").append(countOf(TruthState.CLOSED_LOOP)).append("｜")
        append("需授权 ").append(countOf(TruthState.NEEDS_PERMISSION)).append("｜")
        append("转译实跑 ").append(countOf(TruthState.TRANSPILED)).append("｜")
        append("资料 ").append(countOf(TruthState.MATERIAL)).append("｜")
        append("硬件依赖 ").append(countOf(TruthState.HARDWARE))
    }

    /** 界面用：按五态分组渲染，未登记的卡显示 [未登记] 而不是假装闭环。 */
    fun renderAll(): List<String> = CapabilityRegistry.all.map { card ->
        of(card.id)?.render() ?: "[未登记] ${card.title}：尚未登记真实性，按资料处理"
    }
}
