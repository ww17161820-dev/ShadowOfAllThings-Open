package com.shadow.allthings.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.automation.ActionChainExecutor
import com.shadow.allthings.automation.ActionComposer
import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.privilege.PrivilegeChannel
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.ChatMessage
import com.shadow.feature.arsenal.ArsenalActions
import com.shadow.feature.arsenal.ArsenalUiState
import com.shadow.feature.browser.BrowserActions
import com.shadow.feature.browser.BrowserUiState
import com.shadow.feature.knowledge.KnowledgeActions
import com.shadow.feature.knowledge.KnowledgeUiState
import com.shadow.feature.knowledge.QuickLab
import com.shadow.feature.link.LinkActions
import com.shadow.feature.link.LinkUiState
import com.shadow.feature.subject.SubjectActions
import com.shadow.feature.subject.SubjectUiState
import com.shadow.allthings.data.DexEntry
import com.shadow.allthings.data.DexStats
import com.shadow.allthings.data.DeviceEntry
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.MistakeEntry
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.data.ToolEntry
import com.shadow.allthings.data.WorkflowEntry
import com.shadow.allthings.dialog.BrainReply
import com.shadow.allthings.dialog.NetworkSentinel
import com.shadow.allthings.digital.ActionAttemptOutcome
import com.shadow.allthings.digital.ActionRecovery
import com.shadow.allthings.digital.ActionSpec
import com.shadow.allthings.digital.BodySnapshot
import com.shadow.allthings.digital.DigitalLifeController
import com.shadow.allthings.digital.DigitalLifeState
import com.shadow.allthings.digital.DigitalPersona
import com.shadow.allthings.digital.DigitalPlanner
import com.shadow.allthings.digital.DigitalTask
import com.shadow.allthings.digital.LifePhase
import com.shadow.allthings.digital.ScreenObservation
import com.shadow.allthings.digital.TaskStatus
import com.shadow.allthings.digital.UnifiedScreenState
import com.shadow.allthings.digital.VerifiedActionLoop
import com.shadow.allthings.universal.A11yModuleStatus
import com.shadow.allthings.universal.BridgeOs
import com.shadow.allthings.universal.CrossPlatformA11yBridge
import com.shadow.allthings.universal.PointerAction
import com.shadow.allthings.universal.PointerPlanner
import com.shadow.allthings.universal.PointerSpec
import com.shadow.allthings.universal.SwitchScanEngine
import com.shadow.allthings.universal.UniversalA11yEngine
import com.shadow.allthings.universal.UniversalIntent
import com.shadow.allthings.universal.UniversalKeyParser
import com.shadow.allthings.embodiment.ApplianceBrand
import com.shadow.allthings.embodiment.ApplianceCategory
import com.shadow.allthings.embodiment.BrandIrDatabase
import com.shadow.allthings.embodiment.CompositeActionKind
import com.shadow.allthings.embodiment.CompositeCommandPlanner
import com.shadow.allthings.embodiment.ContextFusion
import com.shadow.allthings.embodiment.ContextSources
import com.shadow.allthings.embodiment.EmbodimentRisk
import com.shadow.allthings.embodiment.EmbodimentSafety
import com.shadow.allthings.embodiment.NativeBluetoothHidBridge
import com.shadow.allthings.embodiment.NativeLifeSteward
import com.shadow.allthings.embodiment.NativeSensorAndHardwareHub
import com.shadow.allthings.embodiment.NativeVoiceLoop
import com.shadow.allthings.embodiment.ChineseTimeParser
import com.shadow.allthings.embodiment.ReminderKind
import com.shadow.allthings.dialog.ShadowIntent
import com.shadow.allthings.link.HaEntity
import com.shadow.allthings.link.HomeAssistantClient
import com.shadow.allthings.game.GamePlanParser
import com.shadow.allthings.game.GameRunner
import com.shadow.allthings.diagnostics.TraceLog
import java.io.File
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.swarm.SubTaskKind
import com.shadow.allthings.swarm.SwarmDag
import com.shadow.allthings.swarm.DagNode
import com.shadow.allthings.swarm.NodeResult
import com.shadow.allthings.vision.VisionFrame
import com.shadow.allthings.vision.VisionHub
import com.shadow.allthings.workflow.TriggerSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private val DEFAULT_GAME_PLAN = com.shadow.allthings.game.DEFAULT_GAME_PLAN_SAMPLE

@HiltViewModel
class ShadowViewModel @Inject constructor(
    app: Application,
    private val appRuntime: ShadowRuntime
) : AndroidViewModel(app), BrowserActions, LinkActions, KnowledgeActions, SubjectActions, ArsenalActions {

    /** 批次 F3：备份控制器改为 Hilt 注入的 @Singleton 类，不再静态读全局单例。 */
    @Inject
    lateinit var backupController: com.shadow.allthings.ui.controllers.BackupController

    var bootError by mutableStateOf<String?>(null)
        private set

    /** 唯一权威数据源：六个页面只读这一份状态，不再各自查询/各自保存局部计数。 */
    var hub by mutableStateOf(com.shadow.allthings.core.GlobalUiStateHub.current)
        private set

    var page by mutableStateOf(Page.SUBJECT)
    var subjectWorldModel by mutableStateOf(false)
    var messages by mutableStateOf<List<ChatMessage>>(emptyList())
        private set
    var input by mutableStateOf("")
    private var pendingSendAfterReady: String? = null
    /** 1.16.6 多轮上下文：最近用户原话，供语义路由指代补全。 */
    private val recentUserQueries = ArrayList<String>()
    var thinking by mutableStateOf(false)
        private set
    var network by mutableStateOf(NetworkSentinel.State(false, "初始化"))
        private set
    var a11yReady by mutableStateOf(false)
        private set
    var voiceListening by mutableStateOf(false)
        private set
    var partialText by mutableStateOf("")
    var voiceHint by mutableStateOf<String?>(null)
        private set
    var chips by mutableStateOf(listOf("自检", "查知识库：应用闪退", "扫描局域网"))
        private set
    var logs by mutableStateOf<List<String>>(emptyList())
        private set
    var busyLabel by mutableStateOf<String?>(null)
        private set

    // ---------- 数字生命五件套 · 脑子/对话/眼睛/手脚/身体 ----------
    private val digitalLife = DigitalLifeController()
    private val verifiedActionLoop = VerifiedActionLoop()
    private var digitalSpeakSeq = 0
    var digitalTask by mutableStateOf<DigitalTask?>(null)
        private set
    var digitalScreenNote by mutableStateOf("尚未观察屏幕")
        private set
    var digitalSpeaking by mutableStateOf(false)
        private set
    var digitalAdvice by mutableStateOf("")
        private set

    // ---------- 影子意识本体（顶部 30% 图纸）：说话与做事必须是同一个主体 ----------
    /** 本主体真正说出口的原话：只在 speakAsDigital 经 VoiceStreamBridge 发声时写入，不是动画文案。 */
    var lastSpokenLine by mutableStateOf("")
        private set

    /** 我叫它干什么：输入框或最近一条真实用户指令。 */
    val consciousnessCommand: String
        get() = input.trim().ifBlank {
            messages.lastOrNull { it.role == ChatMessage.ROLE_USER }?.content?.trim().orEmpty()
        }

    /** 它正在做的事：只读真实执行链（忙碌标签 / 思维链末步 / 数字任务当前步），没有就是待命。 */
    val consciousnessAction: String
        get() = busyLabel?.takeIf { it.isNotBlank() }
            ?: chainSteps.lastOrNull()?.takeIf { it.isNotBlank() }
            ?: digitalTask?.steps?.getOrNull(digitalTask!!.activeIndex)?.title?.takeIf { it.isNotBlank() }
            ?: ""

    /** 轻触机甲图纸 = 向本主体下达语音指令，走与发送按钮完全相同的 send() 链。 */
    fun onConsciousnessTap() = toggleListening()

    /** 操作小窗是否取景：只在它真的在听/想/做/说/挂机游戏时抓屏，待机不抓，省电也不偷看。 */
    val operationWindowActive: Boolean
        get() = busyLabel != null || digitalSpeaking || voiceListening || thinking || gameRunning ||
            digitalTask?.status == com.shadow.allthings.digital.TaskStatus.RUNNING

    /** 操作小窗底部动作条：游戏挂机时优先显示真实识别的场景，否则显示真实执行链末步。 */
    val operationWindowAction: String
        get() = if (gameRunning) "挂机 · ${gameScene.ifBlank { "识别中" }}" else consciousnessAction

    /** 小窗镜像同步的如实反馈：未授权 / 无障碍未连接 / 已注入，不假装点到了。 */
    var mirrorHint by mutableStateOf("")
        private set

    fun clearMirrorHint() {
        mirrorHint = ""
    }

    /**
     * 小窗同步映射：用户在小窗里点 (px, py)（小窗像素坐标），按 ScreenMirrorMapping 反算成
     * 真机屏幕像素坐标，再交给无障碍 dispatchGesture 真正点下去 —— 手机同步响应。
     * 点在黑边里不注入；未授权投屏时自动拉起一次授权。
     */
    fun tapMirrorWindow(px: Float, py: Float, windowW: Float, windowH: Float) {
        if (!com.shadow.allthings.vision.ScreenCaptureService.isMirroring()) {
            mirrorHint = "先授权屏幕镜像"
            authorizeVision()
            return
        }
        val service = AccessibilityBridge.service()
        if (service == null) {
            mirrorHint = "无障碍服务未连接"
            return
        }
        val (fw, fh) = com.shadow.allthings.vision.ScreenCaptureService.currentFrameSize()
        val mapped = com.shadow.allthings.core.ScreenMirrorMapping.map(windowW, windowH, fw, fh, px, py)
            ?: return
        viewModelScope.launch {
            val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                service.tap(mapped.first, mapped.second)
            }.getOrDefault(false)
            mirrorHint = if (ok) "已同步到真机" else "注入失败"
        }
    }

    val digitalBody: BodySnapshot
        get() = digitalLife.body(
            batteryPercent = batteryPercent,
            charging = charging,
            thermalStatus = thermalStatus,
            availableMemMb = memAvailMb,
            online = network.online,
            accessibilityReady = a11yReady,
            screenReaderReady = digitalLife.hasObservation,
            voiceReady = voiceEnabled
        )

    val digitalPhase: LifePhase
        get() = DigitalLifeState.derivePhase(
            thinking = thinking,
            busy = busyLabel != null,
            listening = voiceListening,
            speaking = digitalSpeaking,
            task = digitalTask,
            body = digitalBody
        )

    private fun syncDigitalLife() {
        digitalTask = digitalLife.task
        digitalScreenNote = digitalLife.screenNote
        digitalAdvice = digitalLife.lastAdvice
    }

    // ---------- v2.3.0 全能博士 · 四层记忆 / 自进化模板 / MCP 终端 / 自主网页研究 ----------
    data class InstalledApp(val label: String, val packageName: String)

    private val fallbackLifeMemory = com.shadow.allthings.life.LifeMemoryStore()
    private val fallbackSkillStore = com.shadow.allthings.runtime.SkillTemplateStore()
    private val fallbackDeviceStore = com.shadow.allthings.runtime.DeviceTemplateStore()
    private val fallbackRuntimeRegistry = com.shadow.allthings.runtime.RuntimeAdapterRegistry()
    private val fallbackTerminalHub = com.shadow.allthings.terminal.GlobalOsTerminalHub()
    private val fallbackResearch = com.shadow.allthings.research.WebResearchOrchestrator(emptyList())
    private var terminalAdapterWired = false

    val lifeMemory: com.shadow.allthings.life.LifeMemoryStore
        get() = if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
            .runCatching("ShadowViewModel") { appRuntime.lifeMemory }.getOrNull() ?: fallbackLifeMemory
        else fallbackLifeMemory

    val skillStore: com.shadow.allthings.runtime.SkillTemplateStore
        get() = if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
            .runCatching("ShadowViewModel") { appRuntime.skillTemplates }.getOrNull() ?: fallbackSkillStore
        else fallbackSkillStore

    val deviceStore: com.shadow.allthings.runtime.DeviceTemplateStore
        get() = if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
            .runCatching("ShadowViewModel") { appRuntime.deviceTemplates }.getOrNull() ?: fallbackDeviceStore
        else fallbackDeviceStore

    val runtimeRegistry: com.shadow.allthings.runtime.RuntimeAdapterRegistry
        get() = if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
            .runCatching("ShadowViewModel") { appRuntime.runtimeAdapters }.getOrNull() ?: fallbackRuntimeRegistry
        else fallbackRuntimeRegistry

    val osTerminalHub: com.shadow.allthings.terminal.GlobalOsTerminalHub
        get() = if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
            .runCatching("ShadowViewModel") { appRuntime.terminalHub }.getOrNull() ?: fallbackTerminalHub
        else fallbackTerminalHub

    private fun researchOrchestrator(): com.shadow.allthings.research.WebResearchOrchestrator =
        if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
            .runCatching("ShadowViewModel") { appRuntime.webResearch }.getOrNull() ?: fallbackResearch
        else fallbackResearch

    var installedApps by mutableStateOf<List<InstalledApp>>(emptyList())
        private set
    var appSchedulerOpen by mutableStateOf(false)
        private set
    var defaultHomeNote by mutableStateOf("未申请默认桌面")
        private set
    var personaSelfCheckText by mutableStateOf("博士人格待自检")
        private set
    var requestHomeRole: (() -> Unit)? = null

    private fun writeClipboard(text: String): Boolean =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val ctx = getApplication<android.app.Application>()
            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("shadow", text))
            true
        }.getOrDefault(false)

    private fun ensureTerminalAdapterWired() {
        if (terminalAdapterWired || !appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            osTerminalHub.register(
                com.shadow.allthings.terminal.AndroidLocalAdapter(
                    canLaunchApp = { launchAppInternal(it) },
                    readScreen = { universalA11y.lastTree?.readableLines(80).orEmpty() },
                    clickText = { com.shadow.allthings.assistant.AssistantAccessibilityService.clickNodeByText(it) },
                    clipboardGet = { currentClipboardText() },
                    clipboardSet = { writeClipboard(it) },
                    ready = true
                )
            )
            terminalAdapterWired = true
        }
    }

    private fun launchAppInternal(target: String): Boolean {
        val t = target.trim()
        if (t.isBlank()) return false
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val ctx = getApplication<android.app.Application>()
            val pm = ctx.packageManager
            val direct = pm.getLaunchIntentForPackage(t)
            val launch = if (direct != null) direct else {
                val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                val acts = pm.queryIntentActivities(intent, 0)
                val lower = t.lowercase()
                val hit = acts.firstOrNull { ri ->
                    val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault("")
                    label == t || label.contains(t) || label.lowercase().contains(lower)
                } ?: acts.firstOrNull { it.activityInfo?.packageName.orEmpty().lowercase().contains(lower) }
                hit?.activityInfo?.packageName?.let { pm.getLaunchIntentForPackage(it) }
            } ?: return@runCatching false
            ctx.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    fun launchApp(target: String): Boolean {
        val ok = launchAppInternal(target)
        appendShadow(if (ok) "📱 已打开应用：$target" else "📱 未能打开应用：$target（未找到或没有启动入口）")
        return ok
    }

    fun refreshInstalledApps() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val ctx = getApplication<android.app.Application>()
                    val pm = ctx.packageManager
                    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                        .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    val acts = pm.queryIntentActivities(intent, 0)
                    val seen = HashSet<String>()
                    acts.mapNotNull { ri ->
                        val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                        if (!seen.add(pkg)) return@mapNotNull null
                        val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg).ifBlank { pkg }
                        InstalledApp(label, pkg)
                    }.sortedBy { it.label.lowercase() }
                }.getOrDefault(emptyList())
            }
            installedApps = list
            if (list.isEmpty()) appendShadow("📱 未读取到可启动应用（可能被系统包可见性限制）。")
        }
    }

    fun toggleAppScheduler() {
        appSchedulerOpen = !appSchedulerOpen
        if (appSchedulerOpen) {
            appendShadow("【全机应用调度】已打开：点应用秒开，或在对话里直接喊应用名。")
            refreshInstalledApps()
        }
    }

    fun closeAppScheduler() {
        appSchedulerOpen = false
    }

    fun isDefaultHome(): Boolean {
        val ctx = getApplication<android.app.Application>()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val held = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                val rm = ctx.getSystemService(android.app.role.RoleManager::class.java)
                rm?.isRoleHeld(android.app.role.RoleManager.ROLE_HOME) == true
            }.getOrDefault(false)
            if (held) return true
        }
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME)
            val resolved = ctx.packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName == ctx.packageName
        }.getOrDefault(false)
    }

    fun requestDefaultHome() {
        defaultHomeNote = "正在向系统申请成为默认桌面（需在系统弹窗里确认）…"
        appendShadow("🏠 $defaultHomeNote")
        val cb = requestHomeRole
        if (cb != null) cb() else openHomeSettings()
    }

    fun openHomeSettings() {
        val ctx = getApplication<android.app.Application>()
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            ctx.startActivity(
                android.content.Intent(android.provider.Settings.ACTION_HOME_SETTINGS)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
        if (!ok) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                ctx.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        defaultHomeNote = "已打开系统默认桌面设置，可随时切换或退出默认桌面。"
        appendShadow("🏠 $defaultHomeNote")
    }

    fun exitDefaultHome() {
        defaultHomeNote = "正在打开系统默认桌面设置：可选择原桌面退出博士桌面。"
        openHomeSettings()
    }

    fun onHomeRoleResult(held: Boolean) {
        defaultHomeNote = if (held) "《万物之影》已成为默认桌面：按 Home 键回到博士终端。"
        else "尚未设为默认桌面，可随时在系统默认应用里切换。"
        appendShadow("🏠 $defaultHomeNote")
        permissionGuideNote = if (held) "默认桌面已挂载（可选）；按 Home 键回到博士终端。"
        else "默认桌面未切换（可选）；核心权限不受影响。"
        refreshPermissionStatus()
    }

    fun onHomeIntent() {
        defaultHomeNote = "博士桌面已就绪：喊应用名即可秒开。"
    }

    fun personaSelfCheck(): String {
        val counts = lifeMemory.counts()
        val statuses = osTerminalHub.statuses().joinToString("；") { "${it.platform.label}:${it.state.label}" }
        val mem = com.shadow.allthings.life.MemoryLayer.entries.joinToString("/") { l ->
            "${l.label}${counts[l] ?: 0}"
        }
        val text = "博士人格自检 → 内核：${com.shadow.allthings.life.BoschPersonaCore.NAME} · " +
            "原则 ${com.shadow.allthings.life.BoschPersonaCore.principles.size} 条 · " +
            "高危红线 ${com.shadow.allthings.life.BoschPersonaCore.forbiddenAutoActions.size} 类 · " +
            "记忆 ${counts.values.sum()} 条（$mem）· 技能 ${skillStore.all().size} 个 · " +
            "设备模板 ${deviceStore.all().size} 个 · 终端：$statuses"
        personaSelfCheckText = text
        appendShadow("🎓 $text")
        return text
    }

    /** 博士自上网检索并沉淀本地大脑（显式命令或未知问题兜底共用）。 */
    fun startWebResearch(question: String) {
        val q = question.trim()
        if (q.isBlank()) {
            appendShadow("❓ 要查什么？")
            return
        }
        viewModelScope.launch {
            busyLabel = "博士联网检索中…"
            val finding = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    researchOrchestrator().research(q, limit = 5, pageFetchLimit = 2, learn = true)
                }.getOrNull()
            }
            busyLabel = null
            if (finding == null) {
                appendShadow("🌐 联网检索失败：研究编排器不可用，未编造答案。")
                return@launch
            }
            appendShadow("🌐 " + finding.render() + if (finding.learned) "\n🧠 已沉淀进本地大脑。" else "")
            if (finding.hasEvidence) {
                lifeMemory.remember(
                    layer = com.shadow.allthings.life.MemoryLayer.WORKING,
                    content = "${finding.query} → ${finding.keyPoints.firstOrNull().orEmpty()}",
                    source = "user",
                    verified = true,
                    tags = setOf("web-research")
                )
            }
        }
    }

    private fun handleGlobalOsIntent(raw: String): Boolean {
        val text = raw.trim()
        if (text.isBlank()) return false
        val lower = text.lowercase()

        // 默认桌面
        if (lower.contains("默认桌面") || lower.contains("设为主屏幕") || lower.contains("设为桌面") ||
            lower.contains("恢复原桌面") || lower.contains("退出桌面")
        ) {
            when {
                lower.contains("退出") || lower.contains("恢复原桌面") -> exitDefaultHome()
                lower.contains("状态") || lower.contains("是不是") || lower.contains("查看") ->
                    appendShadow("🏠 当前默认桌面状态：${if (isDefaultHome()) "已是《万物之影》" else "不是《万物之影》"}（$defaultHomeNote）")
                else -> requestDefaultHome()
            }
            return true
        }

        // 悬浮指挥球
        if (lower.contains("悬浮球") || lower.contains("悬浮指挥球")) {
            when {
                lower.contains("关闭") || lower.contains("关掉") || lower.contains("退出") ->
                    if (bubbleOn) toggleBubble() else appendShadow("悬浮球本来就是关闭的。")
                lower.contains("状态") -> appendShadow("悬浮球：${if (bubbleOn) "已开启" else "未开启"}")
                else -> if (!bubbleOn) toggleBubble() else appendShadow("悬浮球已开启。")
            }
            return true
        }

        // 全机应用调度
        if (lower.contains("全机应用调度") || lower.startsWith("应用调度")) {
            val rest = text
                .replace("【全机应用调度】", "")
                .replace("全机应用调度", "")
                .replace("应用调度", "")
                .trim().trim('：', ':', ' ', '，', ',')
            val target = rest.removePrefix("打开").removePrefix("启动").trim()
            if (target.isNotBlank()) launchApp(target) else toggleAppScheduler()
            return true
        }

        // 博士人格/系统自检
        if (lower.contains("博士自检") || lower.contains("人格自检") || lower.contains("博士人格") ||
            lower.contains("全能博士自检")
        ) {
            personaSelfCheck()
            return true
        }

        // 自然语言口述技能/设备模板
        val authoringHints = listOf(
            "新建技能", "创建技能", "修改技能", "更新技能", "删除技能", "测试技能", "列出技能", "有哪些技能",
            "新建设备", "创建设备", "删除设备", "测试设备", "列出设备", "有哪些设备", "设备模板", "新建http", "webhook"
        )
        if (authoringHints.any { lower.contains(it) }) {
            val result = com.shadow.allthings.runtime.NaturalSkillAuthoring.parse(text, skillStore, deviceStore)
            when (result) {
                is com.shadow.allthings.runtime.AuthoringResult.Clarify -> appendShadow("❓ ${result.question}")
                is com.shadow.allthings.runtime.AuthoringResult.Done -> appendShadow("🛠 ${result.message}")
            }
            return true
        }

        // 四层记忆 + 记忆治理（隐私模式/生命周期）
        if (lower.contains("开启无痕") || lower.contains("本次不记忆") || lower == "进入无痕模式") {
            com.shadow.allthings.omni.MemoryControl.setMode(com.shadow.allthings.omni.PrivacyMode.INCOGNITO)
            com.shadow.allthings.core.GlobalUiActions.publishMemoryMode()
            appendShadow("🕶 已开启无痕模式（INCOGNITO）：不写入任何持久化记忆；说「恢复记忆」恢复。")
            return true
        }
        if (lower.contains("暂不引用记忆") || lower.contains("暂时别用记忆") || lower.contains("关闭记忆引用")) {
            com.shadow.allthings.omni.MemoryControl.setMode(com.shadow.allthings.omni.PrivacyMode.WITHHOLD)
            com.shadow.allthings.core.GlobalUiActions.publishMemoryMode()
            appendShadow("🙈 已进入暂不引用模式（WITHHOLD）：照常本地记录但不注入上下文；说「恢复记忆」恢复。")
            return true
        }
        if (lower.contains("恢复记忆") || lower.contains("关闭无痕") || lower.contains("退出无痕") || lower.contains("恢复引用记忆")) {
            com.shadow.allthings.omni.MemoryControl.setMode(com.shadow.allthings.omni.PrivacyMode.NORMAL)
            com.shadow.allthings.core.GlobalUiActions.publishMemoryMode()
            appendShadow("🧠 记忆治理已恢复正常模式。")
            return true
        }
        if (lower.contains("整理记忆") || lower.contains("记忆生命周期") || lower.contains("清理过期记忆")) {
            val report = com.shadow.allthings.omni.MemoryLifecycle.sweep(lifeMemory)
            appendShadow("🧹 ${report.summary()}")
            return true
        }
        if (lower.startsWith("记住")) {
            val body = text.removePrefix("记住").trim().trim('：', ':', ' ')
            val rec = lifeMemory.remember(
                layer = com.shadow.allthings.life.MemoryLayer.EPISODIC,
                content = body,
                source = "user",
                verified = true,
                tags = setOf("user-command")
            )
            if (rec != null) {
                // 触发灵魂快照落盘，保证强杀重启后情景记忆仍在（LivingSoul 监听变化写 soul_v3.bin）
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    if (appRuntime.ready) {
                        appRuntime.living.soul.record(
                            com.shadow.allthings.living.WorldOrgan.BRAIN, "memory_remember", body, source = "user", verified = true
                        )
                    }
                }
            }
            appendShadow(
                when {
                    rec != null -> "🧠 已记入情景记忆：$body"
                    com.shadow.allthings.omni.MemoryControl.mode() == com.shadow.allthings.omni.PrivacyMode.INCOGNITO ->
                        "🕶 当前为无痕模式（INCOGNITO），未写入记忆：$body"
                    else -> "🧠 这条内容未通过安全过滤，未写入记忆。"
                }
            )
            return true
        }
        if (lower.contains("查看记忆") || lower.contains("记忆统计") || lower.contains("记忆状态")) {
            // 冷启动后加密库仍在后台预热：四层记忆读取必须离开主线程，否则界面长时间无答复（真机曾整轮无回执）
            viewModelScope.launch {
                val lines = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        val counts = lifeMemory.counts()
                        val recent = lifeMemory.recentTurns(5)
                        val summary = com.shadow.allthings.life.MemoryLayer.entries.joinToString(" / ") { l ->
                            "${l.label}:${counts[l] ?: 0}"
                        }
                        // 情景层会被「世界体感」自动事件（手机时间/电量等）刷满：用户亲口记的优先，自动事件只做兜底
                        val episodicAll = lifeMemory.search("", layer = com.shadow.allthings.life.MemoryLayer.EPISODIC, limit = 24)
                        val episodic = (
                            episodicAll.filter { it.source == "user" }.sortedByDescending { it.createdAt } +
                                episodicAll.filter { it.source != "user" }.sortedByDescending { it.createdAt }
                            ).take(3).map { it.content }
                        // 合成一条完整记忆面板：多气泡在 360x640 真机上只露最后一屏，容易让用户以为没答复
                        listOf(
                            buildString {
                                append("🧠 四层记忆：").append(summary)
                                if (recent.isNotEmpty()) append("\n最近：").append(recent.joinToString("；"))
                                if (episodic.isNotEmpty()) append("\n📌 最近情景记忆：").append(episodic.joinToString("；"))
                                append("\n🛡 ").append(com.shadow.allthings.omni.MemoryControl.summary())
                            }
                        )
                    }.getOrElse { listOf("查看记忆失败：${it.message ?: it.javaClass.simpleName}") }
                }
                lines.forEach { appendShadow(it) }
            }
            return true
        }
        if (lower.startsWith("忘记")) {
            val kw = text.removePrefix("忘记").trim().trim('：', ':', ' ')
            if (kw.isBlank()) {
                appendShadow("❓ 要忘记什么？")
            } else {
                val report = com.shadow.allthings.omni.MemoryControl.forget(kw)
                if (report.total == 0 && com.shadow.allthings.omni.MemoryControl.adapterNames().isEmpty()) {
                    val hits = lifeMemory.all().filter { it.content.contains(kw, true) }
                    hits.forEach { lifeMemory.forget(it.id) }
                    appendShadow(if (hits.isEmpty()) "未找到与「$kw」相关的记忆。" else "🧠 已忘记 ${hits.size} 条与「$kw」相关的记忆。")
                } else {
                    appendShadow(
                        if (report.total == 0) "未找到与「$kw」相关的记忆。"
                        else "🧠 已忘记 ${report.total} 条与「$kw」相关的记忆（${report.summary()}）。"
                    )
                }
            }
            return true
        }

        // 阶段 6：运行治理（应急响应 / 自动化运行时 / 能耗 / 分级审批 / 双视图 / 协议 / OWASP）
        if (lower.contains("应急状态") || lower.contains("事件状态") || lower.contains("故障状态")) {
            appendShadow("🚨 " + com.shadow.allthings.omni.IncidentResponse.summary())
            return true
        }
        if (lower.contains("应急预案") || lower.contains("演练应急") || lower.contains("应急演练")) {
            val incident = com.shadow.allthings.omni.IncidentResponse.report(
                kind = com.shadow.allthings.omni.IncidentKind.MANUAL,
                title = "用户手动演练",
                detail = "本地应急演练：验证遏制与恢复链路，不涉及真实故障",
                source = "user"
            )
            appendShadow("🧯 已进入应急演练：${incident.summary()}")
            return true
        }
        if (lower.contains("解除应急") || lower.contains("恢复应急") || lower.contains("解决事件")) {
            val count = com.shadow.allthings.omni.IncidentResponse.resolveAll("用户解除应急", clearCircuit = true)
            appendShadow(if (count == 0) "当前没有需要解除的应急事件。" else "✅ 已解除 $count 个应急事件，自动化运行时已恢复。")
            return true
        }
        if (lower.contains("暂停自动化") || lower.contains("停止自动化")) {
            com.shadow.allthings.omni.AutomationRuntime.pause("用户指令暂停")
            appendShadow("⏸ 自动化运行时已暂停：${com.shadow.allthings.omni.AutomationRuntime.summary()}")
            return true
        }
        if (lower.contains("恢复自动化")) {
            com.shadow.allthings.omni.AutomationRuntime.resume()
            appendShadow("▶️ 自动化运行时已恢复：${com.shadow.allthings.omni.AutomationRuntime.summary()}")
            return true
        }
        if (lower.contains("能耗状态") || lower.contains("能源治理") || lower.contains("省电状态")) {
            appendShadow("🔋 " + com.shadow.allthings.omni.EnergyGovernor.summary())
            appendShadow("⚙️ " + com.shadow.allthings.omni.AutomationRuntime.summary())
            return true
        }
        if (lower.contains("审批策略") || lower.contains("分级审批")) {
            appendShadow("🛂 " + com.shadow.allthings.omni.ApprovalPolicy.summary())
            appendShadow("📋 " + com.shadow.allthings.security.ToolManifestGuard.summary())
            return true
        }
        if (lower.contains("双视图")) {
            appendShadow("👁 " + com.shadow.allthings.omni.DualViewPolicy.summary())
            appendShadow(com.shadow.allthings.omni.DualViewPolicy.renderLast())
            return true
        }
        if (lower.contains("协议版本") || lower.contains("mcp协议")) {
            appendShadow("🔌 " + com.shadow.allthings.omni.ProtocolCompatibility.summary())
            return true
        }
        if (lower.contains("owasp") || lower.contains("asi01") || lower.contains("安全覆盖")) {
            appendShadow("🛡 " + com.shadow.allthings.omni.OwaspAsiCoverage.inspect().render())
            return true
        }

        // 联网研究（显式命令）：查百科/查知识库属于本地精确检索，绝不误走联网研究
        val lookupPlain = text.trim().removePrefix("帮我").removePrefix("请").removePrefix("麻烦").trim()
        if (lookupPlain.startsWith("查百科") || lookupPlain.startsWith("问百科") ||
            lookupPlain.startsWith("查知识库") || lookupPlain.startsWith("问知识库")
        ) return false
        val researchPrefixes = listOf("上网查", "联网查", "查一下", "搜一下", "搜索一下", "查一查", "研究一下", "现学现用", "帮我查")
        val hitPrefix = researchPrefixes.firstOrNull { lower.startsWith(it) }
        if (hitPrefix != null) {
            val question = text.removePrefix(hitPrefix).trim().trim('：', ':', ' ')
                .replace("并记入知识库", "").replace("记入知识库", "").replace("并记住", "").trim()
            // 明确指向本地七大知识库的查询，交给 LocalBrain 走本地检索，不误触发联网研究
            if (question.contains("知识库") && !lower.startsWith("上网查") && !lower.startsWith("联网查")) {
                return false
            }
            if (question.isBlank()) appendShadow("❓ 要查什么？") else startWebResearch(question)
            return true
        }
        return false
    }

    // ---------- v2.2.1 原生五脏六腑：传感器/红外/NFC/定位/日历/闹钟/蓝牙 HID/连续语音/上下文 ----------
    val nativeHardwareHub = NativeSensorAndHardwareHub(app.applicationContext)
    val nativeLifeSteward = NativeLifeSteward(app.applicationContext)
    val nativeVoiceLoop = NativeVoiceLoop()
    val nativeBluetoothHid = NativeBluetoothHidBridge(app.applicationContext)
    var embodimentSelfCheckText by mutableStateOf("原生五脏六腑待自检")

    fun embodimentSelfCheck(): String {
        val statuses = nativeHardwareHub.allStatuses() + listOf(
            nativeLifeSteward.calendarStatus(),
            nativeLifeSteward.alarmStatus(),
            nativeBluetoothHid.status()
        )
        val report = statuses.joinToString("；") { "${it.kind.label}:${it.state.label}(${it.detail})" }
        val text = "原生五脏六腑自检 → $report"
        embodimentSelfCheckText = text
        lastEmbodimentReport = text
        appendShadow("🫀 $text")
        return text
    }

    private var lastEmbodimentReport: String = ""

    private fun currentClipboardText(): String? {
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val ctx = getApplication<android.app.Application>()
            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
        }.getOrNull()
    }

    private fun fusedEmbodimentContext(): com.shadow.allthings.embodiment.FusedContext {
        val tree = universalA11y.lastTree
        val observation = tree?.let {
            com.shadow.allthings.digital.ScreenObservation(
                packageName = it.packageName,
                pageName = it.windowTitle,
                texts = it.readableLines(80),
                elementCount = it.nodes.size,
                clickableCount = it.interactiveCount,
                editableCount = it.editableCount,
                fingerprint = "embodiment-${it.nodes.size}-${it.capturedAt}",
                capturedAt = it.capturedAt
            )
        }
        val prefs = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.memory.PreferenceMemory.hint(getApplication<android.app.Application>())
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { listOf(it) }.orEmpty()
        val turns = synchronized(recentUserQueries) { recentUserQueries.toList() }
        return ContextFusion.merge(
            ContextSources(
                screen = observation,
                clipboard = currentClipboardText(),
                recentTurns = turns,
                preferences = prefs,
                activeDevice = "本机手机",
                lastCommand = turns.dropLast(1).lastOrNull()
            )
        )
    }

    private fun handleEmbodimentIntent(raw: String): Boolean {
        val text = raw.trim()
        if (text.isBlank()) return false
        val lower = text.lowercase()
        // 原生身体自检
        if (lower.contains("原生五脏六腑") || lower.contains("硬件自检") || lower.contains("身体自检") ||
            lower.contains("传感器自检") || lower.contains("红外自检")
        ) {
            embodimentSelfCheck()
            return true
        }
        // 连续对话模式：复用现有免提连续监听（VAD/打断/自动恢复）
        if (lower.contains("连续对话模式") || lower.contains("连续对话") || lower.contains("打开免提") ||
            lower.contains("关闭免提") || lower.contains("免提监听")
        ) {
            val wantOff = lower.contains("关闭") || lower.contains("退出")
            if (wantOff && handsFreeOn) toggleHandsFree()
            else if (!wantOff && !handsFreeOn) toggleHandsFree()
            val mode = nativeVoiceLoop.start().type.name
            appendShadow("🎙 连续语音：${if (handsFreeOn) "已开启连续监听（VAD 500ms 断句，80-100ms 插嘴打断）" else "已关闭"} · 状态 $mode")
            return true
        }
        // 先做上下文指代解析；指代缺参数时只回一句最简短确认
        val fused = fusedEmbodimentContext()
        val resolved = ContextFusion.resolveReference(text, fused)
        if (resolved.needsClarification) {
            appendShadow(resolved.clarification)
            return true
        }
        val plan = CompositeCommandPlanner.plan(text, fused)
        if (plan.needsClarification) {
            appendShadow(plan.clarification)
            return true
        }
        val handledKinds = setOf(
            CompositeActionKind.CALENDAR, CompositeActionKind.ALARM, CompositeActionKind.TIMER,
            CompositeActionKind.IR, CompositeActionKind.BLUETOOTH_HID, CompositeActionKind.NFC,
            CompositeActionKind.LOCATION, CompositeActionKind.CROSS_DEVICE
        )
        if (plan.steps.isEmpty() || plan.steps.none { it.kind in handledKinds }) {
            // 消息、应用、读屏等仍交给既有博士执行链，避免抢走原有能力
            return false
        }
        if (plan.requiresConfirmation && !riskApprovedForThisSend) {
            val details = plan.confirmationRisks.joinToString("、") { EmbodimentSafety.describe(it) }
            appendShadow("⚠ 需要二次确认：$details")
            return true
        }
        var handledAny = false
        for (step in plan.steps) {
            if (step.kind !in handledKinds) continue
            handledAny = true
            when (step.kind) {
                CompositeActionKind.CALENDAR -> {
                    val p = ChineseTimeParser.parsePlan(step.raw, System.currentTimeMillis())
                    val (ok, msg) = nativeLifeSteward.applyPlan(p)
                    appendShadow(if (ok) "📅 $msg" else "📅 未完成：$msg")
                }
                CompositeActionKind.ALARM -> {
                    val p = ChineseTimeParser.parsePlan(step.raw, System.currentTimeMillis())
                    val (ok, msg) = nativeLifeSteward.applyPlan(p)
                    appendShadow(if (ok) "⏰ $msg" else "⏰ 未完成：$msg")
                }
                CompositeActionKind.TIMER -> {
                    val p = ChineseTimeParser.parsePlan(step.raw, System.currentTimeMillis())
                    val (ok, msg) = nativeLifeSteward.applyPlan(p)
                    appendShadow(if (ok) "⏳ $msg" else "⏳ 未完成：$msg")
                }
                CompositeActionKind.IR -> {
                    val brand = ApplianceBrand.entries.firstOrNull {
                        lower.contains(it.label.lowercase()) || lower.contains(it.name.lowercase())
                    }
                    val category = when {
                        lower.contains("空调") -> ApplianceCategory.AC
                        lower.contains("投影") -> ApplianceCategory.PROJECTOR
                        lower.contains("机顶盒") || lower.contains("盒子") -> ApplianceCategory.SET_TOP_BOX
                        lower.contains("风扇") -> ApplianceCategory.FAN
                        lower.contains("音响") || lower.contains("音箱") -> ApplianceCategory.AUDIO
                        else -> ApplianceCategory.TV
                    }
                    val preset = BrandIrDatabase.find(brand ?: ApplianceBrand.XIAOMI, category)
                        ?: BrandIrDatabase.find(ApplianceBrand.XIAOMI, ApplianceCategory.TV)
                    val (ok, msg) = if (preset != null) nativeHardwareHub.transmitPreset(preset)
                    else false to "未找到对应红外码"
                    appendShadow(if (ok) "📡 $msg" else "📡 红外未完成：$msg")
                }
                CompositeActionKind.BLUETOOTH_HID -> {
                    val (ok, msg) = nativeBluetoothHid.connectBonded()
                    appendShadow(if (ok) "⌨ $msg" else "⌨ 蓝牙 HID 未完成：$msg")
                }
                CompositeActionKind.NFC -> {
                    val st = nativeHardwareHub.nfcStatus()
                    appendShadow("📳 NFC：${st.state.label} · ${st.detail}")
                }
                CompositeActionKind.LOCATION -> {
                    val st = nativeHardwareHub.locationStatus()
                    val loc = nativeHardwareHub.lastLocation()
                    appendShadow("📍 定位：${st.state.label} · ${st.detail}${if (loc != null) " · 最近 ${"%.4f,%.4f".format(loc.latitude, loc.longitude)}" else ""}")
                }
                CompositeActionKind.CROSS_DEVICE -> {
                    openUniversalA11yCenter()
                    appendShadow("🌐 已打开全端无障碍中心：可生成 Windows/macOS/Linux 代理并校验配对码/签名指纹")
                }
                else -> Unit
            }
        }
        return handledAny
    }

    // ---------- v2.2.0 全平台无障碍六模块（数字生命感官与交互引擎） ----------
    val universalA11y = UniversalA11yEngine()
    var universalA11yOpen by mutableStateOf(false)
        private set
    var universalA11yNote by mutableStateOf("全端无障碍引擎待命")
        private set
    var universalA11yResult by mutableStateOf("")
        private set
    var universalScanItems by mutableStateOf<List<String>>(emptyList())
        private set
    var universalScanIndex by mutableStateOf(-1)
        private set
    var universalAgentOs by mutableStateOf<BridgeOs?>(null)
        private set
    var universalAgentScript by mutableStateOf("")
        private set
    private var universalReading = false
    private var universalScanEngine: SwitchScanEngine? = null
    private val universalPairToken = CrossPlatformA11yBridge.pairingToken()

    val universalPairingToken: String get() = universalPairToken

    fun universalModuleStatuses(): List<A11yModuleStatus> = universalA11y.statuses(
        a11yReady = a11yReady,
        voiceReady = voiceEnabled,
        offlineVoiceModelReady = false,
        hidSupported = true,
        remoteAgentConnected = false,
        screenCaptureReady = screenNote.isNotBlank() && !screenNote.startsWith("读取失败") && !screenNote.startsWith("正在读取")
    )

    override fun openUniversalA11yCenter() {
        universalA11yOpen = true
        universalA11yNote = "全端无障碍中心：手机本机已接入；电脑端需生成并运行已签名代理；iOS 不支持系统级控制"
    }

    override fun closeUniversalA11yCenter() {
        universalA11yOpen = false
    }

    // ---------- v5.5.0-minimal 万物专家中心（本地目录 + 专家团串行编排） ----------
    var expertCenterOpen by mutableStateOf(false)
    var expertCenterQuery by mutableStateOf("")
    var expertTeamReport by mutableStateOf("")
        private set
    var expertTeamRunning by mutableStateOf(false)
        private set


    // ---------------- 专家芯片：把专家召唤进对话 ----------------
    /** 已召唤进对话的专家；不为空时，用户消息由该专家绑定的真实本地执行器接单。 */
    var pinnedExpert by mutableStateOf<com.shadow.allthings.core.expert.ExpertEntry?>(null)
    var expertPickerOpen by mutableStateOf(false)

    /** 召唤专家进对话（医院式：叫号入会，随时可摘）。 */
    fun pinExpert(entry: com.shadow.allthings.core.expert.ExpertEntry) {
        pinnedExpert = entry
        expertPickerOpen = false
        appendShadow("🧑‍⚕️ 已召唤「${entry.name}」进对话；绑定能力：${entry.bindingLabel}。接下来你说的话由它的真实本地执行器接单。")
    }

    /** 摘掉专家芯片，回归主脑接单。 */
    override fun clearPinnedExpert() {
        val n = pinnedExpert?.name ?: return
        pinnedExpert = null
        appendShadow("「$n」已退出对话，回归主脑接单。")
    }

    /** 专家选择器检索（常驻目录，轻量）。 */
    fun searchExpertsForPicker(query: String): List<com.shadow.allthings.core.expert.ExpertEntry> =
        runCatching { expertCenterRepo.catalog().searchResident(query, limit = 12).map { it.entry } }
            .getOrDefault(emptyList())

    private fun sendToPinnedExpert(text: String) {
        val expert = pinnedExpert ?: return
        messages = messages + ChatMessage(0, ChatMessage.ROLE_USER, "【${expert.name}】$text", System.currentTimeMillis())
        thinking = true
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { expertCenterRepo.runWorkbench(expert, text) }.getOrElse {
                    com.shadow.allthings.core.expert.ExpertWorkbench.Outcome(
                        false, "工作台异常",
                        "${it.javaClass.simpleName}: ${it.message.orEmpty().take(120)}",
                        com.shadow.allthings.core.expert.ExpertEvidence.UNVERIFIED
                    )
                }
            }
            thinking = false
            appendShadow("【${expert.name} · ${outcome.executor}】\n${outcome.render()}")
        }
    }

    private val expertCenterRepo by lazy {
        com.shadow.allthings.core.expert.ExpertCenterRepository(getApplication(), appRuntime)
    }

    fun openExpertCenter(query: String = "") {
        expertCenterQuery = query
        expertCenterOpen = true
    }

    override fun closeExpertCenter() {
        expertCenterOpen = false
    }

    fun runExpertTeam(goal: String, teamId: String? = null) {
        val g = goal.trim()
        if (g.isEmpty()) {
            expertTeamReport = "请先输入目标，例如：叫测试专家检查应用。"
            return
        }
        if (expertTeamRunning) return
        expertTeamRunning = true
        expertTeamReport = "专家团串行执行中…"
        viewModelScope.launch {
            val run = withContext(Dispatchers.IO) {
                runCatching { expertCenterRepo.runTeam(g, teamId) }.getOrNull()
            }
            expertTeamReport = run?.report
                ?: "专家团运行失败：本地目录不可用或执行异常，未执行任何步骤。"
            expertTeamRunning = false
        }
    }

    /** 语音/文本指令：打开专家中心、叫某位专家、让专家团干活、搜索专家。未命中返回 false 交回原链路。 */
    private fun handleExpertCommand(raw: String): Boolean {
        val cmd = com.shadow.allthings.core.expert.ExpertVoiceRouter.parse(raw) ?: return false
        when (cmd) {
            is com.shadow.allthings.core.expert.ExpertVoiceCommand.OpenCenter -> {
                openExpertCenter()
                appendShadow("已打开万物专家中心：24,560 个画像可检索；专家团本地串行，外部动作停在待你确认。")
            }
            is com.shadow.allthings.core.expert.ExpertVoiceCommand.RunTeam -> {
                openExpertCenter()
                runExpertTeam(cmd.goal, cmd.teamId)
            }
            is com.shadow.allthings.core.expert.ExpertVoiceCommand.RunExpert -> {
                openExpertCenter(cmd.expertKeyword)
                runExpertTeam(cmd.goal, null)
            }
            is com.shadow.allthings.core.expert.ExpertVoiceCommand.Search -> {
                openExpertCenter(cmd.query)
                appendShadow("已打开万物专家中心并搜索「${cmd.query}」。")
            }
        }
        return true
    }

    fun universalSelfCheck() {
        val report = universalA11y.selfCheckReport(
            a11yReady = a11yReady,
            voiceReady = voiceEnabled,
            offlineVoiceModelReady = false,
            hidSupported = true,
            remoteAgentConnected = false,
            screenCaptureReady = screenNote.isNotBlank() && !screenNote.startsWith("读取失败")
        )
        universalA11yNote = report
        universalA11yResult = report
        appendShadow("🧿 $report")
    }

    fun universalReadScreen(summaryOnly: Boolean = false) {
        if (universalReading) return
        universalReading = true
        viewModelScope.launch {
            val snap = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    AccessibilityBridge.snapshot()
                }.getOrNull()
            }
            val tree = universalA11y.adoptAndroidSnapshot(snap)
            var ocrText: String? = null
            if (tree == null || tree.readableLines(5).isEmpty()) {
                ocrText = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        com.shadow.allthings.assistant.ScreenContext.read()?.text
                    }.getOrNull()
                }
            }
            val result = universalA11y.readAloud(tree, ocrText, summaryOnly = summaryOnly)
            universalA11yNote = result.note.ifBlank { universalA11y.lastNote }
            universalA11yResult = if (result.ok) {
                "【${result.source}】${result.text.take(500)}"
            } else {
                "未读到内容：${result.summary}（${result.note}）"
            }
            if (result.ok) {
                speakAsDigital(result.text)
                if (tree != null) {
                    digitalLife.observeScreen(
                        UnifiedScreenState.from(
                            packageName = tree.packageName,
                            labels = tree.readableLines(80),
                            clickableCount = tree.interactiveCount,
                            editableCount = tree.editableCount,
                            fingerprint = "universal-${tree.nodes.size}-${tree.capturedAt}"
                        )
                    )
                    syncDigitalLife()
                }
                appendShadow("👁 ${if (summaryOnly) "屏幕摘要播报" else "全屏读屏"}（${result.source}）：${result.text.take(180)}")
            } else {
                appendShadow("👁 读屏未完成：${result.summary}。${result.note}")
            }
            universalReading = false
        }
    }

    fun universalStartOrStopMacro() {
        if (recordingDemo) {
            stopDemoRecord()
            universalA11yResult = "演示造卡/宏录制已结束：已按既有流程保存为技能卡"
        } else {
            startDemoRecord()
            universalA11yResult = "演示造卡/宏录制已开始：切到目标界面操作，回来点停止保存"
        }
    }

    fun universalStartSwitchScan() {
        val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { AccessibilityBridge.snapshot() }.getOrNull()
        val items = snap?.elements.orEmpty()
            .filter { it.clickable && it.label.isNotBlank() }
            .map { it.label }.distinct().take(24)
        if (items.isEmpty()) {
            universalA11yResult = "开关扫描未启动：当前没有可扫描控件（请先开启无障碍并停留在目标界面）"
            universalA11yNote = universalA11yResult
            appendShadow("🔄 $universalA11yResult")
            return
        }
        universalScanEngine = SwitchScanEngine(items)
        universalScanItems = items
        universalScanIndex = -1
        universalScanNext()
        appendShadow("🔄 开关扫描已启动：共 ${items.size} 个控件，当前焦点「${universalScanItems.getOrNull(universalScanIndex) ?: ""}」")
    }

    fun universalScanNext() {
        val engine = universalScanEngine ?: run {
            universalA11yResult = "开关扫描未启动"
            return
        }
        val next = engine.next()
        universalScanIndex = engine.currentIndex
        universalA11yResult = if (next == null) "开关扫描没有可选项" else "开关扫描焦点：$next（${engine.currentIndex + 1}/${engine.size}）"
    }

    fun universalScanTrigger() {
        val engine = universalScanEngine
        val target = engine?.trigger()
        if (target.isNullOrBlank()) {
            universalA11yResult = "开关扫描未启动或当前没有焦点"
            return
        }
        universalA11yResult = "开关扫描触发：$target"
        appendShadow("🔄 开关扫描触发：$target")
        send("点击 $target")
    }

    fun universalStartCaption() {
        val snap = universalA11y.startCaption(offlineModelReady = false)
        universalA11yNote = snap.note
        universalA11yResult = "实时字幕/环境声：${snap.state.label}\n${snap.note}"
        appendShadow("👂 ${universalA11yResult}")
    }

    fun universalCheckCaption() {
        val snap = universalA11y.captionEngine.snapshot()
        universalA11yNote = snap.note
        universalA11yResult = "字幕/声音引擎状态：${snap.state.label}；${snap.note}"
        appendShadow("👂 ${universalA11yResult}")
    }

    fun universalGenerateAgent(os: BridgeOs) {
        val agent = universalA11y.generateAgent(os, token = universalPairToken)
        universalAgentOs = os
        universalAgentScript = agent.script
        universalA11yNote = "已生成 ${agent.fileName}：${agent.protocol}；首次接入需核对签名指纹并二次确认"
        universalA11yResult = buildString {
            append("【${os.label} 无障碍代理已生成】\n")
            append("配对码：$universalPairToken（已写入脚本，请勿公开）\n")
            append("文件：${agent.fileName}\n协议：${agent.protocol}\n")
            append("权限：${agent.permissions.joinToString("；")}\n")
            append(agent.installHint).append("\n")
            append("安全：未签名/指纹变化必须二次确认；iOS 不支持系统级控制。")
        }
        appendShadow("🌐 已生成 ${agent.fileName} 并复制到剪贴板；配对码与签名指纹需核对后使用。")
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val cm = getApplication<android.app.Application>()
                .getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText(agent.fileName, agent.script))
        }
    }

    fun universalPreviewKeyCombo(raw: String = "Ctrl+Shift+T") {
        val combo = UniversalKeyParser.parse(raw)
        universalA11yResult = if (combo == null) {
            "组合键格式无效：$raw（示例 Ctrl+Shift+T / Win+Alt+Left）"
        } else {
            "桌面组合键 ${combo.label()} 已编码：${combo.desktopPayload()}。本机不全局注入其他 App 快捷键，需连接电脑代理执行。"
        }
        universalA11yNote = universalA11yResult
    }

    fun universalPreviewPointer() {
        val spec = PointerSpec(PointerAction.BEZIER_SWIPE, 120, 900, 820, 180, 360L)
        val path = PointerPlanner.bezier(spec, steps = 12, seed = 3L)
        universalA11yResult = "仿生贝塞尔滑动已生成 ${path.size} 个轨迹点：首点(${path.first().x.toInt()},${path.first().y.toInt()}) → 末点(${path.last().x.toInt()},${path.last().y.toInt()})；桌面双击/右键/拖拽编码同样就绪。"
        universalA11yNote = universalA11yResult
    }

    private fun handleUniversalA11yIntent(raw: String): Boolean {
        val match = universalA11y.parseIntent(raw) ?: return false
        when (match.intent) {
            UniversalIntent.OPEN_CENTER -> {
                openUniversalA11yCenter()
                appendShadow("🧿 已打开全端无障碍功能中心：手机语义树/读屏、键鼠指针、开关宏、字幕耳朵、跨端桥接。")
            }
            UniversalIntent.READ_SCREEN -> universalReadScreen(summaryOnly = false)
            UniversalIntent.READ_SUMMARY -> universalReadScreen(summaryOnly = true)
            UniversalIntent.READ_SELECTION -> {
                universalA11yNote = "随选朗读：当前先执行全屏读屏；可在功能中心选择控件选区朗读"
                universalReadScreen(summaryOnly = false)
            }
            UniversalIntent.SELF_CHECK -> universalSelfCheck()
            UniversalIntent.MACRO_START -> {
                if (!recordingDemo) startDemoRecord()
                universalA11yResult = "宏录制/演示造卡已开始，已录步骤会实时计数，停止后保存为技能卡"
                appendShadow("🔴 $universalA11yResult")
            }
            UniversalIntent.MACRO_STOP -> {
                if (recordingDemo) stopDemoRecord() else {
                    val macro = universalA11y.stopMacro("无障碍宏")
                    universalA11yResult = if (macro == null) "没有进行中的宏录制" else "宏「${macro.name}」已保存，共 ${macro.steps.size} 步"
                }
                appendShadow("⏹ $universalA11yResult")
            }
            UniversalIntent.SWITCH_SCAN -> universalStartSwitchScan()
            UniversalIntent.CAPTION_START -> universalStartCaption()
            UniversalIntent.CAPTION_STATUS -> universalCheckCaption()
            UniversalIntent.BRIDGE_WINDOWS -> universalGenerateAgent(BridgeOs.WINDOWS)
            UniversalIntent.BRIDGE_MACOS -> universalGenerateAgent(BridgeOs.MACOS)
            UniversalIntent.BRIDGE_LINUX -> universalGenerateAgent(BridgeOs.LINUX)
            UniversalIntent.KEY_COMBO -> universalPreviewKeyCombo(match.argument.ifBlank { "Ctrl+Shift+T" })
            UniversalIntent.POINTER_ACTION -> universalPreviewPointer()
        }
        return true
    }

    /** 读取无障碍快照，给数字生命的「眼睛」提供统一屏幕状态；IO 抓屏，主线程回写 Compose 状态。 */
    private suspend fun observeDigitalScreen(): ScreenObservation? {
        val observation = withContext(Dispatchers.IO) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                val snap = AccessibilityBridge.snapshot()
                if (snap == null) {
                    null
                } else {
                    UnifiedScreenState.from(
                        packageName = snap.packageName,
                        labels = snap.elements.map { it.label },
                        clickableCount = snap.elements.count { it.clickable },
                        editableCount = snap.elements.count { it.editable },
                        fingerprint = snap.fingerprint,
                        capturedAt = snap.capturedAt
                    )
                }
            }.getOrNull()
        }
        digitalLife.observeScreen(observation)
        syncDigitalLife()
        return observation
    }

    /** 语音播报期间让身体进入「发言」阶段，并驱动 3D 机神状态。 */
    private fun speakAsDigital(text: String) {
        // v2.3.5 双节奏：日常详细讲解；电竞/紧急自动切成短句报点
        val styledForMode = runCatching { tacticalBrain.styleReply(text) }.getOrNull()?.takeIf { it.isNotBlank() } ?: text
        // v5.1 阶段 7：口音同音词纠正 + 生命相位声线 + ToBI 韵律 + 思考暖场
        val speakable = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            if (!com.shadow.allthings.omni.OmniCapabilityFabric.isReady()) styledForMode
            else {
                val plan = com.shadow.allthings.omni.OmniCapabilityFabric.prepareUtterance(
                    text = styledForMode,
                    lifePhase = digitalPhase,
                    rhythm = com.shadow.allthings.core.GlobalUiStateHub.current.rhythm?.phase,
                    thinking = thinking,
                    urgent = digitalPhase == LifePhase.ERROR
                )
                val base = plan?.text?.takeIf { it.isNotBlank() } ?: styledForMode
                val warm = plan?.thinkingWarmup.orEmpty()
                if (warm.isNotBlank() && !base.startsWith(warm)) warm + base else base
            }
        }.getOrElse { styledForMode }
        if (appRuntime.ready) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                appRuntime.living.soul.record(
                    com.shadow.allthings.living.WorldOrgan.MOUTH, "speak", speakable, source = "voice"
                )
            }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.omni.OmniCapabilityFabric.beginPlayback(speakable)
            // 5.6.2 首句先出声、后续句排队：经流式编排器分发，不等全文也不叠播报
            com.shadow.allthings.voice.VoiceStreamBridge.speak(speakable)
        }
        // 顶部 30% 图纸上「它说」的原话，与真实发声同一份文本，绝不另写台词
        lastSpokenLine = speakable.take(140)
        digitalSpeaking = true
        val seq = ++digitalSpeakSeq
        viewModelScope.launch {
            delay((speakable.length * 55L).coerceIn(800L, 6000L))
            if (seq == digitalSpeakSeq) {
                digitalSpeaking = false
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    com.shadow.allthings.omni.OmniCapabilityFabric.endPlayback()
                    com.shadow.allthings.voice.VoiceStreamBridge.notifyPlaybackDone()
                }
            }
        }
    }

    // ---------- 数字生命 · 35 张能力卡 + 思维链状态条 ----------
    var capabilityDeckExpanded by mutableStateOf(false)
    var capabilityStates by mutableStateOf(com.shadow.allthings.core.CapabilityRegistry.defaultStates())
        private set
    var capabilityTestingId by mutableStateOf<String?>(null)
        private set
    var capabilityNotes by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var chainSteps by mutableStateOf<List<String>>(emptyList())
        private set
    var chainExpanded by mutableStateOf(false)
    var chainTitle by mutableStateOf("思维链 · 待命")
        private set

    /**
     * 批次 E：Subject 页单一不可变 UiState（状态下流）。
     * 用 derivedStateOf 汇总，只有这些字段真的变化时才产生新值；页面只读它，不再散读零散状态。
     */
    val subjectUiState: SubjectUiState by derivedStateOf {
        SubjectUiState(
            messages = messages,
            thinking = thinking,
            chainSteps = chainSteps,
            chainTitle = chainTitle,
            chainExpanded = chainExpanded,
            digitalTask = digitalTask,
            digitalScreenNote = digitalScreenNote,
            input = input,
            partialText = partialText,
            voiceHint = voiceHint,
            handsFreeOn = handsFreeOn,
            councilRoundOpen = councilRoundOpen,
            councilCatalogAutoOpen = councilCatalogAutoOpen,
            expertCenterOpen = expertCenterOpen,
            universalA11yOpen = universalA11yOpen,
            pinnedExpertName = pinnedExpert?.name,
            expertPickerOpen = expertPickerOpen
        )
    }

    /** 批次 F4：互动主页动作契约实现（事件上行入口）。 */
    override fun send() {
        send(null)
    }

    override fun onInputChange(value: String) {
        input = value
    }

    override fun openExpertPicker() {
        expertPickerOpen = true
    }

    override fun closeExpertPicker() {
        expertPickerOpen = false
    }

    override fun openExpertCenter() {
        openExpertCenter("")
    }

    /** 批次 E：深度思考折叠块展开/收起（事件上行入口，页面不再直接改状态）。 */
    override fun toggleChainExpanded() {
        chainExpanded = !chainExpanded
    }

    fun toggleCapability(id: String) {
        val card = com.shadow.allthings.core.CapabilityRegistry.find(id) ?: return
        val next = !(capabilityStates[id] ?: card.defaultOn)
        capabilityStates = capabilityStates + (id to next)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { if (appRuntime.ready) appRuntime.settings.setCapabilityEnabled(id, next) }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { com.shadow.allthings.core.CapabilityGuard.set(id, next) }
        // 开关真正控制常驻模块的启停
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val ctx = getApplication<android.app.Application>()
            if (id == "cross_device") {
                if (next) {
                    appRuntime.a2a?.start()
                    com.shadow.allthings.link.LanQuickShareHub.start(ctx)
                } else {
                    appRuntime.a2a?.stop()
                    com.shadow.allthings.link.LanQuickShareHub.stop()
                    com.shadow.allthings.mcp.McpServer.stop()
                    refreshMcp()
                }
            }
            if (id == "sensor_whisper") {
                if (next) com.shadow.allthings.link.SensorWhisperHub.start(ctx)
                else com.shadow.allthings.link.SensorWhisperHub.stop()
            }
            if (id == "env_omni") {
                if (next) com.shadow.allthings.sensing.EnvOmniHub.start(ctx)
                else com.shadow.allthings.sensing.EnvOmniHub.stop()
            }
            if (id == "video_timeline" && !next) {
                com.shadow.allthings.vision.VideoTimelineAnalyzer.clear()
            }
            if (next) com.shadow.allthings.runtime.CapabilityLifecycles.start(id)
            else com.shadow.allthings.runtime.CapabilityLifecycles.stop(id)
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.runtime.AuditFlow.record("capability", "开关 $id", if (next) "ON" else "OFF")
        }
    }

    fun testCapability(id: String) {
        val card = com.shadow.allthings.core.CapabilityRegistry.find(id) ?: return
        if (capabilityTestingId != null) return
        capabilityTestingId = id
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.core.CapabilityProbe.test(id, getApplication(), appRuntime)
            }
            capabilityNotes = capabilityNotes + (id to ((if (result.ok) "✓ " else "✗ ") + result.detail))
            capabilityTestingId = null
            appendShadow("【能力测试 · ${card.title}】${if (result.ok) "通过" else "未通过"}：${result.detail}")
        }
    }

    // 知识库
    var library by mutableStateOf(KnowledgeLibrary.TROUBLESHOOTING)
        private set
    var stage by mutableStateOf<KnowledgeStage?>(null)
        private set
    var subTag by mutableStateOf<String?>(null)
        private set
    var kbQuery by mutableStateOf("")
    var kbResults by mutableStateOf<List<KnowledgeEntry>>(emptyList())
        private set
    var selectedEntry by mutableStateOf<KnowledgeEntry?>(null)
    /** 按需加载语料包时的进度提示。 */
    var kbLoading by mutableStateOf(false)
        private set
    var kbNote by mutableStateOf("")
        private set
    /** 灌库失败原因：非空时主界面直接显示，不静默吞掉。 */
    var kbErrorNote by mutableStateOf("")
        private set
    /** 全库总条数（七大知识库 + 对话百科，主界面知识计数统一读这个，不再被单库 1492 条冒充）。 */
    var kbTotal by mutableIntStateOf(0)
        private set
    /** 当前选中单库的真实条数（知识库详情页使用）。 */
    var kbLibraryTotal by mutableIntStateOf(0)
        private set
    /** 顶部四大看板：全量真实计数（镜像/仓库/能力矩阵），不随当前选中库变化；首帧一律 0，等真实读取。 */
    var totalKnowledge by mutableIntStateOf(0)
        private set
    var totalChatbook by mutableIntStateOf(0)
        private set
    var totalSkills by mutableIntStateOf(0)
        private set
    var totalCareers by mutableIntStateOf(0)
        private set
    var totalDisciplines by mutableIntStateOf(118)
        private set
    var externalKnowledgeNote by mutableStateOf("")
        private set
    var totalCapabilities by mutableIntStateOf(34)
        private set
    var catalogNote by mutableStateOf("")
        private set
    // ---- v1.16.9 产品化状态：新手指引 / 本地加密备份 / Release 检测 / 职业卡零命中推荐 ----
    var onboardingVisible by mutableStateOf(false)
        private set
    var backupNote by mutableStateOf("")
        private set
    var updateNote by mutableStateOf("")
        private set
    var careerSuggestion by mutableStateOf("")
        private set
    private var wasA11yReady = false
    var kbTrusted by mutableIntStateOf(0)
        private set
    var kbTiers by mutableStateOf<Map<Int, Int>>(emptyMap())
        private set
    /** 七大知识库预载进度（0f~1f），主界面亮出后在后台分批灌库。 */
    var kbProgress by mutableFloatStateOf(0f)
        private set
    /** 已同化条数 / 目标总条数 / 是否完成（用于机甲下方的全息装填进度条）。 */
    var kbLoadLoaded by mutableIntStateOf(0)
        private set
    var kbLoadTotal by mutableIntStateOf(0)
        private set
    var kbLoadDone by mutableStateOf(false)
        private set
    // 知识蒸馏闭环
    var distillTopic by mutableStateOf("")
    var distillBusy by mutableStateOf(false)
        private set
    var distillLines by mutableStateOf<List<String>>(emptyList())
        private set
    var showDistill by mutableStateOf(false)

    /**
     * 批次 E：Knowledge 页单一不可变 UiState（状态下流）。
     * 检索/筛选/详情/蒸馏/全库口径全部汇总，页面只读它。
     */
    val knowledgeUiState: KnowledgeUiState by derivedStateOf {
        val h = hub
        val labOn = capabilityOn(com.shadow.allthings.lab.OmniDisciplineLab.CARD_ID)
        KnowledgeUiState(
            library = library,
            stage = stage,
            subTag = subTag,
            query = kbQuery,
            results = kbResults,
            selectedEntry = selectedEntry,
            loading = kbLoading,
            note = kbNote,
            trusted = kbTrusted,
            tiers = kbTiers,
            distillTopic = distillTopic,
            distillBusy = distillBusy,
            distillLines = distillLines,
            distillOpen = showDistill,
            hubLoading = h.phase == com.shadow.allthings.core.GlobalUiStateHub.Phase.LOADING ||
                h.phase == com.shadow.allthings.core.GlobalUiStateHub.Phase.SYNCING,
            hubError = h.error,
            sevenLibraryCount = h.sevenLibraryCount,
            encyclopediaCount = h.encyclopediaCount,
            knowledgeTotal = h.knowledgeTotal,
            labEnabled = labOn,
            labs = if (labOn) {
                com.shadow.allthings.lab.OmniDisciplineLab.enginesFor(library)
                    .map { QuickLab(it.id, it.index, it.name) }
            } else {
                emptyList()
            }
        )
    }

    /** 事件上行：检索词变更（页面不再直接写状态）。 */
    override fun onKbQueryChange(value: String) {
        kbQuery = value
    }

    /** 事件上行：打开条目详情。 */
    override fun selectEntry(entry: KnowledgeEntry) {
        selectedEntry = entry
    }

    /** 事件上行：关闭条目详情。 */
    override fun clearSelectedEntry() {
        selectedEntry = null
    }

    /** 事件上行：蒸馏主题变更。 */
    override fun onDistillTopicChange(value: String) {
        distillTopic = value
    }

    /** 事件上行：关闭蒸馏弹窗（蒸馏进行中不允许关闭）。 */
    override fun closeDistill() {
        if (!distillBusy) showDistill = false
    }

    /**
     * 批次 E：Link 页单一不可变 UiState（状态下流）。
     * 设备发现、协议探活、HA/ROS2/Tailscale 全部汇总，页面只读它。
     */
    val linkUiState: LinkUiState by derivedStateOf {
        val h = hub
        LinkUiState(
            devices = devices,
            scanning = scanning,
            manualAddress = manualAddress,
            linkProbes = linkProbes,
            haUrl = haUrl,
            haToken = haToken,
            haEntities = haEntities,
            haStatus = haStatus,
            haBusy = haBusy,
            mdnsBusy = mdnsBusy,
            tailscaleAvailable = tailscaleAvailable,
            tailscaleNote = tailscaleNote,
            ros2Url = ros2Url,
            ros2Status = ros2Status,
            a11yGranted = h.a11yGranted,
            taskBusy = h.task.busy,
            skillTotal = h.skillTotal
        )
    }

    /** 批次 F4：连接页动作契约实现——把页面指令转成既有指令链。 */
    override fun sendText(text: String) {
        send(text)
    }

    /** 事件上行：手动地址输入变更（页面不再直接写状态）。 */
    override fun onManualAddressChange(value: String) {
        manualAddress = value
    }

    // 武器库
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
    /** 行业对标：GB/T 4754—2017 97 大类 + ISIC Rev.4 88 division 覆盖自检结果。 */
    var industryAuditResult by mutableStateOf("")
        private set
    var industryAuditRunning by mutableStateOf(false)
        private set
    /** 行业卡：GB/T 4754—2017 全部 97 个大类的逐类手写实战卡（只读资产）。 */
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
    /** 2.0.4：一键全系统自我体检报告（意识页/开发者诊断展示）。 */
    var selfAuditReport by mutableStateOf("")
        private set
    var selfAuditRunning by mutableStateOf(false)
        private set
    var toolResult by mutableStateOf<String?>(null)
    /** 按工具 id 隔离输出，避免一个工具的结果串到所有工具卡下面。 */
    var toolResults by mutableStateOf<Map<Long, String>>(emptyMap())
        private set
    var arsenalTab by mutableStateOf(0)

    // 连接
    var devices by mutableStateOf<List<DeviceEntry>>(emptyList())
        private set
    var scanning by mutableStateOf(false)
        private set
    var manualAddress by mutableStateOf("")

    // 设置
    var voiceEnabled by mutableStateOf(true)
        private set
    var swarmEnabled by mutableStateOf(true)
        private set
    var autoLearn by mutableStateOf(true)
        private set
    var speechRate by mutableFloatStateOf(1.0f)
        private set
    var showSettings by mutableStateOf(false)

    // 高危确认
    var pendingClear by mutableStateOf(false)

    // 统一高危确认：仅 转账资金 / 清空数据库 / 未签名强行接入底层
    var pendingRiskText by mutableStateOf<String?>(null)
    var pendingRiskKind by mutableStateOf<com.shadow.allthings.security.HighRiskKind?>(null)
        private set
    private var confirmedRiskBypass: com.shadow.allthings.security.HighRiskKind? = null
    private var confirmedRiskText: String? = null
    private var confirmedRiskAt: Long = 0L
    /** 仅本次 send() 调用内有效的执行资格，函数结束即失效。 */
    private var riskApprovedForThisSend: Boolean = false
    private var pendingRiskScript: String? = null
    private var pendingRiskRuntime: String? = null
    private val engineSession = com.shadow.allthings.runtime.EngineSessionState()

    fun capabilityOn(id: String): Boolean =
        com.shadow.allthings.core.CapabilityGuard.isOn(id)

    override fun note(text: String) {
        appendShadow(text)
    }

    /** ERROR 态手动恢复：重走三路握手，真实读取成功后自动回到 READY（读不到才保持 EMPTY/ERROR）。 */
    fun retryHub() {
        viewModelScope.launch(Dispatchers.IO) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                com.shadow.allthings.core.GlobalUiActions.handshake(getApplication(), appRuntime)
            }
        }
    }

    fun confirmPendingRisk() {
        val text = pendingRiskText ?: return
        val kind = pendingRiskKind
        val script = pendingRiskScript
        val runtime = pendingRiskRuntime
        pendingRiskText = null
        pendingRiskKind = null
        pendingRiskScript = null
        pendingRiskRuntime = null
        if (script != null && kind != null) {
            // 脚本确认不再把原始代码丢回 NLU：冻结计划 → 一次性令牌校验 → 直接恢复原脚本执行
            val plan = com.shadow.allthings.runtime.PlanStore.freeze(
                input = script, steps = listOf("script:${runtime ?: "python"}"),
                script = script, runtime = runtime ?: "python", risk = kind
            )
            val token = com.shadow.allthings.runtime.PlanStore.issueApproval(plan, kind)
            // P1：令牌不在此刻消费；只在 executeScript 真正要跑高危脚本前一刻消费
            executeScript(script, runtime ?: "python", confirmed = true, approvalToken = token)
            return
        }
        confirmedRiskBypass = kind
        // 审批令牌与具体文本 + 90 秒时效绑定：换一句话绝不继承，超时自动作废
        confirmedRiskText = text
        confirmedRiskAt = System.currentTimeMillis()
        send(text)
    }

    fun cancelPendingRisk() {
        pendingRiskText = null
        pendingRiskKind = null
        pendingRiskScript = null
        pendingRiskRuntime = null
        clearRiskBypass()
        if (digitalLife.finishIfActive(false, "已取消高风险操作") != null) syncDigitalLife()
    }

    /** 令牌只对「同一句话 + 90 秒内」有效；任何早退/换句/超时都必须清零，杜绝泄漏。 */
    private fun clearRiskBypass() {
        confirmedRiskBypass = null
        confirmedRiskText = null
        confirmedRiskAt = 0L
    }

    private fun bypassValidFor(kind: com.shadow.allthings.security.HighRiskKind?, text: String): Boolean =
        kind != null &&
            confirmedRiskBypass == kind &&
            confirmedRiskText == text &&
            System.currentTimeMillis() - confirmedRiskAt <= 90_000L

    var resourceNote by mutableStateOf("")
        private set

    // ---------- 生命体征（电量/温度/内存/充电） ----------
    var batteryPercent by mutableIntStateOf(100)
        private set
    var thermalStatus by mutableIntStateOf(0)
        private set
    var memAvailMb by mutableLongStateOf(0L)
        private set
    var charging by mutableStateOf(false)
        private set

    // ---------- 助手记忆 / 屏幕上下文 ----------
    var assistMemNote by mutableStateOf("暂无记忆，聊天里说「我叫…」「我喜欢…」就会记住")
        private set
    var screenNote by mutableStateOf("")
        private set
    var screenBusy by mutableStateOf(false)
        private set

    fun refreshAssistMemory() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val items = com.shadow.allthings.memory.PreferenceMemory.all(getApplication())
            assistMemNote = if (items.isEmpty()) {
                "暂无记忆，聊天里说「我叫…」「我喜欢…」就会记住"
            } else {
                items.joinToString("；") { it.value }
            }
        }
    }

    fun clearAssistMemory() {
        com.shadow.allthings.memory.PreferenceMemory.clear(getApplication())
        refreshAssistMemory()
    }

    /** 设置页「读一次屏幕」：验证截屏权限与 OCR 是否可用。 */
    fun readScreenOnce() {
        if (screenBusy) return
        screenBusy = true
        screenNote = "正在读取…"
        viewModelScope.launch {
            val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { com.shadow.allthings.assistant.ScreenContext.read() }.getOrNull()
            screenNote = when {
                snap == null -> "读取失败：未授权截屏或画面无文字"
                else -> "读到 ${snap.blocks} 块文字：${snap.text.take(80)}…"
            }
            if (snap != null) {
                val labels = snap.text.split(Regex("\\s+")).filter { it.isNotBlank() }
                digitalLife.observeScreen(
                    UnifiedScreenState.from(
                        packageName = AccessibilityBridge.currentPackage(),
                        labels = labels,
                        clickableCount = 0,
                        editableCount = 0,
                        fingerprint = "ocr-${snap.blocks}-${snap.text.length}"
                    )
                )
                syncDigitalLife()
            }
            screenBusy = false
        }
    }

    fun refreshVitals() {
        if (!appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val s = appRuntime.guard.snapshot()
            batteryPercent = s.batteryPercent
            thermalStatus = s.thermalStatus
            memAvailMb = s.availableMemMb
            charging = s.charging
            // 第 32 卡·血液：电池温度/热等级/可用内存动态调度策略
            if (com.shadow.allthings.core.CapabilityGuard.isOn("env_omni")) {
                val blood = com.shadow.allthings.sensing.EnvOmniHub.currentBloodPolicy(getApplication())
                resourceNote = "${appRuntime.guard.currentPolicy().note}；${blood.note}"
            }
            // 4.0.0：身体读数统一进入唯一权威源（身体快照 + 生命节律相位 + 晨昏反思简报）
            if (appRuntime.ready) {
                com.shadow.allthings.core.GlobalUiActions.publishBody(
                    appRuntime,
                    batteryPercent = s.batteryPercent,
                    thermalStatus = s.thermalStatus,
                    charging = s.charging,
                    online = network.online,
                    accessibilityReady = a11yReady,
                    availableMemMb = s.availableMemMb,
                    peripherals = currentPeripherals()
                )
            }
        }
    }

    /** 当前真实连接的外设摘要（USB/BLE/HID/MQTT/ROS2/Shizuku 等），未连接不虚标。 */
    private fun currentPeripherals(): List<String> = buildList {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            appRuntime.usb?.let { if (it.status() != "未接入 USB 设备") add("USB") }
            appRuntime.mqtt?.let { if (it.connected) add("MQTT") }
            appRuntime.ros2?.let { if (it.connected) add("ROS2") }
            appRuntime.btHid?.let { if (it.state == com.shadow.allthings.link.HidState.CONNECTED) add("蓝牙HID") }
            if (com.shadow.allthings.privilege.ShizukuBridge.state(getApplication()) ==
                com.shadow.allthings.privilege.ShizukuBridge.State.READY) add("Shizuku")
        }
    }

    // ---------- 真视觉（截图 + 本地 OCR） ----------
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
    var requestScreenPermission: (() -> Unit)? = null
    var requestAudioPermission: (() -> Unit)? = null
    var requestBlePermission: (() -> Unit)? = null

    // ---------- 图标模板（OpenCV） ----------
    var templates by mutableStateOf<List<com.shadow.allthings.vision.TemplateStore.Template>>(emptyList())
        private set
    var templateHits by mutableStateOf<List<com.shadow.allthings.vision.TemplateMatcher.Hit>>(emptyList())
        private set
    var templateMatchName by mutableStateOf("")
        private set
    var templateStatus by mutableStateOf("")
        private set

    // ---------- 诊断包 ----------
    var diagnosticsFile by mutableStateOf<File?>(null)
        private set
    var diagnosticsBusy by mutableStateOf(false)
        private set

    // ---------- 状态机挂机 ----------
    var gamePlanText by mutableStateOf(DEFAULT_GAME_PLAN)
    var gameGoalScene by mutableStateOf("")
    var gameMaxRounds by mutableIntStateOf(80)
    var gameRunning by mutableStateOf(false)
        private set
    var gameRound by mutableIntStateOf(0)
        private set
    var gameScene by mutableStateOf("未识别")
        private set
    var gameLog by mutableStateOf<List<String>>(emptyList())
        private set
    private var gameJob: kotlinx.coroutines.Job? = null

    // ---------- Home Assistant ----------
    var haUrl by mutableStateOf("")
        private set
    var haToken by mutableStateOf("")
        private set
    var haEntities by mutableStateOf<List<HaEntity>>(emptyList())
        private set
    var haStatus by mutableStateOf("未连接")
        private set
    var haBusy by mutableStateOf(false)
        private set
    var mdnsBusy by mutableStateOf(false)
        private set

    // ---------- 离线语音 ----------
    var asrReady by mutableStateOf(true)
        private set
    var voiceEngineStatus by mutableStateOf("端侧中文语音引擎已就绪（内置声学频谱字典 · 离线开箱即用）")
        private set
    var preferOfflineModel by mutableStateOf(true)
        private set

    // ---------- 全能助手中枢 ----------
    var openAssistant by mutableStateOf(false)
        private set
    var hubNote by mutableStateOf("助手中枢未装配")
        private set

    // ---------- 跨会话记忆流 ----------
    var memoryCount by mutableIntStateOf(0)
        private set
    var memoryNote by mutableStateOf("")
        private set

    /**
     * 构造函数必须"零依赖"：绝不在这里开数据库、加载 Chaquopy/OpenCV/语音引擎。
     * 真正的装配由 MainActivity 在首帧渲染完成后调用 [onGraphReady]。
     */
    init {
        // 只放不会抛异常的默认值，保持纯黑启动页可渲染
        viewModelScope.launch {
            com.shadow.allthings.core.GlobalUiStateHub.state.collect { hub = it }
        }
    }

    /**
     * 首帧之后调用：装配完成再读数据、挂监听。任何异常只记录在启动页，不再闪退。
     * 源码工程重写·批次A：整段初始化下沉 Dispatchers.IO，
     * 首屏后不再有主线程同步查库（chats.recent / devices.all）、读盘（ocrTerms / avatar）与自检。
     */
    fun onGraphReady() {
        viewModelScope.launch(Dispatchers.IO) { onGraphReadyInternal() }
    }

    private fun onGraphReadyInternal() {
        if (!appRuntime.ready) {
            bootError = appRuntime.bootErrors.joinToString("；").ifBlank { "核心存储未就绪" }
            return
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            messages = appRuntime.chats.recent(60)
            library = KnowledgeLibrary.TROUBLESHOOTING
            // 首屏统计由后台 IO 实时刷新；主线程绝不触发 1.16 GB 镜像哈希校验
            kbLoadDone = true
            kbProgress = 1f
            capabilityDeckExpanded = false
            totalCapabilities = com.shadow.allthings.core.CapabilityRegistry.all.size
            totalDisciplines = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                com.shadow.allthings.lab.UniversalDisciplineEngine.disciplines.size
            }.getOrDefault(118)
            devices = appRuntime.devices.all()
            network = appRuntime.network.state.value
            a11yReady = AccessibilityBridge.isReady()
            wasA11yReady = a11yReady
            onboardingVisible = com.shadow.allthings.ui.controllers.A11yOnboardingController
                .onboardingVisible(appRuntime.settings.onboardingDone)
            if (appRuntime.ready) resourceNote = appRuntime.guard.currentPolicy().note
            refreshVitals()
            voiceEnabled = appRuntime.settings.voiceEnabled
            swarmEnabled = appRuntime.settings.swarmEnabled
            autoLearn = appRuntime.settings.autoSkillLearn
            speechRate = appRuntime.settings.speechRate
            haUrl = appRuntime.settings.haBaseUrl
            haToken = appRuntime.settings.haToken
            preferOfflineModel = appRuntime.settings.preferOfflineModel
            remoteMcpUrl = appRuntime.settings.remoteMcpUrl
            remoteSshTarget = appRuntime.settings.remoteSshTarget
            visionReady = VisionHub.isCaptureReady()
            visionFrame = VisionHub.latestFrame
            visionBitmap = VisionHub.latestBitmap
            asrReady = appRuntime.asr.isReady()
            voiceEngineStatus = appRuntime.asr.status()
            loadAvatar()
            distillAutoOn = appRuntime.settings.distillAutoEnabled
            ros2Url = appRuntime.settings.ros2Url
            x402Price = appRuntime.settings.x402Price
            x402Wallet = appRuntime.settings.x402Wallet
            com.shadow.allthings.vision.OcrEngine.setLexicon(
                com.shadow.allthings.vision.ResourcePackManager.ocrTerms(getApplication())
            )
            capabilityStates = com.shadow.allthings.core.CapabilityRegistry.all.associate { card ->
                card.id to appRuntime.settings.capabilityEnabled(card.id, card.defaultOn)
            }
            refreshTailscale()
            refreshX402()
            setupAssistant()
            // v2.3.0：把真实本机执行回调挂到 GlobalOsTerminalHub，保证工具调用不假成功
            ensureTerminalAdapterWired()
            refreshOssParity()
            // 首帧后按需异步加载：不阻塞 0.2 秒直进主页
            viewModelScope.launch(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshCatalogStats() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { reloadKbSync() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshArsenal() }
                // 冷启动恢复定时工作流：强杀/重启后系统 Alarm 会被清空，这里按持久化工作流重新排程
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val savedWorkflows = appRuntime.workflows.all()
                    if (savedWorkflows.isNotEmpty()) appRuntime.alarms.rescheduleAll(savedWorkflows)
                }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshMemory() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshDex() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshTemplates() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshResourcePacks() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshFfmpeg() }
                // 五步毫秒级同步：权限服务 + 加密库 + 只读镜像 三路握手，一次灌入全局 StateFlow
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    com.shadow.allthings.core.GlobalUiActions.handshake(getApplication(), appRuntime)
                    com.shadow.allthings.core.GlobalUiActions.publishMemoryMode()
                    com.shadow.allthings.core.GlobalUiActions.publishAdapterActive(false)
                }
            }

            appRuntime.voice.onPartial = { partialText = it }
            appRuntime.voice.onFinal = { acceptVoiceText(it, "系统识别") }
            appRuntime.voice.onError = {
                // 系统语音服务不可用时不报错抢停：内置端侧引擎仍在听
                if (!voiceListening) voiceHint = it
            }
            // 5.6.2 语音流式编排真实接入：部分结果先上屏、首句先出声、barge-in、会话互斥。
            // 对标 MobileClaw VoiceInput/TextToSpeech + PalmClaw SessionTurnCoordinator。
            com.shadow.allthings.voice.VoiceStreamBridge.attach(
                appRuntime.voice, appRuntime.settings,
                onPartial = { partialText = it },
                onNotice = { voiceHint = it }
            )

            appRuntime.asr.onPartial = { partialText = it }
            appRuntime.asr.onFinal = { acceptVoiceText(it, "内置端侧引擎") }
            appRuntime.asr.onError = {
                if (!voiceListening) voiceHint = it
            }
            // 端侧声学频谱字典后台预热：首次说话无需等待
            viewModelScope.launch {
                withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        appRuntime.asr.warmup()
                    }
                }
                asrReady = appRuntime.asr.isReady()
                voiceEngineStatus = appRuntime.asr.status()
            }
            // 免提识别文字实时入主聊天区并直通博士大脑（走完整 send 主链路）
            com.shadow.allthings.voice.HandsFreeService.onUserSpeech = { text ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    if (handsFreeOn) send(text)
                }
            }
            com.shadow.allthings.voice.HandsFreeService.onPartial = { text ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    if (handsFreeOn) partialText = text
                }
            }
            com.shadow.allthings.voice.HandsFreeService.onAssistantReply = { user, reply ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    val now = System.currentTimeMillis()
                    messages = messages + ChatMessage(0, ChatMessage.ROLE_USER, user, now) +
                        ChatMessage(0, ChatMessage.ROLE_SHADOW, reply, now + 1)
                }
            }
            com.shadow.allthings.voice.HandsFreeService.onState = { runningNow, message ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    handsFreeOn = runningNow
                    if (!message.isNullOrBlank()) {
                        careNote = message
                        appendShadow("🎙 $message")
                    }
                }
            }

            appRuntime.haSocket.onStatus = { _, message ->
                viewModelScope.launch { haStatus = message }
            }
            appRuntime.haSocket.onEntityState = { entity ->
                viewModelScope.launch {
                    haEntities = haEntities.map {
                        if (it.entityId == entity.entityId) entity.copy(name = it.name) else it
                    }
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { com.shadow.allthings.sensing.EnvOmniHub.observeHa(listOf(entity)) }
                }
            }

            viewModelScope.launch {
                appRuntime.network.state.collect { network = it }
            }
            // 后台点火进度 → UI：技能库灌完自动刷新武器库，不阻塞首帧
            viewModelScope.launch {
                appRuntime.dexProgress.collect { dexProgress = it }
            }
            viewModelScope.launch {
                appRuntime.kbError.collect { kbErrorNote = it }
            }
            viewModelScope.launch {
                appRuntime.warmupDone.collect { done ->
                    if (done) {
                        viewModelScope.launch(Dispatchers.IO) {
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshArsenal() }
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshDex() }
                        }
                    }
                }
            }
            val queued = pendingSendAfterReady
            pendingSendAfterReady = null
            if (!queued.isNullOrBlank()) {
                viewModelScope.launch {
                    delay(80)
                    send(queued)
                }
            }
            refreshPermissionStatus()
        }.onFailure {
            bootError = "初始化失败：${it.javaClass.simpleName}: ${it.message}"
        }
    }

    override fun onResume() {
        // 权限总控台不依赖知识库预热完成：先刷新/推进，再处理 Graph 相关状态
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { resumePermissionGuide() }
        if (!appRuntime.ready) return
        val nowA11y = AccessibilityBridge.isReady()
        // 从系统无障碍设置页返回：授权成功瞬间自动变绿并跑一次自检写入【实时执行日志】
        val transition = com.shadow.allthings.ui.controllers.A11yOnboardingController.onResume(wasA11yReady, nowA11y) {
            val probe = com.shadow.allthings.core.CapabilityProbe.test("a11y_screen", getApplication(), appRuntime)
            (if (probe.ok) "通过：" else "未通过：") + probe.detail
        }
        a11yReady = nowA11y
        wasA11yReady = nowA11y
        // 无障碍真实状态回写唯一权威源，六个页面同时重绘，绝不再出现「顶部未授权、日志已在线」的矛盾
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.core.GlobalUiActions.syncA11y(
                if (nowA11y) "看屏操控已授权" else "看屏操控未授权：去系统设置开启无障碍"
            )
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            viewModelScope.launch(Dispatchers.IO) {
                com.shadow.allthings.core.GlobalUiActions.refresh(appRuntime)
            }
        }
        transition.selfCheckLine?.let { line ->
            capabilityNotes = capabilityNotes + ("a11y_screen" to (if (nowA11y) "✓ 已授权并完成自检" else "✗ 自检未通过"))
            auditAndRefresh("a11y", if (transition.becameReady) "授权成功自检" else "无障碍状态", line)
            appendShadow(line)
        }
        visionReady = VisionHub.isCaptureReady()
        appRuntime.network.refresh()
        if (appRuntime.ready) resourceNote = appRuntime.guard.currentPolicy().note
        ghostPipOn = com.shadow.allthings.vision.GhostPipService.isRunning
        if (devices.isEmpty()) devices = appRuntime.devices.all()
        // 从系统授权页切回来：立刻刷新所有「绿灯」并衔接被权限打断的任务
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshCtBridge() }
        val pending = pendingResume
        pendingResume = null
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { pending?.invoke() }
    }

    /** 被权限打断的任务：用户从系统页返回后自动续跑。 */
    private var pendingResume: (() -> Unit)? = null

    // ---------- 对话 ----------

    /**
     * 对话入口（源码工程重写·批次A）：点击后主线程立即返回，
     * 话语分析、高危判定、命令分发等整条预处理链路统一下沉到 Dispatchers.Default，
     * 界面线程不再同步执行重活；状态依旧写回 Compose Snapshot，由界面订阅刷新。
     */
    fun send(textOverride: String? = null) {
        viewModelScope.launch(Dispatchers.Default) { sendInternal(textOverride) }
    }

    private suspend fun sendInternal(textOverride: String? = null) {
        val fixed = com.shadow.allthings.dialog.SpeechFixups.fix((textOverride ?: input).trim())
        // 第 30 卡：口语理解——去口头禅、补全省略主语/动词，自动还原真实意图
        val composed = if (com.shadow.allthings.core.CapabilityGuard.isOn("voice_persona")) {
            com.shadow.allthings.voice.ColloquialUnderstanding.analyze(fixed).completed
        } else fixed
        // P1-8：超长输入截断至 4096 字符，避免主线程被百万字文本拖死
        val rawText = if (composed.length > 4096) composed.take(4096) else composed
        if (rawText.isBlank()) return
        // 专家芯片：已召唤的专家优先接单，走它绑定的真实本地执行器（不经主脑分流）
        if (pinnedExpert != null) {
            input = ""
            sendToPinnedExpert(rawText)
            return
        }
        // v5.1 阶段 7：数字人条件反射弧 + 全脑工作空间广播（只做观测与遥测，不改变原有业务分支）
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            if (com.shadow.allthings.omni.OmniCapabilityFabric.isReady()) {
                com.shadow.allthings.omni.OmniCapabilityFabric.observeUtterance(rawText)
                com.shadow.allthings.omni.OmniCapabilityFabric.broadcastInteraction("interaction.user", rawText)
            }
        }
        // v5.0.0 P1 统一话语引擎：抢占、指代、槽位超时、情绪、语义上下文一次收口
        val discourseState = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            deepDiscourse.analyze(
                rawText,
                source = "chat",
                history = com.shadow.allthings.runtime.ConversationKernel.history(),
                busy = com.shadow.allthings.runtime.ConversationKernel.isInFlight() || thinking
            )
        }.getOrElse {
            val d = tacticalBrain.submit(
                com.shadow.allthings.voice.AgileTacticalBrain.Input(rawText, source = "chat"),
                busy = com.shadow.allthings.runtime.ConversationKernel.isInFlight() || thinking,
                extraHistory = com.shadow.allthings.runtime.ConversationKernel.history()
            )
            com.shadow.allthings.voice.DiscourseState(
                rawText = rawText, canonicalText = d.effectiveText.ifBlank { rawText }, contextualText = d.effectiveText.ifBlank { rawText },
                intent = com.shadow.allthings.voice.DiscourseIntent.CHAT,
                emotion = com.shadow.allthings.voice.DiscourseEmotion("平静", 0.2f),
                mode = d.mode, actionKind = d.actionKind, resolvedReference = d.resolvedReference,
                cancelledPrevious = d.cancelledPrevious, pendingSlotQuestion = null,
                pendingSlotExpired = false, pendingSlotFilled = false,
                prosody = com.shadow.allthings.voice.RealtimeHumanDialogEngine.ProsodyPlan(
                    rawText, rawText, d.speechRate, 1f, d.maxBreathMs, false, listOf(rawText)
                ),
                epoch = d.epoch, reasons = d.reasons
            )
        }
        if (discourseState.cancelledPrevious) {
            com.shadow.allthings.runtime.ConversationKernel.preempt()
            runCatching { appRuntime.voice.stopSpeaking() }
        }
        val text = discourseState.canonicalText.ifBlank { rawText }
        if (text.isBlank()) return
        if (appRuntime.ready) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                appRuntime.living.soul.observeUserText(rawText)
                appRuntime.living.soul.record(
                    com.shadow.allthings.living.WorldOrgan.BRAIN, "user_input", rawText, source = "chat"
                )
            }
        }
        // 首帧秒开：核心还在后台预热时先把用户这句话排队，就绪后自动发送，绝不静默吞掉
        if (!appRuntime.ready) {
            pendingSendAfterReady = text
            input = ""
            appendShadow("⏳ 本地核心预热中，已排队；就绪后自动发送。")
            return
        }
        // 1.16.7 单飞互斥：上一条还在思考/执行时不允许并发 send 互相踩状态
        if (!com.shadow.allthings.runtime.ConversationKernel.tryEnter()) {
            // v5.2.6 插话打断：真人改口必须立刻生效——抢占上一轮（释放单飞锁 + 清空旧待填槽 + 停掉模型流），
            // 再让新指令进入；不再回一句「上一条还在处理中」把新指令吞掉。
            com.shadow.allthings.runtime.ConversationKernel.preempt()
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                if (appRuntime.ready) appRuntime.brain.bargeIn()
            }
            thinking = false
            if (!com.shadow.allthings.runtime.ConversationKernel.tryEnter()) {
                note("上一条还在处理中，请稍候；需要中断可先点停止或说“取消”。")
                return
            }
        }
        input = ""
        partialText = ""
        activeKernelTurn = null
        // 新一轮对话开始：旧任务卡不再残留，等待本次目标重新规划
        digitalLife.clear()
        syncDigitalLife()
        messages = messages + ChatMessage(0, ChatMessage.ROLE_USER, text, System.currentTimeMillis())
        // 统一高危门禁：仅 3 类操作需要确认，其余全部一路绿灯
        riskApprovedForThisSend = false
        val risk = com.shadow.allthings.security.HighRiskPolicy.classify(text)
        if (risk != null && !bypassValidFor(risk, text)) {
            clearRiskBypass()
            pendingRiskText = text
            pendingRiskKind = risk
            pendingRiskScript = null
            pendingRiskRuntime = null
            com.shadow.allthings.runtime.ConversationKernel.exit()
            return
        }
        if (risk != null) {
            // 令牌在此刻消费；本次调用内的执行资格用 per-call 布尔承接，绝不跨消息保留
            riskApprovedForThisSend = true
            clearRiskBypass()
        }
        // 数字生命「博士」：信息不全时像人一样先追问，不硬猜、不乱执行
        val clarify = DigitalPersona.clarifyQuestion(text)
        if (clarify != null) {
            appendShadow(clarify)
            speakAsDigital(clarify)
            com.shadow.allthings.runtime.ConversationKernel.exit()
            return
        }
        // 4.0.0：快思考交给 AgileTacticalBrain；深度/复杂/显式会诊问题自动拉起博士议会
        val councilProbe = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            appRuntime.living.council
        }.getOrNull()
        val explicitCouncil = text.contains("会诊") || text.contains("博士议会") || text.contains("议会圆桌")
        val directLookup = text.trim().removePrefix("帮我").removePrefix("请").removePrefix("麻烦").trim().let {
            it.startsWith("查百科") || it.startsWith("问百科") || it.startsWith("查知识库") || it.startsWith("问知识库")
        }
        val autoCouncil = councilProbe?.shouldConvene(text) == true && text.length >= 34 && !directLookup
        if (explicitCouncil || autoCouncil) {
            runCouncilDiagnosis(text)
            com.shadow.allthings.runtime.ConversationKernel.exit()
            return
        }
        // v5.0.0 P0：统一生命内核回合（串联世界/底座/UI状态/DAG/门禁/轨迹，并复用本轮统一话语状态）
        val kernelTurn = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            if (appRuntime.ready) {
                appRuntime.lifeKernel.begin(
                    text = rawText,
                    source = "chat",
                    history = com.shadow.allthings.runtime.ConversationKernel.history(),
                    busy = com.shadow.allthings.runtime.ConversationKernel.isInFlight(),
                    discourseOverride = discourseState
                )
            } else null
        }.getOrNull()
        activeKernelTurn = kernelTurn
        if (handleExpertCommand(text)) { com.shadow.allthings.runtime.ConversationKernel.exit(); return }
        if (handleOmniV5Intent(text)) { com.shadow.allthings.runtime.ConversationKernel.exit(); return }
        if (handleGlobalOsIntent(text)) { finishActiveKernel("global os intent"); com.shadow.allthings.runtime.ConversationKernel.exit(); return }
        if (handleEmbodimentIntent(text)) { com.shadow.allthings.runtime.ConversationKernel.exit(); return }
        if (handleUniversalA11yIntent(text)) { com.shadow.allthings.runtime.ConversationKernel.exit(); return }
        if (handleVoicePersonaCommand(text)) { com.shadow.allthings.runtime.ConversationKernel.exit(); return }
        val localBefore = messages.size
        if (handleLocalCommand(text)) {
            // 本地指令也要开口回复：把本轮新增的最后一条影子消息交给语音播报
            messages.drop(localBefore).lastOrNull { it.role == ChatMessage.ROLE_SHADOW }?.content?.let {
                if (it.isNotBlank()) speakAsDigital(it)
            }
            com.shadow.allthings.runtime.ConversationKernel.exit()
            return
        }
        if (handleCareerIntent(text)) { com.shadow.allthings.runtime.ConversationKernel.exit(); return }
        val userHistory = com.shadow.allthings.runtime.ConversationKernel.history()
        com.shadow.allthings.runtime.ConversationKernel.remember(text)
        synchronized(recentUserQueries) {
            recentUserQueries.add(text)
            if (recentUserQueries.size > 6) recentUserQueries.removeAt(0)
        }
        // v5.2.4 P0：动作句先过「执行路由」——能真动手就直接执行，不再只回一句模板。
        // 真机复现：主聊天只走 LocalBrain 规则 NLU，动作句被判成 GREETING/知识检索，
        // 于是「叫他做事他不做」。这里把 OmniAssistantHub 的多步/器官/设备执行前移，
        // 只在真正命中执行级（肌肉记忆/器官/系统/无障碍）时采用，知识级仍交回主链，避免抢答。
        if (looksLikeActionCommand(text)) {
            val hubReply = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                com.shadow.allthings.assistant.OmniAssistantHub.submit(
                    text, com.shadow.allthings.assistant.OmniAssistantHub.Source.TEXT
                )
            }.getOrNull()
            val executed = hubReply != null &&
                hubReply.level != com.shadow.allthings.assistant.OmniAssistantHub.Level.DIALOGUE &&
                hubReply.level != com.shadow.allthings.assistant.OmniAssistantHub.Level.KNOWLEDGE
            if (executed) {
                messages = messages + ChatMessage(0, ChatMessage.ROLE_SHADOW, hubReply.text, System.currentTimeMillis())
                finishActiveKernel("执行路由：${hubReply.level.label}", true)
                speakAsDigital(hubReply.text)
                com.shadow.allthings.runtime.ConversationKernel.exit()
                return
            }
        }
        // 明确的本地确定性指令（动作/知识库/定时/时间/问候）直接走唯一主脑链路，
        // 不进入学科引擎与联网异步路由，避免「打开设置」「现在几点了」被误判成学科/学术问题而超时或答非所问。
        if (isDeterministicLocalCommand(text)) {
            activeKernelTurn = kernelTurn
            runMainChain(text)
            return
        }
        // 第 33 卡：全学科智能实验室——1.16.7 结构化多轮槽位 + 语义泛化路由
        // P1-8：路由整体调度到 Dispatchers.Default 后台协程，主线程不再做重语义计算
        if (com.shadow.allthings.core.CapabilityGuard.isOn("discipline_lab")) {
            viewModelScope.launch {
                try {
                    // v2.3.3：全学科总引擎优先处理显式学科名/目录/外置扩展学科，旧 24 引擎继续负责原有计算题兼容
                    val universal = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        com.shadow.allthings.lab.UniversalDisciplineEngine.route(text, userHistory.joinToString(" "))
                    }.getOrNull()
                    val explicitUniversal = universal != null && (
                        text.contains(universal.discipline.name) ||
                            text.contains(universal.discipline.code) ||
                            text.contains("全学科") || text.contains("学科总览") || text.contains("一级学科") ||
                            universal.discipline.externalSource.isNotBlank()
                        )
                    if (explicitUniversal && universal != null) {
                        runUniversalDiscipline(text, universal, userHistory)
                        return@launch
                    }
                    val decision = com.shadow.allthings.lab.OmniDisciplineLab.routeDetailedAsync(text, userHistory)
                    val labEngine = decision.engine
                    if (labEngine == null && universal != null) {
                        runUniversalDiscipline(text, universal, userHistory)
                        return@launch
                    }
                    if (labEngine != null) {
                        val online = network.online &&
                            com.shadow.allthings.core.CapabilityGuard.isOn("web_skills")
                        if (com.shadow.allthings.core.SemanticRouter.shouldEscalate(
                                decision.confidence, online,
                                com.shadow.allthings.core.SemanticRouter.isQuestionLike(text)
                            )
                        ) {
                            runSemanticRelay(text, labEngine, decision, userHistory)
                        } else {
                            runDisciplineLab(text, labEngine, decision, userHistory)
                        }
                        return@launch
                    }
                    activeKernelTurn = kernelTurn
                    runMainChain(text)
                } catch (t: Throwable) {
                    thinking = false
                    appendShadow("本地路由异常：${t.message ?: t.javaClass.simpleName}")
                    com.shadow.allthings.runtime.ConversationKernel.exit()
                }
            }
            return
        }
        activeKernelTurn = kernelTurn
        runMainChain(text)
    }

    /** 判定一句话是否属于确定性本地指令，必须由 LocalBrain 立即处理而非交给学科/联网异步路由。 */
    /**
     * 动作句判定：带明确动词或操作对象才算「要我动手」。
     * 只放行到执行路由，避免把「协程怎么用」「游戏阵容怎么选」这类知识问题当成动作去乱点。
     */
    private fun looksLikeActionCommand(text: String): Boolean {
        val t = text.trim()
        if (t.length < 2) return false
        if (t.contains("吗") || t.contains("怎么") || t.contains("为什么") || t.contains("是什么")) return false
        // 定时/闹钟句必须由主脑建真实 Alarm：句中的「执行/查知识库」会命中助手中枢的页面技能，
        // 被截成「已切到知识库页」，工作流永远不会被创建（真机 E2E 已复现）。
        val scheduling = listOf("每天", "定时", "到点", "整点", "定闹钟", "设闹钟")
        if (scheduling.any { t.contains(it) }) return false
        val verbs = listOf(
            "打开", "关闭", "点击", "点一下", "输入", "滑动", "上滑", "下滑", "左滑", "右滑",
            "返回", "回桌面", "回到桌面", "截屏", "截图", "发送", "发到", "发给", "切到", "切页",
            "运行", "执行", "自检", "清理", "静音", "音量", "亮度", "蓝牙", "WiFi", "wifi",
            "飞行模式", "挂断", "拨号", "打电话", "定闹钟", "设闹钟", "提醒我"
        )
        return verbs.any { t.contains(it) }
    }

    private fun isDeterministicLocalCommand(text: String): Boolean {
        // 显式全学科实验室/总引擎考题：必须交给 118 学科公式引擎，绝不能被 NluEngine 误判成技能/动作执行
        if (text.contains("全学科实验室") || text.contains("全学科总引擎")) return false
        // 显式「查知识库/问知识库」是本地七库检索指令：不走学科引擎，避免被历史学科上下文劫持（真机曾答成上一次的学科题）
        val polite = text.trim().removePrefix("帮我").removePrefix("请").removePrefix("麻烦").trim()
        if (polite.startsWith("查知识库") || polite.startsWith("问知识库")) return true
        val parsed = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.dialog.NluEngine().parse(text)
        }.getOrNull() ?: return false
        return when (parsed.intent) {
            ShadowIntent.OPEN_APP, ShadowIntent.UI_ACTION, ShadowIntent.INPUT_TEXT,
            ShadowIntent.LIST_KB, ShadowIntent.RUN_SKILL, ShadowIntent.STATUS, ShadowIntent.HELP,
            ShadowIntent.GREETING, ShadowIntent.SELF_INTRO, ShadowIntent.CLEAR_MEMORY,
            ShadowIntent.SCAN_LAN, ShadowIntent.DEVICE_PROBE, ShadowIntent.TOOL_RUN,
            ShadowIntent.WORKFLOW, ShadowIntent.SWARM, ShadowIntent.SCRIPT -> true
            ShadowIntent.SEARCH_KB ->
                text.contains("知识库") && !text.contains("公式") && !text.contains("全学科")
            ShadowIntent.SCHEDULE ->
                text.contains("每天") || text.contains("定时") || text.contains("闹钟") || text.contains("到点")
            ShadowIntent.TIME_DATE ->
                text.length <= 12 && Regex("(几点|几号|星期几|周几|现在时间|当前时间|今天几)").containsMatchIn(text)
            else -> false
        }
    }

    /** 主链路：多跳推理 / 主脑回复 / 四阶求知（P1-8 抽出，供后台路由协程回调）。 */
    private fun runMainChain(text: String) {
        // 第 28 卡：复杂因果/逻辑题走纯本地五步多跳推理，并实时驱动思维链
        if (com.shadow.allthings.core.CapabilityGuard.isOn("multi_hop_reason") && isReasoningQuestion(text)) {
            runMultiHop(text)
            finishActiveKernel("多跳推理", true)
            return
        }
        thinking = true
        // 任务就绪态写入唯一权威源：所有页面顶部的「运行中/待命」同源同步
        com.shadow.allthings.core.GlobalUiActions.taskStart("正在处理：${text.take(24)}", "本地推理链路已启动")
        chainTitle = "思维链 · 实时推演"
        val routeSummary = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.omni.StructuredRoutePlanner.plan(
                com.shadow.allthings.omni.RouteRequest(
                    goal = text,
                    env = com.shadow.allthings.omni.RouteEnvironment.fromRuntime(appRuntime)
                )
            ).takeIf { it.primary.channel != com.shadow.allthings.omni.RouteChannel.UNROUTABLE }
                ?.summary().orEmpty()
        }.getOrDefault("")
        chainSteps = buildList {
            if (routeSummary.isNotBlank()) add("⓪ 结构化路由：$routeSummary")
            add("① 解析意图与实体：${text.take(40)}")
            add("② 只读系统镜像 + 加密用户库双库联合检索")
            add("③ 技能卡 / 职业卡 / 对话百科召回")
        }
        viewModelScope.launch {
            try {
                // 批次 C：把工具调用结果接进对话里的「深度思考」步骤展示
                var toolStepsForChain: List<String> = emptyList()
                val reply = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        // ToolCall 工具挂载总线：若输入/模型输出含标准工具调用，先真实查 593,775 知识镜像 /
                        // 24,584 专家团 / 官方 SOP / 本地终端，再把真实执行结果交给大脑组织答复。
                        val deps = appRuntime.toolCallDeps
                        val toolResults = if (deps != null) {
                            com.shadow.allthings.omni.ShadowToolCallBus.runTurn(text, deps)
                        } else emptyList()
                        toolStepsForChain = toolResults.map { r ->
                            "🔧 " + r.name + "：" + (if (r.ok) "成功" else "失败") +
                                " · " + r.content.replace("\n", " ").take(48)
                        }
                        val toolContext = toolResults.joinToString("\n\n") { "[工具 ${it.name}]\n${it.content}" }
                        val grounded = if (toolContext.isBlank()) text else "$text\n[工具真实执行结果]\n$toolContext"
                        appRuntime.brain.reply(grounded)
                    }.getOrElse {
                        BrainReply("本地主脑异常：${it.message}", ShadowIntent.UNKNOWN)
                    }
                }
                if (toolStepsForChain.isNotEmpty()) chainSteps = chainSteps + toolStepsForChain
                chainSteps = chainSteps + "④ 本地推理生成候选答复（${reply.text.length} 字）"
                // 数字生命「博士」：把答复拆成任务卡与成功条件，并统一为冷静专业口吻
                val digitalPlan = DigitalPlanner.plan(
                    input = text,
                    actions = reply.actions.map { ActionSpec(it.type.name, it.target, it.value, it.expect) },
                    skillTitle = reply.skill?.name,
                    hasScript = reply.script != null,
                    scriptRuntime = reply.runtime,
                    hasSchedule = reply.scheduleAt != null,
                    scheduleDaily = reply.scheduleDaily,
                    intent = reply.intent.name
                )
                if (digitalPlan != null) digitalLife.begin(digitalPlan) else digitalLife.clear()
                syncDigitalLife()
                val styledReply = DigitalPersona.style(reply.text)
                messages = messages + ChatMessage(0, ChatMessage.ROLE_SHADOW, styledReply, System.currentTimeMillis())
                finishActiveKernel(styledReply, reply.intent != ShadowIntent.UNKNOWN)
                thinking = false
                // 1.16.7 AnswerPipeline：UNKNOWN 或 SEARCH_KB 零命中都可转四阶；离线直接跳过不空等
                val kbEmpty = reply.intent == ShadowIntent.SEARCH_KB && reply.citations.isEmpty()
                if ((reply.intent == ShadowIntent.UNKNOWN || kbEmpty) && text.length >= 4 &&
                    reply.actions.isEmpty() && reply.script == null && reply.skill == null && network.online
                ) {
                    // v2.3.0：未知问题优先由博士自主上网检索、现学现用并沉淀本地大脑
                    chainTitle = "思维链 · 博士自主网页研究"
                    val webFinding = withContext(Dispatchers.IO) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                            researchOrchestrator().research(text, limit = 5, pageFetchLimit = 2, learn = true)
                        }.getOrNull()
                    }
                    if (webFinding != null && webFinding.hasEvidence) {
                        chainSteps = chainSteps + "⑤ WebResearchOrchestrator：多引擎检索 + 隔离净化 + 抽取式摘要"
                        appendShadow("🌐 " + webFinding.render() + if (webFinding.learned) "\n🧠 已沉淀进本地大脑（知识晋升池 + 四层记忆）。" else "")
                        if (webFinding.learned) {
                            lifeMemory.remember(
                                layer = com.shadow.allthings.life.MemoryLayer.WORKING,
                                content = "${webFinding.query} → ${webFinding.keyPoints.firstOrNull().orEmpty()}",
                                source = "user",
                                verified = true,
                                tags = setOf("web-research")
                            )
                        }
                    } else {
                        chainTitle = "思维链 · 四阶求知中"
                        val quest = executeFourStageQuest(text)
                        if (quest != null && quest.ok) {
                            chainSteps = chainSteps + quest.stages.map {
                                "阶${it.stage} ${it.title}：${it.status} · ${it.detail.take(36)}"
                            } + "四阶求知完成：已获得可核验摘要"
                            appendShadow("🌐 四阶求知结果：\n${quest.finalAnswer}")
                            val safeToStore = com.shadow.allthings.runtime.WebContentIsolator.isUsable(quest.finalAnswer, 40) &&
                                !com.shadow.allthings.runtime.WebContentIsolator.containsInjection(quest.finalAnswer)
                            if (safeToStore) {
                                val autoSaved = withContext(Dispatchers.IO) {
                                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                                        com.shadow.allthings.core.OmniNetAutoSync.syncKnowledge(
                                            question = text,
                                            answer = quest.finalAnswer,
                                            source = "four-stage:${text.take(40)}",
                                            titleOverride = text.take(60),
                                            runtime = appRuntime
                                        )
                                    }.getOrDefault(false)
                                }
                                if (autoSaved) {
                                    appendShadow("🧬 OmniNetAutoSync：本次高价值答案已自动查重写入七大知识库加密库（未复核）。")
                                    reloadKb()
                                }
                            } else {
                                chainSteps = chainSteps + "⑤ 网页内容未通过隔离校验，未写入知识库"
                            }
                        } else if (quest != null) {
                            chainSteps = chainSteps + quest.stages.map {
                                "阶${it.stage} ${it.title}：${it.status} · ${it.detail.take(36)}"
                            } + "四阶求知未获得可核验摘要，不编造"
                        }
                    }
                }
                chainTitle = "思维链 · 完成（${chainSteps.size} 步）"
                chips = if (reply.suggestions.isNotEmpty()) reply.suggestions
                else listOf("截屏", "下拉通知栏", "读屏", "自检")
                speakAsDigital(styledReply)
                if (!AccessibilityBridge.isReady() &&
                    reply.actions.any { AccessibilityBridge.requiresAccessibility(it.type) }
                ) {
                    val failDetail = "无障碍服务未开启，动作无法执行"
                    digitalLife.applyActionResult(false, failDetail, verified = false)
                    syncDigitalLife()
                    appendShadow(DigitalPersona.failure(text.take(24), failDetail, "请先在系统设置中开启无障碍服务，再重新发起任务。"))
                    return@launch
                }
                handleReply(text, reply)
                // 纯答复类任务：主脑答复已生成即视为完成
                val pureAnswer = reply.actions.isEmpty() && reply.skill == null && reply.script == null &&
                    reply.scheduleAt == null && reply.toolId == null && reply.intent != ShadowIntent.SWARM &&
                    reply.intent != ShadowIntent.SCAN_LAN && reply.intent != ShadowIntent.DEVICE_PROBE &&
                    reply.intent != ShadowIntent.CLEAR_MEMORY
                if (pureAnswer && digitalLife.task?.status == TaskStatus.RUNNING) {
                    digitalLife.markAllDone("答复已生成")
                    syncDigitalLife()
                }
                refreshMemory()
            } finally {
                com.shadow.allthings.core.GlobalUiActions.taskFinish("处理 ${text.take(24)}", ok = !thinking, detail = chainTitle)
                riskApprovedForThisSend = false
                com.shadow.allthings.runtime.ConversationKernel.exit()
            }
        }
    }

    private suspend fun handleReply(input: String, reply: BrainReply) {
        val risk = com.shadow.allthings.security.HighRiskPolicy.classify(input)
        // 只有本次 send() 内拿到令牌的高危动作才带 confirmed=true，其余一律走本机确认
        val confirmed = risk != null && riskApprovedForThisSend
        when {
            // 清库属于不可逆高危：一律走 pendingClear 的生物识别/密码闸门，不做简单确认直清
            reply.needsAuth -> pendingClear = true
            reply.script != null -> executeScript(reply.script, reply.runtime ?: "python", confirmed)
            reply.skill != null -> {
                busyLabel = "复用技能卡…"
                observeDigitalScreen()
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.chain.executeSkill(reply.skill, input, confirmed) }.getOrNull()
                }
                busyLabel = null
                observeDigitalScreen()
                val ok = result?.ok == true
                digitalLife.applyActionResult(ok, result?.detail ?: "技能复用异常", result?.verified == true)
                syncDigitalLife()
                appendShadow(
                    ActionRecovery.report(
                        title = "复用技能卡",
                        detail = result?.detail ?: "技能复用异常",
                        verified = result?.verified == true,
                        ok = ok
                    )
                )
                if (ok) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        appRuntime.memoryFlow.recordExperience(input, reply.actions.map { it.target })
                    }
                    refreshMemory()
                }
            }
            reply.actions.isNotEmpty() -> {
                val specs = reply.actions.map { ActionSpec(it.type.name, it.target, it.value, it.expect) }
                val taskTitle = input.trim().take(24).ifBlank { "屏幕任务" }
                val outcome = verifiedActionLoop.run(
                    title = taskTitle,
                    actions = specs,
                    observe = { observeDigitalScreen() },
                    allowRetry = risk == null && !confirmed,
                    execute = { attempt ->
                        busyLabel = if (attempt <= 1) "执行动作链…" else "动作链重试（第 $attempt 次）…"
                        val r = withContext(Dispatchers.IO) {
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                                appRuntime.chain.execute(input, reply.actions, confirmed)
                            }.getOrNull()
                        }
                        ActionAttemptOutcome(r?.ok == true, r?.detail ?: "动作链执行异常", r?.verified == true)
                    }
                )
                busyLabel = null
                digitalLife.applyActionResult(outcome.ok, outcome.detail, outcome.verified)
                syncDigitalLife()
                appendShadow(outcome.report)
                if (outcome.ok) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        appRuntime.memoryFlow.recordExperience(input, reply.actions.map { it.target })
                    }
                    refreshMemory()
                }
            }
            reply.scheduleAt != null -> {
                val time = appRuntime.brain.parseForUi(input).slot("time") ?: "08:00"
                val created = createWorkflowInternal(
                    time = time,
                    goal = reply.suggestions.firstOrNull() ?: input,
                    daily = reply.scheduleDaily,
                    onceAt = if (reply.scheduleDaily) null else reply.scheduleAt
                )
                if (created) {
                    digitalLife.finishIfActive(true, "定时工作流已创建", verified = true)
                } else {
                    digitalLife.finishIfActive(false, "定时工作流创建失败：时间或执行目标无法解析")
                }
                syncDigitalLife()
            }
            reply.intent == ShadowIntent.SCAN_LAN -> scanLan()
            reply.toolId != null -> {
                val tool = ToolRegistry.tools.firstOrNull { it.id == reply.toolId }
                if (tool == null) {
                    digitalLife.finishIfActive(false, "工具 #${reply.toolId} 不在注册表里")
                    syncDigitalLife()
                    appendShadow("工具 #${reply.toolId} 不在注册表里")
                } else {
                    busyLabel = "执行 ${tool.name}…"
                    val out = withContext(com.shadow.allthings.core.HeavyWork.dispatcher) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { ToolRegistry.execute(tool, appRuntime, "", confirmed) }
                            .getOrElse { "执行异常：${it.message}" }
                    }
                    busyLabel = null
                    val failed = out.startsWith("❌") || out.startsWith("🔐") || out.startsWith("⛔") ||
                        out.startsWith("执行异常") || out.startsWith("该工具需要参数") || out.startsWith("未知")
                    val detail = out.lineSequence().firstOrNull()?.take(100).orEmpty().ifBlank { "工具执行结束" }
                    digitalLife.finishIfActive(!failed, detail, verified = !failed)
                    syncDigitalLife()
                    appendShadow(DigitalPersona.style("🧰 ${tool.name}\n$out"))
                    if (failed) {
                        val advice = ActionRecovery.classify(out.take(160), verified = false, ok = false)
                        appendShadow("建议：${advice.advice}")
                    }
                    refreshPrivilege()
                }
            }
            reply.intent == ShadowIntent.DEVICE_PROBE -> {
                val address = appRuntime.brain.parseForUi(input).slot("address")
                if (address != null) {
                    probe(address)
                } else {
                    if (digitalLife.finishIfActive(false, "未识别到要探测的设备地址") != null) syncDigitalLife()
                }
            }
            reply.intent == ShadowIntent.SWARM -> {
                busyLabel = "蜂群并行执行…"
                runSwarm(input)
                busyLabel = null
            }
        }
    }

    // ---------- 职业卡对话调用 / 浏览器一键入库 / 运行期技能网补 ----------

    private fun handleCareerIntent(text: String): Boolean {
        val hasCardWord = text.contains("职业卡") || text.contains("岗位卡") ||
            text.contains("职业SOP") || text.contains("岗位SOP")
        if (!hasCardWord) return false
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("career_sop")) {
            appendShadow("职业卡能力卡已关闭（CapabilityGuard: career_sop）")
            return true
        }
        val exec = text.contains("执行") || text.contains("运行") || text.contains("调用") || text.contains("开始")
        val q = text.replace(
            Regex("职业卡|岗位卡|职业SOP|岗位SOP|执行|运行|调用|开始|帮我|请|一下|，|。|：|:"), ""
        ).trim().ifBlank { "工作" }
        viewModelScope.launch {
            var cards = withContext(Dispatchers.IO) { appRuntime.careers.search(q, limit = 5) }
            // 第 28/OmniNet：遇到镜像没有的新岗位/新行业，自动四阶求知生成 5 步 SOP 入加密库
            if ((cards.isEmpty() || text.contains("新岗位") || text.contains("新行业") || text.contains("自动网补")) &&
                com.shadow.allthings.core.OmniNetAutoSync.enabled(appRuntime)
            ) {
                busyLabel = "自动网补职业 SOP：$q…"
                val generated = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { com.shadow.allthings.core.OmniNetAutoSync.syncCareerFromWeb(q, runtime = appRuntime) }.getOrNull()
                }
                busyLabel = null
                if (generated != null) {
                    cards = listOf(generated) + cards.filter { it.name != generated.name }
                    appendShadow("🧬 OmniNetAutoSync：已为「${generated.name}」生成标准 5 步 SOP 并写入加密库。")
                }
            }
            if (cards.isEmpty()) {
                appendShadow("在 14,640 张职业卡中未找到「$q」相关卡，且自动网补未获得可用 SOP（检查网络/私有模式）。")
                return@launch
            }
            if (exec) {
                // 旧镜像里的骨架卡只带 2 步动作链：优先选真正带完整五步链的卡，缺失时按卡内 SOP/脚本补齐标准五步
                val card = withContext(Dispatchers.IO) {
                    cards.firstOrNull { appRuntime.careers.actionSteps(it).size >= 5 } ?: cards.first()
                }
                appendShadow("🎯 调用职业卡：${card.name}\n行业：${card.industry} · 岗位：${card.position}\nSOP：\n${card.sop.take(400)}")
                busyLabel = "执行职业卡…"
                val steps = withContext(Dispatchers.IO) {
                    val raw = appRuntime.careers.actionSteps(card)
                    if (raw.size >= 5) raw else buildCareerFiveStepChain(card)
                }
                // 职业卡执行不继承任何审批：高危动作由 ActionChainExecutor/ExecutionGateway 再走本机确认
                val confirmed = false
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.chain.execute(card.goal.ifBlank { card.name }, steps, confirmed) }.getOrNull()
                }
                busyLabel = null
                appendShadow(
                    when {
                        result == null -> "职业卡执行异常"
                        result.ok -> "✅ 职业卡「${card.name}」执行完成：${result.detail}（${result.elapsedMs}ms）"
                        else -> "❌ 职业卡「${card.name}」未完成：${result.detail}"
                    }
                )
            } else {
                val lines = cards.joinToString("\n") { c ->
                    "· [${c.industry}/${c.position}] ${c.name}：${c.goal.take(50)}"
                }
                appendShadow("找到 ${cards.size} 张职业卡：\n$lines\n\n说「执行职业卡 $q」可一键运行第一张。")
            }
        }
        return true
    }

    /**
     * 旧镜像骨架卡只有 2 步动作链时的补齐：按卡内真实 SOP 与脚本生成标准五步
     * （打开应用 → 界面回读 → 生成执行文本 → 沙箱脚本 → 系统通知），不引入任何假数据。
     */
    private fun buildCareerFiveStepChain(card: com.shadow.allthings.data.CareerCard): List<ActionStep> {
        val appHint = listOf(
            "微信", "飞书", "钉钉", "邮件", "表格", "文档", "会议", "CRM", "ERP", "财务系统", "合同系统"
        ).firstOrNull { card.name.contains(it) || card.goal.contains(it) } ?: "系统设置"
        val script = card.script.ifBlank {
            val json = org.json.JSONObject().apply {
                put("name", card.name)
                put("industry", card.industry)
                put("position", card.position)
                put("scenario", card.scenario)
                put("goal", card.goal)
                put("sop", card.sop)
            }.toString().replace("'''", "'''\"'''")
            """
            #!/usr/bin/env python3
            # 影子意识 · 职业卡现场复核脚本（由卡内 SOP 现场生成）
            import json, time

            CARD = json.loads(r'''$json''')

            def run():
                steps = [s for s in (CARD.get("sop") or "").splitlines() if s.strip()]
                print(json.dumps({
                    "card": CARD.get("name"),
                    "industry": CARD.get("industry"),
                    "position": CARD.get("position"),
                    "scenario": CARD.get("scenario"),
                    "goal": CARD.get("goal"),
                    "sop_steps": len(steps),
                    "deliverable": CARD.get("scenario"),
                    "ts": int(time.time()),
                }, ensure_ascii=False))
                return 0

            run()
            """.trimIndent()
        }
        val sopText = card.sop.lines().filter { it.isNotBlank() }.joinToString("；").take(480)
            .ifBlank { "${card.name}：${card.goal}" }
        return listOf(
            ActionStep(ActionType.OPEN_APP, target = appHint, expect = "前台应用就绪"),
            ActionStep(ActionType.VISION_READ, target = "screen", value = "读取当前界面元素与关键字段", expect = "识别到目标界面"),
            ActionStep(ActionType.CHAT, value = sopText, expect = "生成执行参数/交付文本"),
            ActionStep(ActionType.SCRIPT, target = "python", value = script, expect = "脚本返回 0"),
            ActionStep(ActionType.NOTIFY, target = "影子意识", value = "${card.name.take(40)} 执行完成")
        )
    }

    /** 浏览器「一键入库」：严格走 StoragePolicy 门禁与查重，并自动提纯结构化反哺职业卡索引。 */
    override fun ingestWebPage(url: String, title: String, text: String) {
        val content = text.trim()
        if (content.length < 40) {
            note("正文不足 40 字，未入库")
            return
        }
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                // 1) 提纯结构化：标题/摘要/行业/岗位/关键词 → 职业卡索引（纯本地关键词倒排，不伪造向量库）
                val extracted = com.shadow.allthings.data.BrowserCareerExtractor.extract(title, content, url)
                val cardSaved = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val id = appRuntime.careers.saveCustom(
                        com.shadow.allthings.data.BrowserCareerExtractor.toCareerCard(extracted, url)
                    )
                    if (id > 0L) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                            appRuntime.crossAppMemory.remember(
                                "web-${url.hashCode()}", "网页职业卡", extracted.industry,
                                "${extracted.title} / ${extracted.position} / ${extracted.keywords.take(6).joinToString(" ")}".take(160)
                            )
                        }
                        1
                    } else 0
                }.getOrDefault(0)
                val careerPart = "；职业卡索引新增 $cardSaved 条（${extracted.industry}/${extracted.position}，关键词 ${extracted.keywords.take(5).joinToString("、")}）"
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    appRuntime.memory.audit("browser", "提纯结构化反哺职业卡", "新增 $cardSaved 条 · ${extracted.title.take(80)} · ${extracted.industry}/${extracted.position}")
                }
                com.shadow.allthings.runtime.AuditFlow.record("browser", "提纯结构化反哺职业卡", "新增 $cardSaved 条")

                // 2) 七库知识入库门禁（先判一次性内容与高价值分类）
                val probe = "${title.ifBlank { url }}\n$content"
                if (com.shadow.allthings.core.StoragePolicy.isEphemeral(probe)) {
                    return@withContext "该网页属于新闻/天气/视频/游戏过程等一次性内容：用完即焚，未入库知识库$careerPart"
                }
                val lib = com.shadow.allthings.core.StoragePolicy.classifyKnowledge(probe)
                    ?: return@withContext "内容不属于七大知识库高价值干货，已用完即焚，未入库知识库$careerPart"
                if (appRuntime.knowledge.exists(lib, title.ifBlank { url }.take(120))) {
                    return@withContext "该条目已存在于【${lib.label}】，已查重跳过$careerPart"
                }
                val ok = appRuntime.knowledge.upsertDistilled(
                    library = lib,
                    title = title.ifBlank { url }.take(120),
                    content = content,
                    stage = KnowledgeStage.L2,
                    subTags = listOf("网页入库"),
                    tags = listOf("网页收藏"),
                    source = url,
                    verified = false,
                    authorityChecked = false
                )
                if (ok) "✅ 已入库【${lib.label}】：${title.ifBlank { url }.take(40)}（未复核）$careerPart"
                else "入库被门禁拒绝：内容未通过七大知识库/技能卡/职业卡边界校验$careerPart"
            }
            appendShadow(msg)
            if (msg.startsWith("✅")) reloadKb()
        }
    }

    /** 全网技能库按需联网补给：GitHub / ClawSkills → 加密用户库 → 参与检索。 */
    override fun webSearchSkills(query: String) {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("web_skills")) {
            note("全网技能库能力卡已关闭（CapabilityGuard: web_skills）")
            return
        }
        val q = query.trim().ifBlank { "skills" }
        viewModelScope.launch {
            busyLabel = "全网自动补给：$q…"
            val outcome = withContext(Dispatchers.IO) {
                com.shadow.allthings.core.OmniNetAutoSync.syncSkills(q, 6, appRuntime)
            }
            busyLabel = null
            if (outcome.saved > 0) {
                appendShadow("🌐 OmniNetAutoSync 技能/协议补给：${outcome.note}（安全排毒后已热挂载，可在技能库搜索到）。")
                viewModelScope.launch(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { refreshDex() } }
            } else {
                appendShadow("联网技能补给未入库：${outcome.note}")
            }
        }
    }

    // ---------- 第 27～32 卡运行期辅助 ----------

    /** 口语高情商代回复：社交/通话场景一键生成并播报（本地模板，不冒充联网）。 */
    private fun handleVoicePersonaCommand(text: String): Boolean {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("voice_persona")) return false
        val triggers = listOf("高情商回复", "帮我回复", "代回复", "帮我回一下", "一键回复")
        if (triggers.none { text.startsWith(it) || text.contains("高情商回复") || text.contains("代回复") }) return false
        var rest = text
        triggers.forEach { rest = rest.replace(it, "") }
        rest = rest.trim('：', ':', '，', ',', ' ')
        if (rest.isBlank()) return false
        val contact = Regex("^(?:给)?([\\u4e00-\\u9fa5A-Za-z0-9]{1,8})[：:，, ]+").find(rest)
            ?.groupValues?.get(1).orEmpty()
        val incoming = if (contact.isNotBlank()) rest.removePrefix(contact).trim('：', ':', '，', ',', ' ') else rest
        val intent = when {
            rest.contains("拒绝") || text.contains("拒绝") || incoming.contains("借钱") -> "拒绝"
            incoming.contains("邀请") || incoming.contains("吃饭") -> "邀请"
            incoming.contains("生气") || incoming.contains("对不起") || text.contains("道歉") -> "道歉"
            incoming.contains("谢谢") || text.contains("感谢") -> "感谢"
            else -> "关心"
        }
        val reply = com.shadow.allthings.voice.EmotionalVoiceEngine.highEqReply(contact, incoming, intent)
        appendShadow("💬 高情商代回复（社交/通话场景）：\n$reply")
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            appRuntime.voice.speak(reply, appRuntime.settings, sceneHint = com.shadow.allthings.voice.VoiceScene.SOCIAL)
        }
        return true
    }

    private fun isReasoningQuestion(text: String): Boolean =
        Regex("如果.*(那么|会|则|就)|因为.*所以|因果|推理|逻辑|证明|导致|因此|所以|前提|结论|反事实|既然|三段论").containsMatchIn(text) &&
            !text.contains("打开") && !text.contains("发消息") && !text.contains("播放")

    /** 第 33 卡主运行链路：24 门学科引擎自动路由并实时写入思维链状态条。 */
    /** 四阶求知统一执行器：网页直搜 → 摘要提纯 → 浏览器追问 → 纯本地交叉核验。 */
    private suspend fun executeFourStageQuest(text: String): com.shadow.allthings.core.QuestResult? {
        val previousPage = page
        val previousAiMode = com.shadow.allthings.core.BrowserAiSession.aiMode.value
        var switched = false
        val result = withContext(Dispatchers.IO) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                val engine = com.shadow.allthings.core.FourStageQuest(
                    router = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        if (appRuntime.ready) appRuntime.searchRouter else null
                    }.getOrNull(),
                    fetcher = { url -> com.shadow.allthings.core.FourStageQuest.httpGet(url) },
                    browserBridge = { q, ctx ->
                        com.shadow.allthings.core.BrowserAiSession.ask(
                            q, com.shadow.allthings.runtime.WebContentIsolator.wrapUntrusted(ctx)
                        )
                    }
                )
                engine.run(
                    // 前置脱敏：手机号/身份证/银行卡/邮箱/口令在离开设备前就被替换
                    com.shadow.allthings.core.Redactor.redact(text),
                    onStageStart = { stage ->
                        val title = when (stage) {
                            1 -> com.shadow.allthings.core.FourStageQuest.STAGE_SEARCH
                            2 -> com.shadow.allthings.core.FourStageQuest.STAGE_SUMMARY
                            3 -> com.shadow.allthings.core.FourStageQuest.STAGE_BROWSER
                            else -> com.shadow.allthings.core.FourStageQuest.STAGE_VERIFY
                        }
                        withContext(Dispatchers.Main.immediate) {
                            chainSteps = chainSteps + "▶ 阶$stage $title 启动"
                            if (stage == 3 && !com.shadow.allthings.core.BrowserAiSession.aiMode.value) {
                                // 三阶期间借用内置浏览器；执行结束在 finally 恢复用户原页面
                                page = com.shadow.allthings.ui.Page.BROWSER
                                com.shadow.allthings.core.BrowserAiSession.openMode()
                                switched = true
                            }
                        }
                    },
                    onStage = { st ->
                        withContext(Dispatchers.Main.immediate) {
                            chainSteps = chainSteps + "阶${st.stage} ${st.title}：${st.status} · ${st.detail.take(42)}"
                        }
                    }
                )
            }.getOrNull()
        }
        if (switched) {
            withContext(Dispatchers.Main.immediate) {
                if (!previousAiMode) com.shadow.allthings.core.BrowserAiSession.closeMode()
                page = previousPage
            }
        }
        return result
    }

    /**
     * 1.16.6 语义置信度不足时的无感接力：
     * 本地语义路由给出候选但把握不足，且联网时自动走四阶求知；
     * 拿到可核验摘要后查重写入进化库，失败再回退本地 24 学科引擎。
     */
    private fun runSemanticRelay(
        text: String,
        engine: com.shadow.allthings.lab.LabEngine,
        decision: com.shadow.allthings.lab.RouteDecision,
        history: List<String> = emptyList()
    ) {
        thinking = true
        chainTitle = "思维链 · 语义置信度不足 → 四阶求知接力"
        chainSteps = listOf(
            "① 本地语义候选：${engine.name}（置信度 ${(decision.confidence * 100).toInt()}% · ${decision.source}）",
            "② 低于 ${(com.shadow.allthings.core.SemanticRouter.HIGH_CONFIDENCE * 100).toInt()}% 且已联网，自动触发四阶求知",
            "③ 内置浏览器与公开网页资料检索接力，结果经本地核验与查重后写入进化库"
        )
        viewModelScope.launch {
            var handedOff = false
            try {
                val quest = executeFourStageQuest(text)
                if (quest != null && quest.ok) {
                    chainSteps = chainSteps + quest.stages.map {
                        "阶${it.stage} ${it.title}：${it.status} · ${it.detail.take(36)}"
                    } + "四阶求知完成：已获得可核验摘要"
                    chainTitle = "思维链 · 语义接力完成"
                    thinking = false
                    appendShadow(
                        "🌐 本地语义置信度不足（候选：${engine.name}），已自动四阶求知接力：\n${quest.finalAnswer}"
                    )
                    val safeToStore = com.shadow.allthings.runtime.WebContentIsolator.isUsable(quest.finalAnswer, 40) &&
                        !com.shadow.allthings.runtime.WebContentIsolator.containsInjection(quest.finalAnswer)
                    if (safeToStore) {
                        val autoSaved = withContext(Dispatchers.IO) {
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                                com.shadow.allthings.core.OmniNetAutoSync.syncKnowledge(
                                    question = text,
                                    answer = quest.finalAnswer,
                                    source = "semantic-relay:${text.take(40)}",
                                    titleOverride = text.take(60),
                                    runtime = appRuntime
                                )
                            }.getOrDefault(false)
                        }
                        if (autoSaved) {
                            appendShadow("🧬 OmniNetAutoSync：四阶求知干货已查重写入七大知识库进化库。")
                            reloadKb()
                        }
                    }
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.voice.speak(quest.finalAnswer.take(220), appRuntime.settings) }
                    auditAndRefresh("semantic_relay", engine.name, quest.finalAnswer.take(160))
                } else {
                    chainSteps = chainSteps + "④ 四阶求知未获得可核验答案，回退本地学科引擎"
                    chainTitle = "思维链 · 回退本地学科引擎"
                    thinking = false
                    handedOff = true
                    runDisciplineLab(text, engine, decision, history)
                    return@launch
                }
            } finally {
                if (!handedOff) com.shadow.allthings.runtime.ConversationKernel.exit()
            }
        }
    }

    private fun runDisciplineLab(
        text: String,
        engine: com.shadow.allthings.lab.LabEngine,
        decision: com.shadow.allthings.lab.RouteDecision? = null,
        history: List<String> = emptyList()
    ) {
        thinking = true
        chainTitle = "思维链 · 全学科智能实验室"
        chainSteps = listOf(
            "① 自动意图路由：${engine.category.label} / ${engine.name}（第 ${engine.index} 门）" +
                if (decision != null) " · 置信度 ${(decision.confidence * 100).toInt()}%（${decision.source}）" else "",
            "② 端侧 QuickJS/Rhino 沙箱加载学科公式与参数",
            "③ 断网本地计算并校验结果格式"
        )
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        com.shadow.allthings.lab.OmniDisciplineLab.solveWithSession(text, history, engineSession)
                    }.getOrNull()
                }
                if (result == null) {
                    thinking = false
                    chainTitle = "思维链 · 学科引擎异常"
                    appendShadow("全学科实验室执行异常，未生成结果。")
                    return@launch
                }
                chainSteps = chainSteps + "④ ${result.engine.name} 在 ${result.harness} 沙箱执行：${if (result.ok) "成功（${result.elapsedMs}ms）" else "失败"}"
                chainTitle = "思维链 · 学科引擎完成（${result.engine.name}）"
                thinking = false
                if (result.ok) {
                    appendShadow(
                        "🧪 ${result.engine.name}（${result.engine.category.label} · 第 ${result.engine.index} 门 · ${result.harness} · ${result.elapsedMs}ms）\n" +
                            result.output + "\n—— 端侧沙箱计算完成，断网可用；工程/医疗/法律结果仅作辅助参考。"
                    )
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.voice.speak(result.output.take(180), appRuntime.settings) }
                } else {
                    appendShadow("❌ ${result.engine.name} 运算失败：${result.error}")
                }
                auditAndRefresh("discipline_lab", result.engine.name, result.output.take(160))
            } finally {
                com.shadow.allthings.runtime.ConversationKernel.exit()
            }
        }
    }

    /** v2.3.3 统一全学科总引擎执行链路：蒸馏卡 + CAS/QuickJS/Python + 职业卡 SOP + 执业边界。 */
    private fun runUniversalDiscipline(
        text: String,
        match: com.shadow.allthings.lab.DisciplineMatch,
        history: List<String>
    ) {
        val d = match.discipline
        thinking = true
        chainTitle = "思维链 · 全学科总引擎"
        chainSteps = listOf(
            "① 学科路由：${d.category} / ${d.name}（${d.code} · 置信度 ${(match.confidence * 100).toInt()}%）",
            "② 加载蒸馏精髓卡、公理定律与公式模型",
            "③ CAS 符号/数值推演 + QuickJS/Rhino/Python 复核",
            "④ 联动职业卡 SOP 与 14,640 卡职业边界"
        )
        viewModelScope.launch {
            try {
                val pythonBlockedByAbi = com.shadow.allthings.script.PythonRuntime
                    .abiExecutionUnsafe(getApplication<android.app.Application>())
                val result = withContext(Dispatchers.Default) {
                    try {
                        val careerLookup: (String, Int) -> List<com.shadow.allthings.data.CareerCard> = { q, l ->
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                                if (appRuntime.ready) appRuntime.careers.recall(q, limit = l).cards else emptyList()
                            }.getOrDefault(emptyList())
                        }
                        val knowledgeLookup: (String) -> List<KnowledgeEntry> = { q ->
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                                if (appRuntime.ready) appRuntime.knowledge.search(q, limit = 3) else emptyList()
                            }.getOrDefault(emptyList())
                        }
                        com.shadow.allthings.lab.UniversalDisciplineEngine.solveWithSandbox(
                            query = text,
                            disciplineId = d.id,
                            history = history.joinToString(" "),
                            careerLookup = careerLookup,
                            knowledgeLookup = knowledgeLookup,
                            pythonEvaluator = { code ->
                                // x86 转译环境加载 arm64 libpython 会 SIGILL 崩进程：直接跳过，由 CAS 单路推演并如实标注
                                if (pythonBlockedByAbi || !appRuntime.ready) null
                                else {
                                    val py = appRuntime.sandbox.run(code, "python", 3000)
                                    if (py.ok) py.output.trim().ifBlank { null } else null
                                }
                            }
                        )
                    } catch (e: Throwable) {
                        com.shadow.allthings.lab.UniversalDisciplineResultFactory.failure(text, e.message ?: "全学科引擎异常")
                    }
                }
                chainSteps = chainSteps + "⑤ ${d.name} 在 ${result.harness} 完成：${if (result.ok) "成功（${result.elapsedMs}ms）" else "失败"} · 职业卡命中 ${result.careers.size} 张" +
                    if (result.pythonUsed) " · Python 复核已执行" else ""
                chainTitle = "思维链 · 全学科总引擎完成（${d.name}）"
                thinking = false
                if (result.ok) {
                    appendShadow(
                        result.output + if (!result.pythonUsed && pythonBlockedByAbi)
                            "\n【复核说明】当前设备不支持原生 Python（arm64 包运行在 x86 转译层），已仅用 CAS 单路数值推演，未伪造双算结果。"
                        else ""
                    )
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        appRuntime.voice.speak(result.output.take(200), appRuntime.settings)
                    }
                } else {
                    appendShadow("❌ 全学科总引擎（${d.name}）运算失败：${result.error.ifBlank { "未知错误" }}\n${result.output}")
                }
                auditAndRefresh("discipline_lab", d.name, result.output.take(160))
            } finally {
                com.shadow.allthings.runtime.ConversationKernel.exit()
            }
        }
    }

    /** 外置扩展知识库热挂载：系统文件选择器 → 本地/U盘 JSON 或 ZIP → 运行时追加，不覆盖内置。 */
    fun mountExternalKnowledge(uri: Uri) {
        val app = getApplication<Application>()
        val name = (uri.lastPathSegment ?: "external-knowledge").substringAfterLast('/').take(80).ifBlank { "external-knowledge" }
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                try {
                    val text = readMountedJson(app, uri)
                    if (text.isBlank()) return@withContext "挂载失败：文件为空或不是 JSON/ZIP 学科扩展包"
                    val info = com.shadow.allthings.lab.UniversalDisciplineEngine.mountExternalJson(name, text, uri.toString())
                    totalDisciplines = com.shadow.allthings.lab.UniversalDisciplineEngine.disciplines.size
                    "已热挂载：${info.name}（新增 ${info.entryCount} 个学科/条目；当前共 ${totalDisciplines} 个一级学科）"
                } catch (e: Throwable) {
                    "挂载失败：${e.message ?: "格式不支持"}（支持根数组或 {\"disciplines\":[...]} 的 JSON/ZIP）"
                }
            }
            externalKnowledgeNote = msg
            appendShadow("【外置扩展知识库热挂载】$msg")
        }
    }

    fun unmountExternalKnowledge(name: String) {
        val ok = com.shadow.allthings.lab.UniversalDisciplineEngine.unmountExternal(name)
        totalDisciplines = com.shadow.allthings.lab.UniversalDisciplineEngine.disciplines.size
        val msg = if (ok) "已卸载外置扩展知识库：$name（当前 ${totalDisciplines} 个一级学科）" else "未找到外置扩展知识库：$name"
        externalKnowledgeNote = msg
        appendShadow("【外置扩展知识库热挂载】$msg")
    }

    private fun readMountedJson(app: Application, uri: Uri): String {
        val ins = app.contentResolver.openInputStream(uri) ?: error("无法打开所选文件")
        return ins.use { raw ->
            val buffered = java.io.BufferedInputStream(raw)
            buffered.mark(4)
            val magic = ByteArray(4)
            val n = buffered.read(magic)
            buffered.reset()
            val isZip = n >= 2 && magic[0].toInt() == 0x50 && magic[1].toInt() == 0x4B
            if (isZip) {
                var fallback = ""
                var found: String? = null
                java.util.zip.ZipInputStream(buffered).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null && found == null) {
                        if (!entry.isDirectory && entry.name.lowercase().endsWith(".json")) {
                            // 完整读取，不截断；优先 disciplines.json / 含 disciplines 的 JSON
                            val baos = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(8192)
                            while (true) {
                                val r = zip.read(buf)
                                if (r < 0) break
                                baos.write(buf, 0, r)
                            }
                            val text = baos.toString("UTF-8")
                            val lower = entry.name.lowercase()
                            if (lower.contains("discipline") || text.contains("\"disciplines\"")) found = text
                            else if (fallback.isBlank()) fallback = text
                        }
                        if (found == null) entry = zip.nextEntry
                    }
                }
                found ?: fallback
            } else {
                buffered.reader(Charsets.UTF_8).use { it.readText() }
            }
        }
    }

    /** 第 28 卡主运行链路：五步本地推理并实时写入思维链状态条。 */
    private fun runMultiHop(text: String) {
        thinking = true
        chainTitle = "思维链 · 五步本地多跳推理"
        chainSteps = emptyList()
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        com.shadow.allthings.core.MultiHopReasoner.run(
                            question = text,
                            facts = { q ->
                                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                                    appRuntime.knowledge.search(q, limit = 3).map { e ->
                                        "${e.title}：${e.content.take(80)}"
                                    }
                                }.getOrDefault(emptyList())
                            },
                            onStep = { step ->
                                viewModelScope.launch(Dispatchers.Main.immediate) {
                                    chainSteps = chainSteps + "步骤${step.index}·${step.name}：${step.detail.take(80)}"
                                }
                            }
                        )
                    }.getOrNull()
                }
                if (result == null) {
                    thinking = false
                    chainTitle = "思维链 · 推理失败"
                    appendShadow("五步本地推理执行异常，已保留原问题。")
                    return@launch
                }
                if (chainSteps.size < result.steps.size) chainSteps = result.chainLines()
                chainTitle = "思维链 · 五步推理完成（置信度 ${(result.confidence * 100).toInt()}%）"
                thinking = false
                val pct = (result.confidence * 100).toInt()
                appendShadow(
                    "🧠 纯本地五步多跳推理（置信度 $pct%，证据 ${result.usedLocalFacts} 条，图边 ${result.graphEdges} 条）：\n" +
                        result.chainLines().joinToString("\n") + "\n\n严密结论：${result.conclusion}"
                )
                auditAndRefresh("reason", "五步多跳推理", result.conclusion.take(160))
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.voice.speak(result.conclusion, appRuntime.settings) }
            } finally {
                com.shadow.allthings.runtime.ConversationKernel.exit()
            }
        }
    }

    /** 单写线程：聊天记录落库按提交顺序串行写入，避免 SQLCipher 锁竞争与主线程 fsync 卡顿。 */
    private val chatPersist = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO.limitedParallelism(1)
    )

    private fun appendShadow(text: String) {
        messages = messages + ChatMessage(0, ChatMessage.ROLE_SHADOW, text, System.currentTimeMillis())
        if (appRuntime.ready) {
            // 源码工程重写·批次A：SQLCipher 写入移出调用线程（原先在发送/回答路径同步落库）。
            chatPersist.launch {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    appRuntime.chats.append(ChatMessage.ROLE_SHADOW, text)
                }
            }
        }
    }

    fun executeScript(
        code: String,
        runtime: String,
        confirmed: Boolean = false,
        approvalToken: com.shadow.allthings.runtime.ApprovalToken? = null
    ) {
        if (!appRuntime.ready) return
        val risk = com.shadow.allthings.security.HighRiskPolicy.classify(code)
        if (risk != null && !confirmed) {
            pendingRiskText = code
            pendingRiskKind = risk
            pendingRiskScript = code
            pendingRiskRuntime = runtime
            return
        }
        // 审批令牌消费点：只有确认后的高危脚本、且在真正执行前一刻才消费
        if (risk != null && confirmed && approvalToken != null) {
            if (com.shadow.allthings.runtime.PlanStore.consume(approvalToken) == null) {
                appendShadow("❌ 审批令牌已过期或计划摘要不匹配，脚本未执行。")
                if (digitalLife.finishIfActive(false, "审批令牌已过期或计划摘要不匹配，脚本未执行") != null) syncDigitalLife()
                return
            }
        }
        viewModelScope.launch {
            busyLabel = "沙箱执行脚本…"
            val sandbox = appRuntime.sandbox
            val result = withContext(Dispatchers.IO) { sandbox.run(code, runtime) }
            busyLabel = null
            val detail = if (result.ok) {
                "脚本（${result.runtime}）执行完成"
            } else {
                "脚本执行失败：${result.error.ifBlank { result.display() }.take(120)}"
            }
            val advice = digitalLife.finishIfActive(result.ok, detail, verified = result.ok && !result.blocked)
            if (advice != null) syncDigitalLife()
            appendShadow(
                "🐍 脚本结果（${runtime}，${result.elapsedMs}ms）\n${result.display()}" +
                    if (!result.ok) "\n建议：${advice?.advice ?: ActionRecovery.classify(detail, verified = false, ok = false).advice}" else ""
            )
            auditAndRefresh("script", "执行$runtime 脚本", result.display().take(200))
        }
    }

    /**
     * 统一执行网关（本地）：非绿灯时把脚本挂到既有 3 类确认弹窗，绝不静默执行；
     * 只读/普通动作直接放行，其余一律开路绿灯。
     */
    private fun gatewayGate(
        source: com.shadow.allthings.runtime.ExecutionGateway.Source,
        action: String,
        text: String,
        runtime: String? = null
    ): Boolean {
        val d = com.shadow.allthings.runtime.ExecutionGateway.decide(
            com.shadow.allthings.runtime.ExecutionGateway.Request(source, action, text)
        )
        if (d.allowed) return true
        val kind = d.risk
        if (kind != null) {
            pendingRiskText = text
            pendingRiskKind = kind
            pendingRiskScript = if (runtime != null) text else null
            pendingRiskRuntime = runtime
            appendShadow("🔐 ${d.reason}\n确认后才会继续执行。")
        } else {
            appendShadow("⛔ ${d.reason}")
        }
        return false
    }

    private fun auditAndRefresh(category: String, action: String, detail: String = "") {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.memory.audit(category, action, detail) }
        com.shadow.allthings.runtime.AuditFlow.record(category, action, detail)
        audits = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.memory.audits(60) }.getOrDefault(audits)
    }

    fun runSwarm(goal: String) {
        viewModelScope.launch {
            busyLabel = "蜂群 DAG 执行…"
            val dag = withContext(Dispatchers.Default) { SwarmDag.plan(goal) }
            val file = swarmCheckpointFile()
            val result = withContext(Dispatchers.IO) {
                appRuntime.swarmDag.run(dag, file) { node -> handleDagNode(node) }
            }
            busyLabel = null
            val ok = result.ok
            val detail = "蜂群 DAG 完成 ${result.doneCount} / 失败 ${result.failedCount} / 跳过 ${result.skippedCount}"
            val advice = digitalLife.finishIfActive(ok, detail, verified = ok)
            if (advice != null) syncDigitalLife()
            appendShadow(
                "🐝 蜂群 DAG：${dag.nodes.size} 节点 · 完成 ${result.doneCount} / 失败 ${result.failedCount} / " +
                    "跳过 ${result.skippedCount} · 用时 ${result.elapsedMs}ms\n" +
                    result.lines().joinToString("\n") + "\n${result.policy.note}" +
                    if (!ok) "\n建议：${advice?.advice ?: ActionRecovery.classify(detail, verified = false, ok = false).advice}" else ""
            )
        }
    }

    private fun swarmCheckpointFile(): File =
        File(File(appRuntime.appContext.filesDir, "swarm"), "last.swarmdag")

    /** 单个 DAG 节点的真实执行：动作链 / 脚本 / 局域网 / 知识问答，失败如实返回。 */
    private suspend fun handleDagNode(node: DagNode): NodeResult {
        // 蜂群 DAG 正式接入统一执行网关：高危动作绝不允许在无人值守下静默执行
        val verdict = com.shadow.allthings.runtime.ExecutionGateway.decide(
            com.shadow.allthings.runtime.ExecutionGateway.Request(
                com.shadow.allthings.runtime.ExecutionGateway.Source.DAG,
                "dag-node",
                node.payload
            )
        )
        if (!verdict.allowed) return NodeResult(false, "⛔ DAG 被网关拦截：${verdict.reason}")
        val reply = appRuntime.brain.reply(node.payload)
        return when {
            reply.actions.isNotEmpty() -> {
                val r = appRuntime.chain.execute(node.payload, reply.actions)
                NodeResult(r.ok, r.detail.take(180))
            }
            reply.script != null -> {
                val scriptVerdict = com.shadow.allthings.runtime.ExecutionGateway.decide(
                    com.shadow.allthings.runtime.ExecutionGateway.Request(
                        com.shadow.allthings.runtime.ExecutionGateway.Source.DAG,
                        "dag-script",
                        reply.script
                    )
                )
                if (!scriptVerdict.allowed) {
                    NodeResult(false, "⛔ DAG 脚本被网关拦截：${scriptVerdict.reason}")
                } else {
                    val r = appRuntime.sandbox.run(reply.script, reply.runtime ?: "python")
                    NodeResult(r.ok, r.display().replace("\n", " ").take(200))
                }
            }
            node.kind == SubTaskKind.DEVICE -> {
                val found = appRuntime.link.scanLan()
                NodeResult(found.isNotEmpty(), if (found.isEmpty()) "未发现局域网设备" else "发现 ${found.size} 台：${found.take(3).joinToString { it.name }}")
            }
            else -> NodeResult(
                reply.intent != ShadowIntent.UNKNOWN && reply.text.isNotBlank(),
                reply.text.replace("\n", " ").take(160)
            )
        }
    }

    /** 断电/被杀后续跑：读回断点，DONE 的节点直接复用，其余从断点处继续。 */
    private fun resumeSwarm() {
        if (!appRuntime.ready) return
        val file = swarmCheckpointFile()
        if (!file.isFile) {
            appendShadow("没有可续跑的蜂群断点。先说「蜂群：查排障方案然后写脚本验证」跑一次。")
            return
        }
        val dag = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { SwarmDag.fromCheckpoint(file.readText()) }.getOrNull()
        if (dag == null) {
            appendShadow("❌ 断点文件读不出来（可能已损坏），重新跑一次蜂群吧。")
            return
        }
        viewModelScope.launch {
            busyLabel = "蜂群断点续跑…"
            val before = dag.nodes.count { it.state.name == "DONE" }
            val result = withContext(Dispatchers.IO) {
                appRuntime.swarmDag.run(dag, file) { node -> handleDagNode(node) }
            }
            busyLabel = null
            appendShadow(
                "🐝 断点续跑：复用 $before 个已完成分身，本次完成 ${result.doneCount} / 失败 ${result.failedCount} / " +
                    "跳过 ${result.skippedCount} · 用时 ${result.elapsedMs}ms\n" + result.lines().joinToString("\n")
            )
        }
    }

    private fun showSwarmCheckpoint() {
        val file = swarmCheckpointFile()
        if (!file.isFile) {
            appendShadow("还没有蜂群断点。跑一次「蜂群：…」会在这里留档：${file.absolutePath}")
            return
        }
        val dag = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { SwarmDag.fromCheckpoint(file.readText()) }.getOrNull()
        if (dag == null) {
            appendShadow("断点文件存在但解析失败：${file.absolutePath}")
            return
        }
        val done = dag.nodes.count { it.state.name == "DONE" }
        appendShadow(
            "🧩 蜂群断点：${dag.nodes.size} 节点，已完成 $done\n" +
                dag.nodes.joinToString("\n") { n ->
                    val mark = when (n.state.name) {
                        "DONE" -> "✅"; "FAILED" -> "❌"; "SKIPPED" -> "⏭"; else -> "·"
                    }
                    "$mark ${n.title}" + if (n.output.isBlank()) "" else "：${n.output.take(60)}"
                } + "\n说「续跑蜂群」从断点继续。"
        )
    }

    // ---------- 语音 ----------

    private var lastVoiceText = ""
    private var lastVoiceAt = 0L

    /** 并轨识别统一出口：系统识别与内置端侧引擎谁先给出结果就采用谁，短时间去重。 */
    fun acceptVoiceText(text: String, source: String) {
        if (text.isBlank()) return
        val now = System.currentTimeMillis()
        if (text == lastVoiceText && now - lastVoiceAt < 2500) return
        lastVoiceText = text
        lastVoiceAt = now
        voiceListening = false
        partialText = ""
        // 语音抢占回合：定时任务/MCP/自动化不得在用户说话期间踩屏或叠播报
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.voice.VoiceStreamBridge.onUserFinal(text)
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.voice.stopListening() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.asr.stopListening() }
        send(text)
    }

    fun toggleListening() {
        if (voiceListening) {
            appRuntime.voice.stopListening()
            appRuntime.asr.stopListening()
            voiceListening = false
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            getApplication(), Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            requestAudioPermission?.invoke()
            voiceHint = "请允许麦克风权限后再说话"
            return
        }
        voiceHint = null
        partialText = ""
        // 开启新一轮语音回合：清空残留播报队列并取得会话互斥执行权
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.voice.VoiceStreamBridge.beginTurn()
        }
        // 并轨：内置端侧中文识别引擎始终启动；系统语音服务存在则同时启动
        val nativeOk = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            appRuntime.asr.startListening()
        }.getOrDefault(false)
        val systemOk = if (appRuntime.voice.canRecognize()) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.voice.startListening() }
            true
        } else false
        voiceListening = nativeOk || systemOk
        if (!voiceListening) {
            voiceHint = appRuntime.asr.lastError ?: "语音识别启动失败"
        }
    }

    fun speakLast() {
        val last = messages.lastOrNull { it.role == ChatMessage.ROLE_SHADOW }
        last?.let { appRuntime.voice.speak(it.content, appRuntime.settings) }
    }

    fun showVoiceHint(text: String) {
        voiceHint = text
    }

    fun openAccessibilitySettings() {
        val intent = android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { getApplication<Application>().startActivity(intent) }
            .onFailure { showVoiceHint("无法打开无障碍设置：${it.message}") }
    }

    /** 一键直达系统精确授权页：不再只说一句干巴巴的提示。 */
    private fun openSystemPage(intent: android.content.Intent, failHint: String) {
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { getApplication<Application>().startActivity(intent) }
            .onFailure { showVoiceHint("$failHint：${it.message}") }
    }

    fun openOverlaySettings() {
        val pkg = getApplication<Application>().packageName
        openSystemPage(
            android.content.Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:$pkg")
            ),
            "无法打开悬浮窗授权页"
        )
    }

    fun openNotificationListenerSettings() {
        openSystemPage(
            android.content.Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"),
            "无法打开通知使用权页面"
        )
    }

    fun openAppDetailsSettings() {
        val pkg = getApplication<Application>().packageName
        openSystemPage(
            android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:$pkg")
            ),
            "无法打开应用权限页"
        )
    }

    /** 通知使用权是否已授予（代聊的前置条件）。 */
    fun notificationListenerGranted(): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
        val flat = android.provider.Settings.Secure.getString(
            getApplication<Application>().contentResolver,
            "enabled_notification_listeners"
        )
        flat != null && flat.contains(getApplication<Application>().packageName)
    }.getOrDefault(false)

    // ---------- v2.3.1 一键启动枢纽：真实状态回读 + 权限一条龙排队 ----------

    var permissionGuideNote by mutableStateOf("点「一键启动」打开权限总控台；每开完一项返回 App 会自动刷新状态。")
        private set
    var permissionCenterOpen by mutableStateOf(false)
        private set
    var permissionQueueActive by mutableStateOf(false)
        private set
    private var permissionTick by mutableIntStateOf(0)
    private var queueIndex = 0
    private var lastPermissionStepId: String? = null

    /** MainActivity 绑定：一次性发起多个运行时权限弹窗。 */
    var requestPermissionBatch: ((Array<String>) -> Unit)? = null

    private fun micGranted(): Boolean = androidx.core.content.ContextCompat.checkSelfPermission(
        getApplication(), android.Manifest.permission.RECORD_AUDIO
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun cameraGranted(): Boolean = androidx.core.content.ContextCompat.checkSelfPermission(
        getApplication(), android.Manifest.permission.CAMERA
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun notificationRuntimeGranted(): Boolean =
        android.os.Build.VERSION.SDK_INT < 33 || androidx.core.content.ContextCompat.checkSelfPermission(
            getApplication(), "android.permission.POST_NOTIFICATIONS"
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun runtimeGranted(permission: String): Boolean = androidx.core.content.ContextCompat.checkSelfPermission(
        getApplication(), permission
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun a11yServiceEnabled(className: String): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
        val pkg = getApplication<Application>().packageName
        val enabled = android.provider.Settings.Secure.getString(
            getApplication<Application>().contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        enabled.split(':').any {
            it.equals("$pkg/$className", ignoreCase = true) ||
                it.equals("$pkg/.${className.substringAfterLast('.')}", ignoreCase = true)
        }
    }.getOrDefault(false)

    private fun calendarGranted(): Boolean =
        runtimeGranted(android.Manifest.permission.READ_CALENDAR) &&
            runtimeGranted(android.Manifest.permission.WRITE_CALENDAR)

    private fun exactAlarmGranted(): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
        if (android.os.Build.VERSION.SDK_INT < 31) true
        else getApplication<Application>().getSystemService(android.app.AlarmManager::class.java)
            ?.canScheduleExactAlarms() == true
    }.getOrDefault(false)

    private fun batteryIgnoring(): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
        val pm = getApplication<Application>().getSystemService(android.os.PowerManager::class.java)
        pm != null && pm.isIgnoringBatteryOptimizations(getApplication<Application>().packageName)
    }.getOrDefault(false)

    /** 逐项真实状态：任何一项未授权都如实返回 false，绝不假装全绿。 */
    fun permissionStepStatus(): Map<String, Boolean> {
        val tick = permissionTick
        if (tick < 0) return emptyMap()
        val screenA11y = a11yServiceEnabled("com.shadow.allthings.automation.ShadowAccessibilityService") ||
            a11yReady || com.shadow.allthings.diagnostics.ErrorCenter
                .runCatching("ShadowViewModel") { AccessibilityBridge.isReady() }.getOrDefault(false)
        val textA11y = a11yServiceEnabled("com.shadow.allthings.assistant.AssistantAccessibilityService") ||
            com.shadow.allthings.diagnostics.ErrorCenter
                .runCatching("ShadowViewModel") { com.shadow.allthings.assistant.AssistantAccessibilityService.isReady() }
                .getOrDefault(false)
        return mapOf(
            "a11y_screen" to screenA11y,
            "a11y_text" to textA11y,
            "overlay" to android.provider.Settings.canDrawOverlays(getApplication()),
            "oem_bg" to batteryIgnoring(),
            "mic" to micGranted(),
            "camera" to cameraGranted(),
            "notif_listener" to notificationListenerGranted(),
            "calendar_alarm" to (calendarGranted() && exactAlarmGranted()),
            "home" to isDefaultHome()
        )
    }

    fun refreshPermissionStatus() {
        permissionTick++
    }

    fun permissionProgressText(): String = com.shadow.allthings.life.PermissionGuide.progress(permissionStepStatus())

    fun corePermissionsReady(): Boolean = com.shadow.allthings.life.PermissionGuide.coreReady(permissionStepStatus())

    fun openPermissionCenter() {
        refreshPermissionStatus()
        permissionCenterOpen = true
    }

    fun closePermissionCenter() {
        if (permissionQueueActive) {
            permissionQueueActive = false
            permissionGuideNote = "已停止权限引导；可随时再点顶栏「一键启动」继续。"
        }
        permissionCenterOpen = false
        refreshPermissionStatus()
    }

    fun requestAllPermissions() = openPermissionCenter()

    /**
     * v5.2.4：把「系统允许一次性弹窗」的运行时权限合并成一次申请，用户只点一次的连续「允许」即可，
     * 不必自己跑去设置里逐项找。无障碍/悬浮窗/电池优化/通知使用权/输入法属系统安全强制项，
     * 只能跳到对应系统页按一次开关，这里不伪装成"已代授权"。
     */
    fun requestAllRuntimePermissionsOnce(): Int {
        val cb = requestPermissionBatch ?: return 0
        val ctx = getApplication<Application>()
        val wanted = buildList {
            add(android.Manifest.permission.RECORD_AUDIO)
            add(android.Manifest.permission.CAMERA)
            add(android.Manifest.permission.ACCESS_FINE_LOCATION)
            add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
            add(android.Manifest.permission.READ_CALENDAR)
            add(android.Manifest.permission.WRITE_CALENDAR)
            if (android.os.Build.VERSION.SDK_INT >= 29) add(android.Manifest.permission.ACTIVITY_RECOGNITION)
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                add(android.Manifest.permission.BLUETOOTH_CONNECT)
                add(android.Manifest.permission.BLUETOOTH_SCAN)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) add(android.Manifest.permission.POST_NOTIFICATIONS)
        }.filter {
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, it) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (wanted.isEmpty()) return 0
        cb(wanted.toTypedArray())
        return wanted.size
    }

    /** 从清单总进度开始，按 1→8 推荐顺序自动连续跳系统页。 */
    fun startPermissionQueue() {
        permissionCenterOpen = true
        refreshPermissionStatus()
        // 先一次性把能弹窗的运行时权限全弹出来，用户连点「允许」即可，省掉逐项找入口。
        val batchCount = requestAllRuntimePermissionsOnce()
        val status = permissionStepStatus()
        if (com.shadow.allthings.life.PermissionGuide.coreReady(status) && batchCount == 0) {
            permissionQueueActive = false
            permissionGuideNote = "核心权限已就绪 8/8，无需再排队；默认桌面为可选。"
            appendShadow("✅ 🔓 $permissionGuideNote")
            return
        }
        permissionQueueActive = true
        queueIndex = 0
        if (batchCount > 0) {
            // 先把这一批弹窗等用户点完，再继续逐项跳系统页，避免设置页和权限弹窗叠在一起。
            lastPermissionStepId = null
            permissionGuideNote = "已一次性弹出 $batchCount 项系统权限：请连续点「允许」，点完自动继续引导剩下必须跳系统页的项。"
            appendShadow("🔓 $permissionGuideNote")
            return
        }
        advanceQueueToNext()
    }

    fun stopPermissionQueue() {
        if (!permissionQueueActive) return
        permissionQueueActive = false
        permissionGuideNote = "已暂停权限一条龙；点「开始一条龙」可继续，或逐项手动开启。"
        appendShadow("🔓 $permissionGuideNote")
        refreshPermissionStatus()
    }

    private fun advanceQueueToNext() {
        val status = permissionStepStatus()
        val core = com.shadow.allthings.life.PermissionGuide.coreSteps
        while (queueIndex < core.size && status[core[queueIndex].id] == true) queueIndex++
        val done = com.shadow.allthings.life.PermissionGuide.coreGrantedCount(status)
        if (queueIndex >= core.size) {
            permissionQueueActive = false
            lastPermissionStepId = null
            permissionGuideNote = "核心权限已就绪 ${done}/${core.size}！默认桌面为可选，可随时单独开启/退出。"
            appendShadow("✅ 🔓 $permissionGuideNote")
            return
        }
        val next = core[queueIndex]
        lastPermissionStepId = next.id
        permissionGuideNote = "权限一条龙 $done/${core.size}：正在打开「${next.title}」，完成后返回会自动继续。"
        appendShadow("🔓 $permissionGuideNote")
        openPermissionStepInternal(next.id)
    }

    /** 面板单步点击或队列推进共用：按真实系统入口跳转，绝不假装代为授权。 */
    fun openPermissionStep(id: String) {
        refreshPermissionStatus()
        val core = com.shadow.allthings.life.PermissionGuide.coreSteps
        val idx = core.indexOfFirst { it.id == id }
        if (permissionQueueActive && idx >= 0) queueIndex = idx
        lastPermissionStepId = id
        val step = com.shadow.allthings.life.PermissionGuide.steps.firstOrNull { it.id == id }
        if (step != null) {
            permissionGuideNote = if (permissionQueueActive)
                "权限一条龙：正在打开「${step.title}」…"
            else
                "正在打开「${step.title}」；完成后返回 App 会自动刷新状态。"
            appendShadow("🔓 $permissionGuideNote")
        }
        openPermissionStepInternal(id)
    }

    private fun openPermissionStepInternal(id: String) {
        when (id) {
            "a11y_screen", "a11y_text" -> openAccessibilitySettings()
            "overlay" -> requestOverlayPermission?.invoke() ?: openOverlaySettings()
            "oem_bg" -> openBatteryOptimizationSettings()
            "mic" -> {
                val cb = requestPermissionBatch
                if (cb != null) cb(arrayOf(android.Manifest.permission.RECORD_AUDIO)) else openAppDetailsSettings()
            }
            "camera" -> {
                val cb = requestPermissionBatch
                if (cb != null) cb(arrayOf(android.Manifest.permission.CAMERA)) else openAppDetailsSettings()
            }
            "notif_listener" -> openNotificationListenerSettings()
            "ime" -> {
                val ctx = getApplication<Application>()
                openSystemPage(
                    android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    "无法打开输入法设置；请到 系统设置 → 输入法 里启用「影子指令输入法」"
                )
            }
            "bluetooth" -> {
                val cb = requestPermissionBatch
                if (cb != null && android.os.Build.VERSION.SDK_INT >= 31) {
                    cb(arrayOf(
                        android.Manifest.permission.BLUETOOTH_CONNECT,
                        android.Manifest.permission.BLUETOOTH_SCAN
                    ))
                } else openAppDetailsSettings()
            }
            "calendar_alarm" -> {
                if (!calendarGranted()) {
                    val cb = requestPermissionBatch
                    if (cb != null) cb(
                        arrayOf(
                            android.Manifest.permission.READ_CALENDAR,
                            android.Manifest.permission.WRITE_CALENDAR
                        )
                    ) else openAppDetailsSettings()
                } else if (!exactAlarmGranted() && android.os.Build.VERSION.SDK_INT >= 31) {
                    val pkg = getApplication<Application>().packageName
                    openSystemPage(
                        android.content.Intent(
                            android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            android.net.Uri.parse("package:$pkg")
                        ),
                        "无法打开闹钟和提醒设置"
                    )
                } else {
                    openAppDetailsSettings()
                }
            }
            "home" -> requestDefaultHome()
        }
    }

    private fun openBatteryOptimizationSettings() {
        val ctx = getApplication<Application>()
        val pkg = ctx.packageName
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            ctx.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:$pkg")
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
        if (!ok) {
            openSystemPage(
                android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                "无法打开电池优化设置"
            )
        }
    }

    /** 运行时权限弹窗结果：成功自动推进队列，拒绝则如实暂停并说明原因。 */
    fun onPermissionBatchResult(denied: List<String>) {
        refreshPermissionStatus()
        // v5.2.4：刚跑完的是「一键批量弹窗」这一批，没有单项上下文，直接推进一条龙到下一项。
        if (permissionQueueActive && lastPermissionStepId == null) {
            advanceQueueToNext()
            return
        }
        val stepId = lastPermissionStepId ?: return
        val status = permissionStepStatus()
        val step = com.shadow.allthings.life.PermissionGuide.steps.firstOrNull { it.id == stepId }
        if (status[stepId] == true) {
            if (permissionQueueActive) advanceQueueToNext()
            else permissionGuideNote = "「${step?.title ?: stepId}」已开启。"
        } else if (stepId == "calendar_alarm" && calendarGranted() && !exactAlarmGranted()) {
            permissionGuideNote = "日历权限已允许；继续打开闹钟和提醒权限…"
            appendShadow("🔓 $permissionGuideNote")
            openPermissionStepInternal("calendar_alarm")
        } else {
            val detail = if (denied.isEmpty()) "" else "（${denied.joinToString("、")}）"
            if (permissionQueueActive) {
                permissionQueueActive = false
                permissionGuideNote = "权限引导已暂停：「${step?.title ?: stepId}」还有未允许项$detail；点该项重试或再点「开始一条龙」。"
            } else {
                permissionGuideNote = "「${step?.title ?: stepId}」未开启$detail。"
            }
            appendShadow("🔓 $permissionGuideNote")
        }
        refreshPermissionStatus()
    }

    /** onResume 调用：从系统页返回后自动刷新真实状态，并推进权限一条龙。 */
    fun resumePermissionGuide() {
        refreshPermissionStatus()
        if (!permissionQueueActive) return
        val step = com.shadow.allthings.life.PermissionGuide.steps.firstOrNull { it.id == lastPermissionStepId } ?: return
        val status = permissionStepStatus()
        if (status[step.id] == true) {
            advanceQueueToNext()
        } else {
            val done = com.shadow.allthings.life.PermissionGuide.coreGrantedCount(status)
            permissionGuideNote = "权限一条龙等待中：请开启「${step.title}」后返回；核心已就绪 $done/${com.shadow.allthings.life.PermissionGuide.coreSteps.size}。"
        }
    }

    // ---------- 知识库 ----------

    override fun selectLibrary(lib: KnowledgeLibrary) {
        library = lib
        stage = null
        subTag = null
        // 切库清洗查询条件：旧库的表单/选择题关键词不许串到新库（历史选择题彻底隔离）
        kbQuery = ""
        kbNote = ""
        reloadKb()
        loadLibraryPack(lib)
    }

    override fun selectStage(value: KnowledgeStage?) {
        stage = value
        reloadKb()
    }

    override fun selectSubTag(value: String?) {
        subTag = value
        reloadKb()
    }

    /** 按需加载：只在用户打开该库时把四阶语料包解压入库，缺失则显示【暂无记录】。 */
    /** 只读镜像已直挂：彻底删除按库/分卷灌库链路，切库只在后台按需查询。 */
    private fun loadLibraryPack(lib: KnowledgeLibrary) {
        if (!appRuntime.ready) return
        kbLoading = false
        kbNote = ""
        reloadKb()
    }

    override fun searchKb() {
        reloadKb()
    }

    private fun reloadKb() {
        if (!appRuntime.ready) return
        viewModelScope.launch(Dispatchers.IO) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { reloadKbSync() }
        }
    }

    private fun reloadKbSync() {
        val list = with(appRuntime.knowledge) {
            if (kbQuery.isBlank()) list(library, stage, subTag)
            else search(kbQuery, library, stage, 40, subTag)
        }
        val total = appRuntime.knowledge.countOf(library)
        val trusted = appRuntime.knowledge.countTrusted(library)
        val tiers = appRuntime.knowledge.tierCounts(library)
        kbResults = list
        kbLibraryTotal = total
        kbTotal = maxOf(totalKnowledge + totalChatbook, total)
        kbTrusted = trusted
        kbTiers = tiers
    }

    /** 全量看板统计：只在 IO 线程读取镜像 meta_summary / 各仓库总数，绝不使用当前单库 1492 条冒充全量。 */
    private fun refreshCatalogStats() {
        val kTotal = appRuntime.knowledge.mirrorTotalFast()
        val cTotal = appRuntime.chatbook.countNow()
        val sTotal = appRuntime.dex.total()
        val careerTotal = appRuntime.careers.total()
        val stats = com.shadow.allthings.ui.controllers.StatsController.merge(
            knowledge = kTotal,
            chatbook = cTotal,
            skills = sTotal,
            careers = careerTotal,
            disciplines = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                com.shadow.allthings.lab.UniversalDisciplineEngine.disciplines.size
            }.getOrDefault(118),
            capabilities = com.shadow.allthings.core.CapabilityRegistry.all.size
        )
        totalKnowledge = stats.knowledge
        totalChatbook = stats.chatbook
        totalSkills = stats.skills
        totalCareers = stats.careers
        totalDisciplines = stats.disciplines
        totalCapabilities = stats.capabilities
        kbTotal = stats.knowledge + stats.chatbook
        if (kTotal > 0) {
            kbLoadTotal = kTotal
            kbLoadLoaded = kTotal
        }
        catalogNote = com.shadow.allthings.ui.controllers.StatsController.formatNote(
            stats,
            com.shadow.allthings.core.UpgradeMaintenance.lastNote,
            com.shadow.allthings.data.SystemMirror.lastIntegrityError
        )
        // 同一份真实计数只经 GlobalUiActions 单一写锁写入权威源（七库与百科分开记，技能区分预置/自建）
        com.shadow.allthings.core.GlobalUiActions.publishCatalog(
            appRuntime,
            stats,
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                appRuntime.memory.skills().size
            }.getOrDefault(0)
        )
    }

    // ---------- v1.16.9 产品化闭环：新手指引 / 本地加密备份 / GitHub Release 检测 ----------

    fun dismissOnboarding() {
        onboardingVisible = false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            if (appRuntime.ready) appRuntime.settings.onboardingDone = true
        }
    }

    /** 一键导出本地加密备份文件（SAF 目标 Uri，纯本地零服务器）。 */
    fun exportBackupTo(uri: android.net.Uri, passphrase: String) {
        if (passphrase.isBlank()) {
            backupNote = "请先填写备份口令（至少 4 位），用于本地 AES-256 加密"
            return
        }
        viewModelScope.launch {
            busyLabel = "导出本地加密备份…"
            val res = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val token = backupController.exportEncrypted(passphrase)
                    val app = getApplication<Application>()
                    app.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(token.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("无法打开目标文件")
                    "✅ 本地加密备份已导出（${token.length} 字符，AES-256-GCM / PBKDF2）"
                }.getOrElse { "❌ 导出失败：${it.message}" }
            }
            busyLabel = null
            backupNote = res
            auditAndRefresh("backup", "导出本地加密备份", res.take(160))
            appendShadow(res)
        }
    }

    /** 导入并恢复本地加密备份（口令错误/文件篡改绝不修改任何数据）。 */
    fun importBackupFrom(uri: android.net.Uri, passphrase: String) {
        if (passphrase.isBlank()) {
            backupNote = "请先填写备份口令后再导入恢复"
            return
        }
        viewModelScope.launch {
            busyLabel = "导入并恢复本地加密备份…"
            val res = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val app = getApplication<Application>()
                    val token = app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: error("无法读取备份文件")
                    backupController.restoreFromEncrypted(token, passphrase)
                }.getOrElse { "❌ 导入失败：${it.message}" }
            }
            busyLabel = null
            backupNote = res
            if (res.startsWith("✅")) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    messages = appRuntime.chats.recent(60)
                    refreshArsenal()
                    refreshMemory()
                    capabilityStates = com.shadow.allthings.core.CapabilityRegistry.all.associate { card ->
                        card.id to appRuntime.settings.capabilityEnabled(card.id, card.defaultOn)
                    }
                }
            }
            auditAndRefresh("backup", "导入恢复本地加密备份", res.take(160))
            appendShadow(res)
        }
    }

    /** 检查 GitHub 私人仓库最新 Release（私有仓库可传只读 Token；失败自动降级提示）。 */
    fun checkUpdate(token: String = "") {
        viewModelScope.launch {
            busyLabel = "检查 GitHub Release 版本…"
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.ui.controllers.UpdateController.check(token.trim())
            }
            busyLabel = null
            updateNote = result.summary
            appendShadow("🔄 ${result.summary}")
        }
    }

    fun reportBootError(t: Throwable) {
        bootError = "初始化失败：${t.javaClass.simpleName}: ${t.message}"
    }

    fun reportBootErrorText(text: String) {
        bootError = text
    }

    // ---------- 知识自动蒸馏闭环 ----------

    override fun openDistill() {
        showDistill = true
        if (distillTopic.isBlank() && kbQuery.isNotBlank()) distillTopic = kbQuery
    }

    override fun runKnowledgeDistill() {
        val raw = distillTopic.trim()
        if (raw.isBlank() || distillBusy || !appRuntime.ready) return
        val topics = raw.split('，', ',', '、', ' ', '\n')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(5)
        if (topics.isEmpty()) return
        distillBusy = true
        distillLines = listOf("正在按 ${library.label} · ${(stage ?: KnowledgeStage.L2).label} 规划…")
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val distiller = com.shadow.allthings.knowledge.KnowledgeDistiller(
                        collector = com.shadow.allthings.knowledge.WikipediaCollector(),
                        verifier = com.shadow.allthings.knowledge.ShadowLabVerifier(),
                        sink = com.shadow.allthings.knowledge.KnowledgeSink(appRuntime.knowledge) { action, detail ->
                            appRuntime.memory.audit("knowledge", action, detail)
                        }
                    )
                    distiller.run(
                        com.shadow.allthings.knowledge.DistillPlan(
                            library = library,
                            stage = stage ?: KnowledgeStage.L2,
                            subTags = listOfNotNull(subTag),
                            topics = topics
                        )
                    )
                }.getOrNull()
            }
            distillBusy = false
            distillLines = if (report == null) {
                listOf("蒸馏失败：网络或解析异常（已留审计，可稍后重试）")
            } else {
                listOf(report.summary) + report.lines + report.rejected.take(6).map { "· $it" }
            }
            reloadKb()
            appendShadow("知识蒸馏：${report?.summary ?: "失败"}")
            refreshArsenal()
        }
    }

    // ---------- 连接 ----------

    /** 逐协议真探活结果：key = 协议 id，value = 真实连接结果（不是聚合绿灯）。 */
    var linkProbes by mutableStateOf<Map<String, com.shadow.allthings.link.ProbeResult>>(emptyMap())
        private set

    /** 对单个协议做真实 TCP/协议握手，禁止用「网络在线」冒充连通。 */
    override fun probeProtocol(protocolId: String, host: String, portText: String) {
        if (!appRuntime.ready) return
        val target = host.trim()
        if (target.isBlank()) {
            appendShadow("先在适配器里填目标 IP（例如 192.168.1.9），再点真探活。")
            return
        }
        val defaultPort = when (protocolId) {
            "ssh" -> 22
            "mqtt" -> 1883
            "rosbridge" -> 9090
            "adb" -> 5555
            "modbus" -> 502
            "matter" -> 5540
            else -> 5985
        }
        val port = portText.trim().toIntOrNull() ?: defaultPort
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.link.SocketProbe.probe(protocolId, target, port)
            }
            linkProbes = linkProbes + (protocolId to result)
            appRuntime.memory.audit(
                "probe", "真探活 $protocolId $target:$port",
                (if (result.ok) "通" else "不通") + " · ${result.detail}"
            )
            appendShadow(
                (if (result.ok) "🟢" else "🔴") + " $protocolId $target:$port：${result.detail}" +
                    "（${result.latencyMs}ms）"
            )
        }
    }

    override fun scanLan() {
        if (!appRuntime.ready) {
            if (digitalLife.finishIfActive(false, "应用尚未就绪，无法扫描局域网") != null) syncDigitalLife()
            return
        }
        if (scanning) {
            if (digitalLife.finishIfActive(false, "局域网扫描正在进行中，请稍候") != null) syncDigitalLife()
            return
        }
        scanning = true
        com.shadow.allthings.core.GlobalUiActions.publishAdapterActive(true)
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.link.scanLan() }.getOrDefault(emptyList()) }
            devices = appRuntime.devices.all()
            scanning = false
            com.shadow.allthings.core.GlobalUiActions.publishAdapterActive(false)
            val ok = found.isNotEmpty()
            val detail = if (ok) "局域网扫描完成：发现 ${found.size} 台设备" else "局域网扫描完成：未发现可回读设备"
            if (digitalLife.finishIfActive(ok, detail, verified = true) != null) syncDigitalLife()
            appendShadow(
                if (found.isEmpty()) "局域网扫描完成：没发现可回读的设备。确认与目标在同一网段，或直接给我 IP。"
                else "局域网扫描完成，发现 ${found.size} 台：\n" +
                    found.joinToString("\n") { "· ${it.name} — ${it.address}（${it.state}）" }
            )
        }
    }

    override fun probe(address: String) {
        val target = address.trim()
        if (target.isBlank() || !appRuntime.ready) {
            val reason = if (target.isBlank()) "未找到要探测的设备地址" else "应用尚未就绪，无法探测设备"
            if (digitalLife.finishIfActive(false, reason) != null) syncDigitalLife()
            return
        }
        viewModelScope.launch {
            busyLabel = "连通性回读…"
            val found = withContext(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.link.probe(target) }.getOrNull() }
            busyLabel = null
            devices = appRuntime.devices.all()
            val detail = if (found == null) "$target 未回读到有效状态" else "已回读设备 ${found.name}"
            if (digitalLife.finishIfActive(found != null, detail, verified = found != null) != null) syncDigitalLife()
            appendShadow(
                if (found == null) "❌ $target 未回读到有效状态（已记录，不假装连通）"
                else "✅ ${found.name}\n地址：${found.address}\n类型：${found.kind}\n状态：${found.state}"
            )
        }
    }

    // ---------- 武器库 ----------

    fun refreshArsenal() {
        if (!appRuntime.ready) return
        skills = appRuntime.memory.skills()
        mistakes = appRuntime.memory.mistakes()
        tools = appRuntime.memory.tools()
        workflows = appRuntime.workflows.all()
        audits = appRuntime.memory.audits(60)
        refreshEvolution()
        // 技能增删/导入后立即回写唯一权威源
        refreshHubCounts()
    }

    // ---------- 记忆流 ----------

    // ---------- v5.1.3 记忆面板 · 断点续跑 · 虚拟 Linux 工作区 · 分层首启引导 ----------

    /** 记忆面板数据：来源 / 置信度 / 最后使用时间全部来自真实记录字段。 */
    fun memoryPanelRows(limit: Int = 6): List<com.shadow.allthings.life.MemoryRecord> =
        lifeMemory.all().sortedByDescending { it.lastUsedAt }.take(limit)

    /** 面板上的「整理记忆」：真实跑一遍 TTL 清扫 + 沉淀，并把回执显示出来。 */
    fun sweepMemoryLifecycle() {
        val report = com.shadow.allthings.omni.MemoryLifecycle.sweep(lifeMemory)
        persistSoul("memory_sweep")
        appendShadow("🧹 " + report.summary())
    }

    fun memoryPanelText(): String {
        val rows = memoryPanelRows(8)
        if (rows.isEmpty()) return "暂无记忆：说「记住…」或正常对话即可写入四层记忆。"
        return rows.joinToString("\n") { it.panelLine() } +
            "\n🛡 " + com.shadow.allthings.omni.MemoryControl.summary() +
            "\n♻ " + com.shadow.allthings.omni.MemoryLifecycle.summary()
    }

    /** 面板一键遗忘：真实删除记录 + 清 TTL + 落盘快照。 */
    fun forgetMemoryRow(id: Long) {
        val removed = com.shadow.allthings.omni.MemoryLifecycle.forget(lifeMemory, id)
        persistSoul("memory_forget_$id")
        appendShadow(if (removed) "🧽 已遗忘记忆 #$id（并清掉它的过期登记）。" else "未找到记忆 #$id。")
    }

    /** 面板删改：原地改写内容；传空串等于删除。 */
    fun rewriteMemoryRow(id: Long, text: String) {
        val ok = lifeMemory.updateContent(id, text)
        persistSoul("memory_edit_$id")
        appendShadow(if (ok) "✏️ 已更新记忆 #$id：${text.take(60)}" else "未找到记忆 #$id。")
    }

    /** 触发灵魂快照落盘（强杀重启后记忆仍在）。 */
    private fun persistSoul(why: String) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            if (appRuntime.ready) {
                appRuntime.living.soul.record(
                    com.shadow.allthings.living.WorldOrgan.BRAIN, why, "记忆面板操作", source = "user", verified = true
                )
            }
        }
    }

    /** 可断点续跑的运行（进程被杀后重启仍能从断点步骤继续）。 */
    fun resumableRuns(): List<com.shadow.allthings.omni.RunJournalRecord> =
        com.shadow.allthings.omni.DurableRunJournal.active().filter { it.payload.isNotBlank() }

    fun resumeInterruptedRun(runId: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { appRuntime.chain.resume(runId) }.getOrElse {
                    com.shadow.allthings.data.ActionResult(false, "续跑异常：${it.message}")
                }
            }
            appendShadow(
                if (result.ok) "♻ 已从断点续跑完成：${result.detail}"
                else "♻ 续跑未完成：${result.detail}"
            )
        }
    }

    /** 本地虚拟 Linux 工作区：一条真实命令跑给你看（不是演示动画）。 */
    fun runVirtualLinuxDemo() {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                val sandbox = com.shadow.allthings.automation.VirtualLinuxSandbox.forAppFiles(
                    appRuntime.appContext.filesDir
                )
                val prepared = sandbox.prepare()
                val ls = sandbox.run("ls -l")
                val grep = sandbox.run("grep 你好 notes.txt")
                val sha = sandbox.run("sha256sum notes.txt")
                "$prepared\n--- ls -l ---\n${ls.output}\n--- grep 你好 notes.txt ---\n${grep.output}\n--- sha256sum ---\n${sha.output}"
            }
            appendShadow("🐧 本地 Linux 沙箱真实执行：\n$text")
        }
    }

    /** 首启分层引导的「演示第一个任务」：真实跑一次能力总线自检并回显。 */
    fun runOnboardingDemo() {
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) {
                runCatching { com.shadow.allthings.omni.OmniCapabilityFabric.status().summary() }
                    .getOrElse { "能力总线未就绪：${it.message}" }
            }
            appendShadow("🎬 引导演示：能力总线真实自检 → $status")
            onboardingDemoDone = true
        }
    }

    var onboardingDemoDone by mutableStateOf(false)

    // ---------- Gemma 4 多模态大脑一键装配（设置 → 大脑与记忆） ----------
    var brainInstallNote by mutableStateOf("")
        private set
    var brainInstalling by mutableStateOf(false)
        private set

    fun refreshBrainInstallStatus() {
        brainInstallNote = runCatching {
            com.shadow.allthings.vision.Gemma4OneTapInstaller.status(getApplication())
        }.getOrDefault("装配器未就绪")
    }

    fun installBrainOneTap() {
        if (brainInstalling) return
        brainInstalling = true
        brainInstallNote = "准备下载 Gemma 4 权重（约 3.4 GB，建议 Wi-Fi）…"
        val ctx = getApplication<android.app.Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val res = com.shadow.allthings.vision.Gemma4OneTapInstaller.installFromRelease(ctx) { progress ->
                launch(Dispatchers.Main) { brainInstallNote = progress }
            }
            withContext(Dispatchers.Main) {
                brainInstalling = false
                brainInstallNote = res.fold(
                    onSuccess = { "Gemma 4 多模态大脑已装配，SHA-256 校验通过，可离线使用" },
                    onFailure = { "装配失败：${it.message}" }
                )
            }
        }
    }

    fun installBrainFromUris(uris: List<android.net.Uri>) {
        if (brainInstalling || uris.isEmpty()) return
        brainInstalling = true
        brainInstallNote = "正在校验并装配本地 Gemma 4 权重…"
        val ctx = getApplication<android.app.Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                val dir = java.io.File(ctx.cacheDir, "gemma4_local_pick").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val files = uris.mapNotNull { uri ->
                    val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                    } ?: uri.lastPathSegment ?: "weight.bin"
                    val target = java.io.File(dir, name.substringAfterLast('/'))
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        java.io.FileOutputStream(target).use { out -> input.copyTo(out) }
                    }
                    target.takeIf { it.isFile }
                }
                com.shadow.allthings.vision.Gemma4OneTapInstaller.installFromLocal(ctx, files) { progress ->
                    launch(Dispatchers.Main) { brainInstallNote = progress }
                }.getOrThrow()
            }
            withContext(Dispatchers.Main) {
                brainInstalling = false
                brainInstallNote = res.fold(
                    onSuccess = { "Gemma 4 多模态大脑已装配，SHA-256 校验通过，可离线使用" },
                    onFailure = { "装配失败：${it.message}" }
                )
            }
        }
    }

    // ---------- 本机 .gguf 扫描与一键装配（借鉴 Operit LlamaProvider） ----------
    var localGgufNote by mutableStateOf("尚未扫描本机 .gguf 权重")
        private set
    var localGgufModels by mutableStateOf<List<com.shadow.allthings.model.LocalGgufModel>>(emptyList())
        private set

    fun scanLocalGguf() {
        viewModelScope.launch(Dispatchers.IO) {
            val models = runCatching {
                com.shadow.allthings.model.LocalGgufLoader.scan(getApplication())
            }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                localGgufModels = models
                localGgufNote = if (models.isEmpty()) {
                    "Download / 私有模型目录未发现 .gguf 文件"
                } else {
                    "发现 ${models.size} 个 .gguf：\n" + models.take(10).joinToString("\n") { it.summary }
                }
            }
        }
    }

    fun installLocalGguf(name: String) {
        val model = localGgufModels.firstOrNull { it.name == name } ?: return
        if (brainInstalling) return
        brainInstalling = true
        viewModelScope.launch(Dispatchers.IO) {
            val pair = com.shadow.allthings.model.LocalGgufScanner.selectPair(localGgufModels)
            val mmproj = if (pair.first?.path == model.path) pair.second else null
            val res = com.shadow.allthings.model.LocalGgufLoader.install(
                getApplication(), model, mmproj
            ) { p ->
                launch(Dispatchers.Main) { localGgufNote = p }
            }
            withContext(Dispatchers.Main) {
                brainInstalling = false
                localGgufNote = res.fold(
                    onSuccess = { loaded ->
                        appRuntime.setLocalGgufOverride(com.shadow.allthings.model.LocalGgufLoader.runtimeOf(loaded))
                        loaded.summary
                    },
                    onFailure = { "装配失败：${it.message}" }
                )
                refreshBrainInstallStatus()
            }
        }
    }

    /** 工具页本地终端真跑入口：真实进程 + 真实产物落盘，返回带哈希的结果摘要。 */
    suspend fun runLocalTerminal(command: String): String =
        com.shadow.allthings.terminal.ShadowLocalTerminal.runShell(
            command = command,
            sessionName = "arsenal",
            workDir = java.io.File(getApplication<android.app.Application>().getExternalFilesDir(null), "shadow_terminal")
        ).summary

    // ---------- 九大开源全超集补齐：ToolPkg 插件市场 / AppFunctions 协商 / 端侧 delegate 探测 ----------
    var ossParityNote by mutableStateOf("")
        private set

    fun installOssPlugin(json: String): String =
        com.shadow.allthings.automation.LocalPluginMarket.installFromJson(json)
            .fold(onSuccess = { "已安装本地插件包：${it.name}（SHA-256 锁定）" },
                  onFailure = { "插件包安装失败：${it.message}" })

    fun runOssPlugin(id: String): String = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
        val sandbox = com.shadow.allthings.automation.VirtualLinuxSandbox.forAppFiles(getApplication<Application>().filesDir)
        com.shadow.allthings.automation.LocalPluginMarket.execute(id, sandbox)
    }.fold(onSuccess = { it.getOrElse { e -> "插件执行失败：${e.message}" } },
           onFailure = { "插件执行失败：${it.message}" })

    fun refreshOssParity() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val ctx = getApplication<Application>()
            com.shadow.allthings.automation.LocalPluginMarket.attach(ctx.filesDir)
            val appFn = com.shadow.allthings.core.AppFunctionsBridge.probe(ctx)
            com.shadow.allthings.core.AppFunctionsBridge.syncToDisk(ctx.filesDir)
            val delegates = com.shadow.allthings.vision.LocalDelegateProbe.probe(ctx)
            ossParityNote = "${com.shadow.allthings.automation.LocalPluginMarket.summary()} · " +
                appFn.detail + " · " + delegates.joinToString("/") { it.label }
        }
    }

    fun refreshMemory() {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            val items = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.memoryFlow.all() }.getOrDefault(emptyList())
            }
            memoryCount = items.size
            memoryNote = if (items.isEmpty()) {
                "还没有记忆：说「我喜欢…」「给张三发消息」「以后都…」就会自动记住。"
            } else {
                items.take(6).joinToString("\n") { "· ${it.line()}" } +
                    if (items.size > 6) "\n…共 ${items.size} 条，全部在本机加密库" else ""
            }
        }
    }

    fun clearMemories() {
        if (!appRuntime.ready) return
        com.shadow.allthings.memory.MemoryBridge.clear()
        appRuntime.memory.audit("memory", "清空记忆流", "机主手动清空跨会话记忆")
        refreshMemory()
        appendShadow("记忆流已清空（知识库与技能卡不受影响）。")
    }

    // ---------- v2.3.5：已彻底下线一切外部云端推理插槽，100% 本地运转 ----------

    // ---------- v2.0 多引擎搜索路由（可选；默认 WebView + 权威源 + HTML 兜底） ----------

    var searchSearxngUrl by mutableStateOf("")
        private set
    var searchGoogleCx by mutableStateOf("")
        private set
    var searchNote by mutableStateOf("")
        private set

    fun refreshSearch() {
        if (!appRuntime.ready) return
        searchSearxngUrl = appRuntime.settings.searchSearxngUrl
        searchGoogleCx = appRuntime.settings.searchGoogleCx
        val configured = listOf(
            "SearXNG" to appRuntime.settings.searchSearxngUrl.isNotBlank(),
            "Brave" to appRuntime.settings.searchBraveKey.isNotBlank(),
            "Tavily" to appRuntime.settings.searchTavilyKey.isNotBlank(),
            "Serper" to appRuntime.settings.searchSerperKey.isNotBlank(),
            "Google CSE" to (appRuntime.settings.searchGoogleKey.isNotBlank() && appRuntime.settings.searchGoogleCx.isNotBlank())
        ).filter { it.second }.map { it.first }
        searchNote = if (configured.isEmpty()) {
            "当前零配置：影子浏览器 WebView 真实渲染 + 维基/GitHub 权威源 + HTML 兜底。"
        } else {
            "已配置：${configured.joinToString("、")}；与 WebView/权威源并发交叉核验。"
        }
    }

    fun applySearch(
        searxng: String,
        googleCx: String,
        brave: String,
        tavily: String,
        serper: String,
        google: String
    ) {
        if (!appRuntime.ready) return
        appRuntime.settings.searchSearxngUrl = searxng.trim()
        appRuntime.settings.searchGoogleCx = googleCx.trim()
        if (brave.isNotBlank()) appRuntime.settings.searchBraveKey = brave
        if (tavily.isNotBlank()) appRuntime.settings.searchTavilyKey = tavily
        if (serper.isNotBlank()) appRuntime.settings.searchSerperKey = serper
        if (google.isNotBlank()) appRuntime.settings.searchGoogleKey = google
        appRuntime.reloadSearchRouter()
        refreshSearch()
        appendShadow("🔎 搜索路由已重建：$searchNote")
    }

    // ---------- 五客安全体系（受控能力目录 + 统一铁律） ----------

    var hatKind by mutableStateOf(com.shadow.allthings.security.HatKind.WHITE)
    var hatTarget by mutableStateOf("")
    var hatAction by mutableStateOf("")
    var hatScopeNote by mutableStateOf("")
    var hatMinutesText by mutableStateOf("30")
    var hatDrill by mutableStateOf(false)
    var hatConsent by mutableStateOf(true)
    var hatBusy by mutableStateOf(false)
        private set
    var hatGateHint by mutableStateOf("闸门：填写目标与授权范围后可执行")
        private set
    var hatOutcomes by mutableStateOf<List<com.shadow.allthings.security.HatOutcome>>(emptyList())
        private set

    /** 当前五客动作是否属于高危（需要管理员指纹 / 密码）。 */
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

    /**
     * 五客统一铁律：明确授权范围 → 安全闸门 → 执行 → 独立结果校验 → 完整审计。
     * [adminConfirmed] 由界面经 SecureGate 指纹 / 密码确认后传入。
     */
    override fun runHat(adminConfirmed: Boolean) {
        if (!appRuntime.ready || hatBusy) return
        val request = buildHatRequest()
        val now = System.currentTimeMillis()
        val gate = com.shadow.allthings.security.FiveHats.preflight(request, now)
        hatGateHint = "闸门：${gate.reason}"
        if (!gate.allowed) {
            appendShadow("五客·${hatKind.label} 已阻断：${gate.reason}")
            return
        }
        if (gate.requiresAdmin && !adminConfirmed) {
            appendShadow("五客·${hatKind.label}：高危动作需要管理员指纹或密码确认。")
            return
        }
        hatBusy = true
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                com.shadow.allthings.security.FiveHats.execute(
                    request = request,
                    now = now,
                    adminConfirmed = adminConfirmed,
                    executor = { req -> com.shadow.allthings.security.HatExecutor.execute(getApplication(), req) },
                    verifier = { req, res -> com.shadow.allthings.security.HatExecutor.verify(getApplication(), req, res) },
                    audit = { stage, detail -> appRuntime.memory.audit("five_hats", stage, detail) }
                )
            }
            hatBusy = false
            hatOutcomes = (listOf(outcome) + hatOutcomes).take(20)
            com.shadow.allthings.bus.NerveBus.emit(
                com.shadow.allthings.bus.NerveBus.Kind.ACTION,
                "FiveHats",
                "${hatKind.label}｜${outcome.status}｜${outcome.detail.take(80)}"
            )
            appendShadow("五客·${hatKind.label} → ${outcome.status}｜${outcome.detail}")
            refreshArsenal()
        }
    }

    // ---------- 数字生命进化（全部由真实战绩换算，不做假进度） ----------
    var evolutionLevel by mutableIntStateOf(1)
        private set
    var evolutionXp by mutableIntStateOf(0)
        private set
    var evolutionTitle by mutableStateOf("初醒之影")
        private set

    private fun refreshEvolution() {
        if (!appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val cards = appRuntime.memory.skills()
            val xp = cards.sumOf { it.successCount } * 10 + cards.size * 20 +
                appRuntime.workflows.all().size * 15 + appRuntime.memory.audits(500).size
            evolutionXp = xp
            evolutionLevel = 1 + xp / 200
            evolutionTitle = when {
                evolutionLevel >= 20 -> "万象之影"
                evolutionLevel >= 10 -> "破限之影"
                evolutionLevel >= 5 -> "游猎之影"
                else -> "初醒之影"
            }
        }
    }

    // ---------- 职业卡（14,640 张，浏览/搜索/对话一键执行） ----------

    var careerQuery by mutableStateOf("")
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
    var careerMs by mutableLongStateOf(0L)
        private set
    var careerBusy by mutableStateOf(false)
        private set

    override fun refreshCareers() {
        if (!appRuntime.ready) return
        careerBusy = true
        viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val recall = appRuntime.careers.recall(careerQuery, careerKind, null, 80)
                    val kinds = appRuntime.careers.kinds()
                    val inds = appRuntime.careers.industries()
                    val total = appRuntime.careers.total()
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
            refreshHubCounts()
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

    /** 主体/武器库入口：切到武器库的职业卡页并加载。 */
    fun openCareerPanel() {
        page = Page.ARSENAL
        arsenalTab = 10
        refreshCareers()
    }

    /** 职业卡一键执行：交给统一对话意图链路（含高危门禁与动作链校验）。 */
    fun runCareerCard(card: com.shadow.allthings.data.CareerCard) {
        if (!appRuntime.ready) return
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("career_sop")) {
            appendShadow("职业卡能力卡已关闭（CapabilityGuard: career_sop）")
            return
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            appRuntime.crossAppMemory.remember(
                "career-${card.id}", "职业卡", card.kind, card.name.take(80)
            )
        }
        page = Page.SUBJECT
        send("执行职业卡 ${card.name}")
    }

    // ---------- 全网技能库（9,000+ 条内置） ----------

    var dexQuery by mutableStateOf("")
    var dexDomain by mutableStateOf<String?>(null)
        private set
    var dexResults by mutableStateOf<List<DexEntry>>(emptyList())
        private set
    var dexDomains by mutableStateOf<List<Pair<String, Int>>>(emptyList())
        private set
    var dexStats by mutableStateOf(DexStats())
        private set
    var dexDetail by mutableStateOf<DexEntry?>(null)
    var dexMs by mutableLongStateOf(0L)
        private set
    var dexProgress by mutableFloatStateOf(0f)
        private set

    val dexReady: Boolean get() = dexStats.total > 0
    private var dexSearchSeq = 0L

    fun refreshDex() {
        if (!appRuntime.ready) return
        val query = dexQuery
        val domain = dexDomain
        val seq = ++dexSearchSeq
        viewModelScope.launch {
            // 防止逐字输入时主线程被 9581 项技能检索阻塞（真机曾触发 ANR）
            delay(120)
            if (seq != dexSearchSeq) return@launch
            val snapshot = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val stats = appRuntime.dex.stats()
                    val domains = appRuntime.dex.domains()
                    val results = appRuntime.dex.search(query, domain, 60)
                    Triple(stats, domains, results to appRuntime.dex.lastSearchMs)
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

    /** 命中技能卡后立即交给主脑动手执行（被安全盾拦截的一律拒绝）。 */
    fun runDexCard(entry: DexEntry) {
        if (entry.blocked) {
            appendShadow(
                "⛔ 技能【${entry.name}】已被 SkillScanner 拦截：" +
                    entry.hits.joinToString("、").ifBlank { "命中高危指令规则" } + "，已禁止执行。"
            )
            return
        }
        if (!appRuntime.ready) return
        appRuntime.dex.markUse(entry.id)
        dexDetail = null
        page = Page.SUBJECT
        val brief = buildString {
            append("执行技能卡【").append(entry.name).append("】")
            if (entry.desc.isNotBlank()) append("：").append(entry.desc)
            if (entry.body.isNotBlank()) append("\n参考步骤：\n").append(entry.body.take(600))
            append("\n直接动手执行，不要只给方案。")
        }
        send(brief)
    }

    /**
     * 锻造：把条目里可落地的部分转成真技能卡（OPEN_URL / OPEN_APP / 读屏）。
     * 没有可落地锚点的条目如实告知，不生成空壳。
     */
    fun forgeDexCard(entry: DexEntry) {
        if (!appRuntime.ready) return
        val forged = com.shadow.allthings.data.SkillForge.forge(entry)
        if (forged == null) {
            appendShadow(
                "📄 「${entry.name}」只有操作剧本、没有可自动化的锚点，保留为资料卡；" +
                    "点「立即执行」会交给影子按正文临场执行。"
            )
            return
        }
        saveForged(listOf(forged))
        dexDetail = null
        appendShadow(
            "⚒ 已锻造成可执行技能卡：${forged.name}\n动作链：" +
                ActionCodec.describe(forged.steps)
        )
    }

    /** 批量锻造当前检索结果（去重、限量），真锻造不出的条目不会掺进来。 */
    override fun forgeDexBatch() {
        if (!appRuntime.ready) return
        val forged = com.shadow.allthings.data.SkillForge.forgeAll(dexResults, 80)
        if (forged.isEmpty()) {
            appendShadow("这批结果里没有可直接固化成动作链的锚点，已全部保留为资料卡。")
            return
        }
        saveForged(forged)
        appendShadow(
            "⚒ 本页锻造完成：新增/更新 ${forged.size} 张可执行技能卡（共检索 ${dexResults.size} 条，" +
                "其余保留为资料卡）。"
        )
    }

    /** 当前领域母版：读屏 + 领域检索。 */
    override fun forgeDexDomainPack() {
        val domain = dexDomain ?: run {
            appendShadow("先在领域条里选一个领域，再锻造该领域的母版卡。")
            return
        }
        val pack = com.shadow.allthings.data.SkillForge.domainPack(domain)
        saveForged(pack)
        appendShadow("⚒ 已生成「$domain」领域母版卡 ${pack.size} 张：读屏提取 + 领域检索。")
    }

    private fun saveForged(list: List<com.shadow.allthings.data.SkillForge.Forged>) {
        for (f in list) {
            appRuntime.memory.saveSkill(
                name = f.name,
                goal = f.goal,
                keywords = f.keywords,
                steps = ActionCodec.encode(f.steps),
                successCount = 0,
                failCount = 0,
                avgMs = 0
            )
            appRuntime.memory.audit("skill", "锻造技能卡 ${f.name}", "来源：全网技能库")
        }
        refreshArsenal()
    }

    // ---------- 66 项工具箱 + 特权通道 ----------
    val shadowTools: List<ShadowTool> = ToolRegistry.tools
    var toolArg by mutableStateOf("")
    var toolOutput by mutableStateOf("")
        private set
    var toolRunning by mutableStateOf(false)
        private set
    var privilege by mutableStateOf(PrivilegeChannel.Status())
        private set

    fun refreshPrivilege() {
        privilege = PrivilegeChannel.refresh()
    }

    override fun togglePrivilege(enabled: Boolean) {
        PrivilegeChannel.setEnabled(getApplication(), enabled)
        if (enabled) PrivilegeChannel.requestShizukuPermission()
        refreshPrivilege()
    }

    fun runShadowTool(tool: ShadowTool) {
        viewModelScope.launch {
            toolRunning = true
            toolOutput = "执行中…"
            toolOutput = withContext(com.shadow.allthings.core.HeavyWork.dispatcher) {
                ToolRegistry.execute(tool, appRuntime, toolArg.trim())
            }
            toolRunning = false
            recordActionReceipt("工具 #${tool.id} ${tool.name}", toolOutput)
            refreshPrivilege()
        }
    }

    /** 一键把预置技能包重新灌进技能库 / 工作流 / 武器库。 */
    fun reinstallSeedSkills() {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            busyLabel = "注入预置技能包…"
            val added = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    com.shadow.allthings.data.SeedSkills.install(
                        appRuntime.memory, appRuntime.workflows, appRuntime.settings, force = true
                    )
                }.getOrDefault(0)
            }
            busyLabel = null
            refreshArsenal()
            appendShadow(
                "🧩 预置技能包已注入 $added 项：技能卡 ${skills.size} 张 · 工作流 ${workflows.size} 条 · 工具 ${tools.size} 个。"
            )
        }
    }

    /** 工具沉淀唯一入口：无论从哪里调用都先沙箱跑通再落库，禁止绕过验证直接写入。 */
    fun saveTool(name: String, runtime: String, code: String, description: String) {
        runAndSaveTool(name, runtime, code, description)
    }

    /** C9：先跑通再沉淀，运行失败/被闸门拦截的工具绝不落库。 */
    override fun runAndSaveTool(name: String, runtime: String, code: String, description: String) {
        if (name.isBlank() || code.isBlank()) return
        if (!gatewayGate(com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL, "tool", code, runtime)) return
        viewModelScope.launch {
            busyLabel = "运行并验证工具…"
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.sandbox.run(code, runtime) }.getOrNull()
            }
            busyLabel = null
            if (result != null && result.ok) {
                appRuntime.memory.saveTool(name.trim(), runtime, code, description.trim())
                appRuntime.memory.audit("tool", "验证并沉淀工具 $name", runtime)
                refreshArsenal()
                toolResult = result.display()
                appendShadow("✅ 工具「${name.trim()}」运行通过并已沉淀：\n${result.display().take(300)}")
            } else {
                val reason = result?.display() ?: "执行异常"
                appendShadow("❌ 工具「${name.trim()}」未保存：运行未通过\n$reason")
            }
        }
    }

    fun runTool(tool: ToolEntry) {
        if (!gatewayGate(com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL, "tool", tool.code, tool.runtime)) return
        viewModelScope.launch {
            toolResult = "执行中…"
            toolResults = toolResults + (tool.id to "执行中…")
            val result = withContext(Dispatchers.IO) { appRuntime.sandbox.run(tool.code, tool.runtime) }
            appRuntime.memory.incrementToolRuns(tool.id)
            toolResult = result.display()
            toolResults = toolResults + (tool.id to result.display())
            refreshArsenal()
        }
    }

    override fun fillDebugInput(example: String) {
        input = example
        page = Page.SUBJECT
        appendShadow("已填入对话调试台：${example.take(50)}")
    }

    fun askCareerCard(card: com.shadow.allthings.data.CareerCard) {
        input = "请按职业卡「${card.name}」的 SOP，帮我分析当前任务并给出执行步骤"
        page = Page.SUBJECT
        appendShadow("已把职业卡「${card.name}」带入对话，直接发送即可继续提问。")
    }

    override fun deleteTool(id: Long) {
        appRuntime.memory.deleteTool(id)
        refreshArsenal()
    }

    override fun createWorkflow(time: String, goal: String, daily: Boolean, condition: String) {
        createWorkflowInternal(time, goal, daily, condition, null)
    }

    private fun createWorkflowInternal(
        time: String,
        goal: String,
        daily: Boolean,
        condition: String = "",
        onceAt: Long? = null
    ): Boolean {
        if (!appRuntime.ready) return false
        val steps = listOf(ActionStep(ActionType.CHAT, target = goal))
        val base = if (daily) {
            "daily:$time"
        } else {
            val epoch = onceAt ?: com.shadow.allthings.runtime.UnifiedScheduler.nextTrigger("daily:$time", System.currentTimeMillis())
            if (epoch == null) {
                appendShadow("❌ 时间格式无法解析，未创建定时任务：$time")
                return false
            }
            "once:$epoch"
        }
        val extra = condition.trim().trimStart('|')
        val trigger = if (extra.isBlank()) base else "$base|$extra"
        val spec = TriggerSpec.parse(trigger)
        val name = (if (daily) "每日 " else "定时 ") + "$time · " + goal.take(10)
        appRuntime.workflows.save(name, trigger, com.shadow.allthings.automation.ActionCodec.encode(steps))
        refreshArsenal()
        appRuntime.alarms.rescheduleAll(appRuntime.workflows.all())
        appendShadow("🕗 已建立工作流「$name」：${spec.summary()}；断网自动入队。")
        return true
    }

    fun toggleWorkflow(entry: WorkflowEntry, enabled: Boolean) {
        appRuntime.workflows.setEnabled(entry.id, enabled)
        if (enabled) appRuntime.alarms.schedule(entry) else appRuntime.alarms.cancel(entry.id)
        refreshArsenal()
    }

    fun runWorkflowNow(entry: WorkflowEntry) {
        viewModelScope.launch {
            busyLabel = "执行工作流…"
            val outcome = withContext(Dispatchers.IO) { appRuntime.engine.runWorkflow(entry.id) }
            busyLabel = null
            appendShadow(
                (if (outcome.ok) "✅ " else "❌ ") + "工作流「${entry.name}」\n" +
                    outcome.log.joinToString("\n")
            )
            refreshArsenal()
        }
    }

    fun deleteWorkflow(entry: WorkflowEntry) {
        appRuntime.alarms.cancel(entry.id)
        appRuntime.workflows.delete(entry.id)
        refreshArsenal()
    }

    fun runSkill(card: SkillCard) {
        viewModelScope.launch {
            busyLabel = "复用技能…"
            val r = withContext(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.chain.executeSkill(card) }.getOrNull() }
            busyLabel = null
            appendShadow(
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
        appRuntime.memory.deleteSkill(id)
        refreshArsenal()
    }

    /** 技能/职业卡增删后立即回写权威源，六个页面同一帧内更新。 */
    private fun refreshHubCounts() {
        viewModelScope.launch(Dispatchers.IO) {
            com.shadow.allthings.core.GlobalUiActions.refresh(appRuntime)
        }
    }

    /**
     * 一键全系统自我体检与免疫自愈（2.0.4）：
     * 扫描 1.16GB 镜像 / SQLCipher 索引 / 无障碍·通知·事件总线·队列 / 技能卡·世界模型 / 安全隔离，
     * 发现异常自动修复，最终把《自我体检与修复报告》落到 [selfAuditReport]。
     */
    fun runSelfAudit() {
        if (selfAuditRunning) return
        selfAuditRunning = true
        selfAuditReport = "正在扫描镜像 / 加密库 / 无障碍 / 通知 / 事件总线 / 队列 / 技能卡 / 世界模型 / 安全隔离…"
        viewModelScope.launch(Dispatchers.IO) {
            val report = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                com.shadow.allthings.diagnostics.SelfAuditAndHealEngine.run(getApplication(), appRuntime, heal = true)
            }.getOrNull()
            selfAuditReport = if (report == null) {
                "自我体检失败：引擎异常（详见诊断包）"
            } else {
                com.shadow.allthings.diagnostics.SelfAuditAndHealEngine.formatReport(report)
            }
            selfAuditRunning = false
            refreshHubCounts()
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                audits = appRuntime.memory.audits(60)
            }
        }
    }

    // ---------- 高危与设置 ----------

    fun clearMemoryNow() {
        if (!appRuntime.ready) return
        appRuntime.chats.clear()
        appRuntime.db.exec("DELETE FROM skills")
        appRuntime.memory.clearMistakes()
        appRuntime.memory.audit("security", "清空记忆（已验证身份）")
        messages = listOf(
            ChatMessage(0, ChatMessage.ROLE_SHADOW, "记忆已清空，七大知识库完整保留。", System.currentTimeMillis())
        )
        refreshArsenal()
        pendingClear = false
        if (digitalLife.finishIfActive(true, "记忆已清空，七大知识库保留", verified = true) != null) syncDigitalLife()
        refreshHubCounts()
    }

    fun cancelClear() {
        pendingClear = false
        if (digitalLife.finishIfActive(false, "已取消清空记忆") != null) syncDigitalLife()
    }

    fun openSettings() {
        refreshVoiceEngines()
        refreshResourcePacks()
        refreshFfmpeg()
        refreshTailscale()
        refreshX402()
        notifyTargets = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            if (appRuntime.ready) appRuntime.settings.notifyBrainTargets else ""
        }.getOrDefault("")
        showSettings = true
    }

    /** 通知大脑目标应用过滤（2.0.4 P1-1）：留空 = 全机默认可用。 */
    var notifyTargets by mutableStateOf("")

    fun useNotifyTargets(value: String) {
        notifyTargets = value
        if (appRuntime.ready) appRuntime.settings.notifyBrainTargets = value
    }

    fun closeSettings() {
        showSettings = false
    }

    fun saveSettings(
        voice: Boolean,
        swarm: Boolean,
        learn: Boolean,
        rate: Float,
        token: String
    ) {
        if (!appRuntime.ready) {
            showSettings = false
            return
        }
        appRuntime.settings.voiceEnabled = voice
        appRuntime.settings.swarmEnabled = swarm
        appRuntime.settings.autoSkillLearn = learn
        appRuntime.settings.speechRate = rate
        if (token.isNotBlank()) appRuntime.settings.deviceToken = token
        voiceEnabled = voice
        swarmEnabled = swarm
        autoLearn = learn
        speechRate = rate
        showSettings = false
        appendShadow("设置已保存（设备令牌经 Android Keystore 包裹后落盘）。")
    }

    // ---------- 机甲主视觉 / 自定义形象 ----------

    /** 自定义形象文件路径；为 null 时主界面渲染默认全息机甲。 */
    var avatarPath by mutableStateOf<String?>(null)
        private set

    private fun avatarFile(): File = File(getApplication<Application>().filesDir, "avatar.png")

    /** 启动时把已保存的形象挂回来（没有就保持默认机甲）。 */
    fun loadAvatar() {
        val file = avatarFile()
        avatarPath = if (file.isFile && file.length() > 0) file.absolutePath else null
    }

    /** 从相册选一张图作为形象：压缩到 1080px 内再落盘，避免大图拖垮 Canvas。 */
    fun setAvatar(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val target = avatarFile()
                    getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                        ?: error("无法读取所选图片")
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(target.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 1080 || bounds.outHeight / sample > 1080) sample *= 2
                    val bitmap = android.graphics.BitmapFactory.decodeFile(
                        target.absolutePath,
                        android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                    ) ?: error("图片解码失败，换一张试试")
                    target.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                    target.absolutePath
                }
            }
            result.onSuccess { path ->
                avatarPath = path
                appendShadow("形象已换成你选的这张图，点一下图纸即可恢复默认。")
            }.onFailure {
                appendShadow("❌ 换形象失败：${it.message}")
            }
        }
    }

    fun resetAvatar() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { avatarFile().delete() }
        avatarPath = null
        appendShadow("形象已恢复为默认图纸。")
    }

    // ---------- 真视觉 ----------

    override fun authorizeVision() {
        if (VisionHub.isCaptureReady()) {
            captureVision()
            return
        }
        val launcher = requestScreenPermission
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
        viewModelScope.launch {
            delay(400)
            captureVision()
        }
        refreshPermissionStatus()
    }

    fun onVisionDenied() {
        visionReady = false
        visionError = "你取消了截屏授权"
        refreshPermissionStatus()
    }

    override fun captureVision() {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            visionBusy = true
            val frame = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { VisionHub.readScreen() }.getOrNull()
            }
            visionFrame = frame
            visionBitmap = VisionHub.latestBitmap
            visionReady = VisionHub.isCaptureReady()
            visionError = VisionHub.lastError
            visionBusy = false
            if (frame != null) appRuntime.settings.lastVisionAt = System.currentTimeMillis()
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
        viewModelScope.launch {
            visionBusy = true
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { VisionHub.tapText(query) }.getOrNull()
            }
            visionBusy = false
            appendShadow(
                if (result?.ok == true) "🤖 ${result.detail}"
                else "❌ ${result?.detail ?: "看屏点击失败"}"
            )
            delay(280)
            captureVision()
        }
    }

    override fun stopVision() {
        com.shadow.allthings.vision.ScreenCaptureService.stop(getApplication())
        VisionHub.reset()
        visionReady = false
        visionFrame = null
        visionBitmap = null
        visionError = null
    }

    // ---------- 端侧中文语音引擎 ----------

    fun refreshVoiceEngines() {
        if (!appRuntime.ready) return
        asrReady = appRuntime.asr.isReady()
        voiceEngineStatus = appRuntime.asr.status() + " · 播报：${appRuntime.voice.ttsStatus()}"
    }

    fun useOfflineModel(value: Boolean) {
        preferOfflineModel = value
        if (appRuntime.ready) appRuntime.settings.preferOfflineModel = value
    }

    // ---------- 全能助手中枢 ----------

    var bubbleOn by mutableStateOf(false)
        private set
    var requestOverlayPermission: (() -> Unit)? = null

    /** 主界面生命周期：前台隐藏悬浮球，退后台时才显示（避免主页重叠）。 */
    fun onAppForeground(foreground: Boolean) {
        com.shadow.allthings.assistant.AssistantBubbleService.onAppForeground(foreground)
        if (foreground) return
        if (!appRuntime.ready || !bubbleOn) return
        val context = getApplication<Application>()
        if (android.provider.Settings.canDrawOverlays(context) &&
            !com.shadow.allthings.assistant.AssistantBubbleService.isRunning
        ) startBubble()
    }

    fun toggleBubble() {
        val context = getApplication<Application>()
        if (bubbleOn) {
            com.shadow.allthings.assistant.AssistantBubbleService.stop(context)
            bubbleOn = false
            appendShadow("悬浮球已关闭。")
            return
        }
        if (!android.provider.Settings.canDrawOverlays(context)) {
            appendShadow("需要「显示在其他应用上层」权限，正在打开授权页…")
            requestOverlayPermission?.invoke()
            return
        }
        startBubble()
    }

    fun onOverlayGranted() {
        val forGhost = pendingGhostPip
        pendingGhostPip = false
        if (forGhost) startGhostPip() else startBubble()
    }

    // ---------- 幽灵画中画 ----------

    var ghostPipOn by mutableStateOf(false)
        private set
    var ghostPipNote by mutableStateOf("")
        private set
    private var pendingGhostPip = false

    fun toggleGhostPip() {
        val context = getApplication<Application>()
        if (com.shadow.allthings.vision.GhostPipService.isRunning) {
            com.shadow.allthings.vision.GhostPipService.stop(context)
            ghostPipOn = false
            ghostPipNote = "幽灵窗已关闭。"
            return
        }
        if (!android.provider.Settings.canDrawOverlays(context)) {
            pendingGhostPip = true
            ghostPipNote = "需要「显示在其他应用上层」权限，正在打开授权页…"
            requestOverlayPermission?.invoke()
            return
        }
        startGhostPip()
    }

    private fun startGhostPip() {
        if (!VisionHub.isCaptureReady()) {
            ghostPipOn = false
            ghostPipNote = "先在上方「视觉」里授权截屏，幽灵窗才有真实画面。"
            return
        }
        com.shadow.allthings.vision.GhostPipService.start(getApplication())
        ghostPipOn = true
        ghostPipNote = "幽灵窗已开启：单指拖动、双指缩放、✕ 关闭。"
    }

    private fun startBubble() {
        com.shadow.allthings.assistant.AssistantBubbleService.start(getApplication())
        bubbleOn = true
        appendShadow("悬浮球已开启：任意界面点它就能唤起助手中枢。")
    }

    fun showAssistant() {
        openAssistant = true
    }

    fun hideAssistant() {
        openAssistant = false
    }

    /** 语音 / 输入法 / 剪贴板 / 悬浮球统一从这里进中枢。必须在主线程调用。 */
    fun submitToHub(
        text: String,
        source: com.shadow.allthings.assistant.OmniAssistantHub.Source =
            com.shadow.allthings.assistant.OmniAssistantHub.Source.TEXT
    ) {
        val reply = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.assistant.OmniAssistantHub.submit(text, source)
        }.getOrElse {
            appendShadow("❌ 助手中枢异常：${it.message}")
            return
        }
        appendShadow("🤖 ${reply.text}（${reply.level.label} · ${reply.elapsedMs}ms）")
    }

    private val assistantOrgans = object : com.shadow.allthings.assistant.HubOrgans {

        override fun gotoPage(key: String): String? {
            val target = when (key.lowercase()) {
                "subject" -> Page.SUBJECT
                "browser" -> Page.BROWSER
                "link" -> Page.LINK
                "knowledge" -> Page.KNOWLEDGE
                "arsenal" -> Page.ARSENAL
                else -> null
            } ?: return null
            page = target
            return "已切到「${target.label}」页。"
        }

        override fun gotoPage(key: String, params: Map<String, String>): String? =
            this@ShadowViewModel.gotoPage(key, params) ?: gotoPage(key)

        override fun runTool(id: Int): String? {
            val tool = ToolRegistry.tools.firstOrNull { it.id == id } ?: return null
            runShadowTool(tool)
            return "已下发工具「${tool.name}」，结果会打到对话里。"
        }

        override fun selfCheck(): String {
            if (!appRuntime.ready) return "核心存储未就绪，先看启动页的原因。"
            refreshVitals()
            val screenA11y = if (AccessibilityBridge.isReady()) "看屏操控已开" else "看屏操控未开"
            val hubA11y = if (com.shadow.allthings.assistant.AssistantAccessibilityService.isReady())
                "文字助手操控已开" else "文字助手操控未开"
            return "自检：七大知识库 ${appRuntime.knowledge.total()} 条；技能卡 ${appRuntime.memory.skills().size} 张；" +
                "错题 ${appRuntime.memory.mistakes().size} 条；工具 ${ToolRegistry.tools.size} 项；" +
                "$screenA11y；$hubA11y；电量 $batteryPercent%（${if (charging) "充电中" else "未充电"}）。\n" +
                com.shadow.allthings.core.CoreBase.report(appRuntime)
        }

        override fun cleanUp(): String = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.swarm.MemorySentinel.trim(
                getApplication(), aggressive = true, reason = "助手清理"
            )
        }.getOrElse { "清理失败：${it.message}" }

        override fun vitals(): String {
            refreshVitals()
            return "生命体征：电量 $batteryPercent%（${if (charging) "充电中" else "电池供电"}）· " +
                "温度档 $thermalStatus · 可用内存 ${memAvailMb}MB · 网络 ${network.label}。"
        }

        override fun captureScreen(): String {
            authorizeVision()
            return "已发起截屏授权 / 识屏，画面到手后结果会打到对话里。"
        }

        override fun runSkillCard(goal: String): String? {
            if (!appRuntime.ready) return null
            val card = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.memory.matchSkill(goal) }.getOrNull() ?: return null
            val taskId = com.shadow.allthings.runtime.TaskRegistry.submit("技能卡 ${card.name}")
            viewModelScope.launch {
                com.shadow.allthings.runtime.TaskRegistry.start(taskId)
                busyLabel = "复用技能卡…"
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.chain.executeSkill(card, goal) }.getOrNull()
                }
                busyLabel = null
                com.shadow.allthings.runtime.TaskRegistry.complete(
                    taskId, result?.ok == true,
                    result?.detail ?: "执行异常"
                )
                appendShadow(
                    when {
                        result == null -> "❌ 肌肉记忆「${card.name}」执行异常"
                        result.ok -> "✅ 肌肉记忆「${card.name}」：${result.detail}（${result.elapsedMs}ms）"
                        else -> "❌ 肌肉记忆「${card.name}」：${result.detail}"
                    }
                )
            }
            return "肌肉记忆命中「${card.name}」（成功率 ${card.reliability}%），已受理（回执 $taskId），结果稍后写入对话。"
        }

        override fun lookupKnowledge(query: String): String? = assistantKnowledge(query)

        /**
         * 自主探索：没现成技能卡时边看边试；跑通即把「只含成功步」的轨迹固化成技能卡，
         * 下次同一句话直接命中第一级肌肉记忆。
         */
        override fun runExplore(goal: String): String? {
            if (!appRuntime.ready) return "核心存储未就绪，探索没法开始。"
            if (!AccessibilityBridge.isReady()) return "自主探索需要「看屏操控」：请先开启无障碍。"
            val taskId = com.shadow.allthings.runtime.TaskRegistry.submit("自主探索 $goal")
            viewModelScope.launch {
                com.shadow.allthings.runtime.TaskRegistry.start(taskId)
                busyLabel = "自主探索中…"
                val started = System.currentTimeMillis()
                // 5.6.2 通用闭环优先：Droidrun/ARTEMIS/Mika/ApkClaw 验证过的
                // observe → 单原子动作 → 差分反思 → 现学现记，逐步可回放且与语音共享会话互斥；
                // 失败或超时无缝回落既有 AutonomousExplorer，不破坏既有行为与真机 E2E。
                val universal = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        com.shadow.allthings.runtime.UniversalAgentRunner.run(
                            goal = goal,
                            turnGate = com.shadow.allthings.voice.VoiceStreamBridge.gate
                        )
                    }.getOrNull()
                }
                if (universal != null && universal.ok) {
                    busyLabel = null
                    com.shadow.allthings.runtime.TaskRegistry.complete(taskId, true, universal.summary())
                    appendShadow(
                        "🧠 通用闭环跑通：${universal.reason}；${universal.steps} 步可回放（${universal.replayId}），" +
                            "习得 ${universal.skills.size} 条经验，换路 ${universal.routeChanges} 次。"
                    )
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { com.shadow.allthings.automation.AutonomousExplorer.exploreAll(goal) }.getOrNull()
                }
                busyLabel = null
                if (result == null) {
                    com.shadow.allthings.runtime.TaskRegistry.complete(taskId, false, "探索异常退出")
                    appendShadow("🧭 自主探索异常退出：没有拿到结果。目标：$goal")
                    return@launch
                }
                com.shadow.allthings.runtime.TaskRegistry.complete(taskId, result.success, result.note)
                if (result.success) {
                    val card = withContext(Dispatchers.IO) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                            appRuntime.miner.distill(goal, result.steps, System.currentTimeMillis() - started)
                        }.getOrNull()
                    }
                    skills = appRuntime.memory.skills()
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.memory.audit("自主探索习得", "$goal · ${result.steps.size} 步") }
                    appendShadow(
                        "✅ 自主探索跑通：${result.note}；已固化成技能卡「${card?.name ?: goal}」" +
                            "（标注：自主探索习得）。下次说同样的话会直接秒发。"
                    )
                    refreshMemory()
                } else {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        appRuntime.miner.recordFailure(goal, "自主探索失败：${result.note}", result.steps)
                    }
                    appendShadow("🧭 自主探索：${result.note}（试了 ${result.pathsTried} 条路径，已写进错题本）")
                }
            }
            return "已受理自主探索「$goal」（回执 $taskId）：我会先读屏幕编号，边点边验证，最多 3 条路径；" +
                "跑通后把精简轨迹固化成技能卡。中途要停就说「算了」。"
        }
    }

    private fun setupAssistant() {
        if (!appRuntime.ready) return
        val hub = com.shadow.allthings.assistant.OmniAssistantHub
        val core = com.shadow.allthings.assistant.AssistantCore
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            core.init(getApplication())
            core.knowledgeFallback = { query -> assistantKnowledge(query) }
            hub.organs = assistantOrgans

            core.registerSkill("知识库", listOf("知识库", "七大知识库", "资料库")) {
                page = Page.KNOWLEDGE
                "已切到「知识库」页；说「搜索 关键词」我直接在七大知识库里翻。"
            }
            core.registerSkill("自检", listOf("自检", "状态", "体检")) { assistantOrgans.selfCheck() }
            // 「打开设置 / 系统设置」= 系统设置 App（用户说这句话的真实意图），
            // 裸「设置 / 偏好 / 选项」才是本应用的设置面板。
            // matchSkill 取最长关键字，故 4 字短语「打开设置」优先于 2 字「设置」，不会互相截胡。
            core.registerSkill("打开系统设置", listOf("打开设置", "打开系统设置", "系统设置")) {
                com.shadow.allthings.assistant.AssistantCore.openSystemPage("系统设置")
                    ?: "没能打开系统设置：系统拒绝或不支持该入口。"
            }
            core.registerSkill("设置", listOf("设置", "偏好", "选项")) {
                openSettings()
                "设置面板已打开。"
            }
            core.registerSkill("清理", listOf("清理", "清缓存", "释放内存")) { assistantOrgans.cleanUp() }
            core.registerSkill("扫描局域网", listOf("扫描局域网", "扫局域网", "发现设备")) {
                scanLan()
                "正在扫描局域网，发现的设备会落到连接页。"
            }
            core.registerSkill("截屏", listOf("截屏", "截图")) { assistantOrgans.captureScreen() }
            core.registerSkill("脚本", listOf("脚本", "写代码", "python", "quickjs")) { text ->
                val code = assistantCode(text)
                if (code == null) {
                    "把代码一起说给我，比如「脚本 print(1)」；也可以去武器库用积木拼。"
                } else {
                    executeScript(code, if (text.contains("python", true)) "python" else "js")
                    "已提交沙箱执行，结果会打到对话里。"
                }
            }
            core.registerSkill("清空记忆", listOf("清空记忆", "清空聊天", "清理记忆")) {
                pendingClear = true
                "清空记忆要指纹或密码确认，确认框已经弹出。"
            }
            core.registerSkill("核心底座", listOf("核心底座", "底座自检", "核心能力")) {
                com.shadow.allthings.core.CoreBase.report(appRuntime)
            }
            core.registerSkill("思维链", listOf("思维链", "思考", "推理")) { text ->
                val target = text
                    .replace("思维链", "").replace("思考", "").replace("推理", "")
                    .replace("一下", "").trim()
                    .ifBlank { "自检" }
                com.shadow.allthings.core.ReasoningChain.trace(target).summary
            }
            core.registerSkill("五客", listOf("五客", "白客", "灰客", "黑客", "红客", "极客")) {
                "五客能力目录（武器库→五客 页可执行，全部走「授权范围→安全闸门→执行→独立校验→审计」）：\n" +
                    com.shadow.allthings.security.FiveHats.catalog().joinToString("\n") {
                        "· ${it.kind.label}（${it.kind.risk}）：${it.actions.joinToString("、")}｜${it.scopeRule}"
                    }
            }
            core.registerSkill("知识蒸馏", listOf("蒸馏", "采集知识", "知识闭环")) { text ->
                page = Page.KNOWLEDGE
                distillTopic = text
                    .replace("知识蒸馏", "").replace("蒸馏", "").replace("采集知识", "")
                    .replace("知识闭环", "").trim()
                    .ifBlank { kbQuery }
                openDistill()
                if (distillTopic.isBlank()) {
                    "把要采集的公开主题一起说给我，比如「蒸馏 劳动法 试用期」。"
                } else {
                    runKnowledgeDistill()
                    "已按 ${library.label} 规划蒸馏「$distillTopic」，结果会打到知识库页与对话里。"
                }
            }
            hubNote = "中枢就绪：${core.skillLabels().size} 个内部功能 · ${ToolRegistry.tools.size} 项工具 · 五级路由"
        }.onFailure {
            hubNote = "中枢装配失败：${it.message}"
        }
    }

    /** 第六级兜底：七大知识库 FTS5 优先，其次对话百科。 */
    private fun assistantKnowledge(query: String): String? {
        if (!appRuntime.ready) return null
        val q = query.trim()
        if (q.isEmpty()) return null
        val hits = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.knowledge.search(q, limit = 3) }.getOrDefault(emptyList())
        if (hits.isNotEmpty()) {
            // 统一走 KnowledgeAnswer：首行点题 + 正文完整 + 作者写明的 SOP，不再只吐 90 字摘要。
            return com.shadow.allthings.dialog.KnowledgeAnswer.compose(hits.first(), hits.drop(1))
        }
        if (!appRuntime.chatbook.ready) return null
        val talked = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.chatbook.ask(q, limit = 2) }.getOrDefault(emptyList())
        if (talked.isEmpty()) return null
        val pair = talked.first()
        return "${pair.second}（对话百科命中：${pair.first}）"
    }

    private fun assistantCode(text: String): String? {
        Regex("```(?:python|py|js|javascript)?\\s*([\\s\\S]*?)```").find(text)?.let {
            return it.groupValues[1].trim().takeIf { code -> code.isNotBlank() }
        }
        val idx = text.indexOf("脚本")
        if (idx >= 0) {
            val tail = text.substring(idx + 2).removePrefix("运行").trim()
            if (tail.isNotEmpty()) return tail
        }
        return null
    }

    // ---------- Home Assistant ----------

    override fun saveHa(url: String, token: String) {
        if (!appRuntime.ready) return
        appRuntime.settings.haBaseUrl = HomeAssistantClient.normalize(url)
        if (token.isNotBlank()) appRuntime.settings.haToken = token
        haUrl = appRuntime.settings.haBaseUrl
        haToken = appRuntime.settings.haToken
        connectHa()
    }

    fun connectHa() {
        if (!appRuntime.ready) return
        if (!appRuntime.ha.configured()) {
            haStatus = "先填地址和长期访问令牌"
            return
        }
        viewModelScope.launch {
            haBusy = true
            haStatus = "连接中…"
            val ping = withContext(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.ha.ping() }.getOrNull() }
            if (ping == null) {
                haBusy = false
                haStatus = "连接失败：地址不通或令牌无效"
                return@launch
            }
            val states = withContext(Dispatchers.IO) { appRuntime.ha.states() }
            haEntities = states
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { com.shadow.allthings.sensing.EnvOmniHub.observeHa(states) }
            haStatus = "$ping · 实体 ${states.size} 个"
            appRuntime.haSocket.start()
            haBusy = false
        }
    }

    override fun disconnectHa() {
        if (!appRuntime.ready) return
        appRuntime.haSocket.stop()
        haEntities = emptyList()
        haStatus = "已断开"
    }

    override fun toggleHa(entity: HaEntity) {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            haStatus = "下发控制：${entity.name}…"
            val error = withContext(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.ha.toggle(entity) }.getOrNull() }
            if (error != null) {
                haStatus = "控制失败：$error"
                return@launch
            }
            haStatus = "已执行：${entity.name} · ${entity.actionLabel()}"
            val states = withContext(Dispatchers.IO) { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.ha.states() }.getOrNull() }
            if (!states.isNullOrEmpty()) {
                haEntities = states
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { com.shadow.allthings.sensing.EnvOmniHub.observeHa(states) }
            }
        }
    }

    override fun runHaScene(entity: HaEntity) {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    appRuntime.ha.callService(entity.domain, "turn_on", entity.entityId)
                }.getOrNull()
            }
            haStatus = if (error == null) "已执行：${entity.name}" else "执行失败：$error"
        }
    }

    override fun discoverHa() {
        if (!appRuntime.ready || mdnsBusy) return
        mdnsBusy = true
        haStatus = "mDNS 发现中（约 9 秒）…"
        appRuntime.mdns.discover(
            onFound = { found ->
                viewModelScope.launch {
                    haUrl = found.url
                    appRuntime.settings.haBaseUrl = found.url
                    haStatus = "发现「${found.name}」→ ${found.url}"
                }
            },
            onDone = { message ->
                viewModelScope.launch {
                    mdnsBusy = false
                    haStatus = message
                }
            }
        )
    }

    // ---------- v2.3.1 技能模板 JSON 导入导出（运行期自进化，免重打包） ----------

    fun exportSkillTemplates(uri: Uri) {
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val json = skillStore.exportJson()
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: throw IllegalStateException("无法打开导出文件")
                    "已导出 ${skillStore.all().size} 个技能模板：$uri"
                }.getOrElse { "导出失败：${it.message}" }
            }
            appendShadow("🛠 $msg")
        }
    }

    fun importSkillTemplates(uri: Uri) {
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val text = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: throw IllegalStateException("无法读取导入文件")
                    val res = skillStore.importJson(text)
                    val n = res.getOrThrow()
                    "已导入 $n 个技能模板，当前共 ${skillStore.all().size} 个"
                }.getOrElse { "导入失败：${it.message}" }
            }
            appendShadow("🛠 $msg")
        }
    }

    // ---------- 图标模板（OpenCV） ----------

    fun refreshTemplates() {
        if (!appRuntime.ready) return
        templates = appRuntime.templates.list()
    }

    override fun importTemplate(uri: Uri) {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.templates.import(uri).getOrThrow() }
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
        if (!appRuntime.ready) return
        viewModelScope.launch {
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
        if (!appRuntime.ready) return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { VisionHub.tapTemplate(name) }.getOrNull()
            }
            appendShadow(
                if (result?.ok == true) "🖼 ${result.detail}"
                else "❌ ${result?.detail ?: "找图点击失败"}"
            )
            delay(260)
            captureVision()
        }
    }

    override fun deleteTemplate(name: String) {
        if (!appRuntime.ready) return
        appRuntime.templates.delete(name)
        templateHits = emptyList()
        templateStatus = "已删除模板「$name」"
        refreshTemplates()
    }

    // ---------- 诊断包 ----------

    fun exportDiagnostics() {
        if (!appRuntime.ready || diagnosticsBusy) return
        viewModelScope.launch {
            diagnosticsBusy = true
            val result = appRuntime.diagnostics.export(includeScreenText = false)
            diagnosticsBusy = false
            result.onSuccess { file ->
                diagnosticsFile = file
                appendShadow(
                    "📦 诊断包已生成：${file.name}（${file.length() / 1024} KB）。" +
                        "已脱敏、不含密钥和画面文字；选微信/文件传输回传即可。"
                )
                TraceLog.add("diagnostics", "导出 ${file.name}")
            }.onFailure {
                appendShadow("❌ 诊断包导出失败：${it.message}")
            }
        }
    }

    fun clearDiagnosticsFile() {
        diagnosticsFile = null
    }

    // ---------- 状态机挂机 ----------

    override fun startGame() {
        if (!appRuntime.ready || gameRunning) return
        val plan = GamePlanParser.parse(gamePlanText, gameGoalScene, gameMaxRounds)
        if (plan.scenes.isEmpty()) {
            appendShadow("🧩 计划为空：按「场景=/关键词=/动作=」填写，场景之间用 --- 分隔")
            return
        }
        gameRunning = true
        gameRound = 0
        gameScene = "识别中"
        gameLog = emptyList()
        gameJob = viewModelScope.launch {
            val runner = GameRunner(plan, onEvent = { message ->
                viewModelScope.launch {
                    gameLog = (gameLog + message).takeLast(80)
                    if (message.contains("场景：")) {
                        gameScene = message.substringAfter("场景：").substringBefore("（").trim()
                    }
                    TraceLog.add("game", message)
                }
            }, runtime = appRuntime)
            withContext(Dispatchers.IO) { runner.run() }
            gameRunning = false
            TraceLog.add("game", "挂机结束")
        }
    }

    override fun stopGame() {
        gameJob?.cancel()
        gameJob = null
        gameRunning = false
        appendShadow("⏹ 已停止挂机")
        TraceLog.add("game", "用户手动停止")
    }

    override fun detectGameSceneNow() {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            val plan = GamePlanParser.parse(gamePlanText, gameGoalScene, gameMaxRounds)
            val frame = withContext(Dispatchers.IO) { VisionHub.readScreen() }
            if (frame == null) {
                gameScene = "截图失败"
                appendShadow("❌ ${VisionHub.lastError ?: "识屏失败"}")
                return@launch
            }
            val scene = plan.scenes.firstOrNull { candidate ->
                candidate.keywords.any { frame.contains(it) }
            }
            gameScene = scene?.name ?: "未识别"
            appendShadow("🔎 当前场景：${scene?.name ?: "未识别"}（${frame.blocks.size} 个文字块）")
        }
    }

    // ---------- 原生脚本合成（零大模型） ----------

    /** 真机全量底座巡检：技能库/工具协议/职业卡五步 SOP/知识库口径全部现场计算，不写死数字。 */
    private fun runBaseFullAudit() {
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val dexStats = runCatching { appRuntime.dex.stats() }.getOrNull()
                    val skillsTotal = dexStats?.total ?: 0
                    val domains = dexStats?.domains ?: 0
                    val blocked = dexStats?.blocked ?: 0
                    val warned = dexStats?.warned ?: 0
                    val tools = com.shadow.allthings.automation.ToolRegistry.tools
                    val protocols = com.shadow.allthings.omni.ToolProtocolCatalog.all
                    val expectedIds = tools.map { "tool:${it.id}" }.toSet()
                    val protocolValid = protocols.count { d ->
                        d.id in expectedIds && d.name.isNotBlank() && d.domain.isNotBlank() &&
                            d.status == com.shadow.allthings.omni.CapabilityStatus.READY
                    }
                    val protoStats = com.shadow.allthings.omni.ToolProtocolCatalog.stats()
                    val careerSamples = runCatching { appRuntime.careers.search("", limit = 5) }.getOrDefault(emptyList())
                    val fiveStepValid = careerSamples.count { card ->
                        card.sop.lines().count { it.trim().isNotEmpty() } >= 5 && card.steps.isNotBlank()
                    }
                    val st = com.shadow.allthings.core.GlobalUiStateHub.current
                    buildString {
                        appendLine("🧱 底座全量巡检（真机现场计算）")
                        appendLine("• 技能库：$skillsTotal 项（领域 $domains · 安全拦截 $blocked · 留意 $warned）")
                        appendLine("• 工具协议：$protocolValid/${tools.size} 项通过（唯一编号 ${tools.map { it.id }.distinct().size} · ${protoStats.summary()}）")
                        appendLine("• 职业卡：${st.careerCount} 张（抽样五步 SOP 有效 $fiveStepValid/${careerSamples.size}）")
                        append("• 知识底座：七库 ${st.sevenLibraryCount} + 对话百科 ${st.encyclopediaCount} = ${st.knowledgeTotal}")
                    }
                }.getOrElse { "底座全量巡检失败：${it.message}" }
            }
            appendShadow(report)
        }
    }

    // ---------- 本地指令（打字直达，不经过主脑） ----------
    private fun handleLocalCommand(text: String): Boolean {
        val t = text.trim()
        val politeStripped = t.removePrefix("帮我").removePrefix("请").removePrefix("麻烦").trim()
        if (politeStripped.startsWith("查百科") || politeStripped.startsWith("问百科")) {
            val q = politeStripped.removePrefix("查百科").removePrefix("问百科").trim('：', ':', '，', ',', ' ')
            if (q.isBlank()) {
                appendShadow("请提供要查的百科问题，例如：查百科：小孩发烧怎么退烧最快")
                return true
            }
            viewModelScope.launch {
                val hit = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                        if (appRuntime.ready) appRuntime.chatbook.ask(q, limit = 1) else emptyList()
                    }.getOrDefault(emptyList()).firstOrNull()
                }
                if (hit != null) {
                    appendShadow("📖 对话百科命中「${hit.first}」\n${hit.second}")
                } else {
                    appendShadow("📖 对话百科未命中「$q」：42 万条里没有足够贴近的问答，不编造答案。")
                }
            }
            return true
        }
        if (t == "底座全量巡检" || t == "全量底座巡检" || t == "底座巡检") {
            runBaseFullAudit()
            return true
        }
        if (handleLinkCommand(t)) return true
        // v2.3.5 手势示教 / 文档问答 / 语音通话代聊（只允许机主显式指令）
        if (t == "手势示教学习" || t == "开始手势示教" || t == "开始示教") {
            startVisualTeaching(); return true
        }
        if (t == "结束手势示教" || t == "结束示教" || t == "保存示教") {
            stopVisualTeaching(); return true
        }
        if (t.startsWith("问文档") || t.startsWith("总结文档") || t.startsWith("文档里") || t.startsWith("这份文档")) {
            askDocument(t.removePrefix("问文档").removePrefix("总结文档").trim().ifBlank { "请总结并提炼关键数据" })
            return true
        }
        if (t == "挂断电话" || t == "结束通话" || t == "挂断") {
            if (callAgent.isActive) { endCall(); return true }
        }
        if (t == "接管通话" || t == "我来接管") {
            if (callAgent.isActive) { takeoverCall(); return true }
        }
        if (t.contains("替我打电话") || t.contains("帮我打电话") || t.contains("替我打给") ||
            t.contains("帮我打给") || t.contains("接听语音") || t.contains("跟对方聊") || t.contains("代聊")) {
            if (startCallByCommand(t)) return true
        }
        // 1.16.7 IntentRouter：主体页「自主探索」与对话「探索 xxx」统一走真实探索导航
        if (t.startsWith("自主探索") || t.startsWith("探索")) {
            val goal = t.removePrefix("自主探索").removePrefix("探索")
                .trim('：', ':', ' ', '，', '-', '—')
                .ifBlank { "寻找当前页面的主要功能入口" }
            val msg = assistantOrgans.runExplore(goal)
            if (msg != null) appendShadow(msg)
            return true
        }
        when {
            t.startsWith("演示造卡") || t == "开始录制" -> {
                startDemoRecord(); return true
            }
            t.startsWith("结束造卡") || t == "结束录制" -> {
                stopDemoRecord(); return true
            }
            t.startsWith("续跑蜂群") || t.startsWith("断点续跑") || t == "继续蜂群" -> {
                resumeSwarm(); return true
            }
            t.startsWith("蜂群断点") || t == "蜂群状态" -> {
                showSwarmCheckpoint(); return true
            }
            t.startsWith("总线状态") -> {
                val bus = com.shadow.allthings.bus.NerveBus
                appendShadow(
                    "🧠 神经总线：在线模块 ${bus.onlineCount()} 个" +
                        (if (bus.onlineModules().isEmpty()) "（尚未全部挂载）" else "：${bus.onlineModules().joinToString("、")}") +
                        "\n最后信号：${bus.lastSignal?.let { "${it.kind}/${it.source} ${it.detail}" } ?: "无"}"
                )
                return true
            }
            t.startsWith("导出镜像") -> {
                val pass = t.removePrefix("导出镜像").trim().ifBlank { "shadow-mirror" }
                if (pass.length < 6) { appendShadow("口令至少 6 位，例如：导出镜像 shadow2026"); return true }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { exportKnowledgeImage(pass) }
                    .onFailure { appendShadow("❌ 导出失败：${it.message}") }
                return true
            }
            t.startsWith("导入镜像") -> {
                val rest = t.removePrefix("导入镜像").trim()
                val sep = rest.lastIndexOf('|')
                if (sep <= 0) { appendShadow("格式：导入镜像 /路径/xxx.shadowimg|口令"); return true }
                val path = rest.substring(0, sep).trim()
                val pass = rest.substring(sep + 1).trim()
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { importKnowledgeImage(path, pass) }
                    .onFailure { appendShadow("❌ 导入失败：${it.message}") }
                return true
            }
            t.startsWith("解析视频时间轴") -> {
                if (!com.shadow.allthings.core.CapabilityGuard.isOn("video_timeline")) {
                    appendShadow("动眼·长视频时间轴能力卡已关闭。"); return true
                }
                val raw = t.removePrefix("解析视频时间轴").trim()
                if (raw.isBlank()) {
                    appendShadow("格式：解析视频时间轴 content://... 或 /sdcard/xxx.mp4"); return true
                }
                viewModelScope.launch {
                    busyLabel = "本地抽帧 + OCR + 离线语音解析中…"
                    val uri = if (raw.startsWith("content://") || raw.startsWith("file://")) {
                        android.net.Uri.parse(raw)
                    } else android.net.Uri.fromFile(java.io.File(raw))
                    val res = withContext(Dispatchers.IO) {
                        com.shadow.allthings.vision.VideoTimelineAnalyzer.analyze(getApplication(), uri)
                    }
                    busyLabel = null
                    res.onSuccess { r ->
                        appendShadow("🎞 本地视频时间轴：${r.title}（${r.segments.size} 段 / 突变 ${r.sceneCuts.size} 处 / 语音=${r.speechAvailable} / ${r.elapsedMs}ms）\n${r.brief()}")
                        val pro = com.shadow.allthings.vision.VideoTimelineAnalyzer.professionalSegments(r)
                        if (pro.isNotEmpty() && com.shadow.allthings.core.OmniNetAutoSync.enabled(appRuntime)) {
                            var saved = 0
                            withContext(Dispatchers.IO) {
                                pro.take(3).forEach { seg ->
                                    if (com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                                            com.shadow.allthings.core.OmniNetAutoSync.syncKnowledge(
                                                question = "${r.title} 视频要点",
                                                answer = seg,
                                                source = "video_timeline:${r.title}",
                                                titleOverride = "${r.title.take(28)}-${r.segments.first().startMs}",
                                                runtime = appRuntime
                                            )
                                        }.getOrDefault(false)
                                    ) saved++
                                }
                            }
                            appendShadow("🧬 视频专业知识点经 StoragePolicy 门禁后入库 $saved 条；其余解析数据仅驻内存用完即焚。")
                        }
                    }.onFailure { appendShadow("视频时间轴解析失败：${it.message ?: it.javaClass.simpleName}") }
                }
                return true
            }
            t.startsWith("视频时间点") || t.startsWith("视频查") -> {
                val latest = com.shadow.allthings.vision.VideoTimelineAnalyzer.latest
                if (latest == null) {
                    appendShadow("还没有解析过视频。先发送：解析视频时间轴 <路径或 content URI>"); return true
                }
                if (t.startsWith("视频时间点")) {
                    val raw = t.removePrefix("视频时间点").trim()
                    val ms = parseVideoTimestamp(raw)
                    appendShadow(if (ms == null) "格式：视频时间点 00:45 或 45000（毫秒）"
                    else "🎯 ${com.shadow.allthings.vision.VideoTimelineEngine.queryAt(latest, ms)}")
                } else {
                    val kw = t.removePrefix("视频查").trim()
                    val hits = com.shadow.allthings.vision.VideoTimelineEngine.search(latest, kw)
                    appendShadow(if (hits.isEmpty()) "视频时间轴里没搜到「$kw」"
                    else "🔎 命中 ${hits.size} 段：\n" + hits.joinToString("\n") { it.summary() })
                }
                return true
            }
            t == "界面记忆状态" -> {
                val st = if (appRuntime.ready) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.uiMemory?.stats() }.getOrNull()
                } else null
                appendShadow(if (st == null) "界面结构记忆未装配。" else
                    "🧭 界面结构记忆：沉淀 ${st.entries} 个界面，命中 ${st.hits} 次，最近定位 ${"%.4f".format(st.lastLocateMs)}ms。")
                return true
            }
            t == "环境状态" -> {
                if (!com.shadow.allthings.core.CapabilityGuard.isOn("env_omni")) {
                    appendShadow("全维环境感知能力卡已关闭。"); return true
                }
                appendShadow(
                    "👃 环境：${com.shadow.allthings.sensing.EnvOmniHub.lastAssessment.label()} " +
                        "${com.shadow.allthings.sensing.EnvOmniHub.lastAssessment.alert}\n" +
                        "🧠 血液：${com.shadow.allthings.sensing.EnvOmniHub.currentBloodPolicy(getApplication()).note}\n" +
                        "🪽 无人机/机器人：发送「无人机心跳 <host> [port]」下发 MAVLink 心跳"
                )
                return true
            }
            t.startsWith("无人机心跳") -> {
                if (!com.shadow.allthings.core.CapabilityGuard.isOn("env_omni")) {
                    appendShadow("全维环境感知能力卡已关闭。"); return true
                }
                val parts = t.removePrefix("无人机心跳").trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                val host = parts.getOrNull(0).orEmpty()
                if (host.isBlank()) { appendShadow("格式：无人机心跳 <host> [port=14550]"); return true }
                val port = parts.getOrNull(1)?.toIntOrNull() ?: 14550
                viewModelScope.launch {
                    val (ok, msg) = withContext(Dispatchers.IO) {
                        com.shadow.allthings.sensing.EnvOmniHub.sendMavlinkHeartbeat(host, port)
                    }
                    appendShadow((if (ok) "🛰 " else "❌ ") + msg)
                }
                return true
            }
            t.contains("全面解剖体检") || t.contains("全维度解剖体检") || t.contains("全功能体检") ||
                t == "解剖体检" || t == "开始全面体检" -> {
                appendShadow(
                    "🩺 已启动全维度解剖体检：九大系统 + ${com.shadow.allthings.core.CapabilityRegistry.all.size} 张能力卡 + " +
                        "24 门学科实验室 + ${com.shadow.allthings.automation.ToolRegistry.tools.size} 项工具 + 沙箱 + 职业卡 + " +
                        "1.22GB 知识库 + Gemma 4 E2B 多模态大脑 + 三级记忆 + 五大页面，逐项真实探针跑一遍，请稍候…"
                )
                runFullAnatomyCheck()
                return true
            }
            t == "全学科实验室" || t == "学科实验室" || t == "全学科总引擎" || t == "全学科总览" -> {
                val overview = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    com.shadow.allthings.lab.UniversalDisciplineEngine.overviewText()
                }.getOrElse { "全学科资产加载失败：${it.message}" }
                appendShadow("🧪 $overview\n\n发送“查一下：<你的学科问题>”或直接提问，即可调用 CAS/QuickJS/Python 与职业卡联动；旧 24 门引擎继续兼容原有计算题。")
                return true
            }
            t == "自动网补报告" -> {
                val reports = com.shadow.allthings.core.OmniNetAutoSync.reports(5)
                appendShadow(
                    if (reports.isEmpty()) "还没有自动网补进化记录；遇到新术语/新岗位/新技能时会自动触发，也可在武器库「联网补给新技能」。"
                    else "🧬 OmniNetAutoSync 最近记录：\n" + reports.reversed().joinToString("\n") { r ->
                        val d = r.details.joinToString("；").take(100)
                        "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(r.at))} $d"
                    }
                )
                return true
            }
        }
        return false
    }

    private fun parseVideoTimestamp(raw: String): Long? {
        val s = raw.trim()
        if (s.contains(':')) {
            val parts = s.split(':')
            val m = parts.getOrNull(0)?.toLongOrNull() ?: return null
            val sec = parts.getOrNull(1)?.toLongOrNull() ?: return null
            return (m * 60 + sec) * 1000L
        }
        return s.toLongOrNull()
    }

    // ---------- BLE / USB / MQTT 直连指令 ----------

    /**
     * 真设备的三种物理链路。每条指令都先检查「桥是否就绪 / 权限是否给了 / 设备是否接上」，
     * 缺什么就说什么，绝不返回"已发送"这种没发出去的假成功。
     */
    private fun handleLinkCommand(t: String): Boolean {
        val ble = appRuntime.ble
        val usb = appRuntime.usb
        val mqtt = appRuntime.mqtt
        when {
            t.startsWith("蓝牙扫描") || t.startsWith("BLE扫描") || t.startsWith("BLE 扫描") -> {
                if (ble == null) { appendShadow("蓝牙桥没装配起来（启动阶段失败），重启应用再试。"); return true }
                if (!ble.hasPermission()) {
                    requestBlePermission?.invoke()
                    appendShadow("需要蓝牙权限：请在系统弹窗里允许「附近的设备」，然后再发一次「蓝牙扫描」。")
                    return true
                }
                viewModelScope.launch {
                    busyLabel = "BLE 扫描中…"
                    val list = withContext(Dispatchers.IO) { ble.scan() }
                    busyLabel = null
                    if (list.isEmpty()) {
                        appendShadow("没扫到 BLE 设备：确认蓝牙已开、目标设备在广播、权限已给（部分机型还要求系统定位开关打开）。")
                    } else {
                        appendShadow(
                            "📡 BLE 扫到 ${list.size} 台：\n" + list.take(15).joinToString("\n") { d ->
                                "· ${d.name}  ${d.address}  RSSI ${d.rssi}${if (d.connectable) "" else "（不可连）"}"
                            } + "\n连接：蓝牙连接 <MAC>"
                        )
                    }
                }
                return true
            }
            t.startsWith("蓝牙连接") -> {
                val address = t.removePrefix("蓝牙连接").trim()
                if (ble == null) { appendShadow("蓝牙桥没装配起来。"); return true }
                if (!address.matches(Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}"))) {
                    appendShadow("格式：蓝牙连接 AA:BB:CC:DD:EE:FF（先「蓝牙扫描」拿地址）")
                    return true
                }
                viewModelScope.launch {
                    busyLabel = "BLE 连接中…"
                    val msg = withContext(Dispatchers.IO) { ble.connect(address) }
                    busyLabel = null
                    appendShadow("🔗 $msg")
                }
                return true
            }
            t.startsWith("蓝牙读") -> {
                val parts = t.removePrefix("蓝牙读").trim().split('|').map { it.trim() }
                if (ble == null) { appendShadow("蓝牙桥没装配起来。"); return true }
                if (parts.size < 2) { appendShadow("格式：蓝牙读 2a37|2a38（服务 UUID|特征 UUID，可写 4 位短码）"); return true }
                viewModelScope.launch {
                    val msg = withContext(Dispatchers.IO) { ble.read(parts[0], parts[1]) }
                    appendShadow("📖 $msg")
                }
                return true
            }
            t.startsWith("蓝牙写") -> {
                val rest = t.removePrefix("蓝牙写").trim()
                val parts = rest.split('|').map { it.trim() }
                if (ble == null) { appendShadow("蓝牙桥没装配起来。"); return true }
                if (parts.size < 3) { appendShadow("格式：蓝牙写 2a37|2a38|要写入的文字"); return true }
                val payload = rest.split('|', limit = 3).getOrElse(2) { "" }
                viewModelScope.launch {
                    val msg = withContext(Dispatchers.IO) { ble.write(parts[0], parts[1], payload) }
                    appendShadow("📝 $msg")
                }
                return true
            }
            t == "蓝牙断开" || t == "BLE 断开" -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { ble?.disconnect() }
                appendShadow("蓝牙已断开。")
                return true
            }
            t == "USB 设备" || t == "USB设备" || t == "USB 列表" -> {
                if (usb == null) { appendShadow("USB 桥没装配起来。"); return true }
                val list = usb.list()
                appendShadow(
                    if (list.isEmpty()) "没有检测到 USB OTG 设备：确认用 OTG 转接头接上、设备供电正常、手机支持 USB Host。"
                    else "🔌 USB 设备 ${list.size} 台：\n" + list.joinToString("\n") { d ->
                        "· id=${d.id} ${d.name}  VID=${"%04X".format(d.vendorId)} PID=${"%04X".format(d.productId)} " +
                            "接口 ${d.interfaces} ${if (d.granted) "已授权" else "未授权"}"
                    } + "\n授权：USB 授权 <id>；接入：USB 接入 <id>"
                )
                return true
            }
            t.startsWith("USB 授权") || t.startsWith("USB授权") -> {
                if (usb == null) { appendShadow("USB 桥没装配起来。"); return true }
                val id = t.replace("USB 授权", "").replace("USB授权", "").trim().toIntOrNull()
                if (id == null) { appendShadow("格式：USB 授权 <id>，id 从「USB 设备」里看"); return true }
                appendShadow("🔐 ${usb.requestPermission(id)}")
                return true
            }
            t.startsWith("USB 接入") || t.startsWith("USB接入") -> {
                if (usb == null) { appendShadow("USB 桥没装配起来。"); return true }
                val id = t.replace("USB 接入", "").replace("USB接入", "").trim().toIntOrNull()
                if (id == null) { appendShadow("格式：USB 接入 <id>"); return true }
                viewModelScope.launch {
                    busyLabel = "USB 接入中…"
                    val msg = withContext(Dispatchers.IO) { usb.open(id) }
                    busyLabel = null
                    appendShadow("🔌 $msg")
                }
                return true
            }
            t.startsWith("USB 发送") || t.startsWith("USB发送") -> {
                if (usb == null) { appendShadow("USB 桥没装配起来。"); return true }
                val payload = t.replace("USB 发送", "").replace("USB发送", "").trim()
                if (payload.isEmpty()) { appendShadow("格式：USB 发送 要发送的内容"); return true }
                viewModelScope.launch {
                    val msg = withContext(Dispatchers.IO) { usb.write(payload) }
                    appendShadow("📤 $msg")
                }
                return true
            }
            t == "USB 读" || t == "USB读" -> {
                if (usb == null) { appendShadow("USB 桥没装配起来。"); return true }
                viewModelScope.launch {
                    val msg = withContext(Dispatchers.IO) { usb.read() }
                    appendShadow("📥 $msg")
                }
                return true
            }
            t == "USB 状态" -> {
                appendShadow(usb?.status() ?: "USB 桥没装配起来。")
                return true
            }
            t.startsWith("MQTT 连接") || t.startsWith("MQTT连接") -> {
                if (mqtt == null) { appendShadow("MQTT 桥没装配起来。"); return true }
                val rest = t.replace("MQTT 连接", "").replace("MQTT连接", "").trim()
                if (rest.isEmpty()) {
                    appendShadow("格式：MQTT 连接 tcp://broker:1883|用户名|密码（后两项可省）")
                    return true
                }
                val parts = rest.split('|').map { it.trim() }
                viewModelScope.launch {
                    busyLabel = "连接 MQTT…"
                    val msg = withContext(Dispatchers.IO) {
                        mqtt.connect(parts[0], parts.getOrElse(1) { "" }, parts.getOrElse(2) { "" })
                    }
                    busyLabel = null
                    appendShadow("📡 $msg")
                }
                return true
            }
            t.startsWith("MQTT 订阅") || t.startsWith("MQTT订阅") -> {
                if (mqtt == null) { appendShadow("MQTT 桥没装配起来。"); return true }
                val topic = t.replace("MQTT 订阅", "").replace("MQTT订阅", "").trim()
                if (topic.isEmpty()) { appendShadow("格式：MQTT 订阅 主题，例如 蓝牙/温湿度"); return true }
                appendShadow(mqtt.subscribe(topic))
                return true
            }
            t.startsWith("MQTT 发布") || t.startsWith("MQTT发布") -> {
                if (mqtt == null) { appendShadow("MQTT 桥没装配起来。"); return true }
                val rest = t.replace("MQTT 发布", "").replace("MQTT发布", "").trim()
                val topic = rest.substringBefore('|').trim()
                val payload = rest.substringAfter('|', "").trim()
                if (topic.isEmpty() || payload.isEmpty()) {
                    appendShadow("格式：MQTT 发布 主题|内容")
                    return true
                }
                appendShadow(mqtt.publish(topic, payload))
                return true
            }
            t == "MQTT 消息" || t == "MQTT消息" -> {
                if (mqtt == null) { appendShadow("MQTT 桥没装配起来。"); return true }
                val list = mqtt.messages()
                appendShadow(if (list.isEmpty()) mqtt.state() else "📨 最近消息：\n" + list.joinToString("\n"))
                return true
            }
            t == "MQTT 断开" || t == "MQTT断开" -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { mqtt?.disconnect() }
                appendShadow("MQTT 已断开。")
                return true
            }
            t.startsWith("解析链接") -> {
                val grab = appRuntime.grab
                if (grab == null) { appendShadow("抓取器没装配起来。"); return true }
                val url = t.removePrefix("解析链接").trim()
                if (url.isBlank()) { appendShadow("格式：解析链接 https://…"); return true }
                viewModelScope.launch {
                    busyLabel = "解析链接…"
                    val msg = withContext(Dispatchers.IO) { grab.probe(url) }
                    busyLabel = null
                    appendShadow(msg)
                }
                return true
            }
            t.startsWith("下载并合并") -> {
                val grab = appRuntime.grab
                if (grab == null) { appendShadow("抓取器没装配起来。"); return true }
                val url = t.removePrefix("下载并合并").trim()
                if (url.isBlank()) { appendShadow("格式：下载并合并 https://…"); return true }
                viewModelScope.launch {
                    busyLabel = "分轨下载 + 无损封装…"
                    val r = withContext(Dispatchers.IO) { grab.grabAndMux(url) }
                    busyLabel = null
                    appendShadow(if (r.ok) "🎞 ${r.detail}" else "❌ ${r.detail}")
                }
                return true
            }
            t.startsWith("下载 ") -> {
                val grab = appRuntime.grab
                if (grab == null) { appendShadow("抓取器没装配起来。"); return true }
                val url = t.removePrefix("下载").trim()
                if (url.isBlank()) { appendShadow("格式：下载 https://…"); return true }
                viewModelScope.launch {
                    busyLabel = "下载中…"
                    val r = withContext(Dispatchers.IO) { grab.grab(url) }
                    busyLabel = null
                    appendShadow(if (r.ok) "📥 下载完成：\n${r.detail}" else "❌ ${r.detail}")
                }
                return true
            }
            t == "A2A 开" || t == "A2A开" -> {
                val server = appRuntime.a2a
                if (server == null) { appendShadow("A2A 没装配起来。"); return true }
                appendShadow("🤝 ${server.start()}")
                return true
            }
            t == "A2A 关" || t == "A2A关" -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.a2a?.stop() }
                appendShadow("A2A 已关闭。")
                return true
            }
            t == "A2A 状态" || t == "A2A状态" -> {
                val server = appRuntime.a2a
                appendShadow(
                    when {
                        server == null -> "A2A 没装配起来。"
                        server.running -> "🤝 A2A 运行中：http://127.0.0.1:${server.port}/.well-known/agent.json"
                        else -> "A2A 未开启。说「A2A 开」启动（只监听 127.0.0.1，不暴露到局域网）。"
                    }
                )
                return true
            }
            t == "虚拟屏 开" || t == "虚拟屏开" -> {
                appendShadow("🖥 " + com.shadow.allthings.vision.ScreenCast.start())
                return true
            }
            t == "虚拟屏 关" || t == "虚拟屏关" -> {
                com.shadow.allthings.vision.ScreenCast.stop()
                appendShadow("虚拟屏直播已停止。")
                return true
            }
            t == "虚拟屏地址" || t == "虚拟屏" -> {
                appendShadow(
                    "🖥 虚拟屏：${com.shadow.allthings.vision.ScreenCast.address()}\n" +
                        "只镜像画面（MJPEG 5fps），不能反向注入触控；要操作请用无障碍工具箱。"
                )
                return true
            }
            t == "JS 引擎" || t == "JS引擎" -> {
                viewModelScope.launch {
                    busyLabel = "JS 引擎自检…"
                    val report = withContext(Dispatchers.Default) {
                        val quick = com.shadow.allthings.script.QuickJsBridge
                        val bench = "var s=0;for(var i=0;i<200000;i++){s+=i;}" +
                            "setTimeout(function(){console.log('timer-ok');},0);" +
                            "console.log('sum='+s);"
                        val quickOut = quick.run(bench, 3000)
                        val rhinoOut = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                            com.shadow.allthings.script.JsRuntime.run(bench, 5000)
                        }.getOrNull()
                        buildString {
                            append("⚙️ JS 引擎\n")
                            append("· QuickJS：${quick.version()}（${if (quick.available) "已装载" else "未装载"}）\n")
                            if (quickOut.available) {
                                append("  200k 循环 → ${if (quickOut.ok) "✅" else "❌"} ${quickOut.elapsedMs}ms ")
                                append(quickOut.output.trim().ifBlank { quickOut.error.trim() }.take(80))
                                append("\n")
                            }
                            if (rhinoOut != null) {
                                append("· Rhino：${if (rhinoOut.ok) "✅" else "❌"} ${rhinoOut.elapsedMs}ms ")
                                append(rhinoOut.output.trim().ifBlank { rhinoOut.error.trim() }.take(80))
                                append("\n")
                            }
                            append("沙箱策略：JS 优先 QuickJS，原生库异常时回退 Rhino。")
                        }
                    }
                    busyLabel = null
                    appendShadow(report)
                }
                return true
            }
            t == "七大知识库扩容" -> {
                viewModelScope.launch {
                    busyLabel = "七大知识库扩容…"
                    val added = withContext(Dispatchers.IO) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                            com.shadow.allthings.data.KnowledgeExpander.expand(appRuntime.db, appRuntime.knowledge)
                        }.getOrDefault(-1)
                    }
                    busyLabel = null
                    appendShadow(
                        when {
                            added < 0 -> "扩容失败：数据库不可写"
                            added == 0 -> "已经扩过，不重复灌库。当前七大知识库共 ${appRuntime.knowledge.total()} 条。"
                            else -> "📚 七大知识库扩容完成：新增 $added 条，当前共 ${appRuntime.knowledge.total()} 条。"
                        }
                    )
                }
                return true
            }
        }
        return false
    }

    private fun exportKnowledgeImage(passphrase: String) {
        val skills = appRuntime.memory.skills().take(200)
        val knowledge = com.shadow.allthings.data.KnowledgeLibrary.entries
            .flatMap { lib -> appRuntime.knowledge.list(lib).take(30) }
        val plain = com.shadow.allthings.migrate.KnowledgeImage.build(skills, knowledge)
        val sealed = com.shadow.allthings.migrate.KnowledgeImage.seal(plain, passphrase)
        val dir = java.io.File(appRuntime.appContext.filesDir, "exports").apply { mkdirs() }
        val file = java.io.File(dir, "shadow-${System.currentTimeMillis()}.shadowimg")
        file.writeBytes(sealed)
        appendShadow(
            "📦 知识镜像已生成：${skills.size} 张技能 + ${knowledge.size} 条知识 · ${sealed.size / 1024}KB\n" +
                "路径：${file.absolutePath}\n摘要校验 + AES-GCM 加密，换机用同一口令可解。"
        )
    }

    private var lastImageImportAt = 0L

    private fun importKnowledgeImage(path: String, passphrase: String) {
        // P2-20：限流（2 秒内只允许一次）+ 全部落 Dispatchers.IO，主线程绝不参与解密与建卡
        val now = System.currentTimeMillis()
        if (now - lastImageImportAt < 2_000L) {
            appendShadow("⏳ 镜像导入过于频繁，请 2 秒后重试。")
            return
        }
        lastImageImportAt = now
        viewModelScope.launch(Dispatchers.IO) {
            val file = java.io.File(path)
            if (!file.isFile) {
                withContext(Dispatchers.Main) { appendShadow("❌ 找不到文件：$path") }
                return@launch
            }
            val payload = com.shadow.allthings.migrate.KnowledgeImage.open(file.readBytes(), passphrase)
            if (payload == null) {
                withContext(Dispatchers.Main) {
                    appendShadow("❌ 镜像打不开：口令不对，或文件被改过（摘要校验未通过）。")
                }
                return@launch
            }
            var ok = 0
            // open() 已对每条技能做 SkillScanner 扫描（BLOCK 丢弃）、对每条知识做脱敏 + 权威白名单
            payload.skills.forEach { card ->
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    appRuntime.memory.saveSkill(
                        card.name, card.goal, card.keywords, card.steps,
                        card.successCount, card.failCount, card.avgMs
                    )
                }.onSuccess { ok++ }
            }
            withContext(Dispatchers.Main) {
                refreshArsenal()
                appendShadow(
                    "✅ 镜像已挂载：导入 $ok/${payload.skills.size} 张技能卡 · " +
                        "附带 ${payload.knowledge.size} 条知识（只读，未写入七大知识库）"
                )
            }
        }
    }

    // ---------- 演示造卡（ShowUI 意图蒸馏） ----------
    var recordingDemo by mutableStateOf(false)
        private set
    var recordedSteps by mutableIntStateOf(0)
        private set

    override fun startDemoRecord() {
        if (!appRuntime.ready) return
        com.shadow.allthings.automation.SkillRecorder.start()
        universalA11y.startMacro()
        recordingDemo = true
        recordedSteps = 0
        appendShadow("🔴 演示造卡已开始：切到目标 App 正常操作一遍，回来点「结束造卡」。")
        viewModelScope.launch {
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
            universalA11y.macroRecorder.cancel()
            appendShadow("❌ 没录到有效点击：本应用的点击、无文字无描述的节点都会被剔除。")
            return
        }
        universalA11y.macroRecorder.cancel()
        val stamp = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
            .format(java.util.Date())
        val name = "演示技能 $stamp"
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            appRuntime.memory.saveSkill(
                name,
                "复现演示操作（${draft.packageName}）",
                draft.anchors.take(6),
                com.shadow.allthings.automation.ActionCodec.encode(draft.steps),
                0, 0, 0
            )
        }.onFailure {
            appendShadow("❌ 保存技能卡失败：${it.message}")
            return
        }
        refreshArsenal()
        val synthesized = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            persistDemoAndSynthesize(draft)
        }.getOrNull()
        appendShadow(
            "✅ 造卡完成：$name\n目标 ${draft.packageName} · ${draft.steps.size} 个动作 · " +
                "剔除 ${draft.dropped}/${draft.rawEvents} 次噪声\n锚点：${draft.anchors.take(8).joinToString("、")}" +
                if (synthesized != null) "\n🧬 PBD 多演示合成：已生成/更新技能卡「$synthesized」" else ""
        )
    }

    // ---------- v2.3.5 全双工对话 / 通话代聊 / 高速视觉 / 多指手势 / 手势示教 / 文档直读 ----------
    var visualTeachingOn by mutableStateOf(false)
        private set
    var visualTeachingSteps by mutableIntStateOf(0)
        private set
    private var visualRecorder: com.shadow.allthings.automation.VisualDemonstrationLearner.Recorder? = null
    private var visualOverlay: com.shadow.allthings.automation.VisualDemonstrationOverlay? = null

    var documentNote by mutableStateOf("")
        private set
    private var lastDocument: com.shadow.allthings.documents.NativeDocumentReader.DocumentResult? = null

    var callUiTick by mutableIntStateOf(0)
        private set
    var callSafetyMute by mutableStateOf<String?>(null)
        private set
    var livingSummary by mutableStateOf("")
        private set
    var livingNodes by mutableStateOf("")
        private set
    var livingTimeline by mutableStateOf("")
        private set
    var soulSyncStatus by mutableStateOf("未开启")
        private set
    var soulPersistNote by mutableStateOf("")
        private set
    private var soulLanSync: com.shadow.allthings.living.SoulLanSync? = null

    private val fallbackTacticalBrain = com.shadow.allthings.voice.AgileTacticalBrain()
    val tacticalBrain: com.shadow.allthings.voice.AgileTacticalBrain
        get() = if (appRuntime.ready) appRuntime.living.brain else fallbackTacticalBrain

    // v5.0.0 P0/P1：统一话语引擎与统一生命内核（就绪后走 ShadowRuntime 注入容器，预热期走本地兜底）
    private val fallbackDeepDiscourse = com.shadow.allthings.voice.DeepDiscourseEngine(fallbackTacticalBrain)
    val deepDiscourse: com.shadow.allthings.voice.DeepDiscourseEngine
        get() = if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
            .runCatching("ShadowViewModel") { appRuntime.lifeKernel.discourse }.getOrNull() ?: fallbackDeepDiscourse
        else fallbackDeepDiscourse

    @Volatile
    private var activeKernelTurn: com.shadow.allthings.living.KernelTurn? = null

    private fun finishActiveKernel(reply: String, ok: Boolean = true) {
        val turn = activeKernelTurn ?: return
        activeKernelTurn = null
        if (appRuntime.ready) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                appRuntime.lifeKernel.finish(turn, reply, ok)
            }
        }
    }

    /**
     * v5.0.0 统一生命内核显式指令：
     * 生命内核自检 / 因果图谱 / 自造自动化(LocalCodeSmith) / 多源对比研究 / 无权重训练闭环。
     */
    // ---------- v5.1 四同步铁律：数字人 / 拟人语音 / 十万金标真实页面状态 ----------
    var digitalHumanSummary by mutableStateOf("")
        private set
    var digitalOrganDiagnosisText by mutableStateOf("")
        private set
    var naturalVoiceSelfCheckText by mutableStateOf("")
        private set
    var goldSelfTestRunning by mutableStateOf(false)
        private set
    var goldSelfTestReport by mutableStateOf("")
        private set
    var goldDrawRunning by mutableStateOf(false)
        private set
    var goldDrawResultText by mutableStateOf("")
        private set
    private var goldUiStateLoaded = false

    private fun loadGoldUiStateIfNeeded() {
        if (goldUiStateLoaded) return
        goldUiStateLoaded = true
        runCatching {
            val prefs = getApplication<Application>().getSharedPreferences("omni_gold_ui", android.content.Context.MODE_PRIVATE)
            if (goldSelfTestReport.isBlank()) goldSelfTestReport = prefs.getString("gold_report", "") ?: ""
            if (goldDrawResultText.isBlank()) goldDrawResultText = prefs.getString("gold_draw", "") ?: ""
            if (digitalOrganDiagnosisText.isBlank()) digitalOrganDiagnosisText = prefs.getString("organ_diag", "") ?: ""
            if (naturalVoiceSelfCheckText.isBlank()) naturalVoiceSelfCheckText = prefs.getString("voice_check", "") ?: ""
        }
    }

    private fun saveGoldUiState() {
        runCatching {
            getApplication<Application>().getSharedPreferences("omni_gold_ui", android.content.Context.MODE_PRIVATE)
                .edit()
                .putString("gold_report", goldSelfTestReport)
                .putString("gold_draw", goldDrawResultText)
                .putString("organ_diag", digitalOrganDiagnosisText)
                .putString("voice_check", naturalVoiceSelfCheckText)
                .apply()
        }
    }

    /** 页面「数字人·语音·金标」真实状态刷新：读取实际门面、六器官与语音模块，不编造数字。 */
    fun refreshDigitalHumanUi() {
        loadGoldUiStateIfNeeded()
        val fabric = runCatching { com.shadow.allthings.omni.OmniCapabilityFabric.status() }.getOrNull()
        val assembler = runCatching { com.shadow.allthings.omni.OmniCapabilityFabric.assembler() }.getOrNull()
            ?: if (appRuntime.ready) runCatching { appRuntime.digitalHuman }.getOrNull() else null
        val voice = runCatching { com.shadow.allthings.omni.OmniCapabilityFabric.voice() }.getOrNull()
            ?: if (appRuntime.ready) runCatching { appRuntime.naturalVoice }.getOrNull() else null
        digitalHumanSummary = buildString {
            append(fabric?.summary() ?: "状态读取失败：核心尚未就绪")
            append("\n当前生命相位：").append(digitalPhase.label)
            append("\n六器官接口：SensoryOrgan / ReflexSpine / CortexBrain / BiologicalHeart / HippocampusMemory / EffectorLimbs")
            if (assembler == null || voice == null) {
                append("\n提示：核心正在预热，稍后点「刷新」即可看到真实器官与语音状态。")
            }
            if (assembler != null) append("\n").append(assembler.summary())
            if (voice != null) append("\n").append(voice.summary())
        }
    }

    /** 真实执行六器官健康诊断并显示每个器官详情。 */
    fun runDigitalOrganDiagnosis() {
        loadGoldUiStateIfNeeded()
        val assembler = runCatching { com.shadow.allthings.omni.OmniCapabilityFabric.assembler() }.getOrNull()
            ?: if (appRuntime.ready) runCatching { appRuntime.digitalHuman }.getOrNull() else null
        if (assembler == null) {
            digitalOrganDiagnosisText = "数字人六器官总装预热中，请稍候再试（未伪造诊断结果）。"
            return
        }
        val now = System.currentTimeMillis()
        val reports = assembler.diagnoseAll(now)
        digitalOrganDiagnosisText = buildString {
            append(assembler.telemetry().line()).append("\n")
            reports.forEach { append("• ").append(it.line()).append("\n") }
            append("诊断时间：").append(now)
        }.trim()
        saveGoldUiState()
    }

    // ---------- v5.2.1 全维度解剖体检（第 3 页【连接】置顶 · 语音可说「开始全面解剖体检」） ----------
    var anatomyRunning by mutableStateOf(false)
        private set
    var anatomyReport by mutableStateOf<com.shadow.allthings.core.AnatomyReport?>(null)
        private set
    var anatomyNote by mutableStateOf("")

    /** 只读恢复上次落盘结果（明确标注体检时间，不冒充本次实时结果）。 */
    fun refreshAnatomyLast() {
        if (anatomyReport != null) return
        anatomyReport = com.shadow.allthings.core.FullAnatomyCheck.loadLast(getApplication())
            ?: return
        anatomyNote = "上次体检：" + anatomyReport!!.timeLabel() + " · 绿灯 " +
            "${anatomyReport!!.green}/${anatomyReport!!.total}"
    }

    /**
     * 一键全维度解剖体检：九大系统 + 全部能力卡真实探针 + 24 学科实算 + 89 工具连通性 +
     * 沙箱/技能库 + 职业卡 + 知识库检索 + 专属大脑 + 三级记忆 + 五大页面。
     * 全程真实调用，不伪造绿灯；结果落盘供下次打开直接回看。
     */
    fun runFullAnatomyCheck() {
        if (anatomyRunning) return
        anatomyRunning = true
        anatomyNote = "正在逐项真实探针：九大系统 → 能力卡 → 24 学科 → 89 工具 → 沙箱 → 职业卡 → 知识库 → 大脑 → 记忆 → 五页…"
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    com.shadow.allthings.core.FullAnatomyCheck.run(getApplication(), appRuntime)
                }.getOrNull()
            }
            if (report == null) {
                anatomyNote = "解剖体检异常：核心模块未就绪，请稍后重试（未伪造任何结果）"
            } else {
                anatomyReport = report
                com.shadow.allthings.core.FullAnatomyCheck.saveLast(getApplication(), report)
                anatomyNote = report.headLine()
                appendShadow("🩺 " + report.render().take(1800))
            }
            anatomyRunning = false
        }
    }

    /** 失败项一键跳系统授权页（复用权限一条龙的真实入口）。 */
    fun openAnatomyFix(stepId: String) {
        openPermissionStep(stepId)
    }

    /** 语音朗读体检报告（本地 TTS，失败如实提示）。 */
    fun speakAnatomyReport() {
        anatomyReport?.let { speakText(it.headLine() + "。" + (if (it.allGreen) "所有器官全绿。" else "共有 ${it.failed.size} 项待修复。")) }
            ?: showVoiceHint("还没有体检结果，先点「一键全维度解剖体检」")
    }

    /** 通用语音朗读：阅读器「语音听书」与体检播报共用。 */
    override fun speakText(text: String) {
        val body = text.trim()
        if (body.isBlank()) return
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            if (!appRuntime.ready) return@runCatching false
            appRuntime.voice.speak(body.take(1500), appRuntime.settings)
            true
        }.getOrDefault(false)
        if (!ok) showVoiceHint("语音模块未就绪，请稍后再试")
    }

    /** 系统语音合成设置（嘴巴不自带引擎时，引导用户装/选 TTS）。 */
    fun openTtsSettings() {
        openSystemPage(android.content.Intent("com.android.settings.TTS_SETTINGS"), "无法打开系统语音合成设置")
    }

    /** 网络不可用时的直达入口（Wi-Fi 设置）。 */
    fun openWifiSettings() {
        openSystemPage(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS), "无法打开 Wi-Fi 设置")
    }

    /** 真实运行拟人语音韵律/声学算法自检（ToBI 四级边界 + 口音纠错 + 生命相位声线）。 */
    fun runNaturalVoiceSelfCheck() {
        loadGoldUiStateIfNeeded()
        val voice = runCatching { com.shadow.allthings.omni.OmniCapabilityFabric.voice() }.getOrNull()
            ?: if (appRuntime.ready) runCatching { appRuntime.naturalVoice }.getOrNull() else null
            ?: runCatching { com.shadow.allthings.voice.NaturalVoiceModule() }.getOrNull()
        if (voice == null) {
            naturalVoiceSelfCheckText = "自然语音模块预热中，请稍候再试（未伪造声学结果）。"
            return
        }
        val now = System.currentTimeMillis()
        val plan = voice.planUtterance(
            text = "请立即确认：最终结论是 42 元？",
            nowMs = now,
            lifePhase = digitalPhase,
            thinking = digitalPhase == com.shadow.allthings.digital.LifePhase.THINKING
        )
        val stats = voice.stats()
        naturalVoiceSelfCheckText = buildString {
            append("模式：算法自检（ToBI 韵律 + 口音纠错 + 生命相位声线），非真机麦克风实测\n")
            append(plan.summary()).append("\n")
            append("原文：").append(plan.original).append("\n")
            append("处理结果：").append(plan.text).append("\n")
            if (plan.accentChanges.isNotEmpty()) append("口音纠错：").append(plan.accentChanges.joinToString("；")).append("\n")
            append("四级边界：").append(plan.boundaryCounts().entries.joinToString(" ") { "${it.key.label}×${it.value}" }).append("\n")
            plan.boundaries.take(12).forEach { b ->
                append("  [").append(b.charIndex).append("] ").append(b.boundary.label)
                    .append(" 停顿 ").append(b.pauseMs).append("ms｜").append(b.reason).append("\n")
            }
            plan.segments.take(4).forEach { s ->
                append("  段「").append(s.text.take(18)).append("」语速×").append("%.2f".format(s.rate))
                    .append(" 音高×").append("%.2f".format(s.pitch))
                    .append(" 音量×").append("%.2f".format(s.volume))
                    .append(if (s.emphasized) " [强调]" else "").append("\n")
            }
            append(stats.line())
        }.trim()
        saveGoldUiState()
    }

    /** 页面按钮 / 指令共用：GB/T 4754 97 大类 + ISIC Rev.4 88 division 行业覆盖自检（真实读资产 + 真检索 + 学科可执行校验）。 */
    override fun runIndustryCoverageAudit() {
        if (industryAuditRunning) return
        industryAuditRunning = true
        industryAuditResult = "行业大类覆盖自检运行中…（GB/T 4754 97 大类 + ISIC Rev.4 88 division）"
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.omni.IndustryCoverageAudit.run(appRuntime.appContext, appRuntime)
                }
                industryAuditResult = result.message
                appendShadow(result.message)
                auditAndRefresh("行业对标", "行业大类覆盖自检", result.message)
            } catch (e: Throwable) {
                industryAuditResult = "行业大类覆盖自检异常：${e.message ?: e.javaClass.simpleName}"
                appendShadow(industryAuditResult)
            } finally {
                industryAuditRunning = false
            }
        }
    }

    /** 行业卡页签：真实读取 97 张逐类手写行业卡（只读资产，不新增技能卡）。 */
    override fun loadIndustryCards() {
        if (industryCardsLoaded) return
        industryCardsLoaded = true
        viewModelScope.launch {
            industryCards = withContext(Dispatchers.IO) {
                com.shadow.allthings.data.IndustryCardRepository(appRuntime.appContext).all()
            }
        }
    }

    /** 行业卡「一键执行」：把该卡 Python 脚本交给真实 Chaquopy 沙箱执行并留痕。 */
    fun runIndustryCard(card: com.shadow.allthings.data.IndustryCardRepository.Card) {
        if (industryCardRunning) return
        industryCardRunning = true
        industryCardReceipt = "行业卡 ${card.code} ${card.name} 执行中…"
        viewModelScope.launch {
            try {
                val out = com.shadow.allthings.script.PythonRuntime.run(appRuntime.appContext, card.script, 6000)
                industryCardReceipt = if (out.ok) {
                    "行业卡执行回执 ${card.code} ${card.name}｜${card.title}\n" + out.output.trim().take(600)
                } else {
                    "行业卡执行失败 ${card.code} ${card.name}：${out.error.ifBlank { out.output }.take(300)}"
                }
                appendShadow(industryCardReceipt)
                auditAndRefresh("行业卡", "${card.code} ${card.name} 一键执行", industryCardReceipt.take(400))
            } catch (e: Throwable) {
                industryCardReceipt = "行业卡执行异常：${e.message ?: e.javaClass.simpleName}"
                appendShadow(industryCardReceipt)
            } finally {
                industryCardRunning = false
            }
        }
    }

    /** F4 强制门禁：97 张行业卡脚本在真实 Chaquopy 沙箱逐张实跑，结果写入审计。 */
    override fun runIndustryCardAudit() {
        if (industryCardAuditRunning) return
        industryCardAuditRunning = true
        industryCardAuditResult = "行业卡脚本全量实跑中…（97 张逐张进 Chaquopy 沙箱）"
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    com.shadow.allthings.omni.IndustryCardAudit.run(appRuntime.appContext)
                }
                industryCardAuditResult = result.message
                appendShadow(result.message)
                auditAndRefresh("行业卡", "97 张行业卡脚本全量实跑", result.message)
            } catch (e: Throwable) {
                industryCardAuditResult = "行业卡脚本全量实跑异常：${e.message ?: e.javaClass.simpleName}"
                appendShadow(industryCardAuditResult)
            } finally {
                industryCardAuditRunning = false
            }
        }
    }

    /** 页面按钮 / 指令共用：真实运行 100,000 题金标自测并同步结果到页面。 */
    fun runGoldSelfTestUi() {
        loadGoldUiStateIfNeeded()
        if (goldSelfTestRunning) return
        goldSelfTestRunning = true
        goldSelfTestReport = "十万金标自测运行中…（真实执行 10 组 × 10,000 题，确定性种子规则）"
        busyLabel = "十万金标自测运行中…"
        viewModelScope.launch {
            try {
                val report = withContext(Dispatchers.Default) {
                    com.shadow.allthings.omni.OmniGold100kEngine.runAll()
                }
                goldSelfTestReport = report.render()
                saveGoldUiState()
                appendShadow(report.render())
                finishActiveKernel("十万金标自测 ${report.passed}/${report.total}", report.failed == 0)
            } catch (e: Throwable) {
                val msg = "十万金标自测异常：${e.message ?: e.javaClass.simpleName}"
                goldSelfTestReport = msg
                saveGoldUiState()
                appendShadow(msg)
                finishActiveKernel("十万金标自测异常", false)
            } finally {
                goldSelfTestRunning = false
                busyLabel = null
                com.shadow.allthings.runtime.ConversationKernel.exit()
            }
        }
    }

    /** 页面按钮 / 指令共用：按数量真实抽考十万金标题库并同步结果显示。 */
    fun runGoldDrawUi(count: Int = 10) {
        loadGoldUiStateIfNeeded()
        if (goldDrawRunning) return
        val n = count.coerceIn(1, 500)
        goldDrawRunning = true
        goldDrawResultText = "抽考十万题运行中…（随机抽取 $n 题真实判定）"
        busyLabel = "十万金标抽考中…"
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    com.shadow.allthings.omni.OmniGold100kEngine.drawAndCheck(n)
                }
                goldDrawResultText = result.render()
                saveGoldUiState()
                appendShadow(result.render())
                finishActiveKernel("十万金标抽考 ${result.passed}/${result.items.size}", result.failed == 0)
            } catch (e: Throwable) {
                val msg = "十万金标抽考异常：${e.message ?: e.javaClass.simpleName}"
                goldDrawResultText = msg
                saveGoldUiState()
                appendShadow(msg)
                finishActiveKernel("十万金标抽考异常", false)
            } finally {
                goldDrawRunning = false
                busyLabel = null
                com.shadow.allthings.runtime.ConversationKernel.exit()
            }
        }
    }

    /** v5.1 阶段 7C：真机「金标自测 / 抽考十万题」指令，后台执行同一套确定性种子规则。 */
    private fun handleGoldExamIntent(text: String, draw: Boolean) {
        if (draw) {
            val count = Regex("\\d+").find(text)?.value?.toIntOrNull()
                ?: when {
                    text.contains("二十") -> 20
                    text.contains("五十") -> 50
                    else -> 10
                }
            runGoldDrawUi(count)
        } else {
            runGoldSelfTestUi()
        }
    }

    private fun handleOmniV5Intent(text: String): Boolean {
        val t = text.trim()
        val lower = t.lowercase()
        val isKernel = t == "生命内核" || t == "生命内核自检" || t.contains("全链路自检")
        val isCausal = t == "因果图谱" || t.startsWith("因果索引") || t.startsWith("因果图谱：")
        val isCode = t.startsWith("自造脚本") || t.startsWith("生成自动化") || t.startsWith("新自动化：")
        val isCompare = t == "多源对比研究" || t.startsWith("对比研究：") || t.startsWith("多源对比：")
        val isTrain = t == "训练状态" || t.startsWith("示范：") || t == "回滚训练" || t.startsWith("训练闭环")
        val isGoldSelf = t == "金标自测" || t == "十万金标自测" || t == "十万金标" || t.startsWith("金标自测")
        val isGoldDraw = t.startsWith("抽考十万题") || t.startsWith("抽考金标")
        if (!isKernel && !isCausal && !isCode && !isCompare && !isTrain && !isGoldSelf && !isGoldDraw) return false
        if (isGoldSelf || isGoldDraw) {
            handleGoldExamIntent(t, isGoldDraw)
            return true
        }
        if (isKernel) {
            val snap = if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
                .runCatching("ShadowViewModel") { appRuntime.lifeKernel.snapshot() }.getOrElse { it.message ?: "生命内核未就绪" }
            else "生命内核预热中"
            val causal = if (appRuntime.ready) com.shadow.allthings.diagnostics.ErrorCenter
                .runCatching("ShadowViewModel") { appRuntime.causalGraph.stats().render() }.getOrNull() else null
            appendShadow(snap + if (causal != null) "\n$causal" else "")
            finishActiveKernel(snap)
            return true
        }
        if (isCausal) {
            val q = t.substringAfter("：", t).substringAfter(":", t).replace("因果图谱", "").replace("因果索引", "").trim()
            if (!appRuntime.ready) { appendShadow("因果索引预热中，请稍候"); finishActiveKernel("预热中", false); return true }
            val stats = com.shadow.allthings.diagnostics.ErrorCenter
                .runCatching("ShadowViewModel") { appRuntime.causalGraph.stats().render() }.getOrElse { it.message ?: "因果索引未就绪" }
            val sub = if (q.isNotBlank()) appRuntime.causalSubgraphFor(q) else null
            appendShadow(stats + (sub?.let { "\n" + it.render() } ?: if (q.isNotBlank()) "\n未命中「$q」相关子图" else ""))
            finishActiveKernel(stats)
            return true
        }
        if (!appRuntime.ready) {
            appendShadow("核心预热中，请稍候再试。")
            finishActiveKernel("预热中", false)
            return true
        }
        if (isCode) {
            viewModelScope.launch {
                try {
                    busyLabel = "LocalCodeSmith 生成并沙箱校验中…"
                    val result = withContext(Dispatchers.IO) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                            appRuntime.codeSmith.smith(t)
                        }.getOrElse { e ->
                            com.shadow.allthings.codegen.SmithResult(
                                false, t, null, emptyList(),
                                com.shadow.allthings.codegen.LocalCodeSmith().buildDag(t), null, emptyList(), "",
                                0, false, message = "代码匠异常：${e.message}"
                            )
                        }
                    }
                    appendShadow(result.render())
                    finishActiveKernel(result.message, result.ok)
                } finally {
                    busyLabel = null
                    com.shadow.allthings.runtime.ConversationKernel.exit()
                }
            }
            return true
        }
        if (isCompare) {
            val q = t.substringAfter("：", t).substringAfter(":", t).replace("多源对比研究", "").replace("对比研究", "").replace("多源对比", "").trim()
                .ifBlank { t }
            viewModelScope.launch {
                try {
                    busyLabel = "多源对比研究中…"
                    val finding = withContext(Dispatchers.IO) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                            researchOrchestrator().researchWithPlan(q, confirmedPlan = true, limit = 5, pageFetchLimit = 2, learn = false)
                        }.getOrNull()
                    }
                    if (finding == null) {
                        appendShadow("对比研究未返回结果，未编造。")
                        finishActiveKernel("对比研究无结果", false)
                    } else {
                        appendShadow(finding.render())
                        finishActiveKernel(finding.summary, finding.hasEvidence)
                    }
                } finally {
                    busyLabel = null
                    com.shadow.allthings.runtime.ConversationKernel.exit()
                }
            }
            return true
        }
        // 无权重训练闭环
        val loop = com.shadow.allthings.diagnostics.ErrorCenter
            .runCatching("ShadowViewModel") { appRuntime.trainingLoop }.getOrNull()
        if (loop == null) {
            appendShadow("训练闭环未就绪。")
            finishActiveKernel("训练闭环未就绪", false)
            return true
        }
        val msg = when {
            t.startsWith("回滚训练") -> {
                val ok = loop.rollback()
                if (ok) "已回滚到 ${loop.policy().summary()}" else "没有可回滚的历史版本"
            }
            t.startsWith("示范：") -> {
                val body = t.removePrefix("示范：")
                val parts = body.split("=>", "→").map { it.trim() }
                if (parts.size >= 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    loop.addDemonstration(parts[0], parts[1], tags = listOf("chat"))
                    val r = loop.commit("来自对话示范")
                    r.summary
                } else {
                    "用法：示范：问题 => 期望回答"
                }
            }
            t.startsWith("训练闭环") -> {
                val body = t.removePrefix("训练闭环").trim('：', ':', ' ')
                if (body.contains("=>") || body.contains("→")) {
                    val parts = body.split("=>", "→").map { it.trim() }
                    if (parts.size >= 2) {
                        loop.addDemonstration(parts[0], parts[1])
                    }
                }
                val r = loop.commit("对话触发训练")
                r.summary
            }
            else -> loop.policy().summary() + "｜" + loop.lastGate().render()
        }
        appendShadow("🎓 $msg")
        finishActiveKernel(msg, true)
        return true
    }

    /** 所有功能路径统一写入同一灵魂与时间线；失败不影响主流程。 */
    private fun livingNote(
        organ: com.shadow.allthings.living.WorldOrgan,
        kind: String,
        summary: String,
        source: String = "ui",
        payload: Map<String, String> = emptyMap()
    ) {
        if (appRuntime.ready) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                appRuntime.living.soul.record(organ, kind, summary, source = source, payload = payload)
            }
        }
    }

    fun refreshLivingWorld() {
        if (!appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val os = appRuntime.living
            os.refreshWorld()
            os.body.update("phone", "battery", "$batteryPercent%")
            os.body.update("phone", "thermal", thermalStatus.toString())
            os.body.update("phone", "charging", charging.toString())
            os.body.update("phone", "accessibility", if (a11yReady) "ready" else "not-ready")
            os.body.update("phone", "network", network.label)
            livingSummary = os.worldSnapshot()
            livingNodes = os.world.nodeLine()
            livingTimeline = os.soul.timeline(8).joinToString("\n") { e ->
                val organ = e.organ?.label ?: "灵魂"
                "· $organ/${e.kind}：${e.summary.take(60)}"
            }.ifBlank { "· 暂无生命事件" }
            soulPersistNote = if (appRuntime.soulStore.lastSavedAt() > 0L) "已落盘 #${appRuntime.soulStore.lastSavedAt()}" else "等待首次落盘"
            soulSyncStatus = soulLanSync?.status() ?: "未开启"
        }
        refreshAutobiography()
    }

    // ---------- v4.0.0 博士议会 · 生命舱 · 圆桌回执 ----------
    var councilInput by mutableStateOf("")
    var councilRunning by mutableStateOf(false)
        private set
    var councilQuestion by mutableStateOf("")
        private set
    var councilSeatsLine by mutableStateOf("")
        private set
    var councilRoundText by mutableStateOf("")
        private set
    var councilConvergence by mutableStateOf("")
        private set
    var councilUnknowns by mutableStateOf("")
        private set
    var councilActionReview by mutableStateOf("")
        private set
    var councilConfidence by mutableStateOf(0)
        private set
    var councilRoundOpen by mutableStateOf(false)
        private set
    var actionReceiptLog by mutableStateOf<List<String>>(emptyList())
        private set
    var twinFocusNode by mutableStateOf("")
        private set
    var twinFocusParams by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var axSnapshotNote by mutableStateOf("")
        private set
    var a11ySelfRepairText by mutableStateOf("")
        private set

    // ---------- 4.3.0 全学科主科席位 · 论证图 · 设备验收 · 因果自传 ----------
    var councilNamedSeats by mutableStateOf<List<String>>(emptyList())
        private set
    var councilCategoryFilter by mutableStateOf("全部")
    var councilSeatSearch by mutableStateOf("")
    var councilArgumentText by mutableStateOf("")
        private set
    var councilArgumentAudit by mutableStateOf("")
        private set
    var councilSeatDetail by mutableStateOf<com.shadow.allthings.living.DisciplineSeatCard?>(null)
        private set
    var acceptanceRunning by mutableStateOf(false)
        private set
    var acceptanceReport by mutableStateOf<com.shadow.allthings.diagnostics.AcceptanceReport?>(null)
        private set
    var acceptanceReportText by mutableStateOf("")
        private set
    var acceptanceSummary by mutableStateOf("")
        private set
    var acceptanceExportPath by mutableStateOf("")
        private set
    var autobiographyQuery by mutableStateOf("为什么前天任务卡住")
    var autobiographyChapterText by mutableStateOf("")
        private set
    var autobiographyAnswerText by mutableStateOf("")
        private set
    var autobiographySummary by mutableStateOf("")
        private set
    var autobiographySelfModelText by mutableStateOf("")
        private set
    var autobiographyFeedback by mutableStateOf("")
    var autonomyLevel by mutableStateOf(com.shadow.allthings.autonomy.AutonomyStateHolder.level)
        private set
    var autonomyLongTerm by mutableStateOf(com.shadow.allthings.autonomy.AutonomyStateHolder.longTermEnabled)
        private set
    var autonomyPaused by mutableStateOf(com.shadow.allthings.autonomy.AutonomyStateHolder.killSwitch)
        private set
    var autonomyCircuitOpen by mutableStateOf(com.shadow.allthings.autonomy.AutonomyStateHolder.circuitOpen)
        private set
    var autonomyStatusLine by mutableStateOf("")
        private set
    var homeStageMode by mutableStateOf("chat")
        private set
    var councilCatalogAutoOpen by mutableStateOf(false)
        private set

    override fun openCouncilCatalog() {
        councilCatalogAutoOpen = true
        homeStageMode = "chat"
        openCouncilRoundtable()
    }

    override fun openAutobiographyStage() {
        councilRoundOpen = false
        homeStageMode = "autobiography"
        refreshAutobiography()
    }

    fun openAcceptanceStage() {
        councilRoundOpen = false
        homeStageMode = "acceptance"
        if (acceptanceReport == null && !acceptanceRunning) runDeviceAcceptance()
    }

    fun openA11yStage() {
        councilRoundOpen = false
        homeStageMode = "a11y"
        runA11ySelfRepair()
    }

    fun closeHomeStage() {
        homeStageMode = "chat"
    }

    override fun toggleCouncilRoundtable() {
        if (councilRoundOpen) closeCouncilRoundtable() else openCouncilRoundtable()
    }

    private fun syncAutonomyState(note: String = "") {
        autonomyLevel = com.shadow.allthings.autonomy.AutonomyStateHolder.level
        autonomyLongTerm = com.shadow.allthings.autonomy.AutonomyStateHolder.longTermEnabled
        autonomyPaused = com.shadow.allthings.autonomy.AutonomyStateHolder.killSwitch
        autonomyCircuitOpen = com.shadow.allthings.autonomy.AutonomyStateHolder.circuitOpen
        autonomyStatusLine = note.ifBlank {
            "自主 ${autonomyLevel.code}（${autonomyLevel.label}）· 长期循环${if (autonomyLongTerm) "已开启" else "未开启"}${if (autonomyPaused) " · 已急停" else ""}${if (autonomyCircuitOpen) " · 已熔断" else ""}"
        }
    }

    fun cycleAutonomyLevel() {
        val all = com.shadow.allthings.digital.AutonomyLevel.values()
        val next = all[(autonomyLevel.ordinal + 1) % all.size]
        com.shadow.allthings.autonomy.AutonomyStateHolder.setLevel(next)
        if (next != com.shadow.allthings.digital.AutonomyLevel.L3 &&
            next != com.shadow.allthings.digital.AutonomyLevel.L4
        ) {
            com.shadow.allthings.autonomy.AutonomyStateHolder.setLongTermEnabled(false)
        }
        runCatching {
            com.shadow.allthings.autonomy.AutonomousLoopScheduler.sync(getApplication<Application>())
        }
        syncAutonomyState("自主等级切换为 ${next.code}（${next.label}）：${next.description}")
        appendShadow("🧭 ${autonomyStatusLine}")
    }

    fun toggleAutonomyLongTerm() {
        val target = !autonomyLongTerm
        val ok = com.shadow.allthings.autonomy.AutonomyStateHolder.setLongTermEnabled(target)
        if (!ok) {
            appendShadow("⚠️ 长期自主循环仅允许在 L3/L4 且未急停时开启；请先切换自主等级。")
            syncAutonomyState()
            return
        }
        runCatching {
            com.shadow.allthings.autonomy.AutonomousLoopScheduler.sync(getApplication<Application>())
        }
        syncAutonomyState("长期自主循环：${if (ok) "已开启（15 分钟低功耗心跳，可随时急停）" else "已关闭"}")
        appendShadow("🤖 ${autonomyStatusLine}")
    }

    fun toggleAutonomyKillSwitch() {
        val paused = com.shadow.allthings.autonomy.AutonomyStateHolder.toggleKillSwitch()
        runCatching {
            com.shadow.allthings.autonomy.AutonomousLoopScheduler.sync(getApplication<Application>())
        }
        syncAutonomyState(if (paused) "全局一键急停：已暂停全部长期自主执行" else "全局急停已解除：按当前等级恢复")
        appendShadow(if (paused) "🛑 ${autonomyStatusLine}" else "▶️ ${autonomyStatusLine}")
        recordActionReceipt("自主急停", if (paused) "🛑 已暂停长期自主循环" else "▶️ 已解除急停")
    }

    fun resetAutonomyCircuit() {
        com.shadow.allthings.autonomy.AutonomyStateHolder.resetCircuit()
        runCatching {
            com.shadow.allthings.autonomy.AutonomousLoopScheduler.sync(getApplication<Application>())
        }
        syncAutonomyState("熔断已复位，可按当前等级重新开启长期自主")
        appendShadow("♻️ ${autonomyStatusLine}")
    }

    fun toggleCouncilNamedSeat(name: String) {
        val n = name.trim().removeSuffix("博士")
        if (n.isBlank()) return
        councilNamedSeats = if (councilNamedSeats.contains(n)) councilNamedSeats - n else councilNamedSeats + n
    }

    fun clearCouncilNamedSeats() {
        councilNamedSeats = emptyList()
    }

    fun showCouncilSeatDetail(nameOrCode: String) {
        councilSeatDetail = com.shadow.allthings.living.DisciplineSeatCatalog.find(nameOrCode)
        if (councilSeatDetail == null) {
            appendShadow("⚠️ 未找到主科学科卡：$nameOrCode")
        }
    }

    fun closeCouncilSeatDetail() {
        councilSeatDetail = null
    }

    fun runDeviceAcceptance() {
        if (acceptanceRunning) return
        acceptanceRunning = true
        acceptanceExportPath = ""
        appendShadow("🧪 启动设备验收中心：正在运行 10 条全链路自检…")
        viewModelScope.launch {
            val center = com.shadow.allthings.diagnostics.DeviceAcceptanceCenter(appRuntime)
            val report = withContext(Dispatchers.IO) { runCatching { center.runAll() }.getOrNull() }
            acceptanceRunning = false
            if (report == null) {
                acceptanceSummary = "验收中心异常，未能生成报告"
                recordActionReceipt("设备验收", "❌ 验收中心异常")
                appendShadow("⚠️ 设备验收失败：验收中心异常。")
                return@launch
            }
            acceptanceReport = report
            acceptanceReportText = report.renderText()
            acceptanceSummary = "共 ${report.results.size} 条链路：PASS ${report.passed} / FAIL ${report.failed} / SKIP ${report.skipped}"
            val icon = if (report.failed == 0) "✅" else "⚠️"
            recordActionReceipt("设备验收", "$icon $acceptanceSummary")
            appendShadow("🧪 设备验收完成：$acceptanceSummary")
        }
    }

    fun exportDeviceAcceptanceReport() {
        val report = acceptanceReport
        if (report == null) {
            appendShadow("⚠️ 请先运行一次设备自检再导出报告。")
            return
        }
        val center = com.shadow.allthings.diagnostics.DeviceAcceptanceCenter(appRuntime)
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val file = java.io.File(getApplication<Application>().filesDir, "diagnostics/device_acceptance_$stamp.txt")
        // 落盘属于 IO：协程切到 Dispatchers.IO，避免原实现 runBlocking 在主线程阻塞 UI（主线程耗时阻塞隐患）
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { center.exportReport(report, file) }.getOrNull()
            }
            acceptanceExportPath = saved?.absolutePath ?: ""
            if (saved != null) {
                appendShadow("💾 设备验收报告已导出（本地离线）：${saved.absolutePath}")
            } else {
                appendShadow("⚠️ 设备验收报告导出失败：无法写入本地文件。")
            }
        }
    }

    fun refreshAutobiography() {
        if (!appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val engine = appRuntime.autobiography
            val snap = engine.store.snapshot()
            autobiographySummary = "自传：片段 ${snap.episodes.count { !it.forgotten }} / 因果边 ${snap.causalLinks.size}（已确认 ${snap.causalLinks.count { it.status == com.shadow.allthings.life.autobiography.LinkStatus.CONFIRMED }} / 推测 ${snap.causalLinks.count { it.status == com.shadow.allthings.life.autobiography.LinkStatus.HYPOTHESIS }}）/ 章节 ${snap.chapters.size} / 承诺 ${snap.commitments.size}"
            autobiographyChapterText = engine.latestChapter()?.let { ch ->
                "${ch.title}（${ch.dateKey}）\n${ch.narrative}\n模式：${ch.patterns.joinToString("；").ifBlank { "暂无" }}"
            }.orEmpty()
            autobiographySelfModelText = DigitalPersona.describeSelfModel()
        }
    }

    fun askAutobiography(query: String = autobiographyQuery) {
        val q = query.trim()
        if (q.isBlank()) return
        if (!appRuntime.ready) {
            autobiographyAnswerText = "自传引擎尚未就绪。"
            return
        }
        viewModelScope.launch {
            val answer = withContext(Dispatchers.Default) {
                runCatching { appRuntime.autobiography.ask(q) }.getOrNull()
            }
            autobiographyAnswerText = answer?.render() ?: "自传回溯失败：无法读取本地自传存储。"
            recordActionReceipt("因果自传", if (answer != null) "已回溯：${answer.matchedEpisodes.size} 个片段 / ${answer.causalChain.size} 条因果边" else "回溯失败")
            refreshAutobiography()
        }
    }

    fun correctAutobiographyFeedback(text: String) {
        val t = text.trim()
        if (t.isBlank()) return
        autobiographyFeedback = t
        if (appRuntime.ready) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                appRuntime.autobiography.markCorrection("用户自传反馈", t, "来自生命舱纠错")
                appRuntime.autobiography.editSelfModel(narrative = t.take(400))
            }
            refreshAutobiography()
            appendShadow("📝 已写入自传纠错/自我模型：${t.take(60)}")
        }
    }

    /** 遗忘最近一条自传片段：仅软标记并移出检索/叙事，不删除原始灵魂事件。 */
    fun forgetLatestAutobiographyEpisode() {
        if (!appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val ep = appRuntime.autobiography.episodes().lastOrNull()
            if (ep != null) {
                appRuntime.autobiography.forgetEpisode(ep.id)
                appendShadow("🧹 已从自传中遗忘片段：${ep.title.take(40)}（原始事件审计保留）")
            } else {
                appendShadow("· 自传暂无可遗忘片段。")
            }
        }
        refreshAutobiography()
    }

    fun openCouncilRoundtable() {
        homeStageMode = "chat"
        councilRoundOpen = true
        refreshLivingWorld()
    }

    fun closeCouncilRoundtable() {
        councilRoundOpen = false
        councilCatalogAutoOpen = false
    }

    /** 记录一次执行气泡回执（工具/动作统一入口），供议会圆桌的行动日志展示。 */
    fun recordActionReceipt(action: String, detail: String) {
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val ok = detail.startsWith("✅") || detail.startsWith("已") || detail.startsWith("完成")
        val bubble = "${if (ok) "✅" else if (detail.startsWith("❌")) "❌" else "·"} $time $action：${detail.replace("\n", " ").take(120)}"
        actionReceiptLog = (actionReceiptLog + bubble).takeLast(30)
    }

    /** 召开博士议会：3–7 位学科议员 + 红队/翻译/伦理/主持元魂，输出可验证会诊摘要。 */
    fun runCouncilDiagnosis(
        text: String = councilInput.ifBlank {
            "请分析：长期熬夜后如何兼顾工作效率与健康？需要跨学科视角与可执行方案。"
        }
    ) {
        val q = text.trim()
        if (q.isBlank() || councilRunning) return
        councilRunning = true
        councilQuestion = q
        appendShadow("🧑‍⚖️ 正在拉起博士议会：多学科会诊「${q.take(36)}」…")
        viewModelScope.launch {
            val briefing = withContext(Dispatchers.Default) {
                runCatching {
                    val named = councilNamedSeats
                    if (appRuntime.ready) {
                        appRuntime.living.conveneCouncil(
                            q,
                            namedSeats = named,
                            persona = appRuntime.autobiography.selfModel()
                        )
                    } else {
                        com.shadow.allthings.living.DoctorCouncilEngine().convene(q, namedSeats = named)
                    }
                }.getOrNull()
            }
            councilRunning = false
            if (briefing == null) {
                appendShadow("⚠️ 博士议会未能召开：会诊引擎异常。")
                recordActionReceipt("博士议会", "❌ 会诊引擎异常")
                return@launch
            }
            councilSeatsLine = briefing.seatsLine()
            councilRoundText = briefing.renderText()
            councilConvergence = briefing.convergence
            councilUnknowns = briefing.unknowns.distinct().take(6).joinToString("\n") { "· $it" }
            councilActionReview = briefing.actionReview.render()
            councilConfidence = (briefing.consensusConfidence * 100).toInt()
            councilArgumentText = briefing.renderArgumentsText()
            councilArgumentAudit = briefing.argumentAudit?.render().orEmpty()
            recordActionReceipt(
                "博士议会",
                "✅ ${briefing.seats.size} 位学科议员 + 4 特别席位会诊完成，置信度 ${(briefing.consensusConfidence * 100).toInt()}%"
            )
            appendShadow(
                "🧑‍⚖️ 博士议会会诊完成：${briefing.seatsLine()}\n" +
                    "综合置信度 ${(briefing.consensusConfidence * 100).toInt()}%；${briefing.actionReview.render()}"
            )
            refreshLivingWorld()
        }
    }

    /** AX 紧凑语义快照（编号 ref），供圆桌/无障碍面板查看。 */
    fun refreshAxSnapshot() {
        val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            com.shadow.allthings.automation.AccessibilityBridge.axSnapshot(40)
        }.getOrNull()
        axSnapshotNote = snap?.render() ?: "无障碍未开启或当前窗口无法读取（FLAG_SECURE 页会自动跳过）"
    }

    /** 🛠 无障碍自修：真实回读服务状态并给出 vivo/OriginOS 受限设置引导。 */
    fun runA11ySelfRepair() {
        val service = com.shadow.allthings.automation.AccessibilityBridge.service()
        val ready = com.shadow.allthings.automation.AccessibilityBridge.isReady()
        val secure = com.shadow.allthings.automation.AccessibilityBridge.isSecureWindow()
        val advice = com.shadow.allthings.automation.A11ySelfRepair.diagnose(
            a11yReady = ready,
            serviceAttached = service != null,
            secureWindowDetected = secure,
            lastThrottleNote = runCatching { service?.lastThrottleNote ?: "" }.getOrDefault("")
        )
        a11ySelfRepairText = buildString {
            append(advice.title).append("：").append(advice.summary).append("\n")
            advice.steps.forEach { append("· ").append(it).append("\n") }
            append("· ").append(advice.vivoRestrictedHint)
            if (advice.lastThrottleNote.isNotBlank()) append("\n· 节流状态：").append(advice.lastThrottleNote)
        }
        appendShadow("🛠 ${advice.summary}")
        refreshAxSnapshot()
    }

    /**
     * 3D 孪生节点深链：主题页 / 连接页 / 知识库 / 武器库 / 议会圆桌，
     * params 可带 node=节点名 与 overlay=council。
     */
    fun gotoPage(key: String, params: Map<String, String> = emptyMap()): String? {
        val k = key.trim().lowercase()
        val target = when (k) {
            "subject", "home", "生命舱", "首页" -> Page.SUBJECT
            "browser", "浏览器" -> Page.BROWSER
            "link", "hardware", "适配器", "硬件" -> Page.LINK
            "knowledge", "知识库" -> Page.KNOWLEDGE
            "arsenal", "武器库" -> Page.ARSENAL
            "council", "roundtable", "议会", "议会圆桌" -> Page.SUBJECT
            "discipline", "seat", "学科卡", "主科卡" -> Page.SUBJECT
            else -> null
        } ?: return null
        switchPage(target)
        twinFocusParams = params
        twinFocusNode = params["node"].orEmpty().ifBlank {
            if (k in setOf("council", "roundtable", "议会", "议会圆桌")) "议会圆桌" else target.label
        }
        if (k in setOf("council", "roundtable", "议会", "议会圆桌") || params["overlay"] == "council") {
            councilRoundOpen = true
            refreshLivingWorld()
        }
        if (k in setOf("discipline", "seat", "学科卡", "主科卡")) {
            councilRoundOpen = true
            val seatName = params["seat"] ?: params["node"].orEmpty()
            if (seatName.isNotBlank()) showCouncilSeatDetail(seatName)
        }
        if (params["run_council"] == "1") runCouncilDiagnosis(params["question"].orEmpty())
        return "已定位孪生节点「${twinFocusNode}」→ ${target.label} 页"
    }

    fun clearTwinFocus() {
        twinFocusNode = ""
        twinFocusParams = emptyMap()
    }

    fun saveSoulNow() {
        if (!appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val ok = appRuntime.soulStore.save(appRuntime.living.soul.snapshot())
            soulPersistNote = if (ok) "已落盘 #${appRuntime.soulStore.lastSavedAt()}" else "落盘失败：${appRuntime.soulStore.lastError()}"
            appendShadow(if (ok) "💾 数字生命灵魂已落盘保存。" else "⚠️ 灵魂落盘失败：${appRuntime.soulStore.lastError()}")
        }
    }

    fun runLivingMetabolism() {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            busyLabel = "知识代谢中…"
            val report = withContext(Dispatchers.IO) {
                runCatching { appRuntime.living.metabolizeRecent() }.getOrNull()
            }
            busyLabel = null
            if (report == null) {
                appendShadow("⚠️ 知识代谢未完成：本地引擎未就绪。")
            } else {
                appendShadow(
                    "♻️ 知识代谢完成：保留 ${report.kept.size} 条 · 去重 ${report.droppedDuplicates} 条 · " +
                        "冲突 ${report.conflicts.size} 条 · 隔离 ${report.quarantined.size} 条"
                )
            }
            refreshLivingWorld()
        }
    }

    fun toggleSoulSync() {
        if (!appRuntime.ready) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = soulLanSync
            if (current != null && current.isRunning()) {
                current.stop()
                withContext(Dispatchers.Main.immediate) {
                    soulSyncStatus = "已关闭"
                    appendShadow("🔒 局域网灵魂同步已关闭。")
                    refreshLivingWorld()
                }
                return@launch
            }
            val code = appRuntime.settings.soulSyncCode.trim()
            if (code.isBlank()) {
                withContext(Dispatchers.Main.immediate) {
                    soulSyncStatus = "口令为空"
                    appendShadow("⚠️ 局域网灵魂同步口令为空，请先设置 soulSyncCode。")
                }
                return@launch
            }
            val sync = com.shadow.allthings.living.SoulLanSync(
                node = appRuntime.living.sync,
                passphraseProvider = { appRuntime.settings.soulSyncCode }
            )
            val result = sync.start()
            if (result.isSuccess) {
                soulLanSync = sync
                runCatching { appRuntime.living.attachPeerSync(sync) }
                runCatching { appRuntime.living.sync.put("soul.name", appRuntime.living.soul.identity.name) }
                withContext(Dispatchers.Main.immediate) {
                    soulSyncStatus = "运行中 · 端口 ${sync.boundPort()} · 口令两端需一致"
                    appendShadow("🌐 ${result.getOrNull()}")
                    refreshLivingWorld()
                }
            } else {
                withContext(Dispatchers.Main.immediate) {
                    soulSyncStatus = "开启失败"
                    appendShadow("⚠️ 局域网灵魂同步开启失败：${result.exceptionOrNull()?.message}")
                }
            }
        }
    }

    fun discoverSoulPeers() {
        val sync = soulLanSync
        if (sync == null || !sync.isRunning()) {
            appendShadow("⚠️ 请先开启局域网灵魂同步。")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val peers = sync.discoverPeers()
            withContext(Dispatchers.Main.immediate) {
                soulSyncStatus = if (peers.isEmpty()) "运行中 · 暂未发现节点" else "发现 ${peers.size} 个节点：${peers.joinToString("、")}"
                appendShadow("🔎 局域网发现：${if (peers.isEmpty()) "暂未发现同口令/同应用节点" else peers.joinToString("、")}")
                refreshLivingWorld()
            }
        }
    }

    fun syncSoulToPeer(host: String, port: Int) {
        val sync = soulLanSync
        if (sync == null || !sync.isRunning()) {
            appendShadow("⚠️ 请先开启局域网灵魂同步。")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val r = sync.syncWith(host, port)
            withContext(Dispatchers.Main.immediate) {
                r.onSuccess {
                    soulSyncStatus = "已同步 $host:$port（应用 ${it.applied} 条）"
                    appendShadow("🔄 与 $host:$port 加密同步完成：应用 ${it.applied} 条，忽略 ${it.ignored} 条。")
                }.onFailure {
                    soulSyncStatus = "同步失败：${it.message}"
                    appendShadow("⚠️ 同步失败：${it.message}")
                }
                refreshLivingWorld()
            }
        }
    }

    // ---------- v3.1.1 临时加密调试通道 + 热更新调优 ----------
    var debugActive by mutableStateOf(false)
        private set
    var debugCardVisible by mutableStateOf(false)
        private set
    var debugLink by mutableStateOf("")
        private set
    var debugKey by mutableStateOf("")
        private set
    var debugMode by mutableStateOf("")
        private set
    var debugRemainingSec by mutableIntStateOf(0)
        private set
    var debugActivityText by mutableStateOf("")
        private set
    var debugAuditCount by mutableIntStateOf(0)
        private set
    var debugLastNote by mutableStateOf("")
        private set
    var debugLiveNote by mutableStateOf("")
        private set
    private var debugTicker: kotlinx.coroutines.Job? = null
    private var debugLastRevision by mutableStateOf(0L)

    fun refreshDebugBridge() {
        if (!appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            val snap = appRuntime.debugBridge.snapshot()
            debugActive = snap.active
            debugLink = snap.link
            debugKey = if (snap.active) snap.key else ""
            debugMode = snap.mode
            debugRemainingSec = (snap.remainingMs / 1000L).toInt()
            debugAuditCount = snap.auditCount
            debugLastNote = snap.lastNote
            debugActivityText = snap.activity.takeLast(6).joinToString("\n") { ev ->
                "· ${ev.organ}/${ev.step}：${ev.detail}"
            }.ifBlank { "· 暂无远端动作" }
            if (!snap.active) {
                debugCardVisible = false
                debugTicker?.cancel()
                debugTicker = null
            }
            val cfg = appRuntime.liveConfig.current()
            if (cfg.revision != debugLastRevision) {
                debugLastRevision = cfg.revision
                if (cfg.revision > 0L) {
                    speechRate = cfg.ttsRate
                    debugLiveNote = "热配置 revision=${cfg.revision}（${cfg.updatedBy}）已 0 秒生效"
                }
            }
        }
    }

    private fun ensureDebugTicker() {
        if (debugTicker?.isActive == true) return
        debugTicker = viewModelScope.launch {
            while (true) {
                delay(1000)
                refreshDebugBridge()
                if (!debugActive) break
            }
        }
    }

    fun generateDebugChannel() {
        if (!appRuntime.ready) {
            appendShadow("⚠️ 应用尚未完成初始化，无法生成调试通道。")
            return
        }
        viewModelScope.launch {
            val relay = runCatching {
                val host = appRuntime.settings.debugRelayHost.trim()
                val port = appRuntime.settings.debugRelayPort
                if (host.isNotBlank() && port in 1..65535) {
                    com.shadow.allthings.debug.DebugRelayConfig(
                        host, port, appRuntime.settings.debugRelayPublicUrl
                    )
                } else null
            }.getOrNull()
            val publicRelay = if (relay == null) {
                val base = appRuntime.settings.debugRelayPublicUrl.trim()
                    .ifBlank { com.shadow.allthings.debug.ShadowDebugRelayDefaults.PUBLIC_BASE_URL }
                com.shadow.allthings.debug.PublicDebugRelayConfig(base)
            } else null
            val started = withContext(Dispatchers.IO) {
                runCatching { appRuntime.debugBridge.start(relay, publicRelay) }.getOrElse { Result.failure(it) }
            }
            started.onSuccess { card ->
                debugCardVisible = true
                refreshDebugBridge()
                ensureDebugTicker()
                appendShadow(
                    "🔐 调试通道与一次性钥匙已生成：${card.mode}；" +
                        "${card.ttlMs / 60_000} 分钟自动销毁。点【复制全部】粘贴给云端开发工具。"
                )
            }.onFailure {
                appendShadow("⚠️ 调试通道生成失败：${it.message}")
            }
        }
    }

    fun debugCardCopyText(): String = buildString {
        appendLine("【万物之影 · 真机远程调试通道】")
        appendLine("通道模式：$debugMode")
        appendLine("通道链接：$debugLink")
        appendLine("一次性钥匙：$debugKey")
        appendLine("剩余倒计时：${debugRemainingSec} 秒（到期自动销毁）")
        append("铁血门禁：应用内与正常聊天软件全部放开接管；仅锁死手机支付/转账/银行卡/密码，触碰即 403 拒绝并审计。")
    }

    fun copyDebugCard() {
        if (!appRuntime.ready) return
        val card = runCatching { appRuntime.debugBridge.card() }.getOrNull()
        if (card == null) {
            appendShadow("⚠️ 调试通道已失效，请重新点击【一键生成调试通道与钥匙】。")
            refreshDebugBridge()
            return
        }
        if (writeClipboard(card.copyText())) {
            appendShadow("📋 已复制调试通道链接 + 一次性钥匙 + 倒计时，可直接粘贴发给云端开发工具。")
        } else {
            appendShadow("⚠️ 复制失败：系统剪贴板不可用。")
        }
    }

    fun revokeDebugChannel() {
        if (!appRuntime.ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            appRuntime.debugBridge.revoke("用户点击立即吊销并断开")
        }
        debugCardVisible = false
        refreshDebugBridge()
        appendShadow("⛔ 调试通道与一次性钥匙已当场吊销销毁，链接立即失效。")
    }

    val realtimeDialog: com.shadow.allthings.voice.RealtimeHumanDialogEngine by lazy {
        com.shadow.allthings.voice.RealtimeHumanDialogEngine().apply {
            askLocalBrain = { resolved, _ ->
                // 100% 纯本地闭环：只调用本地博士大脑，不接任何外部云端/协议插槽
                runCatching { appRuntime.brain.reply(resolved).text }.getOrNull()?.takeIf { it.isNotBlank() }
            }
            onSpeak = { plan -> speakAsDigital(plan.styledText) }
            onStopSpeaking = { runCatching { appRuntime.voice.stopSpeaking() } }
        }
    }

    val callAgent: com.shadow.allthings.voice.AutonomousVoiceCallAgent by lazy {
        val app = getApplication<android.app.Application>()
        com.shadow.allthings.voice.AutonomousVoiceCallAgent(
            ui = com.shadow.allthings.voice.AndroidCallUiBridge(app),
            speak = { text -> runCatching { appRuntime.voice.speak(text, appRuntime.settings) } },
            stopSpeaking = { runCatching { appRuntime.voice.stopSpeaking() } },
            onStateChanged = {
                viewModelScope.launch(Dispatchers.Main.immediate) { callUiTick++ }
            },
            onSafetyMute = { keyword ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    callSafetyMute = keyword
                    callUiTick++
                    appendShadow("⚠️ 通话安全红线命中「$keyword」：已紧急静音，请主人一键接管或确认后继续。")
                }
            }
        ).also { agent ->
            agent.brain = { q ->
                val callDecision = tacticalBrain.submit(
                    com.shadow.allthings.voice.AgileTacticalBrain.Input(q, source = "call"),
                    busy = false
                )
                val localReply = runCatching { appRuntime.brain.reply(callDecision.effectiveText).text }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "我记下了，稍后请机主本人和您确认。"
                tacticalBrain.styleReply(localReply, callDecision.mode)
            }
            agent.audioBridge = com.shadow.allthings.voice.AndroidAcousticCallAudioBridge(app)
        }
    }

    fun startVisualTeaching() {
        val svc = com.shadow.allthings.automation.AccessibilityBridge.service()
        if (svc == null) {
            appendShadow("⚠️ 手势示教需要先开启「看屏操控无障碍服务」。")
            return
        }
        val dm = getApplication<android.app.Application>().resources.displayMetrics
        val targetPkg = svc.currentPackageName().orEmpty().ifBlank { "target_app" }
        val rec = com.shadow.allthings.automation.VisualDemonstrationLearner.Recorder()
        rec.start(targetPkg, dm.widthPixels, dm.heightPixels)
        val overlay = com.shadow.allthings.automation.VisualDemonstrationOverlay(
            service = svc,
            recorder = rec,
            snapshotProvider = {
                svc.captureSnapshot(200)?.let { com.shadow.allthings.automation.VisualDemonstrationLearner.Snapshot.fromScreen(it) }
            },
            onChanged = {
                viewModelScope.launch(Dispatchers.Main.immediate) { visualTeachingSteps = rec.stepCount() }
            }
        )
        if (!overlay.show()) {
            appendShadow("❌ 示教浮层创建失败：请确认悬浮窗权限与无障碍服务。")
            return
        }
        visualRecorder = rec
        visualOverlay = overlay
        visualTeachingOn = true
        visualTeachingSteps = 0
        livingNote(
            com.shadow.allthings.living.WorldOrgan.HANDS, "demo_record_start",
            "开始接管式手势示教：$targetPkg ${dm.widthPixels}x${dm.heightPixels}"
        )
        appendShadow("🎬 手势示教已开启：切到目标界面正常操作，系统会录制真实轨迹并实时回放；回来点「结束手势示教」保存技能卡。")
    }

    fun stopVisualTeaching() {
        if (!visualTeachingOn && visualOverlay == null) return
        visualOverlay?.hide()
        visualOverlay = null
        val rec = visualRecorder
        visualRecorder = null
        visualTeachingOn = false
        val card = rec?.stop()
        if (card == null || card.steps.isEmpty()) {
            visualTeachingSteps = 0
            appendShadow("❌ 没有录到有效手势。")
            return
        }
        val actions = visualCardToActions(card)
        val desc = "手势示教（${card.packageName}）· ${card.steps.size} 步 · 锚定泛化=${card.generalized}"
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
            appRuntime.memory.saveSkill(
                card.name,
                desc,
                card.anchors.take(8),
                com.shadow.allthings.automation.ActionCodec.encode(actions),
                0, 0, 0
            )
        }.onFailure {
            appendShadow("❌ 保存示教技能卡失败：${it.message}")
            return
        }
        refreshArsenal()
        visualTeachingSteps = card.steps.size
        livingNote(
            com.shadow.allthings.living.WorldOrgan.HANDS, "demo_record_save",
            "手势示教技能卡「${card.name}」：${card.steps.size} 步，锚点 ${card.anchors.size} 个",
            payload = mapOf("package" to card.packageName, "steps" to card.steps.size.toString())
        )
        appendShadow(
            "✅ 手势示教已生成技能卡「${card.name}」：${card.steps.size} 步，" +
                "锚点 ${card.anchors.take(8).joinToString("、").ifBlank { "无（坐标兜底）" }}；" +
                "泛化范围限于相似界面/控件特征，可直接语音回放。"
        )
    }

    fun toggleVisualTeaching() {
        if (visualTeachingOn) stopVisualTeaching() else startVisualTeaching()
    }

    private fun visualCardToActions(
        card: com.shadow.allthings.automation.VisualDemonstrationLearner.SkillCard
    ): List<com.shadow.allthings.data.ActionStep> {
        return card.steps.map { s ->
            val f = s.startFeature
            when (s.kind) {
                com.shadow.allthings.automation.VisualDemonstrationLearner.GestureKind.SWIPE -> {
                    val dx = (s.endX - s.startX).toInt()
                    val dy = (s.endY - s.startY).toInt()
                    com.shadow.allthings.data.ActionStep(
                        type = com.shadow.allthings.data.ActionType.SWIPE,
                        x = s.startX.toInt(),
                        y = s.startY.toInt(),
                        value = "$dx,$dy",
                        durationMs = s.durationMs.coerceIn(120L, 1500L)
                    )
                }
                com.shadow.allthings.automation.VisualDemonstrationLearner.GestureKind.LONG_PRESS -> {
                    if (!f?.text.isNullOrBlank()) {
                        com.shadow.allthings.data.ActionStep(
                            type = com.shadow.allthings.data.ActionType.TAP_TEXT,
                            target = f.text,
                            durationMs = maxOf(550L, s.durationMs)
                        )
                    } else {
                        com.shadow.allthings.data.ActionStep(
                            type = com.shadow.allthings.data.ActionType.TAP_POINT,
                            x = s.startX.toInt(), y = s.startY.toInt(),
                            durationMs = maxOf(550L, s.durationMs)
                        )
                    }
                }
                else -> {
                    when {
                        !f?.text.isNullOrBlank() -> com.shadow.allthings.data.ActionStep(
                            type = com.shadow.allthings.data.ActionType.TAP_TEXT,
                            target = f.text
                        )
                        !f?.desc.isNullOrBlank() -> com.shadow.allthings.data.ActionStep(
                            type = com.shadow.allthings.data.ActionType.TAP_DESC,
                            target = f.desc
                        )
                        !f?.viewId.isNullOrBlank() -> com.shadow.allthings.data.ActionStep(
                            type = com.shadow.allthings.data.ActionType.TAP_ID,
                            target = f.viewId.substringAfterLast('/')
                        )
                        else -> com.shadow.allthings.data.ActionStep(
                            type = com.shadow.allthings.data.ActionType.TAP_POINT,
                            x = s.startX.toInt(), y = s.startY.toInt()
                        )
                    }
                }
            }
        }
    }

    fun importDocument(uri: android.net.Uri, titleHint: String = "") {
        viewModelScope.launch {
            busyLabel = "本地直读文档 / 长图…"
            val res = com.shadow.allthings.documents.NativeDocumentReader.readUri(getApplication(), uri)
            busyLabel = null
            if (!res.ok) {
                documentNote = "读取失败：${res.error}"
                appendShadow("❌ 文档直读失败：${res.error}")
                return@launch
            }
            lastDocument = res
            documentNote = "${res.title} · ${res.kind} · ${res.text.length} 字 · ${res.chunks.size} 分块"
            livingNote(
                com.shadow.allthings.living.WorldOrgan.EYES, "document_read",
                "直读文档《${res.title}》(${res.kind})：${res.text.length} 字，${res.chunks.size} 分块",
                payload = mapOf("kind" to res.kind, "chunks" to res.chunks.size.toString())
            )
            appendShadow("📄 本地直读完成：${res.title}\n${res.summary}\n正在送入博士大脑…")
            val prompt = com.shadow.allthings.documents.NativeDocumentReader.buildBrainPrompt(res)
            val reply = withContext(Dispatchers.IO) {
                runCatching { appRuntime.brain.reply(prompt).text }.getOrNull()
            }?.takeIf { it.isNotBlank() } ?: "已读入 ${res.text.length} 字，但博士本地大脑暂时没有生成摘要。"
            appendShadow("🧠 博士文档解读：\n${reply.take(1600)}")
            if (appRuntime.ready) runCatching { speakAsDigital(reply.take(420)) }
        }
    }

    fun askDocument(question: String) {
        val res = lastDocument
        if (res == null) {
            appendShadow("还没有读入文档：请在「＋全部功能 → 自进化与技能库 → 本地文档/长图直读」选一个文件。")
            return
        }
        livingNote(
            com.shadow.allthings.living.WorldOrgan.BRAIN, "document_ask",
            "基于《${res.title}》提问：${question.take(160)}",
            payload = mapOf("title" to res.title)
        )
        viewModelScope.launch {
            busyLabel = "博士正在基于文档回答…"
            val prompt = com.shadow.allthings.documents.NativeDocumentReader.buildBrainPrompt(res, question)
            val reply = withContext(Dispatchers.IO) {
                runCatching { appRuntime.brain.reply(prompt).text }.getOrNull()
            }?.takeIf { it.isNotBlank() } ?: "没能从本地大脑得到回答。"
            busyLabel = null
            appendShadow("🧠 基于《${res.title}》回答：\n${reply.take(1600)}")
            if (appRuntime.ready) runCatching { speakAsDigital(reply.take(420)) }
        }
    }

    fun startCallByCommand(command: String): Boolean {
        val r = callAgent.startByUserCommand(command)
        if (r.ok) {
            callSafetyMute = null
            callUiTick++
            livingNote(
                com.shadow.allthings.living.WorldOrgan.EARS, "call_start",
                "用户显式发起通话代聊：${command.take(120)}",
                payload = mapOf("declared" to "智能助手辅助")
            )
            appendShadow("📞 ${r.message}")
        } else {
            livingNote(com.shadow.allthings.living.WorldOrgan.EARS, "call_rejected", "通话请求被拒绝：${r.message}")
            appendShadow("⚠️ ${r.message}")
        }
        return r.ok
    }

    fun takeoverCall() {
        callSafetyMute = null
        callAgent.ownerTakeover()
        callUiTick++
        livingNote(com.shadow.allthings.living.WorldOrgan.HANDS, "call_takeover", "主人一键接管通话，助手静音")
        appendShadow("🖐 主人已接管通话，助手静音。")
    }

    fun confirmCallContinue() {
        callSafetyMute = null
        callAgent.ownerConfirmContinue()
        callUiTick++
        livingNote(com.shadow.allthings.living.WorldOrgan.HANDS, "call_continue", "主人确认继续通话代聊")
    }

    fun endCall() {
        callSafetyMute = null
        callAgent.endCall()
        callUiTick++
        livingNote(com.shadow.allthings.living.WorldOrgan.EARS, "call_end", "通话代聊结束")
    }

    /**
     * v2.0 SkillForge PBD 接线：把每次演示轨迹落盘到 filesDir/skill_demos.json（每 App 最多 5 次），
     * 累计 ≥2 次同结构演示时自动 Diff 归纳参数变量/循环并生成可执行技能卡。
     */
    private fun persistDemoAndSynthesize(draft: com.shadow.allthings.automation.SkillRecorder.Draft): String? {
        if (!appRuntime.ready || draft.trace.isEmpty()) return null
        val file = File(getApplication<android.app.Application>().filesDir, "skill_demos.json")
        val root = runCatching { org.json.JSONObject(file.readText()) }.getOrElse { org.json.JSONObject() }
        val arr = root.optJSONArray(draft.packageName) ?: org.json.JSONArray()
        val traceJson = org.json.JSONArray()
        draft.trace.forEach { t ->
            traceJson.put(org.json.JSONObject().apply {
                put("app", t.app); put("label", t.label); put("viewId", t.viewId)
                if (t.input != null) put("input", t.input)
            })
        }
        arr.put(traceJson)
        while (arr.length() > 5) { arr.remove(0) }
        root.put(draft.packageName, arr)
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(root.toString())
        }
        val demos = (0 until arr.length()).mapNotNull { i ->
            val demo = arr.optJSONArray(i) ?: return@mapNotNull null
            (0 until demo.length()).map { j ->
                val o = demo.optJSONObject(j) ?: org.json.JSONObject()
                com.shadow.allthings.data.SkillForge.TraceStep(
                    app = o.optString("app"),
                    label = o.optString("label"),
                    viewId = o.optString("viewId"),
                    input = if (o.has("input") && !o.isNull("input")) o.optString("input") else null
                )
            }
        }
        if (demos.size < 2) return null
        val forged = com.shadow.allthings.data.SkillForge.synthesize(
            "合成技能·${draft.packageName}",
            "PBD 从 ${demos.size} 次演示自动归纳",
            demos
        ) ?: return null
        appRuntime.memory.saveSkill(
            forged.name, forged.goal, forged.keywords,
            ActionCodec.encode(forged.steps), 0, 0, 0
        )
        return forged.name
    }

    override fun synthesizeScript(goal: String) {        val target = goal.trim()
        if (target.isBlank() || !appRuntime.ready) return
        val draft = com.shadow.allthings.script.ScriptSynthesizer.compose(target)
        if (draft == null) {
            appendShadow(
                "🧩 没有匹配到内置模板（当前支持：${
                    com.shadow.allthings.script.ScriptSynthesizer.templateNames.joinToString("、")
                }）。这条我不会硬编，换个说法或直接写成技能卡动作链。"
            )
            return
        }
        viewModelScope.launch {
            busyLabel = "合成脚本 · ${draft.template}"
            val verdict = ScriptGuard.inspect(draft.code, draft.runtime)
            if (!verdict.allowed) {
                busyLabel = null
                appendShadow("⛔ 模板脚本被沙箱闸门拦截：${verdict.reason}")
                return@launch
            }
            if (!gatewayGate(
                    com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL,
                    "template",
                    draft.code,
                    draft.runtime
                )
            ) {
                busyLabel = null
                return@launch
            }
            val run = withContext(Dispatchers.IO) { appRuntime.sandbox.run(draft.code, draft.runtime) }
            busyLabel = null
            appendShadow(
                "🧩 模板合成（${draft.template} · ${draft.runtime}）\n${draft.explanation}\n\n" +
                    draft.code.take(600) + "\n\n—— 执行结果 ——\n" + run.display()
            )
            if (run.ok) {
                appRuntime.memory.saveTool("模板·${draft.template}", draft.runtime, draft.code, draft.explanation)
                appRuntime.memory.audit("template", "模板合成脚本", target.take(120))
                refreshArsenal()
            }
        }
    }

    // ---------- 拟人轨迹 / 输入法 / MCP ----------
    var humanMotion by mutableStateOf(false)
        private set
    var imeClipboardWatch by mutableStateOf(false)
        private set
    var mcpRunning by mutableStateOf(false)
        private set
    var mcpNote by mutableStateOf("")
        private set
    var remoteMcpUrl by mutableStateOf("")
        private set
    var remoteSshTarget by mutableStateOf("")
        private set
    var remoteNote by mutableStateOf("")
        private set

    fun applyRemoteTargets(mcpUrl: String, sshTarget: String, token: String) {
        if (!appRuntime.ready) return
        appRuntime.settings.remoteMcpUrl = mcpUrl
        appRuntime.settings.remoteSshTarget = sshTarget
        if (token.isNotBlank()) appRuntime.settings.remoteMcpToken = token
        remoteMcpUrl = appRuntime.settings.remoteMcpUrl
        remoteSshTarget = appRuntime.settings.remoteSshTarget
        remoteNote = when {
            remoteMcpUrl.isNotBlank() -> "远程 MCP 下发目标已配置：$remoteMcpUrl"
            remoteSshTarget.isNotBlank() -> "远程 SSH 下发目标已配置：$remoteSshTarget"
            else -> "未配置远程目标：桌面 GUI 动作将如实标记 REMOTE_REQUIRED"
        }
    }

    fun useHumanMotion(value: Boolean) {
        humanMotion = value
        if (appRuntime.ready) {
            appRuntime.settings.humanMotion = value
            AccessibilityBridge.humanMotion = value
        }
    }

    fun useImeClipboard(value: Boolean) {
        imeClipboardWatch = value
        if (appRuntime.ready) appRuntime.settings.imeClipboardWatch = value
    }

    fun refreshMcp() {
        mcpRunning = com.shadow.allthings.mcp.McpServer.isRunning
        mcpNote = if (mcpRunning)
            "已监听 127.0.0.1:${com.shadow.allthings.mcp.McpServer.port}（仅本机回环）· 已处理 ${com.shadow.allthings.mcp.McpServer.servedCalls} 次调用"
        else "未启动（仅监听 127.0.0.1，强制非空令牌）"
    }

    fun toggleMcp() {
        if (!appRuntime.ready) return
        if (com.shadow.allthings.mcp.McpServer.isRunning) {
            com.shadow.allthings.mcp.McpServer.stop()
            refreshMcp()
            appendShadow("🛰 MCP 服务已停止。")
            return
        }
        val token = appRuntime.settings.mcpToken.ifBlank {
            java.security.SecureRandom().let { rnd ->
                ByteArray(18).also { rnd.nextBytes(it) }
                    .joinToString("") { "%02x".format(it) }
            }.also { appRuntime.settings.mcpToken = it }
        }
        val port = appRuntime.settings.mcpPort
        com.shadow.allthings.mcp.McpServer.start(port, token, appRuntime)
            .onSuccess {
                // 计费墙随 MCP 一起恢复（配置里开启过才挂）
                if (appRuntime.settings.x402Enabled) {
                    com.shadow.allthings.mcp.McpServer.paywall = com.shadow.allthings.mcp.McpServer.Paywall(
                        price = com.shadow.allthings.mcp.X402.normalizeAmount(appRuntime.settings.x402Price),
                        wallet = appRuntime.settings.x402Wallet,
                        resource = "mcp://${port}/tools"
                    )
                }
                appendShadow("🛰 $it\n令牌：$token\n（仅本机回环 127.0.0.1；客户端请求头带 Authorization: Bearer <令牌>；外部高危动作需回本机确认）")
            }
            .onFailure { appendShadow("❌ MCP 启动失败：${it.message}") }
        refreshMcp()
    }

    // ---------- 自动蒸馏 ----------

    var distillAutoOn by mutableStateOf(false)
        private set
    var distillAutoNote by mutableStateOf("")
        private set

    fun useDistillAuto(value: Boolean) {
        if (!appRuntime.ready) return
        appRuntime.settings.distillAutoEnabled = value
        com.shadow.allthings.knowledge.AutoDistiller.schedule(getApplication(), value)
        distillAutoOn = value
        distillAutoNote = if (value)
            "已开启：每晚 03:40 充电静置时按七大知识库 × 四阶轮转自动蒸馏，采集为 0 会自动暂停并留痕。"
        else "已关闭自动蒸馏。"
    }

    fun runDistillNow() {
        if (!appRuntime.ready) return
        viewModelScope.launch {
            distillBusy = true
            distillAutoNote = "正在跑一轮自动蒸馏（忽略充电条件）…"
            val text = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    com.shadow.allthings.knowledge.AutoDistiller.run(getApplication(), appRuntime, force = true)
                }.getOrElse { "自动蒸馏失败：${it.message ?: it.javaClass.simpleName}" }
            }
            distillBusy = false
            distillAutoNote = text
            distillLines = listOf(text)
            reloadKb()
            appendShadow(text)
        }
    }

    // ---------- 可选 OCR 术语资源包 ----------

    var resourcePackNote by mutableStateOf("")
        private set
    var resourcePacks by mutableStateOf<List<com.shadow.allthings.vision.ResourcePackManager.Pack>>(emptyList())
        private set

    fun refreshResourcePacks() {
        val context = getApplication<Application>()
        resourcePacks = com.shadow.allthings.vision.ResourcePackManager.list(context)
        resourcePackNote = com.shadow.allthings.vision.ResourcePackManager.summary(context) +
            " · OCR 术语 ${com.shadow.allthings.vision.OcrEngine.lexiconSize()} 条"
    }

    fun importResourcePack(uri: Uri, kind: com.shadow.allthings.vision.ResourcePackManager.Kind) {
        viewModelScope.launch {
            resourcePackNote = "正在导入 ${kind.label}…"
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.vision.ResourcePackManager.importZip(getApplication(), uri, kind)
            }
            result.onSuccess { pack ->
                com.shadow.allthings.vision.OcrEngine.setLexicon(
                    com.shadow.allthings.vision.ResourcePackManager.ocrTerms(getApplication())
                )
                refreshResourcePacks()
                appendShadow("📦 资源包已导入：${pack.kind.label}·${pack.name} v${pack.version}（${pack.files} 个文件）")
            }.onFailure {
                resourcePackNote = "导入失败：${it.message}"
                appendShadow("❌ 资源包导入失败：${it.message}")
            }
        }
    }

    fun deleteResourcePack(kind: com.shadow.allthings.vision.ResourcePackManager.Kind, name: String) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                com.shadow.allthings.vision.ResourcePackManager.delete(getApplication(), kind, name)
            }
            com.shadow.allthings.vision.OcrEngine.setLexicon(
                com.shadow.allthings.vision.ResourcePackManager.ocrTerms(getApplication())
            )
            refreshResourcePacks()
            appendShadow(if (ok) "已删除资源包：$name" else "资源包 $name 不存在")
        }
    }

    // ---------- FFmpeg 音视频通道 ----------

    var ffmpegStatus by mutableStateOf("")
        private set
    var ffmpegAvailable by mutableStateOf(false)
        private set
    var ffmpegBusy by mutableStateOf(false)
        private set

    fun refreshFfmpeg() {
        val status = com.shadow.allthings.media.FfmpegChannel.status(getApplication())
        ffmpegAvailable = status.available
        ffmpegStatus = status.note + if (status.path.isNotBlank()) "\n路径：${status.path}" else ""
    }

    fun importFfmpeg(uri: Uri) {
        if (ffmpegBusy) return
        viewModelScope.launch {
            ffmpegBusy = true
            ffmpegStatus = "正在导入 ffmpeg 并执行 -version 验真…"
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.media.FfmpegChannel.importBinary(getApplication(), uri)
            }
            ffmpegBusy = false
            result.onSuccess {
                ffmpegAvailable = true
                ffmpegStatus = it.note
                appendShadow("🎬 FFmpeg 已就绪：${it.version}（可转码 / 裁剪 / 抽音轨）")
            }.onFailure {
                ffmpegAvailable = false
                ffmpegStatus = "导入失败：${it.message}"
                appendShadow("❌ FFmpeg 导入失败：${it.message}（未导入时只保留无损封装）")
            }
        }
    }

    // ---------- 隐形虚拟屏多开 + 跨端投放（游戏底层系统 ⑥） ----------

    var showMultiInstance by mutableStateOf(false)
        private set
    var multiInstances by mutableStateOf<List<com.shadow.allthings.game.MultiDisplayController.Instance>>(emptyList())
        private set
    var multiNote by mutableStateOf("尚未创建虚拟屏")
        private set
    var shizukuState by mutableStateOf(com.shadow.allthings.privilege.ShizukuBridge.State.NOT_INSTALLED)
        private set
    var multiDispWidth by mutableStateOf("1280")
    var multiDispHeight by mutableStateOf("720")
    var multiDispDpi by mutableStateOf("240")
    var multiPackage by mutableStateOf("")

    fun multiStatusLine(): String =
        "实例 ${multiInstances.size} 个 · Shizuku：${shizukuState.label}"

    fun hidPreview(width: Int = 1920, height: Int = 1080): List<String> =
        com.shadow.allthings.game.HidMapper.bindings().map {
            val point = com.shadow.allthings.game.HidMapper.toScreen(it, width, height)
            "${it.key} → ${it.action}（${point.first},${point.second}）"
        }

    fun openMultiInstance() {
        refreshMultiInstance()
        showMultiInstance = true
    }

    fun closeMultiInstance() {
        showMultiInstance = false
    }

    private fun refreshInstancesOnly() {
        multiInstances = com.shadow.allthings.game.MultiDisplayController.list()
    }

    fun refreshMultiInstance() {
        refreshInstancesOnly()
        shizukuState = com.shadow.allthings.privilege.ShizukuBridge.state(getApplication())
        multiNote = "已装 ${multiInstances.size} 个隐形虚拟屏；Shizuku：${shizukuState.label}" +
            "。跨应用多开需 Shizuku 授权，未授权时只创建本地抓帧通道。"
    }

    fun createMultiInstance() {
        val width = multiDispWidth.trim().toIntOrNull() ?: 1280
        val height = multiDispHeight.trim().toIntOrNull() ?: 720
        val dpi = multiDispDpi.trim().toIntOrNull() ?: 240
        val result = com.shadow.allthings.game.MultiDisplayController.create(
            getApplication(), "", width, height, dpi
        )
        multiNote = result.detail
        refreshInstancesOnly()
        if (result.ok) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.memory.audit("多开虚拟屏", result.detail) }
    }

    fun closeAllMultiInstances() {
        com.shadow.allthings.game.MultiDisplayController.releaseAll()
        refreshInstancesOnly()
        multiNote = "已释放全部虚拟屏，显存与解码器归还系统。"
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.memory.audit("多开虚拟屏", multiNote) }
    }

    fun requestShizuku() {
        com.shadow.allthings.privilege.ShizukuBridge.requestPermission()
        refreshMultiInstance()
        multiNote = "已请求 Shizuku 授权：请在系统弹窗中允许；未安装时需先安装并启动 Shizuku。"
    }

    fun launchMultiPackage(name: String) {
        val result = com.shadow.allthings.game.MultiDisplayController.launchOnDisplay(name, multiPackage)
        multiNote = result.detail
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { appRuntime.memory.audit("多开投放", result.detail) }
    }

    /** 只读镜像模式不再需要重灌；保留兼容入口只刷新视图。 */
    fun forceReloadKnowledge() {
        kbNote = "只读系统镜像已直挂，无需重灌知识分卷"
        reloadKb()
    }

    // ---------- 免提 / 声纹 / 代聊 / 摄像感知 ----------

    var handsFreeOn by mutableStateOf(com.shadow.allthings.voice.HandsFreeService.running)
        private set
    var voiceprintNote by mutableStateOf("未录入声纹")
        private set
    var voiceprintBusy by mutableStateOf(false)
        private set
    var imAutoOn by mutableStateOf(false)
        private set
    var faceWatchOn by mutableStateOf(false)
        private set
    var careNote by mutableStateOf("")
        private set

    fun refreshCtBridge() {
        imAutoOn = com.shadow.allthings.chatbridge.ImAutoReply.enabled
        handsFreeOn = com.shadow.allthings.voice.HandsFreeService.running
        faceWatchOn = com.shadow.allthings.vision.FaceWatcher.running
        val ctx = getApplication<Application>()
        voiceprintNote = if (com.shadow.allthings.voice.VoiceprintLock.enabled(ctx)) {
            "已录入声纹 · " + com.shadow.allthings.care.CareMemory.summary(ctx)
        } else {
            "未录入声纹（录入后免提会说「声音不匹配」）"
        }
        careNote = com.shadow.allthings.care.CareMemory.summary(ctx)
    }

    override fun toggleHandsFree() {
        val ctx = getApplication<Application>()
        if (handsFreeOn) {
            com.shadow.allthings.voice.HandsFreeService.stop(ctx)
            handsFreeOn = false
            careNote = "免提已关闭"
        } else {
            val granted = ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                careNote = "还缺麦克风权限，已为你拉起授权入口，允许后返回即可自动续上免提"
                pendingResume = {
                    val ok = ContextCompat.checkSelfPermission(
                        ctx, Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (ok && !handsFreeOn) toggleHandsFree()
                }
                if (requestAudioPermission != null) requestAudioPermission?.invoke()
                else openAppDetailsSettings()
                return
            }
            com.shadow.allthings.voice.HandsFreeService.start(ctx)
            handsFreeOn = true
            careNote = "免提已开启：内置中文离线识别与系统语音服务并轨监听，直接说话即可；系统语音引擎不可用时自动使用内置发声"
        }
    }

    override fun onCleared() {
        com.shadow.allthings.voice.HandsFreeService.onUserSpeech = null
        com.shadow.allthings.voice.HandsFreeService.onPartial = null
        com.shadow.allthings.voice.HandsFreeService.onAssistantReply = null
        com.shadow.allthings.voice.HandsFreeService.onState = null
        super.onCleared()
    }

    fun enrollVoiceprint() {
        if (voiceprintBusy) return
        viewModelScope.launch(Dispatchers.IO) {
            voiceprintBusy = true
            voiceprintNote = "请对着手机说 3 秒话…"
            val pcm = com.shadow.allthings.voice.VoiceprintLock.capture(2000)
            val ctx = getApplication<Application>()
            val ok = pcm.isNotEmpty() && com.shadow.allthings.voice.VoiceprintLock.enroll(ctx, pcm)
            voiceprintNote = if (ok) "声纹已录入（轻量特征，非安全级）" else "录入失败：没录到有效声音"
            if (ok) com.shadow.allthings.care.CareMemory.remember(ctx, "声纹", "已录入机主声纹")
            voiceprintBusy = false
        }
    }

    fun verifyVoiceprint() {
        if (voiceprintBusy) return
        viewModelScope.launch(Dispatchers.IO) {
            voiceprintBusy = true
            voiceprintNote = "请说一句话验证…"
            val pcm = com.shadow.allthings.voice.VoiceprintLock.capture(2000)
            val ctx = getApplication<Application>()
            val score = com.shadow.allthings.voice.VoiceprintLock.verify(ctx, pcm)
            voiceprintNote = when {
                score < 0 -> "还没录入声纹"
                score >= 0.90 -> "验证通过（相似度 ${"%.2f".format(score)}）"
                else -> "声音不匹配（相似度 ${"%.2f".format(score)}），已记录"
            }
            if (score >= 0.90) {
                com.shadow.allthings.voice.VoiceprintLock.markVerified(ctx)
                com.shadow.allthings.care.CareMemory.remember(ctx, "声纹", "机主验证通过")
            }
            voiceprintBusy = false
        }
    }

    fun toggleImAuto() {
        val ctx = getApplication<Application>()
        if (!imAutoOn && !notificationListenerGranted()) {
            careNote = "代聊需要「通知使用权」：已为你打开列表，勾选「影子万物」后返回会自动生效"
            pendingResume = { if (notificationListenerGranted() && !imAutoOn) toggleImAuto() }
            openNotificationListenerSettings()
            return
        }
        com.shadow.allthings.chatbridge.ImAutoReply.setEnabled(ctx, !imAutoOn)
        imAutoOn = com.shadow.allthings.chatbridge.ImAutoReply.enabled
        careNote = if (imAutoOn) {
            "代聊已开启：仅生成建议通知，遇转账/红包/验证码自动刹车；全自动发送未开放"
        } else {
            "代聊已关闭"
        }
    }

    /** 系统权限弹窗被拒：直接跳本应用权限页，不让用户自己找。 */
    fun onPermissionDenied(name: String) {
        careNote = "还缺${name}权限，已为你打开发权限页，允许后返回会自动刷新状态"
        openAppDetailsSettings()
    }

    fun toggleFaceWatch(owner: androidx.lifecycle.LifecycleOwner?) {
        if (faceWatchOn) {
            com.shadow.allthings.vision.FaceWatcher.stop()
            faceWatchOn = false
            careNote = "摄像感知已关闭"
            return
        }
        if (owner == null) {
            careNote = "当前界面无法启动摄像头"
            return
        }
        com.shadow.allthings.vision.FaceWatcher.start(getApplication(), owner) { message ->
            careNote = message
        }
        faceWatchOn = true
        careNote = "摄像感知启动中…"
    }

    fun clearCareMemory() {
        com.shadow.allthings.care.CareMemory.clear(getApplication())
        careNote = "关怀记忆已清空"
    }

    // ---------- FFmpeg 向导（选视频 → 裁剪/缩放/抽音 → 导出成片） ----------

    var showFfmpegWizard by mutableStateOf(false)
        private set
    var ffmpegMode by mutableStateOf("trim")
        private set
    var ffmpegInputPath by mutableStateOf("")
        private set
    var ffmpegInputName by mutableStateOf("")
        private set
    var ffmpegStartMs by mutableStateOf("0")
    var ffmpegDurationMs by mutableStateOf("6000")
    var ffmpegWidth by mutableStateOf("1280")
    var ffmpegHeight by mutableStateOf("720")
    var ffmpegResult by mutableStateOf("")
        private set
    var ffmpegOutputPath by mutableStateOf("")
        private set

    fun openFfmpegWizard() {
        refreshFfmpeg()
        showFfmpegWizard = true
        if (ffmpegResult.isBlank()) {
            ffmpegResult = if (ffmpegAvailable) "ffmpeg 已就绪，选视频后即可执行。"
            else "未导入 ffmpeg：可以预览参数，执行时会如实报缺失，不会假装成功。"
        }
    }

    fun closeFfmpegWizard() {
        showFfmpegWizard = false
    }

    fun selectFfmpegMode(mode: String) {
        ffmpegMode = mode
    }

    /** SAF 选视频 → 复制到 filesDir/media/input-<ts>.mp4（复制后 ffmpeg 才能稳定读本地路径）。 */
    fun pickFfmpegInput(uri: Uri) {
        viewModelScope.launch {
            ffmpegResult = "正在把所选视频复制到工作目录…"
            val copied = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val dir = File(getApplication<Application>().filesDir, "media").apply { mkdirs() }
                    val target = File(dir, "input-${System.currentTimeMillis()}.mp4")
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("无法读取所选视频")
                    target
                }
            }
            copied.onSuccess { file ->
                ffmpegInputPath = file.absolutePath
                ffmpegInputName = file.name
                ffmpegOutputPath = ""
                ffmpegResult = "已选入 ${file.name}（%.1f MB）".format(file.length() / 1024.0 / 1024.0)
            }.onFailure {
                ffmpegResult = "选视频失败：${it.message}"
            }
        }
    }

    fun ffmpegModeLabel(): String = when (ffmpegMode) {
        "trim" -> "无损裁剪"
        "scale" -> "缩放转码"
        else -> "抽取音轨"
    }

    /** 真跑 ffmpeg；参数非法与二进制缺失都如实写进 [ffmpegResult]。 */
    fun runFfmpegTask() {
        val input = ffmpegInputPath.takeIf { it.isNotBlank() }?.let { File(it) }
        if (input == null || !input.isFile) {
            ffmpegResult = "请先选择一个视频文件。"
            return
        }
        if (ffmpegBusy) return
        viewModelScope.launch {
            ffmpegBusy = true
            ffmpegResult = "执行中：${ffmpegModeLabel()}…"
            val result = withContext(Dispatchers.IO) {
                val dir = File(getApplication<Application>().filesDir, "media").apply { mkdirs() }
                val stamp = System.currentTimeMillis()
                val channel = com.shadow.allthings.media.FfmpegChannel
                when (ffmpegMode) {
                    "trim" -> {
                        val start = ffmpegStartMs.trim().toLongOrNull() ?: -1L
                        val duration = ffmpegDurationMs.trim().toLongOrNull() ?: -1L
                        if (start < 0 || duration <= 0) {
                            com.shadow.allthings.media.FfmpegChannel.RunResult(
                                false, "起止参数无效：起始 ≥0 毫秒，时长必须 >0 毫秒"
                            )
                        } else {
                            channel.trim(getApplication(), input, start, duration, File(dir, "trim-$stamp.mp4"))
                        }
                    }
                    "scale" -> {
                        val w = ffmpegWidth.trim().toIntOrNull() ?: 0
                        val h = ffmpegHeight.trim().toIntOrNull() ?: 0
                        if (w < 16 || h < 16) {
                            com.shadow.allthings.media.FfmpegChannel.RunResult(
                                false, "宽高无效：需为 ≥16 的整数像素"
                            )
                        } else {
                            channel.scale(getApplication(), input, w, h, File(dir, "scale-$stamp.mp4"))
                        }
                    }
                    else -> channel.extractAudio(getApplication(), input, File(dir, "audio-$stamp.m4a"))
                }
            }
            ffmpegBusy = false
            ffmpegOutputPath = result.output?.absolutePath.orEmpty()
            ffmpegResult = (if (result.ok) "✅ " else "❌ ") + result.detail
            appRuntime.memory.audit("ffmpeg", ffmpegModeLabel(), result.detail.take(180))
        }
    }

    // ---------- 硬件直连：Tailscale / ROS2 ----------

    var tailscaleAvailable by mutableStateOf(false)
        private set
    var tailscaleNote by mutableStateOf("")
        private set
    var ros2Url by mutableStateOf("")
        private set
    var ros2Status by mutableStateOf("未连接")
        private set

    private val fallbackRos2Client = com.shadow.allthings.link.RosbridgeClient()
    private val ros2Client: com.shadow.allthings.link.RosbridgeClient
        get() = if (appRuntime.ready) appRuntime.ros2 ?: fallbackRos2Client else fallbackRos2Client
    private var ros2Listening = false

    override fun refreshTailscale() {
        val state = com.shadow.allthings.link.TailscaleProbe.probe()
        tailscaleAvailable = state.available
        tailscaleNote = state.note
    }

    override fun connectRos2(url: String) {
        ros2Url = url
        if (appRuntime.ready && url.isNotBlank()) appRuntime.settings.ros2Url = url
        val result = ros2Client.connect(url) { text ->
            viewModelScope.launch {
                ros2Status = "收到消息：${text.take(200)}"
            }
        }
        ros2Status = result.getOrElse { it.message ?: "连接失败" }
        if (ros2Listening) {
            // 重连后恢复之前的订阅
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { ros2Client.subscribe("/shadow/heartbeat", "std_msgs/String") }
        }
        appendShadow("🤖 ROS2：$ros2Status")
    }

    override fun subscribeRos2(topic: String, type: String) {
        ros2Client.subscribe(topic, type)
            .onSuccess { ros2Status = it; appendShadow("🤖 $it") }
            .onFailure { ros2Status = "订阅失败：${it.message}"; appendShadow("❌ $ros2Status") }
    }

    override fun publishRos2(topic: String, json: String) {
        val message = com.shadow.allthings.link.RosbridgeClient.parseMessage(json)
        if (message == null) {
            ros2Status = "JSON 解析失败：请填合法对象，例如 {\"data\":\"hi\"}"
            appendShadow("❌ ROS2：$ros2Status")
            return
        }
        ros2Client.publish(topic, message)
            .onSuccess { ros2Status = it; appendShadow("🤖 $it") }
            .onFailure { ros2Status = "下发失败：${it.message}"; appendShadow("❌ $ros2Status") }
    }

    override fun disconnectRos2() {
        ros2Client.disconnect()
        ros2Status = "未连接"
    }

    // ---------- x402 / AP2 计费协商 ----------

    var x402Enabled by mutableStateOf(false)
        private set
    var x402Price by mutableStateOf("0.002")
    var x402Wallet by mutableStateOf("")
    var x402Note by mutableStateOf("")
        private set

    fun refreshX402() {
        x402Enabled = com.shadow.allthings.mcp.McpServer.paywall != null
        x402Note = if (!x402Enabled) {
            "计费墙未开启：MCP 调用免费（仍需 Bearer 令牌鉴权）"
        } else {
            val wall = com.shadow.allthings.mcp.McpServer.paywall!!
            val wallet = if (wall.wallet.isBlank()) "未配置收款钱包（全部调用按未结算返回 402）" else "收款：${wall.wallet}"
            "计费墙已开启 · 单价 ${wall.price} ${"USDC"} · $wallet · 已结算 ${com.shadow.allthings.mcp.McpServer.paidCalls} 次" +
                if (com.shadow.allthings.mcp.McpServer.lastSettlement.isNotBlank())
                    "\n最近校验：${com.shadow.allthings.mcp.McpServer.lastSettlement}" else ""
        }
    }

    fun useX402(enabled: Boolean, price: String, wallet: String) {
        if (!appRuntime.ready) return
        val normalized = com.shadow.allthings.mcp.X402.normalizeAmount(price)
        appRuntime.settings.x402Enabled = enabled
        appRuntime.settings.x402Price = normalized
        if (wallet.isNotBlank() && wallet.trim() != appRuntime.settings.x402Wallet) appRuntime.settings.x402Wallet = wallet.trim()
        val effectiveWallet = wallet.trim().ifBlank { appRuntime.settings.x402Wallet }
        x402Price = normalized
        x402Wallet = effectiveWallet
        com.shadow.allthings.mcp.McpServer.paywall = if (enabled) {
            com.shadow.allthings.mcp.McpServer.Paywall(
                price = normalized,
                wallet = effectiveWallet,
                resource = "mcp://${com.shadow.allthings.mcp.McpServer.port}/tools"
            )
        } else null
        refreshX402()
        appendShadow(
            if (enabled) "💠 x402 计费墙已开启：tools/call 需带 X-PAYMENT 收据（单价 $normalized USDC）"
            else "x402 计费墙已关闭。"
        )
    }

    // ---------- 页面辅助 ----------

    fun switchPage(target: Page) {
        page = target
        if (!appRuntime.ready) return
        if (target == Page.KNOWLEDGE) reloadKb()
        if (target == Page.ARSENAL) refreshArsenal()
        if (target == Page.LINK) devices = appRuntime.devices.all()
    }

    /**
     * 批次 F4：Arsenal 页单一不可变 UiState（投影式契约，状态下流）。
     * 12 个页签的读取状态由 app 侧引擎状态投影为 :feature:arsenal 的只读模型；
     * 页面只读它，输入与切换走 [ArsenalActions]（事件上行）。
     */
    val arsenalUiState: ArsenalUiState by derivedStateOf {
        ArsenalUiState(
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
            hub = com.shadow.feature.arsenal.ArsenalHubUi(
                presetSkills = hub.presetSkills,
                careerCount = hub.careerCount
            )
        )
    }

    /** 事件上行：切换军械库页签。 */
    override fun selectArsenalTab(index: Int) {
        arsenalTab = index
    }

    /** 事件上行：打开全网库条目正文。 */
    fun showDexDetail(entry: DexEntry) {
        dexDetail = entry
    }

    /** 事件上行：关闭全网库条目正文。 */
    override fun clearDexDetail() {
        dexDetail = null
    }

    /** 事件上行：设置挂机最大轮数（开始挂机前调用）。 */
    override fun onGameMaxRoundsChange(value: Int) {
        gameMaxRounds = value
    }

    /** 事件上行：场景计划文本变更 / 恢复示例。 */
    override fun onGamePlanTextChange(value: String) {
        gamePlanText = value
    }

    /** 事件上行：到达即停场景变更。 */
    override fun onGameGoalSceneChange(value: String) {
        gameGoalScene = value
    }

    /** 事件上行：视觉按文字点击的检索词变更。 */
    override fun onVisionQueryChange(value: String) {
        visionQuery = value
    }

    /** 事件上行：工具箱参数变更。 */
    override fun onToolArgChange(value: String) {
        toolArg = value
    }

    /** 事件上行：五客身份选择。 */
    fun selectHatKind(kind: com.shadow.allthings.security.HatKind) {
        hatKind = kind
    }

    /** 事件上行：五客授权目标变更。 */
    override fun onHatTargetChange(value: String) {
        hatTarget = value
    }

    /** 事件上行：五客动作/样本变更。 */
    override fun onHatActionChange(value: String) {
        hatAction = value
    }

    /** 事件上行：五客授权范围说明变更。 */
    override fun onHatScopeNoteChange(value: String) {
        hatScopeNote = value
    }

    /** 事件上行：五客授权有效期变更。 */
    override fun onHatMinutesTextChange(value: String) {
        hatMinutesText = value
    }

    /** 事件上行：五客演练模式开关。 */
    override fun onHatDrillChange(value: Boolean) {
        hatDrill = value
    }

    /** 事件上行：五客书面授权开关。 */
    override fun onHatConsentChange(value: Boolean) {
        hatConsent = value
    }

    // ---------- 批次 F4：:feature:arsenal 契约实现（id / key 回查真实实体） ----------

    override fun runSkill(cardId: Long) {
        skills.firstOrNull { it.id == cardId }?.let { runSkill(it) }
    }

    override fun runTool(toolId: Long) {
        tools.firstOrNull { it.id == toolId }?.let { runTool(it) }
    }

    override fun toggleWorkflow(workflowId: Long, enabled: Boolean) {
        workflows.firstOrNull { it.id == workflowId }?.let { toggleWorkflow(it, enabled) }
    }

    override fun runWorkflowNow(workflowId: Long) {
        workflows.firstOrNull { it.id == workflowId }?.let { runWorkflowNow(it) }
    }

    override fun deleteWorkflow(workflowId: Long) {
        workflows.firstOrNull { it.id == workflowId }?.let { deleteWorkflow(it) }
    }

    override fun restoreGamePlanSample() {
        gamePlanText = DEFAULT_GAME_PLAN
    }

    override fun showDexDetail(entryId: Long) {
        (dexResults.firstOrNull { it.id == entryId } ?: dexDetail?.takeIf { it.id == entryId })?.let { showDexDetail(it) }
    }

    override fun runDexCard(entryId: Long) {
        (dexResults.firstOrNull { it.id == entryId } ?: dexDetail?.takeIf { it.id == entryId })?.let { runDexCard(it) }
    }

    override fun forgeDexCard(entryId: Long) {
        (dexResults.firstOrNull { it.id == entryId } ?: dexDetail?.takeIf { it.id == entryId })?.let { forgeDexCard(it) }
    }

    override fun runIndustryCard(code: String) {
        industryCards.firstOrNull { it.code == code }?.let { runIndustryCard(it) }
    }

    override fun runCareerCard(cardId: Long) {
        careerResults.firstOrNull { it.id == cardId }?.let { runCareerCard(it) }
    }

    override fun askCareerCard(cardId: Long) {
        careerResults.firstOrNull { it.id == cardId }?.let { askCareerCard(it) }
    }

    override fun runShadowTool(toolId: Int) {
        shadowTools.firstOrNull { it.id == toolId }?.let { runShadowTool(it) }
    }

    override fun selectHatKind(key: String) {
        com.shadow.allthings.security.HatKind.entries.firstOrNull { it.key == key }?.let { selectHatKind(it) }
    }

    /**
     * 批次 E：Browser 页单一不可变 UiState（状态下流）。
     * WebView/标签页等视图瞬时状态留在 Compose 层，全局口径与网络状态统一从这里读。
     */
    val browserUiState: BrowserUiState by derivedStateOf {
        val h = hub
        BrowserUiState(
            a11yGranted = h.a11yGranted,
            taskBusy = h.task.busy,
            taskLabel = h.task.label,
            knowledgeTotal = h.knowledgeTotal,
            networkOnline = network.online
        )
    }
}

enum class Page(val label: String, val icon: String) {
    SUBJECT("我的世界", "◉"),
    BROWSER("浏览器", "◧"),
    LINK("适配器", "⇄"),
    KNOWLEDGE("知识库", "▤"),
    ARSENAL("武器库", "✦")
}
