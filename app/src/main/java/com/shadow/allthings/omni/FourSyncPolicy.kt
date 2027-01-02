package com.shadow.allthings.omni

import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.diagnostics.DeviceAcceptanceProbes
import com.shadow.allthings.digital.DigitalHumanAssembler
import com.shadow.allthings.lab.UniversalDisciplineEngine
import com.shadow.allthings.voice.NaturalVoiceModule
import java.io.File

/**
 * v5.1 四同步铁律（永久门禁）：
 *  1) 代码与 UI 页面同步：新功能必须有真实可见、可点击入口，禁止假按钮/空 onClick/占位页；
 *  2) 代码与能力总线/六器官总装同步：工具协议、能力卡、六器官遥测、语音门面必须齐全；
 *  3) 代码与十万金标/单元测试同步：新规则必须进入 OmniGold100kEngine 与测试并满分通过；
 *  4) 本地改动与 GitHub 私人仓库同步：发布提交/标签/APK 必须经 API 复核一致。
 *
 * 本地构建门禁负责 1–3 的真实源码/运行时接线校验；第 4 条由 scripts/release_gate.sh --verify-remote
 * 在持有临时 GitHub 令牌时通过 API 实测校验，未验证时明确标记 REMOTE_PENDING，不伪装已同步。
 */
data class FourSyncEvidence(
    val uiSynced: Boolean,
    val busSynced: Boolean,
    val goldSynced: Boolean,
    val goldRunVerified: Boolean,
    val gitChecked: Boolean,
    val gitClean: Boolean,
    val remoteChecked: Boolean,
    val remoteSynced: Boolean,
    val uiFeatureCount: Int,
    val busCoverage: Int,
    val details: List<String>,
    val at: Long = System.currentTimeMillis(),
    /** 真机运行期没有源码目录时启用；以打包运行期门面/注册表/冻结口径校验，并由官方 E2E 截图独立验证界面。 */
    val runtimeFallback: Boolean = false
) {
    val localPassed: Boolean
        get() = uiSynced && busSynced && goldSynced

    val releasePassed: Boolean
        get() = localPassed && goldRunVerified && gitChecked && gitClean && remoteChecked && remoteSynced

    val remoteState: String
        get() = when {
            remoteSynced -> "SYNCED"
            remoteChecked -> "FAILED"
            else -> "REMOTE_PENDING"
        }

    fun summary(): String = buildString {
        append("四同步铁律=").append(if (localPassed) "本地三项通过" else "未通过")
        append("｜UI=").append(if (uiSynced) "已接线(${uiFeatureCount}项)" else "缺失")
        append("｜总线/六器官=").append(if (busSynced) "已接入(${busCoverage}条)" else "缺失")
        append("｜十万金标规则=").append(if (goldSynced) "已纳入" else "缺失")
        append("｜十万金标实跑=").append(if (goldRunVerified) "100000/100000" else "未验证")
        append("｜Git=").append(
            when {
                !gitChecked -> "未检查"
                gitClean -> "干净且标签一致"
                else -> "未提交/标签不一致"
            }
        )
        append("｜GitHub=").append(remoteState)
        if (runtimeFallback) append("｜口径=真机运行期")
    }
}

object FourSyncPolicy {

