package com.shadow.allthings.universal

import com.shadow.allthings.automation.ScreenSnapshot

/**
 * 数字生命内置「全能感官与交互引擎」统一门面。
 *
 * 六个内置标准模块全部在这里统一调度：语义树、随选/全屏读屏、桌面键鼠/指针、
 * 开关/宏、环境声/字幕、跨端桥接。Android 本机能力直接走现有无障碍/OCR/语音，
 * 电脑端走统一协议 + 一次性代理，所有不可用/未装模型状态都如实回报。
 */
class UniversalA11yEngine {

    val macroRecorder = UniversalMacroRecorder()
    val captionEngine = UniversalCaptionEngine()

    var lastTree: UniversalTree? = null
        private set
    var lastRead: ReadAloudResult? = null
        private set
    var lastPerception: PerceptionFrame? = null
        private set
    var lastMacro: UniversalMacro? = null
        private set
    var lastAgent: BridgeAgent? = null
        private set
    var lastNote: String = "全端无障碍引擎待命"
        private set

    fun clearState() {
        lastTree = null
        lastRead = null
        lastPerception = null
        lastMacro = null
        lastAgent = null
        lastNote = "全端无障碍引擎待命"
    }

    fun adoptAndroidSnapshot(snapshot: ScreenSnapshot?): UniversalTree? {
        if (snapshot == null) {
            lastNote = "无障碍快照为空：服务未开启或当前为安全窗口"
            return null
        }
        val tree = UniversalTreeParser.fromAndroidSnapshot(snapshot)
        lastTree = tree
        lastNote = "读取 ${A11yPlatform.ANDROID.label} 语义树：${tree.nodes.size} 个节点，${tree.interactiveCount} 个可交互"
        return tree
    }

    fun adoptAndroidElements(packageName: String, elements: List<com.shadow.allthings.automation.UiElement>): UniversalTree {
        val tree = UniversalTreeParser.fromAndroidElements(packageName, elements)
        lastTree = tree
        lastNote = "读取 ${tree.nodes.size} 个节点"
        return tree
    }

    fun adoptRemoteTree(platform: A11yPlatform, json: String): Result<UniversalTree> {
        if (platform == A11yPlatform.IOS) {
            return Result.failure(IllegalStateException(CrossPlatformA11yBridge.unsupportedReason(platform)))
        }
        val parsed = UniversalTreeParser.parseRemote(platform, json)
        parsed.onSuccess {
            lastTree = it
            lastNote = "接入 ${platform.label} 语义树：${it.nodes.size} 个节点"
        }.onFailure {
            lastNote = "远程语义树解析失败：${it.message}"
        }
        return parsed
    }

    fun buildPerception(
        tree: UniversalTree? = lastTree,
        ocrText: String? = null,
        sourceLabel: String = tree?.platform?.label?.let { "手机/电脑：$it" } ?: "本机",
        caption: String = captionEngine.snapshot().text,
        soundEvent: SoundEvent? = captionEngine.snapshot().soundEvent
    ): PerceptionFrame {
        val read = readAloud(tree, ocrText)
        val mentions = RemoteContentPolicy.noteFor(ocrText.orEmpty() + " " + tree?.readableLines(40)?.joinToString(" ").orEmpty())
        val frame = PerceptionFrame(
            tree = tree,
            sourceLabel = sourceLabel,
            spokenSummary = read.summary,
            caption = caption,
            soundEvent = soundEvent?.label,
            note = listOf(read.note, mentions).filter { it.isNotBlank() }.joinToString("；")
        )
        lastPerception = frame
        return frame
    }

    fun readAloud(
        tree: UniversalTree?,
        ocrText: String? = null,
        selectionIds: Set<String>? = null,
        summaryOnly: Boolean = false,
        maxChars: Int = 600
    ): ReadAloudResult {
        val selected = if (!selectionIds.isNullOrEmpty()) {
            selectionIds.mapNotNull { tree?.findById(it) }
        } else emptyList()
        if (selected.isNotEmpty()) {
            val text = selected.joinToString("，") { it.safeText }.trim()
            val safe = text.take(maxChars)
            val result = ReadAloudResult(
                ok = safe.isNotBlank(),
                text = safe,
                summary = "已选 ${selected.size} 条：" + safe.take(120),
                source = "无障碍选区",
                selectedCount = selected.size,
                fromPlatform = tree?.platform ?: A11yPlatform.UNKNOWN,
                note = if (selected.any { it.password }) "选区含密码框，已按安全策略隐藏内容" else "随选朗读"
            )
            lastRead = result
            return result
        }
        val treeLines = tree?.readableLines(80).orEmpty()
        if (treeLines.isNotEmpty()) {
            val raw = treeLines.joinToString("，")
            val spoken = if (summaryOnly) summaryOf(tree, maxChars) else raw.take(maxChars)
            val mention = RemoteContentPolicy.noteFor(raw)
            val result = ReadAloudResult(
                ok = spoken.isNotBlank(),
                text = spoken,
                summary = tree?.summary().orEmpty().ifBlank { summaryOf(tree, maxChars) },
                source = if (summaryOnly) "无障碍语义摘要" else "无障碍语义树",
                fromPlatform = tree?.platform ?: A11yPlatform.UNKNOWN,
                note = listOf(if (tree?.hasPasswordField == true) "已跳过密码字段" else "", mention)
                    .filter { it.isNotBlank() }.joinToString("；")
            )
            lastRead = result
            return result
        }
        val ocr = ocrText?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (ocr.isNotBlank()) {
            val spoken = ocr.take(maxChars)
            val mention = RemoteContentPolicy.noteFor(ocr)
            val result = ReadAloudResult(
                ok = true,
                text = spoken,
                summary = if (summaryOnly) "OCR 规则摘要：" + ocr.take(120) else ocr.take(160),
                source = "离线 OCR",
                fromPlatform = tree?.platform ?: A11yPlatform.UNKNOWN,
                note = listOf("无障碍树无可用文字，已回退离线 OCR", mention)
                    .filter { it.isNotBlank() }.joinToString("；")
            )
            lastRead = result
            return result
        }
        val result = ReadAloudResult(
            ok = false,
            text = "",
            summary = "当前屏幕没有读到可朗读的文字",
            source = "无",
            selectedCount = 0,
            fromPlatform = tree?.platform ?: A11yPlatform.UNKNOWN,
            note = "请开启无障碍服务或授予截屏/OCR 权限后重试"
        )
        lastRead = result
        return result
    }

