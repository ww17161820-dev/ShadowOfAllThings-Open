package com.shadow.allthings.ui.controllers

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.diagnostics.TraceLog
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.DexEntry
import com.shadow.allthings.data.DexStats
import com.shadow.allthings.data.MistakeEntry
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.data.ToolEntry
import com.shadow.allthings.data.WorkflowEntry
import com.shadow.allthings.game.GamePlanParser
import com.shadow.allthings.game.GameRunner
import com.shadow.allthings.privilege.PrivilegeChannel
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.ui.arsenalHatCatalog
import com.shadow.allthings.ui.arsenalHatKinds
import com.shadow.allthings.ui.toArsenalUi
import com.shadow.allthings.vision.VisionFrame
import com.shadow.allthings.vision.VisionHub
import com.shadow.allthings.workflow.TriggerSpec
import com.shadow.feature.arsenal.ArsenalActions
import com.shadow.feature.arsenal.ArsenalHubUi
import com.shadow.feature.arsenal.ArsenalUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 批次 E：按 feature 边界拆 ShadowViewModel —— 军械库（Arsenal）页专属状态控制器。
 *
 * 拥有军械库 12 个页签的全部读取状态（技能卡 / 错题 / 工具 / 工作流 / 审计 / 行业对标 /
 * 行业卡 / 演示造卡 / 工具箱与特权 / 全网技能库 / 职业卡 / 五客 / 游戏挂机 / 真视觉 / 模板）
 * 与全部引擎交互；实现 `ArsenalActions`（页面事件上行契约）。
 *
 * - 页面只读 [uiState] 产出的不可变 `ArsenalUiState`（由 app 侧投影映射生成）；
 * - 跨页能力（对话下发、hub 计数回写、安全闸门、审计留痕、权限刷新、演示合成）通过回调注入，
 *   不反向引用 ViewModel；
 * - 模块依赖方向：本类位于 app 层，可使用 app 引擎与 :feature:arsenal 的只读契约。
 */
