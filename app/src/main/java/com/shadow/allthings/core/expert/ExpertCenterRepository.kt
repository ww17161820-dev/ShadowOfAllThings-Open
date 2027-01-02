package com.shadow.allthings.core.expert

import android.content.Context
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.data.AuthorityAnchorIndex
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * 万物专家中心仓库（Android 侧，v5.5.0-minimal）：
 *  - 构建 24,560 画像目录（[ExpertCatalog]），学科/行业/功能/P0 常驻，职业/技能按查询返回；
 *  - 本地保存收藏、最近使用、用户自定义专家（JSON 导入导出）与高危动作审计；
 *  - 专家团执行时把真实工具调用限制在专家白名单内，高危动作在编排层已拦截为「待你确认」。
 */
class ExpertCenterRepository(private val context: Context, private val runtime: com.shadow.allthings.core.ShadowRuntime) {

    private val prefs by lazy {
        context.getSharedPreferences("omni_expert_center", Context.MODE_PRIVATE)
    }

    private val customFile: File get() = File(context.filesDir, "expert_custom.json")

    @Volatile
    private var cachedCatalog: ExpertCatalog? = null

    @Volatile
    private var customLoadError: String = ""

    private fun loadCustomEntries(): List<ExpertEntry> {
        if (!customFile.isFile) return emptyList()
        val text = runCatching { customFile.readText(Charsets.UTF_8) }.getOrElse {
            customLoadError = "自定义专家文件读取失败：${it.message.orEmpty().take(80)}"
            return emptyList()
        }
        val pack = ExpertPackCodec.parseCustom(text)
        if (pack.errors.isNotEmpty()) customLoadError = pack.errors.joinToString("；")
        return pack.experts
    }

    fun catalog(): ExpertCatalog {
        cachedCatalog?.let { return it }
        synchronized(this) {
            cachedCatalog?.let { return it }
            val c = ExpertCatalog(ExpertAndroidSource(context, runtime, loadCustomEntries()))
            cachedCatalog = c
            return c
        }
    }

    fun reloadCatalog() {
        synchronized(this) { cachedCatalog = null }
    }

    // ---------------- 收藏 / 最近使用 ----------------

    fun favorites(): List<String> =
        prefs.getStringSet("favorites", emptySet()).orEmpty().toList().sorted()

    fun isFavorite(id: String): Boolean = id in prefs.getStringSet("favorites", emptySet()).orEmpty()

    fun toggleFavorite(id: String): Boolean {
        val cur = prefs.getStringSet("favorites", emptySet()).orEmpty().toMutableSet()
        val added = if (cur.contains(id)) { cur.remove(id); false } else { cur.add(id); true }
        prefs.edit().putStringSet("favorites", cur).apply()
        return added
    }

