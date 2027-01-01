package com.shadow.allthings.core

/**
 * 5.6.0 开源与黑科技技术栈登记表：像大厂一样站在全世界开源与黑科技的肩膀上做产品。
 *
 * 架构对标官方范式，能力对标开源实现与公开方法论；不在闭门造车，也不抄品牌/文案/图标/提示词。
 * 每一项都标注来源性质与在本应用中的真实落地件，可自检、可审计、可继续扩展。
 * 许可与选型依据见 docs/开源组件选型清单.md。
 */
enum class StackCategory(val label: String) {
    OFFICIAL_STANDARD("国内与国际官方分类标准"),
    OPEN_SOURCE_LIB("已在用开源组件"),
    ON_DEVICE_ENGINE("端侧模型与推理内核"),
    OPEN_METHOD("开源 Agent 方法论与黑科技"),
    PROTOCOL("开放协议与互联"),
    BLACK_TECH("应用内黑科技能力")
}

data class StackItem(
    val id: String,
    val name: String,
    val category: StackCategory,
    val origin: String,
    val purpose: String,
    val landing: String,
    /** 已落地采用；false 表示对标借鉴、按最佳实践优化现有实现。 */
    val adopted: Boolean = true
)

object OpenSourceStack {

    val items: List<StackItem> = listOf(
        // ---------------- 国内与国际官方分类标准 ----------------
        StackItem("isco08", "ISCO-08 国际职业标准分类", StackCategory.OFFICIAL_STANDARD, "ILO 官方（10/43/130/436）", "国际职业锚点与层级映射", "authority_anchor / authority_map"),
        StackItem("iscedf2013", "ISCED-F 2013 学科领域", StackCategory.OFFICIAL_STANDARD, "UNESCO 统计所官方（11/29/约80）", "国际学科锚点", "authority_anchor / isced_field"),
        StackItem("esco12", "ESCO v1.2 技能/职业分类", StackCategory.OFFICIAL_STANDARD, "欧盟官方（3,039 职业 / 13,939 技能）", "技能与职业对标", "authority_system / skills"),
        StackItem("onet311", "O*NET 31.1", StackCategory.OFFICIAL_STANDARD, "美国劳工部官方（1,016 职业 / 18,838 任务）", "职业任务与技能锚点", "authority_task / onet_code"),
        StackItem("gbt13745", "GB/T 13745-2009 学科分类与代码", StackCategory.OFFICIAL_STANDARD, "国家标准（62/676/2382）", "国内学科锚点", "gbt_code / authority_anchor"),
        StackItem("dadian2022", "中华人民共和国职业分类大典（2022年版）", StackCategory.OFFICIAL_STANDARD, "国家官方（8/79/449/1639）", "国内职业锚点", "dadian_code / career_cards"),
        StackItem("gradcatalog", "研究生教育学科专业目录", StackCategory.OFFICIAL_STANDARD, "教育部官方（14 门类 / 117 一级学科）", "幼儿园到博士知识体系", "UniversalDisciplineEngine"),

        // ---------------- 已在用开源组件 ----------------
        StackItem("compose", "Jetpack Compose / Material3 / Lifecycle", StackCategory.OPEN_SOURCE_LIB, "Apache-2.0", "界面与状态容器", "MinimalShell / MinimalPageFrame / Theme"),
        StackItem("sqlcipher", "SQLCipher for Android", StackCategory.OPEN_SOURCE_LIB, "BSD-style", "加密可写数据库", "data/ShadowDb.kt"),
        StackItem("rhino", "Mozilla Rhino", StackCategory.OPEN_SOURCE_LIB, "MPL-2.0", "JS 沙箱与规则", "script/ / automation/"),
        StackItem("shizuku", "Shizuku (rikka)", StackCategory.OPEN_SOURCE_LIB, "Apache-2.0", "免 Root 系统级通道", "automation/ShizukuBridge.kt"),
        StackItem("zxing", "ZXing core", StackCategory.OPEN_SOURCE_LIB, "Apache-2.0", "二维码与灵魂迁徙", "link/"),
        StackItem("quickjs", "QuickJS（C 源码内嵌）", StackCategory.OPEN_SOURCE_LIB, "MIT", "轻量脚本内核", "app/src/main/cpp/quickjs/"),
        StackItem("algebrite", "Algebrite", StackCategory.OPEN_SOURCE_LIB, "MIT", "符号计算与公式推演", "cas/"),
        StackItem("fts5", "SQLite FTS5", StackCategory.OPEN_SOURCE_LIB, "公有领域", "毫秒级全文检索", "SystemMirror / knowledge_fts / chatbook_fts"),
        StackItem("mlkit_ocr", "ML Kit 中文文字识别", StackCategory.OPEN_SOURCE_LIB, "Google 免费服务（非开源）", "屏幕 OCR", "vision/"),
        StackItem("clawskills", "ClawSkills / GitHub 开源技能", StackCategory.OPEN_SOURCE_LIB, "各仓库许可", "全网技能库持续补给", "web_skills / skills"),

        // ---------------- 端侧模型与推理内核 ----------------
        StackItem("gemma4", "Google Gemma 4 E2B IT Q4_0 + mmproj Q8_0 原版权重", StackCategory.ON_DEVICE_ENGINE, "Apache-2.0（google/gemma-4-E2B-it，ggml-org 官方量化）", "2026 多模态统一大脑：文本/图像/音频，文本对话与看图说话共用一套权重", "assets/models/shadow-gemma4-e2b.gguf + shadow-gemma4-mmproj.gguf / shadow_brain.lock.json"),
        StackItem("ai_edge_gallery", "Google AI Edge Gallery / LiteRT-LM 端侧多模态范式", StackCategory.ON_DEVICE_ENGINE, "Apache-2.0（google-ai-edge/gallery，对标借鉴）", "8GB 内存手机旗舰 Gemma 4 离线多模态实操验证", "libshadow_vlm.so / Gemma 4 轮次格式 / ModelGovernance", false),
        StackItem("gguf_mmap", "GGUF fd+offset mmap 零拷贝", StackCategory.ON_DEVICE_ENGINE, "GGUF / llama.cpp 生态公开格式", "权重不复制、直接映射", "NativeBrainRuntime / VlmRuntime"),
        StackItem("shadow_llama", "libshadow_vlm 端侧 JNI 桥", StackCategory.ON_DEVICE_ENGINE, "llama.cpp + mtmd（MIT）", "Gemma 4 文本与视觉统一解码，模型对象 mmap 共享", "libshadow_vlm.so / shadow_vlm.c"),
        StackItem("llamacpp", "llama.cpp", StackCategory.ON_DEVICE_ENGINE, "MIT（对标借鉴）", "KV cache 复用 / 线程绑定 / mmap 最佳实践", "shadow_llama / ModelMemoryGovernor", false),
        StackItem("paddleocr", "PaddleOCR / sherpa-onnx / whisper.cpp", StackCategory.ON_DEVICE_ENGINE, "Apache-2.0 / Apache-2.0 / MIT（对标）", "无 GMS 机型离线 OCR 与语音", "vision/ / voice/", false),

        // ---------------- 开源 Agent 方法论与黑科技 ----------------
        StackItem("react", "ReAct 编排 / 工具白名单 / 审计", StackCategory.OPEN_METHOD, "公开方法论", "拆解→分配→执行→复核→汇总", "专家团串行编排 / OmniCapabilityFabric"),
        StackItem("mobile_agent", "Mobile-Agent 看屏→决策→动作→验证", StackCategory.OPEN_METHOD, "Apache-2.0（思路参考）", "任意 App 与游戏的通用闭环", "UniversalExperienceLoop"),
        StackItem("airtest_maa", "Airtest / MAA 类自动化流程", StackCategory.OPEN_METHOD, "仅借鉴流程，不链接 AGPL 代码", "识别→决策→动作→校验", "AccessibilityService + 贝塞尔手势", false),
        StackItem("appfunctions", "Android AppFunctions 能力注册范式", StackCategory.OPEN_METHOD, "Android 官方", "能力注册成可被编排的工具", "CapabilityRegistry / ToolProtocolCatalog"),
        StackItem("andro_llm", "AndroLLM 五层架构与工具注册表", StackCategory.OPEN_METHOD, "开源架构参考", "分层 / 工具路由 / 循环守卫 / 优雅降级", "AppArchitecture / SemanticRouter", false),
        StackItem("fts_memory", "SQLite + FTS 跨会话记忆", StackCategory.OPEN_METHOD, "开源实践（Swees 等）", "现学现记与跨应用记忆", "Chatbook / 海马体"),

        // ---------------- 开放协议与互联 ----------------
        StackItem("ha_mqtt", "Home Assistant / MQTT", StackCategory.PROTOCOL, "开源协议", "设备连接中枢", "device_link / LinkScreen"),
        StackItem("ros2_mavlink", "ROS2 / MAVLink", StackCategory.PROTOCOL, "开源协议", "工业总线与无人机扩展", "env_omni / FourSyncPolicy"),
        StackItem("hid", "蓝牙 HID 物理外设", StackCategory.PROTOCOL, "标准协议", "手机变键鼠直控外部设备", "bluetooth_hid / ime_inject"),
        StackItem("a2a_mcp", "Tailscale / A2A / MCP", StackCategory.PROTOCOL, "开放协议", "局域网秒传与远程直控", "cross_device / link/"),

        // ---------------- 应用内黑科技能力 ----------------
        StackItem("icon_fp", "无字图标几何指纹库", StackCategory.BLACK_TECH, "自研 + 开源特征工程方法", "200 种几何特征识图标", "CapabilityRegistry icon_fingerprint"),
        StackItem("optical_flow", "跨帧光流运动追踪", StackCategory.BLACK_TECH, "开源视觉方法", "帧间运动矢量预判", "CapabilityRegistry optical_flow"),
        StackItem("bezier", "仿真人贝塞尔手势", StackCategory.BLACK_TECH, "开源轨迹生成方法", "三次贝塞尔 + 抖动 + 变速", "CapabilityRegistry bezier_gesture"),
        StackItem("causal", "因果图谱沙盘推演", StackCategory.BLACK_TECH, "开源因果推断方法", "因果 DAG 与反事实推演", "CausalGraph / causal_sandbox"),
        StackItem("ui_memory", "界面结构记忆与零延迟盲操", StackCategory.BLACK_TECH, "开源 GUI Agent 方法", "控件拓扑加密落库", "ui_memory / CapabilityRegistry"),
        StackItem("discipline_lab", "全学科智能实验室", StackCategory.BLACK_TECH, "CAS/QuickJS/Python 开源内核", "14 门类 118 一级学科公式推演", "UniversalDisciplineEngine / discipline_lab")
    )

