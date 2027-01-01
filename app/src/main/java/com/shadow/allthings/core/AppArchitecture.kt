package com.shadow.allthings.core

/**
 * 5.6.0 架构契约：借鉴全世界通用开源 AI 助手 App 的主流分层范式，
 * 能力像大厂一样站在全世界开源组件、官方分类标准与黑科技的肩膀上组装，而不是闭门造车。
 *
 * 对标来源（架构原则，非功能照搬）：
 *  - Android 官方《应用架构指南》：界面层 / 网域层 / 数据层、单一可信来源（SSOT）、
 *    单向数据流（UDF）、协程与 Flow、依赖注入、生命周期感知状态收集、单 Activity。
 *  - Android 官方 AppFunctions：把能力注册为可被编排的"工具"，suspend 函数切到 IO 执行。
 *  - 开源 AndroLLM：Presentation / Agent(Planner·Tool Registry·Execution Loop) / Domain /
 *    Data / Engine 五层、模块独立、工具路由与循环守卫、优雅降级。
 *  - 开源 Swees：SQLite + FTS 跨会话记忆、UI 与 Native 通过桥接层解耦。
 *
 * 五位一体与五页依然是产品的功能边界：Gemma 语言中枢、OCR/视觉中枢、只读知识底座+专家团、
 * 无障碍类人手势、SQLite/FTS5 海马体；影子意识 / 浏览器 / 适配器 / 知识库 / 武器库。
 * 但零件全部来自 OpenSourceStack 登记的开源组件、官方标准与公开方法论，架构只负责"怎么组织得丝滑"，
 * 既不替换"有什么功能"，也不假装功能全是自研。
 */
enum class ArchitectureLayer(val label: String, val duty: String, val carriers: List<String>) {
    PLATFORM(
        "应用与运行底座",
        "进程入口、生命周期、崩溃防护、内存与后台调度，为上层提供稳定底座",
        listOf("ShadowApp", "RuntimeCore", "BackgroundJobs", "CrashShield", "ModelMemoryGovernor", "LoadingGate")
    ),
    PRESENTATION(
        "界面层",
        "状态向下流动、事件向上流动；Compose 极简平面呈现，不直接碰数据源",
        listOf("MainActivity", "RootScreen", "ShadowViewModel", "MinimalPageFrame", "MinimalShell", "Theme", "NerveBus")
    ),
    AGENT(
        "编排与能力注册层",
        "能力注册表、编排器、工具路由与看屏决策闭环，能力按 id 注册而非硬编码",
        listOf("CapabilityRegistry", "CapabilityGuard", "CapabilityProbe", "SemanticRouter", "OmniCapabilityFabric", "ToolProtocolCatalog", "UniversalExperienceLoop")
    ),
    DOMAIN(
        "网域层",
        "可复用的业务逻辑与用例：推理、多跳、四阶核验、专家团、数字人装配",
        listOf("ReasoningChain", "MultiHopReasoner", "FourStageQuest", "CausalGraph", "expert", "DigitalHumanAssembler", "FullAnatomyCheck")
    ),
    DATA(
        "数据层",
        "只读镜像、FTS5 海马体、权威锚点、本地设置与凭证，统一以仓库方式向上暴露",
        listOf("SystemMirror", "AuthorityAnchorIndex", "Chatbook", "SettingsStore", "KeystoreVault", "DataSanitizer", "clean_mirror_inplace")
    ),
    ENGINE(
        "端侧引擎层",
        "Gemma 3 1B 本地推理、fd+offset mmap 零拷贝、OCR/视觉/语音/原生内核，重活全部下沉",
        listOf("ModelBrain", "ModelGovernance", "shadow_llama_bridge", "gguf_file", "qwen_decode", "VisionEngine", "VoiceIo", "sl_model_open_fd")
    )
}

/** 让应用"丝滑"的架构原则，逐条对应到本应用的具体落地件。 */
data class ArchitecturePrinciple(val id: String, val title: String, val landing: String)

/** 极简平面呈现约束：只约束呈现层，不删任何能力。 */
object MinimalDesignRules {
    const val STYLE = "minimal-flat-dark"
    val rules = listOf(
        "纯色背景 + 发丝分隔线，无渐变、无粒子、无光斑、无扫描线",
        "无 3D 视口、无透视投影、无全息、无机甲/座舱/装甲/流光呈现",
        "平面文字与清单承载语义，页面名称沿用五页 Page.label 不变",
        "状态驱动渲染，无假按钮、无占位交互，所有可见控件走真实回调",
        "暗色极简令牌统一由 Theme.kt 提供，组件不得自造主题色"
    )
    /** 呈现层禁止出现的历史视觉语汇（兼容层文件不参与渲染，故只检查渲染路径）。 */
    val forbiddenPresentationTerms = listOf("机甲", "战甲", "座舱", "装甲", "霓虹", "全息", "光阵", "流光", "3D 视口", "透视投影")
}

/** 永不妥协的铁律，与发布门禁一致。 */
object ArchitectureIronRules {
    val rules = listOf(
        "纯单机：零训练、零微调、零云端大模型 API",
        "Google Gemma 4 E2B IT 多模态权重本机装配，fd+offset mmap 零拷贝",
        "只读系统镜像 + SQLite/FTS5 海马体，四大核心资产一条不少",
        "任意 App / 游戏看屏理解 → 端侧大脑实时决策 → 现学现记，严禁硬编码游戏名、包名白名单与固定坐标",
        "官方分类锚点（国内 + 联合国/国际）与去重映射物理落库"
    )
}

