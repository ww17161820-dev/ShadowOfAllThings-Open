package com.shadow.allthings.omni

import com.shadow.allthings.core.ShadowRuntime
import java.util.Locale

/**
 * v5.1 阶段 4：结构化优先路由。
 *
 * 固定优先级：结构化接口/命令 → CLI/终端 → 无障碍 → 视觉/OCR → 自主探索。
 * 只做确定性判定与打分，不执行副作用；执行仍由各既有器官在统一门禁后完成。
 */
enum class RouteChannel(val label: String, val priority: Int) {
    STRUCTURED_COMMAND("结构化命令", 0),
    TERMINAL_CLI("CLI/终端", 1),
    ACCESSIBILITY("无障碍", 2),
    VISION_OCR("视觉/OCR", 3),
    EXPLORE("探索", 4),
    UNROUTABLE("不可达", 9)
}

data class RouteEnvironment(
    val structuredReady: Boolean = true,
    val terminalReady: Boolean = false,
    val a11yReady: Boolean = false,
    val visionReady: Boolean = false,
    val exploreAllowed: Boolean = true,
    val confirmed: Boolean = false
) {
    companion object {
        /** 读取真机当前通道可用性；任何一项失败按不可用处理，绝不假装就绪。 */
        fun fromRuntime(runtime: ShadowRuntime? = null): RouteEnvironment = RouteEnvironment(
            structuredReady = true,
            terminalReady = runCatching {
                runtime?.let { runCatching { it.ready && runCatching { it.terminalHub }.isSuccess }.getOrDefault(false) } == true
            }.getOrDefault(false),
            a11yReady = runCatching {
                com.shadow.allthings.automation.AccessibilityBridge.isReady()
            }.getOrDefault(false),
            visionReady = runCatching {
                com.shadow.allthings.vision.VisionHub.isCaptureReady()
            }.getOrDefault(false),
            exploreAllowed = true
        )
    }
}

data class RouteRequest(
    val goal: String,
    val targetApp: String = "",
    val packageName: String = "",
    val env: RouteEnvironment = RouteEnvironment(),
    val hintCapabilityId: String = "",
    val now: Long = 0L
)

data class RouteCandidate(
    val channel: RouteChannel,
    val available: Boolean,
    val score: Double,
    val reason: String,
    val capabilityId: String = "",
    val requiresApproval: Boolean = false,
    val stepsHint: List<String> = emptyList()
) {
    fun summary(): String = buildString {
        append(channel.label)
        if (!available) append("(不可用)")
        append(" ").append(String.format(Locale.US, "%.0f", score))
        append("：").append(reason)
        if (requiresApproval) append("｜需确认")
    }
}

data class RoutePlan(
    val goal: String,
    val candidates: List<RouteCandidate>,
    val primary: RouteCandidate,
    val fallback: List<RouteChannel>
) {
    fun summary(): String = buildString {
        append("路由=").append(primary.channel.label)
        if (primary.capabilityId.isNotBlank()) append("→").append(primary.capabilityId)
        append("（").append(primary.reason).append("）")
        if (primary.requiresApproval) append("｜需确认")
        if (fallback.isNotEmpty()) {
            append("｜备选=").append(fallback.joinToString("/") { it.label })
        }
    }

    fun render(): String = buildString {
        append(summary())
        candidates.take(5).forEach { c ->
            append("\n· ").append(c.summary())
        }
    }
}

object StructuredRoutePlanner {

    private val STRUCTURED_STRONG = listOf(
        "七大知识库", "知识库", "知识检索", "技能检索", "技能库", "职业卡", "工作流",
        "系统状态", "生命体征", "内存水位", "资源调度", "网络哨兵", "局域网扫描", "已连接设备",
        "数字生命", "条目计数", "前台应用", "前台包名", "屏幕节点", "节点快照", "当前时间",
        "表达式求值", "沙箱工具清单", "领域分布", "错题本", "最近审计", "自检", "查询资料",
        "翻译", "计算", "JSON", "词频", "网页正文"
    )
    private val STRUCTURED_SOFT = listOf(
        "是什么", "为什么", "怎么", "如何", "解释", "介绍", "查一下", "查查", "搜一下", "搜索", "查询"
    )
    private val TERMINAL_KEYWORDS = listOf(
        "命令行", "终端", "特权", "shell", "shizuku", "adb", "force-stop", "强行停止", "强制停止",
        "系统属性", "getprop", "wm size", "屏幕分辨率", "pm ", "am ", "root", "卸载", "禁用应用", "停用应用"
    )
    private val A11Y_KEYWORDS = listOf(
        "点击", "点按", "单击", "双击", "长按", "打开", "启动", "进入", "输入", "键入", "填写",
        "滑动", "上滑", "下滑", "左滑", "右滑", "返回", "回桌面", "回到桌面", "通知栏", "快捷设置",
        "页面", "按钮", "开关", "勾选", "发送消息", "发微信", "微信"
    )
    private val VISION_KEYWORDS = listOf(
        "截图", "截屏", "识别文字", "文字识别", "ocr", "看图", "找图", "模板匹配", "画面",
        "验证码", "提取数字", "价格", "图片中", "图上", "图标", "读取屏幕文字"
    )

