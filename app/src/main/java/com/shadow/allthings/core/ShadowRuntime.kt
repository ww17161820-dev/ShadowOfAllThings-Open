package com.shadow.allthings.core

import android.content.Context
import com.shadow.allthings.automation.ActionChainExecutor
import com.shadow.allthings.data.AutomationMemoryRepository
import com.shadow.allthings.data.ChatRepository
import com.shadow.allthings.data.DeviceRepository
import com.shadow.allthings.data.KnowledgeRepository
import com.shadow.allthings.data.ShadowDb
import com.shadow.allthings.data.WorkflowRepository
import com.shadow.allthings.dialog.Brain
import com.shadow.allthings.dialog.NetworkSentinel
import com.shadow.allthings.dialog.VoiceIo
import com.shadow.allthings.link.LinkAdapter
import com.shadow.allthings.script.ScriptSandbox
import com.shadow.allthings.skill.SkillMiner
import com.shadow.allthings.swarm.ResourceGuard
import com.shadow.allthings.workflow.AlarmScheduler
import com.shadow.allthings.workflow.WorkflowEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 批次 F3：依赖注入运行时容器。
 *
 * 为什么需要这一层：全应用 60+ 个文件、近千处直接读 `AppGraph` 静态单例，ViewModel 里就占了 400+ 处。
 * 一步把所有装配改成 Hilt `@Provides` 风险过大（`AppGraph.init` 在首帧之后由 LaunchedEffect 异步执行，
 * 提前求值会 NPE），因此采用官方推荐的绞杀者模式（strangler）：
 *
 * 1. 先切断 UI 层对 `AppGraph` 的编译期静态依赖——`ShadowViewModel` 只通过构造注入拿到 [ShadowRuntime]；
 * 2. [ShadowRuntime] 的每个属性当前转发到 `AppGraph` 的对应字段，运行期语义与改造前完全一致；
 * 3. 后续逐域把这些 getter 换成 Hilt 直接构建的实例，一个域迁完删一个转发，
 *    等最后一个转发删掉，`AppGraph` 即可整体退场（守卫测试 `ShadowRuntimeGuardTest` 卡住不得回流）。
 *
 * 访问语义：`lateinit` 字段未初始化时访问抛 [UninitializedPropertyAccessException]，
 * 与改造前直接读 `AppGraph.xxx` 完全一致；所有调用点仍由 `runtime.ready` 守卫。
 */
