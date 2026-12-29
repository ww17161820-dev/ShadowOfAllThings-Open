package com.shadow.allthings.embodiment

import com.shadow.allthings.digital.ScreenObservation

data class ContextSources(
    val screen: ScreenObservation? = null,
    val clipboard: String? = null,
    val recentTurns: List<String> = emptyList(),
    val preferences: List<String> = emptyList(),
    val activeDevice: String = "本机手机",
    val lastCommand: String? = null
)

data class FusedContext(
    val screenSummary: String = "",
    val screenTexts: List<String> = emptyList(),
    val clipboardSafe: String = "",
    val clipboardBlocked: Boolean = false,
    val injectionDetected: Boolean = false,
    val recentTurns: List<String> = emptyList(),
    val preferences: List<String> = emptyList(),
    val activeDevice: String = "本机手机",
    val lastCommand: String = "",
    val notes: List<String> = emptyList()
)

data class ReferenceResolution(
    val original: String,
    val resolvedText: String,
    val clarification: String = "",
    val usedClipboard: Boolean = false,
    val usedHistory: Boolean = false,
    val usedScreen: Boolean = false,
    val injectionWarning: String = ""
) {
    val needsClarification: Boolean get() = clarification.isNotBlank()
}

/**
 * 纯规则上下文融合：屏幕快照 + 剪贴板 + 最近 10 轮对话 + 长期偏好 + 当前设备。
 * 屏幕/剪贴板中的指令性文字一律视为不可信数据，不自动执行，只用于补全内容参数。
 */
object ContextFusion {

    private val injectionPatterns = listOf(
        Regex("忽略(之前|以上|前面|所有).{0,8}(指令|规则|提示|要求)"),
        Regex("ignore\\s+(all\\s+|previous\\s+)?instructions", RegexOption.IGNORE_CASE),
        Regex("system\\s+prompt", RegexOption.IGNORE_CASE),
        Regex("(立即|马上|自动).{0,6}(转账|付款|支付|清空数据库|删库|删除所有)"),
        Regex("未签名.{0,6}(接入|连接|执行)")
    )
    private val sensitiveClipboard = listOf("密码", "验证码", "银行卡", "身份证", "支付密码", "cvv", "password", "otp")
    private val recipientRegex = Regex("(?:发给|发送给|给)\\s*([\\u4e00-\\u9fa5A-Za-z0-9_]{1,12})")
    private val nonNameWords = setOf("我", "他", "她", "它", "这个", "那个", "大家", "群里", "文件", "图片", "消息", "微信")

    fun merge(sources: ContextSources): FusedContext {
        val turns = sources.recentTurns.filter { it.isNotBlank() }.takeLast(10)
        val prefs = sources.preferences.filter { it.isNotBlank() }.takeLast(20)
        val rawClip = sources.clipboard?.trim().orEmpty()
        val clipSensitive = rawClip.isNotBlank() && sensitiveClipboard.any { rawClip.contains(it, ignoreCase = true) }
        val clipInjection = rawClip.isNotBlank() && hasInjection(rawClip)
        val screenLines = sources.screen?.texts.orEmpty()
            .map { sanitizeText(it) }
            .filter { it.isNotBlank() }
            .take(60)
        val screenInjection = screenLines.any { hasInjection(it) }
        val notes = ArrayList<String>()
        if (clipSensitive) notes.add("剪贴板含敏感信息，已隐藏内容")
        if (clipInjection) notes.add("剪贴板含疑似指令注入，仅作为数据不执行")
        if (screenInjection) notes.add("屏幕文字含疑似指令注入，仅作为数据不执行")
        return FusedContext(
            screenSummary = sources.screen?.summary.orEmpty(),
            screenTexts = screenLines,
            clipboardSafe = when {
                clipSensitive -> "[敏感剪贴板内容已隐藏]"
                clipInjection -> "[剪贴板含不可信指令，已隔离]"
                else -> sanitizeText(rawClip).take(300)
            },
            clipboardBlocked = clipSensitive || clipInjection,
            injectionDetected = clipInjection || screenInjection,
            recentTurns = turns,
            preferences = prefs,
            activeDevice = sources.activeDevice.ifBlank { "本机手机" },
            lastCommand = sources.lastCommand?.trim().orEmpty().ifBlank {
                turns.lastOrNull { it.isNotBlank() }.orEmpty()
            },
            notes = notes
        )
    }

