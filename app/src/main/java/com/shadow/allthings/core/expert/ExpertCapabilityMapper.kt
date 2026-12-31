package com.shadow.allthings.core.expert

import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.core.CapabilityCard
import com.shadow.allthings.core.CapabilityRegistry

/**
 * 把应用自身注册表映射为「功能专家」的适配层（v5.4.0-universal）。
 *
 * 只读应用自己的注册表：35 张能力卡（绑定真实 CapabilityProbe id）+ 89 项原生工具
 * （绑定 ToolRegistry id），合计 124 个功能专家；不引入任何外部目录、不认识的名字一律不生成。
 */
object ExpertCapabilityMapper {

    const val CAPABILITY_SOURCE_ASSET = "core/CapabilityRegistry.kt（35 张能力卡）"
    const val TOOL_SOURCE_ASSET = "automation/ToolRegistry.kt（89 项原生工具）"

    /** 能力卡风险分级：涉及界面操控、权限注入、跨设备、自动化执行的标中风险，其余低风险。 */
    private val mediumRiskCapabilities: Set<String> = setOf(
        "a11y_screen", "hand_eye_loop", "ime_inject", "bluetooth_hid", "workflow_auto",
        "script_sandbox", "device_link", "cross_device", "env_omni", "desktop_adapter",
        "notification_brain", "ui_memory"
    )

    private fun familyOfCapability(id: String): ExpertFamily = when (id) {
        "ro_mirror", "skill_exec", "career_sop", "local_llm", "multi_hop_reason",
        "discipline_lab", "cross_app_memory", "causal_sandbox" -> ExpertFamily.DATA_SEARCH_AI
        "assistant_hub", "workflow_auto", "notification_brain", "desktop_adapter",
        "skill_tournament", "script_sandbox", "builtin_browser", "web_skills" -> ExpertFamily.OFFICE_PRODUCTIVITY
        "device_link", "cross_device", "bluetooth_hid", "env_omni", "sensor_whisper" -> ExpertFamily.INDUSTRIAL_HARDWARE
        else -> ExpertFamily.ANDROID_ENGINEERING
    }

    private fun familyOfTool(tool: ShadowTool): ExpertFamily = when (tool.domain) {
        "七大知识库" -> ExpertFamily.DATA_SEARCH_AI
        "系统" -> ExpertFamily.BACKEND_OPS
        "硬件" -> ExpertFamily.INDUSTRIAL_HARDWARE
        "破限" -> ExpertFamily.SECURITY_PRIVACY
        "沙箱" -> ExpertFamily.ANDROID_ENGINEERING
        "视觉" -> ExpertFamily.DESIGN_CONTENT
        else -> ExpertFamily.ANDROID_ENGINEERING
    }

    private fun riskOfTool(tool: ShadowTool): ExpertRisk = when {
        tool.needsPrivilege -> ExpertRisk.HIGH
        tool.domain == "硬件" || tool.domain == "破限" -> ExpertRisk.HIGH
        tool.domain == "操控" || tool.domain == "沙箱" -> ExpertRisk.MEDIUM
        else -> ExpertRisk.LOW
    }

    fun fromCapability(card: CapabilityCard): ExpertEntry = ExpertEntry(
        id = "feature:capability:${card.id}",
        name = "${card.title}能力专家",
        family = familyOfCapability(card.id),
        sourceKind = ExpertSourceKind.CAPABILITY,
        sourceAsset = CAPABILITY_SOURCE_ASSET,
        rawId = card.id,
        tags = listOf(card.title, card.subtitle, card.group.label, card.id).filter { it.isNotBlank() },
        iconKey = "capability",
        persona = "以「${card.title}」能力卡视角做只读说明与自检引导：${card.subtitle}。",
        methodology = listOf(
            "先说明该能力卡的真实边界：${card.testHint}",
            "需要验证时调用真实 CapabilityProbe 只读自检（${card.id}），未核验不记为通过",
            "能力开关默认${if (card.defaultOn) "开启" else "关闭"}；不代替你修改系统设置或执行写操作"
        ),
        sampleQuestions = listOf("${card.title}能做什么", "检查${card.title}状态", "${card.title}的边界是什么"),
        allowedToolIds = emptyList(),
        allowedCapabilityIds = listOf(card.id),
        knowledgeScope = listOf("能力卡注册表", "CapabilityProbe 只读自检"),
        pageRoute = "expert:capability:${card.id}",
        advisoryOnly = false,
        offline = true,
        risk = if (card.id in mediumRiskCapabilities) ExpertRisk.MEDIUM else ExpertRisk.LOW,
        quality = ExpertQuality.CURATED,
        boundary = "能力卡专家只绑定本机 CapabilityProbe 只读自检，不直接执行界面点击、输入、改设置或联网；" +
            "涉及权限授予、支付、删除、安装等动作必须由你二次确认。测试提示：${card.testHint}。"
    )

