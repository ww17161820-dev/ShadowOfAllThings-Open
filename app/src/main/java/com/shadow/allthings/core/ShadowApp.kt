package com.shadow.allthings.core

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.automation.ActionChainExecutor
import com.shadow.allthings.data.AutomationMemoryRepository
import com.shadow.allthings.data.ChatRepository
import com.shadow.allthings.data.DeviceRepository
import com.shadow.allthings.data.KnowledgeRepository
import com.shadow.allthings.data.ShadowDb
import com.shadow.allthings.data.TaskRepository
import com.shadow.allthings.data.WorkflowRepository
import com.shadow.allthings.dialog.Brain
import com.shadow.allthings.dialog.LocalBrain
import com.shadow.allthings.dialog.ModelBrain
import com.shadow.allthings.dialog.NetworkSentinel
import com.shadow.allthings.dialog.VoiceIo
import com.shadow.allthings.link.LinkAdapter
import com.shadow.allthings.living.CompanionHttp
import com.shadow.allthings.living.FunctionalConnector
import com.shadow.allthings.living.WorldAccess
import com.shadow.allthings.living.WorldNodeKind
import com.shadow.allthings.living.WorldNodeStatus
import com.shadow.allthings.script.ScriptSandbox
import com.shadow.allthings.skill.SkillMiner
import com.shadow.allthings.swarm.ResourceGuard
import com.shadow.allthings.swarm.SwarmCoordinator
import com.shadow.allthings.swarm.TaskPlanner
import com.shadow.allthings.workflow.AlarmScheduler
import com.shadow.allthings.workflow.WorkflowEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class ShadowApp : Application(), androidx.work.Configuration.Provider {

    /**
     * v5.2.1：清单里移除了 androidx.startup 的 InitializationProvider（避免主线程提前加载
     * SQLCipher/Chaquopy 导致点开秒退），WorkManager 因此改为「按需初始化」。
     * 实现 Configuration.Provider 后，WorkManager.getInstance() 会走这里拿配置，
     * 定时工作流与新闻 24h 焚毁清扫恢复可靠调度，不会再抛「WorkManager is not initialized」。
     */
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder()
            .setMinimumLoggingLevel(Log.WARN)
            .build()

    /**
     * 比 onCreate 更早：先把崩溃兜底挂上，再让任何库有机会初始化。
     * 这里不碰数据库 / Keystore / Python / OpenCV / 语音引擎。
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { installCrashRecorder(base.applicationContext ?: base) }
    }

    override fun onCreate() {
        super.onCreate()
        // 只做通知渠道这种"失败也无所谓"的事；核心装配全部交给首帧之后的 LaunchedEffect。
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { createChannels(this) }
        // 端侧推理内存调度（llama.cpp / PocketPal AI 思路）：通用内存压力感知，大脑轻量常驻、告急降载
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.runtime.ModelMemoryGovernor.attach(this@ShadowApp)
        }
        // 国内 + 国际（联合国体系）官方分类锚点索引，只读镜像查询，失败静默降级
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.data.AuthorityAnchorIndex.attach(this@ShadowApp)
        }
        // 5.6.0 架构契约自检：分层、单向数据流、开源对标、丝滑预算、自动化闭环与能力注册表完整性。
        // 纯内存校验不碰磁盘，失败只记录不阻断启动，符合优雅降级原则（对标 OpenClaw 不阻塞主链路）。
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            val issues = com.shadow.allthings.core.AppArchitecture.verify() +
                com.shadow.allthings.core.AutomationArchitecture.verify() +
                com.shadow.allthings.core.SmoothRuntime.verify() +
                com.shadow.allthings.core.LiveWiringContract.verify() +
                com.shadow.allthings.voice.VoiceStreamBridge.verify()
            if (issues.isNotEmpty()) Log.w("ShadowApp", "架构契约自检异常: ${issues.joinToString("; ")}")
        }
        // v5.2 崩溃护盾：先落好目录，后续任何未捕获异常都能写进 last_crash.json
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.core.CrashShield.configure(filesDir)
        }
        // v5.2.1：WorkManager 按需初始化（清单已移除 androidx.startup，避免主线程提前加载重库）。
        // 这里在重算力池先点火一次，定时工作流与新闻 24h 焚毁清扫不再抛「未初始化」。
        kotlinx.coroutines.CoroutineScope(SupervisorJob() + com.shadow.allthings.core.HeavyWork.dispatcher).launch {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                androidx.work.WorkManager.getInstance(this@ShadowApp)
            }.onFailure { Log.w("ShadowApp", "WorkManager 初始化失败", it) }
        }
        // 专属大脑权重已作为未压缩资产封在 APK 内，首条对话按 fd 零拷贝 mmap 直接加载；
        // 不再在首启后台复制 0.8GB 到私有目录（避免双份存储与首启 IO）。
        if (com.shadow.allthings.core.CrashShield.isSafeMode()) {
            kotlinx.coroutines.CoroutineScope(SupervisorJob() + com.shadow.allthings.core.HeavyWork.dispatcher).launch {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.omni.IncidentResponse.report(
                        kind = com.shadow.allthings.omni.IncidentKind.CRASH,
                        title = "启动进入安全模式",
                        detail = com.shadow.allthings.core.CrashShield.summary().summary().take(300),
                        source = "crash-shield"
                    )
                }
            }
        }
    }

    /** 系统内存压力回调：分档释放画面缓存与推理内存，优先保前台。 */
    override fun onTrimMemory(level: Int) {        super.onTrimMemory(level)
        when {
            level >= TRIM_MEMORY_COMPLETE || level == TRIM_MEMORY_RUNNING_CRITICAL -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.omni.EnergyGovernor.observeMemoryPressure(2)
                }
                // 8 GB 保护：濒危时直接释放原生推理会话（KV cache + 临时缓冲 + 权重 mmap）
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.dialog.NativeBrainKernel.releaseSession()
                }
                com.shadow.allthings.swarm.MemorySentinel.trim(this, aggressive = true, reason = "系统内存濒危")
            }
            level >= TRIM_MEMORY_MODERATE || level == TRIM_MEMORY_RUNNING_LOW -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.omni.EnergyGovernor.observeMemoryPressure(1)
                }
                com.shadow.allthings.swarm.MemorySentinel.trim(this, aggressive = false, reason = "系统内存紧张")
            }
            level == TRIM_MEMORY_UI_HIDDEN -> {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.omni.EnergyGovernor.observeMemoryPressure(0)
                }
                // 切后台即回收原生推理会话：权重 mmap 与 KV cache 不常驻，回来再按需重开
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    com.shadow.allthings.dialog.NativeBrainKernel.releaseSession()
                }
                com.shadow.allthings.swarm.MemorySentinel.trim(this, aggressive = false, reason = "界面退到后台")
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.omni.EnergyGovernor.observeMemoryPressure(2)
        }
        com.shadow.allthings.swarm.MemorySentinel.trim(this, aggressive = true, reason = "系统低内存")
    }

    /** 崩溃先落盘再拉起诊断页，最后交回系统默认处理。捕获 Throwable，含 Error 级原生崩溃。 */
    private fun installCrashRecorder(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                val sw = java.io.StringWriter()
                throwable.printStackTrace(java.io.PrintWriter(sw))
                val stack = "线程：${thread.name}\n时间：${java.util.Date()}\n\n${sw}"
                context.getSharedPreferences(com.shadow.allthings.ui.CrashActivity.PREFS, Context.MODE_PRIVATE)
                    .edit().putString(com.shadow.allthings.ui.CrashActivity.KEY_LAST, stack).apply()
                com.shadow.allthings.ui.CrashActivity.launch(context, stack)
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                com.shadow.allthings.diagnostics.DiagnosticsExporter
                    .recordCrash(context, thread, throwable)
            }
            // v5.2：崩溃先落 last_crash.json，重启后 60 秒内二次崩溃自动进安全模式
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                com.shadow.allthings.core.CrashShield.configure(context.filesDir)
                com.shadow.allthings.core.CrashShield.record(
                    thread = thread.name,
                    error = throwable.javaClass.name,
                    detail = throwable.message ?: ""
                )
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                com.shadow.allthings.omni.IncidentResponse.report(
                    kind = com.shadow.allthings.omni.IncidentKind.CRASH,
                    title = "未捕获异常：${throwable.javaClass.simpleName}",
                    detail = (throwable.message ?: "").take(300),
                    source = "crash-handler"
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val scheduler = NotificationChannel(
            CHANNEL_SCHEDULER,
            "影子定时与挂机",
            NotificationManager.IMPORTANCE_LOW
        ).apply { description = "定时工作流与后台自动化任务" }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "影子提醒",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = "工作流执行结果与重要事件" }
        manager.createNotificationChannels(listOf(scheduler, alerts))
    }

    companion object {
        const val CHANNEL_SCHEDULER = "shadow_scheduler"
        const val CHANNEL_ALERTS = "shadow_alerts"
    }
}

/**
 * 单例装配图。启动阶段同步建立加密库与七大知识库索引，
 * 其余子系统惰性协作，避免启动链过长。
 */
object AppGraph {

    /** 批次 F3：启动装配时注入的运行时，供对象内部方法构造已迁出的可注入组件。 */
    @Volatile
    private var bootRuntime: ShadowRuntime? = null

    lateinit var appContext: Context
        private set
    lateinit var vault: KeystoreVault
    lateinit var settings: SettingsStore
    lateinit var db: ShadowDb
    lateinit var knowledge: KnowledgeRepository
    lateinit var memory: AutomationMemoryRepository
    lateinit var memoryFlow: com.shadow.allthings.memory.MemoryFlow
    /** v5.2 P2：三级记忆进化中心（知识永久去重合并 / 习惯加密可删 / 新闻 24h 焚毁）。 */
    lateinit var memoryEvolution: com.shadow.allthings.memory.MemoryEvolutionCenter
    /** v5.2 P1：单入口唯一总指挥——界面、语音、通知、外部设备只准走它。 */
    lateinit var orchestrator: com.shadow.allthings.omni.ShadowOrchestrator
    lateinit var tasks: TaskRepository
    lateinit var workflows: WorkflowRepository
    lateinit var chats: ChatRepository
    lateinit var devices: DeviceRepository
    lateinit var network: NetworkSentinel
    lateinit var miner: SkillMiner
    lateinit var sandbox: ScriptSandbox
    lateinit var chain: ActionChainExecutor
    /** 唯一大脑入口：模型可用时由 [ModelBrain] 接管，否则回落 [localBrain]。 */
    lateinit var brain: Brain
    /** 本机 .gguf 一键加载后的运行时覆盖：设置页装配成功即热切换到用户所选权重。 */
    @Volatile var localGgufOverride: com.shadow.allthings.dialog.NativeBrainRuntime? = null
    /** ToolCall 工具挂载总线依赖：593,775 知识 / 24,584 专家 / 官方 SOP / 终端 / UI 真实引擎。 */
    @Volatile var toolCallDeps: com.shadow.allthings.omni.ShadowToolDeps? = null
    /** 纯规则/知识库兜底大脑，永远可用。 */
    lateinit var localBrain: LocalBrain
    /** 外置权重安装器：只允许下载白名单内且固定 SHA-256 的权重。 */
    lateinit var modelInstaller: com.shadow.allthings.model.ModelInstaller
    lateinit var planner: TaskPlanner
    lateinit var guard: ResourceGuard
    lateinit var swarm: SwarmCoordinator
    lateinit var swarmDag: com.shadow.allthings.swarm.SwarmDagRunner
    // BLE / USB / MQTT 桥：构造失败不影响启动，故用可空字段而非 lateinit
    var ble: com.shadow.allthings.link.BleBridge? = null
    var usb: com.shadow.allthings.link.UsbBridge? = null
    var mqtt: com.shadow.allthings.link.MqttBridge? = null
    var grab: com.shadow.allthings.grab.MediaGrabber? = null
    var a2a: com.shadow.allthings.a2a.A2aServer? = null
    lateinit var engine: WorkflowEngine
    lateinit var link: LinkAdapter
    lateinit var alarms: AlarmScheduler
    lateinit var voice: VoiceIo
    lateinit var asr: com.shadow.allthings.speech.NativeChineseAsrEngine
    lateinit var ha: com.shadow.allthings.link.HomeAssistantClient
    lateinit var haSocket: com.shadow.allthings.link.HaWebSocket
    lateinit var mdns: com.shadow.allthings.link.MdnsDiscovery
    lateinit var templates: com.shadow.allthings.vision.TemplateStore
    lateinit var diagnostics: com.shadow.allthings.diagnostics.DiagnosticsExporter
    lateinit var dex: com.shadow.allthings.data.SkillDex
    lateinit var chatbook: com.shadow.allthings.data.ChatbookRepository
    lateinit var careers: com.shadow.allthings.data.CareerCardRepository
    lateinit var crossAppMemory: com.shadow.allthings.memory.CrossAppMemoryGraph
    lateinit var tournament: com.shadow.allthings.skill.SkillTournament
    lateinit var world: com.shadow.allthings.world.UiWorldModel
    lateinit var searchRouter: com.shadow.allthings.search.SearchRouter
    lateinit var promotion: com.shadow.allthings.knowledge.KnowledgePromotion
    // v2.3.0 全能博士 · 四层记忆 / 自进化模板 / MCP 终端总线 / 自主网页研究
    lateinit var lifeMemory: com.shadow.allthings.life.LifeMemoryStore
    lateinit var skillTemplates: com.shadow.allthings.runtime.SkillTemplateStore
    lateinit var deviceTemplates: com.shadow.allthings.runtime.DeviceTemplateStore
    lateinit var runtimeAdapters: com.shadow.allthings.runtime.RuntimeAdapterRegistry
    lateinit var terminalHub: com.shadow.allthings.terminal.GlobalOsTerminalHub
    lateinit var webResearch: com.shadow.allthings.research.WebResearchOrchestrator
    // v3.0.0 一个数字生命主体 + 世界连接层/世界身体图
    lateinit var living: com.shadow.allthings.living.WorldLivingOs
    lateinit var soulStore: com.shadow.allthings.living.LivingSoulStore
    // v5.0.0 统一生命内核 / 分层因果索引 / 本地代码匠 / 无权重训练闭环
    lateinit var lifeKernel: com.shadow.allthings.living.DoctorLifeKernel
    lateinit var digitalHuman: com.shadow.allthings.digital.DigitalHumanAssembler
    lateinit var naturalVoice: com.shadow.allthings.voice.NaturalVoiceModule
    lateinit var causalGraph: com.shadow.allthings.graph.CausalKnowledgeGraph
    lateinit var syncMerge: com.shadow.allthings.omni.LocalSyncMerge
    lateinit var codeSmith: com.shadow.allthings.codegen.LocalCodeSmith
    lateinit var trainingLoop: com.shadow.allthings.training.WeightlessTrainingLoop
    lateinit var autobiographyStore: com.shadow.allthings.life.autobiography.AutobiographyStore
    lateinit var autobiography: com.shadow.allthings.life.autobiography.AutobiographyEngine
    // v3.1.1 运行期热更新配置 + 手机端临时加密调试通道
    lateinit var liveConfig: com.shadow.allthings.debug.LiveRuntimeConfig
    lateinit var debugBridge: com.shadow.allthings.debug.EphemeralRemoteDebugBridge
    var ros2: com.shadow.allthings.link.RosbridgeClient? = null
    var btHid: com.shadow.allthings.link.BluetoothHidController? = null
    var lanShare: com.shadow.allthings.link.LanQuickShareHub? = null
    /** 第 31 卡：界面控件拓扑结构记忆（加密库 + 内存热缓存）。 */
    var uiMemory: com.shadow.allthings.memory.UiStructureMemory? = null