class ArsenalPageController(
    private val scope: CoroutineScope,
    private val runtime: () -> com.shadow.allthings.core.ShadowRuntime,
    private val app: () -> android.app.Application,
    private val onShadow: (String) -> Unit,
    private val onBusy: (String?) -> Unit,
    private val onHubCounts: () -> Unit,
    private val onRefreshEvolution: () -> Unit,
    private val onAuditAndRefresh: (category: String, action: String, detail: String) -> Unit,
    private val onReceipt: (action: String, detail: String) -> Unit,
    private val onGate: (
        com.shadow.allthings.runtime.ExecutionGateway.Source,
        String,
        String,
        String?
    ) -> Boolean,
    private val onRunInSubject: (String) -> Unit,
    private val onInputToSubject: (input: String, shadow: String) -> Unit,
    private val onPermissionRefresh: () -> Unit,
    private val onDemoMacroStart: () -> Unit,
    private val onDemoMacroCancel: () -> Unit,
    private val onPersistDemo: (com.shadow.allthings.automation.SkillRecorder.Draft) -> String?
) : ArsenalActions {

    // ---------- 技能卡 / 错题 / 工具 / 工作流 / 审计 ----------
    var skills by mutableStateOf<List<SkillCard>>(emptyList())
        private set
    var mistakes by mutableStateOf<List<MistakeEntry>>(emptyList())
        private set
    var tools by mutableStateOf<List<ToolEntry>>(emptyList())
        private set
    var workflows by mutableStateOf<List<WorkflowEntry>>(emptyList())
        private set
    var audits by mutableStateOf<List<com.shadow.allthings.data.AuditEntry>>(emptyList())
        private set

    // ---------- 行业对标 / 行业卡 ----------
    var industryAuditResult by mutableStateOf("")
        private set
    var industryAuditRunning by mutableStateOf(false)
        private set
    var industryCards by mutableStateOf<List<com.shadow.allthings.data.IndustryCardRepository.Card>>(emptyList())
        private set
    var industryCardsLoaded by mutableStateOf(false)
        private set
    var industryCardReceipt by mutableStateOf("")
        private set
    var industryCardRunning by mutableStateOf(false)
        private set
    var industryCardAuditResult by mutableStateOf("")
        private set
    var industryCardAuditRunning by mutableStateOf(false)
        private set

    // ---------- 工具执行结果 / 页签 ----------
    var toolResult by mutableStateOf<String?>(null)
        private set
    /** 按工具 id 隔离输出，避免一个工具的结果串到所有工具卡下面。 */
    var toolResults by mutableStateOf<Map<Long, String>>(emptyMap())
        private set
    var arsenalTab by mutableStateOf(0)
        private set

    // ---------- 职业卡 ----------
    var careerQuery by mutableStateOf("")
        private set
    var careerKind by mutableStateOf<String?>(null)
        private set
    var careerResults by mutableStateOf<List<com.shadow.allthings.data.CareerCard>>(emptyList())
        private set
    var careerKinds by mutableStateOf<List<Pair<String, Int>>>(emptyList())
        private set
    var careerIndustries by mutableStateOf<List<Pair<String, Int>>>(emptyList())
        private set
    var careerTotal by mutableIntStateOf(0)
        private set
    var careerSuggestion by mutableStateOf("")
        private set
    var careerMs by mutableLongStateOf(0L)
        private set
    var careerBusy by mutableStateOf(false)
        private set

    // ---------- 全网技能库 ----------
    var dexQuery by mutableStateOf("")
        private set
    var dexDomain by mutableStateOf<String?>(null)
        private set
    var dexResults by mutableStateOf<List<DexEntry>>(emptyList())
        private set
    var dexDomains by mutableStateOf<List<Pair<String, Int>>>(emptyList())
        private set
    var dexStats by mutableStateOf(DexStats())
        private set
    var dexDetail by mutableStateOf<DexEntry?>(null)
        private set
    var dexMs by mutableLongStateOf(0L)
        private set
    var dexProgress by mutableFloatStateOf(0f)
        private set

    val dexReady: Boolean get() = dexStats.total > 0
    private var dexSearchSeq = 0L

    // ---------- 真视觉 / 图标模板 ----------
    var visionReady by mutableStateOf(false)
        private set
    var visionBusy by mutableStateOf(false)
        private set
    var visionError by mutableStateOf<String?>(null)
        private set
    var visionFrame by mutableStateOf<VisionFrame?>(null)
        private set
    var visionBitmap by mutableStateOf<Bitmap?>(null)
        private set
    var visionQuery by mutableStateOf("")
        private set

    var templates by mutableStateOf<List<com.shadow.allthings.vision.TemplateStore.Template>>(emptyList())
        private set
    var templateHits by mutableStateOf<List<com.shadow.allthings.vision.TemplateMatcher.Hit>>(emptyList())
        private set
    var templateMatchName by mutableStateOf("")
        private set
    var templateStatus by mutableStateOf("")
        private set

    // ---------- 状态机挂机 ----------
    var gamePlanText by mutableStateOf(com.shadow.allthings.game.DEFAULT_GAME_PLAN_SAMPLE)
        private set
    var gameGoalScene by mutableStateOf("")
        private set
    var gameMaxRounds by mutableIntStateOf(80)
        private set
    var gameRunning by mutableStateOf(false)
        private set
    var gameRound by mutableIntStateOf(0)
        private set
    var gameScene by mutableStateOf("未识别")
        private set
    var gameLog by mutableStateOf<List<String>>(emptyList())
        private set
    private var gameJob: kotlinx.coroutines.Job? = null

    // ---------- 五客 ----------
    var hatKind by mutableStateOf(com.shadow.allthings.security.HatKind.WHITE)
        private set
    var hatTarget by mutableStateOf("")
        private set
    var hatAction by mutableStateOf("")
        private set
    var hatScopeNote by mutableStateOf("")
        private set
    var hatMinutesText by mutableStateOf("30")
        private set
    var hatDrill by mutableStateOf(false)
        private set
    var hatConsent by mutableStateOf(true)
        private set
    var hatBusy by mutableStateOf(false)
        private set
    var hatGateHint by mutableStateOf("闸门：填写目标与授权范围后可执行")
        private set
    var hatOutcomes by mutableStateOf<List<com.shadow.allthings.security.HatOutcome>>(emptyList())
        private set

    // ---------- 工具箱 / 特权通道 ----------
    val shadowTools: List<ShadowTool> get() = ToolRegistry.tools
    var toolArg by mutableStateOf("")
        private set
    var toolOutput by mutableStateOf("")
        private set
    var toolRunning by mutableStateOf(false)
        private set
    var privilege by mutableStateOf(PrivilegeChannel.Status())
        private set

    // ---------- 演示造卡 ----------
    var recordingDemo by mutableStateOf(false)
        private set
    var recordedSteps by mutableIntStateOf(0)
        private set

    // ---------- 跨页刷新入口（由 ViewModel 生命周期调用） ----------

    /** 重新读取武器库全部列表（技能卡 / 错题 / 工具 / 工作流 / 审计），并回写进化与 hub 计数。 */
    fun refreshArsenal() {
        if (!runtime().ready) return
        skills = runtime().memory.skills()
        mistakes = runtime().memory.mistakes()
        tools = runtime().memory.tools()
        workflows = runtime().workflows.all()
        audits = runtime().memory.audits(60)
        onRefreshEvolution()
        onHubCounts()
    }

    /** 自检后刷新审计列表。 */
    fun reloadAudits() {
        audits = runtime().memory.audits(60)
    }

    /** 权限面板刷新后同步视觉授权态。 */
    fun syncVisionReady() {
        visionReady = VisionHub.isCaptureReady()
    }

    /** 设置/授权刷新后同步视觉授权态与最新一帧。 */
    fun syncVisionState() {
        visionReady = VisionHub.isCaptureReady()
        visionFrame = VisionHub.latestFrame
        visionBitmap = VisionHub.latestBitmap
    }

    /** 自主探索固化成技能卡后刷新技能列表。 */
    fun reloadSkills() {
        skills = runtime().memory.skills()
    }

    /** 全网技能库异步检索进度回写。 */
    fun onDexProgress(value: Float) {
        dexProgress = value
    }

    // ---------- 页面唯一不可变投影 ----------

    /** 12 个页签的读取状态投影为 :feature:arsenal 的只读模型；hub 计数由 app 侧注入。 */
    fun uiState(hub: GlobalUiStateHub.State): ArsenalUiState = ArsenalUiState(
        arsenalTab = arsenalTab,
        skills = skills.map { it.toArsenalUi() },
        mistakes = mistakes.map { it.toArsenalUi() },
        tools = tools.map { it.toArsenalUi() },
        workflows = workflows.map { it.toArsenalUi() },
        audits = audits.map { it.toArsenalUi() },
        industryAuditResult = industryAuditResult,
        industryAuditRunning = industryAuditRunning,
        industryCards = industryCards.map { it.toArsenalUi() },
        industryCardReceipt = industryCardReceipt,
        industryCardRunning = industryCardRunning,
        industryCardAuditResult = industryCardAuditResult,
        industryCardAuditRunning = industryCardAuditRunning,
        recordingDemo = recordingDemo,
        recordedSteps = recordedSteps,
        toolResults = toolResults,
        toolArg = toolArg,
        toolOutput = toolOutput,
        shadowTools = shadowTools.map { it.toArsenalUi() },
        privilege = privilege.toArsenalUi(),
        dexQuery = dexQuery,
        dexResults = dexResults.map { it.toArsenalUi() },
        dexDomains = dexDomains,
        dexDomain = dexDomain,
        dexProgress = dexProgress,
        dexMs = dexMs,
        dexDetail = dexDetail?.toArsenalUi(),
        dexStats = dexStats.toArsenalUi(),
        careerQuery = careerQuery,
        careerResults = careerResults.map { it.toArsenalUi() },
        careerKind = careerKind,
        careerKinds = careerKinds,
        careerIndustries = careerIndustries,
        careerSuggestion = careerSuggestion,
        careerMs = careerMs,
        careerBusy = careerBusy,
        hatKinds = arsenalHatKinds(),
        hatCatalog = arsenalHatCatalog(),
        hatKindKey = hatKind.key,
        hatTarget = hatTarget,
        hatAction = hatAction,
        hatScopeNote = hatScopeNote,
        hatMinutesText = hatMinutesText,
        hatDrill = hatDrill,
        hatConsent = hatConsent,
        hatOutcomes = hatOutcomes.map { it.toArsenalUi() },
        hatBusy = hatBusy,
        hatGateHint = hatGateHint,
        gameMaxRounds = gameMaxRounds,
        gamePlanText = gamePlanText,
        gameGoalScene = gameGoalScene,
        gameRunning = gameRunning,
        gameScene = gameScene,
        gameRound = gameRound,
        gameLog = gameLog,
        visionReady = visionReady,
        visionBusy = visionBusy,
        visionError = visionError,
        visionBitmap = visionBitmap,
        visionFrame = visionFrame?.toArsenalUi(),
        visionQuery = visionQuery,
        templates = templates.map { it.toArsenalUi() },
        templateHits = templateHits.map { it.toArsenalUi() },
        templateStatus = templateStatus,
        templateMatchName = templateMatchName,
        scriptTemplateNames = com.shadow.allthings.script.ScriptSynthesizer.templateNames,
        hub = ArsenalHubUi(
            presetSkills = hub.presetSkills,
            careerCount = hub.careerCount
        )
    )

    fun hatNeedsAdmin(): Boolean =
        hatKind.risk == com.shadow.allthings.security.HatRisk.HIGH ||
            hatKind.risk == com.shadow.allthings.security.HatRisk.CRITICAL

    fun buildHatRequest(): com.shadow.allthings.security.HatRequest {
        val now = System.currentTimeMillis()
        val minutes = hatMinutesText.trim().toLongOrNull()?.coerceIn(1, 720) ?: 30
        val target = hatTarget.trim()
        return com.shadow.allthings.security.HatRequest(
            kind = hatKind,
            target = target,
            action = hatAction.trim(),
            scope = if (target.isBlank()) null else com.shadow.allthings.security.AuthorizationScope(
                target = target,
                issuedBy = "本机管理员",
                issuedAt = now,
                expiresAt = now + minutes * 60_000,
                writtenConsent = hatConsent,
                note = hatScopeNote.trim()
            ),
            drill = hatDrill
        )
    }

    override fun runHat(adminConfirmed: Boolean) {
        if (!runtime().ready || hatBusy) return
        val request = buildHatRequest()
        val now = System.currentTimeMillis()
        val gate = com.shadow.allthings.security.FiveHats.preflight(request, now)
        hatGateHint = "闸门：${gate.reason}"
        if (!gate.allowed) {
            onShadow("五客·${hatKind.label} 已阻断：${gate.reason}")
            return
        }
        if (gate.requiresAdmin && !adminConfirmed) {
            onShadow("五客·${hatKind.label}：高危动作需要管理员指纹或密码确认。")
            return
        }
        hatBusy = true
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                com.shadow.allthings.security.FiveHats.execute(
                    request = request,
                    now = now,
                    adminConfirmed = adminConfirmed,
                    executor = { req -> com.shadow.allthings.security.HatExecutor.execute(app(), req) },
                    verifier = { req, res -> com.shadow.allthings.security.HatExecutor.verify(app(), req, res) },
                    audit = { stage, detail -> runtime().memory.audit("five_hats", stage, detail) }
                )
            }
            hatBusy = false
            hatOutcomes = (listOf(outcome) + hatOutcomes).take(20)
            com.shadow.allthings.bus.NerveBus.emit(
                com.shadow.allthings.bus.NerveBus.Kind.ACTION,
                "FiveHats",
                "${hatKind.label}｜${outcome.status}｜${outcome.detail.take(80)}"
            )
            onShadow("五客·${hatKind.label} → ${outcome.status}｜${outcome.detail}")
            refreshArsenal()
        }
    }

    override fun refreshCareers() {
        if (!runtime().ready) return
        careerBusy = true
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val recall = runtime().careers.recall(careerQuery, careerKind, null, 80)
                    val kinds = runtime().careers.kinds()
                    val inds = runtime().careers.industries()
                    val total = runtime().careers.total()
                    Triple(recall.cards, kinds, inds) to (total to recall.suggestionLine)
                }.getOrNull()
            }
            snapshot?.let { (data, extra) ->
                careerResults = data.first
                careerKinds = data.second
                careerIndustries = data.third
                careerTotal = extra.first
                careerSuggestion = extra.second
            }
            careerBusy = false
            // 职业卡检索/筛选后同步权威源（职业卡总数口径唯一）
            onHubCounts()
        }
    }

    override fun onCareerQuery(text: String) {
        careerQuery = text
        refreshCareers()
    }

    override fun pickCareerKind(kind: String?) {
        careerKind = if (careerKind == kind) null else kind
        refreshCareers()
    }

    fun playCareerCard(card: com.shadow.allthings.data.CareerCard) {
        if (!runtime().ready) return
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("career_sop")) {
            onShadow("职业卡能力卡已关闭（CapabilityGuard: career_sop）")
            return
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            runtime().crossAppMemory.remember(
                "career-${card.id}", "职业卡", card.kind, card.name.take(80)
            )
        }
        onRunInSubject("执行职业卡 ${card.name}")
    }

