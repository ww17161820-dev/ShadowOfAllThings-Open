package com.shadow.allthings.core

/** 能力卡分类：13 项核心器官 + 20 项黑科技（含四位一体、全维环境与全学科智能实验室）。 */
enum class CapabilityGroup(val label: String) {
    CORE("核心器官"),
    BLACK_TECH("黑科技")
}

data class CapabilityCard(
    val id: String,
    val index: Int,
    val title: String,
    val subtitle: String,
    val group: CapabilityGroup,
    val defaultOn: Boolean = true,
    val testHint: String
)

/**
 * 影子意识主页 33 张独立可视化立体能力卡注册表（13 核心器官 + 20 黑科技：含动眼·动脑·动手·动口四位一体、全维环境与全学科智能实验室）。
 * 所有开关互不隐藏：主页逐卡展示绿/灰状态灯、一键开关与【立即测试】。
 */
object CapabilityRegistry {

    val all: List<CapabilityCard> = listOf(
        // ---------------- 原 13 项核心器官 ----------------
        CapabilityCard("a11y_screen", 1, "无障碍看屏", "读取界面节点，直接点击/滑动/输入", CapabilityGroup.CORE, true, "检测无障碍服务与当前窗口节点数"),
        CapabilityCard("vision_ocr", 2, "识屏 OCR", "本地文字识别，自绘与游戏界面也能读", CapabilityGroup.CORE, true, "截屏并识别屏幕文字行数"),
        CapabilityCard("voice_dialog", 3, "语音对话", "端侧中文声学频谱识别 + 自动 TTS / 内置拼音波形合成播报", CapabilityGroup.CORE, true, "检查端侧声学字典与媒体播报通道"),
        CapabilityCard("ro_mirror", 4, "只读系统镜像库", "58.8 万知识 + 42 万对话百科 0 秒直挂", CapabilityGroup.CORE, true, "查询系统镜像条数与毫秒检索"),
        CapabilityCard("skill_exec", 5, "技能卡执行", "9,581 张技能卡按动作链落地执行", CapabilityGroup.CORE, true, "抽取一张技能卡试跑动作链"),
        CapabilityCard("assistant_hub", 6, "助手中枢", "多通道纯本地调度，思维链实时可见", CapabilityGroup.CORE, true, "检查助手中枢调度器状态"),
        CapabilityCard("builtin_browser", 7, "内置浏览器", "网页读取、AI 摘要与追问", CapabilityGroup.CORE, true, "打开内置浏览器并检查页面通道"),
        CapabilityCard("web_skills", 8, "全网技能库", "ClawSkills / GitHub 技能持续补给", CapabilityGroup.CORE, true, "检查技能库联网索引入口"),
        CapabilityCard("career_sop", 9, "职业卡 SOP", "14,640 张全行业职业卡 5 步 SOP", CapabilityGroup.CORE, true, "检查职业卡条数与五步 SOP"),
        CapabilityCard("workflow_auto", 10, "工作流自动化", "挂机任务、定时复盘与批量执行", CapabilityGroup.CORE, true, "检查自动化任务队列"),
        CapabilityCard("device_link", 11, "设备连接中枢", "Home Assistant / MQTT / ROS2 直连", CapabilityGroup.CORE, true, "检查设备连接适配器"),
        CapabilityCard("script_sandbox", 12, "脚本沙箱", "QuickJS + Python 安全执行脚本", CapabilityGroup.CORE, true, "在沙箱内执行一段最小脚本"),
        CapabilityCard("local_llm", 13, "纯本地符号推理中枢", "HTN 规划 + CAS 符号计算 + 知识本体；未知时仅走本地检索与浏览器资料核验", CapabilityGroup.CORE, true, "运行符号推理、CAS 与四阶本地核验自检"),

        // ---------------- 新增 13 项黑科技 ----------------
        CapabilityCard("icon_fingerprint", 14, "无字图标几何指纹库", "200 种几何特征指纹，无字图标也能认", CapabilityGroup.BLACK_TECH, true, "匹配 200 种图标几何指纹"),
        CapabilityCard("optical_flow", 15, "跨帧光流运动追踪", "帧间运动矢量预判，跟手不跟丢", CapabilityGroup.BLACK_TECH, true, "对两帧画面计算运动矢量"),
        CapabilityCard("roi_tracker", 16, "ROI 局部视觉盯梢", "只盯局部区域，低功耗持续追踪", CapabilityGroup.BLACK_TECH, true, "创建 ROI 并返回盯梢摘要"),
        CapabilityCard("bezier_gesture", 17, "仿真人贝塞尔手势", "三次贝塞尔曲线 + 抖动 + 变速轨迹", CapabilityGroup.BLACK_TECH, true, "生成一条仿真人滑动轨迹"),
        CapabilityCard("ime_inject", 18, "输入法底层直灌", "绕过控件直接向输入连接注入文本", CapabilityGroup.BLACK_TECH, true, "检查输入法直灌通道"),
        CapabilityCard("bluetooth_hid", 19, "蓝牙 HID 物理外设", "把手机变成蓝牙键鼠直控外部设备", CapabilityGroup.BLACK_TECH, true, "检查蓝牙 HID 注册能力"),
        CapabilityCard("causal_sandbox", 20, "因果图谱沙盘推演", "建因果 DAG，反事实推演结果", CapabilityGroup.BLACK_TECH, true, "构建最小因果图并推演"),
        CapabilityCard("cross_app_memory", 21, "跨应用记忆图谱", "跨 App 实体/事件/关系记忆", CapabilityGroup.BLACK_TECH, true, "写入并检索跨应用记忆节点"),
        CapabilityCard("notification_brain", 22, "通知栏大脑托管", "通知自动分类、摘要与待办托管", CapabilityGroup.BLACK_TECH, true, "解析一条通知并给出托管动作"),
        CapabilityCard("desktop_adapter", 23, "桌面端技能卡跨端适配", "手机技能卡自动适配桌面端执行", CapabilityGroup.BLACK_TECH, true, "把一张技能卡适配为桌面动作"),
        CapabilityCard("skill_tournament", 24, "战绩优胜劣汰", "按成功率/耗时自动淘汰弱技能", CapabilityGroup.BLACK_TECH, true, "跑一轮技能战绩排序"),
        CapabilityCard("cross_device", 25, "全能跨设备互联", "局域网秒传 + Tailscale/A2A/MCP 远程直控", CapabilityGroup.BLACK_TECH, true, "检查局域网/远程互联通道"),
        CapabilityCard("sensor_whisper", 26, "传感器暗语", "用传感器序列编码/解码隐蔽指令", CapabilityGroup.BLACK_TECH, true, "编码并解码一条传感器暗语"),

        // ---------------- 1.16.4 最后 6 张封版卡 ----------------
        CapabilityCard("video_timeline", 27, "动眼 · 纯本地长视频时间轴理解", "MediaExtractor 抽帧 + OCR 视觉时间轴；端侧中文声学引擎离线转写", CapabilityGroup.BLACK_TECH, true, "构建带场景突变/OCR 的时间轴并按时点检索"),
        CapabilityCard("multi_hop_reason", 28, "动脑 · 纯本地五步多跳逻辑推理", "拆解前提→因果推演→跨库印证→反事实排错→严密结论", CapabilityGroup.BLACK_TECH, true, "跑通五步推理并输出置信度与结论"),
        CapabilityCard("hand_eye_loop", 29, "动手 · 手眼协调闭环微操与自纠错", "50ms 级点击/滑动后校验画面，偏移自动微调补点与节拍连发", CapabilityGroup.BLACK_TECH, true, "闭环点击偏移目标并验证自纠错成功"),
        CapabilityCard("voice_persona", 30, "动口 · 真人口语理解与多情绪自然声带", "去口头禅补全省略意图 + 告警/游戏/讲解/闲聊/社交多情绪 TTS", CapabilityGroup.BLACK_TECH, true, "解析随口大白话并生成多情绪声带计划"),
        CapabilityCard("ui_memory", 31, "界面结构记忆与零延迟盲操", "控件拓扑落加密库，熟悉界面 0.02 秒定位、秒关弹窗", CapabilityGroup.BLACK_TECH, true, "沉淀界面结构并毫秒级定位目标控件"),
        CapabilityCard("env_omni", 32, "全维环境感知与无人机/工业总线扩展", "环境传感+MQTT/HA 气体告警（鼻子）、MAVLink/ROS2（翅膀）、电池算力调度（血液）", CapabilityGroup.BLACK_TECH, true, "采样环境风险、编解码 MAVLink 帧并计算血液调度策略"),

        // ---------------- 1.16.5 第 33 张旗舰卡 ----------------
        CapabilityCard("discipline_lab", 33, "全学科智能实验室（24 学科引擎 → UniversalDisciplineEngine 14 门类 118 一级学科）", "统一全学科蒸馏知识库 + CAS/QuickJS/Python 公式推演 + 14,640 职业卡 SOP/执业边界联动；外置扩展知识库热挂载；向下兼容原 24 学科引擎", CapabilityGroup.BLACK_TECH, true, "14 门类 118 一级学科逐项校验 + CAS/JS/Python 公式推演 + 职业卡/边界联动 + 原 24 引擎回归"),

        // ---------------- 1.16.7 第 34 张 · 工业级神经总控底座 ----------------
        CapabilityCard("core_runtime_engine", 34, "工业级神经总控底座", "统一对话内核 / 审批事务回滚 / 事件总线 / 统一调度 / 任务回执 / 审计 Flow", CapabilityGroup.BLACK_TECH, true, "真实执行 11 项运行底座探针：取消/超时/事件/调度/审批/回滚/隔离/参数/审计"),

        // ---------------- 2.1.0 第 35 张 · 全中枢实时 3D 空间建模与动态星际战甲引擎 ----------------
        CapabilityCard("spatial_3d", 35, "全中枢实时 3D 空间建模与动态黑曜星际战甲全息引擎", "OpenGL ES 3.0 程序化 3D 网格：战甲全息核心 + 六枚浮游刃 + 五中枢立体化视图（零图片资源）", CapabilityGroup.BLACK_TECH, true, "真实构建战甲/浮游刃/环幕网格，校验透视投影中心、节点命中与帧率自适应步数")
    )

    val coreCount: Int get() = all.count { it.group == CapabilityGroup.CORE }
    val blackTechCount: Int get() = all.count { it.group == CapabilityGroup.BLACK_TECH }

    fun find(id: String): CapabilityCard? = all.firstOrNull { it.id == id }

    fun enabledCount(isOn: (CapabilityCard) -> Boolean): Int = all.count(isOn)

    /** 全部能力开启/关闭的批量映射，便于设置页一键切换。 */
    fun defaultStates(): Map<String, Boolean> = all.associate { it.id to it.defaultOn }
}
