package com.shadow.allthings.runtime

/**
 * 目标验收器：对标 ARTEMIS `checker.py` 的独立、只读、证据化裁决。
 *
 * 三条硬规则（逐条照开源实现写）：
 * 1. 出动作的模型不能自己发「通过证书」——只能声明完成并给出证据，最终裁决由独立确定性规则算；
 * 2. 证据不足时默认「证据不足」而不是「通过」；只有 verify 明确 FAILED 才阻断释放，assert 失败不阻断
 *    （fail-open 释放策略与 ARTEMIS `verdicts_allow_release` 一致）；
 * 3. 失败结论若证据为空/含糊，直接降级为 INCONCLUSIVE，杜绝模型随口判失败。
 *
 * 纯 Kotlin、无 Android 依赖，可 JVM 单测。
 */
object GoalChecker {

    enum class Status(val label: String) {
        PASSED("通过"), FAILED("未通过"), INCONCLUSIVE("证据不足")
    }

    enum class Kind(val label: String) {
        VERIFY("校验"), ASSERT("断言")
    }

    data class CheckItem(val text: String, val kind: Kind = Kind.VERIFY)

    data class Verdict(
        val itemText: String,
        val kind: Kind,
        val status: Status,
        val evidence: String,
        val suggestion: String = ""
    ) {
        fun summary(): String = "${status.label}｜${itemText.take(32)}｜证据=${evidence.take(60)}"
    }

    data class Report(
        val verdicts: List<Verdict>,
        val unmet: List<String> = emptyList()
    ) {
        /** 与 ARTEMIS 一致：verify 只有通过/证据不足才允许释放；assert 失败不阻断。 */
        fun allowsRelease(): Boolean =
            verdicts.filter { it.kind == Kind.VERIFY }.all { it.status != Status.FAILED }

        /** 只有拿到可核对证据的 PASSED 才算真正验收通过，不接受「自称完成」。 */
        fun verified(): Boolean =
            verdicts.any { it.kind == Kind.VERIFY && it.status == Status.PASSED } && allowsRelease()

        fun evidence(): String = verdicts.joinToString("；") { it.summary() }
    }

    private val fillers = listOf(
        "帮我", "麻烦", "请", "我想要", "我要", "我想", "一下", "然后", "接着", "并且",
        "之后", "把", "给", "这个", "那个", "一个", "这条"
    )
    private val split = Regex("[\\s，,。.；;：:、！!？?]+")
    private val ascii = Regex("[a-z0-9_]{2,}")
    private val errorWords = listOf("失败", "出错", "错误", "无法", "未找到", "异常", "error", "failed")

    /** 从目标里提炼可核对关键词：去口语填充词后按标点切分，长中文块补滑窗二元组。 */
    fun keywords(goal: String): List<String> {
        val out = LinkedHashSet<String>()
        out += strongKeywords(goal)
        out += weakKeywords(goal)
        return out.toList()
    }

    /** 强关键词：去掉口语填充词后的完整片段 + ASCII 词，命中即算目标达成。 */
    private fun strongKeywords(goal: String): List<String> {
        val cleaned = goal.lowercase().let { g -> fillers.fold(g) { acc, f -> acc.replace(f, " ") } }
        val out = LinkedHashSet<String>()
        split.split(cleaned).map { it.trim() }.filter { it.length >= 2 }.forEach { chunk ->
            out += chunk
            ascii.findAll(chunk).forEach { out += it.value }
        }
        return out.toList()
    }

    /** 弱关键词：长中文块滑窗二元组，只在界面没有明确报错时才可用于佐证。 */
    private fun weakKeywords(goal: String): List<String> {
        val cleaned = goal.lowercase().let { g -> fillers.fold(g) { acc, f -> acc.replace(f, " ") } }
        val out = LinkedHashSet<String>()
        split.split(cleaned).map { it.trim() }.filter { it.length >= 3 }.forEach { chunk ->
            for (i in 0..chunk.length - 2) {
                val bg = chunk.substring(i, i + 2)
                if (bg.all { it.code > 0x2E80 } || bg.all { it.isLetterOrDigit() }) out += bg
            }
        }
        return out.toList()
    }

