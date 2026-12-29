package com.shadow.allthings.omni

import com.shadow.allthings.automation.ScreenFingerprint
import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.automation.VisualDemonstrationLearner
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.memory.UiStructureMemory
import java.util.Locale
import kotlin.math.abs

/**
 * v5.1 阶段 4：离线应用命令地图。
 *
 * 复用界面结构记忆（UiStructureMemory）、自主探索（AutonomousExplorer）与手势示教
 * （VisualDemonstrationLearner）产出的界面语义与锚点，沉淀为确定性重放命令；
 * 不依赖目标 App 的公开接口、不插桩、不调用外部推理服务。
 */
enum class AppCommandAction(val label: String) {
    OPEN_APP("打开应用"),
    TAP_TEXT("点击文字"),
    TAP_DESC("点击描述"),
    TAP_ID("点击ID"),
    TAP_POINT("点按坐标"),
    INPUT("输入文本"),
    SWIPE_UP("上滑"),
    SWIPE_DOWN("下滑"),
    SWIPE_LEFT("左滑"),
    SWIPE_RIGHT("右滑"),
    SCROLL("列表滑动"),
    BACK("返回"),
    HOME("回桌面"),
    WAIT("等待")
}

data class AppCommandStep(
    val action: AppCommandAction,
    val target: String = "",
    val viewId: String = "",
    val hint: String = "",
    val optional: Boolean = false
) {
    fun render(): String = buildString {
        append(action.name)
        if (target.isNotBlank()) append(" ").append(target)
        if (hint.isNotBlank()) append("（").append(hint).append("）")
    }
}

data class AppScreenMap(
    val packageName: String,
    val fingerprint: String,
    val title: String,
    val anchors: List<String>,
    val editableAnchors: List<String>,
    val navigation: List<String>,
    val elementCount: Int,
    val updatedAt: Long
) {
    fun summary(): String =
        "界面「$title」锚点 ${anchors.size} 个｜可输入 ${editableAnchors.size} 个｜导航 ${navigation.size} 个｜元素 $elementCount"
}

data class AppCommand(
    val id: String,
    val packageName: String,
    val goal: String,
    val steps: List<AppCommandStep>,
    val anchors: List<String>,
    val confidence: Float,
    val source: String,
    val learnedAt: Long
) {
    /** 全部步骤都基于语义锚点/固定动作，不含盲坐标，才可称为确定性重放。 */
    val deterministic: Boolean get() = steps.isNotEmpty() && steps.all { s ->
        when (s.action) {
            AppCommandAction.TAP_POINT -> false
            AppCommandAction.TAP_TEXT, AppCommandAction.TAP_DESC, AppCommandAction.TAP_ID,
            AppCommandAction.OPEN_APP, AppCommandAction.INPUT -> s.target.isNotBlank()
            else -> true
        }
    }

    fun summary(): String = buildString {
        append("命令「").append(goal).append("」[").append(packageName).append("]")
        append(" ").append(steps.size).append(" 步")
        append(if (deterministic) "｜确定性" else "｜含坐标兜底")
        append("｜置信 ").append(String.format(Locale.US, "%.2f", confidence))
        append("｜来源=").append(source)
    }

    fun render(): String = steps.mapIndexed { i, s -> "${i + 1}. ${s.render()}" }.joinToString("\n")
}

data class AppCommandStats(
    val screens: Int,
    val packages: Int,
    val commands: Int
) {
    fun summary(): String = "应用命令地图：$packages 个应用 / $screens 个界面 / $commands 条命令"
}

object AppCommandMap {

    private const val MAX_COMMANDS = 500
    private const val MAX_SCREENS_PER_PACKAGE = 24
    private const val FIELD_SEP = "\u001F"

    private val lock = Any()
    private val screens = LinkedHashMap<String, LinkedHashMap<String, AppScreenMap>>()
    private val commands = LinkedHashMap<String, AppCommand>()
    private var memory: UiStructureMemory? = null

