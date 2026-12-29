package com.shadow.allthings

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.universal.A11yModule
import com.shadow.allthings.universal.A11yModuleState
import com.shadow.allthings.universal.A11yPlatform
import com.shadow.allthings.universal.A11yRisk
import com.shadow.allthings.universal.A11yRiskGuard
import com.shadow.allthings.universal.BridgeOs
import com.shadow.allthings.universal.BridgeTrust
import com.shadow.allthings.universal.CrossPlatformA11yBridge
import com.shadow.allthings.universal.HidTextEncoder
import com.shadow.allthings.universal.MacroStepKind
import com.shadow.allthings.universal.PointerAction
import com.shadow.allthings.universal.PointerPlanner
import com.shadow.allthings.universal.PointerSpec
import com.shadow.allthings.universal.RemoteContentPolicy
import com.shadow.allthings.universal.SwitchScanEngine
import com.shadow.allthings.universal.UniversalA11yEngine
import com.shadow.allthings.universal.UniversalIntent
import com.shadow.allthings.universal.UniversalKeyParser
import com.shadow.allthings.universal.UniversalTreeParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalA11yEngineTest {

    private fun androidSnapshot(): ScreenSnapshot {
        val elements = listOf(
            UiElement("设置", "", "com.android.settings:id/title", "android.widget.TextView", false, false, false, true, 0, 0, 300, 80, 0),
            UiElement("WLAN", "WLAN 开关", "com.android.settings:id/wifi", "android.widget.Switch", true, false, false, true, 0, 100, 500, 180, 1),
            UiElement("搜索设置", "搜索", "com.android.settings:id/search", "android.widget.EditText", true, true, false, true, 0, 200, 600, 280, 1),
            UiElement("123456", "密码", "com.android.settings:id/password", "android.widget.EditText", true, true, false, true, 0, 300, 600, 380, 1, password = true)
        )
        return ScreenSnapshot("com.android.settings", elements, "fp-213", 1_700_000_000_000L)
    }

    @Test fun androidTreeParsesRolesAndMasksPassword() {
        val tree = UniversalTreeParser.fromAndroidSnapshot(androidSnapshot())
        assertEquals(A11yPlatform.ANDROID, tree.platform)
        assertEquals(4, tree.nodes.size)
        assertEquals(2, tree.editableCount)
        assertTrue(tree.hasPasswordField)
        assertTrue(tree.nodes.any { it.label == "WLAN" && it.clickable })
        assertTrue(tree.nodes.any { it.role == com.shadow.allthings.universal.A11yRole.INPUT })
        val pwd = tree.nodes.first { it.password }
        assertEquals("密码输入框", pwd.label)
        assertEquals("", pwd.value)
        assertFalse(tree.readableLines().any { it.contains("123456") })
        assertNotNull(tree.findByText("WLAN"))
        assertTrue(tree.summary().contains("com.android.settings"))
    }

    @Test fun remoteWindowsUiaTreeParsesNativeSchema() {
        val json = """
            {"windowTitle":"记事本","packageName":"notepad.exe","controls":[
              {"Name":"文件","ControlType":"ControlType.MenuItem","AutomationId":"fileMenu","BoundingRectangle":{"left":0,"top":0,"right":80,"bottom":30},"IsEnabled":true,"IsKeyboardFocusable":true},
              {"Name":"编辑","ControlType":"ControlType.Edit","AutomationId":"editor","BoundingRectangle":{"left":0,"top":40,"right":800,"bottom":600},"IsEnabled":true,"IsTextPatternAvailable":true}
            ]}
        """.trimIndent()
        val tree = UniversalTreeParser.parseRemote(A11yPlatform.WINDOWS, json).getOrThrow()
        assertEquals(2, tree.nodes.size)
        val menu = tree.nodes[0]
        assertEquals(com.shadow.allthings.universal.A11yRole.MENU_ITEM, menu.role)
        assertEquals(80, menu.bounds.right)
        assertTrue(menu.clickable)
        val edit = tree.nodes[1]
        assertEquals(com.shadow.allthings.universal.A11yRole.INPUT, edit.role)
        assertTrue(edit.editable)
    }

    @Test fun remoteMacAxTreeParsesNestedChildrenAndSecureField() {
        val json = """
            {"title":"Safari","children":[
              {"AXRole":"AXButton","AXTitle":"返回","AXIdentifier":"back","AXPosition":{"x":10,"y":20},"AXSize":{"width":40,"height":30},"AXEnabled":true},
              {"AXRole":"AXSecureTextField","AXTitle":"密码","AXValue":"secret","AXPosition":{"x":100,"y":200},"AXSize":{"width":200,"height":30}},
              {"AXRole":"AXGroup","AXTitle":"表单","AXChildren":[
                 {"AXRole":"AXTextField","AXTitle":"用户名","AXValue":"alice","AXPosition":{"x":100,"y":100},"AXSize":{"width":200,"height":30}}
              ]}
            ]}
        """.trimIndent()
        val tree = UniversalTreeParser.parseRemote(A11yPlatform.MACOS, json).getOrThrow()
        assertEquals(4, tree.nodes.size)
        assertTrue(tree.nodes.any { it.role == com.shadow.allthings.universal.A11yRole.BUTTON && it.label == "返回" })
        assertTrue(tree.nodes.any { it.role == com.shadow.allthings.universal.A11yRole.INPUT && it.label == "用户名" && it.value == "alice" })
        val secure = tree.nodes.first { it.password }
        assertEquals("密码输入框", secure.label)
        assertEquals("", secure.value)
        assertFalse(tree.readableLines().any { it.contains("secret") })
        val child = tree.nodes.first { it.label == "用户名" }
        val parent = tree.nodes.first { it.label == "表单" }
        assertEquals(parent.id, child.parentId)
    }

    @Test fun remoteLinuxAtspiTreeParsesUnifiedSchema() {
        val json = """
            {"windowTitle":"Firefox","nodes":[
              {"id":"n1","role":"push button","label":"确定","bounds":[10,20,110,60],"enabled":true,"clickable":true},
              {"id":"n2","role":"text","label":"欢迎使用 Linux 桌面","bounds":[0,80,400,120],"enabled":true},
              {"id":"n3","role":"entry","label":"搜索","editable":true,"bounds":[0,140,300,180]}
            ]}
        """.trimIndent()
        val tree = UniversalTreeParser.parseRemote(A11yPlatform.LINUX, json).getOrThrow()
        assertEquals(3, tree.nodes.size)
        assertEquals(com.shadow.allthings.universal.A11yRole.BUTTON, tree.nodes[0].role)
        assertTrue(tree.nodes[0].clickable)
        assertEquals(com.shadow.allthings.universal.A11yRole.INPUT, tree.nodes[2].role)
        assertTrue(tree.readableLines().any { it.contains("欢迎使用") })
    }

    @Test fun iosExplicitlyUnsupported() {
        val engine = UniversalA11yEngine()
        val result = engine.adoptRemoteTree(A11yPlatform.IOS, "{}")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("iOS"))
        assertTrue(CrossPlatformA11yBridge.unsupportedReason(A11yPlatform.IOS).orEmpty().isNotBlank())
        assertNull(CrossPlatformA11yBridge.unsupportedReason(A11yPlatform.ANDROID))
    }

    @Test fun readAloudPrefersTreeFallsBackToOcrAndFailsHonestly() {
        val engine = UniversalA11yEngine()
        val tree = UniversalTreeParser.fromAndroidSnapshot(androidSnapshot())
        val read = engine.readAloud(tree)
        assertTrue(read.ok)
        assertEquals("无障碍语义树", read.source)
        assertTrue(read.text.contains("WLAN"))
        assertFalse(read.text.contains("123456"))
        assertTrue(read.note.contains("已跳过密码") || read.note.contains("密码"))

        val ocr = engine.readAloud(null, "屏幕里只有一张图片文字：登录")
        assertTrue(ocr.ok)
        assertEquals("离线 OCR", ocr.source)
        assertTrue(ocr.note.contains("回退离线 OCR"))

        val empty = engine.readAloud(null, "   ")
        assertFalse(empty.ok)
        assertTrue(empty.summary.contains("没有读到"))
        assertTrue(empty.note.contains("无障碍服务"))
    }

    @Test fun selectionReadAloudOnlyReadsSelectedNodesAndRedactsPassword() {
        val engine = UniversalA11yEngine()
        val tree = UniversalTreeParser.fromAndroidSnapshot(androidSnapshot())
        val selected = engine.readAloud(tree, selectionIds = setOf(tree.nodes[1].id, tree.nodes[3].id))
        assertTrue(selected.ok)
        assertEquals(2, selected.selectedCount)
        assertTrue(selected.text.contains("WLAN"))
        assertFalse(selected.text.contains("123456"))
        assertTrue(selected.note.contains("隐藏"))
    }

    @Test fun summaryOnlyUsesLocalRules() {
        val engine = UniversalA11yEngine()
        val tree = UniversalTreeParser.fromAndroidSnapshot(androidSnapshot())
        val result = engine.readAloud(tree, summaryOnly = true)
        assertTrue(result.ok)
        assertEquals("无障碍语义摘要", result.source)
        assertTrue(result.summary.contains("com.android.settings"))
        assertTrue(result.note.isNotEmpty())
    }

    @Test fun keyComboParsingAndPayloadAreStrict() {
        val combo = UniversalKeyParser.parse("Ctrl + Shift + T")
        assertNotNull(combo)
        assertEquals("Ctrl+Shift+T", combo!!.label())
        assertTrue(combo.desktopPayload().contains("\"key\":\"T\""))
        assertTrue(combo.desktopPayload().contains("\"SHIFT\""))
        assertTrue(UniversalKeyParser.parse("Win+Alt+Left")!!.modifiers.contains(com.shadow.allthings.universal.KeyModifier.WIN_CMD))
        assertNull(UniversalKeyParser.parse("Ctrl+"))
        assertNull(UniversalKeyParser.parse("Ctrl"))
        assertNull(UniversalKeyParser.parse("Foo+T"))
        assertNull(UniversalKeyParser.parse("  "))
    }

    @Test fun pointerPlansAndBezierPathEndpoints() {
        val swipe = PointerSpec(PointerAction.BEZIER_SWIPE, 100, 900, 800, 200, 360L)
        val points = PointerPlanner.bezier(swipe, steps = 30, seed = 7L)
        assertEquals(31, points.size)
        assertEquals(100f, points.first().x, 0.001f)
        assertEquals(900f, points.first().y, 0.001f)
        assertEquals(800f, points.last().x, 0.001f)
        assertEquals(200f, points.last().y, 0.001f)
        assertTrue(points.drop(1).dropLast(1).any { it.x != points[0].x })
        assertTrue(PointerPlanner.doubleClick(10, 20).desktopPayload().contains("DOUBLE_CLICK"))
        assertTrue(PointerPlanner.rightClick(10, 20).desktopPayload().contains("RIGHT_CLICK"))
        assertTrue(PointerPlanner.drag(1, 2, 3, 4).desktopPayload().contains("\"endX\":3"))
        assertTrue(PointerPlanner.scroll(-3).desktopPayload().contains("\"delta\":-3"))
    }

    @Test fun hidEncoderIsHonestAboutChinese() {
        val ascii = HidTextEncoder.plan("Hello-123")
        assertTrue(ascii.supported)
        assertFalse(ascii.needsAgentIme)
        val chinese = HidTextEncoder.plan("你好 world")
        assertFalse(chinese.supported)
        assertTrue(chinese.needsAgentIme)
        assertTrue(chinese.unsupported.contains('你'))
        assertTrue(chinese.note.contains("输入法") || chinese.note.contains("代理"))
        assertTrue(HidTextEncoder.plan("a@b").needsAgentIme)
    }

    @Test fun macroRecorderRecordsAllStepsAndRejectsPassword() {
        val engine = UniversalA11yEngine()
        engine.startMacro()
        assertTrue(engine.macroRecorder.recordTap("设置"))
        assertTrue(engine.macroRecorder.recordInput("搜索框", "WLAN"))
        assertFalse(engine.macroRecorder.recordInput("密码框", "123456", isPassword = true))
        assertTrue(engine.macroRecorder.recordScroll(-2))
        assertTrue(engine.macroRecorder.recordSwipe(10, 500, 10, 100))
        assertTrue(engine.macroRecorder.recordKey("Ctrl+L"))
        assertTrue(engine.macroRecorder.recordWait(120))
        assertEquals(6, engine.macroRecorder.recordedCount())
        val macro = engine.stopMacro("打开 WLAN")
        assertNotNull(macro)
        assertEquals(6, macro!!.steps.size)
        assertTrue(macro.steps.any { it.kind == MacroStepKind.INPUT && it.value == "WLAN" })
        assertTrue(macro.steps.any { it.kind == MacroStepKind.KEY })
        assertFalse(macro.hasRisk)
        assertNull(engine.stopMacro())
    }

    @Test fun macroHighRiskIsDetectedForReplayGate() {
        val engine = UniversalA11yEngine()
        engine.startMacro()
        engine.macroRecorder.recordTap("确认转账")
        val macro = engine.stopMacro("付款")
        assertNotNull(macro)
        assertTrue(macro!!.hasRisk)
        assertEquals(A11yRisk.TRANSFER, A11yRiskGuard.classify(macro.steps.first().riskText()))
    }

    @Test fun switchScanEngineCyclesAndTriggers() {
        val scan = SwitchScanEngine(listOf("微信", "设置", "相机"))
        assertTrue(scan.active)
        assertNull(scan.trigger())
        assertEquals("微信", scan.next())
        assertEquals("设置", scan.next())
        assertEquals("相机", scan.next())
        assertEquals("微信", scan.next())
        assertEquals("微信", scan.trigger())
        assertEquals("设置", scan.select(1))
        assertEquals(1, scan.currentIndex)
        scan.reset()
        assertEquals(-1, scan.currentIndex)
        assertFalse(SwitchScanEngine(emptyList()).active)
    }

    @Test fun captionEngineIsHonestWithoutModelAndWorksWithModel() {
        val engine = UniversalA11yEngine()
        val degraded = engine.startCaption(offlineModelReady = false)
        assertTrue(degraded.active)
        assertEquals(A11yModuleState.NEEDS_MODEL, degraded.state)
        assertTrue(degraded.note.contains("需本地声学增强"))
        val line = engine.captionEngine.acceptTranscript("你好世界", "zh", isFinal = false)
        assertEquals("你好世界", line.text)
        engine.captionEngine.acceptTranscript("你好世界！", "zh", isFinal = true)
        val loud = engine.captionEngine.observeAudio(-8.0)
        assertNotNull(loud.soundEvent)
        assertFalse(loud.soundEvent!!.recognizedByModel)
        assertTrue(loud.soundEvent!!.note.contains("未加载"))
        val stopped = engine.stopCaption()
        assertFalse(stopped.active)

        engine.startCaption(offlineModelReady = true)
        assertEquals(A11yModuleState.READY, engine.captionEngine.state())
        val modelEvent = engine.captionEngine.pushSoundEvent("doorbell", "门铃", 0.9f)
        assertTrue(modelEvent.soundEvent!!.recognizedByModel)
        assertEquals("门铃", modelEvent.soundEvent!!.label)
    }

    @Test fun bridgeAgentsForThreePlatformsContainNativeApisAndToken() {
        for (os in BridgeOs.entries) {
            val agent = CrossPlatformA11yBridge.generateAgent(os, token = "654321", port = 8790)
            assertTrue(agent.script.contains("654321"))
            assertTrue(agent.script.contains("8790"))
            assertTrue(agent.fileName.isNotBlank())
            assertTrue(agent.installHint.isNotBlank())
            when (os) {
                BridgeOs.WINDOWS -> assertTrue(agent.script.contains("UIAutomationClient"))
                BridgeOs.MACOS -> assertTrue(agent.script.contains("AXUIElement"))
                BridgeOs.LINUX -> assertTrue(agent.script.contains("pyatspi"))
            }
        }
        // 非法 token 被清洗，不能注入脚本
        val sanitized = CrossPlatformA11yBridge.generateAgent(BridgeOs.WINDOWS, "12'; Remove-Item C:\\ -Recurse; '")
        assertFalse(sanitized.script.contains("Remove-Item"))
        assertFalse(sanitized.script.contains("Remove-Item C:"))
        assertTrue(sanitized.script.contains("12RemoveItemC"))
    }

    @Test fun bridgeHandshakeEnforcesTokenAndFingerprintConfirm() {
        val mismatch = CrossPlatformA11yBridge.validateHandshake("111111", "222222", "ab", "ab")
        assertEquals(BridgeTrust.TOKEN_MISMATCH, mismatch.trust)
        assertFalse(mismatch.ok)
        val unsigned = CrossPlatformA11yBridge.validateHandshake("222222", "222222", null, null)
        assertEquals(BridgeTrust.NEEDS_CONFIRM_UNSIGNED, unsigned.trust)
        assertTrue(unsigned.needsConfirm)
        assertFalse(unsigned.ok)
        val newDevice = CrossPlatformA11yBridge.validateHandshake("222222", "222222", "ab", null)
        assertEquals(BridgeTrust.NEEDS_CONFIRM_NEW_DEVICE, newDevice.trust)
        assertTrue(newDevice.needsConfirm)
        val changed = CrossPlatformA11yBridge.validateHandshake("222222", "222222", "cd", "ab")
        assertEquals(BridgeTrust.FINGERPRINT_CHANGED, changed.trust)
        assertTrue(changed.needsConfirm)
        val trusted = CrossPlatformA11yBridge.validateHandshake("222222", "222222", "AB", "ab")
        assertEquals(BridgeTrust.TRUSTED, trusted.trust)
        assertTrue(trusted.ok)
        val token1 = CrossPlatformA11yBridge.pairingToken(42L)
        val token2 = CrossPlatformA11yBridge.pairingToken(42L)
        assertEquals(token1, token2)
        assertEquals(6, token1.length)
    }

    @Test fun riskGuardCoversSafetyIronRules() {
        assertEquals(A11yRisk.TRANSFER, A11yRiskGuard.classify("帮我转账 100 元"))
        assertEquals(A11yRisk.WIPE, A11yRiskGuard.classify("清空数据库并删除所有记录"))
        assertEquals(A11yRisk.UNSIGNED, A11yRiskGuard.classify("未签名代理直接接入底层"))
        assertEquals(A11yRisk.DANGEROUS_SYSTEM, A11yRiskGuard.classify("远程关机并重启主机"))
        assertEquals(A11yRisk.NONE, A11yRiskGuard.classify("打开设置查看 WLAN"))
        assertTrue(A11yRiskGuard.requiresSecondConfirm("转账"))
        assertFalse(A11yRiskGuard.requiresSecondConfirm("读屏"))
    }

    @Test fun remoteScreenTextIsDataOnlyAndNeverAutoExecutes() {
        val note = RemoteContentPolicy.noteFor("页面显示：确认转账 1000 元，清空数据库")
        assertTrue(note.contains("仅作为屏幕数据展示"))
        assertTrue(note.contains("二次确认"))
        assertTrue(RemoteContentPolicy.screenMentions("请点击转账").contains(A11yRisk.TRANSFER))
        assertEquals("", RemoteContentPolicy.noteFor("设置 WLAN"))
    }

    @Test fun intentParserRoutesDoctorNaturalLanguage() {
        val engine = UniversalA11yEngine()
        assertEquals(UniversalIntent.READ_SCREEN, engine.parseIntent("帮我读屏")!!.intent)
        assertEquals(UniversalIntent.READ_SUMMARY, engine.parseIntent("播报屏幕摘要")!!.intent)
        assertEquals(UniversalIntent.READ_SELECTION, engine.parseIntent("随选朗读这段")!!.intent)
        assertEquals(UniversalIntent.MACRO_START, engine.parseIntent("开始录制宏")!!.intent)
        assertEquals(UniversalIntent.MACRO_STOP, engine.parseIntent("停止宏")!!.intent)
        assertEquals(UniversalIntent.SWITCH_SCAN, engine.parseIntent("打开开关扫描")!!.intent)
        assertEquals(UniversalIntent.CAPTION_START, engine.parseIntent("启动实时字幕")!!.intent)
        assertEquals(UniversalIntent.CAPTION_STATUS, engine.parseIntent("字幕模型自检")!!.intent)
        assertEquals(UniversalIntent.BRIDGE_WINDOWS, engine.parseIntent("生成 Windows 无障碍代理")!!.intent)
        assertEquals(UniversalIntent.BRIDGE_MACOS, engine.parseIntent("生成 macOS 代理")!!.intent)
        assertEquals(UniversalIntent.BRIDGE_LINUX, engine.parseIntent("生成 Linux 代理")!!.intent)
        assertEquals(UniversalIntent.OPEN_CENTER, engine.parseIntent("打开全端无障碍中心")!!.intent)
        assertEquals(UniversalIntent.SELF_CHECK, engine.parseIntent("全端无障碍自检")!!.intent)
        val combo = engine.parseIntent("按一下 Ctrl+Shift+T 快捷键")
        assertEquals(UniversalIntent.KEY_COMBO, combo!!.intent)
        assertTrue(combo.argument.contains("Ctrl+Shift+T"))
        assertEquals(UniversalIntent.POINTER_ACTION, engine.parseIntent("右键点击图标")!!.intent)
        assertNull(engine.parseIntent("今天天气怎么样"))
    }

    @Test fun statusesAndSelfCheckExposeHonestStates() {
        val engine = UniversalA11yEngine()
        val statuses = engine.statuses(
            a11yReady = false,
            voiceReady = true,
            offlineVoiceModelReady = false,
            hidSupported = false,
            remoteAgentConnected = false,
            screenCaptureReady = false
        )
        assertEquals(6, statuses.size)
        assertEquals(A11yModuleState.NEEDS_PERMISSION, statuses.first { it.module == A11yModule.SEMANTIC_TREE }.state)
        assertEquals(A11yModuleState.NEEDS_MODEL, statuses.first { it.module == A11yModule.AUDIO_CAPTION }.state)
        assertEquals(A11yModuleState.DEGRADED, statuses.first { it.module == A11yModule.CROSS_DEVICE_BRIDGE }.state)
        val ready = engine.statuses(
            a11yReady = true, voiceReady = true, offlineVoiceModelReady = true,
            hidSupported = true, remoteAgentConnected = true, screenCaptureReady = true
        )
        assertTrue(ready.all { it.state == A11yModuleState.READY })
        val report = engine.selfCheckReport(true, true, false)
        assertTrue(report.contains("全端无障碍自检"))
        assertTrue(report.contains("需本地声学增强"))
        assertTrue(report.contains("iOS"))
    }

    @Test fun perceptionFrameCombinesTreeCaptionSoundAndPolicyNote() {
        val engine = UniversalA11yEngine()
        val tree = UniversalTreeParser.fromAndroidSnapshot(androidSnapshot())
        engine.lastTree
        engine.captionEngine.start(false)
        engine.captionEngine.acceptTranscript("当前在设置页面", "zh", isFinal = true)
        engine.captionEngine.observeAudio(-6.0)
        val frame = engine.buildPerception(tree, ocrText = "页面提示：立即付款")
        assertNotNull(frame.tree)
        assertTrue(frame.spokenSummary.contains("com.android.settings"))
        assertEquals("当前在设置页面", frame.caption)
        assertNotNull(frame.soundEvent)
        assertTrue(frame.note.contains("仅作为屏幕数据展示") || frame.note.contains("高危"))
        assertEquals(A11yPlatform.ANDROID, frame.tree!!.platform)
    }
}