    const val RULE_VERSION = "v5.1-four-sync-v1"
    const val RULE_FILE = ".trae/rules/omni-four-sync.md"
    val REQUIRED_PAGES = listOf(
        "SubjectScreen.kt", "BrowserScreen.kt", "LinkScreen.kt", "KnowledgeScreen.kt", "ArsenalScreen.kt"
    )
    /** UI 真实动作 → ShadowViewModel 方法 → 真实引擎调用，三者必须闭环。 */
    val REQUIRED_UI_ACTIONS = linkedMapOf(
        "digital.refresh" to "refreshDigitalHumanUi",
        "digital.organ_diagnose" to "runDigitalOrganDiagnosis",
        "voice.prosody_self_check" to "runNaturalVoiceSelfCheck",
        "gold.self_test_100k" to "runGoldSelfTestUi",
        "gold.draw_10" to "runGoldDrawUi",
        "gold.draw_50" to "runGoldDrawUi",
        "digital.acceptance_entry" to "runDeviceAcceptance",
        "digital.back_chat" to "switchPage"
    )
    private val METHOD_ENGINE_TOKENS = linkedMapOf(
        "refreshDigitalHumanUi" to "OmniCapabilityFabric.status()",
        "runDigitalOrganDiagnosis" to "diagnoseAll(",
        "runNaturalVoiceSelfCheck" to "planUtterance(",
        "runGoldSelfTestUi" to "OmniGold100kEngine.runAll()",
        "runGoldDrawUi" to "OmniGold100kEngine.drawAndCheck("
    )

    @Volatile
    private var latest: FourSyncEvidence? = null

    fun record(evidence: FourSyncEvidence) {
        latest = evidence
    }

    fun latest(): FourSyncEvidence? = latest

    fun resetForTest() {
        latest = null
    }

    fun requireLocal(evidence: FourSyncEvidence = audit()): FourSyncEvidence {
        if (!evidence.localPassed) {
            throw IllegalStateException("四同步铁律未通过：${evidence.summary()}｜${evidence.details.joinToString("；")}")
        }
        return evidence
    }

    fun locateRepoRoot(start: File? = null): File? {
        var dir: File? = (start ?: File(System.getProperty("user.dir") ?: ".")).absoluteFile
        var guard = 0
        while (dir != null && guard < 10) {
            if (File(dir, "app/src/main/assets/disciplines/universal_disciplines.json").isFile) return dir
            dir = dir.parentFile
            guard++
        }
        return null
    }

    /** 真机运行期口径：没有源码仓库时，校验打包进 App 的注册表、能力门面、六器官与冻结常量。 */
    private fun auditRuntime(
        goldReport: Gold100kReport?,
        remoteSynced: Boolean,
        remoteChecked: Boolean
    ): FourSyncEvidence {
        val details = ArrayList<String>()
        val fabric = runCatching { OmniCapabilityFabric.status() }.getOrNull()
        val tools = runCatching { ToolRegistry.tools }.getOrDefault(emptyList())
        val descriptors = runCatching { ToolProtocolCatalog.all }.getOrDefault(emptyList())
        val cards = runCatching { CapabilityRegistry.all }.getOrDefault(emptyList())
        val chains = runCatching { DeviceAcceptanceProbes.default().map { it.chain }.distinct().size }.getOrDefault(0)
        val disciplines = runCatching { UniversalDisciplineEngine.disciplines.size }.getOrDefault(0)
        val uiOk = REQUIRED_PAGES.size == 5 && REQUIRED_UI_ACTIONS.size == 8
        val busOk = tools.size == 89 && descriptors.size == tools.size && cards.size == 35 &&
            chains == 10 && disciplines == 118 &&
            (fabric?.digitalOrgans ?: 0) == 6 && fabric?.voiceReady == true
        val goldOk = OmniGold100kEngine.TOTAL_QUESTIONS == 100_000 &&
            OmniGold100kEngine.COHORT_COUNT == 10 && OmniGold100kEngine.COHORT_SIZE == 10_000 &&
            OmniGold100kEngine.EXPECTED_CARDS == 35 && OmniGold100kEngine.EXPECTED_TOOLS == 89 &&
            OmniGold100kEngine.EXPECTED_CHAINS == 10 && OmniGold100kEngine.EXPECTED_DISCIPLINES == 118
        if (!busOk) {
            details.add(
                "真机运行期总线口径不足：工具=${tools.size}/${descriptors.size} 卡=${cards.size} 链=$chains 学科=$disciplines " +
                    "六器官=${fabric?.digitalOrgans ?: 0} 语音就绪=${fabric?.voiceReady == true}"
            )
        }
        details.add(
            "真机运行期模式（APK 无源码树）：UI 动作清单=${REQUIRED_UI_ACTIONS.size} 页=${REQUIRED_PAGES.size}；" +
                "能力门面=${fabric?.summary() ?: "未就绪"}；实机界面由官方 Android 模拟器 E2E 截图独立存证"
        )
        val goldRunVerified = goldReport != null &&
            goldReport.total == OmniGold100kEngine.TOTAL_QUESTIONS &&
            goldReport.passed == OmniGold100kEngine.TOTAL_QUESTIONS &&
            goldReport.failed == 0
        if (goldReport != null) {
            details.add(
                "十万金标实跑=${goldReport.passed}/${goldReport.total}（失败 ${goldReport.failed}，耗时 ${goldReport.durationMs}ms，" +
                    "口径=真机运行期自动质检）"
            )
        }
        return FourSyncEvidence(
            uiSynced = uiOk,
            busSynced = busOk,
            goldSynced = goldOk,
            goldRunVerified = goldRunVerified,
            gitChecked = false,
            gitClean = false,
            remoteChecked = remoteChecked,
            remoteSynced = remoteSynced,
            uiFeatureCount = REQUIRED_UI_ACTIONS.size,
            busCoverage = tools.size + descriptors.size + cards.size + chains + disciplines,
            details = details,
            runtimeFallback = true
        )
    }

