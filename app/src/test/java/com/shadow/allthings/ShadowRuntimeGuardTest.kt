package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 F3：依赖注入收口守卫。
 *
 * 目标：UI 层（ShadowViewModel）彻底切断对 `AppGraph` 静态单例的编译期依赖，
 * 改为构造注入 `ShadowRuntime`；后续逐域把 `ShadowRuntime` 的转发替换为 Hilt 直接构建，
 * 直到 `AppGraph` 整体退场。本测试卡住"不得回流"的底线。
 */
class ShadowRuntimeGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun runtime(): String = read("app/src/main/java/com/shadow/allthings/core/ShadowRuntime.kt")

    private fun vm(): String = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")

    @Test
    fun `ShadowRuntime 必须是 Hilt 单例构造注入容器`() {
        val rt = runtime()
        assertTrue("必须是 @Singleton", rt.contains("@Singleton"))
        assertTrue("必须走构造注入", rt.contains("@Inject constructor("))
        assertTrue("必须由 Hilt 提供 ApplicationContext", rt.contains("@ApplicationContext val appContext: Context"))
        assertFalse("容器自身不得声明可变字段（禁止 new 状态）", Regex("^\\s+var\\s", RegexOption.MULTILINE).containsMatchIn(rt))
        assertFalse("容器不得持有 lateinit 状态", rt.contains("lateinit var"))
    }

    @Test
    fun `ShadowViewModel 必须通过构造注入拿到 ShadowRuntime 且不再引用 AppGraph`() {
        val src = vm()
        assertTrue("构造参数必须注入 ShadowRuntime", src.contains("private val appRuntime: ShadowRuntime"))
        assertTrue("必须 import ShadowRuntime", src.contains("import com.shadow.allthings.core.ShadowRuntime"))
        assertFalse("ViewModel 不得再直接引用 AppGraph 静态单例", src.contains("AppGraph"))
        assertTrue("必须保留 ready 守卫（冷启动未就绪时不访问 lateinit 依赖）", src.contains("appRuntime.ready"))
        assertTrue("写入本机权重必须走容器事件方法", src.contains("appRuntime.setLocalGgufOverride("))
    }

    @Test
    fun `ShadowDiModule 不再向全应用暴露 AppGraph 单例`() {
        val di = read("app/src/main/java/com/shadow/allthings/core/ShadowDiModule.kt")
        assertFalse("不得再提供 AppGraph 单例", di.contains("provideAppGraph"))
        assertFalse("不得再 import AppGraph", di.contains("AppGraph ="))
    }

    @Test
    fun `五个页面只读 UiState 不得直连注入容器或静态单例`() {
        val pages = listOf("Subject", "Knowledge", "Link", "Arsenal", "Browser")
        for (p in pages) {
            val src = read("app/src/main/java/com/shadow/allthings/ui/pages/${p}Screen.kt")
            assertFalse("$p 页面不得直连 ShadowRuntime", src.contains("ShadowRuntime"))
            assertFalse("$p 页面不得直连 AppGraph", src.contains("AppGraph"))
        }
    }

    @Test
    fun `Compose 与控制器层不再直连 AppGraph，改走注入运行时`() {
        val activity = read("app/src/main/java/com/shadow/allthings/ui/MainActivity.kt")
        assertFalse("MainActivity 不得直连 AppGraph", activity.contains("AppGraph"))
        assertTrue("MainActivity 必须注入 ShadowRuntime", activity.contains("@Inject") && activity.contains("lateinit var appRuntime: ShadowRuntime"))
        assertTrue("根部必须提供 CompositionLocal", activity.contains("CompositionLocalProvider(LocalShadowRuntime provides appRuntime)"))
        assertTrue("启动装配必须走注入运行时", activity.contains("appRuntime.init("))

        for (rel in listOf(
            "ui/components/ModelBrainSection.kt",
            "ui/components/SensesConsole.kt"
        )) {
            val src = read("app/src/main/java/com/shadow/allthings/${rel}")
            assertFalse("$rel 不得直连 AppGraph", src.contains("AppGraph"))
            assertTrue("$rel 必须从 CompositionLocal 读取运行时", src.contains("LocalShadowRuntime.current"))
        }

        val backup = read("app/src/main/java/com/shadow/allthings/ui/controllers/BackupController.kt")
        assertFalse("BackupController 不得直连 AppGraph", backup.contains("AppGraph"))
        assertTrue("BackupController 必须为 Hilt 单例类", backup.contains("@Singleton") && backup.contains("@Inject constructor("))
        assertFalse("BackupController 不得再是全局 object", backup.contains("object BackupController"))
        assertTrue("ShadowViewModel 必须注入备份控制器", vm().contains("lateinit var backupController"))

        val acceptance = read("app/src/main/java/com/shadow/allthings/diagnostics/DeviceAcceptanceCenter.kt")
        assertFalse("DeviceAcceptanceCenter 不得直连 AppGraph", acceptance.contains("AppGraph"))
        assertTrue("探查器必须接收注入运行时", acceptance.contains("fun default(") && acceptance.contains("runtime?.ready"))
        assertTrue("ViewModel 必须把运行时传入验收中心", vm().contains("DeviceAcceptanceCenter(appRuntime)"))
    }

    @Test
    fun `解剖检查与诊断导出及动作链不再直连 AppGraph`() {
        val anatomy = read("app/src/main/java/com/shadow/allthings/core/FullAnatomyCheck.kt")
        assertFalse("FullAnatomyCheck/BootPreheat 不得再引用 AppGraph", anatomy.contains("AppGraph"))
        assertTrue("run 必须接收注入运行时", anatomy.contains("suspend fun run(\n        context: Context,\n        runtime: ShadowRuntime,"))
        assertTrue("systems 必须接收注入运行时", anatomy.contains("suspend fun systems(context: Context, runtime: ShadowRuntime)"))
        assertTrue("BootPreheat.run 必须接收注入运行时", anatomy.contains("fun run(context: Context, runtime: ShadowRuntime)"))

        val exporter = read("app/src/main/java/com/shadow/allthings/diagnostics/DiagnosticsExporter.kt")
        assertFalse("DiagnosticsExporter 不得再引用 AppGraph", exporter.contains("AppGraph"))
        assertTrue("DiagnosticsExporter 必须注入运行时", exporter.contains("private val runtime: ShadowRuntime"))

        val chain = read("app/src/main/java/com/shadow/allthings/automation/ActionChainExecutor.kt")
        assertFalse("ActionChainExecutor 不得再引用 AppGraph", chain.contains("AppGraph"))
        assertTrue("ActionChainExecutor 必须注入运行时", chain.contains("private val appRuntime: com.shadow.allthings.core.ShadowRuntime"))

        val app = read("app/src/main/java/com/shadow/allthings/core/ShadowApp.kt")
        assertTrue("启动装配必须接收注入运行时", app.contains("fun init(context: Context, runtime: ShadowRuntime)"))
        assertTrue("后台入口必须通过 Hilt EntryPoint 取运行时", app.contains("ShadowRuntimeEntryPoint::class.java"))
        assertTrue("EntryPoint 必须存在", File(repoRoot(), "app/src/main/java/com/shadow/allthings/core/ShadowRuntimeEntryPoint.kt").isFile)
    }

    @Test
    fun `核心基础服务与后台入口注入运行时且不再直连 AppGraph`() {
        val expected = mapOf(
            "diagnostics/SelfAuditAndHealEngine.kt" to listOf(
                "suspend fun run(context: Context, runtime: ShadowRuntime, heal: Boolean = true)",
                "fun collect(runtime: ShadowRuntime, context: Context? = null)",
                "fun maybeRunOnChargingIdle(context: Context, runtime: ShadowRuntime)"
            ),
            "knowledge/AutoDistiller.kt" to listOf(
                "fun run(context: Context, runtime: ShadowRuntime, force: Boolean = false)",
                "fun maybeRunOnNetwork(context: Context, runtime: ShadowRuntime"
            ),
            "dream/Dreamkeeper.kt" to listOf(
                "fun run(context: Context, runtime: ShadowRuntime, force: Boolean = false)"
            ),
            "core/CoreBase.kt" to listOf(
                "fun modules(runtime: ShadowRuntime)",
                "fun report(runtime: ShadowRuntime)",
                "fun coreChainAvailable(runtime: ShadowRuntime)"
            ),
            "core/CapabilityProbe.kt" to listOf(
                "fun test(id: String, context: Context, runtime: ShadowRuntime)"
            ),
            "core/GlobalUiActions.kt" to listOf(
                "fun readCounts(runtime: ShadowRuntime)",
                "suspend fun refresh(runtime: ShadowRuntime)",
                "suspend fun handshake(context: Context, runtime: ShadowRuntime)"
            ),
            "core/ShadowRuntimeEntryPoint.kt" to listOf(
                "fun runtimeFrom(context: Context): ShadowRuntime"
            ),
            "workflow/Receivers.kt" to listOf(
                "val runtime = runtimeFrom(context)",
                "runtime.ensureInit(context)"
            ),
            "core/expert/ExpertCenterRepository.kt" to listOf(
                "private val runtime: com.shadow.allthings.core.ShadowRuntime"
            )
        )
        for ((rel, needles) in expected) {
            val src = read("app/src/main/java/com/shadow/allthings/$rel")
            assertFalse("$rel 不得再直连 AppGraph", src.contains("AppGraph"))
            for (n in needles) assertTrue("$rel 必须包含注入签名：$n", src.contains(n))
        }
        val workbench = read("app/src/main/java/com/shadow/allthings/core/expert/ExpertWorkbench.kt")
        assertFalse("ExpertWorkbench 不得再直连 AppGraph", workbench.contains("AppGraph"))
        assertTrue("ExpertWorkbench.run 必须接收注入运行时",
            workbench.contains("suspend fun run(context: Context, runtime: ShadowRuntime, entry: ExpertEntry, input: String)"))
        val registry = read("app/src/main/java/com/shadow/allthings/ui/MainActivity.kt")
        assertTrue(registry.contains("CompositionLocalProvider(LocalShadowRuntime provides appRuntime)"))
    }

    @Test
    fun `后台服务与广播入口统一经 Hilt 入口取运行时`() {
        val files = listOf(
            "workflow/AutomationWorker.kt",
            "workflow/AutomationEventBridge.kt",
            "workflow/ShadowForegroundService.kt",
            "ime/ShadowImeService.kt",
            "voice/HandsFreeService.kt",
            "autonomy/AutonomousLifeWorker.kt",
            "memory/MemoryNewsWorker.kt",
            "care/ProactiveWatcher.kt",
            "automation/ShadowAccessibilityService.kt"
        )
        for (rel in files) {
            val src = read("app/src/main/java/com/shadow/allthings/$rel")
            assertFalse("$rel 不得再直连 AppGraph", src.contains("AppGraph"))
            assertTrue("$rel 必须经 Hilt 入口取运行时", src.contains("runtimeFrom("))
        }
    }

    @Test
    fun `迁移遥测传感器通知硬件桥与专家数据源不再直连 AppGraph`() {
        val files = listOf(
            "migrate/SoulMigrator.kt",
            "link/SensorWhisperHub.kt",
            "care/NotificationBrainRuntime.kt",
            "care/NotificationBrainService.kt",
            "core/expert/ExpertAndroidSource.kt",
            "link/HardwareToolBridge.kt",
            "omni/OmniOrganism.kt",
            "widget/LifeWidgetProvider.kt",
            "ui/components/ApexMechaCore.kt"
        )
        for (rel in files) {
            val src = read("app/src/main/java/com/shadow/allthings/$rel")
            assertFalse("$rel 不得再直连 AppGraph", src.contains("AppGraph"))
        }
        val source = read("app/src/main/java/com/shadow/allthings/core/expert/ExpertAndroidSource.kt")
        assertTrue("ExpertAndroidSource 必须注入运行时", source.contains("private val runtime: ShadowRuntime"))
        val hub = read("app/src/main/java/com/shadow/allthings/link/SensorWhisperHub.kt")
        assertTrue("SensorWhisperHub 必须在 start 时绑定运行时", hub.contains("runtimeFrom(context.applicationContext)"))
        val bridge = read("app/src/main/java/com/shadow/allthings/link/HardwareToolBridge.kt")
        assertTrue("HardwareToolBridge 必须提供运行时注入入口", bridge.contains("fun attach(runtime: ShadowRuntime)"))
        val organism = read("app/src/main/java/com/shadow/allthings/omni/OmniOrganism.kt")
        assertTrue("OmniOrganism 快照必须接收注入运行时", organism.contains("fun snapshot(runtime: ShadowRuntime? = null)"))
    }

    @Test
    fun `能力总闸无障碍桥本地脑感知与进化引擎不再直连 AppGraph`() {
        val files = listOf(
            "core/CapabilityGuard.kt",
            "automation/AccessibilityBridge.kt",
            "dialog/LocalBrain.kt",
            "perception/PerceptionHub.kt",
            "core/evolution/EvolutionEngine.kt"
        )
        for (rel in files) {
            val src = read("app/src/main/java/com/shadow/allthings/$rel")
            assertFalse("$rel 不得再直连 AppGraph", src.contains("AppGraph"))
        }
        val bridge = read("app/src/main/java/com/shadow/allthings/automation/AccessibilityBridge.kt")
        assertTrue("无障碍桥必须由装配层注入结构记忆查找器", bridge.contains("var uiMemoryProvider"))
        val hub = read("app/src/main/java/com/shadow/allthings/perception/PerceptionHub.kt")
        assertTrue("感知中枢必须接收注入运行时", hub.contains("suspend fun observe(deepVision: Boolean = true, runtime: ShadowRuntime? = null)"))
        val brain = read("app/src/main/java/com/shadow/allthings/dialog/LocalBrain.kt")
        assertTrue("本地主脑必须注入运行时", brain.contains("private val runtime: com.shadow.allthings.core.ShadowRuntime? = null"))
        val evo = read("app/src/main/java/com/shadow/allthings/core/evolution/EvolutionEngine.kt")
        assertTrue("进化引擎私有模式判定必须走注入运行时", evo.contains("private fun netBlocked(runtime: com.shadow.allthings.core.ShadowRuntime?)"))
        val senses = read("app/src/main/java/com/shadow/allthings/ui/components/SensesConsole.kt")
        assertTrue("感知控制台必须把运行时传给探针", senses.contains("PerceptionHub.observe(deepVision = true, runtime = rt)"))
    }

    @Test
    fun `工具注册表MCP服务自动网补与视觉中枢不再直连 AppGraph`() {
        val files = listOf(
            "automation/ToolRegistry.kt",
            "mcp/McpServer.kt",
            "core/OmniNetAutoSync.kt",
            "vision/VisionHub.kt"
        )
        for (rel in files) {
            val src = read("app/src/main/java/com/shadow/allthings/$rel")
            assertFalse("$rel 不得再直连 AppGraph", src.contains("AppGraph"))
        }
        val registry = read("app/src/main/java/com/shadow/allthings/automation/ToolRegistry.kt")
        assertTrue("工具执行必须接收注入运行时",
            registry.contains("suspend fun execute(\n        tool: ShadowTool,\n        runtime: ShadowRuntime,"))
        val mcp = read("app/src/main/java/com/shadow/allthings/mcp/McpServer.kt")
        assertTrue("MCP 启动入口必须可注入运行时", mcp.contains("fun start(port: Int, token: String, runtime: com.shadow.allthings.core.ShadowRuntime? = null)"))
        val auto = read("app/src/main/java/com/shadow/allthings/core/OmniNetAutoSync.kt")
        assertTrue("自动网补入口必须接收注入运行时", auto.contains("runtime: ShadowRuntime? = null"))
        val vision = read("app/src/main/java/com/shadow/allthings/vision/VisionHub.kt")
        assertTrue("视觉中枢必须提供运行时注入入口", vision.contains("fun attach(runtime: ShadowRuntime)"))
    }

    @Test
    fun `收尾批次行业自检路由挂机代聊工具总线局域网共享学科符号内核均不再直连 AppGraph`() {
        val files = listOf(
            "omni/IndustryCoverageAudit.kt",
            "omni/StructuredRoutePlanner.kt",
            "omni/OmniGold100kEngine.kt",
            "omni/ShadowToolCallBus.kt",
            "skill/CrossDeviceSkillAdapter.kt",
            "sensing/EnvOmniHub.kt",
            "game/GameRunner.kt",
            "chatbridge/ImAutoReply.kt",
            "link/LanQuickShare.kt",
            "lab/UniversalDisciplineEngine.kt",
            "core/BackgroundJobs.kt",
            "cas/CasEngine.kt"
        )
        for (rel in files) {
            val src = read("app/src/main/java/com/shadow/allthings/$rel")
            assertFalse("$rel 不得再直连 AppGraph", src.contains("AppGraph"))
        }
        val audit = read("app/src/main/java/com/shadow/allthings/omni/IndustryCoverageAudit.kt")
        assertTrue("行业覆盖自检必须接收注入运行时", audit.contains("fun run(context: Context, runtime: ShadowRuntime): Result"))
        val route = read("app/src/main/java/com/shadow/allthings/omni/StructuredRoutePlanner.kt")
        assertTrue("结构化路由环境必须接收注入运行时", route.contains("fun fromRuntime(runtime: ShadowRuntime? = null): RouteEnvironment"))
        val game = read("app/src/main/java/com/shadow/allthings/game/GameRunner.kt")
        assertTrue("挂机执行器必须注入运行时", game.contains("private val runtime: ShadowRuntime? = null"))
        val cross = read("app/src/main/java/com/shadow/allthings/skill/CrossDeviceSkillAdapter.kt")
        assertTrue("跨端执行入口必须可注入运行时", cross.contains("runtime: com.shadow.allthings.core.ShadowRuntime? = null"))
        val bus = read("app/src/main/java/com/shadow/allthings/omni/ShadowToolCallBus.kt")
        assertTrue("工具依赖装配必须可注入运行时", bus.contains("runtime: com.shadow.allthings.core.ShadowRuntime? = null"))
        val app = read("app/src/main/java/com/shadow/allthings/core/ShadowApp.kt")
        assertTrue("装配层必须注入全学科总引擎运行时", app.contains("UniversalDisciplineEngine.attach(runtime)"))
        assertTrue("装配层必须注入符号内核运行时", app.contains("CasEngine.attach(runtime)"))
        // 全量词边界扫描：除容器（ShadowRuntime）与装配（ShadowApp）外，主源码不得再有 AppGraph 静态引用
        val mainDir = File(repoRoot(), "app/src/main/java")
        val offenders = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.name != "ShadowRuntime.kt" && it.name != "ShadowApp.kt" }
            .filter { Regex("\\bAppGraph\\b").containsMatchIn(it.readText(Charsets.UTF_8)) }
            .map { it.relativeTo(mainDir).path }.toList()
        assertTrue("除容器与装配外不得再有 AppGraph 静态引用：$offenders", offenders.isEmpty())
    }

    @Test
    fun `容器转发面只做单点转发且规模受控`() {
        val rt = runtime()
        val forwarders = Regex("get\\(\\) = AppGraph\\.").findAll(rt).count()
        assertTrue("转发成员应覆盖 ViewModel 现有依赖（实测 $forwarders）", forwarders >= 50)
        assertTrue("注入上下文必须来自 Hilt 而非 AppGraph", rt.contains("@ApplicationContext val appContext"))
        assertFalse("不得在容器内直接构造仓库", rt.contains("Repository("))
    }
}
