package com.shadow.allthings.core

/**
 * 五页逐页对标全世界成熟开源：每一页都有真实存在的开源对应物、明确的职责与必备能力锚点。
 *
 * 命名规则与 MobileClaw `BottomNavItem` + `stringResource` 一致：一页 = 一个功能名词，名称唯一真源在 `Page.label`，
 * 架构清单与页框标题都从这里派生，不允许再出现「影子意识 / 我的世界」两套叫法。
 * 呈现层一律近黑平面：纯色背景 + 发丝线，无 3D、无全息、无机甲、无渐变、无装饰动画。
 */
data class PageParity(
    val page: String,
    val duty: String,
    val ossProjects: List<String>,
    val anchors: List<String>,
    val carriers: List<String>
)

object PageOpenSourceParity {

    val pages: List<PageParity> = listOf(
        PageParity(
            page = "我的世界",
            duty = "意识主页：本地对话与记忆，端侧 Gemma 3 1B 实时推理，语音打断与自主探索的入口",
            ossProjects = listOf(
                "MobileClaw ui/chat/ChatScreen.kt + ChatViewModel.kt + tools/SessionHistoryTool.kt",
                "PalmClaw ui/ChatScreen.kt + runtime/SessionTurnCoordinator.kt",
                "OpenClaw Gateway / Agents / Skills / Cron / Hooks / Memory",
                "dsh-Go 对话页（新对话 / 搜索对话 / 当前对话）"
            ),
            anchors = listOf("消息流与会话历史", "回合互斥与打断", "端侧模型推理", "记忆与技能沉淀", "状态驱动渲染", "语音回合门禁"),
            carriers = listOf(
                "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt", "runtime/UniversalAgentRunner.kt",
                "runtime/SessionTurnCoordinator.kt", "voice/VoiceStreamBridge.kt",
                "dialog/NativeBrainKernel.kt", "data/SystemMirror.kt"
            )
        ),
        PageParity(
            page = "浏览器",
            duty = "影子浏览器：地址栏、网页真实渲染、标签页、书签/历史/下载、UA 切换与本地检索",
            ossProjects = listOf(
                "Mozilla Firefox Focus / Fennec（GeckoView、地址栏即搜、跟踪保护、无痕清除）",
                "Mika browser/UserBrowser.kt + ui/BrowserScreen.kt + BrowserDownloads.kt + BrowserIdentity.kt",
                "dsh-Go 网页版外观 / 看网页 / 打开网页",
                "Firefox for Android（标签页、书签与历史导入、下载管理器）"
            ),
            anchors = listOf("地址栏与搜索", "多标签页", "书签", "历史记录", "下载管理", "UA 桌面/手机", "逐跳安全校验"),
            carriers = listOf(
                "feature/browser/src/main/java/com/shadow/feature/browser/BrowserScreen.kt", "security/LanOnlyPolicy.kt",
                "research/WebResearchOrchestrator.kt", "data/RetryPolicy.kt", "data/SkillWebFetcher.kt"
            )
        ),
        PageParity(
            page = "适配器",
            duty = "影子适配器：连接现实世界所有设备，发现、探活、协议握手与控制，全部结果如实回读",
            ossProjects = listOf(
                "Home Assistant Companion for Android（github.com/home-assistant/android，实体/传感器/面板/小组件/通知）",
                "MobileClaw ui/devices/DevicesScreen.kt + DevicesViewModel.kt + connectors/ConnectorManager.kt",
                "dsh-Go tooling/phone_task_benchmark/dart/transport.dart 与 connectors/MCP",
                "openHAB / Node-RED（设备编排范式）"
            ),
            anchors = listOf("局域网设备发现", "协议真实探活", "设备清单与状态灯", "BLE/USB/MQTT", "连接凭据本地保存", "失败如实回读"),
            carriers = listOf(
                "feature/link/src/main/java/com/shadow/feature/link/LinkScreen.kt", "automation/ShizukuBridge.kt",
                "security/LanOnlyPolicy.kt", "core/CapabilityRegistry.kt",
                "core/common/src/main/kotlin/com/shadow/allthings/link/RemoteCommandTemplates.kt"
            )
        ),
        PageParity(
            page = "知识库",
            duty = "影子知识库就是图书馆：离线只读馆藏、分类目录、书架、全文检索、书签与笔记",
            ossProjects = listOf(
                "Kiwix Android（GPLv3，ZIM 离线馆藏、全文检索、书签/注释、Library 书架、标签导航、内置下载器）",
                "Kiwix Wiki（全文搜索引擎 / PDF·HTML 导出 / 100+ 语言界面）",
                "MobileClaw tools/MemoryTool.kt + agent/MemoryStore.kt",
                "ARTEMIS data_engine/storage.py + memory/step_memory.py"
            ),
            anchors = listOf("离线只读馆藏", "分类目录", "书架陈列", "全文检索 FTS5", "书签与笔记", "检索即点即用", "导出"),
            carriers = listOf(
                "feature/knowledge/src/main/java/com/shadow/feature/knowledge/KnowledgeScreen.kt", "data/SystemMirror.kt",
                "research/WebResearchOrchestrator.kt", "core/AuthorityAnchorIndex.kt"
            )
        ),
        PageParity(
            page = "武器库",
            duty = "影子武器库就是工具与技能库：分类、检索、结构化参数、真实调用记录与审计、现学现记",
            ossProjects = listOf(
                "MobileClaw ui/skills + tools/*Tool.kt（20+ 真实工具：Sms/PhoneCall/Schedule/Http/Clipboard/Notification…）",
                "OpenClaw Skills / Cron / Hooks（技能注册与定时钩子）",
                "Operit ToolPkg / Workflow（工具包与工作流编排）",
                "Termux + openclaw-android skills（端侧技能包与按需加载）"
            ),
            anchors = listOf("技能注册表", "工具分类与检索", "结构化参数", "调用记录与审计", "工作流/定时/钩子", "现学现记沉淀", "轨迹回放"),
            carriers = listOf(
                "feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt", "automation/ToolContracts.kt", "automation/ToolRegistry.kt",
                "workflow/WorkflowEngine.kt", "runtime/AgentRunReplay.kt", "data/SkillForge.kt"
            )
        )
    )

    /** 五页名称唯一真源：架构清单从这里派生，UI 的 Page.label 必须与之一致。 */
    val labels: List<String> = pages.map { it.page }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (pages.size != 5 || labels.distinct().size != 5) issues += "五页对标条目不完整或重复"
        pages.forEach { p ->
            if (p.page.isBlank()) issues += "${p.page} 缺少页面名称"
            if (p.duty.isBlank()) issues += "${p.page} 缺少职责定义"
            if (p.ossProjects.size < 2) issues += "${p.page} 开源对标项目不足 2 个"
            if (p.anchors.size < 5) issues += "${p.page} 必备能力锚点不足 5 条"
            if (p.carriers.isEmpty()) issues += "${p.page} 缺少我方落地载体"
        }
        if (AppArchitecture.pages != labels) issues += "架构五页名称与对标真源不一致"
        return issues
    }

    fun summary(): String = buildString {
        appendLine("五页逐页对标：${pages.size} 页｜开源项目 ${pages.sumOf { it.ossProjects.size }} 个｜能力锚点 ${pages.sumOf { it.anchors.size }} 条")
        pages.forEach { appendLine("  ${it.page} → ${it.ossProjects.first().take(52)}｜锚点 ${it.anchors.size}") }
    }
}
