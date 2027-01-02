package com.shadow.allthings.core

import android.graphics.Bitmap
import com.shadow.allthings.data.CareerCard
import com.shadow.allthings.data.FetchedSkill
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.SkillWebFetcher
import com.shadow.allthings.security.SkillScanner
import com.shadow.allthings.vision.IconGeometryFingerprint

data class SkillSyncOutcome(
    val fetched: Int,
    val safe: Int,
    val saved: Int,
    val rejected: Int,
    val note: String
)

data class OmniSyncReport(
    val at: Long,
    val knowledgeSaved: Int,
    val careersSaved: Int,
    val skillsFetched: Int,
    val skillsSaved: Int,
    val iconsLearned: Int,
    val details: List<String>,
    val ok: Boolean
)

/**
 * 全功能通用“全网自动补给与自我进化引擎（OmniNetAutoSync）”。
 *
 * 严格遵循 StoragePolicy：七库高价值知识 / 职业卡 SOP / 技能卡才允许查重写入加密库；
 * 新闻、天气、视频、游戏过程等一次性内容只走临时区用完即焚。
 * 运行期能力：七库知识网补、职业卡 5 步 SOP 生成、技能 GitHub/ClawSkills/MCP Registry 补给、
 * 无字图标几何原型与界面结构自动进化。
 */
object OmniNetAutoSync {

    const val THROTTLE_MS = 30 * 60_000L

    @Volatile
    var lastReport: OmniSyncReport? = null
        private set

    @Volatile
    var lastAutoSyncAt: Long = 0L
        private set

    private val history = java.util.Collections.synchronizedList(ArrayList<OmniSyncReport>())

    fun reports(limit: Int = 8): List<OmniSyncReport> = synchronized(history) { history.takeLast(limit) }

    fun enabled(runtime: ShadowRuntime? = null): Boolean {
        if (!CapabilityGuard.isOn("web_skills")) return false
        val privateMode = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") { runtime?.settings?.privateMode == true }.getOrDefault(false)
        return !privateMode
    }

    /** 七库知识自动网补：四阶求知/网页提纯后的答案，经门禁查重后写入加密用户库。 */
    suspend fun syncKnowledge(
        question: String,
        answer: String,
        source: String = "OmniNetAutoSync",
        titleOverride: String = "",
        runtime: ShadowRuntime? = null
    ): Boolean {
        if (!CapabilityGuard.isOn("assistant_hub") || !CapabilityGuard.isOn("web_skills")) return false
        val rt = runtime ?: return false
        if (com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") { rt.settings.privateMode }.getOrDefault(false)) return false
        if (!rt.ready) return false
        val cleanAnswer = answer.trim()
        val title = titleOverride.trim().ifBlank { question.trim() }.take(80)
        if (title.isBlank() || cleanAnswer.length < 24) return false
        val probe = "$title\n$cleanAnswer"
        if (StoragePolicy.isEphemeral(probe)) return false
        if (StoragePolicy.decide(StoreKind.KNOWLEDGE, probe) != StoreDecision.STORE) return false
        val lib = StoragePolicy.classifyKnowledge(probe) ?: return false
        if (rt.knowledge.exists(lib, title)) return false
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") {
            rt.knowledge.upsertDistilled(
                library = lib,
                title = title,
                content = cleanAnswer,
                stage = KnowledgeStage.L2,
                subTags = listOf("自动网补"),
                tags = listOf("OmniNetAutoSync"),
                source = source.ifBlank { "OmniNetAutoSync" }.take(200),
                verified = false,
                authorityChecked = false
            )
        }.getOrDefault(false)
        if (ok) {
            appendReport(
                OmniSyncReport(
                    at = System.currentTimeMillis(), knowledgeSaved = 1, careersSaved = 0,
                    skillsFetched = 0, skillsSaved = 0, iconsLearned = 0,
                    details = listOf("七库自动网补：【${lib.label}】$title"), ok = true
                )
            )
        }
        return ok
    }