    fun recent(): List<String> =
        prefs.getString("recent", "").orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }.take(20)

    fun markRecent(id: String) {
        val list = ArrayList<String>()
        list += id
        recent().filter { it != id }.forEach { list += it }
        prefs.edit().putString("recent", list.take(20).joinToString("\n")).apply()
    }

    fun clearRecent() {
        prefs.edit().remove("recent").apply()
    }

    // ---------------- 自定义专家 ----------------

    fun customEntries(): List<ExpertEntry> = catalog().custom

    fun customLoadError(): String = customLoadError

    /** 导入自定义专家 JSON（数组或 {"experts":[...]}）；按 id 合并，白名单只认真实注册表 id。 */
    fun importCustom(json: String): String {
        val parsed = ExpertPackCodec.parseCustom(json)
        if (parsed.experts.isEmpty()) {
            return "未导入任何自定义专家" + if (parsed.errors.isNotEmpty()) "：" + parsed.errors.take(3).joinToString("；") else "（文件中没有合法条目）"
        }
        val merged = LinkedHashMap<String, ExpertEntry>()
        loadCustomEntries().forEach { merged[it.id] = it }
        parsed.experts.forEach { merged[it.id] = it }
        val ok = runCatching {
            customFile.writeText(ExpertPackCodec.encodeCustom(merged.values.toList()), Charsets.UTF_8)
        }
        if (ok.isFailure) return "保存自定义专家失败：${ok.exceptionOrNull()?.message.orEmpty().take(80)}"
        reloadCatalog()
        return "已导入 ${parsed.experts.size} 位自定义专家（当前共 ${merged.size} 位，全部只在本机）" +
            if (parsed.errors.isNotEmpty()) "；跳过 ${parsed.errors.size} 条：" + parsed.errors.take(2).joinToString("；") else ""
    }

    fun deleteCustom(id: String): Boolean {
        val list = loadCustomEntries()
        val left = list.filter { it.id != id }
        if (left.size == list.size) return false
        runCatching { customFile.writeText(ExpertPackCodec.encodeCustom(left), Charsets.UTF_8) }
        reloadCatalog()
        return true
    }

    fun exportCustom(): String = ExpertPackCodec.encodeCustom(loadCustomEntries())

    fun createCustom(
        name: String,
        domain: String,
        persona: String,
        allowedToolIds: List<Int>,
        allowedCapabilityIds: List<String>,
        knowledgeScope: List<String>
    ): String {
        val n = name.trim()
        if (n.isEmpty()) return "请先填写专家名称"
        val family = ExpertFamily.from(domain) ?: ExpertAndroidSource.familyOfText(domain + " " + n)
        val id = "custom:" + n.lowercase().replace(Regex("[^a-z0-9\\u4e00-\\u9fff]+"), "_").take(24) +
            "_" + (System.currentTimeMillis() % 100000)
        val raw = mapOf(
            "id" to id,
            "name" to n,
            "family" to family.name,
            "tags" to listOf(n, family.label, domain).filter { it.isNotBlank() },
            "persona" to persona.ifBlank { "用户自定义虚拟专家「$n」，只依据本地提示词与白名单工具工作。" },
            "methodology" to listOf("先复述目标与边界", "未验证内容明确标注", "外部动作停在待你确认"),
            "sampleQuestions" to listOf("$n 能帮我做什么"),
            "allowedToolIds" to allowedToolIds,
            "allowedCapabilityIds" to allowedCapabilityIds,
            "knowledgeScope" to knowledgeScope.ifEmpty { listOf("本地知识库") },
            "advisoryOnly" to (allowedToolIds.isEmpty() && allowedCapabilityIds.isEmpty()),
            "offline" to true,
            "risk" to "LOW",
            "quality" to "精编",
            "boundary" to "用户自定义专家：只给建议与白名单内的本地能力，不替代专业意见。",
            "version" to "1.0"
        )
        return importCustom(ExpertJson.stringify(mapOf("experts" to listOf(raw))))
    }

    // ---------------- 审计 ----------------

    fun appendAudit(line: String) {
        val stamped = "[${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date())}] $line"
        val old = prefs.getString("audit", "").orEmpty().split('\n').filter { it.isNotBlank() }
        val merged = (listOf(stamped) + old).take(50)
        prefs.edit().putString("audit", merged.joinToString("\n")).apply()
    }

    fun auditLines(limit: Int = 10): List<String> =
        prefs.getString("audit", "").orEmpty().split('\n').filter { it.isNotBlank() }.take(limit.coerceIn(1, 50))

    /**
     * 专家工作台：选中的专家直接进工作台干活——输入任务，按它的真实能力绑定
     * （能力卡自检 / 原生工具 / 学科引擎 / 行业卡脚本 / 职业卡脚本 / 技能执行器）真实执行并回执。
     * 调用方应在 IO 线程执行；未执行成功会如实返回原因，不假装完成。
     */
    suspend fun runWorkbench(entry: ExpertEntry, input: String): ExpertWorkbench.Outcome {
        val outcome = ExpertWorkbench.run(context, runtime, entry, input)
        appendAudit(
            "专家工作台「${entry.name}」${entry.bindingLabel} 输入「${input.take(30).replace('\n', ' ')}」→ " +
                (if (outcome.ok) "已执行" else "未执行成功") + "（${outcome.executor}）"
        )
        return outcome
    }

    /** 全体专家大会诊：全库画像按议题召回入席，每位以真实执行器回执陈述；写本地审计。 */
    suspend fun runGrandConsultation(query: String): ExpertWorkbench.Outcome {
        val outcome = ExpertWorkbench.runGrandConsultation(context, runtime, query)
        appendAudit(
            "全体专家大会诊「" + query.take(30).replace('\n', ' ') + "」→ " +
                (if (outcome.ok) "已召开" else "未成会") + "（" + outcome.executor + "）"
        )
        return outcome
    }

    // ---------------- 专家团执行 ----------------

    /**
     * 运行专家团：本地串行执行；工具调用只经白名单，高危动作停在待确认并写本地审计记录。
     * 绑定能力卡的专家与四类目录画像走专家工作台真实执行；没有执行结果时如实标注未验证。
     * 注意：调用方应在 IO 线程执行（内部用 runBlocking 调 ToolRegistry / 工作台的 suspend 接口）。
     */
    fun runTeam(goal: String, teamId: String? = null): ExpertTeamRun {
        val catalog = catalog()
        val executor = ExpertToolExecutor { expert, toolId, g ->
            val tool = ToolRegistry.tools.firstOrNull { it.id == toolId }
                ?: return@ExpertToolExecutor "工具 #$toolId 不存在"
            // 这里只可能走到非高危、白名单内的工具（高危在编排层已拦为待确认）。
            runBlocking { ToolRegistry.execute(tool, runtime, arg = g.take(80), confirmed = false) }
        }
        val workbench: (ExpertEntry, String) -> ExpertWorkbench.Outcome = { expert, g ->
            runBlocking { ExpertWorkbench.run(context, runtime, expert, g) }
        }
        val run = ExpertOrchestrator.run(goal, catalog, teamId, executor, workbench)
        val pending = run.steps.filter { it.requiresConfirm }
        if (pending.isNotEmpty()) {
            appendAudit("专家团「${run.teamName}」目标「${goal.take(40)}」拦截 ${pending.size} 个高风险动作（待用户确认），未自动执行")
        } else {
            val executed = run.steps.count { ExpertEvidence.EXECUTED_FACT in it.evidence }
            appendAudit("专家团「${run.teamName}」目标「${goal.take(40)}」串行完成 ${run.steps.size} 步，其中含已执行事实的步骤 $executed 个")
        }
        return run
    }

    // ---------------- 性能观测 ----------------

    fun reportPerf(label: String, ms: Long) {
        prefs.edit().putLong("perf_$label", ms).apply()
    }

    fun lastPerf(label: String): Long = prefs.getLong("perf_$label", -1L)

    // ---------------- 官方真数据（只读镜像 authority_anchor）----------------

    /** 专家详情里展示的官方依据：全部来自镜像内的权威原文，不做任何生成。 */
    data class OfficialBrief(
        val system: String,
        val code: String,
        val name: String,
        val description: String
    ) {
        val source: String get() = "$system $code"
    }

    /**
     * 按专家名称取主题词，去 authority_anchor 检索官方定义（ISCO-08 / O*NET / 大典 / ISCED-F）。
     * 只返回正文 ≥30 字的条目，避免把空壳或短标签当官方依据。
     */
    fun officialBrief(entryName: String, limit: Int = 3): List<OfficialBrief> {
        val topic = ExpertCareerNaming.extractTopic(entryName).ifBlank { entryName }
        if (topic.isBlank()) return emptyList()
        return AuthorityAnchorIndex.search(topic, limit)
            .filter { it.description.trim().length >= 30 }
            .map { OfficialBrief(it.system, it.code, it.name, it.description.trim()) }
    }
}