object AppArchitecture {

    val principles: List<ArchitecturePrinciple> = listOf(
        ArchitecturePrinciple("layered", "分层解耦", "ArchitectureLayer 六层，上层只依赖下层契约"),
        ArchitecturePrinciple("ssot", "单一可信来源", "ShadowViewModel / GlobalUiStateHub 统一状态出口"),
        ArchitecturePrinciple("udf", "单向数据流", "状态向下、事件向上，Compose 只消费状态"),
        ArchitecturePrinciple("async", "协程与后台编排", "BackgroundJobs / HeavyWork / Dispatchers.IO 承接重活"),
        ArchitecturePrinciple("registry", "能力注册表", "CapabilityRegistry 按 id 注册，编排层按表路由"),
        ArchitecturePrinciple("degrade", "优雅降级", "CrashShield / LoadingGate / ModelGovernance 失败回退本地规则大脑"),
        ArchitecturePrinciple("lifetime", "生命周期与内存治理", "ModelMemoryGovernor / rememberAppVisible / 息屏降级策略"),
        ArchitecturePrinciple("fts", "本地检索与缓存", "SystemMirror + FTS5 + bigram，毫秒召回不触网"),
        ArchitecturePrinciple("native", "重活下沉原生", "gguf mmap / shadow_llama_bridge / 视觉与音频原生通道"),
        ArchitecturePrinciple("modular", "模块单向依赖", "包按层划分，功能互不反向依赖，页面互不耦合"),
        ArchitecturePrinciple("startup", "启动与发布门禁", "LoadingGate / ReleaseChecker / omniEternalGate 全量自检"),
        ArchitecturePrinciple("offline", "本地优先与隐私", "数据不出端，联网仅用于网页检索与开源资料下载"),
        ArchitecturePrinciple("opensource", "站在开源与黑科技肩膀上", "OpenSourceStack 登记官方标准 / 开源组件 / 公开方法论，能力按表组装与对标")
    )

    /** 五页名称恒定，唯一真源为 PageOpenSourceParity.labels（与 UI 的 Page.label 一致），架构调整不得改名。 */
    val pages: List<String> = PageOpenSourceParity.labels

    /** 五位一体能力恒定，架构调整不得削减。 */
    val pillars = listOf(
        "Gemma 语言中枢", "OCR/视觉中枢", "只读知识底座+专家团", "无障碍类人手势", "SQLite/FTS5 海马体"
    )

    /**
     * 历史兼容层：旧视觉语汇只作为符号别名保留（历史单测与既有引用依赖其存在），
     * 渲染路径已全部切到 MinimalShell / MinimalPageFrame 的通用极简命名。
     */
    val legacyCompat = mapOf(
        "HoloAmbientHost" to "MinimalAppHost",
        "HudCockpit" to "MinimalPageShell",
        "HudGlassCard" to "MinimalFlatCard",
        "Spatial3DCard" to "MinimalStructureCard",
        "HoloMotionPolicyResolver" to "MinimalMotionPolicyResolver"
    )

    /** 架构自检：返回问题列表，空列表表示契约完整。发布门禁与单测共用。 */
    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        val layers = ArchitectureLayer.entries
        if (layers.size != 6) issues += "层数应为 6，实际 ${layers.size}"
        layers.forEach { l ->
            if (l.carriers.isEmpty()) issues += "${l.label} 缺少实现载体"
            if (l.duty.isBlank()) issues += "${l.label} 缺少职责定义"
        }
        if (principles.size < 13) issues += "架构原则不足 13 条"
        issues += OpenSourceStack.verify()
        if (principles.map { it.id }.distinct().size != principles.size) issues += "架构原则 id 重复"
        if (pages.size != 5 || pages.distinct().size != 5) issues += "五页名称不完整或重复"
        issues += PageOpenSourceParity.verify()
        if (pillars.size != 5) issues += "五位一体能力不完整"
        // 与真实能力注册表打通：注册表每一张卡都是架构里可编排的能力
        val registered = CapabilityRegistry.all.map { it.id }
        if (registered.isEmpty()) issues += "能力注册表为空"
        if (registered.distinct().size != registered.size) issues += "能力注册表存在重复 id"
        if (registered.size < 35) issues += "能力注册表条目少于 35，功能被削减"
        if (MinimalDesignRules.rules.size < 5) issues += "极简呈现约束不完整"
        if (ArchitectureIronRules.rules.size < 5) issues += "铁律不完整"
        if (legacyCompat.size < 5) issues += "兼容层映射不完整"
        return issues
    }

    fun summary(): String = buildString {
        appendLine("架构：${ArchitectureLayer.entries.joinToString(" → ") { it.label }}")
        appendLine("原则：${principles.size} 条；能力卡：${CapabilityRegistry.all.size} 张；五页：${pages.joinToString(" / ")}")
        appendLine("风格：${MinimalDesignRules.STYLE}；铁律：${ArchitectureIronRules.rules.size} 条")
        appendLine("自检：${verify().ifEmpty { listOf("通过") }.joinToString("; ")}")
    }
}