    private fun summaryOf(tree: UniversalTree?, maxChars: Int): String {
        if (tree == null) return ""
        return tree.summary().take(maxChars)
    }

    fun statuses(
        a11yReady: Boolean,
        voiceReady: Boolean,
        offlineVoiceModelReady: Boolean,
        hidSupported: Boolean = true,
        remoteAgentConnected: Boolean = false,
        screenCaptureReady: Boolean = false
    ): List<A11yModuleStatus> {
        val caption = captionEngine.snapshot()
        return listOf(
            A11yModuleStatus(
                A11yModule.SEMANTIC_TREE,
                if (a11yReady) A11yModuleState.READY else A11yModuleState.NEEDS_PERMISSION,
                if (a11yReady) "Android 无障碍语义树在线；支持解析 Windows UIA / macOS AX / Linux AT-SPI JSON"
                else "需开启系统无障碍服务；电脑端还需运行已签名代理"
            ),
            A11yModuleStatus(
                A11yModule.READ_ALOUD,
                if (voiceReady && (a11yReady || screenCaptureReady)) A11yModuleState.READY else A11yModuleState.NEEDS_PERMISSION,
                when {
                    !voiceReady -> "语音播报被关闭"
                    !a11yReady && !screenCaptureReady -> "需无障碍授权或截屏授权，用于全屏读屏与随选朗读"
                    else -> "无障碍节点优先 + 纯手写传统像素 OCR 兜底；支持选读、全屏朗读与规则摘要"
                }
            ),
            A11yModuleStatus(
                A11yModule.KEYBOARD_POINTER,
                if (a11yReady) A11yModuleState.READY else A11yModuleState.NEEDS_PERMISSION,
                when {
                    !a11yReady -> "需无障碍授权以驱动本机点击/滑动/输入"
                    !hidSupported -> "本机手势与输入法就绪；当前设备不支持蓝牙 HID 外设"
                    else -> "本机手势/IME 就绪；桌面键鼠走蓝牙 HID（仅 ASCII）或已签名代理（完整组合键/中文）"
                }
            ),
            A11yModuleStatus(
                A11yModule.SWITCH_MACRO,
                if (a11yReady) A11yModuleState.READY else A11yModuleState.NEEDS_PERMISSION,
                if (a11yReady) "单/多开关扫描与宏录制回放；高危步骤需二次确认"
                else "需无障碍授权后录制和回放界面宏"
            ),
            A11yModuleStatus(
                A11yModule.AUDIO_CAPTION,
                if (offlineVoiceModelReady) A11yModuleState.READY else A11yModuleState.NEEDS_MODEL,
                if (offlineVoiceModelReady) "本地声学识别增强已就绪，可实时字幕与环境声事件"
                else "未启用本地声学识别增强：当前仅基础字幕管线与响度异常提醒，完整能力需本地声学增强"
            ),
            A11yModuleStatus(
                A11yModule.CROSS_DEVICE_BRIDGE,
                if (remoteAgentConnected) A11yModuleState.READY else A11yModuleState.DEGRADED,
                if (remoteAgentConnected) "已连接已签名电脑代理"
                else "可一键生成 Windows/macOS/Linux 代理并校验配对码与签名指纹；iOS 不支持系统级控制；未连接时仅本机可用"
            )
        )
    }

    fun selfCheckReport(
        a11yReady: Boolean,
        voiceReady: Boolean,
        offlineVoiceModelReady: Boolean,
        hidSupported: Boolean = true,
        remoteAgentConnected: Boolean = false,
        screenCaptureReady: Boolean = false
    ): String = buildString {
        append("全端无障碍自检：")
        statuses(a11yReady, voiceReady, offlineVoiceModelReady, hidSupported, remoteAgentConnected, screenCaptureReady)
            .forEach { append("［${it.module.label}：${it.state.label}］") }
        append("；iOS 普通第三方 App 无系统级读/控权限，已明确不支持")
    }