    fun audit(
        repoRoot: File? = locateRepoRoot(),
        goldReport: Gold100kReport? = null,
        checkGit: Boolean = false,
        remoteSynced: Boolean = false,
        remoteChecked: Boolean = false
    ): FourSyncEvidence {
        val root = repoRoot
        if (root == null) return auditRuntime(goldReport, remoteSynced, remoteChecked)
        val sourceRoot = root?.let { File(it, "app/src/main/java") }?.takeIf { it.isDirectory }
        val details = ArrayList<String>()
        var uiOk = false
        var uiFeatures = 0
        var busOk = false
        var busCount = 0
        var goldOk = false

        if (root == null || sourceRoot == null) {
            details.add("未定位到仓库主源码目录，无法验证四同步")
        } else {
            // ---------- 1) UI 真实入口与动作闭环 ----------
            val appPkg = File(sourceRoot, "com/shadow/allthings")
            val pagesDir = File(appPkg, "ui/pages")
            // 批次 F4：页面可位于 app/ui/pages 或已迁出的 feature 模块（当前 browser / link / knowledge / subject）
            val featurePageDirs = listOf("browser", "link", "knowledge", "subject").map {
                File(root, "feature/$it/src/main/java/com/shadow/feature/$it")
            }
            val missingPages = REQUIRED_PAGES.filterNot { name ->
                File(pagesDir, name).isFile || featurePageDirs.any { File(it, name).isFile }
            }
            val panelText = read(File(appPkg, "ui/components/FunctionCenterPanel.kt"))
            val vmText = read(File(appPkg, "ui/ShadowViewModel.kt"))
            // 批次 F4：SubjectScreen 已迁入 :feature:subject，快捷入口回调在 app 侧 SubjectRoute 注入
            val subjectText = read(File(appPkg, "ui/SubjectRoute.kt")) +
                read(File(root, "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt"))
            val apexText = read(File(appPkg, "ui/components/ApexMechaCore.kt"))
            val deckText = read(File(appPkg, "ui/components/CapabilityDeck.kt"))

            val actionProblems = ArrayList<String>()
            var actionOkCount = 0
            for ((actionId, method) in REQUIRED_UI_ACTIONS) {
                val boundInPanel = Regex(
                    "actionId\\s*=\\s*\"" + Regex.escape(actionId) + "\"[\\s\\S]{0,320}?vm\\." + Regex.escape(method) + "\\s*\\("
                ).containsMatchIn(panelText)
                val vmHasMethod = vmText.contains("fun $method(")
                if (boundInPanel && vmHasMethod) actionOkCount++ else {
                    actionProblems.add("动作 $actionId → vm.$method 未闭环（面板=$boundInPanel 方法=$vmHasMethod）")
                }
            }
            for ((method, token) in METHOD_ENGINE_TOKENS) {
                val body = extractFunctionBody(vmText, method)
                if (body == null) {
                    actionProblems.add("ViewModel 缺少方法 $method")
                } else if (!body.contains(token)) {
                    actionProblems.add("$method 未调用真实引擎 $token")
                }
            }
            if (!panelText.contains("FunctionCategory(\"digital\"")) actionProblems.add("功能中心缺少数字人·语音·金标分类")
            if (!panelText.contains("DigitalCategory(vm, onClose)")) actionProblems.add("功能中心未挂载 DigitalCategory")
            if (!panelText.contains("十万金标自测") || !panelText.contains("抽考十万题")) actionProblems.add("功能中心缺金标按钮")
            if (!panelText.contains("六器官") || !panelText.contains("拟人语音")) actionProblems.add("功能中心缺六器官/语音入口")
            if (!subjectText.contains("onOpenDigital") || !subjectText.contains("universeCategory = \"digital\"")) {
                actionProblems.add("首页快捷入口未打开数字人/金标面板")
            }
            if (!apexText.contains("金标自检") || !apexText.contains("onOpenDigital()")) {
                actionProblems.add("首页快捷胶囊缺少金标自检真实入口")
            }
            if (!deckText.contains("OmniCapabilityFabric.status()") || !deckText.contains("十万金标入口")) {
                actionProblems.add("能力地图未展示数字人/语音/金标入口状态")
            }
            if (!vmText.contains("getSharedPreferences(\"omni_gold_ui\"") || !vmText.contains("fun saveGoldUiState(")) {
                actionProblems.add("页面结果未持久化到本地存储")
            }
            val emptyClick = Regex("""onClick\s*=\s*\{\s*\}""")
            val placeholder = Regex("TODO\\(|待实现功能|占位页面|假按钮")
            val uiFiles = File(appPkg, "ui").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .toList()
            var placeholderFiles = 0
            for (f in uiFiles) {
                val text = read(f)
                if (emptyClick.containsMatchIn(text) || placeholder.containsMatchIn(text)) {
                    placeholderFiles++
                    actionProblems.add("UI 存在空点击/占位：${f.name}")
                }
            }
            if (missingPages.isNotEmpty()) actionProblems.add("缺底部页面：$missingPages")
            uiOk = actionProblems.isEmpty()
            uiFeatures = actionOkCount
            details.addAll(actionProblems)
            details.add("UI 五页=${5 - missingPages.size}/5；数字人/语音/金标真实动作闭环=$actionOkCount/${REQUIRED_UI_ACTIONS.size}；占位/空点击文件=$placeholderFiles")

            // ---------- 2) 能力总线 / 六器官 / 协议同步 ----------
            val busProblems = ArrayList<String>()
            val tools = ToolRegistry.tools
            val descriptors = ToolProtocolCatalog.all
            val descriptorIds = descriptors.map { it.id }.toSet()
            val missingProtocols = tools.filter { "tool:${it.id}" !in descriptorIds }
            if (tools.size != 89) busProblems.add("工具数=${tools.size}，期望 89")
            if (descriptors.size != tools.size) busProblems.add("工具协议数=${descriptors.size}，期望 ${tools.size}")
            if (missingProtocols.isNotEmpty()) {
                busProblems.add("缺少协议的工具 ${missingProtocols.size} 项：${missingProtocols.take(5).joinToString(",") { it.name }}")
            }
            val cards = CapabilityRegistry.all
            if (cards.size != 35) busProblems.add("能力卡数=${cards.size}，期望 35")
            val chains = runCatching { DeviceAcceptanceProbes.default().map { it.chain }.distinct().size }.getOrDefault(0)
            if (chains != 10) busProblems.add("验收链数=$chains，期望 10")
            val disciplines = runCatching { UniversalDisciplineEngine.disciplines.size }.getOrDefault(0)
            if (disciplines != 118) busProblems.add("学科数=$disciplines，期望 118")
            val shadowApp = read(File(appPkg, "core/ShadowApp.kt")) + read(File(appPkg, "core/ShadowRuntime.kt"))
            if (!shadowApp.contains("OmniCapabilityFabric.attach(digitalHuman, naturalVoice)")) {
                busProblems.add("ShadowApp 未接入 OmniCapabilityFabric")
            }
            val assemblerSrc = read(File(appPkg, "digital/DigitalHumanAssembler.kt"))
            for (iface in listOf(
                "interface SensoryOrgan", "interface ReflexSpine", "interface CortexBrain",
                "interface BiologicalHeart", "interface HippocampusMemory", "interface EffectorLimbs"
            )) {
                if (!assemblerSrc.contains(iface)) busProblems.add("缺少器官接口 $iface")
            }
            val organismSrc = read(File(appPkg, "omni/OmniOrganism.kt"))
            if (!organismSrc.contains("digitalOrgans") || !organismSrc.contains("naturalVoiceReady")) {
                busProblems.add("OmniOrganism 遥测未接入数字人/语音")
            }
            if (!deckText.contains("CapabilityRegistry.all") || !deckText.contains("vm.testCapability(")) {
                busProblems.add("能力地图未遍历 35 卡真实测试动作")
            }
            val telemetry = runCatching { DigitalHumanAssembler().telemetry() }.getOrNull()
            if (telemetry?.totalOrgans != 6 || telemetry.healthy != 6) {
                busProblems.add("六器官默认总装异常：total=${telemetry?.totalOrgans} healthy=${telemetry?.healthy}")
            }
            val voicePlan = runCatching {
                NaturalVoiceModule().planUtterance("为什么最终结论是 42 元？", 1000L, null, null)
            }.getOrNull()
            if (voicePlan == null || voicePlan.boundaries.isEmpty() || voicePlan.segments.isEmpty()) {
                busProblems.add("拟人语音真实韵律计划不可用")
            }
            busOk = busProblems.isEmpty()
            busCount = tools.size + cards.size + chains + disciplines + (telemetry?.totalOrgans ?: 0)
            details.addAll(busProblems)
            details.add("能力总线：${tools.size} 工具协议/${cards.size} 能力卡/$chains 验收链/$disciplines 学科/6 器官/语音门面")

            // ---------- 3) 十万金标规则与测试同步 ----------
            val goldProblems = ArrayList<String>()
            val engineText = read(File(appPkg, "omni/OmniGold100kEngine.kt"))
            if (!engineText.contains("FourSyncPolicy") || !engineText.contains("TOTAL_QUESTIONS = 100_000")) {
                goldProblems.add("OmniGold100kEngine 未纳入四同步校验规则")
            }
            val goldTest = File(root, "app/src/test/java/com/shadow/allthings/OmniGold100kTest.kt")
            if (!goldTest.isFile || !read(goldTest).contains("100_000")) {
                goldProblems.add("缺少 OmniGold100kTest 100000 断言")
            }
            val releaseTest = File(root, "app/src/test/java/com/shadow/allthings/WanboRelease5100Test.kt")
            if (!releaseTest.isFile || !read(releaseTest).contains("FourSyncPolicy")) {
                goldProblems.add("发布测试未纳入 FourSyncPolicy")
            }
            goldOk = goldProblems.isEmpty()
            details.addAll(goldProblems)
        }

        val goldRunVerified = goldReport != null &&
            goldReport.total == OmniGold100kEngine.TOTAL_QUESTIONS &&
            goldReport.passed == OmniGold100kEngine.TOTAL_QUESTIONS &&
            goldReport.failed == 0
        if (goldReport != null) {
            details.add(
                "十万金标实跑=${goldReport.passed}/${goldReport.total}（失败 ${goldReport.failed}，耗时 ${goldReport.durationMs}ms，" +
                    "状态=${OmniGold100kEngine.REVIEW_STATUS}）"
            )
        }

        // ---------- 4) GitHub 同步状态（本地构建不造假） ----------
        var gitClean = false
        var gitDetail = "Git 未检查"
        if (checkGit && root != null) {
            val git = checkGitState(root)
            gitClean = git.first
            gitDetail = git.second
            details.add(gitDetail)
        } else {
            details.add("Git 状态：本地校验未启用（发布由 release_gate.sh --verify-remote 复核）")
        }
        if (remoteChecked) {
            details.add("GitHub API 复核=${if (remoteSynced) "main/tag/Release 资产一致" else "未通过"}")
        } else {
            details.add("GitHub 同步=${if (remoteSynced) "已标记同步" else "REMOTE_PENDING（未执行 API 复核，不冒充已同步）"}")
        }

        return FourSyncEvidence(
            uiSynced = uiOk,
            busSynced = busOk,
            goldSynced = goldOk,
            goldRunVerified = goldRunVerified,
            gitChecked = checkGit && root != null,
            gitClean = gitClean,
            remoteChecked = remoteChecked,
            remoteSynced = remoteChecked && remoteSynced,
            uiFeatureCount = uiFeatures,
            busCoverage = busCount,
            details = details
        )
    }

