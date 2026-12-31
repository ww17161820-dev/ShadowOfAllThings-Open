package com.shadow.allthings.core.expert

/**
 * 专家包（assets/experts/expert_packs.json）与自定义专家（本地 JSON 导入导出）的编解码。
 * 全部字段受控：只接受本应用自己的字段，未知字段忽略；自定义专家白名单只允许指向真实 ToolRegistry / CapabilityRegistry。
 */
object ExpertPackCodec {

    data class Pack(val experts: List<ExpertEntry>, val teams: List<ExpertTeam>, val errors: List<String>)

    fun parsePack(text: String): Pack {
        val errors = ArrayList<String>()
        val root = runCatching { ExpertJson.asObject(ExpertJson.parse(text)) }.getOrElse {
            return Pack(emptyList(), emptyList(), listOf("专家包 JSON 解析失败：${it.message.orEmpty().take(120)}"))
        } ?: return Pack(emptyList(), emptyList(), listOf("专家包根节点不是对象"))

        val experts = ArrayList<ExpertEntry>()
        val ids = HashSet<String>()
        ExpertJson.asArray(root["experts"])?.forEachIndexed { idx, raw ->
            val o = ExpertJson.asObject(raw) ?: run { errors += "experts[$idx] 不是对象"; return@forEachIndexed }
            val e = parseEntry(o, custom = false)
            if (e == null) {
                errors += "experts[$idx] 缺少 id/name/family，已跳过"
                return@forEachIndexed
            }
            if (!ids.add(e.id)) {
                errors += "experts 存在重复 id：${e.id}，已跳过"
                return@forEachIndexed
            }
            val invalid = ExpertCapabilityMapper.validateWhitelist(e)
            if (invalid.isNotEmpty()) {
                errors += "专家 ${e.id} 白名单非法：${invalid.joinToString("；")}"
            }
            experts += e
        }

        val teams = ArrayList<ExpertTeam>()
        val teamIds = HashSet<String>()
        ExpertJson.asArray(root["teams"])?.forEachIndexed { idx, raw ->
            val o = ExpertJson.asObject(raw) ?: run { errors += "teams[$idx] 不是对象"; return@forEachIndexed }
            val id = ExpertJson.str(o, "id").trim()
            val name = ExpertJson.str(o, "name").trim()
            val lead = ExpertJson.str(o, "leadId").trim()
            val members = ExpertJson.strList(o, "memberIds").map { it.trim() }.filter { it.isNotBlank() }
            if (id.isEmpty() || name.isEmpty() || lead.isEmpty()) {
                errors += "teams[$idx] 缺少 id/name/leadId，已跳过"
                return@forEachIndexed
            }
            if (!teamIds.add(id)) {
                errors += "teams 存在重复 id：$id，已跳过"
                return@forEachIndexed
            }
            teams += ExpertTeam(
                id = id,
                name = name,
                leadId = lead,
                memberIds = members.distinct(),
                description = ExpertJson.str(o, "description"),
                sampleQuestions = ExpertJson.strList(o, "sampleQuestions"),
                disclaimer = ExpertJson.str(o, "disclaimer", EXPERT_TEAM_DISCLAIMER),
                version = ExpertJson.str(o, "version", "1.0")
            )
        }
        return Pack(experts, teams, errors)
    }