fun askCareerCardFor(card: com.shadow.allthings.data.CareerCard) {
        onInputToSubject(
            "请按职业卡「${card.name}」的 SOP，帮我分析当前任务并给出执行步骤",
            "已把职业卡「${card.name}」带入对话，直接发送即可继续提问。"
        )
    }

    fun refreshDex() {
        if (!runtime().ready) return
        val query = dexQuery
        val domain = dexDomain
        val seq = ++dexSearchSeq
        scope.launch {
            // 防止逐字输入时主线程被 9581 项技能检索阻塞（真机曾触发 ANR）
            delay(120)
            if (seq != dexSearchSeq) return@launch
            val snapshot = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val stats = runtime().dex.stats()
                    val domains = runtime().dex.domains()
                    val results = runtime().dex.search(query, domain, 60)
                    Triple(stats, domains, results to runtime().dex.lastSearchMs)
                }.getOrNull()
            } ?: return@launch
            if (seq != dexSearchSeq) return@launch
            val (stats, domains, results) = snapshot
            dexStats = stats
            if (dexDomains.isEmpty() || stats.total > 0) dexDomains = domains
            dexResults = results.first
            dexMs = results.second
        }
    }

    override fun onDexQuery(text: String) {
        dexQuery = text
        refreshDex()
    }

    override fun pickDexDomain(domain: String?) {
        dexDomain = domain
        refreshDex()
    }

    fun playDexCard(entry: DexEntry) {
        if (entry.blocked) {
            onShadow(
                "⛔ 技能【${entry.name}】已被 SkillScanner 拦截：" +
                    entry.hits.joinToString("、").ifBlank { "命中高危指令规则" } + "，已禁止执行。"
            )
            return
        }
        if (!runtime().ready) return
        runtime().dex.markUse(entry.id)
        dexDetail = null
        val brief = buildString {
            append("执行技能卡【").append(entry.name).append("】")
            if (entry.desc.isNotBlank()) append("：").append(entry.desc)
            if (entry.body.isNotBlank()) append("\n参考步骤：\n").append(entry.body.take(600))
            append("\n直接动手执行，不要只给方案。")
        }
        onRunInSubject(brief)
    }

    fun forgeDexCardFor(entry: DexEntry) {
        if (!runtime().ready) return
        val forged = com.shadow.allthings.data.SkillForge.forge(entry)
        if (forged == null) {
            onShadow(
                "📄 「${entry.name}」只有操作剧本、没有可自动化的锚点，保留为资料卡；" +
                    "点「立即执行」会交给影子按正文临场执行。"
            )
            return
        }
        saveForged(listOf(forged))
        dexDetail = null
        onShadow(
            "⚒ 已锻造成可执行技能卡：${forged.name}\n动作链：" +
                ActionCodec.describe(forged.steps)
        )
    }

    override fun forgeDexBatch() {
        if (!runtime().ready) return
        val forged = com.shadow.allthings.data.SkillForge.forgeAll(dexResults, 80)
        if (forged.isEmpty()) {
            onShadow("这批结果里没有可直接固化成动作链的锚点，已全部保留为资料卡。")
            return
        }
        saveForged(forged)
        onShadow(
            "⚒ 本页锻造完成：新增/更新 ${forged.size} 张可执行技能卡（共检索 ${dexResults.size} 条，" +
                "其余保留为资料卡）。"
        )
    }

    override fun forgeDexDomainPack() {
        val domain = dexDomain ?: run {
            onShadow("先在领域条里选一个领域，再锻造该领域的母版卡。")
            return
        }
        val pack = com.shadow.allthings.data.SkillForge.domainPack(domain)
        saveForged(pack)
        onShadow("⚒ 已生成「$domain」领域母版卡 ${pack.size} 张：读屏提取 + 领域检索。")
    }

    private fun saveForged(list: List<com.shadow.allthings.data.SkillForge.Forged>) {
        for (f in list) {
            runtime().memory.saveSkill(
                name = f.name,
                goal = f.goal,
                keywords = f.keywords,
                steps = ActionCodec.encode(f.steps),
                successCount = 0,
                failCount = 0,
                avgMs = 0
            )
            runtime().memory.audit("skill", "锻造技能卡 ${f.name}", "来源：全网技能库")
        }
        refreshArsenal()
    }

    fun showDexDetailFor(entry: DexEntry) {
        dexDetail = entry
    }

    override fun clearDexDetail() {
        dexDetail = null
    }

    fun refreshPrivilege() {
        privilege = PrivilegeChannel.refresh()
    }

    override fun togglePrivilege(enabled: Boolean) {
        PrivilegeChannel.setEnabled(app(), enabled)
        if (enabled) PrivilegeChannel.requestShizukuPermission()
        refreshPrivilege()
    }

    fun playShadowTool(tool: ShadowTool) {
        scope.launch {
            toolRunning = true
            toolOutput = "执行中…"
            toolOutput = withContext(com.shadow.allthings.core.HeavyWork.dispatcher) {
                ToolRegistry.execute(tool, runtime(), toolArg.trim())
            }
            toolRunning = false
            onReceipt("工具 #${tool.id} ${tool.name}", toolOutput)
            refreshPrivilege()
        }
    }

    fun reinstallSeedSkills() {
        if (!runtime().ready) return
        scope.launch {
            onBusy("注入预置技能包…")
            val added = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    com.shadow.allthings.data.SeedSkills.install(
                        runtime().memory, runtime().workflows, runtime().settings, force = true
                    )
                }.getOrDefault(0)
            }
            onBusy(null)
            refreshArsenal()
            onShadow(
                "🧩 预置技能包已注入 $added 项：技能卡 ${skills.size} 张 · 工作流 ${workflows.size} 条 · 工具 ${tools.size} 个。"
            )
        }
    }

    fun saveTool(name: String, runtime: String, code: String, description: String) {
        runAndSaveTool(name, runtime, code, description)
    }

    override fun runAndSaveTool(name: String, runtime: String, code: String, description: String) {
        if (name.isBlank() || code.isBlank()) return
        if (!onGate(com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL, "tool", code, runtime)) return
        scope.launch {
            onBusy("运行并验证工具…")
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { runtime().sandbox.run(code, runtime) }.getOrNull()
            }
            onBusy(null)
            if (result != null && result.ok) {
                runtime().memory.saveTool(name.trim(), runtime, code, description.trim())
                runtime().memory.audit("tool", "验证并沉淀工具 $name", runtime)
                refreshArsenal()
                toolResult = result.display()
                onShadow("✅ 工具「${name.trim()}」运行通过并已沉淀：\n${result.display().take(300)}")
            } else {
                val reason = result?.display() ?: "执行异常"
                onShadow("❌ 工具「${name.trim()}」未保存：运行未通过\n$reason")
            }
        }
    }

    fun playTool(tool: ToolEntry) {
        if (!onGate(com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL, "tool", tool.code, tool.runtime)) return
        scope.launch {
            toolResult = "执行中…"
            toolResults = toolResults + (tool.id to "执行中…")
            val result = withContext(Dispatchers.IO) { runtime().sandbox.run(tool.code, tool.runtime) }
            runtime().memory.incrementToolRuns(tool.id)
            toolResult = result.display()
            toolResults = toolResults + (tool.id to result.display())
            refreshArsenal()
        }
    }


    override fun deleteTool(id: Long) {
        runtime().memory.deleteTool(id)
        refreshArsenal()
    }

    override fun createWorkflow(time: String, goal: String, daily: Boolean, condition: String) {
        createWorkflowInternal(time, goal, daily, condition, null)
    }

    fun createWorkflowInternal(
        time: String,
        goal: String,
        daily: Boolean,
        condition: String = "",
        onceAt: Long? = null
    ): Boolean {
        if (!runtime().ready) return false
        val steps = listOf(ActionStep(ActionType.CHAT, target = goal))
        val base = if (daily) {
            "daily:$time"
        } else {
            val epoch = onceAt ?: com.shadow.allthings.runtime.UnifiedScheduler.nextTrigger("daily:$time", System.currentTimeMillis())
            if (epoch == null) {
                onShadow("❌ 时间格式无法解析，未创建定时任务：$time")
                return false
            }
            "once:$epoch"
        }
        val extra = condition.trim().trimStart('|')
        val trigger = if (extra.isBlank()) base else "$base|$extra"
        val spec = TriggerSpec.parse(trigger)
        val name = (if (daily) "每日 " else "定时 ") + "$time · " + goal.take(10)
        runtime().workflows.save(name, trigger, com.shadow.allthings.automation.ActionCodec.encode(steps))
        refreshArsenal()
        runtime().alarms.rescheduleAll(runtime().workflows.all())
        onShadow("🕗 已建立工作流「$name」：${spec.summary()}；断网自动入队。")
        return true
    }

    fun toggleWorkflowEntry(entry: WorkflowEntry, enabled: Boolean) {
        runtime().workflows.setEnabled(entry.id, enabled)
        if (enabled) runtime().alarms.schedule(entry) else runtime().alarms.cancel(entry.id)
        refreshArsenal()
    }

    fun runWorkflowEntryNow(entry: WorkflowEntry) {
        scope.launch {
            onBusy("执行工作流…")
            val outcome = withContext(Dispatchers.IO) { runtime().engine.runWorkflow(entry.id) }
            onBusy(null)
            onShadow(
                (if (outcome.ok) "✅ " else "❌ ") + "工作流「${entry.name}」\n" +
                    outcome.log.joinToString("\n")
            )
            refreshArsenal()
        }
    }

    fun deleteWorkflowEntry(entry: WorkflowEntry) {
        runtime().alarms.cancel(entry.id)
        runtime().workflows.delete(entry.id)
        refreshArsenal()
    }

    fun playSkill(card: SkillCard) {
        scope.launch {
            onBusy("复用技能…")
            val r = withContext(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { runtime().chain.executeSkill(card) }.getOrNull() }
            onBusy(null)
            onShadow(
                when {
                    r == null -> "技能执行异常"
                    r.ok -> "✅ ${r.detail}"
                    else -> "❌ ${r.detail}"
                }
            )
            refreshArsenal()
        }
    }

    override fun deleteSkill(id: Long) {
        runtime().memory.deleteSkill(id)
        refreshArsenal()
    }

