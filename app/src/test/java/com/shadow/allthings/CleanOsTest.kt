package com.shadow.allthings

import com.shadow.allthings.life.BoschPersonaCore
import com.shadow.allthings.life.PermissionGuide
import com.shadow.allthings.security.HighRiskKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CleanOsTest {

    private fun locate(relative: String): File {
        val candidates = listOf(File(relative), File("../$relative"), File("../../$relative"))
        return candidates.firstOrNull { it.exists() } ?: TestSources.resolve(relative)
    }

    private fun src(rel: String) = locate("src/main/java/com/shadow/allthings/$rel").readText()

    @Test
    fun `permission guide has 9 ordered steps and honest core progress`() {
        assertEquals(9, PermissionGuide.steps.size)
        assertEquals(8, PermissionGuide.coreSteps.size)
        assertEquals(
            listOf("a11y_screen", "a11y_text", "overlay", "oem_bg", "mic", "camera", "notif_listener", "calendar_alarm", "home"),
            PermissionGuide.steps.map { it.id }
        )
        assertTrue(PermissionGuide.steps.first().title.contains("看屏操控无障碍"))
        assertTrue(PermissionGuide.steps[1].title.contains("文字助手无障碍"))
        assertTrue(PermissionGuide.steps[3].title.contains("后台高耗电"))
        assertTrue(PermissionGuide.steps[3].detail.contains("不开放自动检测"))
        assertTrue(PermissionGuide.steps.last().title.contains("默认主屏幕桌面"))
        assertFalse(PermissionGuide.steps.last().required)

        val coreIds = PermissionGuide.coreSteps.map { it.id }
        val allCore = coreIds.associateWith { true } + ("home" to false)
        assertTrue(PermissionGuide.coreReady(allCore))
        assertEquals("核心权限已就绪 8/8", PermissionGuide.progress(allCore))
        assertEquals("可选 0/1（默认桌面）", PermissionGuide.optionalCounts(allCore))

        val missingOne = allCore - "mic"
        assertFalse(PermissionGuide.coreReady(missingOne))
        assertEquals("核心权限 7/8", PermissionGuide.progress(missingOne))
        assertEquals("未开启", PermissionGuide.statusLabel(missingOne, PermissionGuide.steps.first { it.id == "mic" }))
        assertEquals("未开启（可选）", PermissionGuide.statusLabel(missingOne, PermissionGuide.steps.last()))

        val withHome = allCore + ("home" to true)
        assertTrue(PermissionGuide.coreReady(withHome))
        assertEquals("可选 1/1（默认桌面）", PermissionGuide.optionalCounts(withHome))
    }

    @Test
    fun `main page keeps only four minimal elements and conversation at least 45 percent`() {
        // 批次 F4：SubjectScreen 已迁入 :feature:subject，状态条与二级抽屉插槽由 app 侧 SubjectRoute 注入
        val subject = locate("feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText()
        val subjectRoute = src("ui/SubjectRoute.kt")
        val main = subject.substringAfter("fun SubjectScreen(")
            .substringBefore("@Composable\nprivate fun DigitalTaskCard")
        // 5.6.11：顶部 30% 归外壳图纸与本体回合状态条；一级只留「对话流 + 一行输入 + 更多」，
        // 全部功能入口收进二级 entryDrawer / FunctionCenterPanel，功能零删除。
        assertTrue(main.contains("var entryDrawer by remember"))
        assertTrue(main.contains("weight(1f)"))
        val primary = main.substringBefore("// 二级「更多」")
        assertTrue("页面模块必须预留唯一状态条插槽", primary.contains("statusStrip()"))
        assertTrue("路由壳必须接入唯一状态条", subjectRoute.contains("CrossPageStatusStrip(vm, \"home\")"))
        assertFalse(primary.contains("ApexQuickPills"))
        assertFalse(primary.contains("WorldLivingPanel"))
        assertFalse(primary.contains("＋ 全部功能"))
        assertFalse(primary.contains("RoundedCornerShape(50)"))
        assertFalse(main.contains("weight(if (imeVisible) 0.12f else 0.30f)"))
        assertFalse(main.contains("weight(0.70f)"))
        val frame = src("ui/components/MinimalPageFrame.kt")
        assertTrue(frame.contains("val bannerHeight = maxHeight * 0.3f"))
        assertTrue(frame.contains("R.drawable.shadow_consciousness"))
        // 二级入口三件套仍然存在，功能一个不少
        assertTrue(main.contains("＋ 全部功能"))
        // 输入栏已拆成独立重组组件 ChatInputBar，导航栏避让与对话页内嵌关系保持原样
        assertTrue(main.contains("ChatInputBar(ui = ui, actions = actions"))
        assertTrue(subject.contains("navigationBarsPadding()"))
        assertTrue(main.contains("actions.toggleHandsFree()"))
        // 清理掉旧杂物：快捷词条、引导卡、状态大块、同步阻塞条、散落小按钮
        assertFalse(main.contains("vm.chips"))
        assertFalse(main.contains("IntroCard"))
        assertFalse(main.contains("StatPill"))
        assertFalse(main.contains("LazyRow"))
        assertFalse(main.contains("同步中："))
        assertFalse(main.contains("影无形，万物皆可连"))
        assertFalse(main.contains("识屏编号"))
        assertFalse(main.contains("扫描局域网"))
        assertFalse(main.contains("演示造卡"))
        assertFalse(main.contains("LV."))

        val root = src("ui/RootScreen.kt")
        val topBar = root.substringAfter("private fun ShadowTopBar(vm: ShadowViewModel) {")
            .substringBefore("private fun ShadowBottomBar(vm: ShadowViewModel) {")
        assertTrue(topBar.contains("万物之影"))
        assertTrue(topBar.contains("倾听"))
        assertTrue(topBar.contains("思考"))
        assertTrue(topBar.contains("执行"))
        assertTrue(topBar.contains("待机"))
        assertTrue(topBar.contains("一键启动"))
        assertTrue(topBar.contains("已就绪"))
        assertTrue(topBar.contains("vm.openPermissionCenter()"))
        assertTrue(topBar.contains("vm.openSettings()"))
        assertFalse(topBar.contains("虚拟宇宙中枢"))
        assertTrue(root.contains("bottomBar = { ShadowBottomBar(vm) }"))
        assertTrue(root.contains("PermissionCenterPanel(vm)"))
    }

    @Test
    fun `permission center reads real system state and supports queued guidance`() {
        val panel = src("ui/components/PermissionCenterPanel.kt")
        assertTrue(panel.contains("PermissionGuide.steps"))
        assertTrue(panel.contains("vm.permissionStepStatus()"))
        assertTrue(panel.contains("vm.openPermissionStep"))
        assertTrue(panel.contains("vm.startPermissionQueue()"))
        assertTrue(panel.contains("vm.stopPermissionQueue()"))
        assertTrue(panel.contains("允许受限设置"))
        assertTrue(panel.contains("应用详情"))
        assertTrue(panel.contains("核心权限已就绪"))

        val vm = src("ui/ShadowViewModel.kt")
        assertTrue(vm.contains("ENABLED_ACCESSIBILITY_SERVICES"))
        assertTrue(vm.contains("ShadowAccessibilityService"))
        assertTrue(vm.contains("AssistantAccessibilityService"))
        assertTrue(vm.contains("isIgnoringBatteryOptimizations"))
        assertTrue(vm.contains("canScheduleExactAlarms"))
        assertTrue(vm.contains("fun openPermissionCenter()"))
        assertTrue(vm.contains("fun startPermissionQueue()"))
        assertTrue(vm.contains("fun onPermissionBatchResult("))
        assertTrue(vm.contains("fun resumePermissionGuide()"))
        assertTrue(vm.contains("fun refreshPermissionStatus()"))
        assertTrue(vm.contains("resumePermissionGuide()"))
        assertTrue(vm.contains("ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(vm.contains("ACTION_REQUEST_SCHEDULE_EXACT_ALARM"))

        val activity = src("ui/MainActivity.kt")
        // v5.2.4：批量权限改回传统 requestPermissions + REQ_BATCH，绕开 requestCode 超 16 位的系统校验
        assertTrue(activity.contains("REQ_BATCH"))
        assertTrue(activity.contains("onRequestPermissionsResult"))
        assertTrue(activity.contains("vm.requestPermissionBatch"))
        assertTrue(activity.contains("onPermissionBatchResult"))
    }

    @Test
    fun `five categories map every requested capability without dropping the 35 cards`() {
        val panel = src("ui/components/FunctionCenterPanel.kt")
        val categories = listOf("常用与调度", "全平台无障碍与外设", "博士研究院与知识", "自进化与技能库", "系统与安全")
        categories.forEach { assertTrue("缺少分类 $it", panel.contains(it)) }

        val requiredItems = listOf(
            "全机应用调度", "一键全系统体检", "全屏悬浮球", "语音连续对话",
            "全平台无障碍中心", "万能全协议红外遥控", "蓝牙 HID 连电脑", "NFC / 传感器五脏六腑自检", "跨端设备总线",
            "1.16 GB 百万离线知识库", "全学科总引擎", "自主上网研究", "结构图谱",
            "口述新建技能卡", "导入技能模板", "导出技能模板", "定时自动化工作流",
            "三道安全红线", "审计日志", "默认桌面挂载", "退出默认桌面"
        )
        requiredItems.forEach { assertTrue("分类抽屉缺少能力：$it", panel.contains(it)) }
        assertTrue(panel.contains("CapabilityDeck(vm)"))
        assertTrue(panel.contains("张能力卡（零丢失）"))
        assertTrue(panel.contains("vm.capabilityDeckExpanded = true"))
        assertTrue(panel.contains("vm.startWebResearch(q)"))
        assertTrue(panel.contains("vm.exportSkillTemplates(uri)"))
        assertTrue(panel.contains("vm.importSkillTemplates(uri)"))
        assertTrue(panel.contains("vm.switchPage(Page.LINK)"))
        assertTrue(panel.contains("vm.switchPage(Page.KNOWLEDGE)"))
        assertTrue(panel.contains("vm.switchPage(Page.ARSENAL)"))
        val vm = src("ui/ShadowViewModel.kt")
        assertTrue(vm.contains("fun exportSkillTemplates(uri: Uri)"))
        assertTrue(vm.contains("fun importSkillTemplates(uri: Uri)"))
    }

    @Test
    fun `startup stays async and input is queued instead of silently dropped before graph ready`() {
        val activity = src("ui/MainActivity.kt")
        val boot = activity.substringAfter("private fun SafeBootWrapper")
            .substringBefore("override fun onResume")
        assertTrue(boot.contains("Dispatchers.IO"))
        assertTrue(boot.contains("appRuntime.init"))
        val vm = src("ui/ShadowViewModel.kt")
        assertTrue(vm.contains("pendingSendAfterReady"))
        assertTrue(vm.contains("本地核心预热中，已排队"))
        assertTrue(vm.contains("val queued = pendingSendAfterReady"))
        // 初始化前的消息只进内存，不触碰 lateinit chats
        assertTrue(vm.contains("if (appRuntime.ready) {"))
    }

    @Test
    fun `three redlines and home manifest remain intact`() {
        assertEquals(3, BoschPersonaCore.forbiddenAutoActions.size)
        assertEquals(3, HighRiskKind.entries.size)
        assertTrue(BoschPersonaCore.forbiddenAutoActions.contains("转账付款"))
        assertTrue(BoschPersonaCore.forbiddenAutoActions.contains("清空数据库"))
        assertTrue(BoschPersonaCore.forbiddenAutoActions.contains("未签名强行接入底层"))
        val manifest = locate("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:stateNotNeeded=\"true\""))
        assertTrue(manifest.contains("android.intent.category.HOME"))
        assertTrue(manifest.contains("android.intent.category.DEFAULT"))
        val gradle = locate("app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionCode = 50510"))
        assertTrue(gradle.contains("versionName = \"5.6.10-keyfix\""))
    }
}