    fun parseEntry(o: Map<String, Any?>, custom: Boolean): ExpertEntry? {
        val id = ExpertJson.str(o, "id").trim()
        val name = ExpertJson.str(o, "name").trim()
        val family = ExpertFamily.from(ExpertJson.str(o, "family")) ?: return null
        if (id.isEmpty() || name.isEmpty()) return null
        val tools = ExpertJson.intList(o, "allowedToolIds").distinct()
        val caps = ExpertJson.strList(o, "allowedCapabilityIds").map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val declaredAdvisory = ExpertJson.bool(o, "advisoryOnly", true)
        // 安全兜底：自定义/外来专家即使声明「非顾问」，只要白名单里有不存在的 id，就取消其执行权限。
        val rawAdvisory = declaredAdvisory || tools.isEmpty() && caps.isEmpty()
        var validTools = tools
        var validCaps = caps
        if (custom || rawAdvisory) {
            val capIds = com.shadow.allthings.core.CapabilityRegistry.all.map { it.id }.toSet()
            val toolIds = com.shadow.allthings.automation.ToolRegistry.tools.map { it.id }.toSet()
            validTools = tools.filter { it in toolIds }
            validCaps = caps.filter { it in capIds }
        }
        return ExpertEntry(
            id = id,
            name = name,
            family = family,
            sourceKind = ExpertSourceKind.SPECIALIST,
            sourceAsset = if (custom) "用户自定义（本地 JSON）" else ExpertJson.str(o, "sourceAsset", "assets/experts/expert_packs.json"),
            rawId = ExpertJson.str(o, "rawId", if (custom) id.removePrefix("custom:") else id),
            tags = ExpertJson.strList(o, "tags").ifEmpty { listOf(name, family.label) },
            iconKey = ExpertJson.str(o, "iconKey", "expert"),
            persona = ExpertJson.str(o, "persona", "自定义虚拟专家「$name」，只依据你提供的提示词与本地白名单工具工作。"),
            methodology = ExpertJson.strList(o, "methodology").ifEmpty { listOf("先复述目标与边界，再给步骤", "未验证内容明确标注", "外部动作停在待你确认") },
            sampleQuestions = ExpertJson.strList(o, "sampleQuestions").ifEmpty { listOf("$name 能帮我做什么") },
            allowedToolIds = validTools,
            allowedCapabilityIds = validCaps,
            knowledgeScope = ExpertJson.strList(o, "knowledgeScope").ifEmpty { listOf("本地知识库") },
            pageRoute = ExpertJson.str(o, "pageRoute").takeIf { it.isNotBlank() },
            advisoryOnly = rawAdvisory || (validTools.isEmpty() && validCaps.isEmpty()),
            offline = ExpertJson.bool(o, "offline", true),
            risk = ExpertRisk.from(ExpertJson.str(o, "risk", "LOW")),
            quality = ExpertQuality.from(ExpertJson.str(o, "quality", if (custom) "精编" else "精编")),
            boundary = ExpertJson.str(o, "boundary", "自定义专家只提供建议与白名单内的本地能力，不替代专业意见。"),
            disclaimer = ExpertJson.str(o, "disclaimer", EXPERT_DEFAULT_DISCLAIMER),
            version = ExpertJson.str(o, "version", "1.0"),
            custom = custom
        )
    }

    fun entryToJson(e: ExpertEntry): Map<String, Any?> = linkedMapOf(
        "id" to e.id,
        "name" to e.name,
        "family" to e.family.name,
        "sourceAsset" to e.sourceAsset,
        "rawId" to e.rawId,
        "tags" to e.tags,
        "iconKey" to e.iconKey,
        "persona" to e.persona,
        "methodology" to e.methodology,
        "sampleQuestions" to e.sampleQuestions,
        "allowedToolIds" to e.allowedToolIds,
        "allowedCapabilityIds" to e.allowedCapabilityIds,
        "knowledgeScope" to e.knowledgeScope,
        "pageRoute" to e.pageRoute,
        "advisoryOnly" to e.advisoryOnly,
        "offline" to e.offline,
        "risk" to e.risk.name,
        "quality" to e.quality.label,
        "boundary" to e.boundary,
        "disclaimer" to e.disclaimer,
        "version" to e.version
    )

    /** 自定义专家导出：{ "schemaVersion": 1, "experts": [...] }。 */
    fun encodeCustom(entries: List<ExpertEntry>): String = ExpertJson.stringify(
        linkedMapOf(
            "schemaVersion" to 1,
            "kind" to "shadow.expert.custom",
            "experts" to entries.map { entryToJson(it) }
        )
    )

    /** 自定义专家导入：兼容数组或 { "experts": [...] }；非法条目跳过并给出原因。 */
    fun parseCustom(text: String): Pack {
        val errors = ArrayList<String>()
        val root = runCatching { ExpertJson.parse(text) }.getOrElse {
            return Pack(emptyList(), emptyList(), listOf("自定义专家 JSON 解析失败：${it.message.orEmpty().take(120)}"))
        }
        val list = when (root) {
            is List<*> -> root
            is Map<*, *> -> ExpertJson.asArray(root["experts"]) ?: emptyList()
            else -> emptyList()
        }
        val out = ArrayList<ExpertEntry>()
        val seen = HashSet<String>()
        list.forEachIndexed { idx, raw ->
            val o = ExpertJson.asObject(raw) ?: run { errors += "experts[$idx] 不是对象"; return@forEachIndexed }
            val e = parseEntry(o, custom = true) ?: run { errors += "experts[$idx] 缺少 id/name/family，已跳过"; return@forEachIndexed }
            val id = if (e.id.startsWith("custom:")) e.id else "custom:${e.id}"
            if (!seen.add(id)) { errors += "重复自定义专家 id：$id，已跳过"; return@forEachIndexed }
            out += e.copy(id = id, custom = true)
        }
        return Pack(out, emptyList(), errors)
    }
}