override fun authorizeVision() {
        requestVisionPermission(null)
    }

    /** 发起截屏授权：无系统弹窗通道时如实告知，绝不用假画面冒充。 */
    fun requestVisionPermission(launcher: (() -> Unit)?) {
        if (VisionHub.isCaptureReady()) {
            captureVision()
            return
        }
        if (launcher == null) {
            visionError = "当前界面无法发起截屏授权"
            return
        }
        visionError = null
        launcher.invoke()
    }

    fun onVisionAuthorized() {
        visionReady = true
        visionError = null
        scope.launch {
            delay(400)
            captureVision()
        }
        onPermissionRefresh()
    }

    fun onVisionDenied() {
        visionReady = false
        visionError = "你取消了截屏授权"
        onPermissionRefresh()
    }

    override fun captureVision() {
        if (!runtime().ready) return
        scope.launch {
            visionBusy = true
            val frame = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { VisionHub.readScreen() }.getOrNull()
            }
            visionFrame = frame
            visionBitmap = VisionHub.latestBitmap
            visionReady = VisionHub.isCaptureReady()
            visionError = VisionHub.lastError
            visionBusy = false
            if (frame != null) runtime().settings.lastVisionAt = System.currentTimeMillis()
        }
    }

    override fun tapVisionText() {
        tapVisionTextInternal(null)
    }

    override fun tapVisionText(text: String) {
        tapVisionTextInternal(text)
    }

    private fun tapVisionTextInternal(textOverride: String?) {
        val query = (textOverride ?: visionQuery).trim()
        if (query.isBlank()) {
            visionError = "先输入要点击的画面文字"
            return
        }
        scope.launch {
            visionBusy = true
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { VisionHub.tapText(query) }.getOrNull()
            }
            visionBusy = false
            onShadow(
                if (result?.ok == true) "🤖 ${result.detail}"
                else "❌ ${result?.detail ?: "看屏点击失败"}"
            )
            delay(280)
            captureVision()
        }
    }

    override fun stopVision() {
        com.shadow.allthings.vision.ScreenCaptureService.stop(app())
        VisionHub.reset()
        visionReady = false
        visionFrame = null
        visionBitmap = null
        visionError = null
    }

    fun refreshTemplates() {
        if (!runtime().ready) return
        templates = runtime().templates.list()
    }

    override fun importTemplate(uri: Uri) {
        if (!runtime().ready) return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { runtime().templates.import(uri).getOrThrow() }
            }
            result.onSuccess {
                templateStatus = "已导入图标模板「${it.name}」"
                refreshTemplates()
            }.onFailure {
                templateStatus = "模板导入失败：${it.message}"
            }
        }
    }

    override fun matchTemplate(name: String) {
        if (!runtime().ready) return
        scope.launch {
            templateMatchName = name
            templateStatus = "正在匹配「$name」…"
            val match = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { VisionHub.matchTemplate(name) }.getOrNull()
            }
            templateHits = match?.hits.orEmpty()
            templateStatus = when {
                match == null -> VisionHub.lastError ?: "匹配失败"
                match.hits.isEmpty() -> "画面里没有「$name」，先识别一次屏幕再试"
                else -> "找到 ${match.hits.size} 处，最高匹配度 ${
                    "%.2f".format(match.hits.first().score)
                }"
            }
        }
    }

    override fun tapTemplate(name: String) {
        if (!runtime().ready) return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { VisionHub.tapTemplate(name) }.getOrNull()
            }
            onShadow(
                if (result?.ok == true) "🖼 ${result.detail}"
                else "❌ ${result?.detail ?: "找图点击失败"}"
            )
            delay(260)
            captureVision()
        }
    }

    override fun deleteTemplate(name: String) {
        if (!runtime().ready) return
        runtime().templates.delete(name)
        templateHits = emptyList()
        templateStatus = "已删除模板「$name」"
        refreshTemplates()
    }

    override fun startGame() {
        if (!runtime().ready || gameRunning) return
        val plan = GamePlanParser.parse(gamePlanText, gameGoalScene, gameMaxRounds)
        if (plan.scenes.isEmpty()) {
            onShadow("🧩 计划为空：按「场景=/关键词=/动作=」填写，场景之间用 --- 分隔")
            return
        }
        gameRunning = true
        gameRound = 0
        gameScene = "识别中"
        gameLog = emptyList()
        gameJob = scope.launch {
            val runner = GameRunner(plan, onEvent = { message ->
                scope.launch {
                    gameLog = (gameLog + message).takeLast(80)
                    if (message.contains("场景：")) {
                        gameScene = message.substringAfter("场景：").substringBefore("（").trim()
                    }
                    TraceLog.add("game", message)
                }
            }, runtime = runtime())
            withContext(Dispatchers.IO) { runner.run() }
            gameRunning = false
            TraceLog.add("game", "挂机结束")
        }
    }

    override fun stopGame() {
        gameJob?.cancel()
        gameJob = null
        gameRunning = false
        onShadow("⏹ 已停止挂机")
        TraceLog.add("game", "用户手动停止")
    }

    override fun detectGameSceneNow() {
        if (!runtime().ready) return
        scope.launch {
            val plan = GamePlanParser.parse(gamePlanText, gameGoalScene, gameMaxRounds)
            val frame = withContext(Dispatchers.IO) { VisionHub.readScreen() }
            if (frame == null) {
                gameScene = "截图失败"
                onShadow("❌ ${VisionHub.lastError ?: "识屏失败"}")
                return@launch
            }
            val scene = plan.scenes.firstOrNull { candidate ->
                candidate.keywords.any { frame.contains(it) }
            }
            gameScene = scene?.name ?: "未识别"
            onShadow("🔎 当前场景：${scene?.name ?: "未识别"}（${frame.blocks.size} 个文字块）")
        }
    }

    override fun startDemoRecord() {
        if (!runtime().ready) return
        com.shadow.allthings.automation.SkillRecorder.start()
        onDemoMacroStart()
        recordingDemo = true
        recordedSteps = 0
        onShadow("🔴 演示造卡已开始：切到目标 App 正常操作一遍，回来点「结束造卡」。")
        scope.launch {
            while (recordingDemo) {
                recordedSteps = com.shadow.allthings.automation.SkillRecorder.recordedCount()
                delay(400)
            }
        }
    }

    override fun stopDemoRecord() {
        if (!recordingDemo) return
        recordingDemo = false
        val draft = com.shadow.allthings.automation.SkillRecorder.stop()
        if (draft == null) {
            onDemoMacroCancel()
            onShadow("❌ 没录到有效点击：本应用的点击、无文字无描述的节点都会被剔除。")
            return
        }
        onDemoMacroCancel()
        val stamp = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
            .format(java.util.Date())
        val name = "演示技能 $stamp"
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            runtime().memory.saveSkill(
                name,
                "复现演示操作（${draft.packageName}）",
                draft.anchors.take(6),
                com.shadow.allthings.automation.ActionCodec.encode(draft.steps),
                0, 0, 0
            )
        }.onFailure {
            onShadow("❌ 保存技能卡失败：${it.message}")
            return
        }
        refreshArsenal()
        val synthesized = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            onPersistDemo(draft)
        }.getOrNull()
        onShadow(
            "✅ 造卡完成：$name\n目标 ${draft.packageName} · ${draft.steps.size} 个动作 · " +
                "剔除 ${draft.dropped}/${draft.rawEvents} 次噪声\n锚点：${draft.anchors.take(8).joinToString("、")}" +
                if (synthesized != null) "\n🧬 PBD 多演示合成：已生成/更新技能卡「$synthesized」" else ""
        )
    }

    override fun runIndustryCoverageAudit() {
        if (industryAuditRunning) return
        industryAuditRunning = true
        industryAuditResult = "行业大类覆盖自检运行中…（GB/T 4754 97 大类 + ISIC Rev.4 88 division）"
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.omni.IndustryCoverageAudit.run(runtime().appContext, runtime())
                }
                industryAuditResult = result.message
                onShadow(result.message)
                onAuditAndRefresh("行业对标", "行业大类覆盖自检", result.message)
            } catch (e: Throwable) {
                industryAuditResult = "行业大类覆盖自检异常：${e.message ?: e.javaClass.simpleName}"
                onShadow(industryAuditResult)
            } finally {
                industryAuditRunning = false
            }
        }
    }

    override fun loadIndustryCards() {
        if (industryCardsLoaded) return
        industryCardsLoaded = true
        scope.launch {
            industryCards = withContext(Dispatchers.IO) {
                com.shadow.allthings.data.IndustryCardRepository(runtime().appContext).all()
            }
        }
    }

    fun playIndustryCard(card: com.shadow.allthings.data.IndustryCardRepository.Card) {
        if (industryCardRunning) return
        industryCardRunning = true
        industryCardReceipt = "行业卡 ${card.code} ${card.name} 执行中…"
        scope.launch {
            try {
                val out = com.shadow.allthings.script.PythonRuntime.run(runtime().appContext, card.script, 6000)
                industryCardReceipt = if (out.ok) {
                    "行业卡执行回执 ${card.code} ${card.name}｜${card.title}\n" + out.output.trim().take(600)
                } else {
                    "行业卡执行失败 ${card.code} ${card.name}：${out.error.ifBlank { out.output }.take(300)}"
                }
                onShadow(industryCardReceipt)
                onAuditAndRefresh("行业卡", "${card.code} ${card.name} 一键执行", industryCardReceipt.take(400))
            } catch (e: Throwable) {
                industryCardReceipt = "行业卡执行异常：${e.message ?: e.javaClass.simpleName}"
                onShadow(industryCardReceipt)
            } finally {
                industryCardRunning = false
            }
        }
    }

    override fun runIndustryCardAudit() {
        if (industryCardAuditRunning) return
        industryCardAuditRunning = true
        industryCardAuditResult = "行业卡脚本全量实跑中…（97 张逐张进 Chaquopy 沙箱）"
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.omni.IndustryCardAudit.run(runtime().appContext)
                }
                industryCardAuditResult = result.message
                onShadow(result.message)
                onAuditAndRefresh("行业卡", "97 张行业卡脚本全量实跑", result.message)
            } catch (e: Throwable) {
                industryCardAuditResult = "行业卡脚本全量实跑异常：${e.message ?: e.javaClass.simpleName}"
                onShadow(industryCardAuditResult)
            } finally {
                industryCardAuditRunning = false
            }
        }
    }

    override fun synthesizeScript(goal: String) {        val target = goal.trim()
        if (target.isBlank() || !runtime().ready) return
        val draft = com.shadow.allthings.script.ScriptSynthesizer.compose(target)
        if (draft == null) {
            onShadow(
                "🧩 没有匹配到内置模板（当前支持：${
                    com.shadow.allthings.script.ScriptSynthesizer.templateNames.joinToString("、")
                }）。这条我不会硬编，换个说法或直接写成技能卡动作链。"
            )
            return
        }
        scope.launch {
            onBusy("合成脚本 · ${draft.template}")
            val verdict = ScriptGuard.inspect(draft.code, draft.runtime)
            if (!verdict.allowed) {
                onBusy(null)
                onShadow("⛔ 模板脚本被沙箱闸门拦截：${verdict.reason}")
                return@launch
            }
            if (!onGate(
                    com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL,
                    "template",
                    draft.code,
                    draft.runtime
                )
            ) {
                onBusy(null)
                return@launch
            }
            val run = withContext(Dispatchers.IO) { runtime().sandbox.run(draft.code, draft.runtime) }
            onBusy(null)
            onShadow(
                "🧩 模板合成（${draft.template} · ${draft.runtime}）\n${draft.explanation}\n\n" +
                    draft.code.take(600) + "\n\n—— 执行结果 ——\n" + run.display()
            )
            if (run.ok) {
                runtime().memory.saveTool("模板·${draft.template}", draft.runtime, draft.code, draft.explanation)
                runtime().memory.audit("template", "模板合成脚本", target.take(120))
                refreshArsenal()
            }
        }
    }

    override fun webSearchSkills(query: String) {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("web_skills")) {
            onShadow("全网技能库能力卡已关闭（CapabilityGuard: web_skills）")
            return
        }
        val q = query.trim().ifBlank { "skills" }
        scope.launch {
            onBusy("全网自动补给：$q…")
            val outcome = withContext(Dispatchers.IO) {
                com.shadow.allthings.core.OmniNetAutoSync.syncSkills(q, 6, runtime())
            }
            onBusy(null)
            if (outcome.saved > 0) {
                onShadow("🌐 OmniNetAutoSync 技能/协议补给：${outcome.note}（安全排毒后已热挂载，可在技能库搜索到）。")
                scope.launch(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshDex() } }
            } else {
                onShadow("联网技能补给未入库：${outcome.note}")
            }
        }
    }


    override fun selectArsenalTab(index: Int) {
        arsenalTab = index
    }

    override fun onGameMaxRoundsChange(value: Int) {
        gameMaxRounds = value
    }

    override fun onGamePlanTextChange(value: String) {
        gamePlanText = value
    }

    override fun onGameGoalSceneChange(value: String) {
        gameGoalScene = value
    }

    override fun onVisionQueryChange(value: String) {
        visionQuery = value
    }

    override fun onToolArgChange(value: String) {
        toolArg = value
    }

    fun selectHatKindValue(kind: com.shadow.allthings.security.HatKind) {
        hatKind = kind
    }

    override fun selectHatKind(key: String) {
        com.shadow.allthings.security.HatKind.entries.firstOrNull { it.key == key }?.let { selectHatKindValue(it) }
    }

    override fun onHatTargetChange(value: String) {
        hatTarget = value
    }

    override fun onHatActionChange(value: String) {
        hatAction = value
    }

    override fun onHatScopeNoteChange(value: String) {
        hatScopeNote = value
    }

    override fun onHatMinutesTextChange(value: String) {
        hatMinutesText = value
    }

    override fun onHatDrillChange(value: Boolean) {
        hatDrill = value
    }

    override fun onHatConsentChange(value: Boolean) {
        hatConsent = value
    }

    override fun restoreGamePlanSample() {
        gamePlanText = com.shadow.allthings.game.DEFAULT_GAME_PLAN_SAMPLE
    }

    override fun runSkill(cardId: Long) {
        skills.firstOrNull { it.id == cardId }?.let { playSkill(it) }
    }

    override fun runTool(toolId: Long) {
        tools.firstOrNull { it.id == toolId }?.let { playTool(it) }
    }

    override fun toggleWorkflow(workflowId: Long, enabled: Boolean) {
        workflows.firstOrNull { it.id == workflowId }?.let { toggleWorkflowEntry(it, enabled) }
    }

    override fun runWorkflowNow(workflowId: Long) {
        workflows.firstOrNull { it.id == workflowId }?.let { runWorkflowEntryNow(it) }
    }

    override fun deleteWorkflow(workflowId: Long) {
        workflows.firstOrNull { it.id == workflowId }?.let { deleteWorkflowEntry(it) }
    }

    override fun showDexDetail(entryId: Long) {
        (dexResults.firstOrNull { it.id == entryId } ?: dexDetail?.takeIf { it.id == entryId })?.let { showDexDetailFor(it) }
    }

    override fun runDexCard(entryId: Long) {
        (dexResults.firstOrNull { it.id == entryId } ?: dexDetail?.takeIf { it.id == entryId })?.let { playDexCard(it) }
    }

    override fun forgeDexCard(entryId: Long) {
        (dexResults.firstOrNull { it.id == entryId } ?: dexDetail?.takeIf { it.id == entryId })?.let { forgeDexCardFor(it) }
    }

    override fun runIndustryCard(code: String) {
        industryCards.firstOrNull { it.code == code }?.let { playIndustryCard(it) }
    }

    override fun runCareerCard(cardId: Long) {
        careerResults.firstOrNull { it.id == cardId }?.let { playCareerCard(it) }
    }

    override fun askCareerCard(cardId: Long) {
        careerResults.firstOrNull { it.id == cardId }?.let { askCareerCardFor(it) }
    }

    override fun runShadowTool(toolId: Int) {
        shadowTools.firstOrNull { it.id == toolId }?.let { playShadowTool(it) }
    }

}