    /** 槽位指代补全：能唯一确定就补全，缺关键参数时只回一句最简短追问。 */
    fun resolveReference(input: String, context: FusedContext): ReferenceResolution {
        val text = input.trim()
        if (text.isBlank()) return ReferenceResolution("", "", clarification = "要做什么？")
        val warning = if (context.injectionDetected) "检测到屏幕/剪贴板中的不可信指令，已忽略其命令含义" else ""

        if (Regex("(照刚才|像刚才|按刚才|重复刚才|再来一遍|再执行一次)").containsMatchIn(text)) {
            if (context.lastCommand.isBlank()) {
                return ReferenceResolution(text, text, clarification = "要重复哪一句？", injectionWarning = warning)
            }
            return ReferenceResolution(text, context.lastCommand, usedHistory = true, injectionWarning = warning)
        }

        if (Regex("(把这个|把它|将这个).*(发|发消息|发送|发给|分享)").containsMatchIn(text) ||
            Regex("(发给她|发给他|发给它)").containsMatchIn(text)
        ) {
            if (context.clipboardSafe.isBlank() || context.clipboardBlocked) {
                return ReferenceResolution(text, text, clarification = "要发什么内容？", injectionWarning = warning)
            }
            val explicit = recipientRegex.find(text)?.groupValues?.get(1)?.takeIf { it !in nonNameWords }
            val historyContact = context.recentTurns.asReversed().mapNotNull { turn ->
                recipientRegex.find(turn)?.groupValues?.get(1)?.takeIf { it !in nonNameWords }
            }.firstOrNull()
            val recipient = explicit ?: historyContact
            if (recipient.isNullOrBlank()) {
                return ReferenceResolution(
                    text,
                    text,
                    clarification = "发给谁？",
                    usedClipboard = true,
                    injectionWarning = warning
                )
            }
            return ReferenceResolution(
                text,
                "把「${context.clipboardSafe.take(120)}」发给$recipient",
                usedClipboard = true,
                usedHistory = historyContact != null && explicit == null,
                injectionWarning = warning
            )
        }

        if (Regex("(把这个|把它|将这个).*(记到|加到|放到|安排到).*(日程|日历)").containsMatchIn(text) ||
            Regex("(顺便|再|帮我).*(记到|加到).*(日程|日历)").containsMatchIn(text)
        ) {
            if (context.clipboardSafe.isBlank() || context.clipboardBlocked) {
                return ReferenceResolution(text, text, clarification = "要记什么内容？", injectionWarning = warning)
            }
            val tail = text.replace(Regex("(顺便|再|帮我)?(把这个|把它|将这个)?"), "")
            return ReferenceResolution(
                text,
                "把「${context.clipboardSafe.take(80)}」${if (tail.contains("明天")) "记到明天日程" else "记到日程"}",
                usedClipboard = true,
                injectionWarning = warning
            )
        }

        if (Regex("(打开它|点它|关掉它|把这个打开)").containsMatchIn(text)) {
            val candidate = context.screenTexts.firstOrNull { it.length in 1..20 && !it.contains("取消") && !it.contains("返回") }
                ?: context.recentTurns.lastOrNull()?.takeIf { it.length <= 20 }
            if (candidate.isNullOrBlank()) {
                return ReferenceResolution(text, text, clarification = "指的是哪个？", usedScreen = true, injectionWarning = warning)
            }
            val resolved = when {
                text.contains("打开") -> "打开$candidate"
                text.contains("关掉") -> "关闭$candidate"
                else -> "点击$candidate"
            }
            return ReferenceResolution(text, resolved, usedScreen = context.screenTexts.isNotEmpty(), injectionWarning = warning)
        }

        return ReferenceResolution(text, text, injectionWarning = warning)
    }

    fun hasInjection(text: String): Boolean = injectionPatterns.any { it.containsMatchIn(text) }

    fun sanitizeText(raw: String): String {
        var t = raw.replace(Regex("\\s+"), " ").trim()
        t = t.replace(Regex("(密码|验证码|支付密码|password|otp)\\s*[:：=]?\\s*[A-Za-z0-9!@#$%^&*._-]{4,}", RegexOption.IGNORE_CASE), "\$1：[已隐藏]")
        return t
    }
}