@Singleton
class ShadowRuntime @Inject constructor(
    @ApplicationContext val appContext: Context
) {

    val ready: Boolean
        get() = AppGraph.ready

    /** 启动装配入口（异步首帧后执行）：UI 不再直接触碰 AppGraph.init。 */
    fun init(context: Context) {
        AppGraph.init(context, this)
    }

    /** 未初始化时为 null；供需要「可空 Context」语义的组件使用。 */
    fun appContextOrNull(): Context? = AppGraph.appContextOrNull()

    val modelInstaller: com.shadow.allthings.model.ModelInstaller
        get() = AppGraph.modelInstaller

    val bootErrors: List<String>
        get() = AppGraph.bootErrors

    val dexProgress: kotlinx.coroutines.flow.MutableStateFlow<Float>
        get() = AppGraph.dexProgress

    val kbError: kotlinx.coroutines.flow.MutableStateFlow<String>
        get() = AppGraph.kbError

    val warmupDone: kotlinx.coroutines.flow.MutableStateFlow<Boolean>
        get() = AppGraph.warmupDone

    val toolCallDeps: com.shadow.allthings.omni.ShadowToolDeps?
        get() = AppGraph.toolCallDeps

    val localGgufOverride: com.shadow.allthings.dialog.NativeBrainRuntime?
        get() = AppGraph.localGgufOverride

    /** 事件上行：切换本机 .gguf 权重运行时（唯一写入点，取代外部直接改 AppGraph 字段）。 */
    fun setLocalGgufOverride(runtime: com.shadow.allthings.dialog.NativeBrainRuntime?) {
        AppGraph.localGgufOverride = runtime
    }

    fun causalSubgraphFor(query: String): com.shadow.allthings.graph.CausalSubgraph? =
        AppGraph.causalSubgraphFor(query)

    fun reloadSearchRouter() {
        AppGraph.reloadSearchRouter()
    }

    val a2a: com.shadow.allthings.a2a.A2aServer?
        get() = AppGraph.a2a
    val alarms: AlarmScheduler
        get() = AppGraph.alarms
    val asr: com.shadow.allthings.speech.NativeChineseAsrEngine
        get() = AppGraph.asr
    val autobiography: com.shadow.allthings.life.autobiography.AutobiographyEngine
        get() = AppGraph.autobiography
    val ble: com.shadow.allthings.link.BleBridge?
        get() = AppGraph.ble
    val brain: Brain
        get() = AppGraph.brain
    val btHid: com.shadow.allthings.link.BluetoothHidController?
        get() = AppGraph.btHid
    val careers: com.shadow.allthings.data.CareerCardRepository
        get() = AppGraph.careers
    val causalGraph: com.shadow.allthings.graph.CausalKnowledgeGraph
        get() = AppGraph.causalGraph
    val chain: ActionChainExecutor
        get() = AppGraph.chain
    val chatbook: com.shadow.allthings.data.ChatbookRepository
        get() = AppGraph.chatbook
    val chats: ChatRepository
        get() = AppGraph.chats
    val codeSmith: com.shadow.allthings.codegen.LocalCodeSmith
        get() = AppGraph.codeSmith
    val crossAppMemory: com.shadow.allthings.memory.CrossAppMemoryGraph
        get() = AppGraph.crossAppMemory
    val db: ShadowDb
        get() = AppGraph.db
    val debugBridge: com.shadow.allthings.debug.EphemeralRemoteDebugBridge
        get() = AppGraph.debugBridge
    val devices: DeviceRepository
        get() = AppGraph.devices
    val deviceTemplates: com.shadow.allthings.runtime.DeviceTemplateStore
        get() = AppGraph.deviceTemplates
    val dex: com.shadow.allthings.data.SkillDex
        get() = AppGraph.dex
    val diagnostics: com.shadow.allthings.diagnostics.DiagnosticsExporter
        get() = AppGraph.diagnostics
    val digitalHuman: com.shadow.allthings.digital.DigitalHumanAssembler
        get() = AppGraph.digitalHuman
    val engine: WorkflowEngine
        get() = AppGraph.engine
    val grab: com.shadow.allthings.grab.MediaGrabber?
        get() = AppGraph.grab
    val guard: ResourceGuard
        get() = AppGraph.guard
    val ha: com.shadow.allthings.link.HomeAssistantClient
        get() = AppGraph.ha
    val haSocket: com.shadow.allthings.link.HaWebSocket
        get() = AppGraph.haSocket
    val knowledge: KnowledgeRepository
        get() = AppGraph.knowledge
    val lifeKernel: com.shadow.allthings.living.DoctorLifeKernel
        get() = AppGraph.lifeKernel
    val lifeMemory: com.shadow.allthings.life.LifeMemoryStore
        get() = AppGraph.lifeMemory
    val link: LinkAdapter
        get() = AppGraph.link
    val liveConfig: com.shadow.allthings.debug.LiveRuntimeConfig
        get() = AppGraph.liveConfig
    val living: com.shadow.allthings.living.WorldLivingOs
        get() = AppGraph.living
    val mdns: com.shadow.allthings.link.MdnsDiscovery
        get() = AppGraph.mdns
    val memory: AutomationMemoryRepository
        get() = AppGraph.memory
    val memoryFlow: com.shadow.allthings.memory.MemoryFlow
        get() = AppGraph.memoryFlow
    val miner: SkillMiner
        get() = AppGraph.miner
    val mqtt: com.shadow.allthings.link.MqttBridge?
        get() = AppGraph.mqtt
    val naturalVoice: com.shadow.allthings.voice.NaturalVoiceModule
        get() = AppGraph.naturalVoice
    val network: NetworkSentinel
        get() = AppGraph.network
    val ros2: com.shadow.allthings.link.RosbridgeClient?
        get() = AppGraph.ros2
    val runtimeAdapters: com.shadow.allthings.runtime.RuntimeAdapterRegistry
        get() = AppGraph.runtimeAdapters
    val sandbox: ScriptSandbox
        get() = AppGraph.sandbox
    val searchRouter: com.shadow.allthings.search.SearchRouter
        get() = AppGraph.searchRouter
    val settings: SettingsStore
        get() = AppGraph.settings
    val skillTemplates: com.shadow.allthings.runtime.SkillTemplateStore
        get() = AppGraph.skillTemplates
    val soulStore: com.shadow.allthings.living.LivingSoulStore
        get() = AppGraph.soulStore
    val swarmDag: com.shadow.allthings.swarm.SwarmDagRunner
        get() = AppGraph.swarmDag
    val templates: com.shadow.allthings.vision.TemplateStore
        get() = AppGraph.templates
    val terminalHub: com.shadow.allthings.terminal.GlobalOsTerminalHub
        get() = AppGraph.terminalHub
    val trainingLoop: com.shadow.allthings.training.WeightlessTrainingLoop
        get() = AppGraph.trainingLoop
    val uiMemory: com.shadow.allthings.memory.UiStructureMemory?
        get() = AppGraph.uiMemory
    val usb: com.shadow.allthings.link.UsbBridge?
        get() = AppGraph.usb
    val voice: VoiceIo
        get() = AppGraph.voice
    val webResearch: com.shadow.allthings.research.WebResearchOrchestrator
        get() = AppGraph.webResearch
    val workflows: WorkflowRepository
        get() = AppGraph.workflows

    val vault: KeystoreVault
        get() = AppGraph.vault
    val planner: com.shadow.allthings.swarm.TaskPlanner
        get() = AppGraph.planner
    val tasks: com.shadow.allthings.data.TaskRepository
        get() = AppGraph.tasks
    val scope: kotlinx.coroutines.CoroutineScope
        get() = AppGraph.scope
    val promotion: com.shadow.allthings.knowledge.KnowledgePromotion
        get() = AppGraph.promotion

    /** 后台入口（广播 / Worker）兜底装配：已就绪时直接返回 true，语义与 AppGraph.safeInit 一致。 */
    fun ensureInit(context: Context): Boolean = AppGraph.safeInit(context)

    /** Keystore 自愈重开加密库后回写装配层引用（唯一写入口）。 */
    fun replaceDb(newDb: ShadowDb) {
        AppGraph.db = newDb
    }

    /** 硬件桥在运行期懒构造后回写装配层引用（唯一写入口）。 */
    fun setUsbBridge(bridge: com.shadow.allthings.link.UsbBridge?) {
        AppGraph.usb = bridge
    }

    fun setBleBridge(bridge: com.shadow.allthings.link.BleBridge?) {
        AppGraph.ble = bridge
    }

    fun setMqttBridge(bridge: com.shadow.allthings.link.MqttBridge?) {
        AppGraph.mqtt = bridge
    }

    fun setBtHid(controller: com.shadow.allthings.link.BluetoothHidController?) {
        AppGraph.btHid = controller
    }

    val lanShare: com.shadow.allthings.link.LanQuickShareHub?
        get() = AppGraph.lanShare

    val syncMerge: com.shadow.allthings.omni.LocalSyncMerge
        get() = AppGraph.syncMerge

    val world: com.shadow.allthings.world.UiWorldModel
        get() = AppGraph.world
    val tournament: com.shadow.allthings.skill.SkillTournament
        get() = AppGraph.tournament
    val memoryEvolution: com.shadow.allthings.memory.MemoryEvolutionCenter
        get() = AppGraph.memoryEvolution
    val worldReady: Boolean
        get() = AppGraph.worldReady
    val livingReady: Boolean
        get() = AppGraph.livingReady
    val voiceReady: Boolean
        get() = AppGraph.voiceReady
    val asrReady: Boolean
        get() = AppGraph.asrReady
    val templatesReady: Boolean
        get() = AppGraph.templatesReady
    val knowledgeReady: Boolean
        get() = AppGraph.knowledgeReady
    val memoryEvolutionReady: Boolean
        get() = AppGraph.memoryEvolutionReady
    val dexReady: Boolean
        get() = AppGraph.dexReady
    val careersReady: Boolean
        get() = AppGraph.careersReady
    val chatbookReady: Boolean
        get() = AppGraph.chatbookReady
    val sandboxReady: Boolean
        get() = AppGraph.sandboxReady
    val networkReady: Boolean
        get() = AppGraph.networkReady
}