    fun appContextOrNull(): Context? = if (::appContext.isInitialized) appContext else null

    /** 任一子系统把事件写入同一灵魂时间线；未初始化时静默忽略。 */
    private fun recordSoul(
        organ: com.shadow.allthings.living.WorldOrgan?,
        kind: String,
        summary: String,
        source: String = "system",
        payload: Map<String, String> = emptyMap()
    ) {
        if (!::living.isInitialized) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AppGraph") {
            living.soul.record(organ, kind, summary, source = source, payload = payload)
        }
    }

    /** 按设置构建多引擎搜索路由：默认零配置（WebView + 权威源 + HTML 兜底）。 */
    private fun buildSearchRouter(): com.shadow.allthings.search.SearchRouter {
        val web = com.shadow.allthings.search.WebViewSearchProvider(appContext)
        return com.shadow.allthings.search.SearchRouter(
            com.shadow.allthings.search.SearchRouter.defaultProviders(
                searxngUrl = settings.searchSearxngUrl,
                braveKey = settings.searchBraveKey,
                tavilyKey = settings.searchTavilyKey,
                serperKey = settings.searchSerperKey,
                googleKey = settings.searchGoogleKey,
                googleCx = settings.searchGoogleCx,
                webViewProvider = web
            )
        )
    }

    /**
     * v5.0.0 P2：全库分层因果索引子图。
     * 启动只常驻 118 学科层；查询命中不足时按需只编译最相关的少量知识/职业/技能/对话百科记录，
     * 既不把 588k+420k 全量塞进内存，也让议会拿到真实分层因果证据。
     */
    fun causalSubgraphFor(query: String): com.shadow.allthings.graph.CausalSubgraph? {
        val q = query.trim()
        if (q.isBlank() || !::causalGraph.isInitialized) return null
        val g = causalGraph
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            var sub = g.subgraph(q, maxNodes = 10, maxEdges = 16)
            if (sub.nodes.size < 4) {
                val key = q.take(40)
                if (::knowledge.isInitialized) {
                    g.compile(com.shadow.allthings.graph.CausalGraphCompiler.fromKnowledge(knowledge.search(key, limit = 5)))
                }
                if (::careers.isInitialized) {
                    g.compile(com.shadow.allthings.graph.CausalGraphCompiler.fromCareers(careers.search(key, limit = 5)))
                }
                if (::dex.isInitialized) {
                    g.compile(com.shadow.allthings.graph.CausalGraphCompiler.fromSkills(dex.search(key, limit = 5)))
                }
                if (::chatbook.isInitialized) {
                    g.compile(chatbook.ask(key, limit = 3).map { (title, content) ->
                        com.shadow.allthings.graph.CausalRecord(
                            layer = com.shadow.allthings.graph.CausalLayer.ENCYCLOPEDIA,
                            title = title.take(80),
                            tags = emptyList(),
                            content = content.take(1500),
                            source = "chatbook"
                        )
                    })
                }
                sub = g.subgraph(q, maxNodes = 10, maxEdges = 16)
            }
            sub
        }.getOrNull()
    }

    /** 设置页保存搜索配置后热重建路由（无需重启应用）。 */
    fun reloadSearchRouter() {
        if (!ready) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            searchRouter = buildSearchRouter()
        }
    }

    /**
     * v3.0.1 真实世界连接器注册：把已有 HA / MQTT / rosbridge / 蓝牙 HID / 局域网伴随端接进 WorldMesh。
     * 未配置或不可达时 probe 如实为 OFFLINE，observe/invoke 返回 Unavailable，绝不假装已连接。
     */
    private fun registerRealWorldConnectors() {
        val ok = WorldNodeStatus.ONLINE
        val offline = WorldNodeStatus.OFFLINE
        // Home Assistant
        living.replaceConnector(FunctionalConnector(
            id = "home.ha", name = "Home Assistant 智能家居", kind = WorldNodeKind.HOME,
            accesses = setOf(WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.CONTROL),
            endpointProvider = { ha.baseUrl() },
            probeHook = {
                if (!ha.configured()) offline
                else if (kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(3500L) { ha.ping() } } != null) ok else offline
            },
            detailHook = {
                if (!ha.configured()) "未配置 Home Assistant 地址或令牌"
                else "REST ${ha.baseUrl()}（已配置，探活以实时请求为准）"
            },
            observeHook = {
                val list = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(4500L) { ha.states() } }.orEmpty()
                if (list.isEmpty()) null else list.take(20).joinToString("；") { "${it.name}=${it.readableState}" }
            },
            invokeHook = { action, params, _ ->
                kotlinx.coroutines.runBlocking {
                    when (action) {
                        "toggle" -> {
                            val id = params["entity_id"].orEmpty()
                            val entity = ha.states().firstOrNull { it.entityId == id }
                                ?: return@runBlocking "实体不存在：$id"
                            ha.toggle(entity)?.let { "失败：$it" } ?: "已切换 ${entity.name}"
                        }
                        "call_service" -> {
                            val err = ha.callService(
                                params["domain"].orEmpty(), params["service"].orEmpty(), params["entity_id"].orEmpty()
                            )
                            err?.let { "失败：$it" } ?: "已调用 ${params["domain"]}.${params["service"]}"
                        }
                        else -> null
                    }
                }
            }
        ))
        // MQTT
        living.replaceConnector(FunctionalConnector(
            id = "home.mqtt", name = "MQTT 网关", kind = WorldNodeKind.HOME,
            accesses = setOf(WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.CONTROL),
            endpointProvider = { mqtt?.let { if (it.connected) "mqtt://已连接" else "" } ?: "" },
            probeHook = { if (mqtt?.connected == true) ok else offline },
            detailHook = { mqtt?.state() ?: "MQTT 未连接" },
            observeHook = {
                val bridge = mqtt
                if (bridge?.connected != true) null
                else "MQTT 已连接；最近消息：" + bridge.messages(5).joinToString("｜").ifBlank { "暂无" }
            },
            invokeHook = { action, params, _ ->
                val bridge = mqtt
                if (bridge?.connected != true) null
                else when (action) {
                    "publish" -> {
                        val topic = params["topic"].orEmpty().trim()
                        if (topic.isBlank()) null else bridge.publish(topic, params["payload"].orEmpty())
                    }
                    "subscribe" -> params["topic"]?.takeIf { it.isNotBlank() }?.let { bridge.subscribe(it) }
                    else -> null
                }
            }
        ))
        // ROS2 rosbridge
        living.replaceConnector(FunctionalConnector(
            id = "robot.ros2", name = "ROS2 rosbridge 机器人", kind = WorldNodeKind.ROBOT,
            accesses = setOf(WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.CONTROL),
            endpointProvider = { settings.ros2Url },
            probeHook = {
                val c = ros2
                if (c != null && c.connected) ok else offline
            },
            detailHook = {
                val c = ros2
                if (settings.ros2Url.isBlank()) "未配置 rosbridge 地址（ws://host:9090）"
                else "rosbridge ${settings.ros2Url} · ${c?.status ?: "未连接"}"
            },
            observeHook = {
                val c = ros2
                if (c == null || !c.connected) null
                else "rosbridge 已连接 ${settings.ros2Url}；最近消息=${c.lastMessage.take(200).ifBlank { "暂无" }}"
            },
            invokeHook = { action, params, _ ->
                val c = ros2
                if (c == null || !c.connected) null
                else when (action) {
                    "publish" -> {
                        val topic = params["topic"].orEmpty().trim()
                        val msg = com.shadow.allthings.link.RosbridgeClient.parseMessage(params["json"].orEmpty())
                        if (topic.isBlank() || msg == null) null
                        else c.publish(topic, msg).fold({ it }, { "失败：${it.message}" })
                    }
                    "subscribe" -> {
                        val topic = params["topic"].orEmpty().trim()
                        if (topic.isBlank()) null
                        else c.subscribe(topic, params["type"].orEmpty()).fold({ it }, { "失败：${it.message}" })
                    }
                    else -> null
                }
            }
        ))
        // 蓝牙 HID 无线键鼠
        living.replaceConnector(FunctionalConnector(
            id = "phone.btHid", name = "蓝牙 HID 无线键鼠", kind = WorldNodeKind.PHONE,
            accesses = setOf(WorldAccess.ACT, WorldAccess.CONTROL),
            endpointProvider = { "bluetooth://hid" },
            probeHook = {
                val c = btHid
                if (c != null && runCatching { c.isSupported() }.getOrDefault(false)) ok else offline
            },
            detailHook = {
                val c = btHid
                when {
                    c == null -> "蓝牙 HID 未初始化"
                    !runCatching { c.isSupported() }.getOrDefault(false) -> "设备不支持蓝牙 HID 外设模式或未授权"
                    else -> "蓝牙 HID 能力就绪；需系统配对目标设备后发送键鼠报告"
                }
            },
            invokeHook = { action, params, _ ->
                val c = btHid
                if (c == null) null
                else when (action) {
                    "text" -> {
                        val text = params["text"].orEmpty()
                        if (text.isBlank()) null else "已发送 ${c.sendKeyboardText(text)} 个按键报告"
                    }
                    "mouse" -> {
                        val dx = params["dx"]?.toIntOrNull() ?: 0
                        val dy = params["dy"]?.toIntOrNull() ?: 0
                        if (c.sendMouse(dx, dy)) "已发送鼠标移动 ($dx,$dy)" else null
                    }
                    else -> null
                }
            }
        ))
        // 局域网桌面伴随端
        living.replaceConnector(FunctionalConnector(
            id = "companion.desktop", name = "桌面电脑伴随端", kind = WorldNodeKind.DESKTOP,
            accesses = setOf(WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.CONTROL, WorldAccess.SPEAK, WorldAccess.LISTEN),
            endpointProvider = { settings.desktopCompanionUrl },
            probeHook = {
                val u = settings.desktopCompanionUrl
                if (u.isBlank()) offline
                else if (CompanionHttp.health(u) != null) ok else offline
            },
            detailHook = {
                val u = settings.desktopCompanionUrl
                if (u.isBlank()) "未配置桌面伴随端地址（需要 /health /observe /act 协议）"
                else if (CompanionHttp.health(u) != null) "已连接 $u" else "桌面伴随端不可达：$u"
            },
            observeHook = { settings.desktopCompanionUrl.takeIf { it.isNotBlank() }?.let { CompanionHttp.observe(it) } },
            invokeHook = { action, params, _ ->
                settings.desktopCompanionUrl.takeIf { it.isNotBlank() }?.let { CompanionHttp.act(it, action, params) }
            }
        ))
        // 局域网摄像头伴随端
        living.replaceConnector(FunctionalConnector(
            id = "camera.rtsp", name = "局域网/监控摄像头", kind = WorldNodeKind.CAMERA,
            accesses = setOf(WorldAccess.OBSERVE),
            endpointProvider = { settings.cameraCompanionUrl },
            probeHook = {
                val u = settings.cameraCompanionUrl
                if (u.isBlank()) offline
                else if (CompanionHttp.health(u) != null) ok else offline
            },
            detailHook = {
                val u = settings.cameraCompanionUrl
                if (u.isBlank()) "未配置摄像头伴随端地址（RTSP/ONVIF 经伴随网关转 HTTP 观测）"
                else if (CompanionHttp.health(u) != null) "已连接 $u" else "摄像头伴随端不可达：$u"
            },
            observeHook = { settings.cameraCompanionUrl.takeIf { it.isNotBlank() }?.let { CompanionHttp.observe(it) } },
            invokeHook = { _, _, _ -> null }
        ))
    }

    /** A2A 真实执行接线：SymbolicPlanner → ActionChainExecutor（任务级验真/回滚）；高危仍由 A2aServer 回本机确认。 */
    private suspend fun handleA2aTask(text: String, locallyApproved: Boolean): String {
        val plan = com.shadow.allthings.planner.SymbolicPlanner.plan(
            text,
            apps = world.apps().map { com.shadow.allthings.planner.SymbolicPlanner.AppRef(it.packageName, it.label) },
            snapshot = com.shadow.allthings.automation.AccessibilityBridge.snapshot(),
            world = world
        )
        plan.answer?.let { return it }
        plan.needsClarification?.let { return "需要澄清：$it" }
        if (plan.steps.isEmpty()) return runAutonomous(text)
        // 远程 confirm=true 无效；只有 A2A 在上一阶段拿到本机高危确认后 locallyApproved 才为 true
        val result = chain.execute(text, plan.steps, confirmed = locallyApproved, postcondition = plan.postcondition)
        if (!result.ok) return "执行未完成：${result.detail}"
        // 真机实操验真晋升：走通后记录候选知识并标记 local_practice
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            val c = promotion.addCandidate(text, "执行成功：${result.detail}", engine = "A2A+ActionChain")
            promotion.promoteByPractice(c.id, result.detail.take(80), plan.postcondition?.description ?: "执行成功")
        }
        return "已执行：${plan.subtasks.joinToString(" → ")}；${result.detail}"
    }

    /**
     * Observe → Plan → Act → Verify → Replan 闭环（2.0.1）：
     * 符号规划无步骤时按最新快照重新规划，最多 3 轮；失败逆序补偿回滚。
     */
    suspend fun runAutonomous(goal: String): String {
        var postcondition: com.shadow.allthings.planner.SymbolicPlanner.Postcondition? = null
        val hooks = object : com.shadow.allthings.runtime.AutonomousLoop.Hooks {
            override suspend fun observe(): com.shadow.allthings.runtime.AutonomousLoop.Observation? =
                com.shadow.allthings.automation.AccessibilityBridge.snapshot()?.let {
                    com.shadow.allthings.runtime.AutonomousLoop.Observation(it.fingerprint, it.packageName)
                }

            override suspend fun plan(
                goal: String,
                observation: com.shadow.allthings.runtime.AutonomousLoop.Observation?,
                attempt: Int
            ): com.shadow.allthings.runtime.AutonomousLoop.Plan {
                val snapshot = com.shadow.allthings.automation.AccessibilityBridge.snapshot()
                val p = com.shadow.allthings.planner.SymbolicPlanner.plan(
                    goal,
                    apps = world.apps().map { com.shadow.allthings.planner.SymbolicPlanner.AppRef(it.packageName, it.label) },
                    snapshot = snapshot,
                    world = world
                )
                postcondition = p.postcondition
                return com.shadow.allthings.runtime.AutonomousLoop.Plan(
                    steps = p.steps,
                    done = p.answer != null,
                    answer = p.answer.orEmpty(),
                    note = p.needsClarification.orEmpty()
                )
            }

            override suspend fun act(step: com.shadow.allthings.data.ActionStep): com.shadow.allthings.data.ActionResult =
                com.shadow.allthings.automation.AccessibilityBridge.perform(step)

            override suspend fun verify(
                goal: String,
                observation: com.shadow.allthings.runtime.AutonomousLoop.Observation?
            ): Boolean {
                val snapshot = com.shadow.allthings.automation.AccessibilityBridge.snapshot()
                return postcondition?.verify(snapshot) ?: (snapshot != null)
            }

            override fun compensate(step: com.shadow.allthings.data.ActionStep): com.shadow.allthings.data.ActionStep? =
                when (step.type) {
                    com.shadow.allthings.data.ActionType.OPEN_APP ->
                        com.shadow.allthings.data.ActionStep(com.shadow.allthings.data.ActionType.HOME)
                    com.shadow.allthings.data.ActionType.TAP_TEXT,
                    com.shadow.allthings.data.ActionType.TAP_POINT,
                    com.shadow.allthings.data.ActionType.TAP_VISION_TEXT,
                    com.shadow.allthings.data.ActionType.TAP_TEMPLATE ->
                        com.shadow.allthings.data.ActionStep(com.shadow.allthings.data.ActionType.BACK)
                    else -> null
                }
        }
        val outcome = com.shadow.allthings.runtime.AutonomousLoop.run(goal, hooks, maxAttempts = 3)
        val head = if (outcome.ok) "已达成" else "未达成"
        return "自主闭环[$head · ${outcome.attempts} 轮] ${outcome.log.joinToString(" | ").take(400)}" +
            if (outcome.compensation.isEmpty()) "" else "｜补偿：${outcome.compensation.joinToString("；").take(200)}"
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 后台点火是否完成：知识库索引、预置技能包、全量技能库导入。 */
    val warmupDone = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** 全量技能库导入进度（0f~1f），供武器库顶部进度条展示。 */
    val dexProgress = kotlinx.coroutines.flow.MutableStateFlow(0f)

    /** OECD 七大知识库语料包预载进度（0f~1f）：主界面亮出后在 IO 线程分批灌库。 */
    val kbProgress = kotlinx.coroutines.flow.MutableStateFlow(0f)

    /** 已同化条数 / 目标总条数（分卷灌库时实时上报）。 */
    val kbLoaded = kotlinx.coroutines.flow.MutableStateFlow(0)
    val kbTargetTotal = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** 灌库失败原因：非空时主界面必须显示，绝不静默吞掉。 */
    val kbError = kotlinx.coroutines.flow.MutableStateFlow("")

    @Volatile
    var ready: Boolean = false
        private set

    /**
     * v5.2.1：lateinit 子系统「是否真的装配完成」的只读判定。
     * 无障碍服务可能在首帧装配完成前就被系统拉起，任何 `AppGraph.xxx`（含 `?.`）都会抛
     * UninitializedPropertyAccessException，vivo/小米上表现为「无障碍服务出现故障」。
     * 后台回调一律先看 ready + 对应 Ready 再访问。
     */
    val worldReady: Boolean get() = this::world.isInitialized
    val uiMemoryReady: Boolean get() = uiMemory != null
    val guardReady: Boolean get() = this::guard.isInitialized
    val livingReady: Boolean get() = this::living.isInitialized
    val voiceReady: Boolean get() = this::voice.isInitialized
    val asrReady: Boolean get() = this::asr.isInitialized
    val templatesReady: Boolean get() = this::templates.isInitialized
    val knowledgeReady: Boolean get() = this::knowledge.isInitialized
    val memoryReady: Boolean get() = this::memory.isInitialized
    val memoryEvolutionReady: Boolean get() = this::memoryEvolution.isInitialized
    val dexReady: Boolean get() = this::dex.isInitialized
    val careersReady: Boolean get() = this::careers.isInitialized
    val chatbookReady: Boolean get() = this::chatbook.isInitialized
    val sandboxReady: Boolean get() = this::sandbox.isInitialized
    val networkReady: Boolean get() = this::network.isInitialized
    val brainReady: Boolean get() = this::brain.isInitialized
    val soulStoreReady: Boolean get() = this::soulStore.isInitialized

    /** 启动期各模块的失败记录；供启动页与诊断包展示，不让单个库拖垮全app。 */
    val bootErrors = java.util.Collections.synchronizedList(ArrayList<String>())

    /** 逐个模块隔离初始化：任何一个抛 Throwable（含 UnsatisfiedLinkError）都只记录，不击穿启动。 */
    private inline fun step(name: String, block: () -> Unit): Boolean =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { block() }.onFailure {
            val cause = it.cause
            bootErrors.add(
                "$name: ${it.javaClass.simpleName}: ${it.message}" +
                    (cause?.let { c -> " (cause=${c.javaClass.simpleName}: ${c.message})" } ?: "")
            )
            Log.e("AppGraph", "模块初始化失败 → $name", it as? Throwable)
        }.isSuccess

    @Synchronized
    fun init(context: Context, runtime: ShadowRuntime) {
        if (ready) return
        bootRuntime = runtime
        appContext = context.applicationContext
        // 批次 F3：硬件桥工具门面注入运行时（懒构造的 USB/BLE/MQTT/HID 桥回写 runtime）
        com.shadow.allthings.link.HardwareToolBridge.attach(runtime)
        // 批次 F3：视觉引擎注入运行时（VLM / YOLO / 模板库 / 未知图标进化落盘）
        com.shadow.allthings.vision.VisionHub.attach(runtime)
        // 批次 F3：全学科总引擎与符号内核注入运行时（仅资产读取，JVM 单测未注入时回落本地文件）
        com.shadow.allthings.lab.UniversalDisciplineEngine.attach(runtime)
        com.shadow.allthings.cas.CasEngine.attach(runtime)
        // 批次 F3：无障碍桥的界面结构记忆查找改为注入查找器（就绪判定在装配层收口）
        com.shadow.allthings.automation.AccessibilityBridge.uiMemoryProvider = {
            if (ready && uiMemoryReady) uiMemory else null
        }
        CapabilityGuard.attach(appContext)
        // 批次 F4：core:data 版本号信号（SystemMirror 标记校验用），必须在任何数据层调用前注入
        com.shadow.allthings.data.DataEnv.versionCode = com.shadow.allthings.BuildConfig.VERSION_CODE
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            UpgradeMaintenance.maybeRun(appContext)
        }.onFailure { Log.w("AppGraph", "升级维护失败", it) }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { com.shadow.allthings.runtime.EventDispatcher.start(scope) }

        // 核心三步必须成立：密钥库 → 设置 → 加密库。失败就不再往下走，交给启动页展示原因。
        val vaultOk = step("KeystoreVault") { vault = KeystoreVault(appContext) }
        val settingsOk = vaultOk && step("SettingsStore") { settings = SettingsStore(appContext, vault) }
        var dbOk = settingsOk && step("ShadowDb") { db = ShadowDb(appContext, vault.dbPassphrase()) }
        // P1-4 免疫自愈兜底：Keystore 失效导致首轮仍打不开时，重置口令后再重建一次加密库
        if (!dbOk && settingsOk) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                bootErrors.add("ShadowDb: 首次打开失败，触发免疫自愈重建")
                vault.resetDbPassphrase()
            }
            dbOk = step("ShadowDb") { db = ShadowDb(appContext, vault.dbPassphrase()) }
        }
        val coreOk = vaultOk && settingsOk && dbOk
        if (!coreOk) {
            Log.e("AppGraph", "核心存储不可用，启动降级：$bootErrors")
            return
        }

        step("LiveRuntimeConfig") {
            liveConfig = com.shadow.allthings.debug.LiveRuntimeConfig(
                java.io.File(appContext.filesDir, "living/live_runtime_config.properties")
            )
            com.shadow.allthings.debug.LiveRuntimeConfig.install(liveConfig)
        }
        step("KnowledgeRepository") { knowledge = KnowledgeRepository(db, appContext) }
        step("AutomationMemory") { memory = AutomationMemoryRepository(db) }
        step("MemoryFlow") {
            memoryFlow = com.shadow.allthings.memory.MemoryFlow(db)
            com.shadow.allthings.memory.MemoryBridge.bind(memoryFlow)
        }
        step("CrossAppMemoryGraph") {
            crossAppMemory = com.shadow.allthings.memory.CrossAppMemoryGraph(db)
        }
        step("MemoryEvolution") {
            memoryEvolution = com.shadow.allthings.memory.MemoryEvolutionRuntime.attach(db)
            com.shadow.allthings.memory.MemoryEvolutionRuntime.sweepOnBoot(db)
            com.shadow.allthings.memory.MemoryNewsScheduler.sync(appContext)
        }
        step("Orchestrator") {
            com.shadow.allthings.spatial.FrameBudgetMonitorBridge.attach(com.shadow.allthings.core.RuntimeCore.frames)
            orchestrator = com.shadow.allthings.omni.OrchestratorWiring.build(appContext)
        }
        step("SkillTournament") {
            tournament = com.shadow.allthings.skill.SkillTournament()
            tournament.attachDb(db, memory)
        }
        step("UiStructureMemory") {
            uiMemory = com.shadow.allthings.memory.UiStructureMemory(db)
        }
        step("TaskRepository") { tasks = TaskRepository(db) }
        step("WorkflowRepository") { workflows = WorkflowRepository(db) }
        step("ChatRepository") { chats = ChatRepository(db) }
        step("DeviceRepository") { devices = DeviceRepository(db) }
        step("NetworkSentinel") { network = NetworkSentinel(appContext) }
        step("SkillMiner") { miner = SkillMiner(memory) }
        // Chaquopy 首次加载 Python 解释器最容易抛 Error，单独隔离
        step("ScriptSandbox/Python") { sandbox = ScriptSandbox(appContext) }
        step("ActionChainExecutor") {
            chain = ActionChainExecutor(
                miner,
                runtime,
                onEvent = { msg ->
                    recordSoul(com.shadow.allthings.living.WorldOrgan.HANDS, "automation", msg, source = "action_chain")
                }
            ) { settings.autoSkillLearn && com.shadow.allthings.debug.LiveRuntimeConfig.current().skillAutoLearn }
        }
        step("TaskPlanner") { planner = TaskPlanner() }
        step("ResourceGuard") { guard = ResourceGuard(appContext) }
        step("ChatbookRepository") { chatbook = com.shadow.allthings.data.ChatbookRepository(db, appContext) }
        step("ModelInstaller") {
            modelInstaller = com.shadow.allthings.model.ModelInstaller(
                java.io.File(appContext.filesDir, "models")
            )
        }
        step("LocalBrain") {
            localBrain = LocalBrain(knowledge, memory, chats, {
                val a11y = if (AccessibilityBridge.isReady()) "无障碍已开启" else "无障碍未开启"
                "$a11y；网络 ${network.state.value.label}（${network.state.value.transport}）；" +
                    "待办任务 ${tasks.pendingCount()} 条"
            }, chatbook, memoryFlow, runtime)
            // 本机零网络原生推理：权重已封在 APK 内时直接按 fd 零拷贝 mmap，不再向私有目录预拷 0.8GB，
            // 避免 2.84GB 双份占用；仅当包内没有权重时才回落旧的文件落地路径。
            val nativeBrain by lazy {
                val modelsDir = java.io.File(appContext.filesDir, "models")
                val fileName = com.shadow.allthings.model.ModelGovernance.qwen06b.fileName
                com.shadow.allthings.dialog.NativeBrainRuntime.forPackaged(appContext, fileName) ?: run {
                    runCatching {
                        com.shadow.allthings.dialog.NativeBrainRuntime.ensureWeights(appContext, modelsDir, fileName)
                    }
                    com.shadow.allthings.dialog.NativeBrainRuntime.forInstalled(modelsDir, fileName)
                }
            }
            brain = ModelBrain(
                local = localBrain,
                recall = { query, limit -> knowledge.search(query, limit = limit) },
                nativeRuntime = { localGgufOverride ?: nativeBrain },
                config = {
                    com.shadow.allthings.model.ModelConfig(
                        enabled = settings.modelBrainEnabled,
                        baseUrl = settings.modelBaseUrl,
                        apiKey = settings.modelApiKey,
                        model = settings.modelName,
                        maxTokens = settings.modelMaxTokens,
                        timeoutMs = settings.modelTimeoutMs
                    )
                },
                persona = {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ModelBrain") {
                        com.shadow.allthings.digital.DigitalPersona.describeSelfModel()
                    }.getOrDefault("")
                }
            )
        }
        step("ShadowToolCallBus") {
            toolCallDeps = com.shadow.allthings.omni.ShadowToolDeps.fromRealEngines(
                mirror = runCatching { com.shadow.allthings.data.SystemMirror.open(appContext) }.getOrNull(),
                anchors = com.shadow.allthings.data.AuthorityAnchorIndex,
                catalog = runCatching { com.shadow.allthings.core.expert.ExpertCenterRepository(appContext, runtime).catalog() }.getOrNull(),
                localTerminal = { cmd ->
                    val rec = com.shadow.allthings.terminal.ShadowLocalTerminal.runShell(
                        command = cmd,
                        sessionName = "toolcall",
                        workDir = java.io.File(appContext.getExternalFilesDir(null), "shadow_terminal")
                    )
                    if (rec.ok) rec.summary + "\n" + rec.stdout.take(2000)
                    else "FAIL：" + rec.stderr
                },
                ggufScan = {
                    val models = com.shadow.allthings.model.LocalGgufLoader.scan(appContext)
                    if (models.isEmpty()) "本机存储未发现 .gguf 模型"
                    else models.joinToString("\n") { it.summary }
                },
                uiTapText = { com.shadow.allthings.universal.OperitNodeBridge.tapText(it) },
                runtime = runtime
            )
        }
        step("SwarmCoordinator") { swarm = SwarmCoordinator(planner, guard) }
        step("SwarmDagRunner") {
            swarmDag = com.shadow.allthings.swarm.SwarmDagRunner {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { guard.currentPolicy() }.getOrElse {
                    com.shadow.allthings.swarm.ResourcePolicy(
                        com.shadow.allthings.swarm.ResourceLevel.FULL, 2, true,
                        "资源守卫未就绪，按保守并发执行"
                    )
                }
            }
        }
        step("WorkflowEngine") {
            engine = WorkflowEngine(
                appContext, sandbox, chain, brain, tasks, workflows,
                { guard.currentPolicy() }, { network.isOnline() },
                onEvent = { msg ->
                    recordSoul(com.shadow.allthings.living.WorldOrgan.HANDS, "workflow", msg, source = "workflow")
                }
            )
        }
        step("LinkAdapter") { link = LinkAdapter(appContext, devices) }
        step("BleBridge") { ble = com.shadow.allthings.link.BleBridge(appContext) }
        step("UsbBridge") { usb = com.shadow.allthings.link.UsbBridge(appContext) }
        step("MqttBridge") { mqtt = com.shadow.allthings.link.MqttBridge() }
        step("Rosbridge") { ros2 = com.shadow.allthings.link.RosbridgeClient() }
        step("BluetoothHid") { btHid = com.shadow.allthings.link.BluetoothHidController(appContext) }
        step("MediaGrabber") { grab = com.shadow.allthings.grab.MediaGrabber(appContext) }
        step("A2aServer") {
            val token = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { settings.deviceToken }.getOrDefault("").ifBlank {
                java.security.SecureRandom().let { rnd ->
                    ByteArray(24).also { rnd.nextBytes(it) }
                        .joinToString("") { "%02x".format(it) }
                }.also { settings.deviceToken = it }
            }
            a2a = com.shadow.allthings.a2a.A2aServer({ text, approved -> handleA2aTask(text, approved) }, token)
        }
        step("LanQuickShare") {
            lanShare = com.shadow.allthings.link.LanQuickShareHub
        }
        step("AlarmScheduler") { alarms = AlarmScheduler(appContext) }
        step("VoiceIo") { voice = VoiceIo(appContext) }
        // NativeChineseAsrEngine 为纯端侧实现；OpenCV 为本地传统图像算法库，逐个隔离，已无第三方识别模型依赖
        step("NativeChineseAsrEngine") { asr = com.shadow.allthings.speech.NativeChineseAsrEngine(appContext) }
        step("HomeAssistant") { ha = com.shadow.allthings.link.HomeAssistantClient(settings) }
        step("HaWebSocket") { haSocket = com.shadow.allthings.link.HaWebSocket(settings) }
        step("MdnsDiscovery") { mdns = com.shadow.allthings.link.MdnsDiscovery(appContext) }
        step("TemplateStore/OpenCV") { templates = com.shadow.allthings.vision.TemplateStore(appContext) }
        step("DiagnosticsExporter") { diagnostics = com.shadow.allthings.diagnostics.DiagnosticsExporter(appContext, runtime) }
        step("SkillDex") { dex = com.shadow.allthings.data.SkillDex(db, appContext) }
        step("CareerCardRepository") { careers = com.shadow.allthings.data.CareerCardRepository(appContext, db) }
        step("PrivilegeChannel") { com.shadow.allthings.privilege.PrivilegeChannel.attach(appContext) }
        step("UiWorldModel") {
            world = com.shadow.allthings.world.UiWorldModel(com.shadow.allthings.world.UiWorldModel.defaultFile(appContext))
            world.load()
            // 首次/后台增量扫描全机已安装应用的启动入口/快捷方式/常见 DeepLink，不阻塞冷启动
            Thread({
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    world.scanInstalled(appContext)
                    world.save()
                }
            }, "shadow-world-scan").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
        }
        step("SearchRouter") {
            searchRouter = buildSearchRouter()
        }
        step("KnowledgePromotion") {
            promotion = com.shadow.allthings.knowledge.KnowledgePromotion(
                java.io.File(appContext.filesDir, "candidate_knowledge.json")
            )
        }
        step("LifeMemory") { lifeMemory = com.shadow.allthings.life.LifeMemoryStore() }
        step("RuntimeStores") {
            skillTemplates = com.shadow.allthings.runtime.SkillTemplateStore()
            deviceTemplates = com.shadow.allthings.runtime.DeviceTemplateStore()
            runtimeAdapters = com.shadow.allthings.runtime.RuntimeAdapterRegistry()
        }
        step("GlobalOsTerminalHub") { terminalHub = com.shadow.allthings.terminal.GlobalOsTerminalHub() }
        step("WebResearch") {
            webResearch = com.shadow.allthings.research.WebResearchOrchestrator.fromSearchRouter(
                router = searchRouter,
                fetcher = com.shadow.allthings.research.HttpResearchFetcher { url ->
                    com.shadow.allthings.core.FourStageQuest.httpGet(url, 6000)
                },
                sink = com.shadow.allthings.research.CompositeSink(
                    listOf(
                        com.shadow.allthings.research.PromotionSink(promotion),
                        com.shadow.allthings.research.LifeMemorySink(lifeMemory),
                        com.shadow.allthings.research.LivingSoulSink {
                            if (::living.isInitialized) living.soul else null
                        }
                    )
                ),
                onStep = { msg ->
                    recordSoul(com.shadow.allthings.living.WorldOrgan.BRAIN, "web_research", msg, source = "web")
                }
            )
        }
        step("CausalKnowledgeGraph") {
            causalGraph = com.shadow.allthings.graph.CausalKnowledgeGraph()
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                causalGraph.compile(
                    com.shadow.allthings.graph.CausalGraphCompiler.fromDisciplines(
                        com.shadow.allthings.lab.UniversalDisciplineEngine.disciplines
                    )
                )
            }
        }
        step("WeightlessTrainingLoop") {
            trainingLoop = com.shadow.allthings.training.WeightlessTrainingLoop()
        }
        step("WorldLivingOs") {
            val store = com.shadow.allthings.living.LivingSoulStore(
                java.io.File(appContext.filesDir, "living/soul_v3.bin")
            )
            val soul = com.shadow.allthings.living.LivingSoul(memory = lifeMemory)
            store.load()?.let { snap ->
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { soul.restore(snap) }
            }
            soul.addChangeListener { store.schedule(it) }
            soulStore = store
            living = com.shadow.allthings.living.WorldLivingOs(
                soul = soul,
                council = com.shadow.allthings.living.DoctorCouncilEngine(
                    causalProvider = { q -> causalSubgraphFor(q) }
                ),
                localAnswer = { q ->
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorldLivingOs") {
                        brain.reply(q).text.takeIf { it.isNotBlank() }
                    }.getOrNull()
                },
                phoneObserve = {
                    val snap = com.shadow.allthings.automation.AccessibilityBridge.snapshot()
                    val pkg = snap?.packageName.orEmpty()
                    val count = snap?.elements?.size ?: 0
                    val a11y = if (snap != null) "无障碍界面=$pkg（控件 $count 个）" else "无障碍未开启/无界面快照"
                    "$a11y；网络=${network.state.value.label}"
                },
                phoneInvoke = { action, params ->
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorldLivingOs") {
                        when (action) {
                            "open_url" -> {
                                val url = params["url"].orEmpty().trim()
                                if (url.isBlank()) null else {
                                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    appContext.startActivity(intent)
                                    "已请求系统打开：$url"
                                }
                            }
                            "open_app" -> {
                                val pkg = params["package"].orEmpty().trim()
                                if (pkg.isBlank()) null else {
                                    val launch = appContext.packageManager.getLaunchIntentForPackage(pkg)
                                    if (launch == null) null else {
                                        launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                        appContext.startActivity(launch)
                                        "已启动应用：$pkg"
                                    }
                                }
                            }
                            else -> null
                        }
                    }.getOrNull()
                },
                webSearch = { q ->
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WorldLivingOs") {
                        kotlinx.coroutines.runBlocking { webResearch.research(q) }
                    }.getOrNull()?.summary?.takeIf { it.isNotBlank() }
                }
            )
            // v3.1.1：自造技能卡接入同一灵魂仓库，重启后恢复已审批签名技能
            runCatching { living.attachSkillPersistence(store) }
                .onFailure { Log.w("AppGraph", "自造技能卡落盘接入失败", it) }
            // v3.1.1：手机端一键临时加密调试通道（只进内部体检室，铁血门禁 403）
            debugBridge = com.shadow.allthings.debug.EphemeralRemoteDebugBridge(
                config = liveConfig,
                organProvider = {
                    val now = System.currentTimeMillis()
                    val sensors = runCatching {
                        appContext.getSystemService(android.hardware.SensorManager::class.java)
                            ?.getSensorList(android.hardware.Sensor.TYPE_ALL)?.size ?: 0
                    }.getOrDefault(0)
                    val cfg = liveConfig.current()
                    listOf(
                        com.shadow.allthings.debug.OrganStatus(
                            "voice_ears", "语音耳朵",
                            if (::voice.isInitialized && voice.isListening) "监听中" else "待命",
                            "听写灵敏度=${cfg.asrSensitivity} · 静音收句=${cfg.asrSilenceMs}ms · ASR=" +
                                (if (::asr.isInitialized) runCatching { asr.status() }.getOrDefault("可用") else "未初始化"),
                            now
                        ),
                        com.shadow.allthings.debug.OrganStatus(
                            "voice_mouth", "语音嘴巴",
                            if (::voice.isInitialized && voice.isSpeaking) "播报中" else "待命",
                            (if (::voice.isInitialized) runCatching { voice.ttsStatus() }.getOrDefault("语音引擎待命") else "语音引擎未初始化") +
                                " · 音量=${cfg.ttsVolume} · 语速=${cfg.ttsRate} · 引擎=${cfg.ttsEngine}",
                            now
                        ),
                        com.shadow.allthings.debug.OrganStatus(
                            "brain", "对话大脑",
                            com.shadow.allthings.core.FullAnatomyCheck.brainQuick(appContext).label,
                            com.shadow.allthings.core.FullAnatomyCheck.brainQuick(appContext).detail +
                                " · 生命时间线 ${living.soul.events().size} 条 · 热配置 revision=${cfg.revision}",
                            now
                        ),
                        com.shadow.allthings.debug.OrganStatus(
                            "accessibility", "无障碍手脚",
                            if (com.shadow.allthings.automation.AccessibilityBridge.isReady()) "已开启" else "未开启",
                            "点按偏移=(${cfg.a11yTapOffsetX},${cfg.a11yTapOffsetY}) · 滑动偏移Y=${cfg.a11ySwipeOffsetY}",
                            now
                        ),
                        com.shadow.allthings.debug.OrganStatus(
                            "vision", "屏幕视觉",
                            if (com.shadow.allthings.vision.ScreenCast.isRunning) "虚拟屏直播中" else "待命",
                            "抓帧=${cfg.visionFps}fps · 模板=${if (::templates.isInitialized) runCatching { templates.list().size }.getOrDefault(0) else 0} 个",
                            now
                        ),
                        com.shadow.allthings.debug.OrganStatus(
                            "sensors", "环境传感器",
                            if (sensors > 0) "在线" else "不可用",
                            "系统传感器 $sensors 个 · 环境总线=" +
                                (if (com.shadow.allthings.core.CapabilityGuard.isOn("env_omni")) "已启用" else "能力卡关闭"),
                            now
                        ),
                        com.shadow.allthings.debug.OrganStatus(
                            "living_soul", "数字生命灵魂",
                            "在线",
                            living.worldSnapshot().take(240),
                            now
                        ),
                        com.shadow.allthings.debug.OrganStatus(
                            "skills", "自造技能卡",
                            "可执行 ${living.activeSkills().size} 张",
                            "已落盘/在库 ${living.weaver.all().size} 张 · 最大步骤=${cfg.skillMaxSteps} · 严格验签=${cfg.skillStrictVerify}",
                            now
                        ),
                        com.shadow.allthings.debug.OrganStatus(
                            "network", "网络与连接",
                            if (::network.isInitialized && network.isOnline()) "在线" else "离线",
                            if (::network.isInitialized) network.state.value.label else "未初始化",
                            now
                        )
                    )
                },
                logsProvider = {
                    val recent = com.shadow.allthings.diagnostics.ErrorCenter.latest(40).map {
                        val frame = it.detail.lineSequence()
                            .firstOrNull { line -> line.contains("com.shadow.allthings") }
                            ?.trim()?.take(220).orEmpty()
                        "[${it.category}] ${it.action}: ${it.message}" +
                            if (frame.isNotEmpty()) " @ $frame" else ""
                    }
                    recent + bootErrors.takeLast(20)
                },
                selfCheckProvider = {
                    val now = System.currentTimeMillis()
                    val sensors = runCatching {
                        appContext.getSystemService(android.hardware.SensorManager::class.java)
                            ?.getSensorList(android.hardware.Sensor.TYPE_ALL)?.size ?: 0
                    }.getOrDefault(0)
                    val cfg = runCatching { liveConfig.current() }.getOrNull()
                    fun probe(block: () -> String): String = runCatching(block).getOrElse { e ->
                        com.shadow.allthings.diagnostics.ErrorCenter.recordMessage(
                            "SelfCheck", "probe", "${e.javaClass.simpleName}: ${e.message}"
                        )
                        "ERR(${e.javaClass.simpleName}: ${e.message})"
                    }
                    fun timed(block: () -> Int): String {
                        val t0 = System.nanoTime()
                        val n = block()
                        val ms = (System.nanoTime() - t0) / 1_000_000
                        return "$n 条/${ms}ms"
                    }
                    val mirror = runCatching { com.shadow.allthings.data.SystemMirror.open(appContext) }.getOrNull()
                    val mirrorLine = if (mirror == null) "未就绪" else
                        "ready fts5=${mirror.fts5Available()} 知识=${mirror.knowledgeTotal()} 对话百科=${mirror.chatbookCount()} 技能=${mirror.skillsCount()} 职业=${mirror.careerCount()}"
                    val checks = buildList {
                        add("知识检索=" + probe { timed { knowledge.search("高血压", limit = 3).size } })
                        add("对话百科=" + probe { timed { chatbook.ask("高血压", limit = 3).size } })
                        add("技能检索=" + probe { timed { dex.search("二维码", limit = 5).size } })
                        add("职业卡检索=" + probe { timed { careers.search("护士", limit = 5).size } })
                        add("记忆库=" + probe {
                            if (!::memory.isInitialized) "未就绪"
                            else "技能=${memory.skills().size} 工具=${memory.tools().size} 错题=${memory.mistakes().size}"
                        })
                        add("生活目录=" + probe {
                            val dir = java.io.File(appContext.filesDir, "living")
                            if (!dir.exists()) "0 文件" else "${dir.listFiles()?.size ?: 0} 文件"
                        })
                    }
                    val recentErrors = com.shadow.allthings.diagnostics.ErrorCenter.latest(8).joinToString(" | ") { rec ->
                        val frame = rec.detail.lineSequence()
                            .firstOrNull { line -> line.contains("com.shadow.allthings") }
                            ?.trim()?.take(160).orEmpty()
                        "${rec.category}/${rec.action}:${rec.message}" +
                            if (frame.isNotEmpty()) "@$frame" else ""
                    }
                    "真机全器官自检（${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(now))}）：" +
                        "无障碍=${if (com.shadow.allthings.automation.AccessibilityBridge.isReady()) "已开启" else "未开启"}；" +
                        "语音耳朵=${if (::voice.isInitialized && voice.isListening) "监听中" else "待命"}；" +
                        "语音嘴巴=${if (::voice.isInitialized) runCatching { voice.ttsStatus() }.getOrDefault("待命") else "未就绪"}；" +
                        "本地大脑=${if (::brain.isInitialized) "在线" else "未就绪"}；" +
                        "视觉=${if (com.shadow.allthings.vision.ScreenCast.isRunning) "直播中" else "待命"}(${cfg?.visionFps ?: -1}fps)；" +
                        "传感器=$sensors 个；时间线=${living.soul.events().size} 条；自造技能=${living.activeSkills().size} 张；" +
                        "热配置 revision=${cfg?.revision ?: -1}\n" +
                        "[版本] ${com.shadow.allthings.BuildConfig.VERSION_NAME} (${com.shadow.allthings.BuildConfig.VERSION_CODE})\n" +
                        "[镜像] $mirrorLine\n" +
                        "[深度探测] ${checks.joinToString("；")}\n" +
                        "[启动] bootErrors=${if (bootErrors.isEmpty()) "无" else bootErrors.joinToString(" | ")}\n" +
                        "[错误] total=${com.shadow.allthings.diagnostics.ErrorCenter.totalCount} recent=$recentErrors"
                },
                controlHandler = { req -> handleDebugControl(req) },
                onEvent = { kind, msg ->
                    recordSoul(com.shadow.allthings.living.WorldOrgan.HANDS, kind, msg, source = "debug-bridge")
                },
                onHotfix = { cfg ->
                    runCatching { settings.speechRate = cfg.ttsRate }
                    recordSoul(
                        com.shadow.allthings.living.WorldOrgan.BRAIN,
                        "hotfix_applied",
                        "手机当场热更新生效 revision=${cfg.revision}：${cfg.toMap().filterKeys { it in com.shadow.allthings.debug.RuntimeConfig.KEY_TOTAL }.entries.joinToString("；") { "${it.key}=${it.value}" }.take(400)}",
                        source = "debug-bridge",
                        payload = mapOf("revision" to cfg.revision.toString(), "updatedBy" to cfg.updatedBy)
                    )
                }
            )
            registerRealWorldConnectors()
        }
        step("LocalCodeSmith") {
            codeSmith = com.shadow.allthings.codegen.LocalCodeSmith(
                runner = swarmDag,
                executor = com.shadow.allthings.codegen.CodeExecutor { code, runtime ->
                    val r = sandbox.run(code, runtime, 3000)
                    com.shadow.allthings.codegen.CodeRunOutcome(r.ok, r.runtime, r.output, r.error, r.blocked)
                }
            )
        }
        step("AgentSecurityKernel") {
            com.shadow.allthings.security.ToolManifestGuard.attachStorage(
                java.io.File(appContext.filesDir, "security/tool_manifest_v1.tsv")
            )
            com.shadow.allthings.security.AgentSecurityKernel.initializeCatalog()
        }
        step("DurableRunJournal") {
            com.shadow.allthings.omni.DurableRunJournal.attachStorage(
                java.io.File(appContext.filesDir, "omni/run_journal.json")
            )
        }
        step("CapabilityDiscovery") {
            com.shadow.allthings.omni.CapabilityDiscovery.attachProvider("skills") { q, n ->
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityDiscovery") {
                    dex.search(q, null, n).map { e ->
                        com.shadow.allthings.omni.DiscoveryEntry(
                            id = "skill:${e.id}",
                            kind = com.shadow.allthings.omni.DiscoveryKind.SKILL,
                            name = e.name,
                            summary = e.desc.take(160),
                            domain = e.cat,
                            tags = listOf(e.cat, e.src).filter { it.isNotBlank() },
                            layer = com.shadow.allthings.omni.CapabilityLayer.COGNITION,
                            source = com.shadow.allthings.omni.CapabilitySource.LOCAL,
                            trust = com.shadow.allthings.omni.TrustLevel.LOCAL_TRUSTED,
                            risk = when {
                                e.blocked -> com.shadow.allthings.omni.CapabilityRisk.CRITICAL
                                e.warned -> com.shadow.allthings.omni.CapabilityRisk.HIGH
                                else -> com.shadow.allthings.omni.CapabilityRisk.MEDIUM
                            },
                            approval = when {
                                e.blocked -> com.shadow.allthings.omni.ApprovalLevel.BLOCK
                                e.warned -> com.shadow.allthings.omni.ApprovalLevel.PREVIEW_CONFIRM
                                else -> com.shadow.allthings.omni.ApprovalLevel.NOTIFY
                            },
                            status = if (e.blocked) com.shadow.allthings.omni.CapabilityStatus.BOUNDARY_EXCLUDED
                            else com.shadow.allthings.omni.CapabilityStatus.READY,
                            capabilityId = "skill:${e.id}"
                        )
                    }
                }.getOrDefault(emptyList())
            }
            com.shadow.allthings.omni.CapabilityDiscovery.attachProvider("careers") { q, n ->
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityDiscovery") {
                    careers.search(q, limit = n).map { c ->
                        com.shadow.allthings.omni.DiscoveryEntry(
                            id = "career:${c.id}",
                            kind = com.shadow.allthings.omni.DiscoveryKind.CAREER,
                            name = c.name,
                            summary = listOf(c.industry, c.position, c.scenario, c.goal)
                                .filter { it.isNotBlank() }.joinToString("｜").take(180),
                            domain = c.industry.ifBlank { c.position },
                            tags = (listOf(c.industry, c.position, c.kind) + c.keywords)
                                .filter { it.isNotBlank() }.take(12),
                            layer = com.shadow.allthings.omni.CapabilityLayer.EXECUTION,
                            source = com.shadow.allthings.omni.CapabilitySource.LOCAL,
                            risk = com.shadow.allthings.omni.CapabilityRisk.LOW,
                            approval = com.shadow.allthings.omni.ApprovalLevel.NOTIFY,
                            status = com.shadow.allthings.omni.CapabilityStatus.READY,
                            capabilityId = "career:${c.id}"
                        )
                    }
                }.getOrDefault(emptyList())
            }
            com.shadow.allthings.omni.CapabilityDiscovery.attachProvider("knowledge") { q, n ->
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityDiscovery") {
                    knowledge.search(q, limit = n).map { k ->
                        com.shadow.allthings.omni.DiscoveryEntry(
                            id = "kb:${k.id}",
                            kind = com.shadow.allthings.omni.DiscoveryKind.KNOWLEDGE,
                            name = k.title,
                            summary = k.content.take(160),
                            domain = k.library.label,
                            tags = (k.tags + k.library.label).filter { it.isNotBlank() }.take(10),
                            layer = com.shadow.allthings.omni.CapabilityLayer.COGNITION,
                            source = com.shadow.allthings.omni.CapabilitySource.LOCAL,
                            risk = com.shadow.allthings.omni.CapabilityRisk.LOW,
                            approval = com.shadow.allthings.omni.ApprovalLevel.AUTO,
                            status = com.shadow.allthings.omni.CapabilityStatus.READY,
                            capabilityId = "kb:${k.id}",
                            scoreHint = k.score.coerceIn(0.0, 3.0)
                        )
                    }
                }.getOrDefault(emptyList())
            }
            com.shadow.allthings.omni.CapabilityDiscovery.attachProvider("workflows") { q, n ->
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityDiscovery") {
                    val terms = com.shadow.allthings.omni.CapabilityDiscovery.expandTerms(q)
                        .filter { it.length >= 2 }
                    workflows.all()
                        .filter { w ->
                            terms.isEmpty() || terms.any { t ->
                                w.name.contains(t, true) || w.trigger.contains(t, true) ||
                                    w.steps.contains(t, true)
                            }
                        }
                        .take(n)
                        .map { w ->
                            com.shadow.allthings.omni.DiscoveryEntry(
                                id = "workflow:${w.id}",
                                kind = com.shadow.allthings.omni.DiscoveryKind.WORKFLOW,
                                name = w.name,
                                summary = "触发：${w.trigger}｜步骤：${w.steps.take(120)}",
                                domain = "工作流",
                                tags = listOf("工作流", w.trigger).filter { it.isNotBlank() },
                                layer = com.shadow.allthings.omni.CapabilityLayer.EXECUTION,
                                source = com.shadow.allthings.omni.CapabilitySource.LOCAL,
                                risk = com.shadow.allthings.omni.CapabilityRisk.MEDIUM,
                                approval = com.shadow.allthings.omni.ApprovalLevel.NOTIFY,
                                status = com.shadow.allthings.omni.CapabilityStatus.READY,
                                capabilityId = "workflow:${w.id}"
                            )
                        }
                }.getOrDefault(emptyList())
            }
            com.shadow.allthings.omni.AppCommandMap.attachMemory(uiMemory)
            com.shadow.allthings.omni.CapabilityManifests.attachStorage(
                java.io.File(appContext.filesDir, "omni/capability_manifests_v1.dat")
            )
            com.shadow.allthings.omni.CapabilityManifests.ensureLocalPassport()
        }
        step("MemoryGovernance") {
            com.shadow.allthings.omni.MemoryControl.attachStorage(
                java.io.File(appContext.filesDir, "omni/memory_control_v1.json")
            )
            if (::lifeMemory.isInitialized) {
                com.shadow.allthings.omni.MemoryControl.attachLifeStore(lifeMemory)
            }
            if (::memoryFlow.isInitialized) {
                com.shadow.allthings.omni.MemoryControl.attachMemoryFlow(memoryFlow)
            }
            if (::crossAppMemory.isInitialized) {
                com.shadow.allthings.omni.MemoryControl.attachCrossAppGraph(crossAppMemory)
            }
            syncMerge = com.shadow.allthings.omni.LocalSyncMerge(deviceId = "phone-local")
            if (::living.isInitialized) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    syncMerge.mergeFromSoul(living.sync)
                }
            }
        }
        step("SkillGovernance") {
            com.shadow.allthings.omni.SkillContracts.attachStorage(
                java.io.File(appContext.filesDir, "omni/skill_contracts_v1.json")
            )
            com.shadow.allthings.omni.SkillReleaseGate.attachStorage(
                java.io.File(appContext.filesDir, "omni/skill_release_gate_v1.json")
            )
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                memory.skills().forEach { card ->
                    com.shadow.allthings.omni.SkillContracts.admitCard(card)
                }
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                if (::living.isInitialized) {
                    living.weaver.all().forEach { draft ->
                        com.shadow.allthings.omni.SkillContracts.admitWeaved(draft)
                    }
                }
            }
        }
        step("ResilienceGovernance") {
            com.shadow.allthings.omni.IncidentResponse.attachStorage(
                java.io.File(appContext.filesDir, "omni/incident_response_v1.json")
            )
            com.shadow.allthings.omni.AutomationRuntime.register(
                com.shadow.allthings.omni.AutomationJob(
                    id = "workflow:scheduled",
                    name = "定时/事件工作流",
                    source = "workflow",
                    trigger = "schedule",
                    priority = com.shadow.allthings.omni.AutomationPriority.NORMAL
                )
            )
            com.shadow.allthings.omni.AutomationRuntime.register(
                com.shadow.allthings.omni.AutomationJob(
                    id = "dag:swarm",
                    name = "蜂群 DAG",
                    source = "dag",
                    trigger = "dag",
                    priority = com.shadow.allthings.omni.AutomationPriority.NORMAL
                )
            )
            com.shadow.allthings.omni.AutomationRuntime.register(
                com.shadow.allthings.omni.AutomationJob(
                    id = "chain:goal",
                    name = "目标动作链",
                    source = "action_chain",
                    trigger = "goal",
                    priority = com.shadow.allthings.omni.AutomationPriority.NORMAL
                )
            )
        }
        step("DoctorLifeKernel") {
            lifeKernel = com.shadow.allthings.living.DoctorLifeKernel(
                discourseEngine = com.shadow.allthings.voice.DeepDiscourseEngine(brain = living.brain),
                worldProvider = { if (::living.isInitialized) living else null },
                memoryProvider = {
                    if (!::lifeMemory.isInitialized) emptyList()
                    else lifeMemory.all().sortedByDescending { it.createdAt }.take(6).map { it.content }
                },
                causalProvider = { q -> causalSubgraphFor(q) },
                routeEnvironmentProvider = {
                    com.shadow.allthings.omni.RouteEnvironment.fromRuntime(runtime)
                }
            )
        }
        step("Autobiography") {
            val store = com.shadow.allthings.life.autobiography.AutobiographyStore(
                java.io.File(appContext.filesDir, "living/autobiography_v1.json")
            )
            autobiographyStore = store
            val engine = com.shadow.allthings.life.autobiography.AutobiographyEngine(store)
            autobiography = engine
            // 启动时从现有灵魂时间线增量构建，旧事件零删除
            if (::living.isInitialized) {
                engine.bootstrapFromEvents(living.soul.events())
            }
        }
        // v5.1 阶段 7：自然语音模块 + 数字人六器官总装 + 能力门面接入
        step("NaturalVoiceModule") {
            naturalVoice = com.shadow.allthings.voice.NaturalVoiceModule()
        }
        step("DigitalHumanAssembler") {
            digitalHuman = com.shadow.allthings.digital.DigitalHumanAssembler(
                initialOrgans = listOf(
                    com.shadow.allthings.digital.DefaultSensoryOrgan(
                        listOf(
                            "环境" to {
                                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DigitalHuman") {
                                    val assessment = com.shadow.allthings.sensing.EnvOmniHub.lastAssessment
                                    val reading = com.shadow.allthings.sensing.EnvOmniHub.lastReading
                                    "${assessment.label()}｜${reading.toString().take(80)}"
                                }.getOrNull()
                            },
                            "屏幕" to {
                                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DigitalHuman") {
                                    com.shadow.allthings.automation.AccessibilityBridge.currentPackage()
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let { "前台应用 $it" }
                                }.getOrNull()
                            }
                        )
                    ),
                    com.shadow.allthings.digital.SafetyReflexSpine(),
                    com.shadow.allthings.digital.DisciplineCortexBrain(
                        causalNodesProvider = {
                            if (::causalGraph.isInitialized) {
                                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DigitalHuman") {
                                    causalGraph.stats().nodeCount
                                }.getOrDefault(0)
                            } else 0
                        },
                        evidenceProvider = { q ->
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DigitalHuman") {
                                com.shadow.allthings.omni.EvidenceGraph.contextSummary(q, limit = 1)
                            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { 1 } ?: 0
                        }
                    ),
                    com.shadow.allthings.digital.RhythmEnergyHeart(
                        memoriesProvider = {
                            if (!::lifeMemory.isInitialized) emptyList()
                            else com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DigitalHuman") {
                                lifeMemory.all().sortedByDescending { it.createdAt }.take(3).map { it.content }
                            }.getOrDefault(emptyList())
                        }
                    ),
                    com.shadow.allthings.digital.AutobiographyHippocampus(
                        episodesProvider = {
                            if (!::autobiography.isInitialized) 0
                            else com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DigitalHuman") {
                                autobiography.episodes().size
                            }.getOrDefault(0)
                        },
                        dreamProvider = {
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DigitalHuman") {
                                com.shadow.allthings.omni.IncidentResponse.latest()?.title.orEmpty()
                            }.getOrNull()
                        }
                    ),
                    com.shadow.allthings.digital.DeterministicEffectorLimbs(
                        voiceReadyProvider = {
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("DigitalHuman") {
                                naturalVoice.isReady
                            }.getOrDefault(false)
                        }
                    )
                )
            )
            com.shadow.allthings.omni.OmniCapabilityFabric.attach(digitalHuman, naturalVoice)
        }

        // 离线队列重放：只有 network/engine 都就绪时才挂监听
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            com.shadow.allthings.workflow.AutomationEventBridge.start(appContext)
        }.onFailure { Log.w("AppGraph", "无人值守事件总线启动失败", it) }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            scope.launch {
                network.state.collect { state ->
                    if (state.online) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { engine.drainQueue() }
                            .onFailure { Log.w("AppGraph", "离线队列重放失败", it) }
                        // 联网且设备空闲 → 后台蛛网自动追新（七大知识库轮询，30 分钟节流）
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { com.shadow.allthings.knowledge.AutoDistiller.maybeRunOnNetwork(appContext, runtime) }
                            .onFailure { Log.w("AppGraph", "自动追新失败", it) }
                        // 全功能通用自动网补引擎：技能/协议脚本补给 + 图标与界面进化库重载
                        scope.launch(HeavyWork.dispatcher) {
                            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { OmniNetAutoSync.maybeAutoSync(runtime = runtime) }
                                .onFailure { Log.w("AppGraph", "OmniNetAutoSync 失败", it) }
                        }
                    }
                }
            }
        }

        // 批次 F3：data 层依赖倒置接线（data 包不再反向引用 AppGraph，信号由装配层注入）
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            dex.rankSignal = object : com.shadow.allthings.data.SkillDex.DexRankSignal {
                override fun isEmpty(): Boolean = !::tournament.isInitialized || tournament.all().isEmpty()
                override fun score(name: String): Double {
                    if (!::tournament.isInitialized) return 0.0
                    val stat = tournament.getByName(name) ?: return 0.0
                    return tournament.score(stat)
                }
            }
            knowledge.promotedSource = { q: String, lim: Int ->
                if (!ready) emptyList<com.shadow.allthings.data.PromotedHit>() else
                promotion.promotedForSearch(q, lim).map { c ->
                    com.shadow.allthings.data.PromotedHit(
                        id = c.id, claim = c.claim, answer = c.answer, verifiedKind = c.verifiedKind,
                        postcondition = c.postcondition, evidenceTraceId = c.evidenceTraceId,
                        sources = c.sources, engine = c.engine
                    )
                }
            }
            com.shadow.allthings.data.SkillWebFetcher.privateMode = { ready && settings.privateMode }
            // 批次 F4：core:data 的能力卡判定信号接回 app 的 CapabilityGuard
            com.shadow.allthings.core.CapabilityGate.check = { id, defaultOn -> CapabilityGuard.isOn(id, defaultOn) }
        }

        // 只要核心在，就认为可用；其余模块缺失由各自调用点的 runCatching 兜底
        ready = true
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { AccessibilityBridge.humanMotion = settings.humanMotion }
        // 只读系统镜像直挂成功：首屏统计走 meta_summary O(1)，不做 COUNT(*) 全表扫描
        if (com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { knowledge.isMirrorReady() }.getOrDefault(false)) {
            val total = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { knowledge.mirrorTotalFast() }.getOrDefault(0)
            kbLoaded.value = total
            kbTargetTotal.value = total
            kbProgress.value = 1f
            kbError.value = ""
            dexProgress.value = 1f
        }
        // 跨设备网络服务严格服从 CapabilityGuard：关闭即休眠，绝不偷跑
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            if (CapabilityGuard.isOn("cross_device")) {
                a2a?.start()
                com.shadow.allthings.link.LanQuickShareHub.start(appContext)
            } else {
                a2a?.stop()
                com.shadow.allthings.link.LanQuickShareHub.stop()
            }
        }.onFailure { Log.w("AppGraph", "A2A/局域网秒传启停失败", it) }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            if (CapabilityGuard.isOn("sensor_whisper")) {
                com.shadow.allthings.link.SensorWhisperHub.start(appContext)
            } else {
                com.shadow.allthings.link.SensorWhisperHub.stop()
            }
        }.onFailure { Log.w("AppGraph", "传感器暗语启停失败", it) }
        // 第 32 卡：环境传感 + 血液调度 + MAVLink/ROS2 适配器严格随开关启动
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            if (CapabilityGuard.isOn("env_omni")) {
                com.shadow.allthings.sensing.EnvOmniHub.start(appContext)
            } else {
                com.shadow.allthings.sensing.EnvOmniHub.stop()
            }
        }.onFailure { Log.w("AppGraph", "环境感知启停失败", it) }
        // 运行期图标进化库：把加密库里的无字图标原型加载进匹配池
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { OmniNetAutoSync.loadEvolution(runtime) }
            .onFailure { Log.w("AppGraph", "图标进化库加载失败", it) }
        warmUp()
    }

    /**
     * v3.1.5 真机全接管：仅限《万物之影》应用内。
     * 支持点按/滑动/输入/按文字点击/返回/回桌面/滚动/读屏/发消息/语音对答/TTS/技能执行；
     * 前台不是本应用、防截屏/支付密码窗口、命中支付或外部聊天关键词一律拒绝。
     */
    private fun handleDebugControl(req: org.json.JSONObject): org.json.JSONObject {
        fun reply(ok: Boolean, action: String, detail: String, code: Int = if (ok) 200 else 400, data: org.json.JSONObject? = null): org.json.JSONObject =
            org.json.JSONObject().apply {
                put("ok", ok)
                put("action", action)
                put("detail", detail)
                put("code", code)
                if (data != null) put("data", data)
            }
        val action = req.optString("action", "").trim().lowercase()
        val appPkg = appContext.packageName
        val fg = runCatching { com.shadow.allthings.automation.AccessibilityBridge.currentPackage() }.getOrDefault("")
        // v5.2.3：铁血门禁改为黑名单制——除支付/银行/钱包/转账/密码类外全部允许接管，
        // 让游戏、影音、办公、系统设置都能被真实操作；支付与密码另有防截屏窗口 + 关键词双重拦截。
        val payDeniedKeywords = listOf(
            "alipay", "unionpay", "wallet", "payment", "paypal", "cashier", "tenpay", "jdpay",
            "yeepay", "allinpay", "umpay", "99bill", "creditease",
            "bank", "icbc", "abchina", "cmbchina", "psbc", "bankcomm", "spdb", "cebbank",
            "hxb", "citic", "cmbc", "bosc", "bocmbci", "chinamworld", "cgbchina", "srcb",
            "password", "authenticator", "otp.", "totp"
        )
        fun isDeniedPaymentApp(pkg: String): Boolean {
            val lower = pkg.lowercase()
            return payDeniedKeywords.any { lower.contains(it) }
        }
        fun guardApp(): String? {
            if (!com.shadow.allthings.automation.AccessibilityBridge.isReady()) return "无障碍服务未开启，无法接管屏幕"
            if (fg.isBlank()) return "铁血门禁：读不到前台应用名，无法确认安全性，已拒绝"
            if (isDeniedPaymentApp(fg)) {
                return "铁血门禁：前台 $fg 属支付/银行/钱包/转账类，永久拒绝接管"
            }
            if (com.shadow.allthings.automation.AccessibilityBridge.isSecureWindow()) {
                return "铁血门禁：检测到防截屏/支付/密码窗口，已拒绝"
            }
            return null
        }
        fun performStep(step: com.shadow.allthings.data.ActionStep): org.json.JSONObject {
            val res = kotlinx.coroutines.runBlocking { com.shadow.allthings.automation.AccessibilityBridge.perform(step) }
            val denied = res.detail.contains("支付") || res.detail.contains("密码") || res.detail.contains("防截屏")
            return reply(res.ok, action, res.detail, when {
                denied -> 403
                res.ok -> 200
                else -> 400
            })
        }
        fun onMain(timeoutMs: Long = 4000L, block: () -> Unit): Boolean {
            val latch = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching(block)
                latch.countDown()
            }
            return latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        when (action) {
            // v5.6.7 通道丝滑化：一次加密往返顺序执行多步真机动作（最多 8 步），
            // 每步都重新过铁血门禁与各自动作级安全检查，任一步 403 立即中止，绝不绕过门禁。
            "batch" -> {
                val steps = req.optJSONArray("steps")
                if (steps == null || steps.length() == 0 || steps.length() > 8) {
                    return reply(false, action, "batch 需要 1~8 个 steps", 400)
                }
                val allow = setOf(
                    "foreground", "screen", "wait", "back", "home", "scroll", "tap",
                    "swipe", "click_text", "tap_index", "launch", "screenshot", "screencap"
                )
                val results = org.json.JSONArray()
                var okAll = true
                for (i in 0 until steps.length()) {
                    val step = steps.optJSONObject(i)
                        ?: return reply(false, action, "steps[$i] 不是对象", 400)
                    val act = step.optString("action", "").trim().lowercase()
                    if (act !in allow) {
                        return reply(false, action, "steps[$i] 动作 $act 不在批量白名单", 403)
                    }
                    val gateDeny = com.shadow.allthings.debug.DebugGate.check(
                        "POST", "/v1/debug/control", "", step.toString(), emptyMap<String, String>()
                    )
                    if (gateDeny != null) {
                        return reply(false, action, "steps[$i] 铁血门禁拒绝：$gateDeny", 403)
                    }
                    val child = handleDebugControl(step)
                    val denied = child.optInt("code", 200) == 403
                    results.put(child)
                    if (!child.optBoolean("ok", false) || denied) {
                        okAll = false
                        if (denied) {
                            return reply(false, action, "steps[$i] 铁血门禁 403，批量中止", 403,
                                org.json.JSONObject().put("results", results))
                        }
                        break
                    }
                }
                return reply(okAll, action, "批量执行 ${results.length()} 步，全部成功=$okAll",
                    if (okAll) 200 else 400, org.json.JSONObject().put("results", results))
            }
            "foreground" -> return reply(true, action, "前台=$fg · 无障碍=${if (com.shadow.allthings.automation.AccessibilityBridge.isReady()) "已开" else "未开"}", data = org.json.JSONObject().apply {
                put("package", fg)
                put("appPackage", appPkg)
                put("inApp", fg == appPkg || fg.startsWith("$appPkg."))
            })
            "screen" -> {
                guardApp()?.let { return reply(false, action, it, 403) }
                val snap = com.shadow.allthings.automation.AccessibilityBridge.snapshot()
                    ?: return reply(false, action, "抓不到当前屏幕节点", 400)
                val outline = com.shadow.allthings.automation.AccessibilityBridge.screenOutline(120)
                return reply(true, action, "读取屏幕成功：${snap.elements.size} 个节点 · 包名=$fg", data = org.json.JSONObject().apply {
                    put("package", fg)
                    put("nodeCount", snap.elements.size)
                    put("outline", outline)
                })
            }
            "voice_speak" -> {
                val text = req.optString("text", "").trim()
                if (text.isBlank()) return reply(false, action, "text 不能为空", 400)
                if (!::voice.isInitialized) return reply(false, action, "语音模块未初始化", 400)
                if (!settings.voiceEnabled || !com.shadow.allthings.core.CapabilityGuard.isOn("voice_dialog")) {
                    return reply(false, action, "语音开关或语音对话能力卡未开启", 403)
                }
                val done = onMain { voice.speak(text, settings) }
                return reply(done, action, if (done) "已下发语音播报：${text.take(60)}" else "主线程播报超时", if (done) 200 else 500)
            }
            "voice_listen" -> {
                if (!::voice.isInitialized) return reply(false, action, "语音模块未初始化", 400)
                val done = onMain { voice.startListening() }
                return reply(done, action, if (done) "已启动语音听写（可识别=${runCatching { voice.canRecognize() }.getOrDefault(false)}）" else "主线程启动听写超时", if (done) 200 else 500)
            }
            "voice_stop" -> {
                if (!::voice.isInitialized) return reply(false, action, "语音模块未初始化", 400)
                val done = onMain { voice.stopSpeaking(); voice.stopListening() }
                return reply(done, action, if (done) "已停止播报与听写" else "主线程停止超时", if (done) 200 else 500)
            }
            "ask" -> {
                val text = req.optString("text", "").trim()
                if (text.isBlank()) return reply(false, action, "text 不能为空", 400)
                if (com.shadow.allthings.assistant.OmniAssistantHub.organs == null) {
                    return reply(false, action, "助手中枢尚未绑定界面器官，请先在应用内进入主界面", 409)
                }
                var replyText = ""
                val latch = java.util.concurrent.CountDownLatch(1)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    replyText = runCatching {
                        com.shadow.allthings.assistant.OmniAssistantHub.submit(
                            text, com.shadow.allthings.assistant.OmniAssistantHub.Source.TEXT
                        ).text
                    }.getOrElse { "助手中枢异常：${it.message}" }
                    latch.countDown()
                }
                val done = latch.await(25, java.util.concurrent.TimeUnit.SECONDS)
                if (!done) return reply(false, action, "助手中枢处理超时", 504)
                val ok = !replyText.startsWith("助手中枢异常")
                return reply(ok, action, replyText, if (ok) 200 else 500)
            }
            "skill" -> {
                val goal = req.optString("goal", req.optString("text", "")).trim()
                if (goal.isBlank()) return reply(false, action, "goal 不能为空", 400)
                val organs = com.shadow.allthings.assistant.OmniAssistantHub.organs
                    ?: return reply(false, action, "助手中枢尚未绑定界面器官", 409)
                val out = runCatching { organs.runSkillCard(goal) }.getOrNull()
                    ?: return reply(false, action, "未找到匹配技能卡：$goal", 404)
                return reply(true, action, out)
            }
            "wait" -> {
                val ms = req.optLong("ms", 300L).coerceIn(0L, 10_000L)
                Thread.sleep(ms)
                return reply(true, action, "已等待 ${ms}ms")
            }
            // v5.2.1 无线全器官实测：启动任意应用（不受前台门禁限制，只做导航，不触碰支付）
            "launch" -> {
                val target = req.optString("package", req.optString("target", req.optString("app", ""))).trim()
                if (target.isBlank()) return reply(false, action, "launch 需要 package 或 target（应用名/包名）", 400)
                if (!com.shadow.allthings.automation.AccessibilityBridge.isReady()) {
                    return reply(false, action, "无障碍服务未开启，无法启动应用", 403)
                }
                val ok = kotlinx.coroutines.runBlocking { com.shadow.allthings.automation.AccessibilityBridge.launchApp(target) }
                val fgNow = runCatching { com.shadow.allthings.automation.AccessibilityBridge.currentPackage() }.getOrDefault("")
                return reply(
                    ok, action,
                    if (ok) "已启动 $target（当前前台=$fgNow）" else "启动失败：$target",
                    if (ok) 200 else 400,
                    org.json.JSONObject().apply { put("foreground", fgNow); put("target", target) }
                )
            }
            // v5.2.1：真实截屏回传（JPEG base64），供云端做真机全器官实测留证
            "screenshot", "screencap" -> {
                // v5.2.1：默认 720 宽 / 72 质量，避免大图回传把中继拖到超时；可显式传 maxWidth/quality 调。
                val w = req.optInt("maxWidth", req.optInt("width", 720)).coerceIn(240, 1440)
                val q = req.optInt("quality", 72).coerceIn(40, 95)
                val data = com.shadow.allthings.automation.AccessibilityBridge.captureScreenshotBase64(w, q)
                    ?: return reply(false, action, "截屏失败：无障碍未开启 / 系统拒绝 / Android 11 以下不支持", 400)
                return reply(true, action, "已抓取真机截图（${w}px/q$q），base64 ${data.length / 1024}KB", data = org.json.JSONObject().apply {
                    put("mime", "image/jpeg")
                    put("width", w)
                    put("imageBase64", data)
                })
            }
            // v5.2.1：全维度解剖体检（9 系统 + 全部能力卡 + 24 学科 + 89 工具 + 沙箱 + 职业卡 + 知识库 + 大脑 + 三级记忆 + 五页）
            "selftest", "anatomy", "fullcheck", "full_anatomy" -> {
                // 支持 areas=system,card,lab,... 逐区实测；不传则整包跑（真机点按钮走整包）。
                val areaArg = req.optString("areas", req.optString("area", "")).trim()
                val areas = if (areaArg.isBlank()) null else areaArg.split(',').mapNotNull { raw ->
                    com.shadow.allthings.core.AnatomyArea.values().firstOrNull { it.name.equals(raw.trim(), true) }
                }.toSet().takeIf { it.isNotEmpty() }
                val rt = bootRuntime ?: return reply(false, action, "核心运行时未就绪", 503)
                val report = kotlinx.coroutines.runBlocking { com.shadow.allthings.core.FullAnatomyCheck.run(appContext, rt, areas) }
                com.shadow.allthings.core.FullAnatomyCheck.saveLast(appContext, report)
                return reply(
                    report.allGreen, action,
                    report.headLine() + "\n" + report.render().take(2000),
                    if (report.allGreen) 200 else 207,
                    report.toJson()
                )
            }
            // v5.2.1：单系统/单器官状态回读（不跑全量，便于逐条实测）
            "organ" -> {
                val name = req.optString("name", req.optString("id", "")).trim()
                if (name.isBlank()) return reply(false, action, "organ 需要 name/id", 400)
                val rt = bootRuntime ?: return reply(false, action, "核心运行时未就绪", 503)
                val items = kotlinx.coroutines.runBlocking { com.shadow.allthings.core.FullAnatomyCheck.systems(appContext, rt) }
                val item = items.firstOrNull { it.id == name } ?: items.firstOrNull { it.label.contains(name) }
                    ?: return reply(false, action, "未找到器官：$name（可用：${items.joinToString("、") { it.id }}）", 404)
                return reply(item.ok, action, "${item.label}：${item.status} · ${item.detail}", data = org.json.JSONObject().apply {
                    put("id", item.id); put("label", item.label); put("ok", item.ok)
                    put("status", item.status); put("detail", item.detail)
                })
            }
            // v5.2.1：单项能力卡真实探针（云端可逐卡实测）
            "card" -> {
                val id = req.optString("id", req.optString("card", "")).trim()
                if (id.isBlank()) return reply(false, action, "card 需要 id（能力卡 id）", 400)
                val rt = bootRuntime ?: return reply(false, action, "核心运行时未就绪", 503)
                val r = com.shadow.allthings.core.CapabilityProbe.test(id, appContext, rt)
                return reply(r.ok, action, "$id：${r.detail}", if (r.ok) 200 else 400, org.json.JSONObject().apply {
                    put("id", id); put("ok", r.ok); put("detail", r.detail)
                })
            }
            // v5.2.1：单门学科实验室真实实算（可带 engine + query）
            "lab" -> {
                val engine = req.optString("engine", "").trim().ifBlank { null }
                val query = req.optString("query", req.optString("text", "")).trim()
                if (query.isBlank()) return reply(false, action, "lab 需要 query", 400)
                val r = com.shadow.allthings.lab.OmniDisciplineLab.solve(query, engine)
                return reply(
                    r.ok, action,
                    "${r.engine.name}（${r.harness} · ${r.elapsedMs}ms）：${r.output.ifBlank { r.error }}".take(800),
                    if (r.ok) 200 else 400,
                    org.json.JSONObject().apply {
                        put("engine", r.engine.id); put("harness", r.harness)
                        put("elapsedMs", r.elapsedMs); put("output", r.output)
                        put("error", r.error); put("trust", r.trust)
                    }
                )
            }
            // v5.2.1：单项操控工具真实执行（危险工具必须显式 confirm=true，安全内核照常拦截）
            "tool" -> {
                val id = req.optInt("id", -1)
                if (id <= 0) return reply(false, action, "tool 需要 id（1~${com.shadow.allthings.automation.ToolRegistry.tools.size}）", 400)
                val tool = com.shadow.allthings.automation.ToolRegistry.tools.firstOrNull { it.id == id }
                    ?: return reply(false, action, "工具 id 不存在：$id", 404)
                val arg = req.optString("arg", "")
                val confirm = req.optBoolean("confirm", false)
                val rt = bootRuntime ?: return reply(false, action, "核心运行时未就绪", 503)
                val out = kotlinx.coroutines.runBlocking {
                    com.shadow.allthings.automation.ToolRegistry.execute(tool, rt, arg, confirmed = confirm)
                }
                val ok = !out.startsWith("❌") && !out.startsWith("⛔")
                return reply(ok, action, "${tool.id}.${tool.name} → ${out.take(500)}", if (ok) 200 else 400)
            }
            "back", "home", "scroll", "tap", "swipe", "input", "type", "click_text", "tap_index" -> {
                guardApp()?.let { return reply(false, action, it, 403) }
                return when (action) {
                    "back" -> performStep(com.shadow.allthings.data.ActionStep(com.shadow.allthings.data.ActionType.BACK))
                    "home" -> performStep(com.shadow.allthings.data.ActionStep(com.shadow.allthings.data.ActionType.HOME))
                    "scroll" -> performStep(com.shadow.allthings.data.ActionStep(com.shadow.allthings.data.ActionType.SCROLL_FORWARD))
                    "tap" -> {
                        val x = req.optInt("x", -1)
                        val y = req.optInt("y", -1)
                        if (x < 0 || y < 0) return reply(false, action, "tap 需要合法 x/y 坐标", 400)
                        performStep(com.shadow.allthings.data.ActionStep(com.shadow.allthings.data.ActionType.TAP_POINT, x = x, y = y))
                    }
                    "swipe" -> {
                        val x1 = req.optInt("x1", -1)
                        val y1 = req.optInt("y1", -1)
                        val x2 = req.optInt("x2", -1)
                        val y2 = req.optInt("y2", -1)
                        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return reply(false, action, "swipe 需要合法 x1/y1/x2/y2", 400)
                        val dur = req.optLong("durationMs", 320L).coerceIn(80L, 3000L)
                        performStep(com.shadow.allthings.data.ActionStep(
                            com.shadow.allthings.data.ActionType.SWIPE,
                            x = x1, y = y1, value = "${x2 - x1},${y2 - y1}", durationMs = dur
                        ))
                    }
                    "input", "type" -> {
                        val text = req.optString("text", "")
                        if (text.isBlank()) return reply(false, action, "input/type 需要 text", 400)
                        performStep(com.shadow.allthings.data.ActionStep(com.shadow.allthings.data.ActionType.INPUT_TEXT, value = text))
                    }
                    "click_text" -> {
                        val text = req.optString("text", "").trim()
                        if (text.isBlank()) return reply(false, action, "click_text 需要 text", 400)
                        performStep(com.shadow.allthings.data.ActionStep(com.shadow.allthings.data.ActionType.TAP_TEXT, target = text))
                    }
                    else -> {
                        val index = req.optInt("index", -1)
                        if (index < 0) return reply(false, action, "tap_index 需要 index", 400)
                        val (ok, detail) = kotlinx.coroutines.runBlocking { com.shadow.allthings.automation.AccessibilityBridge.tapIndex(index) }
                        reply(ok, action, detail, if (ok) 200 else 400)
                    }
                }
            }
            else -> return reply(false, action, "未知接管动作：$action", 400)
        }
    }

    /**
     * 后台点火：知识库索引与预置技能包写入互不阻塞主线程。
     * 两个任务都吃 SQLite 写盘，串行执行但都在重算力池里，UI 侧靠 [warmupDone] 刷新。
     */
    private fun warmUp() {
        val mirrorReady = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { knowledge.isMirrorReady() }.getOrDefault(false)
        scope.launch(HeavyWork.dispatcher) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { knowledge.bootstrap() }
                .onFailure { Log.w("AppGraph", "知识库索引失败", it) }
            // 只读系统镜像直挂：不再运行期灌库；缺失镜像直接报错，彻底删除回退灌库链
            if (mirrorReady) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                    val total = knowledge.mirrorTotalFast()
                    kbLoaded.value = total
                    kbTargetTotal.value = total
                    kbProgress.value = 1f
                    kbError.value = ""
                }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { chatbook.bootstrap() }
            } else {
                kbError.value = "只读系统镜像未就绪：请确认安装包完整后重新安装"
                Log.e("AppGraph", "只读系统镜像缺失，已禁用回退灌库")
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { com.shadow.allthings.data.SeedSkills.install(memory, workflows, settings) }
                .onFailure { Log.w("AppGraph", "预置技能包注入失败", it) }
            // 全量技能库：镜像已直挂时 ensureImported 立即返回；否则回退流式导入
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                dex.ensureImported { done, total ->
                    val ratio = if (total > 0) done.toFloat() / total else 0f
                    dexProgress.value = ratio.coerceIn(0f, 1f)
                }
            }.onFailure { Log.w("AppGraph", "全量技能库导入失败", it) }
            com.shadow.allthings.bus.NerveBus.emit(
                com.shadow.allthings.bus.NerveBus.Kind.BOOT, "AppGraph", "七大知识库/百科/技能库点火完成"
            )
            dexProgress.value = 1f
            warmupDone.value = true
            // v5.2.1：预热视觉模板 / ASR 声学字典 / 知识检索页缓存（检索压进 200ms 内）
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
                bootRuntime?.let { com.shadow.allthings.core.BootPreheat.run(appContext, it) }
            }.onFailure { Log.w("AppGraph", "启动预热失败", it) }
            // 主动关怀：低电量 / 长时间未互动，本地轮询，只在必要时打扰一次
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") { com.shadow.allthings.care.ProactiveWatcher.start(appContext) }
                .onFailure { Log.w("AppGraph", "主动关怀启动失败", it) }
        }
    }

    fun safeInit(context: Context): Boolean {
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowApp") {
            val rt = bootRuntime ?: dagger.hilt.android.EntryPointAccessors
                .fromApplication(context.applicationContext, ShadowRuntimeEntryPoint::class.java)
                .shadowRuntime()
            init(context, rt)
            true
        }.getOrDefault(false)
    }
}