    /** 由公开行业规范/四阶求知答案生成标准 5 步职业 SOP（纯函数，可单测）。 */
    fun buildCareerSop(role: String, answer: String): String {
        val r = role.trim().ifBlank { "岗位" }
        val digest = answer.trim().replace(Regex("\\s+"), " ").take(180).ifBlank { "公开行业规范与通用岗位要求" }
        return listOf(
            "1. 目标对齐：明确 $r 的交付物、验收标准、时限与责任人，确认边界与风险。",
            "2. 信息收集：收集业务背景、上下游依赖与公开行业规范，核对关键数据与合规要求。",
            "3. 方案制定：拆解任务清单与优先级，参考规范要点「$digest」，形成可执行方案与检查表。",
            "4. 执行落地：按检查表逐项推进、记录过程与异常，关键节点同步干系人并保留台账。",
            "5. 复盘验收：对照交付物与指标做验收，沉淀问题与改进项并回写模板供下次复用。"
        ).joinToString("\n")
    }

    private fun escJson(s: String): String = s
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "")

    /** 生成可被 ActionChainExecutor/SystemMirror.parseSteps 解析的职业卡动作链 JSON。 */
    fun buildCareerSteps(role: String, goal: String, sop: String): String {
        val steps = sop.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(5)
        val list = if (steps.isEmpty()) listOf("1. 明确目标与验收标准", "2. 执行并记录结果", "3. 复盘验收") else steps
        return list.joinToString(prefix = "[", postfix = "]") { s ->
            """{"type":"CHAT","target":"${escJson(role.take(40))}","value":"${escJson(s.take(180))}","x":0,"y":0,"duration":0,"expect":""}"""
        }
    }

    /** 将公开行业答案生成职业卡并写入加密用户库（career_custom），返回持久化后的卡片。 */
    fun saveCareerFromAnswer(
        role: String,
        industry: String,
        answer: String,
        source: String = "OmniNetAutoSync",
        question: String = "",
        runtime: ShadowRuntime? = null
    ): CareerCard? {
        if (!CapabilityGuard.isOn("career_sop")) return null
        val rt = runtime ?: return null
        val r = role.trim().ifBlank { "综合岗位" }.take(60)
        val ind = industry.trim().ifBlank { "通用行业" }
        val sop = buildCareerSop(r, answer)
        val probe = "$r\n$ind\n$sop"
        if (StoragePolicy.isEphemeral(probe)) return null
        if (StoragePolicy.decide(StoreKind.CAREER, probe) != StoreDecision.STORE) return null
        val goal = "按 $r 标准 SOP 完成岗位交付并验收"
        val card = CareerCard(
            id = 0L,
            kind = "custom",
            name = r,
            industry = ind,
            position = r,
            scenario = "全网自动网补 SOP",
            goal = goal,
            keywords = listOf(r, ind, "SOP", "自动网补"),
            sop = sop,
            script = question.take(200),
            steps = buildCareerSteps(r, goal, sop),
            source = source.ifBlank { "OmniNetAutoSync" }
        )
        val rowId = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") { rt.careers.saveCustom(card) }.getOrDefault(-1L)
        if (rowId <= 0L) return null
        appendReport(
            OmniSyncReport(
                at = System.currentTimeMillis(), knowledgeSaved = 0, careersSaved = 1,
                skillsFetched = 0, skillsSaved = 0, iconsLearned = 0,
                details = listOf("职业卡自动网补：$r（5 步 SOP 已入加密库）"), ok = true
            )
        )
        return card.copy(id = -rowId)
    }

    /** 新岗位/新行业：真实走四阶求知抓取公开资料，再提纯成标准 5 步 SOP 入库。 */
    suspend fun syncCareerFromWeb(
        role: String,
        industry: String = "通用行业",
        runtime: ShadowRuntime? = null
    ): CareerCard? {
        if (!enabled(runtime)) return null
        val question = "$role 岗位职责 标准工作流程 SOP 行业规范 $industry"
        val quest = runQuest(question, runtime) ?: return null
        if (!quest.ok || quest.finalAnswer.isBlank()) return null
        return saveCareerFromAnswer(role, industry, quest.finalAnswer, "four-stage:$question", question, runtime)
    }

    /** 静态安全排毒：SkillScanner 拦截删库/反弹 shell/窃取密钥等高危技能，仅放行安全条。 */
    fun sanitizeSkills(items: List<FetchedSkill>): List<FetchedSkill> = items.filter { item ->
        val verdict = SkillScanner.scan(item.name, item.summary, item.body)
        !verdict.blocked
    }

    fun rejectedCount(items: List<FetchedSkill>): Int =
        items.count { SkillScanner.scan(it.name, it.summary, it.body).blocked }

    /** 技能卡 & 造物脚本自动网补：GitHub/ClawSkills/MCP Registry → 安全排毒 → 热挂载进 skilldex。 */
    suspend fun syncSkills(
        query: String,
        limit: Int = 6,
        runtime: ShadowRuntime? = null
    ): SkillSyncOutcome {
        if (!enabled(runtime)) return SkillSyncOutcome(0, 0, 0, 0, "全网技能库能力卡关闭或私有模式开启")
        val rt = runtime ?: return SkillSyncOutcome(0, 0, 0, 0, "运行时未就绪")
        if (!rt.ready) return SkillSyncOutcome(0, 0, 0, 0, "装配未就绪")
        val fetched = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") { SkillWebFetcher.fetch(query, limit).getOrNull() }.getOrNull()
            ?: emptyList()
        if (fetched.isEmpty()) {
            return SkillSyncOutcome(0, 0, 0, 0, "联网检索为空（网络不可达或站点受限）")
        }
        val safe = sanitizeSkills(fetched)
        val rejected = fetched.size - safe.size
        val saved = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") { rt.dex.importWeb(safe) }.getOrDefault(0)
        val note = "抓取 ${fetched.size} 条，排毒拦截 $rejected 条，入库 $saved 张"
        appendReport(
            OmniSyncReport(
                at = System.currentTimeMillis(), knowledgeSaved = 0, careersSaved = 0,
                skillsFetched = fetched.size, skillsSaved = saved, iconsLearned = 0,
                details = listOf("技能卡自动网补：$note"), ok = saved > 0
            )
        )
        return SkillSyncOutcome(fetched.size, safe.size, saved, rejected, note)
    }

    /** 遇到未识别无字图标：自动采集几何轮廓并存入本地进化库。 */
    fun learnIcon(bitmap: Bitmap, name: String = "", runtime: ShadowRuntime? = null): Boolean {
        if (!CapabilityGuard.isOn("icon_fingerprint")) return false
        val fp = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") { IconGeometryFingerprint.extractBitmap(bitmap) }.getOrNull() ?: return false
        if (fp.name == "空白") return false
        val label = name.ifBlank { "进化图标-${System.currentTimeMillis() % 100000}" }
        val stored = fp.copy(id = 100_000 + IconGeometryFingerprint.learnedCount() + 1, name = label)
        if (!IconGeometryFingerprint.registerLearned(stored)) return false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") {
            if (runtime != null && runtime.ready) {
                val cv = android.content.ContentValues().apply {
                    put("name", label)
                    put("aspect", stored.aspect)
                    put("corners", stored.corners)
                    put("symmetry", stored.symmetry)
                    put("holes", stored.holes)
                    put("edge_density", stored.edgeDensity)
                    put("center_fill", stored.centerFill)
                    put("created_at", System.currentTimeMillis())
                }
                runtime.db.insert("evolution_icons", cv)
            }
        }
        appendReport(
            OmniSyncReport(
                at = System.currentTimeMillis(), knowledgeSaved = 0, careersSaved = 0,
                skillsFetched = 0, skillsSaved = 0, iconsLearned = 1,
                details = listOf("无字图标自动进化：$label"), ok = true
            )
        )
        return true
    }

    fun observeUnknownIcon(bitmap: Bitmap, bestDistance: Float, runtime: ShadowRuntime? = null): Boolean {
        if (bestDistance < 0.12f) return false
        return learnIcon(bitmap, runtime = runtime)
    }

    /** 启动时把加密进化库里的无字图标原型加载进匹配库。 */
    fun loadEvolution(runtime: ShadowRuntime? = null): Int {
        val rt = runtime ?: return 0
        if (!rt.ready) return 0
        val rows = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") {
            rt.db.rows("SELECT * FROM evolution_icons ORDER BY id ASC LIMIT 300")
        }.getOrDefault(emptyList())
        var n = 0
        for (r in rows) {
            val fp = com.shadow.allthings.vision.IconFingerprint(
                id = 100_000 + n + 1,
                name = r.str("name"),
                aspect = r.double("aspect").toFloat(),
                corners = r.int("corners"),
                symmetry = r.int("symmetry"),
                holes = r.int("holes"),
                edgeDensity = r.double("edge_density").toFloat(),
                centerFill = r.double("center_fill").toFloat()
            )
            if (IconGeometryFingerprint.registerLearned(fp)) n++
        }
        return n
    }

    suspend fun runQuest(question: String, runtime: ShadowRuntime? = null): QuestResult? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") {
        val engine = FourStageQuest(
            browserBridge = { q, ctx -> BrowserAiSession.ask(q, ctx) },
            fetcher = { url -> FourStageQuest.httpGet(url) },
            router = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") {
                if (runtime != null && runtime.ready) runtime.searchRouter else null
            }.getOrNull()
        )
        val result = engine.run(question)
        // v2.0：四阶答案先进入候选池，多源/权威验证后才晋升，绝不直接污染主知识库
        if (result.ok && result.finalAnswer.isNotBlank()) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") {
                if (runtime != null && runtime.ready) {
                    val sources = result.stages.mapNotNull { it.sourceUrl.takeIf { u -> u.startsWith("http") } }.distinct()
                    val c = runtime.promotion.addCandidate(
                        question, result.finalAnswer.take(1600), sources, engine = "FourStageQuest"
                    )
                    runtime.promotion.promoteBySources(c.id)
                }
            }
        }
        result
    }.getOrNull()

    /** 后台全量自动补给（节流）：技能卡/脚本拉新 + 图标与界面进化库重载。 */
    suspend fun maybeAutoSync(
        now: Long = System.currentTimeMillis(),
        force: Boolean = false,
        runtime: ShadowRuntime? = null
    ): OmniSyncReport? {
        if (!force && now - lastAutoSyncAt < THROTTLE_MS) return null
        if (!enabled(runtime) || runtime == null || !runtime.ready) return null
        val online = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OmniNetAutoSync") { runtime.network.isOnline() }.getOrDefault(false)
        if (!online) return null
        lastAutoSyncAt = now
        val loadedIcons = loadEvolution(runtime)
        val skill = syncSkills("自动化 工作流 工具", 5, runtime)
        val details = ArrayList<String>()
        details.add("进化库图标重载 $loadedIcons 个")
        details.add("技能卡：${skill.note}")
        val report = OmniSyncReport(
            at = now, knowledgeSaved = 0, careersSaved = 0,
            skillsFetched = skill.fetched, skillsSaved = skill.saved,
            iconsLearned = loadedIcons, details = details,
            ok = skill.saved > 0 || loadedIcons >= 0
        )
        appendReport(report)
        return report
    }

    private fun appendReport(report: OmniSyncReport) {
        lastReport = report
        synchronized(history) {
            history.add(report)
            while (history.size > 20) history.removeAt(0)
        }
    }
}