    fun byCategory(category: StackCategory): List<StackItem> = items.filter { it.category == category }

    /** 技术栈自检：分类齐全、条目无重复、来源与落地件不缺、既有采用也有对标。 */
    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (StackCategory.entries.size != 6) issues += "技术栈分类应为 6 类"
        StackCategory.entries.forEach { c ->
            if (byCategory(c).isEmpty()) issues += "${c.label} 缺少条目"
        }
        val ids = items.map { it.id }
        if (ids.distinct().size != ids.size) issues += "技术栈条目 id 重复"
        if (items.size < 36) issues += "技术栈条目不足 36 项，对标不完整"
        items.forEach { i ->
            if (i.origin.isBlank()) issues += "${i.id} 缺少来源性质"
            if (i.landing.isBlank()) issues += "${i.id} 缺少落地件"
            if (i.purpose.isBlank()) issues += "${i.id} 缺少用途"
        }
        if (items.none { !it.adopted }) issues += "缺少对标借鉴项（只有自研落地）"
        if (items.none { it.adopted }) issues += "缺少已落地项"
        return issues
    }

    fun summary(): String = buildString {
        appendLine("开源与黑科技技术栈：${items.size} 项 / ${StackCategory.entries.size} 类")
        StackCategory.entries.forEach { c -> appendLine("  ${c.label}：${byCategory(c).size} 项") }
        appendLine("已落地 ${items.count { it.adopted }} 项，对标借鉴 ${items.count { !it.adopted }} 项")
    }
}