    fun generateAgent(os: BridgeOs, token: String = CrossPlatformA11yBridge.pairingToken(), port: Int = 8765): BridgeAgent {
        val agent = CrossPlatformA11yBridge.generateAgent(os, token, port)
        lastAgent = agent
        lastNote = "已生成 ${os.label} 无障碍代理脚本（配对码已嵌入，请核对签名指纹后使用）"
        return agent
    }

    fun validateAgent(token: String, expectedToken: String, fingerprint: String?, trusted: String?): BridgeTrustResult =
        CrossPlatformA11yBridge.validateHandshake(token, expectedToken, fingerprint, trusted)

    fun startMacro() {
        macroRecorder.start()
        lastNote = "宏录制已开始：正在记录无障碍点击/输入/滚动/滑动/组合键"
    }

    fun stopMacro(name: String = "无障碍宏", platform: A11yPlatform = A11yPlatform.ANDROID): UniversalMacro? {
        val macro = macroRecorder.stop(name, platform)
        lastMacro = macro
        lastNote = if (macro == null) "宏录制结束：没有录到有效步骤" else "宏「${macro.name}」已保存，共 ${macro.steps.size} 步"
        return macro
    }

    fun startCaption(offlineModelReady: Boolean = false): CaptionSnapshot {
        val snap = captionEngine.start(offlineModelReady)
        lastNote = snap.note
        return snap
    }

    fun stopCaption(): CaptionSnapshot {
        val snap = captionEngine.stop()
        lastNote = snap.note
        return snap
    }

    fun parseIntent(raw: String): UniversalIntentMatch? {
        val text = raw.trim()
        if (text.isBlank()) return null
        val lower = text.lowercase()
        fun has(vararg words: String) = words.any { lower.contains(it) }
        return when {
            has("打开", "进入") && has("全端无障碍", "全平台无障碍", "无障碍功能中心", "无障碍中心") ->
                UniversalIntentMatch(UniversalIntent.OPEN_CENTER)
            has("无障碍自检", "引擎自检", "全端自检") -> UniversalIntentMatch(UniversalIntent.SELF_CHECK)
            has("字幕", "声音识别", "环境声音", "听觉") && has("模型", "自检", "状态") ->
                UniversalIntentMatch(UniversalIntent.CAPTION_STATUS)
            has("启动字幕", "打开字幕", "实时字幕", "环境声音识别", "听声音") ->
                UniversalIntentMatch(UniversalIntent.CAPTION_START)
            has("停止宏", "结束宏", "停止录制宏", "保存宏", "结束录制") ->
                UniversalIntentMatch(UniversalIntent.MACRO_STOP)
            has("开始录制宏", "开始宏录制", "录制宏", "开始录宏", "录一个宏") ->
                UniversalIntentMatch(UniversalIntent.MACRO_START)
            has("开关扫描", "单开关", "多开关", "扫描点击", "开关控制") ->
                UniversalIntentMatch(UniversalIntent.SWITCH_SCAN)
            has("生成") && has("windows", "win") && has("代理", "桥接") ->
                UniversalIntentMatch(UniversalIntent.BRIDGE_WINDOWS)
            has("生成") && has("macos", "mac", "苹果") && has("代理", "桥接") ->
                UniversalIntentMatch(UniversalIntent.BRIDGE_MACOS)
            has("生成") && has("linux") && has("代理", "桥接") ->
                UniversalIntentMatch(UniversalIntent.BRIDGE_LINUX)
            has("随选朗读", "点选朗读", "选读", "框选朗读", "读选中的") ->
                UniversalIntentMatch(UniversalIntent.READ_SELECTION)
            has("屏幕摘要", "总结屏幕", "摘要播报", "屏幕总结", "总结一下屏幕") ->
                UniversalIntentMatch(UniversalIntent.READ_SUMMARY)
            has("全屏朗读", "全屏读屏", "朗读屏幕", "读一下屏幕", "念一下屏幕", "读屏") ->
                UniversalIntentMatch(UniversalIntent.READ_SCREEN)
            has("快捷键", "组合键", "按键") && Regex("[A-Za-z]+(?:\\s*\\+\\s*[A-Za-z0-9]+)+").containsMatchIn(text) ->
                UniversalIntentMatch(UniversalIntent.KEY_COMBO, Regex("[A-Za-z]+(?:\\s*\\+\\s*[A-Za-z0-9]+)+").find(text)?.value.orEmpty())
            has("右键", "双击", "拖拽", "贝塞尔") ->
                UniversalIntentMatch(UniversalIntent.POINTER_ACTION, text)
            has("连接电脑", "跨端无障碍", "电脑无障碍", "全端无障碍") ->
                UniversalIntentMatch(UniversalIntent.OPEN_CENTER)
            else -> null
        }
    }
}