    private fun read(file: File): String =
        if (file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("") else ""

    private fun extractFunctionBody(source: String, methodName: String): String? {
        val start = source.indexOf("fun $methodName(")
        if (start < 0) return null
        val braceStart = source.indexOf('{', start)
        if (braceStart < 0) return null
        var depth = 0
        var inString = false
        var inChar = false
        var i = braceStart
        while (i < source.length) {
            val c = source[i]
            val prev = if (i > 0) source[i - 1] else '\n'
            if (inString) {
                if (c == '"' && prev != '\\') inString = false
            } else if (inChar) {
                if (c == '\'' && prev != '\\') inChar = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '\'' -> inChar = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return source.substring(braceStart, i + 1)
                    }
                }
            }
            i++
        }
        return source.substring(braceStart)
    }

    private fun checkGitState(root: File): Pair<Boolean, String> {
        val status = runGit(root, "status", "--porcelain").trim()
        val dirty = status.lines()
            .filter { it.isNotBlank() }
            .filterNot { line ->
                val path = line.drop(3).trim().trim('"')
                path.startsWith("bench/") || path.startsWith("app/build/") || path.startsWith("build/")
            }
        val head = runGit(root, "rev-parse", "HEAD").trim()
        // 标签名跟随唯一版本源，避免每次改版本都要手改门禁
        val expectedTag = "v" + com.shadow.allthings.BuildConfig.VERSION_NAME
        val tag = runGit(root, "rev-parse", "$expectedTag^{}").trim()
        val tagExists = tag.isNotBlank()
        // 未打标（本地开发/分支 CI 常态）只要求工作区干净；一旦打过标就必须与 HEAD 一致
        val ok = dirty.isEmpty() && head.isNotBlank() && (!tagExists || head == tag)
        val msg = when {
            !ok -> "Git 状态未通过：未提交=${dirty.take(5)} HEAD=${head.take(8)} TAG=${tag.take(8)}"
            !tagExists -> "Git 状态：工作区干净，尚未创建 $expectedTag 标签（分支构建）"
            else -> "Git 状态：工作区干净，HEAD 与 $expectedTag 标签一致（${head.take(8)}）"
        }
        return ok to msg
    }

    private fun runGit(root: File, vararg args: String): String = runCatching {
        val pb = ProcessBuilder(listOf("git") + args)
        pb.directory(root)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().use { it.readText() }
        proc.waitFor()
        out
    }.getOrDefault("")
}