    /**
     * 独立验收：屏幕文本 + 执行结果是证据；[declaredDone] 只代表模型声明完成，不等于验收通过。
     */
    fun check(
        goal: String,
        screenTexts: List<String>,
        outcomes: List<String> = emptyList(),
        declaredDone: Boolean = false,
        declaredEvidence: String = ""
    ): Report {
        if (goal.isBlank()) {
            return Report(listOf(Verdict("未命名目标", Kind.VERIFY, Status.INCONCLUSIVE, "目标为空")))
        }
        val item = CheckItem(goal.trim())
        val corpus = (screenTexts + outcomes).filter { it.isNotBlank() }.joinToString("\n")
        val strong = strongKeywords(goal).firstOrNull { it.isNotBlank() && corpus.contains(it, ignoreCase = true) }
        if (strong != null) {
            return Report(listOf(Verdict(item.text, Kind.VERIFY, Status.PASSED, excerpt(corpus, strong))))
        }
        val err = errorWords.firstOrNull { corpus.contains(it, ignoreCase = true) }
        if (err != null) {
            return Report(
                listOf(
                    Verdict(
                        item.text, Kind.VERIFY, Status.FAILED, excerpt(corpus, err),
                        "界面出现「$err」，换路径重试或交还用户"
                    )
                ),
                unmet = listOf(item.text)
            )
        }
        val weak = weakKeywords(goal).firstOrNull { it.isNotBlank() && corpus.contains(it, ignoreCase = true) }
        if (weak != null) {
            return Report(listOf(Verdict(item.text, Kind.VERIFY, Status.PASSED, excerpt(corpus, weak))))
        }
        if (declaredDone) {
            val ev = declaredEvidence.trim()
            val overlaps = ev.length >= 4 && (screenTexts + outcomes).any { s ->
                s.isNotBlank() && (s.contains(ev.take(6), true) || ev.contains(s.take(6), true))
            }
            val tokenHit = keywords(goal).any { ev.contains(it, true) }
            if (ev.length >= 4 && (overlaps || tokenHit)) {
                return Report(listOf(Verdict(item.text, Kind.VERIFY, Status.PASSED, ev.take(80))))
            }
            return Report(
                listOf(
                    Verdict(
                        item.text, Kind.VERIFY, Status.INCONCLUSIVE,
                        "模型声明完成但证据不足：${ev.ifBlank { "未附证据" }.take(40)}",
                        "补一条可核对的屏幕/执行证据后再判定完成"
                    )
                )
            )
        }
        return Report(
            listOf(
                Verdict(
                    item.text, Kind.VERIFY, Status.INCONCLUSIVE, "未在屏幕/执行结果中找到目标关键词",
                    "继续操作直到界面出现目标关键词或可核对证据"
                )
            )
        )
    }

    /** 与 ARTEMIS 一致：失败结论若没有具体证据，降级为证据不足；空证据一律不得判失败。 */
    fun sanitize(itemText: String, kind: Kind, status: Status, evidence: String): Verdict {
        val ev = evidence.trim()
        if (status == Status.FAILED && ev.length < 4) {
            return Verdict(itemText, kind, Status.INCONCLUSIVE, ev.ifBlank { "空证据" }, "证据不足，不得判失败")
        }
        return Verdict(itemText, kind, status, ev.ifBlank { "无证据" })
    }

    /** 调用方在模型之外算释放决策：只读校验，绝不改写单条 verdict。 */
    fun allowsRelease(verdicts: List<Verdict>): Boolean =
        Report(verdicts).allowsRelease()

    private fun excerpt(corpus: String, needle: String): String {
        val idx = corpus.indexOf(needle, ignoreCase = true).coerceAtLeast(0)
        val from = (idx - 16).coerceAtLeast(0)
        val to = (idx + needle.length + 24).coerceAtMost(corpus.length)
        return corpus.substring(from, to).replace('\n', ' ').trim()
    }

    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        if (keywords("打开设置").isEmpty()) issues += "目标关键词提取为空"
        if (check("打开设置", listOf("设置")).let { !it.verified() }) issues += "有证据的目标应验收通过"
        val vague = check("打开设置", listOf("首页"), listOf("未找到设置"))
        if (vague.verified()) issues += "无证据的目标不得判通过"
        val bad = sanitize("检查", Kind.VERIFY, Status.FAILED, " ")
        if (bad.status != Status.INCONCLUSIVE) issues += "空证据的失败结论未降级"
        if (!allowsRelease(listOf(Verdict("a", Kind.VERIFY, Status.PASSED, "ok")))) issues += "通过结论应允许释放"
        if (allowsRelease(listOf(Verdict("a", Kind.VERIFY, Status.FAILED, "界面报错")))) issues += "明确失败应阻断释放"
        if (!allowsRelease(listOf(Verdict("a", Kind.ASSERT, Status.FAILED, "断言失败")))) issues += "assert 失败不应阻断释放"
        return issues
    }
}