    fun attachMemory(uiMemory: UiStructureMemory?) {
        synchronized(lock) { memory = uiMemory }
    }

    fun resetForTest() {
        synchronized(lock) {
            screens.clear()
            commands.clear()
            memory = null
        }
    }

    fun clearCacheForTest() {
        synchronized(lock) {
            screens.clear()
            commands.clear()
        }
    }

    fun stats(): AppCommandStats = synchronized(lock) {
        val screenCount = screens.values.sumOf { it.size }
        val pkgs = (screens.keys + commands.values.map { it.packageName }).distinct().size
        AppCommandStats(screenCount, pkgs, commands.size)
    }

    fun summary(): String = stats().summary()

    /** 从一次界面快照离线提炼语义地图：锚点、输入框与导航语义。 */
    fun buildScreenMap(
        snapshot: ScreenSnapshot,
        title: String = "",
        now: Long = System.currentTimeMillis()
    ): AppScreenMap {
        val elements = snapshot.elements
        val anchors = elements.asSequence()
            .filter { it.clickable && !it.password && it.label.isNotBlank() }
            .map { it.label.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(40)
            .toList()
        val editable = elements.asSequence()
            .filter { it.editable && !it.password }
            .map { it.label.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(20)
            .toList()
        val navWords = listOf("返回", "back", "主页", "首页", "home", "菜单", "menu", "搜索", "search", "更多", "more", "设置", "settings")
        val navigation = elements.asSequence()
            .map { it.label.trim() }
            .filter { label -> label.isNotBlank() && navWords.any { label.contains(it, true) } }
            .distinct()
            .take(20)
            .toList()
        val resolvedTitle = title.ifBlank {
            elements.firstOrNull { !it.clickable && it.text.trim().length in 2..30 }?.text?.trim().orEmpty()
        }
        val fp = snapshot.fingerprint.ifBlank {
            ScreenFingerprint.of(snapshot.packageName, elements)
        }
        return AppScreenMap(
            packageName = snapshot.packageName,
            fingerprint = fp,
            title = resolvedTitle.ifBlank { snapshot.packageName },
            anchors = anchors,
            editableAnchors = editable,
            navigation = navigation,
            elementCount = elements.size,
            updatedAt = now
        )
    }

    /** 沉淀界面语义地图，并同步写入界面结构记忆。 */
    fun rememberScreen(
        snapshot: ScreenSnapshot,
        title: String = "",
        now: Long = System.currentTimeMillis(),
        persistToMemory: Boolean = true
    ): AppScreenMap {
        val map = buildScreenMap(snapshot, title, now)
        if (map.packageName.isBlank()) return map
        synchronized(lock) {
            val inner = screens.getOrPut(map.packageName) { LinkedHashMap() }
            inner[map.fingerprint] = map
            while (inner.size > MAX_SCREENS_PER_PACKAGE) {
                val eldest = inner.keys.firstOrNull() ?: break
                inner.remove(eldest)
            }
            if (persistToMemory) {
                memory?.let { mem ->
                    runCatching { mem.remember(UiStructureMemory.fromSnapshot(snapshot)) }
                }
            }
        }
        return map
    }

    fun screenMap(packageName: String): AppScreenMap? = synchronized(lock) {
        screens[packageName]?.values?.maxByOrNull { it.updatedAt }
    }

    fun screensOf(packageName: String): List<AppScreenMap> = synchronized(lock) {
        screens[packageName]?.values?.sortedByDescending { it.updatedAt } ?: emptyList()
    }

    /** 从单屏快照离线生成确定性命令；只有界面真有对应锚点时才返回，不编造路径。 */
    fun buildCommandFromScreen(
        packageName: String,
        goal: String,
        snapshot: ScreenSnapshot,
        now: Long = System.currentTimeMillis(),
        persist: Boolean = true
    ): AppCommand? {
        val pkg = packageName.ifBlank { snapshot.packageName }
        val g = goal.trim()
        if (pkg.isBlank() || g.isBlank()) return null
        val elements = snapshot.elements
        val inputMatch = Regex("(?:输入|填写|键入|写入)(?:内容)?[:：\\s]*(.+)$").find(g)
        val inputValue = inputMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val target = matchElement(elements, g, inputValue.isNotBlank())
        val steps = ArrayList<AppCommandStep>()
        var source = "offline-screen"
        var confidence = 0.9f
        if (inputValue.isNotBlank()) {
            val field = target?.takeIf { it.editable }
                ?: elements.firstOrNull { it.editable && it.enabled && !it.password }
            if (field != null && field.label.isNotBlank()) {
                steps.add(AppCommandStep(AppCommandAction.TAP_TEXT, target = field.label.trim(), viewId = field.viewId))
                steps.add(
                    AppCommandStep(
                        AppCommandAction.INPUT,
                        target = inputValue,
                        viewId = field.viewId,
                        hint = "字段=${field.label.trim()}"
                    )
                )
                source = "offline-screen-input"
                confidence = 0.9f
            }
        }
        if (steps.isEmpty() && target != null) {
            val label = target.label.trim()
            val step = when {
                target.desc.isNotBlank() && target.text.isBlank() ->
                    AppCommandStep(AppCommandAction.TAP_DESC, target = label, viewId = target.viewId, hint = target.desc)
                target.viewId.isNotBlank() && label.isBlank() ->
                    AppCommandStep(AppCommandAction.TAP_ID, target = target.viewId, hint = "控件ID")
                else -> AppCommandStep(AppCommandAction.TAP_TEXT, target = label, viewId = target.viewId)
            }
            steps.add(step)
            if (target.editable && inputValue.isBlank()) {
                confidence = 0.72f
                steps[0] = steps[0].copy(hint = "聚焦输入框（未给出待输入内容）")
            } else {
                confidence = if (label.equals(g, true)) 0.95f else 0.88f
            }
        }
        if (steps.isEmpty()) {
            val fallback = fallbackAction(g)
            if (fallback != null) {
                steps.add(fallback)
                source = "offline-screen-action"
                confidence = if (fallback.action == AppCommandAction.OPEN_APP) 0.8f else 0.9f
            }
        }
        if (steps.isEmpty()) return null
        return record(
            packageName = pkg,
            goal = g,
            steps = steps,
            anchors = anchorsOf(steps),
            confidence = confidence,
            source = source,
            now = now,
            persist = persist
        )
    }

    fun record(
        packageName: String,
        goal: String,
        steps: List<AppCommandStep>,
        anchors: List<String> = anchorsOf(steps),
        confidence: Float = 0.9f,
        source: String = "manual",
        now: Long = System.currentTimeMillis(),
        persist: Boolean = true
    ): AppCommand? {
        val pkg = packageName.trim()
        val g = goal.trim()
        if (pkg.isBlank() || g.isBlank() || steps.isEmpty()) return null
        val cleanSteps = steps.filter { it.action != AppCommandAction.WAIT || it.hint.isNotBlank() || it.target.isNotBlank() }
        if (cleanSteps.isEmpty()) return null
        val key = commandKey(pkg, g)
        val id = "app-cmd:${Integer.toHexString(pkg.hashCode())}:${Integer.toHexString(normalizeGoal(g).hashCode())}"
        val cmd = AppCommand(
            id = id,
            packageName = pkg,
            goal = g,
            steps = cleanSteps,
            anchors = (anchors + anchorsOf(cleanSteps)).filter { it.isNotBlank() }.distinct(),
            confidence = confidence.coerceIn(0f, 1f),
            source = source,
            learnedAt = now
        )
        synchronized(lock) {
            commands[key] = cmd
            while (commands.size > MAX_COMMANDS) {
                val eldest = commands.keys.firstOrNull() ?: break
                commands.remove(eldest)
            }
            if (persist) {
                memory?.let { mem ->
                    runCatching {
                        mem.rememberNavPath(pkg, g, cleanSteps.map { encodeStep(it) })
                    }
                }
            }
        }
        return cmd
    }

    /** 把自主探索得到的动作序列沉淀为命令。 */
    fun recordExplorer(
        packageName: String,
        goal: String,
        actions: List<ActionStep>,
        now: Long = System.currentTimeMillis(),
        persist: Boolean = true
    ): AppCommand? {
        val steps = actions.mapNotNull { a ->
            when (a.type) {
                ActionType.TAP_TEXT -> AppCommandStep(AppCommandAction.TAP_TEXT, target = a.target)
                ActionType.TAP_VISION_TEXT -> AppCommandStep(AppCommandAction.TAP_TEXT, target = a.target, hint = "视觉定位")
                ActionType.TAP_TEMPLATE -> AppCommandStep(AppCommandAction.TAP_TEXT, target = a.target, hint = "模板匹配")
                ActionType.TAP_DESC -> AppCommandStep(AppCommandAction.TAP_DESC, target = a.target)
                ActionType.TAP_ID -> AppCommandStep(AppCommandAction.TAP_ID, target = a.target)
                ActionType.TAP_POINT -> AppCommandStep(AppCommandAction.TAP_POINT, target = "${a.x},${a.y}")
                ActionType.INPUT_TEXT -> AppCommandStep(
                    AppCommandAction.INPUT,
                    target = a.value.ifBlank { a.target }
                )
                ActionType.SWIPE -> AppCommandStep(swipeActionOf(a.value), target = a.target, hint = a.value)
                ActionType.SCROLL_FORWARD -> AppCommandStep(AppCommandAction.SCROLL)
                ActionType.BACK -> AppCommandStep(AppCommandAction.BACK)
                ActionType.HOME -> AppCommandStep(AppCommandAction.HOME)
                ActionType.OPEN_APP -> AppCommandStep(AppCommandAction.OPEN_APP, target = a.target)
                ActionType.WAIT -> AppCommandStep(AppCommandAction.WAIT, hint = a.durationMs.toString())
                else -> null
            }
        }
        if (steps.isEmpty()) return null
        val anyPoint = steps.any { it.action == AppCommandAction.TAP_POINT }
        return record(
            packageName = packageName,
            goal = goal,
            steps = steps,
            anchors = anchorsOf(steps),
            confidence = if (anyPoint) 0.75f else 0.9f,
            source = "autonomous-explorer",
            now = now,
            persist = persist
        )
    }

    /** 把「看一遍就会」手势示教卡转成确定性命令：优先语义锚点，缺锚点才坐标兜底。 */
    fun fromSkillCard(
        card: VisualDemonstrationLearner.SkillCard,
        goal: String = card.name,
        now: Long = System.currentTimeMillis(),
        persist: Boolean = true
    ): AppCommand? {
        if (card.packageName.isBlank()) return null
        val steps = card.steps.mapNotNull { s ->
            when (s.kind) {
                VisualDemonstrationLearner.GestureKind.TAP,
                VisualDemonstrationLearner.GestureKind.LONG_PRESS -> {
                    val f = s.startFeature
                    val longPress = s.kind == VisualDemonstrationLearner.GestureKind.LONG_PRESS
                    when {
                        f != null && f.text.isNotBlank() -> AppCommandStep(
                            AppCommandAction.TAP_TEXT,
                            target = f.text.trim(),
                            viewId = f.viewId,
                            hint = if (longPress) "长按" else ""
                        )
                        f != null && f.desc.isNotBlank() -> AppCommandStep(
                            AppCommandAction.TAP_DESC,
                            target = f.desc.trim(),
                            viewId = f.viewId,
                            hint = if (longPress) "长按" else ""
                        )
                        f != null && f.viewId.isNotBlank() -> AppCommandStep(
                            AppCommandAction.TAP_ID,
                            target = f.viewId.trim(),
                            hint = if (longPress) "长按" else ""
                        )
                        f?.bounds != null -> AppCommandStep(
                            AppCommandAction.TAP_POINT,
                            target = "${f.bounds.centerX},${f.bounds.centerY}",
                            hint = if (longPress) "长按坐标兜底" else "坐标兜底"
                        )
                        else -> AppCommandStep(
                            AppCommandAction.TAP_POINT,
                            target = String.format(
                                Locale.US, "%.3f,%.3f", s.normalizedStartX, s.normalizedStartY
                            ),
                            hint = "归一化坐标兜底"
                        )
                    }
                }
                VisualDemonstrationLearner.GestureKind.SWIPE -> {
                    val dx = s.normalizedEndX - s.normalizedStartX
                    val dy = s.normalizedEndY - s.normalizedStartY
                    val action = if (abs(dx) >= abs(dy)) {
                        if (dx < 0f) AppCommandAction.SWIPE_LEFT else AppCommandAction.SWIPE_RIGHT
                    } else {
                        if (dy < 0f) AppCommandAction.SWIPE_UP else AppCommandAction.SWIPE_DOWN
                    }
                    AppCommandStep(
                        action,
                        target = s.startFeature?.anchor.orEmpty(),
                        hint = "示教滑动"
                    )
                }
            }
        }
        if (steps.isEmpty()) return null
        val anyPoint = steps.any { it.action == AppCommandAction.TAP_POINT }
        val confidence = when {
            card.generalized && !anyPoint -> 0.92f
            card.generalized -> 0.7f
            else -> 0.55f
        }
        return record(
            packageName = card.packageName,
            goal = goal.ifBlank { card.name },
            steps = steps,
            anchors = card.anchors,
            confidence = confidence,
            source = "visual-demonstration",
            now = now,
            persist = persist
        )
    }

    /** 只查内存缓存（主线程安全），供路由规划判断是否存在已学习的确定性命令。 */
    fun peek(packageName: String, goal: String): AppCommand? = synchronized(lock) {
        peekLocked(packageName, goal)
    }

    /** 解析命令：内存优先，未命中再回落到界面结构记忆里沉淀的导航路径。 */
    fun resolve(packageName: String, goal: String): AppCommand? {
        if (packageName.isBlank() || goal.isBlank()) return null
        synchronized(lock) {
            peekLocked(packageName, goal)?.let { return it }
        }
        val mem = synchronized(lock) { memory } ?: return null
        val stored = runCatching { mem.recallNavPath(packageName, goal) }.getOrNull() ?: return null
        val steps = stored.mapNotNull { decodeStep(it) }
        if (steps.isEmpty()) return null
        val cmd = AppCommand(
            id = "app-cmd:${Integer.toHexString(packageName.hashCode())}:${Integer.toHexString(normalizeGoal(goal).hashCode())}",
            packageName = packageName,
            goal = goal,
            steps = steps,
            anchors = anchorsOf(steps),
            confidence = 0.7f,
            source = "ui-structure-memory",
            learnedAt = System.currentTimeMillis()
        )
        synchronized(lock) {
            commands[commandKey(packageName, goal)] = cmd
        }
        return cmd
    }

    private fun peekLocked(packageName: String, goal: String): AppCommand? {
        val pkg = packageName.trim()
        val n = normalizeGoal(goal)
        if (pkg.isBlank() || n.isBlank()) return null
        commands[commandKey(pkg, goal)]?.let { return it }
        return commands.values
            .filter { it.packageName == pkg }
            .filter {
                val g = normalizeGoal(it.goal)
                g == n || g.contains(n) || n.contains(g)
            }
            .sortedWith(
                compareByDescending<AppCommand> { normalizeGoal(it.goal).length }
                    .thenByDescending { it.learnedAt }
                    .thenBy { it.id }
            )
            .firstOrNull()
    }

    private fun matchElement(elements: List<UiElement>, goal: String, preferEditable: Boolean): UiElement? {
        val candidates = elements.filter { it.enabled && !it.password && it.label.isNotBlank() }
        val g = goal.lowercase()
        candidates.firstOrNull { it.label.trim().lowercase() == g }?.let { return it }
        val contained = candidates
            .filter { it.label.trim().length >= 2 && g.contains(it.label.trim().lowercase()) }
            .sortedWith(
                compareByDescending<UiElement> { it.label.trim().length }
                    .thenBy { it.top }
                    .thenBy { it.left }
            )
        if (contained.isNotEmpty()) {
            if (preferEditable) {
                contained.firstOrNull { it.editable }?.let { return it }
            }
            contained.firstOrNull { it.clickable || it.editable }?.let { return it }
        }
        if (preferEditable) {
            candidates.firstOrNull { it.label.contains("输入", true) || it.label.contains("搜索", true) }?.let { return it }
            candidates.firstOrNull { it.editable }?.let { return it }
        }
        return null
    }

    private fun fallbackAction(goal: String): AppCommandStep? {
        val g = goal.trim()
        return when {
            g.contains("上滑") -> AppCommandStep(AppCommandAction.SWIPE_UP)
            g.contains("下滑") -> AppCommandStep(AppCommandAction.SWIPE_DOWN)
            g.contains("左滑") -> AppCommandStep(AppCommandAction.SWIPE_LEFT)
            g.contains("右滑") -> AppCommandStep(AppCommandAction.SWIPE_RIGHT)
            g.contains("滑动") || g.contains("滚动") || g.contains("列表") -> AppCommandStep(AppCommandAction.SCROLL)
            g.contains("返回") -> AppCommandStep(AppCommandAction.BACK)
            g.contains("回桌面") || g.contains("回到桌面") || g.endsWith("桌面") || g.contains("主页") ->
                AppCommandStep(AppCommandAction.HOME)
            g.startsWith("打开") || g.startsWith("启动") || g.startsWith("进入") -> {
                val target = g.removePrefix("打开").removePrefix("启动").removePrefix("进入").trim().take(40)
                if (target.isBlank()) null else AppCommandStep(AppCommandAction.OPEN_APP, target = target)
            }
            else -> null
        }
    }

    private fun swipeActionOf(value: String): AppCommandAction {
        val parts = value.split(',').mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size < 2) return AppCommandAction.SWIPE_UP
        val dx = parts[0]
        val dy = parts[1]
        return if (abs(dx) >= abs(dy)) {
            if (dx < 0f) AppCommandAction.SWIPE_LEFT else AppCommandAction.SWIPE_RIGHT
        } else {
            if (dy < 0f) AppCommandAction.SWIPE_UP else AppCommandAction.SWIPE_DOWN
        }
    }

    private fun anchorsOf(steps: List<AppCommandStep>): List<String> = steps.mapNotNull { s ->
        when (s.action) {
            AppCommandAction.TAP_TEXT, AppCommandAction.TAP_DESC, AppCommandAction.TAP_ID ->
                s.target.trim().takeIf { it.isNotBlank() }
            AppCommandAction.INPUT -> s.hint.removePrefix("字段=").trim().takeIf { it.isNotBlank() }
            else -> null
        }
    }.distinct()

    private fun normalizeGoal(goal: String): String =
        goal.trim().lowercase().replace(Regex("\\s+"), " ").take(60)

    private fun commandKey(packageName: String, goal: String): String =
        packageName.trim() + "|" + normalizeGoal(goal)

    private fun encodeStep(step: AppCommandStep): String = listOf(
        step.action.name,
        step.target.replace(FIELD_SEP, " "),
        step.viewId.replace(FIELD_SEP, " "),
        step.hint.replace(FIELD_SEP, " "),
        if (step.optional) "1" else "0"
    ).joinToString(FIELD_SEP)

    private fun decodeStep(raw: String): AppCommandStep? {
        val f = raw.split(FIELD_SEP)
        if (f.size < 2) return null
        val action = runCatching { AppCommandAction.valueOf(f[0]) }.getOrNull() ?: return null
        return AppCommandStep(
            action = action,
            target = f.getOrElse(1) { "" },
            viewId = f.getOrElse(2) { "" },
            hint = f.getOrElse(3) { "" },
            optional = f.getOrElse(4) { "0" } == "1"
        )
    }
}