    fun fromTool(tool: ShadowTool): ExpertEntry {
        val risk = riskOfTool(tool)
        return ExpertEntry(
            id = "feature:tool:${tool.id}",
            name = "${tool.name}工具专家",
            family = familyOfTool(tool),
            sourceKind = ExpertSourceKind.TOOL,
            sourceAsset = TOOL_SOURCE_ASSET,
            rawId = tool.id.toString(),
            tags = listOf(tool.name, tool.domain, tool.kind.label, "工具#${tool.id}").filter { it.isNotBlank() },
            iconKey = "tool",
            persona = "以「${tool.name}」工具视角说明用途与风险：${tool.spec}。",
            methodology = listOf(
                "只在白名单内调用工具 #${tool.id}（${tool.domain} · ${tool.kind.label}）",
                "调用前先经 AgentSecurityKernel 与 RiskTriplePolicy 判定；高风险动作必须二次确认",
                "调用后把返回值作为「已执行事实」，失败或未调用则如实说明"
            ),
            sampleQuestions = listOf("${tool.name}怎么用", "${tool.name}需要什么权限", "${tool.name}的边界"),
            allowedToolIds = listOf(tool.id),
            allowedCapabilityIds = emptyList(),
            knowledgeScope = listOf(TOOL_SOURCE_ASSET),
            pageRoute = "expert:tool:${tool.id}",
            advisoryOnly = false,
            offline = true,
            risk = risk,
            quality = ExpertQuality.CURATED,
            boundary = "工具专家只能调用白名单内的这一个工具（#${tool.id} · ${tool.domain}）；" +
                "需要特权的工具必须由你先授权并二次确认；不绕过支付确认、删除确认、权限申请与审计记录。" +
                (if (tool.hint.isNotBlank()) "参数提示：${tool.hint}。" else "")
        )
    }

    /** 35 能力卡 + 89 工具 = 124 位功能专家；全部绑定真实注册表。 */
    fun fromRegistries(
        capabilities: List<CapabilityCard> = CapabilityRegistry.all,
        tools: List<ShadowTool> = ToolRegistry.tools
    ): List<ExpertEntry> = capabilities.map(::fromCapability) + tools.map(::fromTool)

    /** 校验白名单 id 是否真实存在；返回错误清单（空 = 全部合法）。 */
    fun validateWhitelist(entry: ExpertEntry): List<String> {
        val errors = ArrayList<String>()
        val capIds = CapabilityRegistry.all.map { it.id }.toSet()
        val toolIds = ToolRegistry.tools.map { it.id }.toSet()
        for (c in entry.allowedCapabilityIds) if (c !in capIds) errors += "未知能力卡 id：$c"
        for (t in entry.allowedToolIds) if (t !in toolIds) errors += "未知工具 id：$t"
        if (!entry.advisoryOnly && entry.allowedToolIds.isEmpty() && entry.allowedCapabilityIds.isEmpty()) {
            errors += "非顾问型专家必须绑定真实工具或能力卡白名单"
        }
        return errors
    }

    /** 工具白名单闸门：只有 entry.allowedToolIds 里的工具才可能被调度。 */
    fun isToolAllowed(entry: ExpertEntry, toolId: Int): Boolean =
        !entry.advisoryOnly && toolId in entry.allowedToolIds && ToolRegistry.tools.any { it.id == toolId }

    fun toolName(toolId: Int): String = ToolRegistry.tools.firstOrNull { it.id == toolId }?.name ?: "未知工具#$toolId"

    fun capabilityTitle(capabilityId: String): String =
        CapabilityRegistry.all.firstOrNull { it.id == capabilityId }?.title ?: "未知能力卡:$capabilityId"

    fun whitelistSummary(entry: ExpertEntry): String {
        if (entry.advisoryOnly) return "顾问型：无工具调用权限"
        val parts = ArrayList<String>()
        entry.allowedCapabilityIds.forEach { parts += "能力卡「${capabilityTitle(it)}」($it)" }
        entry.allowedToolIds.forEach { parts += "工具 #$it「${toolName(it)}」" }
        return if (parts.isEmpty()) "无白名单工具" else parts.joinToString("、")
    }
}