    private fun firstHit(text: String, keywords: List<String>): String? =
        keywords.firstOrNull { text.contains(it, ignoreCase = true) }

    private fun channelForToolKind(kindLabel: String): RouteChannel? = when (kindLabel) {
        "无障碍" -> RouteChannel.ACCESSIBILITY
        "视觉" -> RouteChannel.VISION_OCR
        "特权" -> RouteChannel.TERMINAL_CLI
        "七大知识库", "系统", "沙箱", "硬件" -> RouteChannel.STRUCTURED_COMMAND
        else -> null
    }

    fun plan(request: RouteRequest): RoutePlan {
        val goal = request.goal.trim()
        val lower = goal.lowercase()
        val env = request.env
        val pkg = request.packageName.ifBlank {
            request.targetApp.takeIf { it.contains('.') }.orEmpty()
        }
        // 本地能力发现只查内存目录，主线程可安全调用。
        val discovery = CapabilityDiscovery.searchLocal(goal, limit = 3)
        val best = discovery.best
        val bestIsTool = best?.entry?.capabilityId?.startsWith("tool:") == true
        val bestKindLabel = if (bestIsTool) best?.entry?.tags?.firstOrNull().orEmpty() else ""
        val discoveredChannel = channelForToolKind(bestKindLabel)
        val hintDescriptor = request.hintCapabilityId
            .takeIf { it.isNotBlank() }
            ?.let { ToolProtocolCatalog.findByCapabilityId(it) }
        val hintChannel = hintDescriptor
            ?.tags
            ?.firstOrNull()
            ?.let { channelForToolKind(it) }
        val learned = if (pkg.isNotBlank() && goal.isNotBlank()) AppCommandMap.peek(pkg, goal) else null
        val riskKind = runCatching {
            com.shadow.allthings.security.HighRiskPolicy.classify(goal)
        }.getOrNull()
        val riskyAction = riskKind != null || listOf(
            "卸载", "强行停止", "格式化", "清空数据", "删除数据", "恢复出厂", "转账", "付款", "支付"
        ).any { lower.contains(it) }

        val structuredStrong = firstHit(lower, STRUCTURED_STRONG)
        val structuredSoft = firstHit(lower, STRUCTURED_SOFT)
        val terminalKw = firstHit(lower, TERMINAL_KEYWORDS)
        val a11yKw = firstHit(lower, A11Y_KEYWORDS)
        val visionKw = firstHit(lower, VISION_KEYWORDS)

        val structuredHit = learned != null ||
            hintDescriptor != null ||
            structuredStrong != null ||
            discoveredChannel == RouteChannel.STRUCTURED_COMMAND ||
            hintChannel == RouteChannel.STRUCTURED_COMMAND ||
            (structuredSoft != null && a11yKw == null && visionKw == null && terminalKw == null)
        val terminalHit = terminalKw != null ||
            discoveredChannel == RouteChannel.TERMINAL_CLI ||
            hintChannel == RouteChannel.TERMINAL_CLI
        val a11yHit = a11yKw != null ||
            discoveredChannel == RouteChannel.ACCESSIBILITY ||
            hintChannel == RouteChannel.ACCESSIBILITY ||
            request.targetApp.isNotBlank()
        val visionHit = visionKw != null ||
            discoveredChannel == RouteChannel.VISION_OCR ||
            hintChannel == RouteChannel.VISION_OCR

        val bestDiscoveryId = best?.entry?.capabilityId.orEmpty()
        val actionHit = terminalHit || a11yHit || visionHit
        val candidates = ArrayList<RouteCandidate>()

        // 1) 结构化命令：已学习确定性命令 / 知识库 / 系统状态 / 沙箱计算
        val structuredReason = when {
            learned != null -> "已学习确定性命令「${learned.goal}」"
            hintDescriptor != null -> "指定能力 ${hintDescriptor.id}（${hintDescriptor.name}）"
            structuredStrong != null -> "命中结构化指令关键词「$structuredStrong」"
            discoveredChannel == RouteChannel.STRUCTURED_COMMAND ->
                "能力发现命中 ${best?.entry?.name.orEmpty()}"
            structuredSoft != null && a11yKw == null && visionKw == null && terminalKw == null ->
                "查询类目标走本地结构化检索"
            env.structuredReady -> "结构化通道可用"
            else -> "结构化通道未就绪"
        }
        candidates.add(
            RouteCandidate(
                channel = RouteChannel.STRUCTURED_COMMAND,
                available = env.structuredReady,
                score = when {
                    learned != null -> 105.0
                    structuredHit -> 100.0
                    actionHit -> 15.0
                    else -> 30.0
                },
                reason = structuredReason,
                capabilityId = learned?.id
                    ?: request.hintCapabilityId.ifBlank {
                        if (structuredHit) bestDiscoveryId else ""
                    },
                stepsHint = learned?.steps?.map { it.render() }.orEmpty()
            )
        )

        // 2) CLI/终端：特权 Shell / Shizuku / 系统级应用操作
        val terminalReason = when {
            terminalKw != null -> "命中终端指令关键词「$terminalKw」"
            discoveredChannel == RouteChannel.TERMINAL_CLI ->
                "能力发现命中 ${best?.entry?.name.orEmpty()}"
            env.terminalReady -> "终端通道可用"
            else -> "终端通道未就绪"
        }
        candidates.add(
            RouteCandidate(
                channel = RouteChannel.TERMINAL_CLI,
                available = env.terminalReady,
                score = if (terminalHit) 95.0 else 20.0,
                reason = terminalReason,
                capabilityId = if (terminalHit) bestDiscoveryId else "",
                requiresApproval = terminalHit && riskyAction
            )
        )

        // 3) 无障碍：标准控件树操作
        val a11yReason = when {
            a11yKw != null -> "命中界面动作关键词「$a11yKw」"
            discoveredChannel == RouteChannel.ACCESSIBILITY ->
                "能力发现命中 ${best?.entry?.name.orEmpty()}"
            hintChannel == RouteChannel.ACCESSIBILITY ->
                "指定能力 ${hintDescriptor?.name.orEmpty()}"
            request.targetApp.isNotBlank() -> "目标应用=${request.targetApp}"
            env.a11yReady -> "无障碍通道可用"
            else -> "无障碍未就绪"
        }
        candidates.add(
            RouteCandidate(
                channel = RouteChannel.ACCESSIBILITY,
                available = env.a11yReady,
                score = if (a11yHit) 90.0 else 25.0,
                reason = a11yReason,
                capabilityId = if (a11yHit) bestDiscoveryId else "",
                requiresApproval = a11yHit && riskyAction
            )
        )

        // 4) 视觉/OCR：截图识别、模板匹配、画面文字
        val visionReason = when {
            visionKw != null -> "命中视觉识别关键词「$visionKw」"
            discoveredChannel == RouteChannel.VISION_OCR ->
                "能力发现命中 ${best?.entry?.name.orEmpty()}"
            env.visionReady -> "视觉通道可用"
            else -> "视觉/OCR 未就绪"
        }
        candidates.add(
            RouteCandidate(
                channel = RouteChannel.VISION_OCR,
                available = env.visionReady,
                score = if (visionHit) 85.0 else if (a11yHit) 60.0 else 18.0,
                reason = visionReason,
                capabilityId = if (visionHit) bestDiscoveryId else "",
                requiresApproval = visionHit && riskyAction
            )
        )

        // 5) 自主探索：前序全部不可用或未命中时的最后兜底
        val anyHit = structuredHit || terminalHit || a11yHit || visionHit
        val exploreReason = when {
            !env.exploreAllowed -> "探索通道已禁用"
            anyHit -> "前序通道不可用时的兜底探索"
            else -> "无明确通道命中，交给自主探索"
        }
        candidates.add(
            RouteCandidate(
                channel = RouteChannel.EXPLORE,
                available = env.exploreAllowed,
                score = when {
                    !env.exploreAllowed -> 0.0
                    anyHit -> 12.0
                    else -> 25.0
                },
                reason = exploreReason
            )
        )

        val availableSorted = candidates
            .filter { it.available && it.score > 0.0 }
            .sortedWith(
                compareByDescending<RouteCandidate> { it.score }
                    .thenBy { it.channel.priority }
            )
        var primary = availableSorted.firstOrNull()
            ?: RouteCandidate(
                channel = RouteChannel.UNROUTABLE,
                available = false,
                score = 0.0,
                reason = "没有可用通道且探索被禁用"
            )
        if (riskyAction && primary.channel != RouteChannel.UNROUTABLE) {
            val label = riskKind?.label ?: "高危动作"
            val flagged = primary.copy(
                requiresApproval = true,
                reason = primary.reason + "｜需确认：$label"
            )
            val idx = candidates.indexOfFirst { it.channel == primary.channel }
            if (idx >= 0) candidates[idx] = flagged
            primary = flagged
        }
        val fallback = availableSorted
            .filter { it.channel != primary.channel }
            .map { it.channel }
        return RoutePlan(
            goal = goal,
            candidates = candidates,
            primary = primary,
            fallback = fallback
        )
    }
}
