package com.shadow.allthings.universal

/** 跨端无障碍支持的平台标识；iOS 普通第三方 App 无法系统级读/控其他 App，明确标记不支持。 */
enum class A11yPlatform(val label: String, val controllable: Boolean = true) {
    ANDROID("手机 Android"),
    WINDOWS("电脑 Windows"),
    MACOS("电脑 macOS"),
    LINUX("电脑 Linux"),
    IOS("手机 iOS（不支持系统级控制）", controllable = false),
    UNKNOWN("未知平台")
}

enum class A11yRole(val label: String) {
    WINDOW("窗口"),
    DIALOG("弹窗"),
    BUTTON("按钮"),
    LINK("链接"),
    TEXT("文本"),
    INPUT("输入框"),
    LIST("列表"),
    LIST_ITEM("列表项"),
    MENU("菜单"),
    MENU_ITEM("菜单项"),
    TAB("标签页"),
    CHECKBOX("复选框"),
    SWITCH("开关"),
    SLIDER("滑块"),
    IMAGE("图像"),
    CONTAINER("容器"),
    UNKNOWN("控件")
}

data class NodeBounds(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val valid: Boolean get() = width > 0 && height > 0
}

/** 平台无关的统一无障碍语义节点：Android / UIA / AX / AT-SPI 全部归一到这一份结构。 */
data class UniversalNode(
    val id: String,
    val parentId: String? = null,
    val role: A11yRole = A11yRole.UNKNOWN,
    val label: String = "",
    val value: String = "",
    val description: String = "",
    val packageName: String = "",
    val viewId: String = "",
    val bounds: NodeBounds = NodeBounds(),
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val focused: Boolean = false,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val password: Boolean = false,
    val platform: A11yPlatform = A11yPlatform.UNKNOWN
) {
    /** 供朗读/展示的安全文本：密码字段永不输出明文。 */
    val safeText: String
        get() = when {
            password -> "密码输入框"
            label.isNotBlank() -> label
            value.isNotBlank() -> value
            description.isNotBlank() -> description
            else -> ""
        }

    val interactive: Boolean get() = clickable || editable
}

data class UniversalTree(
    val platform: A11yPlatform,
    val packageName: String = "",
    val windowTitle: String = "",
    val nodes: List<UniversalNode> = emptyList(),
    val source: String = "local",
    val capturedAt: Long = System.currentTimeMillis()
) {
    val interactiveCount: Int get() = nodes.count { it.interactive }
    val editableCount: Int get() = nodes.count { it.editable }
    val passwordCount: Int get() = nodes.count { it.password }
    val hasPasswordField: Boolean get() = passwordCount > 0

    fun findByText(text: String): UniversalNode? {
        val keyword = text.trim()
        if (keyword.isBlank()) return null
        return nodes.firstOrNull { it.safeText.equals(keyword, true) }
            ?: nodes.firstOrNull { it.safeText.contains(keyword, true) || it.description.contains(keyword, true) }
    }

    fun findById(id: String): UniversalNode? = nodes.firstOrNull { it.id == id }

    /** 屏幕可读文本（已过滤密码、空白与重复）。 */
    fun readableLines(max: Int = 80): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (node in nodes) {
            if (node.password) continue
            val text = node.safeText.replace(Regex("\\s+"), " ").trim()
            if (text.isBlank()) continue
            if (seen.add(text)) out.add(text)
            if (out.size >= max) break
        }
        return out
    }

    fun outline(max: Int = 60): String = readableLines(max).mapIndexed { i, s -> "#${i + 1} $s" }.joinToString("\n")

    /** 本地规则摘要，不调用大模型、不编造界面没有的内容。 */
    fun summary(maxNodes: Int = 4): String {
        val title = windowTitle.trim().ifBlank { packageName.trim().ifBlank { "当前界面" } }
        val lines = readableLines(60)
        val controls = nodes.filter { it.interactive && !it.password && it.safeText.isNotBlank() }
            .map { it.safeText }.distinct().take(maxNodes)
        if (lines.isEmpty() && controls.isEmpty()) return "$title：未读到可朗读内容"
        val firstLines = lines.take(maxNodes).joinToString("；")
        return buildString {
            append(title).append("：")
            append(firstLines)
            if (controls.isNotEmpty()) append("。可操作项：").append(controls.joinToString("、"))
            if (nodes.size > maxNodes * 2) append("（共 ${nodes.size} 个节点）")
        }
    }
}

enum class A11yModule(val label: String) {
    SEMANTIC_TREE("全界面语义树"),
    READ_ALOUD("随选朗读 / 全屏读屏"),
    KEYBOARD_POINTER("桌面键鼠 / 指针仿真"),
    SWITCH_MACRO("开关控制 / 宏序列"),
    AUDIO_CAPTION("环境声音 / 实时字幕"),
    CROSS_DEVICE_BRIDGE("跨端无障碍桥接")
}

enum class A11yModuleState(val label: String) {
    READY("已就绪"),
    NEEDS_PERMISSION("需授权"),
    NEEDS_MODEL("需本地声学增强"),
    DEGRADED("降级可用"),
    UNSUPPORTED("设备不支持")
}

data class A11yModuleStatus(
    val module: A11yModule,
    val state: A11yModuleState,
    val detail: String
)

/** 数字生命统一感知帧：把手机/电脑界面、字幕、声音事件合成一份供总控消费。 */
data class PerceptionFrame(
    val tree: UniversalTree? = null,
    val sourceLabel: String = "本机",
    val spokenSummary: String = "",
    val caption: String = "",
    val soundEvent: String? = null,
    val note: String = "",
    val capturedAt: Long = System.currentTimeMillis()
)

data class ReadAloudResult(
    val ok: Boolean,
    val text: String,
    val summary: String,
    val source: String,
    val selectedCount: Int = 1,
    val fromPlatform: A11yPlatform = A11yPlatform.UNKNOWN,
    val note: String = ""
)

enum class UniversalIntent(val label: String) {
    OPEN_CENTER("打开全端无障碍中心"),
    READ_SCREEN("读屏/朗读当前屏幕"),
    READ_SUMMARY("屏幕内容摘要播报"),
    READ_SELECTION("随选朗读"),
    KEY_COMBO("桌面键盘组合键"),
    POINTER_ACTION("桌面指针动作"),
    MACRO_START("开始宏录制"),
    MACRO_STOP("停止宏录制"),
    SWITCH_SCAN("开关扫描"),
    CAPTION_START("启动实时字幕/环境声"),
    CAPTION_STATUS("字幕/声音模型自检"),
    BRIDGE_WINDOWS("生成 Windows 无障碍代理"),
    BRIDGE_MACOS("生成 macOS 无障碍代理"),
    BRIDGE_LINUX("生成 Linux 无障碍代理"),
    SELF_CHECK("全端无障碍自检")
}

data class UniversalIntentMatch(
    val intent: UniversalIntent,
    val argument: String = ""
)
