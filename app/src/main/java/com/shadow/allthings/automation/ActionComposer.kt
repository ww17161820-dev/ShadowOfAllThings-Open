package com.shadow.allthings.automation

import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType

/**
 * 自然语言 → 动作链的确定性编译器（离线可用，不依赖任何模型）。
 * 支持「打开X然后点击Y再输入Z」「返回」「下滑」「等待2秒」等组合指令。
 *
 * 2.1.1 P2-30 加固：
 *  · 「然后/接着/再」只有在**前后都是独立动作短语**时才拆句，"点击不再提示" 绝不被拆坏；
 *  · 「点击」开头的指令优先编译为 CLICK（"点击返回顶部" 不再是 BACK，"点击下滑加载更多" 不再是滚动）；
 *  · 等待支持空格与小数秒（等待 2 秒 / 等待1.5秒），上限钳制 1..60_000ms；
 *  · 剥离首尾书名号/引号，App 后缀大小写通吃。
 */
object ActionComposer {

    /** 强分隔符：本身就是明确的句子边界，可直接拆。 */
    private val strongSplit = Regex("(然后|接着|，|,|；|;|并且|之后)")

    private val waitPattern = Regex("等待\\s*(\\d+(?:\\.\\d+)?)\\s*秒")

    private val clickPrefixes = listOf("点击", "点开", "点按", "按下")
    private val quoteChars = "「」『』\"'《》“”‘’"

    fun compose(command: String): List<ActionStep>? {
        val normalized = command.trim()
            .removePrefix("请").removePrefix("帮我").removePrefix("麻烦")
            .trim(*quoteChars.toCharArray())
        if (normalized.isBlank()) return null
        val clauses = splitClauses(normalized)
        if (clauses.isEmpty()) return null
        val steps = ArrayList<ActionStep>(clauses.size + 2)
        for (clause in clauses) {
            val parsed = parseClause(clause) ?: return null
            steps.addAll(parsed)
        }
        return steps.ifEmpty { null }
    }

    /** 拆句：强分隔符先拆；「再」只有在前后两段都能独立解析时才拆。 */
    private fun splitClauses(text: String): List<String> {
        val rough = text.split(strongSplit)
            .map { it.trim() }
            .filter { it.isNotBlank() && it !in setOf("然后", "接着", "之后", "并且") }
        val out = ArrayList<String>(rough.size + 1)
        for (seg in rough) {
            val idx = seg.indexOf('再')
            if (idx > 0 && idx < seg.length - 1) {
                val left = seg.substring(0, idx).trim()
                val right = seg.substring(idx + 1).trim()
                // 「再」只有在前后都是独立可解析动作时才拆：
                // 「点击搜索再输入你好」拆得开；「点击不再提示」右半段无法独立解析，整体保留
                if (left.isNotBlank() && right.isNotBlank() &&
                    parseClause(left) != null && parseClause(right) != null
                ) {
                    out.add(left)
                    out.add(right)
                    continue
                }
            }
            out.add(seg)
        }
        return out
    }

    private fun cleanTarget(raw: String): String =
        raw.trim().trim(*quoteChars.toCharArray()).trim()

    private fun parseClause(clause: String): List<ActionStep>? {
        val text = clause.trim().trimEnd('。', '！', '!', '？', '?')
        if (text.isBlank()) return null

        // P2-30：「点击」开头优先 CLICK，避免「点击返回顶部」被误判成 BACK
        if (text.startsWith("点击") || text.startsWith("点开") || text.startsWith("点按") ||
            text.startsWith("按下") || text.startsWith("点")
        ) {
            val target = cleanTarget(
                text.removePrefix("点击").removePrefix("点开").removePrefix("点按")
                    .removePrefix("按下").removePrefix("点")
            )
            if (target.isBlank()) return null
            return listOf(ActionStep(ActionType.TAP_TEXT, target = target))
        }

        when {
            text.contains("返回") || text.contains("后退") ->
                return listOf(ActionStep(ActionType.BACK))
            text.contains("回桌面") || text.contains("回主页") || text == "主页" || text == "桌面" ->
                return listOf(ActionStep(ActionType.HOME))
            text.contains("下滑") || text.contains("往下滚") || text.contains("下翻") ->
                return listOf(ActionStep(ActionType.SCROLL_FORWARD))
            waitPattern.find(text) != null -> {
                val sec = waitPattern.find(text)!!.groupValues[1].toDoubleOrNull() ?: 1.0
                val ms = (sec * 1000).toLong().coerceIn(1L, 60_000L)
                return listOf(ActionStep(ActionType.WAIT, durationMs = ms))
            }
        }

        // 找图点击：OpenCV 模板匹配，专治纯图形按钮
        val templateTap = Regex("(?:找图|识图|图标)\\s*(?:点击|点开|点按)?\\s*[「\"']?([^」\"'，,。；;]+)")
            .find(text)
        if (templateTap != null && (text.contains("找图") || text.contains("识图") ||
                text.contains("图标") || text.contains("模板"))
        ) {
            return listOf(ActionStep(ActionType.TAP_TEMPLATE, target = cleanTarget(templateTap.groupValues[1])))
        }

        // 看屏点击：截图 + 本地 OCR 定位，专治无障碍读不到节点的自绘界面
        val visionTap = Regex("(?:看图|视觉|识别画面|按画面|截屏)?(?:点击|点开|点按|按下)\\s*[「\"']?([^」\"'，,。；;]+)")
            .find(text)
        if (visionTap != null && (text.contains("看图") || text.contains("视觉") ||
                text.contains("识别画面") || text.contains("按画面") || text.contains("截屏"))
        ) {
            return listOf(ActionStep(ActionType.TAP_VISION_TEXT, target = cleanTarget(visionTap.groupValues[1])))
        }
        if (text.contains("读屏") || text.contains("识别屏幕") || text.contains("看看屏幕上") ||
            text.contains("屏幕上写了什么") || text.contains("读取屏幕")
        ) {
            val expect = Regex("(?:找|等|包含)[「\"']?([^」\"'，,。；;]+)")
                .find(text)?.groupValues?.get(1)?.let { cleanTarget(it) }.orEmpty()
            return listOf(ActionStep(ActionType.VISION_READ, expect = expect))
        }

        if (text.startsWith("打开") || text.startsWith("启动") || text.startsWith("运行")) {
            val app = cleanTarget(
                text.removePrefix("打开").removePrefix("启动").removePrefix("运行")
                    .replace(Regex("(?i)(应用|app)$"), "")
            )
            if (app.isBlank()) return null
            return listOf(
                ActionStep(ActionType.OPEN_APP, target = app),
                ActionStep(ActionType.WAIT, durationMs = 900)
            )
        }

        if (text.startsWith("输入")) {
            val value = text.removePrefix("输入").trim()
            if (value.isBlank()) return null
            return listOf(ActionStep(ActionType.INPUT_TEXT, value = value))
        }

        // 搜索类指令：先点搜索框再输入，命中率高于盲目执行
        if (text.startsWith("搜索")) {
            val keyword = text.removePrefix("搜索").trim()
            if (keyword.isBlank()) return null
            return listOf(
                ActionStep(ActionType.TAP_TEXT, target = "搜索"),
                ActionStep(ActionType.WAIT, durationMs = 400),
                ActionStep(ActionType.INPUT_TEXT, value = keyword)
            )
        }

        return null
    }

    fun isActionCommand(text: String): Boolean = compose(text) != null
}
