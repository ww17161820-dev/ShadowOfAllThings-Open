package com.shadow.allthings

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 源码工程重写·批次A（主线程清零 / 缓存 / 列表稳定）的架构守卫。
 * 这些断言直接盯住源码结构：任何一次回退（把重活搬回主线程、去掉 key、去掉缓存）都会让门禁变红。
 */
class PerformanceRewriteGuardTest {

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir"))
        for (i in 0 until 5) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile ?: return File(".")
        }
        return File(".")
    }

    private fun src(relative: String): String =
        File(repoRoot(), "app/src/main/java/com/shadow/allthings/$relative").readText(Charsets.UTF_8)

    private fun between(text: String, start: String, end: String, from: Int = 0): String {
        val s = text.indexOf(start, from)
        assertTrue("找不到起点：$start", s >= 0)
        val e = text.indexOf(end, s + start.length).let { if (it < 0) text.length else it }
        return text.substring(s, e)
    }

    @Test
    fun `send 入口必须先返回，整条预处理链路下沉后台`() {
        val vm = src("ui/ShadowViewModel.kt")
        val send = between(vm, "fun send(textOverride: String? = null) {", "private suspend fun sendInternal")
        // 入口本身只做一次协程派发，绝不再同步跑话语分析/高危判定/命令分发
        assertTrue("send 必须派发到 Dispatchers.Default", send.contains("viewModelScope.launch(Dispatchers.Default) { sendInternal(textOverride) }"))
        listOf(
            "SpeechFixups", "ColloquialUnderstanding", "deepDiscourse.analyze",
            "tacticalBrain.submit", "HighRiskPolicy", "handleLocalCommand", "lifeKernel.begin"
        ).forEach { heavy ->
            assertFalse("send() 入口不允许同步执行 $heavy", send.contains(heavy))
        }
        assertTrue("必须存在 sendInternal 承接后台链路", vm.contains("private suspend fun sendInternal(textOverride: String? = null)"))
    }

    @Test
    fun `首帧后的数据装配下沉 IO，不在主线程查库读盘`() {
        val vm = src("ui/ShadowViewModel.kt")
        val onReady = between(vm, "fun onGraphReady() {", "private fun onGraphReadyInternal()")
        assertTrue(
            "onGraphReady 必须派发到 Dispatchers.IO",
            onReady.contains("viewModelScope.launch(Dispatchers.IO) { onGraphReadyInternal() }")
        )
        val body = between(vm, "private fun onGraphReadyInternal() {", "private fun ")
        assertTrue("首屏装配逻辑必须完整保留在后台函数内", body.contains("chats.recent") || body.contains("messages ="))
        // 主线程入口不再直接触达这些同步 IO 调用
        listOf("chats.recent", "devices.all", "loadAvatar", "ocrTerms", "capabilityStates").forEach { call ->
            assertFalse("onGraphReady 入口不允许同步调用 $call", onReady.contains(call))
        }
    }

    @Test
    fun `聊天气泡状态回写异步落库且单线程串行`() {
        val vm = src("ui/ShadowViewModel.kt")
        assertTrue(
            "必须存在单写线程 chatPersist（limitedParallelism(1)）",
            vm.contains("Dispatchers.IO.limitedParallelism(1)")
        )
        val append = between(vm, "private fun appendShadow(text: String) {", "fun executeScript")
        assertTrue("appendShadow 必须走异步持久化", append.contains("chatPersist.launch"))
        assertTrue("落库动作必须保留", append.contains("AppGraph.chats.append(ChatMessage.ROLE_SHADOW, text)"))
        // 同步写库的裸调用不能出现在协程块之外
        val beforeLaunch = append.substringBefore("chatPersist.launch")
        assertFalse("appendShadow 在派发之前不允许同步写库", beforeLaunch.contains("AppGraph.chats.append"))
    }

    @Test
    fun `知识总数 COUNT 结果必须进程内缓存`() {
        val mirror = src("data/SystemMirror.kt")
        assertTrue("必须存在 knowledgeTotalCache", mirror.contains("knowledgeTotalCache"))
        assertTrue("命中缓存必须直接返回", mirror.contains("if (cached >= 0) return cached"))
        assertTrue("未命中时才执行 COUNT(*)", mirror.contains("val counted = scalar(\"SELECT COUNT(*) c FROM knowledge\")"))
    }

    @Test
    fun `消息列表带稳定 key 且输入栏独立重组作用域`() {
        val page = src("ui/pages/SubjectScreen.kt")
        assertTrue("messages 列表必须带稳定 key", page.contains("key = { msg -> messageKey(msg) }"))
        assertTrue("必须存在 messageKey 派生规则", page.contains("private fun messageKey(msg: ChatMessage): String"))
        assertTrue("必须拆出 ChatInputBar 独立组件", page.contains("@Composable\nprivate fun ChatInputBar("))
        assertFalse("不允许再出现无 key 的 items(vm.messages)", page.contains("items(vm.messages)"))
        assertTrue("MessageBubble 必须保持 @Composable", page.contains("@Composable\nprivate fun MessageBubble"))
    }

    @Test
    fun `冷启动不再在主线程打开亿级镜像索引`() {
        val index = src("data/AuthorityAnchorIndex.kt")
        val attach = between(index, "fun attach(context: Context) {", "private fun ensureMirror")
        assertTrue("attach 必须在低优先级后台线程挂载镜像", attach.contains("Thread({") && attach.contains("authority-anchor-attach"))
        assertTrue("优先级必须最低，不得与首帧抢 CPU", attach.contains("priority = Thread.MIN_PRIORITY"))
        assertFalse("attach 不允许在调用线程同步 open 镜像", attach.contains("mirror = SystemMirror.open(ctx)") && !attach.contains("Thread({"))
        assertTrue("查询路径必须有懒加载兜底 ensureMirror", index.contains("private fun ensureMirror(): SystemMirror?") && index.contains("ensureMirror()?.rawRows"))
    }

    @Test
    fun `其它页面列表同样补齐稳定 key`() {
        val link = src("ui/pages/LinkScreen.kt")
        assertTrue("HA 实体列表必须带 key", link.contains("items(vm.haEntities.take(120), key = { it.entityId })"))
        assertTrue("设备列表必须带 key", link.contains("items(vm.devices, key = { it.id })"))
    }

    // ===== 批次 B：页面组件拆分 =====

    @Test
    fun `LinkScreen 已拆成四张独立卡片组件`() {
        val link = src("ui/pages/LinkScreen.kt")
        listOf("UniversalAdapterCard", "PhysicalLinkCard", "HardwareDirectCard", "HomeAssistantCard").forEach { name ->
            assertTrue("LinkScreen 缺少组件 $name", link.contains("@Composable\nprivate fun $name(vm: ShadowViewModel)"))
            assertTrue("LinkScreen 主函数未调用 $name", link.contains("item { $name(vm) }"))
        }
        val main = between(link, "fun LinkScreen(", "@Composable\nprivate fun UniversalAdapterCard")
        assertFalse("主函数不得再内联万能连接适配器", main.contains("万能连接适配器"))
        assertFalse("主函数不得再内联 Home Assistant 表单", main.contains("Home Assistant 真控制"))
    }

    @Test
    fun `SubjectScreen 通话条与专家选择器已独立成组件`() {
        val page = src("ui/pages/SubjectScreen.kt")
        assertTrue(page.contains("@Composable\nprivate fun CallAgentStrip(vm: ShadowViewModel)"))
        assertTrue(page.contains("@Composable\nprivate fun ExpertPickerDialog(vm: ShadowViewModel)"))
        val main = between(page, "fun SubjectScreen(vm: ShadowViewModel) {", "@Composable\nprivate fun DigitalTaskCard")
        assertTrue("主函数必须调用通话条组件", main.contains("CallAgentStrip(vm)"))
        assertTrue("主函数必须调用专家选择器组件", main.contains("ExpertPickerDialog(vm)"))
        assertFalse("主函数不得再内联通话面板", main.contains("通话代聊"))
        assertFalse("主函数不得再内联专家选择器", main.contains("召唤专家进对话"))
    }

    @Test
    fun `KnowledgeScreen 搜索行与详情弹窗已独立重组`() {
        val page = src("ui/pages/KnowledgeScreen.kt")
        listOf("KnowledgeShelfHeader", "KnowledgeLabStrip", "KnowledgeSearchRow", "KnowledgeEntryDialog").forEach { name ->
            assertTrue("KnowledgeScreen 缺少组件 $name", page.contains("@Composable\nprivate fun $name(vm: ShadowViewModel"))
        }
        val main = between(page, "fun KnowledgeScreen(vm: ShadowViewModel) {", "@Composable\nprivate fun DisciplineQuickDialog")
        assertTrue("主函数必须调用搜索行组件", main.contains("KnowledgeSearchRow(vm) { evolutionOpen = true }"))
        assertTrue("主函数必须调用详情弹窗组件", main.contains("KnowledgeEntryDialog(vm)"))
        assertFalse("主函数不得直接读 kbQuery（否则打字会重组整页）", main.contains("value = vm.kbQuery"))
    }

    // ===== 批次 D：R8 / 资源压缩 / Baseline Profile / 性能门禁 =====

    @Test
    fun `release 必须开启 R8 与资源压缩`() {
        val gradle = File(repoRoot(), "app/build.gradle.kts").readText(Charsets.UTF_8)
        val release = between(gradle, "buildTypes {\n        release {", "        debug {")
        assertTrue("release 必须开启 R8", release.contains("isMinifyEnabled = true"))
        assertTrue("release 必须开启资源压缩", release.contains("isShrinkResources = true"))
        assertFalse("release 不得再关闭 R8", release.contains("isMinifyEnabled = false"))
        assertFalse("release 不得再关闭资源压缩", release.contains("isShrinkResources = false"))
        assertTrue(
            "release 必须保留 optimize 规则文件",
            release.contains("proguardFiles(getDefaultProguardFile(\"proguard-android-optimize.txt\"), \"proguard-rules.pro\")")
        )
    }

    @Test
    fun `R8 白名单必须覆盖反射 JNI 与 WorkManager 边界`() {
        val rules = File(repoRoot(), "app/proguard-rules.pro").readText(Charsets.UTF_8)
        listOf(
            "com.shadow.allthings.**",
            "com.chaquo.python",
            "net.zetetic.database",
            "org.mozilla.javascript",
            "org.vosk",
            "com.sun.jna",
            "com.google.mlkit",
            "org.opencv",
            "rikka.shizuku",
            "com.topjohnwu.superuser",
            "com.shadow.allthings.llm.LlamaBridge",
            "ai.onnxruntime",
            "extends androidx.work.CoroutineWorker",
            "com.shadow.allthings.dialog.NativeBrainRuntime",
            "com.shadow.allthings.vision.VlmRuntime",
            "com.shadow.allthings.script.QuickJsBridge",
            "native <methods>",
        ).forEach { token -> assertTrue("proguard-rules.pro 缺少白名单：$token", rules.contains(token)) }
    }

    @Test
    fun `Baseline Profile 存在且覆盖关键入口与首屏`() {
        val prof = File(repoRoot(), "app/src/main/baseline-prof.txt")
        assertTrue("必须存在 app/src/main/baseline-prof.txt", prof.isFile)
        val text = prof.readText(Charsets.UTF_8)
        listOf(
            "Lcom/shadow/allthings/ui/MainActivity;",
            "Lcom/shadow/allthings/core/ShadowApp;",
            "Lcom/shadow/allthings/ui/RootScreenKt;",
            "Lcom/shadow/allthings/ui/ShadowViewModel;",
            "Lcom/shadow/allthings/ui/pages/SubjectScreenKt;",
            "Lcom/shadow/allthings/ui/pages/KnowledgeScreenKt;",
            "Lcom/shadow/allthings/ui/pages/LinkScreenKt;",
            "Lcom/shadow/allthings/ui/components/TerminalWindowKt;",
        ).forEach { entry -> assertTrue("baseline-prof.txt 缺少 $entry", text.contains(entry)) }
        val gradle = File(repoRoot(), "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue("必须依赖 profileinstaller 以安装期预编译", gradle.contains("androidx.profileinstaller:profileinstaller"))
    }

    @Test
    fun `性能门禁守住懒加载与限频刷新`() {
        val subject = src("ui/pages/SubjectScreen.kt")
        assertTrue("聊天列表必须懒加载 LazyColumn", subject.contains("LazyColumn"))
        val terminal = src("ui/components/TerminalWindow.kt")
        assertTrue("终端小窗刷新必须限频 700ms", terminal.contains("delay(700)"))
        val root = src("ui/RootScreen.kt")
        listOf(
            "Page.SUBJECT -> SubjectScreen(vm)",
            "Page.BROWSER -> BrowserScreen(vm)",
            "Page.LINK -> LinkScreen(vm)",
            "Page.KNOWLEDGE -> KnowledgeScreen(vm)",
            "Page.ARSENAL -> ArsenalScreen(vm)",
        ).forEach { branch ->
            assertTrue("根页面必须按当前页分派，不得同时组合所有页面：缺少 $branch", root.contains(branch))
        }
    }
}
